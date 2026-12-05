package com.ondelune.player.library

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val trackNo: Int,
    val mime: String?,
    val uri: Uri,
)

data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val tracks: List<Track>,
)

class Library(val albums: List<Album>, val tracks: List<Track>) {
    val byId: Map<Long, Track> = tracks.associateBy { it.id }
    val isEmpty: Boolean get() = tracks.isEmpty()
}

object LibraryRepository {

    fun load(context: Context): Library {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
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
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sort = "${MediaStore.Audio.Media.ALBUM} COLLATE NOCASE ASC, ${MediaStore.Audio.Media.TRACK} ASC"

        val tracks = ArrayList<Track>()
        val albumArtists = HashMap<Long, String>()
        context.contentResolver.query(collection, projection, selection, null, sort)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumArtistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val trackCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val rawArtist = c.getString(artistCol)
                val artist = if (rawArtist.isNullOrBlank() || rawArtist == "<unknown>") "Unknown artist" else rawArtist
                val albumId = c.getLong(albumIdCol)
                val albumArtist = c.getString(albumArtistCol)
                if (!albumArtist.isNullOrBlank() && albumArtist != "<unknown>") albumArtists[albumId] = albumArtist
                tracks += Track(
                    id = id,
                    title = c.getString(titleCol)?.takeIf { it.isNotBlank() } ?: (c.getString(nameCol) ?: "Untitled"),
                    artist = artist,
                    album = c.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown album",
                    albumId = albumId,
                    durationMs = c.getLong(durCol),
                    trackNo = c.getInt(trackCol),
                    mime = c.getString(mimeCol),
                    uri = ContentUris.withAppendedId(collection, id),
                )
            }
        }

        val albums = tracks.groupBy { it.albumId }.map { (albumId, list) ->
            val sorted = list.sortedBy { it.trackNo }
            val artist = albumArtists[albumId]
                ?: list.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key
                ?: "Unknown artist"
            Album(albumId, sorted.first().album, artist, sorted)
        }.sortedBy { it.title.lowercase() }

        return Library(albums, albums.flatMap { it.tracks })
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
                .setArtworkUri(albumArtUri(albumId))
                .build(),
        )
        .build()

/** Album artwork cache shared by the deck and the sleeve rail. */
object ArtCache {
    private val cache = LruCache<Long, ImageBitmap>(70)
    private val missing = HashSet<Long>()

    @Synchronized
    fun peek(albumId: Long): ImageBitmap? = cache.get(albumId)

    @Synchronized
    fun isMissing(albumId: Long): Boolean = albumId in missing

    fun load(context: Context, albumId: Long, fallback: Uri?): ImageBitmap? {
        peek(albumId)?.let { return it }
        val resolver = context.contentResolver
        val size = Size(384, 384)
        val albumUri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
        val bitmap: Bitmap? = runCatching { resolver.loadThumbnail(albumUri, size, null) }.getOrNull()
            ?: fallback?.let { uri -> runCatching { resolver.loadThumbnail(uri, size, null) }.getOrNull() }
        val image = bitmap?.asImageBitmap()
        synchronized(this) {
            if (image != null) cache.put(albumId, image) else missing += albumId
        }
        return image
    }
}

@Composable
fun rememberAlbumArt(albumId: Long?, fallback: Uri?): ImageBitmap? {
    val context = LocalContext.current
    val art by produceState(initialValue = albumId?.let { ArtCache.peek(it) }, albumId) {
        if (albumId == null) {
            value = null
            return@produceState
        }
        val cached = ArtCache.peek(albumId)
        if (cached != null) {
            value = cached
        } else if (!ArtCache.isMissing(albumId)) {
            value = withContext(Dispatchers.IO) { ArtCache.load(context, albumId, fallback) }
        }
    }
    return art
}
