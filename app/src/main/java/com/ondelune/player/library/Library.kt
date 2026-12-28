package com.ondelune.player.library

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.ondelune.player.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.Locale

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String?,
    val albumId: Long,
    val durationMs: Long,
    val trackNo: Int,
    val mime: String?,
    val uri: Uri,
    val folder: String,
    val volume: String?,
    val path: String?,
    val fileName: String,
    val dateAdded: Long,
    val genre: String?,
    val year: Int,
    val composer: String?,
    val sampleRate: Int?,
    val bits: Int?,
    val sizeBytes: Long,
    /** MediaStore's BITRATE in bits per second (v0.7); null when unknown. */
    val bitrate: Int? = null,
) {
    val codec: String
        get() {
            val m = mime?.lowercase() ?: fileName.substringAfterLast('.', "").lowercase()
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                "flac" in m || ext == "flac" -> "FLAC"
                ext == "dsf" || ext == "dff" || "dsd" in m -> "DSD"
                "alac" in m -> "ALAC"
                "wav" in m || ext == "wav" -> "WAV"
                "aiff" in m || ext == "aiff" || ext == "aif" -> "AIFF"
                "opus" in m || ext == "opus" -> "Opus"
                "ogg" in m || "vorbis" in m || ext == "ogg" || ext == "oga" -> "OGG"
                "mpeg" in m || ext == "mp3" -> "MP3"
                "mp4" in m || "aac" in m || ext == "m4a" || ext == "aac" -> "AAC"
                else -> ext.uppercase().ifEmpty { "AUDIO" }
            }
        }

    val isLossless: Boolean get() = codec in setOf("FLAC", "ALAC", "WAV", "AIFF", "DSD")
    val isLossy: Boolean get() = !isLossless

    /** Hi-res: lossless with more than 16 bits or a rate above 48 kHz (v2.14.0: the same rule as Android Auto). See [TrackQuality]. */
    fun isHiRes(): Boolean = TrackQuality.isHiRes(this)

    /** "24/96", "16/44.1", "Lossy 320", "Lossy"; null when the quality is unknown. See [TrackQuality]. */
    fun qualityLabel(): String? = TrackQuality.label(this)
    val disc: Int get() = if (trackNo >= 1000) trackNo / 1000 else 1
    val number: Int get() = trackNo % 1000

    /** "FLAC · 24/96" style tag, when the library knows the format. */
    fun formatTag(): String {
        val rate = sampleRate
        val parts = mutableListOf(codec)
        if (rate != null && rate > 0) {
            val k = if (rate % 1000 == 0) "${rate / 1000}" else String.format(Locale.US, "%.1f", rate / 1000.0)
            parts += if (bits != null && bits > 0) "$bits/$k" else "$k kHz"
        }
        return parts.joinToString(" · ")
    }
}

/**
 * Track quality for the hi-res badges and filters (v0.7), from MediaStore's BITS_PER_SAMPLE, SAMPLERATE and
 * BITRATE columns and the MIME type. Lossless means FLAC, ALAC, WAV, AIFF (and DSD).
 */
object TrackQuality {
    private val LOSSLESS = setOf("FLAC", "ALAC", "WAV", "AIFF", "DSD")

    fun isLossless(t: Track): Boolean = t.codec in LOSSLESS

    /** Hi-res: lossless with more than 16 bits or a rate above 48 kHz (v2.14.0: one rule for the phone and the car). */
    fun isHiRes(t: Track): Boolean = isLossless(t) && ((t.bits ?: 0) > 16 || (t.sampleRate ?: 0) > 48_000)

    /** 44100 -> "44.1", 96000 -> "96", 22050 -> "22.05". */
    fun khz(rate: Int): String = java.math.BigDecimal(rate).movePointLeft(3).stripTrailingZeros().toPlainString()

    fun label(t: Track): String? {
        val codec = t.codec
        val bits = t.bits?.takeIf { it > 0 }
        val rate = t.sampleRate?.takeIf { it > 0 }
        if (codec == "DSD") return "DSD"
        if (codec in LOSSLESS) {
            return when {
                bits != null && rate != null -> "$bits/${khz(rate)}"
                rate != null -> "${khz(rate)} kHz"
                bits != null -> "$bits-bit"
                else -> null
            }
        }
        // Anything else that names a real format is lossy; a file with no MIME type and no extension is unknown.
        if (codec == "AUDIO") return null
        val br = t.bitrate?.takeIf { it > 0 } ?: return "Lossy"
        return "Lossy ${Math.round(br / 1000.0)}"
    }
}

