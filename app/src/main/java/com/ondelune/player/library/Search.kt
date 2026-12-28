package com.ondelune.player.library

import kotlin.math.abs
import kotlin.math.min

enum class FormatFilter(val label: String) {
    FLAC("FLAC"),
    HIRES("Hi-Res"),
    BIT24("24-bit"),
    K96("96 kHz+"),
    DSD("DSD"),
    LOSSY("Lossy"),
    ;

    fun matches(t: Track): Boolean = when (this) {
        FLAC -> t.codec == "FLAC"
        HIRES -> t.isHiRes()
        BIT24 -> (t.bits ?: 0) >= 24
        K96 -> (t.sampleRate ?: 0) >= 96000
        DSD -> t.codec == "DSD"
        LOSSY -> t.isLossy
    }
}

data class SongHit(val track: Track, val reason: String, val score: Int)
data class AlbumHit(val album: Album, val reason: String, val score: Int)
data class ArtistHit(val artist: Artist, val score: Int)
data class FolderHit(val folder: FolderNode, val score: Int)
data class LyricHit(val track: Track, val line: String)

data class SearchResults(
    val songs: List<SongHit> = emptyList(),
    val albums: List<AlbumHit> = emptyList(),
    val artists: List<ArtistHit> = emptyList(),
    val folders: List<FolderHit> = emptyList(),
    val lyrics: List<LyricHit> = emptyList(),
) {
    val isEmpty: Boolean get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && folders.isEmpty() && lyrics.isEmpty()
}

// v2.2.0 final: keep spacing vowel signs (Devanagari ि ा ी ो are \p{Mc}) inside words; "दिल" no longer splits to "द","ल"
private val SPLIT = Regex("[^\\p{L}\\p{M}\\p{N}]+")

/** A prebuilt lowercase index for diacritic-insensitive, typo-tolerant search. */
class SearchIndex(private val library: Library) {

    /** One searchable text with its words and initials, all normalised once. */
    private class Field(raw: String) {
        val text: String = normalize(raw)
        val words: Array<String> = text.split(SPLIT).filter { it.isNotEmpty() }.toTypedArray()
        val initials: String = words.joinToString("") { it.take(1) }
        val compact: String = words.joinToString("")
    }

    private class SongEntry(val track: Track, val fields: Array<Field>)
    private class AlbumEntry(val album: Album, val fields: Array<Field>)
    private class ArtistEntry(val artist: Artist, val field: Field)
    private class FolderEntry(val folder: FolderNode, val field: Field)

    private val songReasons = arrayOf("title", "artist", "album", "folder", "file name", "format", "composer")
    private val songs: Array<SongEntry> = library.tracks.map { t ->
        SongEntry(
            t,
            arrayOf(
                Field(t.title),
                Field(t.artist),
                Field(t.album),
                Field(t.folder.substringAfterLast('/')),
                Field(t.fileName.substringBeforeLast('.')),
                Field(t.formatTag() + " " + (if (t.isHiRes()) "hires hi-res" else "") + " " + (if (t.isLossless) "lossless" else "lossy")),
                Field(t.composer ?: ""),
            ),
        )
    }.toTypedArray()
    private val albums: Array<AlbumEntry> = library.albums.map { AlbumEntry(it, arrayOf(Field(it.title), Field(it.artist))) }.toTypedArray()
    private val artists: Array<ArtistEntry> = library.artists.map { ArtistEntry(it, Field(it.name)) }.toTypedArray()
    private val folders: Array<FolderEntry> = library.folderByPath.values
        .filter { it.path.isNotEmpty() }
        .map { FolderEntry(it, Field(it.name)) }
        .toTypedArray()

