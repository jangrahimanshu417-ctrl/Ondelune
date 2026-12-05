package com.ondelune.player.ui

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.SearchIndex
import com.ondelune.player.library.Track
import com.ondelune.player.library.toMediaItem
import com.ondelune.player.playback.PlaybackService
import com.ondelune.player.store.SmartList

/** Snapshot of the player for the interface. */
class NowPlaying {
    var isPlaying by mutableStateOf(false)
    var playWhenReady by mutableStateOf(false)
    var state by mutableIntStateOf(Player.STATE_IDLE)
    var mediaId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var durationMs by mutableLongStateOf(0L)
    var queueIds by mutableStateOf<List<String>>(emptyList())
    var index by mutableIntStateOf(0)

    val hasMedia: Boolean get() = mediaId != null
    val ended: Boolean get() = state == Player.STATE_ENDED

    fun update(p: Player, events: Player.Events?) {
        isPlaying = p.isPlaying
        playWhenReady = p.playWhenReady
        state = p.playbackState
        mediaId = p.currentMediaItem?.mediaId
        val md = p.mediaMetadata
        title = md.title?.toString() ?: ""
        artist = md.artist?.toString() ?: ""
        album = md.albumTitle?.toString() ?: ""
        val d = p.duration
        durationMs = if (d > 0) d else 0L
        if (events == null || events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            val n = p.mediaItemCount
            val ids = ArrayList<String>(n)
            for (i in 0 until n) ids += p.getMediaItemAt(i).mediaId
            if (ids != queueIds) queueIds = ids
        }
        index = p.currentMediaItemIndex
    }
}

enum class CrateTab(val label: String) {
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    GENRES("Genres"),
    FOLDERS("Folders"),
    SONGS("Songs"),
    RECENT("Recent"),
    PLAYLISTS("Playlists"),
    SMART("Smart lists"),
}

sealed class CrateDest {
    data class AlbumAt(val id: Long) : CrateDest()
    data class ArtistAt(val name: String) : CrateDest()
    data class GenreAt(val name: String) : CrateDest()
    data class FolderAt(val path: String) : CrateDest()
    data class PlaylistAt(val id: String) : CrateDest()
    data class SmartAt(val list: SmartList) : CrateDest()
}

enum class RearTab(val label: String) { LIBRARY("Library"), AUDIO("Audio"), LOOK("Look"), LYRICS("Lyrics & art"), BACKUP("Backup") }

enum class EqScreen { GRAPHIC, PARAMETRIC }

class MenuTarget(val track: Track?, val album: Album?)

class ChoiceRequest(val title: String, val options: List<String>, val selected: Int, val onPick: (Int) -> Unit)

/** What was active when Look mode opened, so leaving without keeping restores it. */
data class LookSnapshot(val skinId: String, val lowerStyle: String, val coverStyle: String)

/** Which overlays are open. Back closes them in a fixed order, topmost first. */
class UiState {
    var crateOpen by mutableStateOf(false)
    var crateTab by mutableStateOf(CrateTab.ALBUMS)
    var crateStack by mutableStateOf<List<CrateDest>>(emptyList())
    var searchOpen by mutableStateOf(false)
    var queueOpen by mutableStateOf(false)
    var lyricsOpen by mutableStateOf(false)
    var rearOpen by mutableStateOf(false)
    var rearTab by mutableStateOf(RearTab.LIBRARY)
    var outputOpen by mutableStateOf(false)
    var galleryOpen by mutableStateOf(false)
    var eqScreen by mutableStateOf<EqScreen?>(null)
    var menu by mutableStateOf<MenuTarget?>(null)
    var trackInfo by mutableStateOf<Track?>(null)
    var addToPlaylist by mutableStateOf<List<Long>?>(null)
    var mixtape by mutableStateOf<String?>(null)
    var smartEdit by mutableStateOf<SmartList?>(null)
    var sleepDial by mutableStateOf(false)
    var lightsDown by mutableStateOf(false)
    var choice by mutableStateOf<ChoiceRequest?>(null)
    var toast by mutableStateOf<String?>(null)
    var eggOpen by mutableStateOf(false)