data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val year: Int,
    val genre: String?,
    val tracks: List<Track>,
    val dateAdded: Long,
)

data class Artist(val name: String, val albums: List<Album>, val tracks: List<Track>)

data class Genre(val name: String, val albums: List<Album>, val tracks: List<Track>)

class FolderNode(val path: String, val name: String) {
    val children = java.util.TreeMap<String, FolderNode>(String.CASE_INSENSITIVE_ORDER)
    val tracks = ArrayList<Track>()
    var totalCount = 0
}

fun normalize(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(DIACRITICS, "")
        .lowercase(Locale.ROOT)

private val DIACRITICS = Regex("\\p{Mn}+")

/** An indexed library, built once off the main thread. */
class Library(val tracks: List<Track>, val allFolderCounts: Map<String, Int>) {
    val byId: Map<Long, Track> = HashMap<Long, Track>(tracks.size * 2).also { m -> tracks.forEach { m[it.id] = it } }
    val isEmpty: Boolean get() = tracks.isEmpty()

    val albums: List<Album>
    val albumById: Map<Long, Album>
    val artists: List<Artist>
    val artistByName: Map<String, Artist>
    val genres: List<Genre>
    val songsAZ: List<Track>
    val letterIndex: Map<Char, Int>
    val recentlyAdded: List<Album>
    val folderRoot = FolderNode("", "Storage")
    val folderByPath = HashMap<String, FolderNode>()

    init {
        val albumArtists = HashMap<Long, String>()
        tracks.forEach { t -> t.albumArtist?.let { albumArtists[t.albumId] = it } }
        albums = tracks.groupBy { it.albumId }.map { (albumId, list) ->
            val sorted = list.sortedWith(compareBy<Track>({ it.trackNo }, { it.title }))
            val artist = albumArtists[albumId]
                ?: list.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key
                ?: "Unknown artist"
            Album(
                id = albumId,
                title = sorted.first().album,
                artist = artist,
                year = list.maxOf { it.year },
                genre = list.firstNotNullOfOrNull { it.genre },
                tracks = sorted,
                dateAdded = list.maxOf { it.dateAdded },
            )
        }.map { normalize(it.title) to it }.sortedBy { it.first }.map { it.second } // 2.16.0: keys made once, not per comparison
        albumById = albums.associateBy { it.id }

        val byArtist = HashMap<String, MutableList<Album>>()
        albums.forEach { a -> byArtist.getOrPut(a.artist) { ArrayList() }.add(a) }
        artists = byArtist.map { (name, list) ->
            val sortedAlbums = list.sortedWith(compareBy<Album>({ it.year }, { it.title }))
            Artist(name, sortedAlbums, sortedAlbums.flatMap { it.tracks })
        }.map { normalize(it.name) to it }.sortedBy { it.first }.map { it.second } // 2.16.0: keys made once, not per comparison
        artistByName = artists.associateBy { it.name }

        val byGenre = HashMap<String, MutableList<Track>>()
        tracks.forEach { t -> t.genre?.takeIf { it.isNotBlank() }?.let { g -> byGenre.getOrPut(g.trim()) { ArrayList() }.add(t) } }
        genres = byGenre.map { (name, list) ->
            val ids = list.map { it.albumId }.toHashSet()
            Genre(name, albums.filter { it.id in ids }, list)
        }.sortedByDescending { it.tracks.size }

        val keyed = tracks.map { normalize(it.title) to it }.sortedBy { it.first }
        songsAZ = keyed.map { it.second }
        val letters = LinkedHashMap<Char, Int>()
        keyed.forEachIndexed { i, (k, _) ->
            val c = k.firstOrNull()?.let { if (it.isLetter()) it.uppercaseChar() else '#' } ?: '#'
            if (c !in letters) letters[c] = i
        }
        letterIndex = letters

        recentlyAdded = albums.sortedByDescending { it.dateAdded }.take(60)

        folderByPath[""] = folderRoot
        for (t in tracks) {
            var node = folderRoot
            node.totalCount++
            if (t.folder.isNotEmpty()) {
                var acc = ""
                for (part in t.folder.split('/')) {
                    if (part.isEmpty()) continue
                    acc = if (acc.isEmpty()) part else "$acc/$part"
                    val parent = node
                    node = parent.children.getOrPut(part) { FolderNode(acc, part).also { folderByPath[acc] = it } }
                    node.totalCount++
                }
            }
            node.tracks += t
        }
    }

    fun albumOf(track: Track): Album? = albumById[track.albumId]

    companion object {
        val EMPTY = Library(emptyList(), emptyMap())
    }
}

object LibraryRepository {
    private const val COL_RATE = "samplerate"
    private const val COL_BITS = "bits_per_sample"
    private const val COL_BITRATE = "bitrate"

    fun load(context: Context): Library {
        // v2.14.0: a rescan lets albums that had no cover before try again.
        ArtCache.clearMissing()
        com.ondelune.player.ui.SleeveArt.clearMissing()
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val base = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.VOLUME_NAME,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.COMPOSER,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.GENRE,
        )
        // Opus (.opus, and Opus in .ogg) is often not flagged IS_MUSIC by the media scanner, so match it by name too.
        val m = MediaStore.Audio.Media.DISPLAY_NAME
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR (" +
            "(LOWER($m) LIKE '%.opus' OR LOWER($m) LIKE '%.ogg' OR LOWER($m) LIKE '%.oga' OR " +
            "${MediaStore.Audio.Media.MIME_TYPE} IN ('audio/opus', 'audio/ogg', 'application/ogg')) AND " +
            "${MediaStore.Audio.Media.IS_RINGTONE} = 0 AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0 AND " +
            "${MediaStore.Audio.Media.IS_ALARM} = 0)"
        var cursor: Cursor? = try {
            context.contentResolver.query(collection, base + arrayOf(COL_RATE, COL_BITS, COL_BITRATE), selection, null, null)
        } catch (e: Exception) {
            null
        }
        if (cursor == null) {
            cursor = try {
                context.contentResolver.query(collection, base, selection, null, null)
            } catch (e: Exception) {
                null
            }
        }

        val all = ArrayList<Track>()
        cursor?.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val artistCol = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val albumArtistCol = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
            val albumCol = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val durCol = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val trackCol = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val relCol = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            val volCol = c.getColumnIndex(MediaStore.Audio.Media.VOLUME_NAME)
            val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val addedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val yearCol = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
            val composerCol = c.getColumnIndex(MediaStore.Audio.Media.COMPOSER)
            val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val genreCol = c.getColumnIndex(MediaStore.Audio.Media.GENRE)
            val rateCol = c.getColumnIndex(COL_RATE)
            val bitsCol = c.getColumnIndex(COL_BITS)
            val bitrateCol = c.getColumnIndex(COL_BITRATE)
            if (idCol == -1) return Library.EMPTY

            fun str(col: Int): String? = if (col == -1 || c.isNull(col)) null else c.getString(col)
            fun int(col: Int): Int = if (col == -1 || c.isNull(col)) 0 else c.getInt(col)
            fun long(col: Int): Long = if (col == -1 || c.isNull(col)) 0L else c.getLong(col)

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val rawArtist = str(artistCol)
                val artist = if (rawArtist.isNullOrBlank() || rawArtist == "<unknown>") "Unknown artist" else rawArtist
                val albumArtist = str(albumArtistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                val name = str(nameCol) ?: "Untitled"
                val rel = (str(relCol) ?: "").trim('/')
                val rate = int(rateCol).takeIf { it > 0 }
                val bits = int(bitsCol).takeIf { it > 0 }
                val bitrate = int(bitrateCol).takeIf { it > 0 }
                all += Track(
                    id = id,
                    title = str(titleCol)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                    artist = artist,
                    album = str(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown album",
                    albumArtist = albumArtist,
                    albumId = long(albumIdCol),
                    durationMs = long(durCol),
                    trackNo = int(trackCol),
                    mime = str(mimeCol),
                    uri = ContentUris.withAppendedId(collection, id),
                    folder = rel,
                    volume = str(volCol),
                    path = str(dataCol),
                    fileName = name,
                    dateAdded = long(addedCol),
                    genre = str(genreCol)?.takeIf { it.isNotBlank() },
                    year = int(yearCol),
                    composer = str(composerCol)?.takeIf { it.isNotBlank() },
                    sampleRate = rate,
                    bits = bits,
                    sizeBytes = long(sizeCol),
                    bitrate = bitrate,
                )
            }
        }

        val folderCounts = HashMap<String, Int>()
        for (t in all) {
            val parts = t.folder.split('/').filter { it.isNotEmpty() }
            var acc = ""
            for ((i, p) in parts.withIndex()) {
                if (i >= 4) break
                acc = if (acc.isEmpty()) p else "$acc/$p"
                folderCounts[acc] = (folderCounts[acc] ?: 0) + 1
            }
        }

        val mode = Prefs.sourceMode
        val chosen = Prefs.chosenFolders.map { it.trim('/') }.filter { it.isNotEmpty() }
        val excluded = Prefs.excludedFolders.map { it.trim('/') }.filter { it.isNotEmpty() }
        val minMs = Prefs.minTrackSec * 1000L
        val filtered = all.filter { t ->
            val f = t.folder
            val inChosen = mode != "folders" || chosen.isEmpty() || chosen.any { f == it || f.startsWith("$it/") }
            val isExcluded = excluded.any { f == it || f.startsWith("$it/") }
            inChosen && !isExcluded && (t.durationMs <= 0L || t.durationMs >= minMs)
        }
        return Library(filtered, folderCounts)
    }
}

fun albumArtUri(albumId: Long): Uri =
    ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), albumId)

