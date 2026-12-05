package com.ondelune.player.lyrics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.ondelune.player.Prefs
import com.ondelune.player.library.Saf
import com.ondelune.player.library.Track
import com.ondelune.player.library.normalize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LyricLine(val timeMs: Long, val text: String)

data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String) {
    /** Index of the line playing at [positionMs], or -1. */
    fun indexAt(positionMs: Long): Int {
        if (!synced || lines.isEmpty()) return -1
        var lo = 0
        var hi = lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }
}

/** Sidecar .lrc/.txt files first, then the cache, then LRCLIB on unmetered networks. */
object LyricsRepo {
    private const val USER_AGENT = "Ondelune/0.3 (https://github.com/jangrahimanshu417-ctrl/Ondelune)"
    private val timeTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    @Volatile
    private var textIndex: Map<Long, List<Pair<String, String>>>? = null

    fun cacheDir(context: Context): File = File(context.filesDir, "lyrics").apply { mkdirs() }

    suspend fun load(context: Context, track: Track): Lyrics? = withContext(Dispatchers.IO) {
        val cached = File(cacheDir(context), "${track.id}.lrc")
        val side = sidecarText(context, track)
        if (side != null) {
            if (!cached.exists()) {
                runCatching { cached.writeText(side) }
                textIndex = null
            }
            return@withContext parse(side, "Next to the file")
        }
        if (cached.exists()) {
            val text = runCatching { cached.readText() }.getOrNull()
            if (!text.isNullOrBlank()) return@withContext parse(text, "Saved")
        }
        val miss = File(cacheDir(context), "${track.id}.none")
        if (miss.exists() && System.currentTimeMillis() - miss.lastModified() < 7L * 86_400_000L) return@withContext null
        if (!Prefs.lyricsOnline || !isUnmetered(context)) return@withContext null
        val fetched = fetchLrclib(track)
        if (fetched == null) {
            runCatching { miss.writeText("") }
            return@withContext null
        }
        runCatching { cached.writeText(fetched) }
        textIndex = null
        parse(fetched, "LRCLIB")
    }

    private fun sidecarText(context: Context, track: Track): String? {
        val base = track.fileName.substringBeforeLast('.')
        val order = if (Prefs.preferLrc) listOf("lrc", "txt") else listOf("txt", "lrc")
        val dir = track.path?.let { File(it).parentFile }
        for (ext in order) {
            val name = "$base.$ext"
            if (dir != null) {
                val f = File(dir, name)
                val text = runCatching { if (f.canRead()) f.readText() else null }.getOrNull()
                if (!text.isNullOrBlank()) return text
            }
            val bytes = Saf.readSibling(context, track, name, 512 * 1024)
            if (bytes != null) {
                val text = String(bytes, Charsets.UTF_8)
                if (text.isNotBlank()) return text
            }
        }
        return null
    }

    fun parse(text: String, source: String): Lyrics {
        val timed = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        for (raw in text.lineSequence()) {
            val matches = timeTag.findAll(raw).toList()
            val body = raw.replace(timeTag, "").trim()
            if (matches.isEmpty()) {
                if (raw.trim().startsWith("[") && raw.trim().endsWith("]")) continue
                plain += LyricLine(0L, raw.trim())
                continue
            }
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracStr = m.groupValues[3]
                val frac = when (fracStr.length) {
                    0 -> 0L
                    1 -> fracStr.toLong() * 100
                    2 -> fracStr.toLong() * 10
                    else -> fracStr.take(3).toLong()
                }
                timed += LyricLine(min * 60_000 + sec * 1000 + frac, body)
            }
        }
        return if (timed.isNotEmpty()) {
            Lyrics(timed.sortedBy { it.timeMs }, synced = true, source = source)
        } else {
            Lyrics(plain.dropWhile { it.text.isEmpty() }, synced = false, source = source)
        }
    }

    private fun fetchLrclib(track: Track): String? = runCatching {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = "https://lrclib.net/api/get?artist_name=${enc(track.artist)}&track_name=${enc(track.title)}" +
            "&album_name=${enc(track.album)}&duration=${track.durationMs / 1000}"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.instanceFollowRedirects = true
        try {
            if (conn.responseCode != 200) return@runCatching null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            val synced = if (o.isNull("syncedLyrics")) "" else o.optString("syncedLyrics")
            val plain = if (o.isNull("plainLyrics")) "" else o.optString("plainLyrics")
            when {
                synced.isNotBlank() -> synced
                plain.isNotBlank() -> plain
                else -> null
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    fun isUnmetered(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** All cached lyric lines, as (original, normalised) pairs, for search. */
    fun cachedTexts(context: Context): Map<Long, List<Pair<String, String>>> {
        textIndex?.let { return it }
        val out = HashMap<Long, List<Pair<String, String>>>()
        val files = cacheDir(context).listFiles() ?: emptyArray()
        for (f in files) {
            if (f.extension != "lrc") continue
            val id = f.nameWithoutExtension.toLongOrNull() ?: continue
            val lyr = runCatching { parse(f.readText(), "Saved") }.getOrNull() ?: continue
            out[id] = lyr.lines.filter { it.text.isNotBlank() }.map { it.text to normalize(it.text) }
        }
        textIndex = out
        return out
    }

    fun clearCache(context: Context) {
        cacheDir(context).listFiles()?.forEach { it.delete() }
        textIndex = null
    }
}
