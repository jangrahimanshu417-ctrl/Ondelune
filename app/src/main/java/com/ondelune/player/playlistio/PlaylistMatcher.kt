package com.ondelune.player.playlistio

import android.net.Uri
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** The outcome of matching one playlist file against the library. */
data class MatchReport(
    val total: Int,
    val trackIds: List<Long>,
    val missing: List<PlaylistEntry>,
)

/**
 * Matches playlist entries to library tracks: 1) exact path or content URI, 2) file name without
 * extension, 3) normalised title and artist, with the duration as a tie-break.
 */
class PlaylistMatcher(private val lib: Library) {
    private val byPath = HashMap<String, Long>()
    private val byUri = HashMap<String, Long>()
    private val byTail = HashMap<String, Long>()
    private val byStem = HashMap<String, MutableList<Track>>()
    private val byTitle = HashMap<String, MutableList<Track>>()
    private val artistsOf = HashMap<Long, Set<String>>()

    init {
        for (t in lib.tracks) {
            t.path?.let { byPath[normPath(it)] = t.id }
            byUri[t.uri.toString()] = t.id
            val rel = if (t.folder.isEmpty()) t.fileName else "${t.folder}/${t.fileName}"
            byPath.putIfAbsent(normPath(rel), t.id)
            val parent = t.folder.substringAfterLast('/')
            byTail.putIfAbsent("${parent.lowercase(Locale.ROOT)}/${t.fileName.lowercase(Locale.ROOT)}", t.id)
            byStem.getOrPut(t.fileName.substringBeforeLast('.').lowercase(Locale.ROOT)) { ArrayList() }.add(t)
            val nt = normTitle(t.title)
            if (nt.isNotEmpty()) byTitle.getOrPut(nt) { ArrayList() }.add(t)
            artistsOf[t.id] = splitArtists(t.artist) + (t.albumArtist?.let { splitArtists(it) } ?: emptySet())
        }
    }

    /** [baseDir] is the playlist file's own folder as an absolute path, when known (for relative entries). */
    fun match(entries: List<PlaylistEntry>, baseDir: String?): MatchReport {
        val ids = ArrayList<Long>()
        val seen = HashSet<Long>()
        val missing = ArrayList<PlaylistEntry>()
        for (e in entries) {
            val id = runCatching { find(e, baseDir) }.getOrNull()
            if (id != null) {
                if (seen.add(id)) ids += id
            } else {
                missing += e
            }
        }
        return MatchReport(entries.size, ids, missing)
    }

    private fun find(e: PlaylistEntry, baseDir: String?): Long? {
        val loc = e.location?.trim()?.takeIf { it.isNotEmpty() }
        if (loc != null) {
            byLocation(loc, baseDir)?.let { return it }
        }
        // Title and artist (from #EXTINF, PLS titles, XSPF or CSV columns).
        val title = e.title
        if (!title.isNullOrBlank()) {
            byMeta(title, e.artist, e.durationMs)?.let { return it }
            // "Artist - Title" written the other way round, or a whole "Artist - Title" in the title.
            if (e.artist == null) {
                val (a, t) = PlaylistParsers.splitArtistTitle(title)
                if (a != null && t != null) {
                    byMeta(t, a, e.durationMs)?.let { return it }
                    byMeta(a, t, e.durationMs)?.let { return it }
                }
            }
        }
        return null
    }

    private fun byLocation(raw: String, baseDir: String?): Long? {
        // content:// URIs of MediaStore audio items carry the track id.
        if (raw.startsWith("content://", ignoreCase = true)) {
            byUri[raw]?.let { return it }
            val uri = runCatching { Uri.parse(raw) }.getOrNull()
            if (uri != null && raw.contains("/audio/media/")) {
                val id = uri.lastPathSegment?.toLongOrNull()
                if (id != null && lib.byId.containsKey(id)) return id
            }
            return null
        }
        // 2.15.0: decode any %XX (UTF-8, e.g. "%C3%A9"); a real "%" in a file name still matches through the raw form.
        val undecoded = if (raw.regionMatches(0, "file:", 0, 5, ignoreCase = true)) {
            raw.substring(5).let { if (it.startsWith("//")) it.substring(2) else it }
        } else {
            raw
        }
        val decoded = percentDecode(undecoded)
        byPathLocation(decoded, baseDir)?.let { return it }
        return if (decoded != undecoded) byPathLocation(undecoded, baseDir) else null
    }

    private fun byPathLocation(location: String, baseDir: String?): Long? {
        var path = location
        // "file://localhost/storage/..." is the same file as "file:///storage/...".
        if (path.startsWith("localhost/", ignoreCase = true)) path = path.substring(9)
        path = path.replace('\\', '/')
        // Windows drive letters ("C:/Music/...") cannot exist here; keep the tail for the later steps.
        val isAbsolute = path.startsWith("/")
        if (isAbsolute) {
            byPath[normPath(path)]?.let { return it }
            // Same file on another mount ("/sdcard/Music/x.flac" vs "/storage/emulated/0/Music/x.flac").
            stripStorageRoot(path)?.let { rel -> byPath[normPath(rel)]?.let { return it } }
        } else if (baseDir != null && !Regex("^[A-Za-z]:/").containsMatchIn(path)) {
            val resolved = runCatching { File(baseDir, path).canonicalPath }.getOrNull()
            if (resolved != null) {
                byPath[normPath(resolved)]?.let { return it }
                stripStorageRoot(resolved)?.let { rel -> byPath[normPath(rel)]?.let { return it } }
            }
        }
        if (!isAbsolute) byPath[normPath(path.trimStart('.', '/'))]?.let { return it }
        // Parent folder + file name.
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        if (parts.size >= 2) {
            byTail["${parts[parts.size - 2].lowercase(Locale.ROOT)}/${parts.last().lowercase(Locale.ROOT)}"]?.let { return it }
        }
        // File name without extension.
        val stem = parts.lastOrNull()?.substringBeforeLast('.')?.lowercase(Locale.ROOT) ?: return null
        val cands = byStem[stem] ?: return null
        return if (cands.size == 1) cands[0].id else null
    }

