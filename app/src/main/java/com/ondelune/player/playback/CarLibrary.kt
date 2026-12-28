package com.ondelune.player.playback

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.ondelune.player.Prefs
import com.ondelune.player.R
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.library.Album
import com.ondelune.player.library.ArtCache
import com.ondelune.player.library.Library
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.library.SearchIndex
import com.ondelune.player.library.Track
import com.ondelune.player.library.normalize
import com.ondelune.player.library.toMediaItem
import com.ondelune.player.store.Playlist
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.SmartList
import com.ondelune.player.store.Store
import com.ondelune.player.ui.PlayContext
import com.ondelune.player.ui.folderSongOrder
import com.ondelune.player.ui.folderTracks
import com.ondelune.player.ui.naturalOrder
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** content:// artwork that Android Auto (and the notification) can read; Auto cannot open file paths. */
object CarArt {
    const val AUTHORITY = "com.ondelune.player.art"

    fun album(albumId: Long): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("album").appendPath(albumId.toString()).build()

    /**
     * v2.2.0: the playing song's artwork for the lock screen and the Now Bar: with "Lock-screen record" on, the album
     * pressed as a record (the cover as its label). The path stays album/<id> (album keys and the widget read it);
     * only a query asks the provider for the record look.
     */
    fun nowPlaying(albumId: Long): Uri {
        val record = runCatching { Prefs.lockRecord }.getOrDefault(false)
        // v2.13.0: "np" marks now-playing art, which Android Auto shows as the Noir turntable.
        val b = album(albumId).buildUpon().appendQueryParameter(NOW_PLAYING, "1")
        if (record) b.appendQueryParameter(LOOK, LOOK_RECORD)
        return b.build()
    }

    const val NOW_PLAYING = "np"

    const val LOOK = "look"
    const val LOOK_RECORD = "record"

    fun list(kind: String, id: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(kind).appendPath(id).build()

    /** v0.7: the home-screen widget's images (record frames, sleeve, background), in cache/[WIDGET_DIR]. */
    const val WIDGET_DIR = "widget"

    fun widget(name: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("widget").appendPath(name).build()

    val WIDGET_NAME = Regex("^[a-z0-9_-]{1,60}\\.png$")
}

/** A queue resolved from a car request: the tracks, where to start, and the "Playing from" context. */
class CarQueue(val tracks: List<Track>, val start: Int, val context: PlayContext?, val shuffle: Boolean = false)

/**
 * The Android Auto browse tree, built from the same library, playlists, smart lists and statistics as the
 * phone. Everything here may block (MediaStore, files) and is called off the main thread.
 *
 * Ids: "root", "tab:playlists", "tab:recent", "tab:albums", "tab:artists", "tab:folders", "folder:<encoded path>",
 * "shuffle:all", "album:<id>",
 * "playlist:<id>", "smart:<id>", "artist:<encoded name>", "track:<id>" and "track:<id>@<parent id>" (a track
 * inside an album or list: it plays that album or list from the track).
 */
object CarLibrary {
    const val ROOT = "root"
    const val TAB_PLAYLISTS = "tab:playlists"
    const val TAB_RECENT = "tab:recent"
    const val TAB_ALBUMS = "tab:albums"
    const val TAB_ARTISTS = "tab:artists"
    const val SHUFFLE = "shuffle:all"
    const val INFO = "info:open-phone"
    /** v0.9.5: folder browsing; children are "folder:<encoded path>" nodes (browsable and playable, recursive). */
    const val TAB_FOLDERS = "tab:folders"
    /** v0.9.5: a drawn navy-and-gold record for nodes without their own cover (tabs, Shuffle all, artists without art). */
    private val MARK_ART: Uri get() = CarArt.list("playlist", MARK_ID)
    const val MARK_ID = "_ondelune"
    /** v2.13.0: "Shuffle all" has its own art id (the Noir shuffle sleeve in the car). */
    const val SHUFFLE_ART_ID = "_shuffle"
    private val SHUFFLE_ART: Uri get() = CarArt.list("playlist", SHUFFLE_ART_ID)

    // Content-style keys read by Android Auto (androidx.media's MediaConstants), as raw strings so no new
    // dependency is needed. Values: 1 = list, 2 = grid, 3 = category list, 4 = category grid.
    const val STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
    const val STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
    const val STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
    const val STYLE_SINGLE = "android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
    const val STYLE_GROUP = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
    const val SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
    const val LIST = 1
    const val GRID = 2
    const val CATEGORY_LIST = 3

    private val lock = Any()
    @Volatile private var lib: Library? = null
    @Volatile private var index: SearchIndex? = null
    private var loadedAt = 0L

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The library, loaded on demand (the service may start before any activity) and refreshed every few minutes. */
    fun library(context: Context): Library? {
        if (!hasPermission(context)) return null
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            val cur = lib
            if (cur != null && now - loadedAt < 5 * 60_000L) return cur
            val fresh = runCatching { LibraryRepository.load(context) }.getOrNull() ?: return cur
            lib = fresh
            index = null
            loadedAt = now
            return fresh
        }
    }

    private fun searchIndex(lib: Library): SearchIndex {
        index?.let { return it }
        val made = SearchIndex(lib)
        index = made
        return made
    }

    fun isBrowseId(id: String): Boolean =
        id == SHUFFLE || id.startsWith("track:") || id.startsWith("album:") || id.startsWith("playlist:") ||
            id.startsWith("smart:") || id.startsWith("artist:") || id.startsWith("folder:")

    // ---------------------------------------------------------------- Items

    private fun extras(vararg pairs: Pair<String, Any>): Bundle = Bundle().apply {
        for ((k, v) in pairs) {
            when (v) {
                is Int -> putInt(k, v)
                is String -> putString(k, v)
                is Boolean -> putBoolean(k, v)
            }
        }
    }

    private fun folder(id: String, title: String, type: Int, extras: Bundle?, playable: Boolean = false, subtitle: String? = null, art: Uri? = null): MediaItem {
        val md = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(true)
            .setIsPlayable(playable)
            .setMediaType(type)
        if (subtitle != null) md.setSubtitle(subtitle)
        md.setArtworkUri(art ?: MARK_ART)
        if (extras != null) md.setExtras(extras)
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(md.build()).build()
    }

    fun rootItem(): MediaItem = folder(ROOT, "Ondelune", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, null)

    /** The root's own hints: browsable children as a grid, playable children as a list, search supported. */
    fun rootExtras(): Bundle = extras(STYLE_SUPPORTED to true, STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to LIST, SEARCH_SUPPORTED to true)

    private fun infoItem(): MediaItem = MediaItem.Builder()
        .setMediaId(INFO)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle("Open Ondelune on your phone to add music")
                .setIsBrowsable(false)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                .build(),
        )
        .build()