    fun search(
        query: String,
        filters: Set<FormatFilter>,
        lyrics: Map<Long, List<Pair<String, String>>>,
        limit: Int = 80,
    ): SearchResults {
        val tokens = normalize(query).split(SPLIT).filter { it.isNotEmpty() }
        val passes: (Track) -> Boolean = { t -> filters.all { it.matches(t) } }
        if (tokens.isEmpty()) {
            if (filters.isEmpty()) return SearchResults()
            val list = library.songsAZ.asSequence().filter(passes).take(limit * 2)
                .map { SongHit(it, it.formatTag(), 1) }.toList()
            return SearchResults(songs = list)
        }

        val songHits = ArrayList<SongHit>()
        for (e in songs) {
            if (!passes(e.track)) continue
            var total = 0
            var bestField = 0
            var bestTokenLen = -1
            var ok = true
            for (tok in tokens) {
                var best = 0
                var bestIdx = 0
                for (i in e.fields.indices) {
                    val s = score(tok, e.fields[i])
                    if (s > best) {
                        best = s
                        bestIdx = i
                    }
                }
                if (best == 0) {
                    ok = false
                    break
                }
                total += best
                if (tok.length > bestTokenLen) {
                    bestTokenLen = tok.length
                    bestField = bestIdx
                }
            }
            if (!ok) continue
            if (bestField == 0) total += 15
            songHits += SongHit(e.track, songReasons[bestField], total)
        }
        songHits.sortWith(compareByDescending<SongHit> { it.score }.thenBy { it.track.title })

        val albumHits = ArrayList<AlbumHit>()
        if (filters.isEmpty()) {
            for (e in albums) {
                val s = multiScore(tokens, e.fields) ?: continue
                albumHits += AlbumHit(e.album, if (s.second == 0) "album" else "artist", s.first)
            }
        } else {
            val ids = songHits.map { it.track.albumId }.toHashSet()
            library.albums.filter { it.id in ids }.forEach { albumHits += AlbumHit(it, "format", 1) }
        }
        albumHits.sortByDescending { it.score }

        val artistHits = ArrayList<ArtistHit>()
        if (filters.isEmpty()) {
            for (e in artists) {
                val s = multiScore(tokens, arrayOf(e.field)) ?: continue
                artistHits += ArtistHit(e.artist, s.first)
            }
            artistHits.sortByDescending { it.score }
        }

        val folderHits = ArrayList<FolderHit>()
        if (filters.isEmpty()) {
            for (e in folders) {
                val s = multiScore(tokens, arrayOf(e.field)) ?: continue
                folderHits += FolderHit(e.folder, s.first)
            }
            folderHits.sortByDescending { it.score }
        }

        val lyricHits = ArrayList<LyricHit>()
        val phrase = tokens.joinToString(" ")
        if (phrase.length >= 3) {
            for ((id, lines) in lyrics) {
                val t = library.byId[id] ?: continue
                if (!passes(t)) continue
                val hit = lines.firstOrNull { l ->
                    l.second.contains(phrase) || l.second.split(SPLIT).filter { it.isNotEmpty() }.joinToString(" ").contains(phrase)
                } ?: continue
                lyricHits += LyricHit(t, hit.first)
                if (lyricHits.size >= 30) break
            }
        }

        return SearchResults(
            songs = songHits.take(limit),
            albums = albumHits.take(30),
            artists = artistHits.take(20),
            folders = folderHits.take(20),
            lyrics = lyricHits,
        )
    }

    private fun multiScore(tokens: List<String>, fields: Array<Field>): Pair<Int, Int>? {
        var total = 0
        var firstField = 0
        for ((n, tok) in tokens.withIndex()) {
            var best = 0
            var idx = 0
            for (i in fields.indices) {
                val s = score(tok, fields[i])
                if (s > best) {
                    best = s
                    idx = i
                }
            }
            if (best == 0) return null
            if (n == 0) firstField = idx
            total += best
        }
        return total to firstField
    }

    private fun score(tok: String, f: Field): Int {
        if (f.text.isEmpty()) return 0
        if (f.text.contains(tok)) {
            var s = 100
            if (f.words.any { it.startsWith(tok) }) s += 20
            if (f.text == tok) s += 30
            return s
        }
        if (tok.length >= 2 && f.initials.length >= 2 && f.initials.startsWith(tok)) return 75
        if (tok.length >= 4) {
            val maxD = if (tok.length >= 7) 2 else 1
            for (w in f.words) {
                if (abs(w.length - tok.length) <= maxD && editDistance(tok, w, maxD) <= maxD) return 55
                if (w.length > tok.length && editDistance(tok, w.substring(0, tok.length), 1) <= 1) return 50
            }
        }
        if (tok.length >= 3 && isSubsequence(tok, f.compact)) return 35
        return 0
    }

    private fun isSubsequence(t: String, s: String): Boolean {
        var i = 0
        var first = -1
        for ((j, ch) in s.withIndex()) {
            if (i < t.length && ch == t[i]) {
                if (first < 0) first = j
                i++
                if (i == t.length) return j - first <= t.length * 3
            }
        }
        return false
    }

    private fun editDistance(a: String, b: String, limit: Int): Int {
        val n = a.length
        val m = b.length
        if (abs(n - m) > limit) return limit + 1
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > limit) return limit + 1
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[m]
    }
}
