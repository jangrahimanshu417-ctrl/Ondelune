package com.ondelune.player.store

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import com.ondelune.player.Prefs
import com.ondelune.player.audio.EqEngine
import com.ondelune.player.audio.EqSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A small JSON store in filesDir: playlists, smart lists, play statistics, favourites,
 * mood features, EQ and a few settings. Saves are debounced and atomic (temp file, then rename).
 */
object Store {
    private const val MAIN = "store.json"
    private const val STATS = "stats.json"
    private const val MOODS = "moods.json"
    private const val UNREADABLE = "store.unreadable"
    /** 2.16.0: owned by PlaylistAutoImport and MoodWorker; carried in backups from here. */
    private const val PLAYLIST_AUTO = "playlist_auto.json"
    private const val MOOD_RETRIES = "ondelune_mood_retries"

    private lateinit var dir: File
    /** 2.6.0: for the library audit history in backups. */
    @Volatile private var appContext: Context? = null
    private val lock = Any()
    private val writeLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    private val playlists = ArrayList<Playlist>()
    private val smartLists = ArrayList<SmartList>()
    private val favourites = LinkedHashSet<Long>()
    private val stats = HashMap<Long, TrackStats>()
    private val moods = HashMap<Long, MoodFeatures>()
    private var eq = EqSettings()
    private val eqPresets = LinkedHashMap<String, List<Float>>()
    private val recentSearches = ArrayList<String>()
    private val coachSeen = HashSet<String>()
    /**
     * 2.6.0: deletion records ("tombstones"), key -> time deleted, so a restore never brings back what was removed:
     * "p:<playlist id>", "s:<smart list id>", "f:<track id>" (favourite), "e:<playlist id>:<track id>" (a playlist entry).
     * Re-adding an item clears its record. Saved in store.json and carried in every backup.
     */
    private val deleted = HashMap<String, Long>()
    private val dirty = HashSet<String>()
    private var loaded = false
    private var mainUnreadable = false
    @Volatile private var markFile: File? = null
    @Volatile private var emptyAtStart = false

    /** 2.6.0 B4c: true when this run started with no playlists, smart lists or favourites (a new install). */
    val wasEmptyAtStart: Boolean get() = emptyAtStart
    private var saveJob: Job? = null

    fun init(context: Context) {
        synchronized(lock) {
            if (loaded) return
            dir = context.filesDir
            appContext = context.applicationContext
            // 2.6.0 B3: a store.json that exists but cannot be read is remembered, so no automatic backup replaces a
            // good one with the empty store until a restore puts the data back.
            // The mark is a file, so it outlives this process (the next flush rewrites store.json); the unreadable
            // file itself is kept beside it as store.json.unreadable.
            val bad = !runCatching {
                val o = read(MAIN)
                if (o == null && File(dir, MAIN).exists()) error("store.json unreadable")
                readMain(o)
            }.isSuccess
            // In noBackupFilesDir: Android's own backup must never carry this install's mark to another one.
            val mark = File(context.noBackupFilesDir, UNREADABLE)
            markFile = mark
            if (bad) {
                // The mark first and on its own: the copy reads the same file and may fail the same way.
                runCatching { mark.writeText(System.currentTimeMillis().toString()) }
                runCatching { File(dir, MAIN).copyTo(File(dir, "$MAIN.unreadable"), overwrite = true) }
            }
            mainUnreadable = bad || mark.exists()
            // 2.6.0 B4c: judged before anything (e.g. playlist files found on the phone) is added in this run.
            emptyAtStart = playlists.isEmpty() && smartLists.isEmpty() && favourites.isEmpty()
            // 2.14.0: an unreadable stats.json or moods.json is copied aside before the next save can overwrite it.
            if (!runCatching { val o = read(STATS); if (o == null && File(dir, STATS).exists()) error("stats.json unreadable"); readStats(o) }.isSuccess) {
                runCatching { File(dir, STATS).copyTo(File(dir, "$STATS.unreadable"), overwrite = true) }
            }
            if (!runCatching { val o = read(MOODS); if (o == null && File(dir, MOODS).exists()) error("moods.json unreadable"); readMoods(o) }.isSuccess) {
                runCatching { File(dir, MOODS).copyTo(File(dir, "$MOODS.unreadable"), overwrite = true) }
            }
            loaded = true
        }
        EqEngine.update(eq)
    }

