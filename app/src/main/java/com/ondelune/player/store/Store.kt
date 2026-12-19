package com.ondelune.player.store

import android.content.Context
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

    private lateinit var dir: File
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
    private val dirty = HashSet<String>()
    private var loaded = false
    private var saveJob: Job? = null

    fun init(context: Context) {
        synchronized(lock) {
            if (loaded) return
            dir = context.filesDir
            runCatching { readMain(read(MAIN)) }
            runCatching { readStats(read(STATS)) }
            runCatching { readMoods(read(MOODS)) }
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
            if (i >= 0) playlists[i] = p else playlists += p
        }
        markDirty(MAIN)
    }

    fun addToPlaylist(id: String, trackIds: List<Long>) {
        synchronized(lock) {
            val i = playlists.indexOfFirst { it.id == id }
            if (i < 0) return
            val p = playlists[i]
            playlists[i] = p.copy(trackIds = p.trackIds + trackIds.filter { it !in p.trackIds })
        }
        markDirty(MAIN)
    }

    fun deletePlaylist(id: String) {
        synchronized(lock) { playlists.removeAll { it.id == id } }
        markDirty(MAIN)
    }

    // ---------- Smart lists ----------

    fun smartLists(): List<SmartList> = synchronized(lock) { smartLists.toList() }

    fun saveSmartList(s: SmartList) {
        synchronized(lock) {
            val i = smartLists.indexOfFirst { it.id == s.id }
            if (i >= 0) smartLists[i] = s else smartLists += s
        }
        markDirty(MAIN)
    }

    fun deleteSmartList(id: String) {
        synchronized(lock) { smartLists.removeAll { it.id == id } }
        markDirty(MAIN)
    }

    // ---------- Favourites ----------

    fun isFavourite(id: Long): Boolean = synchronized(lock) { id in favourites }

    fun favourites(): Set<Long> = synchronized(lock) { favourites.toSet() }

    fun toggleFavourite(id: Long): Boolean {
        val now = synchronized(lock) {
            if (id in favourites) {
                favourites.remove(id)
                false
            } else {
                favourites.add(id)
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

    fun moodCount(): Int = synchronized(lock) { moods.count { !it.value.failed } }

    fun putMood(id: Long, f: MoodFeatures) {
        synchronized(lock) { moods[id] = f }
        markDirty(MOODS, bumpUi = false)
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
        markDirty(MAIN)
    }

    fun clearRecentSearches() {
        synchronized(lock) { recentSearches.clear() }
        markDirty(MAIN)
    }

    fun coachSeen(key: String): Boolean = synchronized(lock) { key in coachSeen }

    fun markCoach(key: String) {
        synchronized(lock) { coachSeen += key }
        markDirty(MAIN, bumpUi = false)
    }

    fun resetCoach() {
        synchronized(lock) { coachSeen.clear() }
        markDirty(MAIN)
    }

    // ---------- Backup ----------

    fun exportAll(): JSONObject {
        val (main, st, mo) = synchronized(lock) { Triple(mainJson(), statsJson(), moodsJson()) }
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
            }
    }

    fun importAll(o: JSONObject): Boolean {
        if (o.optString("app") != "Ondelune") return false
        synchronized(lock) {
            o.optJSONObject("store")?.let { readMain(it) }
            o.optJSONObject("stats")?.let { readStats(it) }
            o.optJSONObject("moods")?.let { readMoods(it) }
            dirty += MAIN
            dirty += STATS
            dirty += MOODS
        }
        o.optJSONObject("prefs")?.let { Prefs.importJson(it) }
        // v0.9.5 T5: merged, never replaced; backups without the key are left as they are.
        o.optJSONArray("listenHistory")?.let { arr ->
            runCatching { com.ondelune.player.history.ListenHistory.mergeJsonBlocking(arr) }
        }
        EqEngine.update(eq())
        flush()
        bump()
        return true
    }

    // ---------- Persistence ----------

    private fun bump() {
        _version.value = _version.value + 1
    }

    private fun markDirty(part: String, bumpUi: Boolean = true) {
        synchronized(lock) { dirty += part }
        if (bumpUi) bump()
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
                if (MAIN in dirty) out[MAIN] = mainJson().toString()
                if (STATS in dirty) out[STATS] = statsJson().toString()
                if (MOODS in dirty) out[MOODS] = moodsJson().toString()
                dirty.clear()
                out
            }
            for ((name, text) in pending) {
                runCatching {
                    val tmp = File(dir, "$name.tmp")
                    tmp.writeText(text)
                    val target = File(dir, name)
                    if (!tmp.renameTo(target)) {
                        target.writeText(text)
                        tmp.delete()
                    }
                }
            }
        }
    }

    private fun read(name: String): JSONObject? {
        val f = File(dir, name)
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
        return JSONObject()
            .put("playlists", pl).put("smartLists", sl).put("favourites", fav)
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