fun Track.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setAlbumArtist(albumArtist ?: artist)
                // v2.13.0: the car's now-playing detail line, e.g. "Kind of Blue · Hi-Res FLAC 24-bit / 96 kHz".
                .setDescription(qualityLine())
                // Served by Ondelune's own artwork provider, so Android Auto and the notification can read it.
                .setArtworkUri(com.ondelune.player.playback.CarArt.nowPlaying(albumId)) // v2.2.0: the Lock-screen record when on
                .build(),
        )
        .build()

/** v2.13.0: "Album · Hi-Res FLAC 24-bit / 96 kHz" (only the parts that are known). */
fun Track.qualityLine(): String {
    val hi = isLossless && ((bits ?: 0) > 16 || (sampleRate ?: 0) > 48_000)
    val parts = ArrayList<String>()
    bits?.takeIf { it > 0 && isLossless }?.let { parts += "$it-bit" }
    sampleRate?.takeIf { it > 0 }?.let { sr ->
        val khz = sr / 1000.0
        parts += if (sr % 1000 == 0) "${sr / 1000} kHz" else "${"%.1f".format(java.util.Locale.US, khz)} kHz"
    }
    val fmt = (if (hi) "Hi-Res " else "") + codec + (if (parts.isEmpty()) "" else " " + parts.joinToString(" / "))
    return if (album.isBlank()) fmt else "$album · $fmt"
}

