package com.ondelune.player.history

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.ondelune.player.audio.AudioBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One row of a top list: an album, a song or an artist, with its plays and listened time in the period. */
data class HistoryStat(
    val key: String,
    val title: String,
    val artist: String,
    val plays: Int,
    val listenedMs: Long,
)

/**
 * v0.9 B: the on-device listening history ("listen_history.db", private to the app). One row per play that
 * counted (at least min(30 s, half the song) really heard, pause-aware), written by [HistoryRecorder] from the
 * playback service off the main thread. Queries are suspend functions on the IO dispatcher; every period is
 * half-open, [from, to) in epoch milliseconds.
 */
object ListenHistory {
    private const val DB_NAME = "listen_history.db"
    private const val DB_VERSION = 1

    @Volatile
    private var helper: Helper? = null

    /** All writes go through this one thread, in order. */
    internal val writer: ExecutorService = Executors.newSingleThreadExecutor()

    private val _version = MutableStateFlow(0)

    /** Bumped after every write or clear, so the interface can refresh (wear, The Ondelune Year). */
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(context: Context) {
        if (helper != null) return
        synchronized(this) {
            if (helper == null) helper = Helper(context.applicationContext)
        }
    }

    private fun db(): SQLiteDatabase? = runCatching { helper?.writableDatabase }.getOrNull()

    internal fun bump() {
        // 2.15.0: atomic increment; bump() runs on the writer thread and on callers' threads at once.
        _version.update { it + 1 }
    }

    // ---------------------------------------------------------------- Writes (writer thread only)

    internal fun insertNow(row: ContentValues): Long {
        val d = db() ?: return -1L
        return runCatching { d.insert("plays", null, row) }.getOrDefault(-1L)
    }

    internal fun updateNow(id: Long, row: ContentValues) {
        if (id < 0L) return
        val d = db() ?: return
        runCatching { d.update("plays", row, "id = ?", arrayOf(id.toString())) }
    }

    /** Deletes every play (Settings › Care › Clear listening history). */
    suspend fun clear() {
        // 2.15.0: run on the single writer so the delete is strictly ordered with pending inserts/updates.
        // 2.15.0: bump even if the caller's scope is cancelled while the delete runs (it completes on the writer anyway).
        try {
            withContext(Dispatchers.IO) {
                runCatching { writer.submit(Runnable { runCatching { db()?.execSQL("DELETE FROM plays") } }).get() }
            }
        } finally {
            bump()
        }
    }

    // ---------------------------------------------------------------- Backup (v0.9.5 T5)

    /** Version of the "listenHistory" array in a backup. */
    const val BACKUP_VERSION = 1

    private val BACKUP_TEXT = arrayOf("mediaId", "title", "artist", "album", "albumKey", "format", "output")
    private val BACKUP_LONG = arrayOf("startedAt", "listenedMs", "durationMs")
    private val BACKUP_INT = arrayOf("completed", "bitPerfect", "sampleRate", "bitDepth")

    /** Every play as JSON, for the backup. Blocking: call off the main thread. Empty when unavailable. */
    fun exportJsonBlocking(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val d = runCatching { helper?.readableDatabase }.getOrNull() ?: return out
        runCatching {
            val cols = BACKUP_TEXT + BACKUP_LONG + BACKUP_INT
            d.query("plays", cols, null, null, null, null, "startedAt ASC").use { c ->
                while (c.moveToNext()) {
                    val o = org.json.JSONObject()
                    for (i in cols.indices) {
                        val name = cols[i]
                        when {
                            name in BACKUP_TEXT -> o.put(name, c.getString(i) ?: "")
                            name in BACKUP_LONG -> o.put(name, c.getLong(i))
                            else -> o.put(name, c.getInt(i))
                        }
                    }
                    out.put(o)
                }
            }
        }
        return out
    }