    private fun groupOf(title: String): String {
        val c = normalize(title).firstOrNull() ?: return "#"
        return if (c.isLetter()) c.uppercaseChar().toString() else "#"
    }

    private fun albumItem(a: Album, group: Boolean): MediaItem {
        val ex = if (group) extras(STYLE_PLAYABLE to LIST, STYLE_GROUP to groupOf(a.title)) else extras(STYLE_PLAYABLE to LIST)
        return folder("album:${a.id}", a.title, MediaMetadata.MEDIA_TYPE_ALBUM, ex, playable = true, subtitle = a.artist, art = CarArt.album(a.id))
    }

    private fun trackItem(t: Track, parent: String?, numbered: Boolean): MediaItem {
        val md = MediaMetadata.Builder()
            .setTitle(t.title)
            .setSubtitle(if (numbered && t.number > 0) "${t.number} · ${t.artist}" else t.artist)
            .setArtist(t.artist)
            .setAlbumTitle(t.album)
            .setArtworkUri(CarArt.album(t.albumId))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        val id = if (parent != null) "track:${t.id}@$parent" else "track:${t.id}"
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(md).build()
    }

    private fun playlistItem(p: Playlist): MediaItem =
        folder("playlist:${p.id}", p.name, MediaMetadata.MEDIA_TYPE_PLAYLIST, extras(STYLE_PLAYABLE to LIST), playable = true,
            subtitle = countOf(p.trackIds.size, "song"), art = CarArt.list("playlist", p.id)) // v2.2.0 polish: "1 song", not "1 songs"

    private fun smartItem(s: SmartList): MediaItem =
        folder("smart:${s.id}", s.name.ifBlank { "Smart list" }, MediaMetadata.MEDIA_TYPE_PLAYLIST, extras(STYLE_PLAYABLE to LIST), playable = true,
            subtitle = "Smart list", art = CarArt.list("smart", s.id))

    private fun artistItem(name: String, albums: Int, art: Uri? = null): MediaItem =
        folder("artist:${Uri.encode(name)}", name, MediaMetadata.MEDIA_TYPE_ARTIST, extras(STYLE_BROWSABLE to GRID), playable = true,
            subtitle = if (albums == 1) "1 album" else "$albums albums", art = art)

    private fun countOf(n: Int, one: String): String = if (n == 1) "1 $one" else "$n ${one}s"

    private fun artistArt(lib: Library, name: String): Uri? = lib.artistByName[name]?.albums?.firstOrNull()?.let { CarArt.album(it.id) }

    // ---------------------------------------------------------------- Folders (v0.9.5)

    private fun folderId(path: String): String = "folder:" + Uri.encode(path)

    private fun folderPath(id: String): String = Uri.decode(id.removePrefix("folder:"))

    private fun folderItem(node: com.ondelune.player.library.FolderNode): MediaItem {
        val first = node.tracks.firstOrNull() ?: runCatching { folderTracks(node).firstOrNull() }.getOrNull()
        val subs = node.children.size
        val sub = when {
            // v2.2.0 polish: singular counts ("1 folder · 1 song") on the car's folder rows.
            subs > 0 && node.tracks.isNotEmpty() -> countOf(subs, "folder") + " · " + countOf(node.tracks.size, "song")
            subs > 0 -> countOf(subs, "folder")
            else -> countOf(node.totalCount.coerceAtLeast(node.tracks.size), "song")
        }
        return folder(folderId(node.path), node.name.ifBlank { "Storage" }, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            extras(STYLE_BROWSABLE to LIST, STYLE_PLAYABLE to LIST), playable = true, subtitle = sub,
            art = first?.let { CarArt.album(it.albumId) })
    }

    private fun folderChildren(lib: Library, path: String): List<MediaItem> {
        val node = lib.folderByPath[path] ?: return emptyList()
        val parent = folderId(path)
        val dirs = node.children.values.sortedWith { a, b -> naturalOrder.compare(a.name, b.name) }.map { folderItem(it) }
        val songs = node.tracks.sortedWith(folderSongOrder).map { trackItem(it, parent, numbered = true) }
        return dirs + songs
    }

    /** The top of the folder tree: skips single-child chains ("storage/emulated/0/Music") so the car opens on real folders. */
    private fun folderTop(lib: Library): String {
        var node = lib.folderRoot
        while (node.tracks.isEmpty() && node.children.size == 1) node = node.children.values.first()
        return node.path
    }