/** Album artwork cache shared by the deck, the sleeves and the crate. */
object ArtCache {
    /** Bounded by memory (KiB), not by count, so large folder art cannot exhaust the heap. */
    private val cache = object : LruCache<Long, ImageBitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 8L).coerceIn(8L * 1024L, 64L * 1024L).toInt(),
    ) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = (value.width * value.height * 4 / 1024).coerceAtLeast(1)
    }
    private val missing = HashSet<Long>()
    private val folderNames = listOf("cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png", "front.png", "Cover.jpg", "Folder.jpg", "Front.jpg")

    @Synchronized
    fun peek(albumId: Long): ImageBitmap? = cache.get(albumId)

    @Synchronized
    fun isMissing(albumId: Long): Boolean = albumId in missing

    /** v2.14.0: covers added since (a rescan) get another chance. */
    @Synchronized
    fun clearMissing() {
        missing.clear()
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
        large.evictAll()
        missing.clear()
    }

    /** A few large covers for the full-width sleeve on the cover screen. */
    private val large = LruCache<Long, ImageBitmap>(3)

    @Synchronized
    fun peekLarge(albumId: Long): ImageBitmap? = large.get(albumId)

    fun loadLarge(context: Context, albumId: Long, track: Track?, size: Int = 1024): ImageBitmap? {
        peekLarge(albumId)?.let { return it }
        val resolver = context.contentResolver
        val dim = Size(size, size)
        val albumUri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
        var bitmap: Bitmap? = runCatching { resolver.loadThumbnail(albumUri, dim, null) }.getOrNull()
        if (bitmap == null && track != null) bitmap = runCatching { resolver.loadThumbnail(track.uri, dim, null) }.getOrNull()
        if (bitmap == null && track != null) bitmap = folderArt(context, track, size)
        val image = bitmap?.asImageBitmap() ?: return null
        synchronized(this) { large.put(albumId, image) }
        return image
    }

    fun load(context: Context, albumId: Long, track: Track?, size: Int = 384): ImageBitmap? {
        peek(albumId)?.let { return it }
        val resolver = context.contentResolver
        val dim = Size(size, size)
        val albumUri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
        var bitmap: Bitmap? = runCatching { resolver.loadThumbnail(albumUri, dim, null) }.getOrNull()
        if (bitmap == null && track != null) {
            bitmap = runCatching { resolver.loadThumbnail(track.uri, dim, null) }.getOrNull()
        }
        if (bitmap == null && track != null) bitmap = folderArt(context, track, size)
        val image = bitmap?.asImageBitmap()
        synchronized(this) {
            if (image != null) cache.put(albumId, image) else missing += albumId
        }
        return image
    }

    /**
     * A fresh, uncached bitmap of an album's art (MediaStore's album art, the file's embedded art, then folder
     * art), for Android Auto's artwork provider. The caller owns (and may recycle) it.
     */
    fun loadBitmap(context: Context, albumId: Long, track: Track?, size: Int): Bitmap? {
        val resolver = context.contentResolver
        val dim = Size(size, size)
        val albumUri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
        var bitmap: Bitmap? = runCatching { resolver.loadThumbnail(albumUri, dim, null) }.getOrNull()
        if (bitmap == null && track != null) bitmap = runCatching { resolver.loadThumbnail(track.uri, dim, null) }.getOrNull()
        if (bitmap == null && track != null) bitmap = runCatching { folderArt(context, track, size) }.getOrNull()
        return bitmap
    }

    private fun folderArt(context: Context, track: Track, size: Int): Bitmap? {
        val dir = track.path?.let { File(it).parentFile }
        if (dir != null) {
            for (n in folderNames) {
                val f = File(dir, n)
                val bmp = runCatching { if (f.canRead()) decodeSampled(f.readBytes(), size) else null }.getOrNull()
                if (bmp != null) return bmp
            }
        }
        for (n in folderNames.take(6)) {
            val bytes = Saf.readSibling(context, track, n) ?: continue
            decodeSampled(bytes, size)?.let { return it }
        }
        return null
    }

    fun decodeSampled(bytes: ByteArray, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

@Composable
fun rememberAlbumArt(albumId: Long?, track: Track?): ImageBitmap? {
    val context = LocalContext.current
    // v2.14.0: the value carries its album, so a reused list row never shows the previous album's cover.
    val art by produceState<Pair<Long?, ImageBitmap?>>(initialValue = albumId to albumId?.let { ArtCache.peek(it) }, albumId) {
        if (albumId == null) {
            value = null to null
            return@produceState
        }
        val cached = ArtCache.peek(albumId)
        value = if (cached != null) {
            albumId to cached
        } else if (!ArtCache.isMissing(albumId)) {
            albumId to withContext(Dispatchers.IO) { ArtCache.load(context, albumId, track) }
        } else {
            albumId to null
        }
    }
    return if (art.first == albumId) art.second else albumId?.let { ArtCache.peek(it) }
}

/** The album cover at up to 1024 px, falling back to the regular size while it loads. */
@Composable
fun rememberLargeAlbumArt(albumId: Long?, track: Track?): ImageBitmap? {
    val context = LocalContext.current
    val small = rememberAlbumArt(albumId, track)
    val big by produceState<Pair<Long?, ImageBitmap?>>(initialValue = albumId to albumId?.let { ArtCache.peekLarge(it) }, albumId) {
        value = if (albumId == null) {
            null to null
        } else {
            albumId to (ArtCache.peekLarge(albumId) ?: withContext(Dispatchers.IO) { runCatching { ArtCache.loadLarge(context, albumId, track) }.getOrNull() })
        }
    }
    val bigNow = if (big.first == albumId) big.second else albumId?.let { ArtCache.peekLarge(it) }
    return bigNow ?: small
}
