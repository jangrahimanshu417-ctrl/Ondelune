package com.ondelune.player.playlistio

import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** One song as a playlist file describes it. Any field may be missing. */
data class PlaylistEntry(
    val location: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
) {
    /** "Title — Artist" for the missing-songs list. */
    fun display(): String {
        val t = title?.takeIf { it.isNotBlank() }
            ?: location?.substringAfterLast('/')?.substringAfterLast('\\')?.let { Uri.decode(it) }?.substringBeforeLast('.')
            ?: "Unknown"
        val a = artist?.takeIf { it.isNotBlank() }
        return if (a != null) "$t — $a" else t
    }
}

data class ParsedPlaylist(
    val name: String?,
    val entries: List<PlaylistEntry>,
    /** A plain-language reason when the file cannot be matched at all (for example, only video ids). */
    val note: String? = null,
)

/** Defensive parsers for M3U/M3U8, PLS, XSPF and CSV playlists. They never throw. */
object PlaylistParsers {
    val EXTENSIONS = setOf("m3u", "m3u8", "pls", "xspf", "csv")
    val AUTO_EXTENSIONS = setOf("m3u", "m3u8", "pls", "xspf")

    fun parse(fileName: String, bytes: ByteArray): ParsedPlaylist = runCatching {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val utf8Only = ext == "m3u8" || ext == "xspf"
        val text = decode(bytes, utf8Only)
        val head = text.trimStart().take(200).lowercase()
        when {
            ext == "xspf" || head.startsWith("<?xml") || head.contains("<playlist") -> parseXspf(text)
            ext == "pls" || head.startsWith("[playlist]") -> parsePls(text)
            ext == "csv" -> parseCsv(text)
            ext == "m3u" || ext == "m3u8" || head.startsWith("#extm3u") -> parseM3u(text)
            looksLikeCsv(text) -> parseCsv(text)
            else -> parseM3u(text)
        }
    }.getOrElse { ParsedPlaylist(null, emptyList(), "This file could not be read") }

