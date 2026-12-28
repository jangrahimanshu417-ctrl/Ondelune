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

/**
 * Lyrics embedded in the file first (FLAC/Vorbis "LYRICS" or "UNSYNCEDLYRICS", ID3 USLT and SYLT, MP4 ©lyr),
 * then sidecar .lrc/.txt files, then the saved copy, then LRCLIB on unmetered networks.
 */
object LyricsRepo {
    private const val USER_AGENT = "Ondelune/0.3 (https://github.com/jangrahimanshu417-ctrl/Ondelune)"
    private val timeTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    @Volatile
    private var textIndex: Map<Long, List<Pair<String, String>>>? = null

    fun cacheDir(context: Context): File = File(context.filesDir, "lyrics").apply { mkdirs() }

    /** [force] is "Search online": it ignores the recent-miss marker and also searches on metered networks. */
    suspend fun load(context: Context, track: Track, force: Boolean = false): Lyrics? = withContext(Dispatchers.IO) {
        val cached = File(cacheDir(context), "${track.id}.lrc")
        val embedded = runCatching { EmbeddedLyrics.read(context, track) }.getOrNull()?.takeIf { it.isNotBlank() }
        if (embedded != null) {
            val parsed = parse(embedded, "In the file")
            if (parsed.lines.any { it.text.isNotBlank() }) {
                if (!cached.exists()) {
                    runCatching { cached.writeText(embedded) }
                    textIndex = null
                }
                return@withContext parsed
            }
        }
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
            if (!text.isNullOrBlank()) {
                val saved = parse(text, "Saved")
                if (saved.lines.any { it.text.isNotBlank() }) return@withContext saved
            }
        }
        val miss = File(cacheDir(context), "${track.id}.none")
        if (!force && miss.exists() && System.currentTimeMillis() - miss.lastModified() < 7L * 86_400_000L) return@withContext null
        if (!Prefs.lyricsOnline) return@withContext null
        if (if (force) !isOnline(context) else !isUnmetered(context)) return@withContext null
        val result = fetchLrclib(track)
        val fetched = result.text
        if (fetched == null) {
            // Only a definitive "not found" earns the 7-day marker; a timeout / no signal / 5xx retries next time.
            if (result.definitive) runCatching { miss.writeText("") }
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
                // v2.2.0 final3: BOM / UTF-16 (Notepad "Unicode") / non-UTF-8 sidecars decoded like playlists
                val text = runCatching { if (f.canRead()) com.ondelune.player.playlistio.PlaylistParsers.decode(f.readBytes(), false) else null }.getOrNull()
                if (!text.isNullOrBlank()) return text
            }
            val bytes = Saf.readSibling(context, track, name, 512 * 1024)
            if (bytes != null) {
                val text = com.ondelune.player.playlistio.PlaylistParsers.decode(bytes, false) // v2.2.0 final3: BOM / UTF-16 aware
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

    private class Fetch(val text: String?, val definitive: Boolean)

    private fun fetchLrclib(track: Track): Fetch = runCatching {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = "https://lrclib.net/api/get?artist_name=${enc(track.artist)}&track_name=${enc(track.title)}" +
            "&album_name=${enc(track.album)}&duration=${track.durationMs / 1000}"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.instanceFollowRedirects = true
        try {
            val code = conn.responseCode
            if (code == 404) return@runCatching Fetch(null, true)
            if (code != 200) return@runCatching Fetch(null, false)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            val synced = if (o.isNull("syncedLyrics")) "" else o.optString("syncedLyrics")
            val plain = if (o.isNull("plainLyrics")) "" else o.optString("plainLyrics")
            val text = when {
                synced.isNotBlank() -> synced
                plain.isNotBlank() -> plain
                else -> null
            }
            Fetch(text, text == null)
        } finally {
            conn.disconnect()
        }
    }.getOrElse { Fetch(null, false) }

    fun isUnmetered(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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

/**
 * A small, defensive reader for lyrics stored inside audio files. It reads only the tag areas (by file
 * position, skipping pictures and audio), caps every allocation, and returns null on anything unexpected.
 * Synchronised ID3 SYLT lines (millisecond stamps) come back as LRC text.
 */
private object EmbeddedLyrics {
    private const val MAX_TEXT = 512 * 1024
    private const val MAX_BLOCK = 4 * 1024 * 1024

    /** Random access to the file: a path when it can be read directly, else the content URI's descriptor. */
    private class Source(private val channel: java.nio.channels.FileChannel, private val closeable: java.io.Closeable) : java.io.Closeable {
        val size: Long = runCatching { channel.size() }.getOrDefault(0L)

        fun read(pos: Long, len: Int): ByteArray? {
            if (pos < 0 || len < 0 || len > MAX_BLOCK || pos + len > size) return null
            val buf = java.nio.ByteBuffer.allocate(len)
            var p = pos
            while (buf.hasRemaining()) {
                val n = channel.read(buf, p)
                if (n <= 0) return null
                p += n
            }
            return buf.array()
        }

        override fun close() {
            runCatching { closeable.close() }
        }
    }

    private fun open(context: Context, track: Track): Source? {
        val path = track.path
        if (path != null) {
            val f = File(path)
            if (f.canRead()) {
                val raf = runCatching { java.io.RandomAccessFile(f, "r") }.getOrNull()
                if (raf != null) return Source(raf.channel, raf)
            }
        }
        val pfd = runCatching { context.contentResolver.openFileDescriptor(track.uri, "r") }.getOrNull() ?: return null
        val stream = java.io.FileInputStream(pfd.fileDescriptor)
        return Source(stream.channel, java.io.Closeable {
            runCatching { stream.close() }
            runCatching { pfd.close() }
        })
    }

    fun read(context: Context, track: Track): String? {
        val src = open(context, track) ?: return null
        src.use { s ->
            val head = s.read(0, 12) ?: return null
            return when {
                head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte() -> flac(s)
                head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() && head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte() -> ogg(s)
                head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> id3(s)
                head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte() -> mp4(s)
                else -> null
            }
        }
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun be32(b: ByteArray, i: Int): Long = (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()
    private fun le32(b: ByteArray, i: Int): Long = (u8(b, i + 3).toLong() shl 24) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 1).toLong() shl 8) or u8(b, i).toLong()

    // ---- FLAC: metadata blocks; type 4 is the Vorbis comment.
    private fun flac(s: Source): String? {
        var pos = 4L
        repeat(64) {
            val h = s.read(pos, 4) ?: return null
            val last = (u8(h, 0) and 0x80) != 0
            val type = u8(h, 0) and 0x7F
            val len = (u8(h, 1) shl 16) or (u8(h, 2) shl 8) or u8(h, 3)
            if (type == 4) {
                val body = s.read(pos + 4, len) ?: return null
                return vorbisComment(body, 0)
            }
            pos += 4L + len
            if (last) return null
        }
        return null
    }

    /** A Vorbis comment block starting at [start]: vendor, then "KEY=value" entries (little-endian lengths). */
    private fun vorbisComment(b: ByteArray, start: Int): String? {
        var i = start
        if (i + 4 > b.size) return null
        val vendor = le32(b, i)
        if (vendor < 0 || vendor > b.size) return null
        i += 4 + vendor.toInt()
        if (i + 4 > b.size) return null
        val count = le32(b, i)
        i += 4
        var unsynced: String? = null
        var n = 0L
        while (n < count && n < 10_000 && i + 4 <= b.size) {
            val len = le32(b, i)
            i += 4
            if (len < 0 || i + len > b.size) return unsynced
            val l = len.toInt()
            // Only the key is decoded first, so large pictures are never turned into strings.
            var eq = -1
            for (k in i until minOf(i + l, i + 64)) if (b[k] == '='.code.toByte()) { eq = k; break }
            if (eq > i) {
                val key = String(b, i, eq - i, Charsets.US_ASCII).uppercase()
                if ((key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "UNSYNCED LYRICS") && l - (eq + 1 - i) <= MAX_TEXT) {
                    val v = String(b, eq + 1, l - (eq + 1 - i), Charsets.UTF_8)
                    if (key == "LYRICS" && v.isNotBlank()) return v
                    if (v.isNotBlank()) unsynced = v
                }
            }
            i += l
            n++
        }
        return unsynced
    }

    // ---- Ogg (Vorbis or Opus): the second packet of the first stream is the comment header.
    private fun ogg(s: Source): String? {
        var pos = 0L
        val packet = java.io.ByteArrayOutputStream()
        var packetNo = 0
        repeat(512) {
            val h = s.read(pos, 27) ?: return null
            if (h[0] != 'O'.code.toByte() || h[1] != 'g'.code.toByte() || h[2] != 'g'.code.toByte() || h[3] != 'S'.code.toByte()) return null
            val segs = u8(h, 26)
            val table = s.read(pos + 27, segs) ?: return null
            var dataPos = pos + 27 + segs
            for (k in 0 until segs) {
                val l = u8(table, k)
                if (packetNo == 1) {
                    if (packet.size() + l > MAX_BLOCK) return null
                    val seg = s.read(dataPos, l) ?: return null
                    packet.write(seg, 0, l)
                }
                dataPos += l
                if (l < 255) {
                    if (packetNo == 1) {
                        val p = packet.toByteArray()
                        return when {
                            p.size > 7 && p[0] == 3.toByte() && String(p, 1, 6, Charsets.US_ASCII) == "vorbis" -> vorbisComment(p, 7)
                            p.size > 8 && String(p, 0, 8, Charsets.US_ASCII) == "OpusTags" -> vorbisComment(p, 8)
                            else -> null
                        }
                    }
                    packetNo++
                }
            }
            pos = dataPos
        }
        return null
    }

    // ---- ID3v2.3 / v2.4 (MP3, and some WAV/AIFF/FLAC files): USLT, then SYLT with millisecond stamps.
    private fun id3(s: Source): String? {
        val h = s.read(0, 10) ?: return null
        val major = u8(h, 3)
        if (major != 3 && major != 4) return null
        val flags = u8(h, 5)
        if ((flags and 0x80) != 0) return null // whole-tag unsynchronisation: not worth the risk
        val tagSize = (u8(h, 6) shl 21) or (u8(h, 7) shl 14) or (u8(h, 8) shl 7) or u8(h, 9)
        var pos = 10L
        val end = 10L + tagSize
        if ((flags and 0x40) != 0) {
            val e = s.read(pos, 4) ?: return null
            val ext = if (major == 4) ((u8(e, 0) shl 21) or (u8(e, 1) shl 14) or (u8(e, 2) shl 7) or u8(e, 3)).toLong() else be32(e, 0) + 4
            pos += ext
        }
        var sylt: String? = null
        var n = 0
        while (pos + 10 <= end && n < 4096) {
            n++
            val fh = s.read(pos, 10) ?: return sylt
            if (fh[0] == 0.toByte()) break
            val id = String(fh, 0, 4, Charsets.US_ASCII)
            val size = if (major == 4) ((u8(fh, 4) shl 21) or (u8(fh, 5) shl 14) or (u8(fh, 6) shl 7) or u8(fh, 7)).toLong() else be32(fh, 4)
            val fflags = u8(fh, 9)
            if (size <= 0 || pos + 10 + size > end) break
            // Compressed, encrypted or unsynchronised frames are skipped.
            val plain = if (major == 4) (fflags and 0x4F) == 0 else (fflags and 0xE0) == 0
            if (plain && size <= MAX_TEXT && (id == "USLT" || id == "SYLT")) {
                val body = s.read(pos + 10, size.toInt())
                if (body != null) {
                    if (id == "USLT") {
                        val text = uslt(body)
                        if (!text.isNullOrBlank()) return text
                    } else if (sylt == null) {
                        sylt = syltToLrc(body)
                    }
                }
            }
            pos += 10 + size
        }
        return sylt
    }

    private fun charset(enc: Int): java.nio.charset.Charset = when (enc) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    /** End of a terminated string at [from] (exclusive) and where the next field starts. */
    private fun terminated(b: ByteArray, from: Int, enc: Int): Pair<Int, Int> {
        val wide = enc == 1 || enc == 2
        var i = from
        if (wide) {
            while (i + 1 < b.size) {
                if (b[i] == 0.toByte() && b[i + 1] == 0.toByte()) return i to i + 2
                i += 2
            }
        } else {
            while (i < b.size) {
                if (b[i] == 0.toByte()) return i to i + 1
                i++
            }
        }
        return b.size to b.size
    }

    private fun uslt(b: ByteArray): String? {
        if (b.size < 5) return null
        val enc = u8(b, 0)
        val textStart = terminated(b, 4, enc).second
        if (textStart >= b.size) return null
        return String(b, textStart, b.size - textStart, charset(enc)).trimEnd('\u0000')
    }

    private fun syltToLrc(b: ByteArray): String? {
        if (b.size < 7) return null
        val enc = u8(b, 0)
        if (u8(b, 4) != 2) return null // only millisecond stamps
        var i = terminated(b, 6, enc).second
        val out = StringBuilder()
        var lines = 0
        while (i < b.size && lines < 5000) {
            val (textEnd, next) = terminated(b, i, enc)
            if (next + 4 > b.size) break
            val text = String(b, i, textEnd - i, charset(enc)).replace("\n", " ").replace("\r", " ").trim()
            val ms = be32(b, next)
            val m = ms / 60_000
            val sec = (ms % 60_000) / 1000
            val cs = (ms % 1000) / 10
            out.append(String.format(java.util.Locale.US, "[%02d:%02d.%02d]", m, sec, cs)).append(text).append('\n')
            i = next + 4
            lines++
        }
        return if (lines > 0) out.toString() else null
    }

    // ---- MP4 / M4A: moov > udta > meta > ilst > ©lyr > data.
    private fun mp4(s: Source): String? {
        val moov = findAtom(s, 0L, s.size, "moov") ?: return null
        val udta = findAtom(s, moov.first, moov.second, "udta") ?: return null
        val meta = findAtom(s, udta.first, udta.second, "meta") ?: return null
        // "meta" is a full atom: four bytes of version and flags before its children.
        val ilst = findAtom(s, meta.first + 4, meta.second, "ilst") ?: findAtom(s, meta.first, meta.second, "ilst") ?: return null
        val lyr = findAtom(s, ilst.first, ilst.second, "\u00A9lyr") ?: return null
        val data = findAtom(s, lyr.first, lyr.second, "data") ?: return null
        val len = data.second - data.first - 8
        if (len <= 0 || len > MAX_TEXT) return null
        val b = s.read(data.first + 8, len.toInt()) ?: return null
        return String(b, Charsets.UTF_8)
    }

    /** The first child atom named [name] between [from] and [to]: (content start, content end). */
    private fun findAtom(s: Source, from: Long, to: Long, name: String): Pair<Long, Long>? {
        var pos = from
        var n = 0
        while (pos + 8 <= to && n < 4096) {
            n++
            val h = s.read(pos, 8) ?: return null
            var size = be32(h, 0)
            var header = 8L
            if (size == 1L) {
                val big = s.read(pos + 8, 8) ?: return null
                size = (be32(big, 0) shl 32) or be32(big, 4)
                header = 16L
            } else if (size == 0L) {
                size = to - pos
            }
            if (size < header || pos + size > to) return null
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            if (type == name) return (pos + header) to (pos + size)
            pos += size
        }
        return null
    }
}
