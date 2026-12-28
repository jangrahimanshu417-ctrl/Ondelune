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
        // 2.16.0: the URI differs in and out of the car, so the session's bitmap cache reloads the art when the
        // car connects or leaves (the provider still picks the look from the live car state).
        if (runCatching { AudioBus.carConnected.value }.getOrDefault(false)) b.appendQueryParameter(CAR, "1")
        return b.build()
    }

    const val NOW_PLAYING = "np"
    const val CAR = "car"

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
    /**
     * 2.16.0: the Record Room's "Now spinning" tile (the loaded list or album). Its own id, so a tap can resume what is
     * loaded; browsing it shows that list's or album's songs, and resolving it (nothing loaded) plays that list.
     */
    const val NOW_SPINNING_ID = "now:spinning"
    /** 2.16.0: browse nodes whose children change while driving (queue, "Playing from", playlists, library). */
    val LIVE_PARENTS: List<String> = listOf(ROOT, TAB_RECENT, TAB_PLAYLISTS, NOW_SPINNING_ID)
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
    // 2.16.0: the index remembers which library it belongs to, so it survives checks that find nothing changed.
    @Volatile private var indexed: Pair<Library, SearchIndex>? = null
    @Volatile private var loadedAt = 0L
    // 2.16.0: what the loaded library was read from (MediaStore version/generation, audio rows, folder prefs).
    @Volatile private var loadedGen: String? = null
    @Volatile private var loadedAudio: String? = null
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private const val CHECK_MS = 60_000L

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The library's own filters: a change here changes the library even when MediaStore did not change. */
    private fun prefsKey(): String =
        runCatching { "${Prefs.sourceMode}|${Prefs.chosenFolders.sorted()}|${Prefs.excludedFolders.sorted()}|${Prefs.minTrackSec}" }.getOrDefault("")

    /** Cheap: MediaStore's version and generation (they move on any media change, photos included). */
    private fun genKey(context: Context): String? = runCatching {
        "${MediaStore.getVersion(context, MediaStore.VOLUME_EXTERNAL)}:${MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL)}|${prefsKey()}"
    }.getOrNull()

    /** Audio only: how many audio rows and the newest change among them (adds, edits and removals all move it). */
    private fun audioKey(context: Context): String? = runCatching {
        val uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(
            uri, arrayOf(MediaStore.Audio.Media.GENERATION_MODIFIED), null, null, "${MediaStore.Audio.Media.GENERATION_MODIFIED} DESC",
        )?.use { c -> "${c.count}:${if (c.moveToFirst()) c.getLong(0) else 0L}|${prefsKey()}" }
    }.getOrNull()

    /**
     * The library, loaded on demand (the service may start before any activity). 2.16.0: a loaded library is
     * returned at once; once a minute a background check reloads it only when MediaStore's audio or the library's
     * folder settings changed (stale-while-revalidate). An empty library is re-read only when something changed.
     */
    fun library(context: Context): Library? {
        if (!hasPermission(context)) return null
        val cur = lib
        if (cur != null && !cur.isEmpty) {
            if (SystemClock.elapsedRealtime() - loadedAt >= CHECK_MS) refreshAsync(context.applicationContext ?: context)
            return cur
        }
        synchronized(lock) {
            val again = lib
            if (again != null && !again.isEmpty) return again
            val gen = genKey(context)
            if (again != null && gen != null && gen == loadedGen) return again
            val audio = audioKey(context)
            if (again != null && audio != null && audio == loadedAudio) {
                loadedGen = gen
                return again
            }
            // Neither check could be read: re-read an empty library at most every 30 s.
            if (again != null && gen == null && audio == null && SystemClock.elapsedRealtime() - loadedAt < 30_000L) return again
            val fresh = runCatching { LibraryRepository.load(context) }.getOrNull() ?: return again
            lib = fresh
            loadedGen = gen
            loadedAudio = audio
            loadedAt = SystemClock.elapsedRealtime()
            return fresh
        }
    }

    /** One background check at a time; the current library keeps serving while it runs. */
    private fun refreshAsync(context: Context) {
        if (!refreshing.compareAndSet(false, true)) return
        val started = runCatching {
            kotlin.concurrent.thread(name = "car-library", isDaemon = true, priority = Thread.NORM_PRIORITY - 1) {
                try {
                    refreshNow(context)
                } finally {
                    refreshing.set(false)
                }
            }
        }.isSuccess
        if (!started) refreshing.set(false)
    }

    private fun refreshNow(context: Context) {
        runCatching {
            if (!hasPermission(context)) return
            val gen = genKey(context)
            if (gen != null && gen == loadedGen) {
                loadedAt = SystemClock.elapsedRealtime()
                return
            }
            val audio = audioKey(context)
            if (audio != null && audio == loadedAudio) {
                loadedGen = gen
                loadedAt = SystemClock.elapsedRealtime()
                return
            }
            val fresh = LibraryRepository.load(context)
            // The index is built here, not on the next voice command.
            val idx = if (fresh.isEmpty) null else runCatching { SearchIndex(fresh) }.getOrNull()
            synchronized(lock) {
                lib = fresh
                if (idx != null) indexed = fresh to idx
                loadedGen = gen
                loadedAudio = audio
                loadedAt = SystemClock.elapsedRealtime()
            }
        }.onFailure { loadedAt = SystemClock.elapsedRealtime() }
    }

    private fun searchIndex(lib: Library): SearchIndex {
        indexed?.let { (l, i) -> if (l === lib) return i }
        val made = SearchIndex(lib)
        indexed = lib to made
        return made
    }

    fun isBrowseId(id: String): Boolean =
        id == SHUFFLE || id == NOW_SPINNING_ID || id.startsWith("track:") || id.startsWith("album:") || id.startsWith("playlist:") ||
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

    /** 2.16.0: one page of [count] items made on demand (long tabs no longer build every row for each page). */
    private fun <T> pageOf(count: Int, page: Int, pageSize: Int, make: (Int) -> T): List<T> {
        if (pageSize <= 0 || page < 0) return List(count, make)
        val from = page.toLong() * pageSize.toLong()
        if (from >= count) return emptyList()
        val to = minOf(count.toLong(), from + pageSize.toLong())
        return (from.toInt() until to.toInt()).map(make)
    }

    /** One page of a node's children. Without permission or music the root holds a single "open your phone" line. */
    fun children(context: Context, parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val lib = library(context)
        if (lib == null || lib.isEmpty) return if (parentId == ROOT) listOf(infoItem()) else emptyList()
        // 2.16.0: the long tabs make only the rows of the asked page (same rows, same order).
        if (parentId == TAB_ALBUMS) {
            return pageOf(lib.albums.size + 1, page, pageSize) { i ->
                if (i == 0) {
                    grouped(folder(TAB_FOLDERS, "Folders", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, extras(STYLE_BROWSABLE to LIST, STYLE_PLAYABLE to LIST), subtitle = "Browse by folder"), "Browse")
                } else {
                    albumItem(lib.albums[i - 1], group = true)
                }
            }
        }
        if (parentId == TAB_ARTISTS) {
            return pageOf(lib.artists.size, page, pageSize) { i ->
                val a = lib.artists[i]
                artistItem(a.name, a.albums.size, a.albums.firstOrNull()?.let { CarArt.album(it.id) })
            }
        }
        if (parentId == NOW_SPINNING_ID) {
            // 2.16.0: the loaded list's or album's own songs (their ids name that list, so a tap plays it from the song).
            return nowSpinningTarget(lib)?.let { children(context, it, page, pageSize) } ?: emptyList()
        }
        val all: List<MediaItem> = when {
            // v2.13.0 Noir: four tabs (Android Auto shows at most four); Folders lives at the top of Albums.
            parentId == ROOT -> listOf(
                folder(TAB_RECENT, "Record Room", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to GRID)),
                folder(TAB_PLAYLISTS, "Crates", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to GRID)),
                folder(TAB_ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, extras(STYLE_BROWSABLE to GRID, STYLE_PLAYABLE to LIST)),
                // 2.16.0: a plain list (CATEGORY_LIST is for small tintable icons; these rows carry album sleeves).
                folder(TAB_ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, extras(STYLE_BROWSABLE to LIST)),
            )
            parentId == TAB_FOLDERS -> runCatching { folderChildren(lib, folderTop(lib)) }.getOrDefault(emptyList())
            parentId.startsWith("folder:") -> runCatching { folderChildren(lib, folderPath(parentId)) }.getOrDefault(emptyList())
            parentId == TAB_PLAYLISTS -> Store.playlists().map { playlistItem(it) } + allSmartLists().map { smartItem(it) }
            parentId == TAB_RECENT -> recent(lib)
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
        val spinning = nowSpinningItem(lib)
        val lastId: String? = spinning?.let { nowSpinningTarget(lib) }
        if (spinning != null) out += grouped(spinning, NOW_SPINNING)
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

    /** 2.16.0: the browse id of what is loaded ("album:", "playlist:" or "smart:"), when it still exists. */
    private fun nowSpinningTarget(lib: Library): String? {
        val ctx = PlayContext.fromJson(Prefs.playContext) ?: return null
        return when (ctx.kind) {
            PlayContext.PLAYLIST -> Store.playlist(ctx.id)?.let { "playlist:${it.id}" }
            PlayContext.SMART -> smartById(ctx.id)?.let { "smart:${it.id}" }
            PlayContext.ALBUM -> ctx.id.toLongOrNull()?.let { lib.albumById[it] }?.let { "album:${it.id}" }
            else -> null
        }
    }

    /** 2.16.0: the "Now spinning" tile: the loaded list's or album's own tile (same title, art and style) under [NOW_SPINNING_ID]. */
    private fun nowSpinningItem(lib: Library): MediaItem? {
        val target = nowSpinningTarget(lib) ?: return null
        val item = when {
            target.startsWith("playlist:") -> Store.playlist(target.removePrefix("playlist:"))?.let { playlistItem(it) }
            target.startsWith("smart:") -> smartById(target.removePrefix("smart:"))?.let { smartItem(it) }
            else -> target.removePrefix("album:").toLongOrNull()?.let { lib.albumById[it] }?.let { albumItem(it, group = false) }
        } ?: return null
        return item.buildUpon().setMediaId(NOW_SPINNING_ID).build()
    }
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
        if (id == NOW_SPINNING_ID) return nowSpinningItem(lib)
        return when {
            id.startsWith("track:") -> {
                val tid = id.removePrefix("track:").substringBefore('@').toLongOrNull() ?: return null
                val parent = id.substringAfter('@', "").ifEmpty { null }
                // 2.16.0: numbered as in the list it came from (albums and folders number their songs).
                lib.byId[tid]?.let { trackItem(it, parent, numbered = parent?.startsWith("album:") == true || parent?.startsWith("folder:") == true) }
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
            // 2.16.0: nothing loaded to resume: play the "Now spinning" list or album from its start.
            id == NOW_SPINNING_ID -> nowSpinningTarget(lib)?.let { resolve(context, it) }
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
        // 2.16.0: Android Auto asks for the count and then the results of the same query: the second is served from here.
        lastSearch?.let { (l, q, at, items) -> if (l === lib && q == query && SystemClock.elapsedRealtime() - at < 30_000L) return items }
        val items = searchNow(lib, query)
        lastSearch = SearchHit(lib, query, SystemClock.elapsedRealtime(), items)
        return items
    }

    private data class SearchHit(val lib: Library, val query: String, val at: Long, val items: List<MediaItem>)

    @Volatile private var lastSearch: SearchHit? = null

    private fun searchNow(lib: Library, query: String): List<MediaItem> {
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

    /** 2.16.0: one lock per cache file (a cached tile never waits behind another being drawn). */
    private val artLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** 2.16.0: at most two tiles drawn at once (each draw holds a few large bitmaps). */
    private val drawGate = java.util.concurrent.Semaphore(2)

    /**
     * 2.16.0: the file format per look. The opaque turntable is a JPEG; the Noir sleeves keep their transparent
     * edges as lossy WebP (alpha kept, far smaller and faster than PNG). The new extensions keep these files apart
     * from the PNGs of earlier versions, which are swept by [prewarm].
     */
    private fun artExt(kind: String): String = if (kind.startsWith("noir") && kind != "noirtt") "webp" else "jpg"

    /** 2.16.0: the MIME type of the file [artFile] makes for [kind]. */
    fun artMime(kind: String): String = if (artExt(kind) == "webp") "image/webp" else "image/jpeg"

    /** The image for an album, playlist or smart list, made once and kept in the cache directory. */
    fun artFile(context: Context, kind: String, id: String): File? {
        val dir = File(context.cacheDir, "carart").apply { mkdirs() }
        val ext = artExt(kind)
        val albumLike = kind == "album" || kind == "record" || kind == "noiralbum" || kind == "noirtt"
        val file = File(dir, "${kind}_$id.$ext")
        // v0.9.5: an album drawn as a placeholder (art not readable yet) is retried after 10 minutes instead of kept forever.
        val phMark = File(dir, "${kind}_$id.ph")
        fun fresh(): Boolean {
            val modified = file.lastModified() // 0 when there is no file
            if (modified == 0L) return false
            val age = System.currentTimeMillis() - modified
            return if (albumLike) !phMark.exists() || age < 10L * 60_000L else age < 6L * 3_600_000L
        }
        // 2.16.0: a cached file is served without taking any lock.
        if (fresh()) return file
        val gate: Any = artLocks.getOrPut(file.name) { Any() }
        synchronized(gate) {
            if (fresh()) return file // drawn by another request meanwhile
            drawGate.acquireUninterruptibly()
            val made: File? = try {
                drawArt(context, kind, id, dir, file, phMark, albumLike, ext)
            } finally {
                drawGate.release()
            }
            return made
        }
    }

    /** Draws and writes one cache file (the caller holds that file's lock). */
    private fun drawArt(context: Context, kind: String, id: String, dir: File, file: File, phMark: File, albumLike: Boolean, ext: String): File? {
        madePlaceholder.set(false)
        val bmp = runCatching { makeArt(context, kind, id) }.getOrNull() ?: return if (file.exists()) file else null
        if (albumLike) {
            if (madePlaceholder.get() == true) runCatching { phMark.createNewFile() } else phMark.delete()
        }
        val tmp = File(dir, "${kind}_$id.tmp")
        val ok = runCatching {
            FileOutputStream(tmp).use {
                if (ext == "webp") bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it) else bmp.compress(Bitmap.CompressFormat.JPEG, if (kind == "noirtt") 90 else 88, it)
            }
            tmp.renameTo(file)
        }.getOrDefault(false)
        bmp.recycle()
        if (!ok) tmp.delete()
        return if (file.exists()) file else null
    }

    private const val ART = 768

    /** v0.9.5: album covers for the lock screen / Now Bar and the car, at up to 1024 px. */
    private const val ART_ALBUM = 1024

    /** Set by [makeArt] when it drew a placeholder instead of real art. 2.16.0: per thread (tiles are drawn in parallel). */
    private val madePlaceholder = ThreadLocal<Boolean>()

    private fun makeArt(context: Context, kind: String, id: String): Bitmap? {
        // v2.13.0 Noir Listening Bar (Android Auto only): sleeves, the shuffle sleeve and the turntable.
        if (kind == "noirshuffle") return plate(context, R.drawable.car_noir_shuffle, keep = false) // its own copy: artFile recycles it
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
            madePlaceholder.set(true)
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

    /** The cached look for an art request (shared by the provider and [prewarm]). */
    fun lookFor(kind: String, id: String, nowPlaying: Boolean, inCar: Boolean, record: Boolean): String = when {
        inCar && kind == "album" -> if (nowPlaying) "noirtt" else "noiralbum"
        inCar && kind == "playlist" && id == SHUFFLE_ART_ID -> "noirshuffle"
        inCar && kind == "playlist" && id == MARK_ID -> kind
        inCar && (kind == "playlist" || kind == "smart") -> "noir$kind"
        kind == "album" && record -> "record"
        else -> kind
    }

    private val swept = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 2.16.0 (API G): readies the car before it asks, BLOCKING (call on a background thread): the library and its
     * search index, the now-playing turntable of the saved current and next song, then the first tiles of the
     * Record Room, Crates and Albums, as Android Auto will request them. Also sweeps the art of earlier versions.
     */
    fun prewarm(context: Context) {
        val app = context.applicationContext ?: context
        if (swept.compareAndSet(false, true)) runCatching {
            // Pre-2.16.0 Noir art was PNG (now WebP/JPEG under other names): those files are never served again.
            File(app.cacheDir, "carart").listFiles()?.forEach { f ->
                val oldTmp = f.name.endsWith(".tmp") && System.currentTimeMillis() - f.lastModified() > 60_000L
                if ((f.name.startsWith("noir") && f.name.endsWith(".png")) || oldTmp) f.delete()
            }
        }
        val lib = runCatching { library(app) }.getOrNull() ?: return
        if (lib.isEmpty) return
        runCatching { searchIndex(lib) }
        runCatching {
            val saved = QueueMemory.read(app)
            if (saved != null && saved.ids.isNotEmpty()) {
                val i = saved.index.coerceIn(0, saved.ids.size - 1)
                val order = saved.order
                val at = if (saved.shuffle && order != null) order.indexOf(i) else -1
                val next = if (at >= 0) order?.getOrNull(at + 1) else i + 1
                listOfNotNull(saved.ids.getOrNull(i), next?.let { saved.ids.getOrNull(it) })
                    .mapNotNull { lib.byId[it]?.albumId }
                    .distinct()
                    .forEach { artFile(app, "noirtt", it.toString()) }
            }
        }
        val tiles = ArrayList<MediaItem>()
        runCatching { tiles += children(app, TAB_RECENT, 0, 16) }
        runCatching { tiles += children(app, TAB_PLAYLISTS, 0, 12) }
        runCatching { tiles += children(app, TAB_ALBUMS, 0, 12) }
        val done = HashSet<String>()
        for (t in tiles) {
            val u = t.mediaMetadata.artworkUri ?: continue
            val seg = u.pathSegments
            if (u.authority != CarArt.AUTHORITY || seg.size != 2) continue
            val look = lookFor(seg[0], seg[1], nowPlaying = false, inCar = true, record = false)
            if (done.add("${look}_${seg[1]}")) runCatching { artFile(app, look, seg[1]) }
        }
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

    /** 2.16.0: the sleeve and turntable plates, decoded once and shared by every tile (never recycled). */
    private val plates = java.util.concurrent.ConcurrentHashMap<Int, Bitmap>()

    private fun plate(context: Context, resId: Int, keep: Boolean = true): Bitmap? {
        if (keep) plates[resId]?.let { return it }
        val b = runCatching {
            val o = android.graphics.BitmapFactory.Options()
            o.inScaled = false
            o.inPreferredConfig = Bitmap.Config.ARGB_8888
            android.graphics.BitmapFactory.decodeResource(context.resources, resId, o)
        }.getOrNull() ?: return null
        if (!keep) return b
        b.prepareToDraw()
        return plates.putIfAbsent(resId, b) ?: b
    }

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
        c.drawBitmap(frame, 0f, 0f, smooth) // 2.16.0: the shared plate is kept, not recycled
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
        c.drawBitmap(deck, 0f, 0f, smooth) // 2.16.0: the shared plate is kept, not recycled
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

    // 2.16.0: the real type of the file openFile serves (JPEG covers and turntable, WebP Noir sleeves, PNG widget frames).
    override fun getType(uri: Uri): String {
        val seg = uri.pathSegments
        if (seg.firstOrNull() == "widget") return "image/png"
        if (seg.size != 2) return "image/jpeg"
        return CarLibrary.artMime(look(uri, seg[0], seg[1]))
    }

    /** Which cached image a request gets: in the car, covers and lists are Noir sleeves and now-playing art is the turntable. */
    private fun look(uri: Uri, kind: String, id: String): String {
        // v2.2.0: album/<id>?look=record is the Lock-screen record (cached separately as "record_<id>").
        // Android Auto keeps the flat cover (its browse lists show covers too).
        val car = runCatching { callingPackage }.getOrNull() == "com.google.android.projection.gearhead"
        // v2.13.0 Noir Listening Bar: in the car, covers and lists are sleeves and the now-playing art is the
        // turntable (also when the phone's own session loads it while Android Auto is connected).
        val nowPlaying = runCatching { uri.getQueryParameter(CarArt.NOW_PLAYING) }.getOrNull() == "1"
        val inCar = car || (nowPlaying && AudioBus.carConnected.value)
        return CarLibrary.lookFor(kind, id, nowPlaying, inCar, runCatching { uri.getQueryParameter(CarArt.LOOK) }.getOrNull() == CarArt.LOOK_RECORD)
    }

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
        val file = CarLibrary.artFile(ctx, look(uri, kind, id), id) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