    /** Screen point the crate grows from (the record box), or null for the usual slide-up. */
    var crateOrigin by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)

    var lookOpen by mutableStateOf(false)
    var lookSnapshot: LookSnapshot? = null

    /** Playlist files read by an import, waiting for Keep or Discard. */
    var importResults by mutableStateOf<List<com.ondelune.player.playlistio.ImportCandidate>?>(null)

    val anyOpen: Boolean
        get() = choice != null || menu != null || trackInfo != null || addToPlaylist != null || sleepDial ||
            eqScreen != null || mixtape != null || smartEdit != null || galleryOpen || outputOpen || searchOpen ||
            lyricsOpen || queueOpen || crateOpen || rearOpen || lightsDown || eggOpen || lookOpen || importResults != null

    fun openCrate(tab: CrateTab? = null, dest: CrateDest? = null, origin: androidx.compose.ui.geometry.Offset? = null) {
        if (tab != null) crateTab = tab
        crateStack = if (dest != null) listOf(dest) else emptyList()
        crateOrigin = origin
        crateOpen = true
    }

    fun openLook() {
        if (lookOpen) return
        lookSnapshot = LookSnapshot(com.ondelune.player.Prefs.skinId, com.ondelune.player.Prefs.lowerStyle, com.ondelune.player.Prefs.coverStyle)
        crateOpen = false
        lookOpen = true
    }

    /** Keeps whatever is showing now. */
    fun keepLook() {
        lookSnapshot = null
        lookOpen = false
    }

    /** Leaves Look mode and restores what was active before it opened. */
    fun revertLook() {
        val snap = lookSnapshot
        if (snap != null) {
            val p = com.ondelune.player.Prefs
            if (p.skinId != snap.skinId) p.skinId = snap.skinId
            if (p.lowerStyle != snap.lowerStyle) p.lowerStyle = snap.lowerStyle
            if (p.coverStyle != snap.coverStyle) p.coverStyle = snap.coverStyle
        }
        lookSnapshot = null
        lookOpen = false
    }

    /** Closes the topmost overlay. Returns false when nothing was open. */
    fun back(): Boolean {
        when {
            lookOpen -> revertLook()
            importResults != null -> importResults = null
            choice != null -> choice = null
            menu != null -> menu = null
            trackInfo != null -> trackInfo = null
            addToPlaylist != null -> addToPlaylist = null
            sleepDial -> sleepDial = false
            eqScreen != null -> eqScreen = null
            mixtape != null -> mixtape = null
            smartEdit != null -> smartEdit = null
            galleryOpen -> galleryOpen = false
            outputOpen -> outputOpen = false
            searchOpen -> searchOpen = false
            lyricsOpen -> lyricsOpen = false
            queueOpen -> queueOpen = false
            crateOpen && crateStack.isNotEmpty() -> crateStack = crateStack.dropLast(1)
            crateOpen -> crateOpen = false
            rearOpen -> rearOpen = false
            eggOpen -> eggOpen = false
            lightsDown -> lightsDown = false
            else -> return false
        }
        return true
    }
}

/** Everything the screens share: the controller, the library and the deck motion. */
class AppState(val context: Context) {
    var controller by mutableStateOf<MediaController?>(null)
    var library by mutableStateOf<Library?>(null)
    var index: SearchIndex? = null
    var libraryVersion by mutableIntStateOf(0)
    var lampAnchor by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)
    val now = NowPlaying()
    val motion = DeckMotion()
    val ui = UiState()

    fun track(id: String?): Track? = id?.toLongOrNull()?.let { library?.byId?.get(it) }

    val current: Track? get() = track(now.mediaId)

    fun toast(msg: String) {
        ui.toast = msg
    }

    fun play(tracks: List<Track>, start: Int = 0) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.setMediaItems(tracks.map { it.toMediaItem() }, start.coerceIn(0, tracks.size - 1), 0L)
        c.prepare()
        c.play()
    }

    fun playNext(tracks: List<Track>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        if (c.mediaItemCount == 0) {
            play(tracks)
            return
        }
        c.addMediaItems((c.currentMediaItemIndex + 1).coerceAtMost(c.mediaItemCount), tracks.map { it.toMediaItem() })
        toast(if (tracks.size == 1) "Playing next" else "${tracks.size} songs play next")
    }

    fun enqueue(tracks: List<Track>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        if (c.mediaItemCount == 0) {
            play(tracks)
            return
        }
        c.addMediaItems(tracks.map { it.toMediaItem() })
        toast(if (tracks.size == 1) "Added to the queue" else "${tracks.size} songs added to the queue")
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            library?.albums?.firstOrNull()?.let { play(it.tracks) }
            return
        }
        if (c.playbackState == Player.STATE_ENDED) {
            c.seekTo(0, 0L)
            c.play()
            return
        }
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun next() {
        controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    }

    fun previous() {
        controller?.seekToPrevious()
    }

    fun seekTo(ms: Long) {
        controller?.seekTo(ms.coerceAtLeast(0L))
    }

    fun positionMs(): Long = controller?.currentPosition ?: 0L
}

/** Connects to the playback service and reconnects whenever the service goes away. */
@Composable
fun ControllerConnection(state: AppState) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    DisposableEffect(attempt) {
        var disposed = false
        val handler = Handler(Looper.getMainLooper())
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (!disposed) {
                        state.controller = null
                        handler.postDelayed({ if (!disposed) attempt++ }, 700)
                    }
                }
            })
            .buildAsync()
        future.addListener(
            {
                val c = runCatching { future.get() }.getOrNull()
                if (!disposed) {
                    if (c == null) {
                        handler.postDelayed({ if (!disposed) attempt++ }, 1500)
                    } else {
                        state.controller = c
                    }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            disposed = true
            handler.removeCallbacksAndMessages(null)
            state.controller = null
            MediaController.releaseFuture(future)
        }
    }

    val controller = state.controller
    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                state.now.update(player, events)
            }
        }
        controller?.let {
            it.addListener(listener)
            state.now.update(it, null)
        }
        onDispose { controller?.removeListener(listener) }
    }
}