    // ---------- Playlists ----------

    fun playlists(): List<Playlist> = synchronized(lock) { playlists.toList() }

    fun playlist(id: String): Playlist? = synchronized(lock) { playlists.firstOrNull { it.id == id } }

    fun createPlaylist(name: String, trackIds: List<Long> = emptyList(), coverPath: String? = null): Playlist {
        val p = Playlist(UUID.randomUUID().toString(), name.ifBlank { "New playlist" }, trackIds, coverPath, System.currentTimeMillis())
        synchronized(lock) { playlists += p }
        markDirty(MAIN)
        return p
    }

    fun savePlaylist(p: Playlist) {
        synchronized(lock) {
            val i = playlists.indexOfFirst { it.id == p.id }
            if (i >= 0) {
                val now = System.currentTimeMillis()
                val kept = p.trackIds.toHashSet()
                for (t in playlists[i].trackIds) if (t !in kept) deleted["e:${p.id}:$t"] = now
            }
            for (t in p.trackIds) deleted.remove("e:${p.id}:$t")
            deleted.remove("p:${p.id}")
            if (i >= 0) playlists[i] = p else playlists += p
        }
        markDirty(MAIN)
    }

    fun addToPlaylist(id: String, trackIds: List<Long>) {
        synchronized(lock) {
            val i = playlists.indexOfFirst { it.id == id }
            if (i < 0) return
            val p = playlists[i]
            for (t in trackIds) deleted.remove("e:$id:$t")
            playlists[i] = p.copy(trackIds = p.trackIds + trackIds.filter { it !in p.trackIds })
        }
        markDirty(MAIN)
    }

    fun deletePlaylist(id: String) {
        synchronized(lock) {
            if (playlists.removeAll { it.id == id }) deleted["p:$id"] = System.currentTimeMillis()
        }
        markDirty(MAIN)
    }

    // ---------- Smart lists ----------

    fun smartLists(): List<SmartList> = synchronized(lock) { smartLists.toList() }

    fun saveSmartList(s: SmartList) {
        synchronized(lock) {
            val i = smartLists.indexOfFirst { it.id == s.id }
            if (i >= 0) smartLists[i] = s else smartLists += s
            deleted.remove("s:${s.id}")
        }
        markDirty(MAIN)
    }

    fun deleteSmartList(id: String) {
        synchronized(lock) {
            if (smartLists.removeAll { it.id == id }) deleted["s:$id"] = System.currentTimeMillis()
        }
        markDirty(MAIN)
    }

    // ---------- Favourites ----------

    fun isFavourite(id: Long): Boolean = synchronized(lock) { id in favourites }

    fun favourites(): Set<Long> = synchronized(lock) { favourites.toSet() }

    fun toggleFavourite(id: Long): Boolean {
        val now = synchronized(lock) {
            if (id in favourites) {
                favourites.remove(id)
                deleted["f:$id"] = System.currentTimeMillis()
                false
            } else {
                favourites.add(id)
                deleted.remove("f:$id")
                true
            }
        }
        markDirty(MAIN)
        return now
    }

    // ---------- Stats ----------

    fun stats(id: Long): TrackStats = synchronized(lock) { stats[id] ?: TrackStats.NONE }

    fun allStats(): Map<Long, TrackStats> = synchronized(lock) { HashMap(stats) }

    private fun editStats(id: Long, f: (TrackStats) -> TrackStats) {
        synchronized(lock) { stats[id] = f(stats[id] ?: TrackStats.NONE) }
        markDirty(STATS)
    }

    fun recordPlay(id: Long) = editStats(id) { it.copy(playCount = it.playCount + 1, lastPlayed = System.currentTimeMillis()) }

    fun recordSkip(id: Long) = editStats(id) { it.copy(skipCount = it.skipCount + 1) }

    fun recordCompleted(id: Long) = editStats(id) { it.copy(completed = it.completed + 1) }

    fun recordReplay(id: Long) = editStats(id) { it.copy(replays = it.replays + 1) }