    /** UTF-8 (strict) first; .m3u and others fall back to ISO-8859-1 when the bytes are not valid UTF-8. */
    fun decode(bytes: ByteArray, utf8Only: Boolean): String {
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        if (utf8Only) return String(bytes, start, bytes.size - start, Charsets.UTF_8)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, start, bytes.size - start, Charsets.ISO_8859_1)
        }
    }

    // ---------------------------------------------------------------- M3U

    fun parseM3u(text: String): ParsedPlaylist {
        var name: String? = null
        var pending: PlaylistEntry? = null
        val out = ArrayList<PlaylistEntry>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            val upper = line.uppercase()
            when {
                upper.startsWith("#PLAYLIST:") -> name = line.substringAfter(':').trim().ifEmpty { null }
                upper.startsWith("#EXTINF:") -> pending = parseExtInf(line.substring(8))
                upper.startsWith("#EXTALB:") -> pending = (pending ?: PlaylistEntry()).copy(album = line.substringAfter(':').trim().ifEmpty { null })
                upper.startsWith("#EXTART:") -> pending = (pending ?: PlaylistEntry()).copy(artist = pending?.artist ?: line.substringAfter(':').trim().ifEmpty { null })
                line.startsWith("#") -> Unit
                else -> {
                    out += (pending ?: PlaylistEntry()).copy(location = line)
                    pending = null
                }
            }
        }
        return ParsedPlaylist(name, out)
    }

    /** "123 tvg-x=\"a,b\",Artist - Title" -> duration, artist, title. */
    private fun parseExtInf(rest: String): PlaylistEntry {
        var inQuote = false
        var comma = -1
        for (i in rest.indices) {
            val c = rest[i]
            if (c == '"') inQuote = !inQuote
            if (c == ',' && !inQuote) {
                comma = i
                break
            }
        }
        val head = if (comma >= 0) rest.substring(0, comma) else rest
        val info = if (comma >= 0) rest.substring(comma + 1).trim() else ""
        val secs = head.trim().split(' ', '\t').firstOrNull()?.toDoubleOrNull()
        val dur = secs?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
        val (artist, title) = splitArtistTitle(info)
        return PlaylistEntry(title = title, artist = artist, durationMs = dur)
    }

    /** "Artist - Title" -> (artist, title); a lone title stays a title. */
    fun splitArtistTitle(info: String): Pair<String?, String?> {
        if (info.isBlank()) return null to null
        for (sep in listOf(" - ", " – ", " — ")) {
            val i = info.indexOf(sep)
            if (i > 0) return info.substring(0, i).trim().ifEmpty { null } to info.substring(i + sep.length).trim().ifEmpty { null }
        }
        return null to info.trim()
    }

    // ---------------------------------------------------------------- PLS

    fun parsePls(text: String): ParsedPlaylist {
        val files = java.util.TreeMap<Int, String>()
        val titles = HashMap<Int, String>()
        val lengths = HashMap<Int, Long>()
        var name: String? = null
        val keyRe = Regex("^(File|Title|Length)(\\d+)$", RegexOption.IGNORE_CASE)
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (key.equals("X-GNOME-Title", true) || key.equals("PlaylistName", true)) {
                name = value.ifEmpty { null }
                continue
            }
            val m = keyRe.find(key) ?: continue
            val n = m.groupValues[2].toIntOrNull() ?: continue
            when (m.groupValues[1].lowercase()) {
                "file" -> files[n] = value
                "title" -> titles[n] = value
                "length" -> value.toLongOrNull()?.takeIf { it > 0 }?.let { lengths[n] = it * 1000 }
            }
        }
        val out = files.map { (n, loc) ->
            val (artist, title) = splitArtistTitle(titles[n] ?: "")
            PlaylistEntry(location = loc, title = title, artist = artist, durationMs = lengths[n])
        }
        return ParsedPlaylist(name, out)
    }

    // ---------------------------------------------------------------- XSPF

    fun parseXspf(text: String): ParsedPlaylist {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(text))
        var name: String? = null
        val out = ArrayList<PlaylistEntry>()
        var inTrack = false
        var depthTrack = 0
        var loc: String? = null
        var title: String? = null
        var creator: String? = null
        var album: String? = null
        var duration: Long? = null
        var current: String? = null
        val sb = StringBuilder()
        var event = parser.eventType
        var guard = 0
        while (event != XmlPullParser.END_DOCUMENT && guard < 2_000_000) {
            guard++
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase()
                    if (tag == "track") {
                        inTrack = true
                        depthTrack = parser.depth
                        loc = null; title = null; creator = null; album = null; duration = null
                    }
                    current = tag
                    sb.setLength(0)
                }
                XmlPullParser.TEXT -> sb.append(parser.text ?: "")
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase()
                    val value = sb.toString().trim()
                    if (inTrack) {
                        when (tag) {
                            "location" -> if (loc == null && value.isNotEmpty()) loc = value
                            "title" -> title = value.ifEmpty { null }
                            "creator" -> creator = value.ifEmpty { null }
                            "album" -> album = value.ifEmpty { null }
                            "duration" -> duration = value.toLongOrNull()?.takeIf { it > 0 }
                            "track" -> if (parser.depth == depthTrack) {
                                out += PlaylistEntry(loc, title, creator, album, duration)
                                inTrack = false
                            }
                        }
                    } else if (tag == "title" && name == null && parser.depth == 2) {
                        name = value.ifEmpty { null }
                    }
                    current = null
                    sb.setLength(0)
                }
            }
            event = parser.next()
        }
        return ParsedPlaylist(name, out)
    }

    // ---------------------------------------------------------------- CSV

    private fun looksLikeCsv(text: String): Boolean {
        val first = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return false
        return first.count { it == ',' } >= 1 && !first.trimStart().startsWith("#") && !first.contains('/')
    }

    /** RFC 4180 records: quoted fields may hold commas, quotes ("") and newlines. */
    fun csvRecords(text: String, delimiter: Char): List<List<String>> {
        val records = ArrayList<List<String>>()
        var field = StringBuilder()
        var record = ArrayList<String>()
        var inQuotes = false
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        record.add(field.toString())
                        field = StringBuilder()
                    }
                    '\r' -> Unit
                    '\n' -> {
                        record.add(field.toString())
                        field = StringBuilder()
                        records.add(record)
                        record = ArrayList()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || record.isNotEmpty()) {
            record.add(field.toString())
            records.add(record)
        }
        return records
    }

    private val TITLE_KEYS = listOf("track name", "title", "song title", "song name", "song", "name", "track", "video title", "track title")
    private val ARTIST_KEYS = listOf("artist name(s)", "artist names", "artist name", "artist name 1", "artist 1", "artists", "artist", "album artist", "creator", "channel name", "channel", "uploader")
    private val ALBUM_KEYS = listOf("album name", "album", "album title")
    private val DURATION_KEYS = listOf("duration (ms)", "duration_ms", "duration", "length", "time")
    private val PATH_KEYS = listOf("path", "file", "location", "filename", "file name")

    fun parseCsv(raw: String): ParsedPlaylist {
        val text = raw.removePrefix("\uFEFF")
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ParsedPlaylist(null, emptyList(), "This file is empty")
        val delimiter = listOf(',', ';', '\t').maxByOrNull { d -> firstLine.count { it == d } } ?: ','
        val records = csvRecords(text, delimiter)
        // Split into blocks separated by blank records (old YouTube Takeout files have a metadata block first).
        val blocks = ArrayList<MutableList<List<String>>>()
        var cur = ArrayList<List<String>>()
        for (r in records) {
            if (r.all { it.isBlank() }) {
                if (cur.isNotEmpty()) blocks += cur
                cur = ArrayList()
            } else {
                cur += r
            }
        }
        if (cur.isNotEmpty()) blocks += cur
        var name: String? = null
        var onlyIds = false
        for (block in blocks) {
            if (block.size < 1) continue
            val header = block[0].map { it.trim().lowercase() }
            if ("playlist id" in header || ("playlist title" in header && block.size <= 2)) {
                // Takeout metadata: the playlist's own title.
                val ti = header.indexOfFirst { it == "title" || it == "playlist title" }
                if (ti >= 0 && block.size > 1) name = block[1].getOrNull(ti)?.trim()?.ifEmpty { null }
                continue
            }
            val ti = col(header, TITLE_KEYS)
            val pi = col(header, PATH_KEYS)
            if (ti < 0 && pi < 0) {
                if (header.any { it == "video id" || it == "video_id" || it == "videoid" }) onlyIds = true
                continue
            }
            val ai = col(header, ARTIST_KEYS)
            val li = col(header, ALBUM_KEYS)
            val di = col(header, DURATION_KEYS)
            val durationIsMs = di >= 0 && header[di].contains("ms")
            val out = ArrayList<PlaylistEntry>()
            for (row in block.drop(1)) {
                val title = row.getOrNull(ti)?.trim()?.ifEmpty { null }
                val path = if (pi >= 0) row.getOrNull(pi)?.trim()?.ifEmpty { null } else null
                if (title == null && path == null) continue
                out += PlaylistEntry(
                    location = path,
                    title = title,
                    artist = if (ai >= 0) row.getOrNull(ai)?.trim()?.ifEmpty { null } else null,
                    album = if (li >= 0) row.getOrNull(li)?.trim()?.ifEmpty { null } else null,
                    durationMs = if (di >= 0) parseDuration(row.getOrNull(di), durationIsMs) else null,
                )
            }
            if (out.isNotEmpty()) return ParsedPlaylist(name, out)
        }
        return ParsedPlaylist(name, emptyList(), if (onlyIds) "No titles in this file" else "No songs found in this file")
    }

    private fun col(header: List<String>, keys: List<String>): Int {
        for (k in keys) {
            val i = header.indexOf(k)
            if (i >= 0) return i
        }
        return -1
    }

    /** "215000" (ms), "215" (s), "3:35" or "1:02:03". */
    private fun parseDuration(v: String?, ms: Boolean): Long? {
        val s = v?.trim()?.ifEmpty { null } ?: return null
        if (':' in s) {
            val parts = s.split(':').map { it.trim().toDoubleOrNull() ?: return null }
            var total = 0.0
            for (p in parts) total = total * 60 + p
            return (total * 1000).toLong().takeIf { it > 0 }
        }
        val num = s.toDoubleOrNull() ?: return null
        if (num <= 0) return null
        return if (ms || num > 20_000) num.toLong() else (num * 1000).toLong()
    }
}