    private fun byMeta(title: String, artist: String?, durationMs: Long?): Long? {
        val nt = normTitle(title)
        if (nt.isEmpty()) return null
        val cands = byTitle[nt] ?: byStem[title.trim().lowercase(Locale.ROOT)] ?: return null
        val wanted = artist?.let { splitArtists(it) }?.takeIf { it.isNotEmpty() }
        val pool = if (wanted != null) {
            cands.filter { t ->
                val have = artistsOf[t.id] ?: emptySet()
                have.any { it in wanted } || wanted.any { w -> have.any { h -> h.contains(w) || w.contains(h) } }
            }
        } else {
            cands
        }
        if (pool.isEmpty()) return null
        if (pool.size == 1 || durationMs == null || durationMs <= 0) return pool[0].id
        return pool.minByOrNull { t -> if (t.durationMs > 0) abs(t.durationMs - durationMs) else Long.MAX_VALUE / 2 }?.id
    }

    companion object {
        // v2.2.0 final3: strip only Latin accents (NFD U+0300–036F) and Devanagari spelling variants (candrabindu/anusvara, nukta);
        // Devanagari vowel signs ु ू ृ े ै and virama are \p{Mn} too and distinguish words ("जाने" vs "जान").
        private val DIACRITICS = Regex("[\\u0300-\\u036f\\u0900-\\u0902\\u093c]+")
        private val FEAT = Regex("\\s*[(\\[]?\\s*\\b(feat\\.?|ft\\.?|featuring)\\s+[^)\\]]*[)\\]]?", RegexOption.IGNORE_CASE)
        private val TAG_WORDS = "remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus|demo|acoustic|single|explicit|clean|radio|anniversary|expanded|bit|khz"
        private val BRACKET_TAG = Regex("[(\\[][^)\\]]*\\b($TAG_WORDS)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
        private val DASH_TAG = Regex("\\s[-–—]\\s[^-–—]*\\b($TAG_WORDS)\\b.*$", RegexOption.IGNORE_CASE)
        // v2.2.0 final: keep Devanagari vowel signs (\p{Mc}); stripping them made "दिल", "दल" and "दाल" one title
        private val PUNCT = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val ARTIST_SPLIT = Regex("\\s*(,|;|/|&|\\+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b|\\bx\\b|\\band\\b)\\s*", RegexOption.IGNORE_CASE)

        fun stripAccents(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(DIACRITICS, "")

        fun normTitle(s: String): String {
            var t = stripAccents(s)
            t = BRACKET_TAG.replace(t, " ")
            t = FEAT.replace(t, " ")
            t = DASH_TAG.replace(t, " ")
            t = t.lowercase(Locale.ROOT)
            return PUNCT.replace(t, " ").trim().replace(Regex("\\s+"), " ")
        }

        fun splitArtists(s: String): Set<String> =
            stripAccents(s).split(ARTIST_SPLIT)
                .map { PUNCT.replace(it.lowercase(Locale.ROOT), " ").trim() }
                .filter { it.isNotEmpty() && it != "unknown artist" }
                .toSet()

        private val PERCENT = Regex("%[0-9A-Fa-f]{2}")

        /** 2.15.0: UTF-8 percent-decoding of every valid %XX; a malformed "%" stays as it is, invalid UTF-8 keeps [s]. */
        fun percentDecode(s: String): String {
            if (!PERCENT.containsMatchIn(s)) return s
            val out = java.io.ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                val hi = if (c == '%' && i + 2 < s.length) Character.digit(s[i + 1], 16) else -1
                val lo = if (hi >= 0) Character.digit(s[i + 2], 16) else -1
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                } else {
                    val end = if (Character.isHighSurrogate(c) && i + 1 < s.length) i + 2 else i + 1
                    val b = s.substring(i, end).toByteArray(Charsets.UTF_8)
                    out.write(b, 0, b.size)
                    i = end
                }
            }
            val bytes = out.toByteArray()
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrDefault(s)
        }

        fun normPath(p: String): String = p.replace('\\', '/').trim().trimEnd('/').lowercase(Locale.ROOT)

        /** "/storage/emulated/0/Music/x" or "/sdcard/Music/x" -> "Music/x". */
        fun stripStorageRoot(p: String): String? {
            val m = Regex("^/(?:storage/emulated/\\d+|storage/self/primary|sdcard|mnt/sdcard|storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})/(.+)$").find(p)
            return m?.groupValues?.get(1)
        }
    }
}