    // ---------- Moods ----------

    fun mood(id: Long): MoodFeatures? = synchronized(lock) { moods[id] }

    fun hasMood(id: Long): Boolean = synchronized(lock) { moods.containsKey(id) }

    // 2.16.0: tracks the engine gave up on (FAILED) count as listened to as well, as the running count does, so the
    // mood row can reach "Every record has been listened to".
    fun moodCount(): Int = synchronized(lock) { moods.size }

    fun putMood(id: Long, f: MoodFeatures) {
        synchronized(lock) { moods[id] = f }
        markDirty(MOODS, bumpUi = false)
    }

    /** 2.16.0: a broken (deleted) record's mood leaves the counts and the mood features at once. */
    fun forgetMood(id: Long) {
        val removed = synchronized(lock) { moods.remove(id) != null }
        if (removed) markDirty(MOODS)
    }

    // ---------- EQ ----------

    fun eq(): EqSettings = synchronized(lock) { eq }

    fun setEq(s: EqSettings) {
        synchronized(lock) { eq = s }
        EqEngine.update(s)
        markDirty(MAIN)
    }

    fun eqPresets(): Map<String, List<Float>> = synchronized(lock) { LinkedHashMap(eqPresets) }

    fun saveEqPreset(name: String, gains: List<Float>) {
        synchronized(lock) { eqPresets[name] = gains.toList() }
        markDirty(MAIN)
    }

    fun deleteEqPreset(name: String) {
        synchronized(lock) { eqPresets.remove(name) }
        markDirty(MAIN)
    }

    // ---------- Search and coach marks ----------

    fun recentSearches(): List<String> = synchronized(lock) { recentSearches.toList() }

    fun addRecentSearch(q: String) {
        val clean = q.trim()
        if (clean.length < 2) return
        synchronized(lock) {
            recentSearches.removeAll { it.equals(clean, ignoreCase = true) }
            recentSearches.add(0, clean)
            while (recentSearches.size > 8) recentSearches.removeAt(recentSearches.size - 1)
        }
        markDirty(MAIN, backup = false)
    }

    fun clearRecentSearches() {
        synchronized(lock) { recentSearches.clear() }
        markDirty(MAIN, backup = false)
    }

    fun coachSeen(key: String): Boolean = synchronized(lock) { key in coachSeen }

    fun markCoach(key: String) {
        synchronized(lock) { coachSeen += key }
        markDirty(MAIN, bumpUi = false, backup = false)
    }

    fun resetCoach() {
        synchronized(lock) { coachSeen.clear() }
        markDirty(MAIN, backup = false)
    }

    // ---------- Backup ----------