    /**
     * Merges plays from a backup without duplicates (a play is its mediaId plus startedAt). Blocking: call off the
     * main thread. Returns how many plays were added.
     */
    fun mergeJsonBlocking(arr: org.json.JSONArray): Int {
        val job = java.util.concurrent.Callable<Int> {
            val d = db()
            var added = 0
            if (d != null) runCatching {
                val seen = HashSet<String>()
                d.rawQuery("SELECT mediaId, startedAt FROM plays", arrayOf<String>()).use { c ->
                    while (c.moveToNext()) seen += (c.getString(0) ?: "") + "|" + c.getLong(1)
                }
                d.beginTransaction()
                try {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val mediaId = o.optString("mediaId", "")
                        val startedAt = o.optLong("startedAt", 0L)
                        if (mediaId.isEmpty() || startedAt <= 0L) continue
                        if (!seen.add(mediaId + "|" + startedAt)) continue
                        val v = ContentValues()
                        for (k in BACKUP_TEXT) v.put(k, o.optString(k, ""))
                        for (k in BACKUP_LONG) v.put(k, o.optLong(k, 0L))
                        for (k in BACKUP_INT) v.put(k, o.optInt(k, 0))
                        if (d.insert("plays", null, v) != -1L) added++
                    }
                    d.setTransactionSuccessful()
                } finally {
                    d.endTransaction()
                }
            }
            added
        }
        val n = runCatching { writer.submit(job).get() ?: 0 }.getOrDefault(0)
        if (n > 0) bump()
        return n
    }

    // ---------------------------------------------------------------- Queries

    suspend fun totalListenedMs(from: Long, to: Long): Long = query(0L) { d ->
        d.rawQuery("SELECT SUM(listenedMs) FROM plays WHERE startedAt >= ? AND startedAt < ?", args(from, to)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }

    /** v0.9.5 T8: all-time plays of one song (the gold disc egg). */
    suspend fun playCountOfMedia(mediaId: String): Int = query(0) { d ->
        d.rawQuery("SELECT COUNT(*) FROM plays WHERE mediaId = ?", arrayOf(mediaId)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    suspend fun playCount(from: Long, to: Long): Int = query(0) { d ->
        d.rawQuery("SELECT COUNT(*) FROM plays WHERE startedAt >= ? AND startedAt < ?", args(from, to)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    suspend fun topAlbums(from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        stats(
            d,
            "SELECT albumKey, MAX(album), MAX(artist), COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE startedAt >= ? AND startedAt < ? AND albumKey != '' GROUP BY albumKey ORDER BY c DESC, l DESC LIMIT ?",
            args(from, to, n.toLong()),
        )
    }

    suspend fun topSongs(from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        stats(
            d,
            "SELECT mediaId, MAX(title), MAX(artist), COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE startedAt >= ? AND startedAt < ? GROUP BY mediaId ORDER BY c DESC, l DESC LIMIT ?",
            args(from, to, n.toLong()),
        )
    }

    /** The most played songs of one album in the period. */
    suspend fun topSongsOfAlbum(albumKey: String, from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        stats(
            d,
            "SELECT mediaId, MAX(title), MAX(artist), COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE startedAt >= ? AND startedAt < ? AND albumKey = ? GROUP BY mediaId ORDER BY c DESC, l DESC LIMIT ?",
            arrayOf(from.toString(), to.toString(), albumKey, n.toString()),
        )
    }

    /** The most played songs of one artist in the period. */
    suspend fun topSongsOfArtist(artist: String, from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        stats(
            d,
            "SELECT mediaId, MAX(title), MAX(artist), COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE startedAt >= ? AND startedAt < ? AND artist = ? GROUP BY mediaId ORDER BY c DESC, l DESC LIMIT ?",
            arrayOf(from.toString(), to.toString(), artist, n.toString()),
        )
    }

    suspend fun topArtists(from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        stats(
            d,
            "SELECT artist, artist, artist, COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE startedAt >= ? AND startedAt < ? AND artist != '' GROUP BY artist ORDER BY c DESC, l DESC LIMIT ?",
            args(from, to, n.toLong()),
        )
    }

    /** Listened milliseconds per local hour of the day (24 slots), by when each play started. */
    suspend fun hourHistogram(from: Long, to: Long): LongArray = query(LongArray(24)) { d ->
        val out = LongArray(24)
        val cal = Calendar.getInstance()
        d.rawQuery("SELECT startedAt, listenedMs FROM plays WHERE startedAt >= ? AND startedAt < ?", args(from, to)).use { c ->
            while (c.moveToNext()) {
                cal.timeInMillis = c.getLong(0)
                val h = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
                out[h] += c.getLong(1).coerceAtLeast(1L)
            }
        }
        out
    }

    /** v2.3.0 R4: listened milliseconds per local calendar month (12 slots, 0 = January), by when each play started. */
    suspend fun monthHistogram(from: Long, to: Long): LongArray = query(LongArray(12)) { d ->
        val out = LongArray(12)
        val cal = Calendar.getInstance()
        d.rawQuery("SELECT startedAt, listenedMs FROM plays WHERE startedAt >= ? AND startedAt < ?", args(from, to)).use { c ->
            while (c.moveToNext()) {
                cal.timeInMillis = c.getLong(0)
                val m = cal.get(Calendar.MONTH).coerceIn(0, 11)
                out[m] += c.getLong(1).coerceAtLeast(1L)
            }
        }
        out
    }

    /** v2.3.0 R4: the local calendar years holding at least one play, the newest first (one indexed probe per year). */
    suspend fun yearsWithPlays(): List<Int> = query(emptyList()) { d ->
        var lo = 0L
        var hi = 0L
        d.rawQuery("SELECT MIN(startedAt), MAX(startedAt) FROM plays", arrayOf<String>()).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) {
                lo = c.getLong(0)
                hi = c.getLong(1)
            }
        }
        val out = ArrayList<Int>()
        if (lo <= 0L || hi < lo) return@query out
        val cal = Calendar.getInstance()
        cal.timeInMillis = lo
        val first = cal.get(Calendar.YEAR)
        cal.timeInMillis = hi
        val last = cal.get(Calendar.YEAR)
        var y = last
        while (y >= first && last - y < 200) {
            cal.clear()
            cal.set(y, 0, 1, 0, 0, 0)
            val from = cal.timeInMillis
            cal.clear()
            cal.set(y + 1, 0, 1, 0, 0, 0)
            val to = cal.timeInMillis
            d.rawQuery("SELECT 1 FROM plays WHERE startedAt >= ? AND startedAt < ? LIMIT 1", args(from, to)).use { c ->
                if (c.moveToFirst()) out += y
            }
            y--
        }
        out
    }

    /** Albums heard for the very first time inside the period, the most played first (plays counted up to [to]). */
    suspend fun discoveries(from: Long, to: Long, n: Int): List<HistoryStat> = query(emptyList()) { d ->
        // v2.14.0: MIN() has no column affinity, so the bound TEXT args must be cast or the HAVING is always false.
        stats(
            d,
            "SELECT albumKey, MAX(album), MAX(artist), COUNT(*) AS c, SUM(listenedMs) AS l FROM plays " +
                "WHERE albumKey != '' AND startedAt < ? " +
                "GROUP BY albumKey HAVING MIN(startedAt) >= CAST(? AS INTEGER) AND MIN(startedAt) < CAST(? AS INTEGER) " +
                "ORDER BY c DESC, l DESC LIMIT ?",
            args(to, from, to, n.toLong()),
        )
    }

    /** When the very first play was recorded (0 when there is none). */
    suspend fun firstPlay(): Long = query(0L) { d ->
        d.rawQuery("SELECT MIN(startedAt) FROM plays", arrayOf<String>()).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }

    /** Plays per album key over all time, for the record wear (cached by the caller, refreshed on [version]). */
    suspend fun albumPlayCounts(): Map<String, Int> = query(emptyMap()) { d ->
        val out = HashMap<String, Int>()
        d.rawQuery("SELECT albumKey, COUNT(*) FROM plays WHERE albumKey != '' GROUP BY albumKey", arrayOf<String>()).use { c ->
            while (c.moveToNext()) out[c.getString(0) ?: ""] = c.getInt(1)
        }
        out
    }

    /** v2.2.0: the last play of every album (album key to its start), for The Monday Selection. */
    suspend fun albumLastPlayed(): Map<String, Long> = query(emptyMap()) { d ->
        val out = HashMap<String, Long>()
        d.rawQuery("SELECT albumKey, MAX(startedAt) FROM plays WHERE albumKey != '' GROUP BY albumKey", arrayOf<String>()).use { c ->
            while (c.moveToNext()) out[c.getString(0) ?: ""] = c.getLong(1)
        }
        out
    }

    /** v2.2.0: when the album's [n]th recorded play started (0 when the history holds fewer plays). */
    suspend fun nthPlayAt(albumKey: String, n: Int): Long = query(0L) { d ->
        if (n < 1) return@query 0L
        d.rawQuery(
            "SELECT startedAt FROM plays WHERE albumKey = ? ORDER BY startedAt LIMIT 1 OFFSET ?",
            arrayOf(albumKey, (n - 1).toString()),
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    /**
     * 2.15.0: [nthPlayAt] for many albums in one query (album key to the wanted n, n >= 1). Keys whose history holds
     * fewer plays are absent from the result. Null when the query fails, so the caller can fall back per album.
     */
    suspend fun nthPlaysAt(want: Map<String, Int>): Map<String, Long>? {
        val wanted = want.filterValues { it >= 1 }
        if (wanted.isEmpty()) return emptyMap()
        val maxN = wanted.values.max()
        return query<Map<String, Long>?>(null) { d ->
            val out = HashMap<String, Long>()
            d.rawQuery(
                "SELECT albumKey, startedAt, rn FROM (" +
                    "SELECT albumKey, startedAt, ROW_NUMBER() OVER (PARTITION BY albumKey ORDER BY startedAt) AS rn " +
                    "FROM plays WHERE albumKey != '') WHERE rn <= ?",
                arrayOf(maxN.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0) ?: continue
                    if (wanted[key] == c.getInt(2)) out[key] = c.getLong(1)
                }
            }
            out
        }
    }

    /** One album's plays over all time. */
    suspend fun playCount(albumKey: String): Int = query(0) { d ->
        d.rawQuery("SELECT COUNT(*) FROM plays WHERE albumKey = ?", arrayOf(albumKey)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun args(vararg v: Long): Array<String> = Array(v.size) { v[it].toString() }

    private fun stats(d: SQLiteDatabase, sql: String, a: Array<String>): List<HistoryStat> {
        val out = ArrayList<HistoryStat>()
        d.rawQuery(sql, a).use { c ->
            while (c.moveToNext()) {
                out += HistoryStat(
                    key = c.getString(0) ?: "",
                    title = c.getString(1) ?: "",
                    artist = c.getString(2) ?: "",
                    plays = c.getInt(3),
                    listenedMs = c.getLong(4),
                )
            }
        }
        return out
    }

    private suspend fun <T> query(fallback: T, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val d = runCatching { helper?.readableDatabase }.getOrNull()
        if (d == null) fallback else runCatching { block(d) }.getOrDefault(fallback)
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE plays (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "mediaId TEXT NOT NULL, " +
                    "title TEXT NOT NULL DEFAULT '', " +
                    "artist TEXT NOT NULL DEFAULT '', " +
                    "album TEXT NOT NULL DEFAULT '', " +
                    "albumKey TEXT NOT NULL DEFAULT '', " +
                    "startedAt INTEGER NOT NULL, " +
                    "listenedMs INTEGER NOT NULL DEFAULT 0, " +
                    "durationMs INTEGER NOT NULL DEFAULT 0, " +
                    "completed INTEGER NOT NULL DEFAULT 0, " +
                    "bitPerfect INTEGER NOT NULL DEFAULT 0, " +
                    "format TEXT NOT NULL DEFAULT '', " +
                    "sampleRate INTEGER NOT NULL DEFAULT 0, " +
                    "bitDepth INTEGER NOT NULL DEFAULT 0, " +
                    "output TEXT NOT NULL DEFAULT '')",
            )
            db.execSQL("CREATE INDEX plays_started ON plays(startedAt)")
            db.execSQL("CREATE INDEX plays_album ON plays(albumKey)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}

/**
 * v0.9 B: the Ondelune Year plays its songs through the ordinary player. While it does, it "beats" here: the
 * service multiplies the Android path's gain by [effectiveGain] (never above 1, so never louder than the
 * listener's own volume; Direct is never touched) and keeps these songs out of the statistics and the history.
 * If the year stops beating (closed, crashed), everything returns to normal within three seconds.
 */
object RecapAudio {
    @Volatile
    var gain: Float = 1f

    @Volatile
    private var heartbeat = 0L

    fun beat() {
        heartbeat = SystemClock.elapsedRealtime()
    }

    fun end() {
        heartbeat = 0L
        gain = 1f
    }

    fun isActive(): Boolean {
        val h = heartbeat
        return h != 0L && SystemClock.elapsedRealtime() - h < 3000L
    }

    fun effectiveGain(): Float = if (isActive()) gain.coerceIn(0f, 1f) else 1f
}

/**
 * v0.9 B: records plays from the playback service. [tick] is called every 100 ms on the main thread and only
 * counts time while the player is really playing (pause-aware); a play is written once it counts and updated
 * on track end, skip or stop (and every 30 s meanwhile, so a killed process loses little). Never blocks the
 * main thread: every database write runs on [ListenHistory.writer].
 */
class HistoryRecorder(context: Context) {
    init {
        ListenHistory.init(context)
    }

    private class Pending(
        val mediaId: String,
        val title: String,
        val artist: String,
        val album: String,
        val albumKey: String,
    ) {
        @Volatile
        var rowId = -1L
        var startedAt = 0L
        var listenedMs = 0L
        var durationMs = 0L
        var counted = false
        var savedAt = 0L
        var format = ""
        var sampleRate = 0
        var bitDepth = 0
        var bitPerfect = false
        var output = ""
    }

    private var cur: Pending? = null

    /** A track change: the previous play ends ([reason] AUTO or REPEAT means it played to its end). */
    fun onTransition(item: MediaItem?, reason: Int) {
        val natural = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        finish(natural)
        cur = if (item == null || RecapAudio.isActive()) null else pendingFor(item)
    }

    /** The queue reached its end: the last play completed. */
    fun onEnded() = finish(true)

    /** The service stops. */
    fun onStop() = finish(false)

    /** Kept across a player rebuild (the same song goes on in a new player); see [attach]. */
    fun detach(): Any? {
        val p = cur
        cur = null
        return p
    }

    fun attach(kept: Any?) {
        val p = kept as? Pending ?: return
        val now = cur
        if (now != null && now !== p && now.mediaId != p.mediaId) finish(false)
        cur = p
    }

    fun tick(player: Player, dtMs: Long) {
        if (RecapAudio.isActive()) return
        if (!player.isPlaying) return
        val item = player.currentMediaItem ?: return
        var p = cur
        if (p == null || p.mediaId != item.mediaId) {
            if (p != null) finish(false)
            p = pendingFor(item)
            cur = p
        }
        if (p.startedAt == 0L) p.startedAt = System.currentTimeMillis()
        p.listenedMs += dtMs
        val d = player.duration
        if (d > 0L) p.durationMs = d
        // The format probe lands a moment after a track change; read it once this song has played a little.
        if (p.listenedMs >= 2000L) {
            val f = AudioBus.track.value
            if (f != null) {
                p.format = f.codecName
                p.sampleRate = f.sampleRate ?: 0
                p.bitDepth = f.bitsPerSample ?: 0
            }
            val s = AudioBus.status.value
            p.bitPerfect = s.directActive
            p.output = s.deviceName
        }
        val threshold = if (p.durationMs > 0L) minOf(30_000L, p.durationMs / 2) else 30_000L
        if (!p.counted && p.listenedMs >= threshold) {
            p.counted = true
            p.savedAt = p.listenedMs
            val row = rowOf(p, completed = false, insert = true)
            val holder = p
            ListenHistory.writer.execute {
                holder.rowId = ListenHistory.insertNow(row)
                ListenHistory.bump()
            }
        } else if (p.counted && p.listenedMs - p.savedAt >= 30_000L) {
            p.savedAt = p.listenedMs
            save(p, false)
        }
    }

    private fun finish(completed: Boolean) {
        val p = cur ?: return
        cur = null
        if (p.counted) save(p, completed)
    }

    private fun save(p: Pending, completed: Boolean) {
        val row = rowOf(p, completed, insert = false)
        ListenHistory.writer.execute {
            ListenHistory.updateNow(p.rowId, row)
            ListenHistory.bump()
        }
    }

    private fun pendingFor(item: MediaItem): Pending {
        val md = item.mediaMetadata
        return Pending(
            mediaId = item.mediaId,
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            album = md.albumTitle?.toString() ?: "",
            albumKey = albumKeyOf(item),
        )
    }

    private fun rowOf(p: Pending, completed: Boolean, insert: Boolean): ContentValues {
        val v = ContentValues()
        if (insert) {
            v.put("mediaId", p.mediaId)
            v.put("title", p.title)
            v.put("artist", p.artist)
            v.put("album", p.album)
            v.put("albumKey", p.albumKey)
            v.put("startedAt", if (p.startedAt > 0L) p.startedAt else System.currentTimeMillis())
        }
        v.put("listenedMs", p.listenedMs)
        v.put("durationMs", p.durationMs)
        v.put("completed", if (completed) 1 else 0)
        v.put("bitPerfect", if (p.bitPerfect) 1 else 0)
        v.put("format", p.format)
        v.put("sampleRate", p.sampleRate)
        v.put("bitDepth", p.bitDepth)
        v.put("output", p.output)
        return v
    }

    companion object {
        /**
         * An album's key: the MediaStore album id (from the artwork address every Ondelune item carries), else
         * "t:" + album + "|" + artist in lower case.
         */
        fun albumKeyOf(item: MediaItem): String {
            val art = item.mediaMetadata.artworkUri
            if (art != null && art.pathSegments.size == 2 && art.pathSegments[0] == "album") {
                val id = art.pathSegments[1].toLongOrNull()
                if (id != null) return id.toString()
            }
            val album = item.mediaMetadata.albumTitle?.toString()?.trim() ?: ""
            if (album.isEmpty()) return ""
            val artist = (item.mediaMetadata.albumArtist ?: item.mediaMetadata.artist)?.toString()?.trim() ?: ""
            return "t:" + album.lowercase() + "|" + artist.lowercase()
        }
    }
}
