package com.ondelune.player.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.ondelune.player.library.toMediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v2.12.2: the last queue, kept on the phone so playback can start again after the service was stopped
 * (the car switched off and on, the phone cleared the app). Holds the track ids, the song and position,
 * shuffle and repeat, and the shuffle order. Small JSON in the app's files; written off the main thread.
 */
object QueueMemory {
    private const val FILE = "queue_memory.json"
    private const val STATE = "queue_state.json" // 2.15.0: song, position and modes, written on every save
    const val MAX_ITEMS = 50_000 // v2.14.0: whole-library "Shuffle all" queues are kept too

    /** A saved queue: track ids in queue order, the current one, where in it, and how it plays. */
    class Saved(
        val ids: List<Long>,
        val index: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
        val order: IntArray?,
    )

    /** A restored queue, ready for the player (missing songs dropped, positions adjusted). */
    class Restored(
        val items: List<MediaItem>,
        val index: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
        val order: IntArray?,
    )

    private val lock = Any()
    private var lastHash: Int? = null // 2.15.0: the song list last written in this process

    /** The shuffle play order of the player's queue (every index once), or null when it cannot be read. */
    fun shuffleOrderOf(p: Player): IntArray? {
        val tl = p.currentTimeline
        val n = tl.windowCount
        if (n == 0 || n != p.mediaItemCount) return null
        val out = IntArray(n)
        var i = tl.getFirstWindowIndex(true)
        var k = 0
        while (i != C.INDEX_UNSET && k < n) {
            out[k++] = i
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        if (k != n) return null
        val seen = BooleanArray(n)
        for (v in out) {
            if (v < 0 || v >= n || seen[v]) return null
            seen[v] = true
        }
        return out
    }

    /** Captures the player's queue on the main thread; null when there is nothing worth keeping. */
    fun capture(p: Player): Saved? {
        val n = p.mediaItemCount
        if (n == 0 || n > MAX_ITEMS) return null
        val ids = ArrayList<Long>(n)
        for (i in 0 until n) {
            val id = p.getMediaItemAt(i).mediaId.toLongOrNull() ?: return null
            ids += id
        }
        val ended = p.playbackState == Player.STATE_ENDED
        // 2.16.0: a finished queue is kept from the first song of its play order (it replays from the start, not just its last song).
        val first = p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled).let { if (it == C.INDEX_UNSET) 0 else it }
        val index = (if (ended) first else p.currentMediaItemIndex).coerceIn(0, n - 1)
        val pos = if (ended) 0L else p.currentPosition.coerceAtLeast(0L)
        return Saved(ids, index, pos, p.shuffleModeEnabled, p.repeatMode, if (p.shuffleModeEnabled) shuffleOrderOf(p) else null)
    }

    /** Writes a captured queue (call off the main thread). */
    fun write(context: Context, s: Saved) {
        // 2.15.0: the song list (up to 50,000 ids) is rewritten only when the queue or its shuffle order changed;
        // the 15-second tick only rewrites the small state file (song, position, modes).
        val h = 31 * s.ids.hashCode() + (s.order?.contentHashCode() ?: 0)
        synchronized(lock) {
            runCatching {
                val f = File(context.filesDir, FILE)
                if (h != lastHash || !f.exists()) {
                    val o = JSONObject()
                    o.put("v", 1)
                    o.put("h", h)
                    o.put("ids", JSONArray().apply { s.ids.forEach { put(it) } })
                    o.put("index", s.index)
                    o.put("pos", s.positionMs)
                    o.put("shuffle", s.shuffle)
                    o.put("repeat", s.repeat)
                    val order = s.order
                    if (order != null) o.put("order", JSONArray().apply { order.forEach { put(it) } })
                    safeWrite(context, FILE, o.toString())
                    lastHash = h
                }
                val st = JSONObject()
                st.put("h", h)
                st.put("index", s.index)
                st.put("pos", s.positionMs)
                st.put("shuffle", s.shuffle)
                st.put("repeat", s.repeat)
                safeWrite(context, STATE, st.toString())
            }
        }
    }

    /** Writes a file so a power cut leaves either the old or the new one (flushed to the disk before the swap). */
    private fun safeWrite(context: Context, name: String, text: String) {
        val f = File(context.filesDir, name)
        val tmp = File(context.filesDir, "$name.tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    /** v2.14.0: forgets the saved queue (a queue that cannot be kept must not resume an older one). */
    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { File(context.filesDir, FILE).delete() }
            runCatching { File(context.filesDir, STATE).delete() }
            lastHash = null
        }
    }

    /** 2.16.0: a saved queue file exists (cheap; no parsing), so a media-button Play has something to resume. */
    fun hasSaved(context: Context): Boolean = runCatching { File(context.filesDir, FILE).length() > 0L }.getOrDefault(false)

    /** Reads the saved queue (off the main thread); null when there is none. */
    fun read(context: Context): Saved? = synchronized(lock) {
        runCatching {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return@runCatching null
            val o = JSONObject(f.readText())
            val a = o.getJSONArray("ids")
            val ids = ArrayList<Long>(a.length())
            for (i in 0 until a.length()) ids += a.getLong(i)
            val ord = o.optJSONArray("order")
            val order = if (ord != null && ord.length() == ids.size) IntArray(ord.length()) { ord.getInt(it) } else null
            // 2.15.0: the newer state file wins when it belongs to this song list.
            val st = runCatching {
                val sf = File(context.filesDir, STATE)
                if (sf.exists()) JSONObject(sf.readText()) else null
            }.getOrNull()
            val src = if (st != null && o.has("h") && st.optInt("h") == o.optInt("h")) st else o
            Saved(ids, src.optInt("index", 0), src.optLong("pos", 0L), src.optBoolean("shuffle", false), src.optInt("repeat", Player.REPEAT_MODE_OFF), order)
        }.getOrNull()
    }

    /**
     * Rebuilds the saved queue from the library (off the main thread). Songs that are gone are dropped; if the
     * saved song is gone, the queue starts at the next one that still exists, from its beginning.
     */
    fun restore(context: Context): Restored? {
        val s = read(context) ?: return null
        val lib = CarLibrary.library(context) ?: return null
        val keep = ArrayList<Int>(s.ids.size) // old index of each kept song
        val items = ArrayList<MediaItem>(s.ids.size)
        s.ids.forEachIndexed { i, id ->
            val t = lib.byId[id]
            if (t != null) {
                keep += i
                items += t.toMediaItem()
            }
        }
        if (items.isEmpty()) return null
        val oldIndex = s.index.coerceIn(0, s.ids.size - 1)
        var newIndex = keep.indexOf(oldIndex)
        var pos = s.positionMs
        if (newIndex < 0) {
            newIndex = keep.indexOfFirst { it > oldIndex }.let { if (it < 0) 0 else it }
            pos = 0L
        }
        // The shuffle order survives only when every song is still there (else a fresh one is made).
        val order = if (keep.size == s.ids.size) s.order else null
        return Restored(items, newIndex, pos, s.shuffle, s.repeat, order)
    }
}