    fun exportAll(): JSONObject {
        val (main, st, mo) = synchronized(lock) { Triple(mainJson(), statsJson(), moodsJson()) }
        val coverPaths = synchronized(lock) { playlists.mapNotNull { it.coverPath } }
        return JSONObject()
            .put("app", "Ondelune")
            .put("format", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("store", main)
            .put("stats", st)
            .put("moods", mo)
            .put("prefs", Prefs.exportJson())
            .also { o ->
                // v0.9.5 T5: the listening history, versioned; older apps simply ignore it.
                runCatching {
                    o.put("listenHistoryVersion", com.ondelune.player.history.ListenHistory.BACKUP_VERSION)
                    o.put("listenHistory", com.ondelune.player.history.ListenHistory.exportJsonBlocking())
                }
                // 2.6.0: the library audit history (filesDir/library_audit.json); older apps ignore it.
                // 2.16.0: the whole saved file: its results stay under "libraryAudit" (what older apps and the backup's
                // counts read), the rest of it under "libraryAuditFile", with the file's time to judge which is newer.
                runCatching {
                    appContext?.let { c ->
                        val af = com.ondelune.player.audio.LibraryAudit.file(c)
                        if (af.isFile) {
                            val root = JSONObject(af.readText())
                            root.optJSONArray("results")?.let { r ->
                                o.put("libraryAudit", r)
                                root.remove("results")
                            }
                            o.put("libraryAuditFile", root)
                            o.put("libraryAuditModified", af.lastModified())
                        }
                    }
                }
                // 2.16.0: which playlist files became which playlists (or were deleted), so a reinstall neither
                // imports them twice nor brings deleted ones back; older apps ignore it.
                runCatching {
                    appContext?.let { c ->
                        val pf = File(c.filesDir, PLAYLIST_AUTO)
                        if (pf.isFile) o.put("playlistAuto", JSONObject(pf.readText()))
                    }
                }
                // 2.16.0: the mood engine's retry counters (attempts "a<id>", last try "t<id>"); older apps ignore it.
                runCatching {
                    appContext?.let { c ->
                        val mr = JSONObject()
                        for ((k, v) in c.getSharedPreferences(MOOD_RETRIES, Context.MODE_PRIVATE).all) {
                            if (v is Int || v is Long) mr.put(k, (v as Number).toLong())
                        }
                        if (mr.length() > 0) o.put("moodRetries", mr)
                    }
                }
                // 2.14.0: the playlists' chosen cover photos (filesDir/covers), by file name; older apps ignore it.
                runCatching {
                    val coversDir = File(dir, "covers").canonicalFile
                    val covers = JSONObject()
                    for (path in coverPaths.distinct()) {
                        runCatching {
                            val f = File(path).canonicalFile
                            if (f.isFile && f.parentFile == coversDir) covers.put(f.name, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                        }
                    }
                    if (covers.length() > 0) o.put("covers", covers)
                }
            }
    }

    /** What a smart restore did, for its one summary line. */
    data class MergeResult(
        val playlistsAdded: Int = 0,
        val favouritesAdded: Int = 0,
        /** Items the backup still had but that were deleted on this phone after the backup was made. */
        val keptDeleted: Int = 0,
        /** Songs in the backup that are not on this phone (left out of playlists and favourites). */
        val songsLeftOut: Int = 0,
    )

    /** Old behaviour kept for callers that only need yes/no: a smart restore with no library check. */
    fun importAll(o: JSONObject): Boolean = mergeImport(o, null) != null

    /**
     * 2.6.0 smart restore: the backup is MERGED into what is on the phone, never replacing it.
     * - Nothing on the phone is removed. Playlists, smart lists and favourites from the backup are added, and a
     *   playlist both sides have gains the backup's extra songs.
     * - Anything deleted on this phone after the backup was made (a deletion record newer than the backup) stays
     *   deleted. The backup's own deletion records are kept, so an older backup restored later cannot bring them back.
     * - [onPhone]: the track ids in this phone's library (null: not known, keep everything). Songs not on the phone
     *   are left out of playlists and favourites; a playlist left empty by that is not added.
     * - Play counts and listening (skips, completions, replays) take the larger value per song, so nothing is
     *   counted twice; mood features keep the phone's unless it has none for that song.
     * Returns null when the file is not an Ondelune backup.
     */
    fun mergeImport(o: JSONObject, onPhone: Set<Long>?): MergeResult? {
        if (o.optString("app") != "Ondelune") return null
        val at = o.optLong("exportedAt", 0L)
        // 2.14.0: a playlist's cover points at its restored file in filesDir/covers, or is dropped (null) when that
        // file is not here, so no dead path is restored.
        // 2.16.0: a cover is written only when a playlist the restore keeps uses it (no orphan files for playlists
        // that stay deleted, are left empty or already have a cover here).
        val coversDir = File(dir, "covers")
        val co = o.optJSONObject("covers")
        fun restoredCover(path: String?): String? {
            if (path == null) return null
            val name = File(path).name
            if (name.isEmpty() || name == "." || name == "..") return null
            val f = File(coversDir, name)
            if (!f.isFile) {
                val data = co?.optString(name)?.takeIf { it.isNotEmpty() } ?: return null
                runCatching {
                    coversDir.mkdirs()
                    val tmp = File(coversDir, ".$name.part")
                    tmp.writeBytes(Base64.decode(data, Base64.DEFAULT))
                    if (!tmp.renameTo(f)) tmp.delete()
                }
            }
            return if (f.isFile) f.absolutePath else null
        }
        val result = synchronized(lock) {
            fun deletedHere(key: String): Boolean = (deleted[key] ?: 0L) > at
            fun onThisPhone(t: Long): Boolean = onPhone == null || t in onPhone
            fun isHere(key: String): Boolean = when {
                key.startsWith("p:") -> playlists.any { it.id == key.substring(2) }
                key.startsWith("s:") -> smartLists.any { it.id == key.substring(2) }
                key.startsWith("f:") -> key.substring(2).toLongOrNull()?.let { it in favourites } ?: false
                key.startsWith("e:") -> {
                    val rest = key.substring(2)
                    val cut = rest.lastIndexOf(':')
                    val t = if (cut > 0) rest.substring(cut + 1).toLongOrNull() else null
                    t != null && playlists.any { it.id == rest.substring(0, cut) && t in it.trackIds }
                }
                else -> false
            }
            val leftOut = HashSet<Long>()
            var plAdded = 0
            var favAdded = 0
            var kept = 0
            val so = o.optJSONObject("store")
            if (so != null) {
                // The backup's deletion records join ours (the later time wins); they never remove what is here, and a
                // record for something that IS here is not taken (it would wrongly mark a live item as deleted).
                so.optJSONObject("deleted")?.let { d ->
                    val keys = d.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val t = d.optLong(k, 0L)
                        if (t <= 0L || t <= (deleted[k] ?: 0L) || isHere(k)) continue
                        deleted[k] = t
                    }
                }
                so.optJSONArray("playlists")?.let { a ->
                    for (i in 0 until a.length()) {
                        val bp = a.optJSONObject(i)?.let { runCatching { Playlist.fromJson(it) }.getOrNull() } ?: continue
                        val j = playlists.indexOfFirst { it.id == bp.id }
                        if (j < 0 && deletedHere("p:${bp.id}")) {
                            kept++
                            continue
                        }
                        val tracks = bp.trackIds.filter { t ->
                            if (!onThisPhone(t)) {
                                leftOut += t
                                false
                            } else !deletedHere("e:${bp.id}:$t")
                        }
                        if (j < 0) {
                            if (tracks.isEmpty() && bp.trackIds.isNotEmpty()) continue
                            val add = tracks.distinct()
                            playlists += bp.copy(trackIds = add, coverPath = restoredCover(bp.coverPath))
                            deleted.remove("p:${bp.id}")
                            for (t in add) deleted.remove("e:${bp.id}:$t")
                            plAdded++
                        } else {
                            var cur = playlists[j]
                            if (cur.coverPath?.let { !File(it).isFile } == true) {
                                cur = cur.copy(coverPath = restoredCover(bp.coverPath) ?: restoredCover(cur.coverPath))
                                playlists[j] = cur
                            }
                            val have = cur.trackIds.toHashSet()
                            val extra = tracks.filter { it !in have }.distinct()
                            if (extra.isNotEmpty()) {
                                playlists[j] = cur.copy(trackIds = cur.trackIds + extra)
                                for (t in extra) deleted.remove("e:${bp.id}:$t")
                            }
                        }
                    }
                }
                so.optJSONArray("smartLists")?.let { a ->
                    for (i in 0 until a.length()) {
                        val bs = a.optJSONObject(i)?.let { runCatching { SmartList.fromJson(it) }.getOrNull() } ?: continue
                        if (smartLists.any { it.id == bs.id }) continue
                        if (deletedHere("s:${bs.id}")) {
                            kept++
                            continue
                        }
                        smartLists += bs
                        deleted.remove("s:${bs.id}")
                    }
                }
                so.optJSONArray("favourites")?.let { a ->
                    for (i in 0 until a.length()) {
                        val t = a.optLong(i, Long.MIN_VALUE)
                        if (t == Long.MIN_VALUE || t in favourites) continue
                        if (!onThisPhone(t)) {
                            leftOut += t
                            continue
                        }
                        if (deletedHere("f:$t")) {
                            kept++
                            continue
                        }
                        favourites += t
                        deleted.remove("f:$t")
                        favAdded++
                    }
                }
                so.optJSONObject("eq")?.let { eq = EqSettings.fromJson(it) }
                so.optJSONObject("eqPresets")?.let { pr ->
                    val keys = pr.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k in eqPresets) continue
                        val arr = pr.optJSONArray(k) ?: continue
                        eqPresets[k] = List(10) { n -> arr.optDouble(n, 0.0).toFloat() }
                    }
                }
                so.optJSONArray("recentSearches")?.let { a ->
                    for (i in 0 until a.length()) {
                        val q = a.optString(i).trim()
                        if (q.length >= 2 && recentSearches.none { it.equals(q, ignoreCase = true) }) recentSearches += q
                    }
                    while (recentSearches.size > 8) recentSearches.removeAt(recentSearches.size - 1)
                }
                so.optJSONArray("coach")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() }?.let { coachSeen += it } }
            }
            o.optJSONObject("stats")?.let { st ->
                val keys = st.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val id = k.toLongOrNull() ?: continue
                    val b = st.optJSONObject(k)?.let { runCatching { TrackStats.fromJson(it) }.getOrNull() } ?: continue
                    val c = stats[id] ?: TrackStats.NONE
                    stats[id] = TrackStats(
                        playCount = maxOf(c.playCount, b.playCount),
                        lastPlayed = maxOf(c.lastPlayed, b.lastPlayed),
                        skipCount = maxOf(c.skipCount, b.skipCount),
                        completed = maxOf(c.completed, b.completed),
                        replays = maxOf(c.replays, b.replays),
                    )
                }
            }
            o.optJSONObject("moods")?.let { mo ->
                val keys = mo.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val id = k.toLongOrNull() ?: continue
                    val b = mo.optJSONObject(k)?.let { runCatching { MoodFeatures.fromJson(it) }.getOrNull() } ?: continue
                    val c = moods[id]
                    if (c == null || (c.failed && !b.failed)) moods[id] = b
                }
            }
            dirty += MAIN
            dirty += STATS
            dirty += MOODS
            clearUnreadableLocked()
            MergeResult(plAdded, favAdded, kept, leftOut.size)
        }
        o.optJSONObject("prefs")?.let { Prefs.importJson(it) }
        // v0.9.5 T5: merged, never replaced; backups without the key are left as they are.
        o.optJSONArray("listenHistory")?.let { arr ->
            runCatching { com.ondelune.player.history.ListenHistory.mergeJsonBlocking(arr) }
        }
        appContext?.let { c ->
            runCatching { restoreAudit(c, o) }
            runCatching { restoreMoodRetries(c, o) }
            runCatching { restorePlaylistAuto(c, o) }
        }
        EqEngine.update(eq())
        flush()
        bump()
        return result
    }

    /**
     * 2.16.0: the library audit results. A 2.16 backup carries the whole file: it is written when it is newer than
     * the one here (or there is none). An older backup carries only the results: merged per file, the newer check
     * wins. Either way the audit then re-reads its file.
     */
    private fun restoreAudit(c: Context, o: JSONObject) {
        val arr = o.optJSONArray("libraryAudit")
        val rest = o.optJSONObject("libraryAuditFile")
        if (arr == null && rest == null) return
        // 2.16.0: under the audit's save lock, so a running audit cannot save over the file before it is re-read.
        com.ondelune.player.audio.LibraryAudit.restoreFile(c) { local -> writeRestoredAudit(local, o, arr, rest) }
    }

    private fun writeRestoredAudit(local: File, o: JSONObject, arr: JSONArray?, rest: JSONObject?): Boolean {
        val root: JSONObject
        var stamp = 0L
        if (rest != null) {
            stamp = o.optLong("libraryAuditModified", o.optLong("exportedAt", 0L))
            if (local.isFile && local.lastModified() >= stamp) return false
            root = JSONObject(rest.toString())
            if (arr != null) root.put("results", arr)
        } else {
            root = runCatching { JSONObject(local.readText()) }.getOrNull() ?: JSONObject().put("version", 1)
            val byUri = LinkedHashMap<String, JSONObject>()
            fun take(a: JSONArray?) {
                if (a == null) return
                for (i in 0 until a.length()) {
                    val r = a.optJSONObject(i) ?: continue
                    val uri = r.optString("uri")
                    if (uri.isEmpty()) continue
                    val cur = byUri[uri]
                    if (cur == null || r.optLong("at") > cur.optLong("at")) byUri[uri] = r
                }
            }
            take(root.optJSONArray("results"))
            val before = byUri.toMap()
            take(arr)
            if (byUri == before) return false
            root.put("results", JSONArray().also { out -> byUri.values.forEach { out.put(it) } })
        }
        local.parentFile?.mkdirs()
        val tmp = File(local.parentFile, local.name + ".restore")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(local)) {
            local.writeText(root.toString())
            tmp.delete()
        }
        if (stamp > 0L) runCatching { local.setLastModified(stamp) }
        return true
    }

    /** 2.16.0: the mood engine's retry counters: per key the larger value (more attempts made, the later try). */
    private fun restoreMoodRetries(c: Context, o: JSONObject) {
        val mr = o.optJSONObject("moodRetries") ?: return
        val sp = c.getSharedPreferences(MOOD_RETRIES, Context.MODE_PRIVATE)
        val have = sp.all
        val e = sp.edit()
        val keys = mr.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = mr.optLong(k, -1L)
            if (v < 0L) continue
            val cur = (have[k] as? Number)?.toLong() ?: -1L
            if (v <= cur) continue
            when {
                k.startsWith("a") && (have[k] == null || have[k] is Int) -> e.putInt(k, v.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                k.startsWith("t") && (have[k] == null || have[k] is Long) -> e.putLong(k, v)
            }
        }
        e.apply()
    }

    /**
     * 2.16.0: the playlist-file import records, merged by PlaylistAutoImport under its own lock (a scan cannot save
     * over it) after the playlists above were restored; it also drops a duplicate of a file this phone already
     * imported before the restore.
     */
    private fun restorePlaylistAuto(c: Context, o: JSONObject) {
        val bk = o.optJSONObject("playlistAuto") ?: return
        com.ondelune.player.playlistio.PlaylistAutoImport.mergeRestored(c, bk.toString())
    }

    // ---------- Persistence ----------

    private fun bump() {
        _version.update { it + 1 } // 2.16.0: atomic; bumps come from the player thread and the main thread
    }

    /** Read-only: true once init() has read the saved files (an automatic backup never runs before that). */
    val isLoaded: Boolean get() = synchronized(lock) { loaded }

    /**
     * 2.6.0 B3: true when the saved playlists file existed but could not be read. Automatic backups pause meanwhile;
     * cleared by a restore, or by [startFresh] when the listener chooses to carry on without one.
     */
    val isMainUnreadable: Boolean get() = synchronized(lock) { mainUnreadable }

    /** The listener chose to keep going with what is on the phone now: automatic backups resume. */
    fun startFresh() {
        synchronized(lock) { clearUnreadableLocked() }
    }

    private fun clearUnreadableLocked() {
        mainUnreadable = false
        runCatching { markFile?.delete() }
    }

    /**
     * [backup]: the change is one a backup must hold (playlists, smart lists, favourites, EQ), so an automatic backup
     * is asked for ~2 minutes later (2.6.0 B3). Recent searches and coach marks pass false.
     */
    private fun markDirty(part: String, bumpUi: Boolean = true, backup: Boolean = part == MAIN) {
        synchronized(lock) { dirty += part }
        if (bumpUi) bump()
        if (backup) appContext?.let { c -> runCatching { com.ondelune.player.ui.AutoBackup.changed(c) } }
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(900)
            flush()
        }
    }

    /** Writes every dirty file now. Safe to call from any thread. */
    fun flush() {
        if (!loaded) return
        // v2.2.0 final: snapshot inside writeLock so a slower, older flush can never overwrite a newer file
        synchronized(writeLock) {
            val pending = synchronized(lock) {
                val out = HashMap<String, String>()
                // 2.14.0: each part on its own, so one bad value (e.g. a NaN) cannot block saving the others.
                if (MAIN in dirty) runCatching { mainJson().toString() }.onSuccess { out[MAIN] = it }
                if (STATS in dirty) runCatching { statsJson().toString() }.onSuccess { out[STATS] = it }
                if (MOODS in dirty) runCatching { moodsJson().toString() }.onSuccess { out[MOODS] = it }
                dirty.removeAll(out.keys)
                out
            }
            for ((name, text) in pending) {
                // 2.14.0: AtomicFile syncs before the rename, so a power cut cannot leave an empty file behind.
                runCatching {
                    val af = AtomicFile(File(dir, name))
                    val stream = af.startWrite()
                    try {
                        stream.write(text.toByteArray(Charsets.UTF_8))
                        af.finishWrite(stream)
                    } catch (e: Exception) {
                        af.failWrite(stream)
                        throw e
                    }
                }
            }
        }
    }

    private fun read(name: String): JSONObject? {
        val f = File(dir, name)
        // 2.14.0: AtomicFile first (it falls back to its own backup); then the plain file, as older versions wrote it.
        runCatching { JSONObject(String(AtomicFile(f).readFully(), Charsets.UTF_8)) }.getOrNull()?.let { return it }
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    private fun mainJson(): JSONObject {
        val pl = JSONArray()
        playlists.forEach { pl.put(it.toJson()) }
        val sl = JSONArray()
        smartLists.forEach { sl.put(it.toJson()) }
        val fav = JSONArray()
        favourites.forEach { fav.put(it) }
        val presets = JSONObject()
        eqPresets.forEach { (k, v) ->
            val arr = JSONArray()
            v.forEach { arr.put(it.toDouble()) }
            presets.put(k, arr)
        }
        val rs = JSONArray()
        recentSearches.forEach { rs.put(it) }
        val coach = JSONArray()
        coachSeen.forEach { coach.put(it) }
        // 2.6.0: deletion records; those older than about 13 months are dropped, and at most 5000 (the newest) kept.
        val cutoff = System.currentTimeMillis() - 400L * 24 * 3600 * 1000
        val del = JSONObject()
        deleted.entries.filter { it.value >= cutoff }.sortedByDescending { it.value }.take(5000).forEach { del.put(it.key, it.value) }
        return JSONObject()
            .put("playlists", pl).put("smartLists", sl).put("favourites", fav).put("deleted", del)
            .put("eq", eq.toJson()).put("eqPresets", presets)
            .put("recentSearches", rs).put("coach", coach)
    }

    private fun readMain(o: JSONObject?) {
        if (o == null) return
        playlists.clear()
        o.optJSONArray("playlists")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { playlists += Playlist.fromJson(it) } }
        smartLists.clear()
        o.optJSONArray("smartLists")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { smartLists += SmartList.fromJson(it) } }
        favourites.clear()
        o.optJSONArray("favourites")?.let { a -> for (i in 0 until a.length()) favourites += a.optLong(i) }
        eq = EqSettings.fromJson(o.optJSONObject("eq"))
        eqPresets.clear()
        o.optJSONObject("eqPresets")?.let { p ->
            val keys = p.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = p.optJSONArray(k) ?: continue
                eqPresets[k] = List(10) { i -> arr.optDouble(i, 0.0).toFloat() }
            }
        }
        recentSearches.clear()
        o.optJSONArray("recentSearches")?.let { a -> for (i in 0 until a.length()) recentSearches += a.optString(i) }
        coachSeen.clear()
        o.optJSONArray("coach")?.let { a -> for (i in 0 until a.length()) coachSeen += a.optString(i) }
        deleted.clear()
        o.optJSONObject("deleted")?.let { d ->
            val keys = d.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val t = d.optLong(k, 0L)
                if (t > 0L) deleted[k] = t
            }
        }
    }

    private fun statsJson(): JSONObject {
        val o = JSONObject()
        stats.forEach { (k, v) -> o.put(k.toString(), v.toJson()) }
        return o
    }

    private fun readStats(o: JSONObject?) {
        if (o == null) return
        stats.clear()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = k.toLongOrNull() ?: continue
            o.optJSONObject(k)?.let { stats[id] = TrackStats.fromJson(it) }
        }
    }

    private fun moodsJson(): JSONObject {
        val o = JSONObject()
        moods.forEach { (k, v) -> o.put(k.toString(), v.toJson()) }
        return o
    }

    private fun readMoods(o: JSONObject?) {
        if (o == null) return
        moods.clear()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = k.toLongOrNull() ?: continue
            o.optJSONObject(k)?.let { moods[id] = MoodFeatures.fromJson(it) }
        }
    }
}