    private fun shuffleItem(): MediaItem = MediaItem.Builder()
        .setMediaId(SHUFFLE)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle("Shuffle all")
                .setSubtitle("Your whole library")
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                .setArtworkUri(SHUFFLE_ART)
                .build(),
        )
        .build()

    private fun allSmartLists(): List<SmartList> = Store.smartLists() + SmartEngine.presets + SmartEngine.moodLists

    private fun smartById(id: String): SmartList? = allSmartLists().firstOrNull { it.id == id }

    private fun smartTracks(s: SmartList, lib: Library): List<Track> =
        runCatching { SmartEngine.evaluate(s, lib, Store.favourites(), Store.allStats()) }.getOrDefault(emptyList())

    private fun playlistTracks(p: Playlist, lib: Library): List<Track> = p.trackIds.mapNotNull { lib.byId[it] }

    private fun <T> page(list: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0 || page < 0) return list
        val from = page.toLong() * pageSize.toLong()
        if (from >= list.size) return emptyList()
        val to = minOf(list.size.toLong(), from + pageSize.toLong())
        return list.subList(from.toInt(), to.toInt())
    }

    /** One page of a node's children. Without permission or music the root holds a single "open your phone" line. */
    fun children(context: Context, parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val lib = library(context)
        if (lib == null || lib.isEmpty) return if (parentId == ROOT) listOf(infoItem()) else emptyList()
        val all: List<MediaItem> = when {
            // v2.13.0 Noir: four tabs (Android Auto shows at most four); Folders lives at the top of Albums.
            parentId == ROOT -> listOf(
                folder(TAB_RECENT, "Record Room", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to GRID)),
                folder(TAB_PLAYLISTS, "Crates", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to GRID)),
                folder(TAB_ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to LIST)),
                folder(TAB_ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, extras(STYLE_BROWSABLE to CATEGORY_LIST)),
            )
            parentId == TAB_FOLDERS -> runCatching { folderChildren(lib, folderTop(lib)) }.getOrDefault(emptyList())
            parentId.startsWith("folder:") -> runCatching { folderChildren(lib, folderPath(parentId)) }.getOrDefault(emptyList())
            parentId == TAB_PLAYLISTS -> Store.playlists().map { playlistItem(it) } + allSmartLists().map { smartItem(it) }
            parentId == TAB_RECENT -> recent(lib)
            parentId == TAB_ALBUMS -> listOf(
                grouped(folder(TAB_FOLDERS, "Folders", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, extras(STYLE_BROWSABLE to LIST, STYLE_PLAYABLE to LIST), subtitle = "Browse by folder"), "Browse"),
            ) + lib.albums.map { albumItem(it, group = true) }
            parentId == TAB_ARTISTS -> lib.artists.map { artistItem(it.name, it.albums.size, it.albums.firstOrNull()?.let { a -> CarArt.album(a.id) }) }
            parentId.startsWith("album:") -> {
                val a = parentId.removePrefix("album:").toLongOrNull()?.let { lib.albumById[it] }
                a?.tracks?.map { trackItem(it, parentId, numbered = true) } ?: emptyList()
            }
            parentId.startsWith("playlist:") -> {
                val p = Store.playlist(parentId.removePrefix("playlist:"))
                if (p == null) emptyList() else playlistTracks(p, lib).map { trackItem(it, parentId, numbered = false) }
            }
            parentId.startsWith("smart:") -> {
                val s = smartById(parentId.removePrefix("smart:"))
                if (s == null) emptyList() else smartTracks(s, lib).map { trackItem(it, parentId, numbered = false) }
            }
            parentId.startsWith("artist:") -> {
                val a = lib.artistByName[Uri.decode(parentId.removePrefix("artist:"))]
                a?.albums?.map { albumItem(it, group = false) } ?: emptyList()
            }
            else -> emptyList()
        }
        return page(all, page, pageSize)
    }

    /** "Shuffle all" first, then what was playing last (a playlist or smart list) and the recently played albums. */
    private fun recent(lib: Library): List<MediaItem> {
        // v2.13.0 Noir "Record Room": Now spinning (the last list or album, and Shuffle all), Your crates, Recently spun.
        val out = ArrayList<MediaItem>()
        val ctx = PlayContext.fromJson(Prefs.playContext)
        var lastId: String? = null
        when (ctx?.kind) {
            PlayContext.PLAYLIST -> Store.playlist(ctx.id)?.let { out += grouped(playlistItem(it), NOW_SPINNING); lastId = "playlist:${it.id}" }
            PlayContext.SMART -> smartById(ctx.id)?.let { out += grouped(smartItem(it), NOW_SPINNING); lastId = "smart:${it.id}" }
            PlayContext.ALBUM -> ctx.id.toLongOrNull()?.let { lib.albumById[it] }?.let { out += grouped(albumItem(it, group = false), NOW_SPINNING); lastId = "album:${it.id}" }
        }
        out += grouped(shuffleItem(), NOW_SPINNING)
        val crates = Store.playlists().map { playlistItem(it) } + allSmartLists().map { smartItem(it) }
        crates.filter { it.mediaId != lastId }.take(12).forEach { out += grouped(it, YOUR_CRATES) }
        val spun = ArrayList<MediaItem>()
        val seen = HashSet<Long>()
        Store.allStats().entries
            .filter { it.value.lastPlayed > 0L }
            .sortedByDescending { it.value.lastPlayed }
            .forEach { (id, _) ->
                if (seen.size >= 40) return@forEach
                val t = lib.byId[id] ?: return@forEach
                if (seen.add(t.albumId)) lib.albumById[t.albumId]?.let { spun += albumItem(it, group = false) }
            }
        if (seen.isEmpty()) lib.recentlyAdded.take(20).forEach { spun += albumItem(it, group = false) }
        spun.filter { it.mediaId != lastId }.forEach { out += grouped(it, RECENTLY_SPUN) }
        return out
    }

    private const val NOW_SPINNING = "Now spinning"
    private const val YOUR_CRATES = "Your crates"
    private const val RECENTLY_SPUN = "Recently spun"

    /** v2.13.0: the same item under a section header (Android Auto groups neighbours with the same title). */
    private fun grouped(item: MediaItem, group: String): MediaItem {
        val md = item.mediaMetadata
        val ex = Bundle(md.extras ?: Bundle())
        ex.putString(STYLE_GROUP, group)
        return item.buildUpon().setMediaMetadata(md.buildUpon().setExtras(ex).build()).build()
    }

    /** A single item by id (Android Auto asks for these, e.g. for the now-playing queue). */
    fun item(context: Context, id: String): MediaItem? {
        if (id == ROOT) return rootItem()
        if (id == SHUFFLE) return shuffleItem()
        val lib = library(context) ?: return null
        return when {
            id.startsWith("track:") -> {
                val tid = id.removePrefix("track:").substringBefore('@').toLongOrNull() ?: return null
                val parent = id.substringAfter('@', "").ifEmpty { null }
                lib.byId[tid]?.let { trackItem(it, parent, numbered = parent?.startsWith("album:") == true) }
            }
            id.startsWith("album:") -> id.removePrefix("album:").toLongOrNull()?.let { lib.albumById[it] }?.let { albumItem(it, group = false) }
            id.startsWith("playlist:") -> Store.playlist(id.removePrefix("playlist:"))?.let { playlistItem(it) }
            id.startsWith("smart:") -> smartById(id.removePrefix("smart:"))?.let { smartItem(it) }
            id.startsWith("artist:") -> lib.artistByName[Uri.decode(id.removePrefix("artist:"))]?.let { artistItem(it.name, it.albums.size, artistArt(lib, it.name)) }
            id.startsWith("folder:") -> lib.folderByPath[folderPath(id)]?.let { folderItem(it) }
            // v2.14.0: the Folders entry lives inside Albums, and the queue's own items use plain track ids.
            id == TAB_FOLDERS -> folder(TAB_FOLDERS, "Folders", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, extras(STYLE_BROWSABLE to LIST, STYLE_PLAYABLE to LIST), subtitle = "Browse by folder")
            id.toLongOrNull() != null -> lib.byId[id.toLong()]?.let { trackItem(it, null, numbered = false) }
            else -> children(context, ROOT, 0, Int.MAX_VALUE).firstOrNull { it.mediaId == id }
        }
    }

    // ---------------------------------------------------------------- Playback from the car

    /** Resolves a browse id into a queue and records "Playing from" so the phone shows the same. */
    fun resolve(context: Context, id: String): CarQueue? {
        val lib = library(context) ?: return null
        val q: CarQueue? = when {
            id == SHUFFLE -> {
                val all = lib.songsAZ
                if (all.isEmpty()) null else CarQueue(all, (Math.random() * all.size).toInt().coerceIn(0, all.size - 1), null, shuffle = true)
            }
            id.startsWith("track:") -> {
                val tid = id.removePrefix("track:").substringBefore('@').toLongOrNull()
                val track = tid?.let { lib.byId[it] }
                val parent = id.substringAfter('@', "")
                if (track == null) {
                    null
                } else {
                    // The parent is an album, playlist or smart list; never another track (no nested recursion).
                    val base = if (parent.isNotEmpty() && !parent.startsWith("track:")) resolve(context, parent) else null
                    val inParent = base?.tracks?.indexOfFirst { it.id == track.id } ?: -1
                    if (base != null && inParent >= 0) {
                        CarQueue(base.tracks, inParent, base.context)
                    } else {
                        // A track on its own (search): its album, from that track.
                        val album = lib.albumOf(track)
                        val i = album?.tracks?.indexOfFirst { it.id == track.id } ?: -1
                        if (album != null && i >= 0) CarQueue(album.tracks, i, albumContext(album)) else CarQueue(listOf(track), 0, null)
                    }
                }
            }
            id.startsWith("album:") -> id.removePrefix("album:").toLongOrNull()?.let { lib.albumById[it] }?.let { CarQueue(it.tracks, 0, albumContext(it)) }
            id.startsWith("playlist:") -> Store.playlist(id.removePrefix("playlist:"))?.let { p ->
                CarQueue(playlistTracks(p, lib), 0, PlayContext(PlayContext.PLAYLIST, p.id, p.name))
            }
            id.startsWith("smart:") -> smartById(id.removePrefix("smart:"))?.let { s ->
                CarQueue(smartTracks(s, lib), 0, PlayContext(PlayContext.SMART, s.id, s.name.ifBlank { "Smart list" }))
            }
            id.startsWith("artist:") -> lib.artistByName[Uri.decode(id.removePrefix("artist:"))]?.let { CarQueue(it.tracks, 0, null) }
            id.startsWith("folder:") -> lib.folderByPath[folderPath(id)]?.let { n -> runCatching { CarQueue(folderTracks(n), 0, null) }.getOrNull() }
            else -> null
        }
        return q?.takeIf { it.tracks.isNotEmpty() }
    }

    private fun albumContext(a: Album): PlayContext = PlayContext(PlayContext.ALBUM, a.id.toString(), a.title)

    /** Records where the queue came from, as the phone's own crate does. */
    fun remember(q: CarQueue) {
        Prefs.playContext = q.context?.toJson() ?: ""
    }

    fun mediaItems(q: CarQueue): List<MediaItem> = q.tracks.map { it.toMediaItem() }

    // ---------------------------------------------------------------- Search and voice

    /** Search results for the car's search screen: songs, then albums, artists and lists. */
    fun search(context: Context, query: String): List<MediaItem> {
        val lib = library(context) ?: return emptyList()
        if (query.isBlank()) return emptyList()
        val r = runCatching { searchIndex(lib).search(query, emptySet(), emptyMap(), 30) }.getOrNull() ?: return emptyList()
        val out = ArrayList<MediaItem>()
        r.songs.take(20).forEach { out += trackItem(it.track, null, numbered = false) }
        r.albums.take(10).forEach { out += albumItem(it.album, group = false) }
        r.artists.take(5).forEach { out += artistItem(it.artist.name, it.artist.albums.size, it.artist.albums.firstOrNull()?.let { a -> CarArt.album(a.id) }) }
        val nq = normalize(query)
        Store.playlists().filter { normalize(it.name).contains(nq) }.take(5).forEach { out += playlistItem(it) }
        allSmartLists().filter { normalize(it.name).contains(nq) }.take(5).forEach { out += smartItem(it) }
        return out
    }

    /**
     * "Play … on Ondelune": the best match. Android's focus extras (song, album, artist) are honoured when
     * the assistant sends them; otherwise the closest song wins, then an album, an artist or a playlist.
     */
    fun playFromSearch(context: Context, query: String, extras: Bundle?): CarQueue? {
        val lib = library(context) ?: return null
        val focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)
        val r = runCatching { searchIndex(lib).search(query, emptySet(), emptyMap(), 10) }.getOrNull()
        val song = r?.songs?.firstOrNull()
        val album = r?.albums?.firstOrNull()
        val artist = r?.artists?.firstOrNull()
        when (focus) {
            MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE -> album?.let { return resolve(context, "album:${it.album.id}") }
            MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE -> artist?.let { return resolve(context, "artist:${Uri.encode(it.artist.name)}") }
            MediaStore.Audio.Media.ENTRY_CONTENT_TYPE -> song?.let { return resolve(context, "track:${it.track.id}") }
        }
        val nq = normalize(query).trim()
        val playlist = Store.playlists().firstOrNull { normalize(it.name).trim() == nq }
            ?: Store.playlists().firstOrNull { nq.isNotEmpty() && normalize(it.name).contains(nq) }
        val smart = allSmartLists().firstOrNull { normalize(it.name).trim() == nq }
        val listScore = when {
            playlist != null && normalize(playlist.name).trim() == nq -> 1000
            smart != null -> 1000
            playlist != null -> 1
            else -> 0
        }
        val s = song?.score ?: 0
        val a = album?.score ?: 0
        val ar = artist?.score ?: 0
        return when {
            listScore >= 1000 && listScore > s -> if (playlist != null && normalize(playlist.name).trim() == nq) resolve(context, "playlist:${playlist.id}") else smart?.let { resolve(context, "smart:${it.id}") }
            song != null && s >= a && s >= ar -> resolve(context, "track:${song.track.id}")
            album != null && a >= ar -> resolve(context, "album:${album.album.id}")
            artist != null -> resolve(context, "artist:${Uri.encode(artist.artist.name)}")
            playlist != null -> resolve(context, "playlist:${playlist.id}")
            else -> null
        }
    }

    // ---------------------------------------------------------------- Artwork files

    private val artLock = Any()

    /** The JPEG for an album, playlist or smart list, made once and kept in the cache directory. */
    fun artFile(context: Context, kind: String, id: String): File? {
        val dir = File(context.cacheDir, "carart").apply { mkdirs() }
        val png = kind.startsWith("noir") // v2.13.0: the Noir sleeves have transparent edges
        val albumLike = kind == "album" || kind == "record" || kind == "noiralbum" || kind == "noirtt"
        val file = File(dir, "${kind}_$id.${if (png) "png" else "jpg"}")
        // v0.9.5: an album drawn as a placeholder (art not readable yet) is retried after 10 minutes instead of kept forever.
        val phMark = File(dir, "${kind}_$id.ph")
        synchronized(artLock) {
            val age = System.currentTimeMillis() - file.lastModified()
            val fresh = file.exists() && (if (albumLike) !phMark.exists() || age < 10L * 60_000L else age < 6L * 3_600_000L)
            if (fresh) return file
            madePlaceholder = false
            val bmp = runCatching { makeArt(context, kind, id) }.getOrNull() ?: return if (file.exists()) file else null
            if (albumLike) {
                if (madePlaceholder) runCatching { phMark.createNewFile() } else phMark.delete()
            }
            val tmp = File(dir, "${kind}_$id.tmp")
            val ok = runCatching {
                FileOutputStream(tmp).use { if (png) bmp.compress(Bitmap.CompressFormat.PNG, 100, it) else bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                tmp.renameTo(file)
            }.getOrDefault(false)
            bmp.recycle()
            if (!ok) tmp.delete()
            return if (file.exists()) file else null
        }
    }

    private const val ART = 768

    /** v0.9.5: album covers for the lock screen / Now Bar and the car, at up to 1024 px. */
    private const val ART_ALBUM = 1024

    /** Set by [makeArt] (under [artLock]) when it drew a placeholder instead of real art. */
    private var madePlaceholder = false

    private fun makeArt(context: Context, kind: String, id: String): Bitmap? {
        // v2.13.0 Noir Listening Bar (Android Auto only): sleeves, the shuffle sleeve and the turntable.
        if (kind == "noirshuffle") return plate(context, R.drawable.car_noir_shuffle)
        if (kind == "noiralbum" || kind == "noirtt" || kind == "noirplaylist" || kind == "noirsmart") {
            val inner = makeArt(context, if (kind == "noirtt" || kind == "noiralbum") "album" else kind.removePrefix("noir"), id) ?: return null
            return try {
                if (kind == "noirtt") noirTurntable(context, inner, hiRes(context, id)) else noirSleeve(context, inner)
            } finally {
                if (!inner.isRecycled) inner.recycle()
            }
        }
        if (kind == "record") {
            // v2.2.0: the album pressed as a record (the provider's "?look=record"); placeholder rules as for the album.
            val cover = makeArt(context, "album", id) ?: return null
            return try {
                pressed(context, cover)
            } finally {
                if (!cover.isRecycled) cover.recycle()
            }
        }
        val lib = library(context)
        if (kind == "album") {
            val albumId = id.toLongOrNull() ?: return null
            // Only albums of the library: an unknown id makes no file, so the cache cannot be filled from outside.
            val album = lib?.albumById?.get(albumId) ?: return null
            val real = ArtCache.loadBitmap(context, albumId, album.tracks.firstOrNull(), ART_ALBUM)
            if (real != null) return capped(real)
            madePlaceholder = true
            return placeholder(album.title)
        }
        if (kind == "playlist" && (id == MARK_ID || id == SHUFFLE_ART_ID)) return placeholder(id)
        if (kind != "playlist" && kind != "smart") return null
        if (lib == null) return null
        val tracks: List<Track> = (if (kind == "playlist") Store.playlist(id)?.let { playlistTracks(it, lib) } else smartById(id)?.let { smartTracks(it, lib) })
            ?: return null
        val albums = LinkedHashMap<Long, Track>()
        for (t in tracks) {
            if (albums.size >= 4) break
            if (!albums.containsKey(t.albumId)) albums[t.albumId] = t
        }
        val covers = albums.entries.mapNotNull { e -> ArtCache.loadBitmap(context, e.key, e.value, ART / 2) }
        val out = when {
            covers.size >= 4 -> collage(covers.take(4))
            covers.isNotEmpty() -> scaled(covers.first())
            else -> placeholder(id)
        }
        covers.forEach { c -> if (!c.isRecycled) c.recycle() }
        return out
    }

    /** Keeps the longest side at or under [ART_ALBUM] px (thumbnails can come back larger than asked). */
    private fun capped(src: Bitmap): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= ART_ALBUM) return src
        val k = ART_ALBUM.toFloat() / longest
        val out = Bitmap.createScaledBitmap(src, (src.width * k).toInt().coerceAtLeast(1), (src.height * k).toInt().coerceAtLeast(1), true)
        if (out !== src) src.recycle()
        return out
    }

    /** v0.9.5: the cached track for a media id, without loading the library (null when not loaded yet). */
    fun cachedTrack(mediaId: String): Track? {
        val id = mediaId.toLongOrNull() ?: return null
        return lib?.byId?.get(id)
    }

    private fun scaled(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(ART, ART, Bitmap.Config.ARGB_8888)
        val side = minOf(src.width, src.height)
        val sx = (src.width - side) / 2
        val sy = (src.height - side) / 2
        Canvas(out).drawBitmap(src, Rect(sx, sy, sx + side, sy + side), Rect(0, 0, ART, ART), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** A 2x2 collage of the first four album covers. */
    private fun collage(covers: List<Bitmap>): Bitmap {
        val out = Bitmap.createBitmap(ART, ART, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val half = ART / 2
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        covers.forEachIndexed { i, b ->
            val side = minOf(b.width, b.height)
            val sx = (b.width - side) / 2
            val sy = (b.height - side) / 2
            val x = (i % 2) * half
            val y = (i / 2) * half
            c.drawBitmap(b, Rect(sx, sy, sx + side, sy + side), Rect(x, y, x + half, y + half), paint)
        }
        return out
    }

    /**
     * v2.2.0 Lock-screen record: [cover] as the label of a black vinyl record (the room's top-down record photo when
     * available), over a softly blurred, darkened copy of the cover. Square, [ART_ALBUM] px.
     */
    private fun pressed(context: Context, cover: Bitmap): Bitmap {
        val n = ART_ALBUM
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val side = minOf(cover.width, cover.height).coerceAtLeast(1)
        val sx = (cover.width - side) / 2
        val sy = (cover.height - side) / 2
        val src = Rect(sx, sy, sx + side, sy + side)
        val smooth = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // The backdrop: the cover blurred (down to 24 px and back) and darkened.
        val tiny = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        Canvas(tiny).drawBitmap(cover, src, Rect(0, 0, 24, 24), smooth)
        c.drawBitmap(tiny, null, Rect(0, 0, n, n), smooth)
        tiny.recycle()
        c.drawColor(android.graphics.Color.argb(150, 0, 0, 0))
        val cx = n / 2f
        val r = n * 0.46f
        // A soft shadow under the record.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
        shadow.shader = android.graphics.RadialGradient(cx, cx + n * 0.012f, r * 1.06f, intArrayOf(0x99000000.toInt(), 0x00000000), floatArrayOf(0.9f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cx + n * 0.012f, r * 1.06f, shadow)
        val vinyl = runCatching {
            com.ondelune.player.skin.SkinStore.readCommon(context, "vinyl_topdown.png")?.let { b -> android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size) }
        }.getOrNull()
        if (vinyl != null) {
            c.save()
            val clip = android.graphics.Path()
            clip.addCircle(cx, cx, r, android.graphics.Path.Direction.CW)
            c.clipPath(clip)
            c.drawBitmap(vinyl, null, android.graphics.RectF(cx - r, cx - r, cx + r, cx + r), smooth)
            c.restore()
            vinyl.recycle()
        } else {
            val disc = Paint(Paint.ANTI_ALIAS_FLAG)
            disc.shader = android.graphics.RadialGradient(cx, cx, r, intArrayOf(0xFF1C1C1F.toInt(), 0xFF0E0E10.toInt(), 0xFF060607.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cx, r, disc)
            val groove = Paint(Paint.ANTI_ALIAS_FLAG)
            groove.style = Paint.Style.STROKE
            groove.strokeWidth = 1.2f
            groove.color = android.graphics.Color.argb(26, 255, 255, 255)
            var gr = r * 0.48f
            while (gr < r * 0.97f) { c.drawCircle(cx, cx, gr, groove); gr += r * 0.022f }
        }
        // A still light sheen across the grooves.
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        sheen.shader = android.graphics.SweepGradient(
            cx, cx,
            intArrayOf(0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x22FFFFFF, 0x00FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.04f, 0.09f, 0.5f, 0.54f, 0.59f, 1f),
        )
        c.drawCircle(cx, cx, r * 0.985f, sheen)
        // The label: the cover, round, with a thin dark ring and the spindle hole.
        val lr = r * 0.44f
        c.save()
        val lclip = android.graphics.Path()
        lclip.addCircle(cx, cx, lr, android.graphics.Path.Direction.CW)
        c.clipPath(lclip)
        c.drawBitmap(cover, src, android.graphics.RectF(cx - lr, cx - lr, cx + lr, cx + lr), smooth)
        c.restore()
        val ring = Paint(Paint.ANTI_ALIAS_FLAG)
        ring.style = Paint.Style.STROKE
        ring.strokeWidth = n * 0.004f
        ring.color = android.graphics.Color.argb(150, 0, 0, 0)
        c.drawCircle(cx, cx, lr, ring)
        val hole = Paint(Paint.ANTI_ALIAS_FLAG)
        hole.color = android.graphics.Color.rgb(12, 12, 14)
        c.drawCircle(cx, cx, n * 0.012f, hole)
        hole.style = Paint.Style.STROKE
        hole.strokeWidth = n * 0.003f
        hole.color = android.graphics.Color.argb(200, 0xC9, 0xA3, 0x5B)
        c.drawCircle(cx, cx, n * 0.012f, hole)
        return out
    }

    // ---------------------------------------------------------------- v2.13.0 Noir Listening Bar art

    private fun plate(context: Context, resId: Int): Bitmap? = runCatching {
        val o = android.graphics.BitmapFactory.Options()
        o.inScaled = false
        o.inPreferredConfig = Bitmap.Config.ARGB_8888
        android.graphics.BitmapFactory.decodeResource(context.resources, resId, o)
    }.getOrNull()

    /** Draws [src] centre-cropped to fill [dst]. */
    private fun fill(c: Canvas, src: Bitmap, dst: android.graphics.RectF, paint: Paint) {
        val k = maxOf(dst.width() / src.width, dst.height() / src.height)
        val w = dst.width() / k
        val h = dst.height() / k
        val sx = ((src.width - w) / 2f).toInt().coerceAtLeast(0)
        val sy = ((src.height - h) / 2f).toInt().coerceAtLeast(0)
        val r = Rect(sx, sy, (sx + w.toInt()).coerceAtMost(src.width), (sy + h.toInt()).coerceAtMost(src.height))
        c.drawBitmap(src, r, dst, paint)
    }

    /** The art in a black-lacquer Art Deco sleeve with a record peeking out (transparent around it). */
    private fun noirSleeve(context: Context, art: Bitmap): Bitmap? {
        val frame = plate(context, R.drawable.car_noir_sleeve) ?: return null
        val n = frame.width
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val smooth = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fill(c, art, android.graphics.RectF(n * SLEEVE_L, n * SLEEVE_T, n * SLEEVE_R, n * SLEEVE_B), smooth)
        c.drawBitmap(frame, 0f, 0f, smooth)
        frame.recycle()
        return out
    }

    /** The brass turntable with the cover as the record's label, and a gold HI-RES plate for hi-res albums. */
    private fun noirTurntable(context: Context, cover: Bitmap, hiRes: Boolean): Bitmap? {
        val deck = plate(context, R.drawable.car_noir_turntable) ?: return null
        val n = deck.width
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(android.graphics.Color.BLACK)
        val smooth = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val oval = android.graphics.RectF(n * (TT_CX - TT_RX) - 2f, n * (TT_CY - TT_RY) - 2f, n * (TT_CX + TT_RX) + 2f, n * (TT_CY + TT_RY) + 2f)
        c.save()
        val clip = android.graphics.Path()
        clip.addOval(oval, android.graphics.Path.Direction.CW)
        c.clipPath(clip)
        fill(c, cover, oval, smooth)
        c.restore()
        c.drawBitmap(deck, 0f, 0f, smooth)
        deck.recycle()
        if (hiRes) {
            val pill = android.graphics.RectF(n * 0.14f, n * 0.045f, n * 0.29f, n * 0.095f)
            val rad = pill.height() / 2f
            val gold = Paint(Paint.ANTI_ALIAS_FLAG)
            gold.shader = LinearGradient(0f, pill.top, 0f, pill.bottom, intArrayOf(0xFFF2D898.toInt(), 0xFFD4AF62.toInt(), 0xFFA8823F.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(pill, rad, rad, gold)
            val edge = Paint(Paint.ANTI_ALIAS_FLAG)
            edge.style = Paint.Style.STROKE
            edge.strokeWidth = n * 0.002f
            edge.color = 0xFFFBE7B0.toInt()
            c.drawRoundRect(pill, rad, rad, edge)
            val text = Paint(Paint.ANTI_ALIAS_FLAG)
            text.color = 0xFF1E160A.toInt()
            text.textSize = n * 0.03f
            text.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            text.letterSpacing = 0.06f
            text.textAlign = Paint.Align.CENTER
            val fm = text.fontMetrics
            c.drawText("HI-RES", pill.centerX(), pill.centerY() - (fm.ascent + fm.descent) / 2f, text)
        }
        return out
    }

    /** Hi-res: the album's songs are deeper than 16-bit or faster than 48 kHz. */
    private fun hiRes(context: Context, albumId: String): Boolean {
        val id = albumId.toLongOrNull() ?: return false
        val t = library(context)?.albumById?.get(id)?.tracks?.firstOrNull() ?: return false
        return isHiRes(t)
    }

    fun isHiRes(t: Track): Boolean = com.ondelune.player.library.TrackQuality.isHiRes(t) // v2.14.0: one rule everywhere

    // Window and label positions in the plates (fractions of their width).
    private const val SLEEVE_L = 0.11722f
    private const val SLEEVE_T = 0.14912f
    private const val SLEEVE_R = 0.72488f
    private const val SLEEVE_B = 0.78549f
    private const val TT_CX = 0.37879f
    private const val TT_CY = 0.43381f
    private const val TT_RX = 0.157496f
    private const val TT_RY = 0.098485f

    /** No cover: a navy and gold record drawn in code. */
    private fun placeholder(seed: String): Bitmap {
        val out = Bitmap.createBitmap(ART, ART, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val hue = (seed.hashCode() and 0x3F)
        p.shader = LinearGradient(0f, 0f, ART.toFloat(), ART.toFloat(), android.graphics.Color.rgb(10 + hue / 4, 20 + hue / 3, 48 + hue / 2), android.graphics.Color.rgb(4, 6, 14), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, ART.toFloat(), ART.toFloat(), p)
        p.shader = null
        p.color = android.graphics.Color.rgb(12, 12, 14)
        c.drawCircle(ART / 2f, ART / 2f, ART * 0.36f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = ART * 0.006f
        p.color = android.graphics.Color.argb(200, 0xC9, 0xA3, 0x5B)
        c.drawCircle(ART / 2f, ART / 2f, ART * 0.36f, p)
        c.drawCircle(ART / 2f, ART / 2f, ART * 0.12f, p)
        return out
    }
}

/**
 * Serves artwork JPEGs to Android Auto and the media notification: content://com.ondelune.player.art/<kind>/<id>
 * with kind "album" (a numeric album id), "playlist" or "smart". Read-only, images only; ids are validated and
 * nothing else on the device (music files, paths) can be reached through it.
 */
class CarArtProvider : ContentProvider() {
    private val idPattern = Regex("^[A-Za-z0-9_-]{1,80}$")

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = if (uri.pathSegments.firstOrNull() == "widget") "image/png" else "image/jpeg"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode.contains('w') || mode.contains('a') || mode.contains('t')) throw SecurityException("Read-only")
        val ctx = context ?: throw FileNotFoundException(uri.toString())
        val seg = uri.pathSegments
        if (uri.authority != CarArt.AUTHORITY || seg.size != 2) throw FileNotFoundException(uri.toString())
        val kind = seg[0]
        val id = seg[1]
        val valid = when (kind) {
            "album" -> id.toLongOrNull()?.let { it >= 0L && it.toString() == id } == true
            "playlist", "smart" -> idPattern.matches(id)
            "widget" -> CarArt.WIDGET_NAME.matches(id)
            else -> false
        }
        if (!valid) throw FileNotFoundException(uri.toString())
        if (kind == "widget") {
            val f = java.io.File(java.io.File(ctx.cacheDir, CarArt.WIDGET_DIR), id)
            if (!f.isFile) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        // v2.2.0: album/<id>?look=record is the Lock-screen record (cached separately as "record_<id>").
        // Android Auto keeps the flat cover (its browse lists show covers too).
        val car = runCatching { callingPackage }.getOrNull() == "com.google.android.projection.gearhead"
        // v2.13.0 Noir Listening Bar: in the car, covers and lists are sleeves and the now-playing art is the
        // turntable (also when the phone's own session loads it while Android Auto is connected).
        val nowPlaying = runCatching { uri.getQueryParameter(CarArt.NOW_PLAYING) }.getOrNull() == "1"
        val inCar = car || (nowPlaying && AudioBus.carConnected.value)
        val look = when {
            inCar && kind == "album" -> if (nowPlaying) "noirtt" else "noiralbum"
            inCar && kind == "playlist" && id == CarLibrary.SHUFFLE_ART_ID -> "noirshuffle"
            inCar && kind == "playlist" && id == CarLibrary.MARK_ID -> kind
            inCar && (kind == "playlist" || kind == "smart") -> "noir$kind"
            kind == "album" && runCatching { uri.getQueryParameter(CarArt.LOOK) }.getOrNull() == CarArt.LOOK_RECORD -> "record"
            else -> kind
        }
        val file = CarLibrary.artFile(ctx, look, id) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
