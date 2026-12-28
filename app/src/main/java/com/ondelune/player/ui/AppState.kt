package com.ondelune.player.ui

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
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
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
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
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var mediaId by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var durationMs by mutableLongStateOf(0L)
    var queueIds by mutableStateOf<List<String>>(emptyList())
    var index by mutableIntStateOf(0)

    /** Queue positions in play order: the shuffle order when shuffle is on, else 0, 1, 2… */
    var playOrder by mutableStateOf<List<Int>>(emptyList())

    val hasMedia: Boolean get() = mediaId != null
    val ended: Boolean get() = state == Player.STATE_ENDED

    /** True when the transport should offer Pause (matches the notification and Android Auto). */
    val showPause: Boolean get() = playWhenReady && state != Player.STATE_ENDED && state != Player.STATE_IDLE

    fun update(p: Player, events: Player.Events?) {
        isPlaying = p.isPlaying
        playWhenReady = p.playWhenReady
        state = p.playbackState
        shuffle = p.shuffleModeEnabled
        repeat = p.repeatMode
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
        if (events == null || events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
            events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
        ) {
            val n = p.mediaItemCount
            val order = ArrayList<Int>(n)
            val tl = p.currentTimeline
            if (p.shuffleModeEnabled && n > 0 && tl.windowCount == n) {
                var i = tl.getFirstWindowIndex(true)
                while (i != C.INDEX_UNSET && order.size < n) {
                    order += i
                    i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
                }
            }
            if (order.size != n) {
                order.clear()
                for (i in 0 until n) order += i
            }
            if (order != playOrder) playOrder = order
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

/** 2.16.0: the section the browse screen opens on (Settings' default crate view); anything unknown is Albums. */
fun defaultCrateTab(): CrateTab {
    val d = runCatching { com.ondelune.player.Prefs.crateDefault }.getOrDefault("ALBUMS")
    return CrateTab.entries.firstOrNull { it.name == d } ?: CrateTab.ALBUMS
}

sealed class CrateDest {
    data class AlbumAt(val id: Long) : CrateDest()
    data class ArtistAt(val name: String) : CrateDest()
    data class GenreAt(val name: String) : CrateDest()
    data class FolderAt(val path: String) : CrateDest()
    data class PlaylistAt(val id: String) : CrateDest()
    data class SmartAt(val list: SmartList) : CrateDest()
}

enum class EqScreen { GRAPHIC, PARAMETRIC }

class MenuTarget(val track: Track?, val album: Album?)

class ChoiceRequest(val title: String, val options: List<String>, val selected: Int, val onPick: (Int) -> Unit)

/** What was active when Look mode opened, so leaving without keeping restores it. */
data class LookSnapshot(val skinId: String, val lowerStyle: String, val portraitHero: String, val browseStyle: String = "") // v0.9 A: + browseStyle

/**
 * What the queue was started from: an album, a playlist or a smart list. While it is set, the lower
 * panel's sleeve row shows only these tracks, in queue order. Kept across restarts.
 */
data class PlayContext(val kind: String, val id: String, val name: String) {
    fun toJson(): String = org.json.JSONObject().put("kind", kind).put("id", id).put("name", name).toString()

    companion object {
        const val ALBUM = "album"
        const val PLAYLIST = "playlist"
        const val SMART = "smart"

        fun fromJson(text: String): PlayContext? = runCatching {
            if (text.isBlank()) return null
            val o = org.json.JSONObject(text)
            PlayContext(o.getString("kind"), o.getString("id"), o.getString("name"))
        }.getOrNull()
    }
}

/** Which overlays are open. Back closes them in a fixed order, topmost first. */
class UiState {
    var crateOpen by mutableStateOf(false)
    var crateTab by mutableStateOf(defaultCrateTab()) // 2.16.0: the chosen default view
    var crateStack by mutableStateOf<List<CrateDest>>(emptyList())
    var searchOpen by mutableStateOf(false)
    var queueOpen by mutableStateOf(false)
    var lyricsOpen by mutableStateOf(false)
    /** The settings screen (v0.7: the Concierge Cards; the name is kept from the old rear panel). */
    var rearOpen by mutableStateOf(false)
    var outputOpen by mutableStateOf(false)
    var galleryOpen by mutableStateOf(false)

    /** 2.16.0: the open analysis report ("audit" or "mood"), full screen over everything; null when none. */
    var report by mutableStateOf<String?>(null)

    /** v2.2.0: the Nightstand (a full-screen turning record that stays over the lock screen). */
    var nightstandOpen by mutableStateOf(false)

    /** 2.0: bumped by Settings > Once more > "Replay the opening" to run the Opening again. */
    var openingRequest by mutableIntStateOf(0)
    var eqImportRequest by mutableIntStateOf(0)
    /** 2.6.0 B4c: true while the Opening is on screen (or waiting to start), so nothing else pops up over it. */
    var openingShowing by mutableStateOf(false)
    var eqScreen by mutableStateOf<EqScreen?>(null)
    var menu by mutableStateOf<MenuTarget?>(null)
    /** v1.0.7: the song whose file is about to be deleted ("Break the record"). */
    var deleteTrack by mutableStateOf<com.ondelune.player.library.Track?>(null)
    var trackInfo by mutableStateOf<Track?>(null)
    var addToPlaylist by mutableStateOf<List<Long>?>(null)
    var mixtape by mutableStateOf<String?>(null)
    var smartEdit by mutableStateOf<SmartList?>(null)
    var sleepDial by mutableStateOf(false)
    /** The lamp (v0.6.1): 0 = lights on, 1 = "Suite" (the night plate), 2 = "Candlelit" (deeper still). Never saved. */
    var lampStep by mutableIntStateOf(0) // v1.0.7: only 0 (lights on) and 1 (Suite) are set; Candlelit is retired

    /** Any lamp night is on. Setting it true goes to "Suite", false turns the lights back on. */
    var lightsDown: Boolean
        get() = lampStep > 0
        set(value) {
            lampStep = if (value) (if (lampStep > 0) lampStep else 1) else 0
        }
    var choice by mutableStateOf<ChoiceRequest?>(null)
    var toast by mutableStateOf<String?>(null)
    var eggOpen by mutableStateOf(false)

    /** The one-time "Android + Samsung sound" card. */
    var samsungCard by mutableStateOf(false)

    /** Screen point the crate grows from (the record box), or null for the usual slide-up. */
    var crateOrigin by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)

    var lookOpen by mutableStateOf(false)
    var lookSnapshot: LookSnapshot? = null

    /** v2.8.0 C6: Back in Look mode asks "Keep this look?" (Keep / Undo) instead of throwing the pick away. */
    var lookAsk by mutableStateOf(false)

    /** True when something was changed since Look mode opened. */
    fun lookChanged(): Boolean {
        val s = lookSnapshot ?: return false
        val p = com.ondelune.player.Prefs
        return p.skinId != s.skinId || p.lowerStyle != s.lowerStyle || p.portraitHero != s.portraitHero ||
            (s.browseStyle.isNotEmpty() && p.browseStyle != s.browseStyle)
    }

    /** Playlist files read by an import, waiting for Keep or Discard. */
    var importResults by mutableStateOf<List<com.ondelune.player.playlistio.ImportCandidate>?>(null)

    // ---------- v0.7 (Engineer A): the settings cards and the Listening Room wall ----------

    /** The open settings section while [rearOpen]; null shows the card carousel. */
    var settingsPage by mutableStateOf<SettingsSection?>(null)

    /** The card at the centre of the settings carousel (0..4). */
    var settingsCard by mutableIntStateOf(0)

    /** The Listening Room wall: every playlist and smart list, hung as framed sleeves. */
    var wallOpen by mutableStateOf(false)

    /** The playlist or smart list lifted off the wall (its liner notes are open), or null. */
    var wallDest by mutableStateOf<CrateDest?>(null)

    // ---------- end v0.7 (A) ----------

    // ---------- v0.8: browsing (the record is the only door to the music) ----------

    /**
     * The open section of the browse screen ([crateTab]): the card grown into its page (Music cards), the
     * directory panel (Record crate, The wall). False shows the overview (the carousel, the crate, the wall).
     */
    var browsePage by mutableStateOf(false)

    /** The "Hi-res only" filter of the browse screen's albums, artists and songs. */
    var browseHiRes by mutableStateOf(false)

    /** Where the last tapped sleeve or frame was on screen, for the sleeve pull and the lifted frame (Rect.Zero: unknown). */
    var pullFrom: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero

    /** The wall was opened straight to one list's liner notes (from the browse screen); closing them closes the wall. */
    var wallDirect by mutableStateOf(false)

    // v1.0.11: "Now playing" tag — scroll the list named by [focusPlace] to this song, then clear it.
    var focusTrack by mutableStateOf<Long?>(null)
    var focusPlace by mutableStateOf("")

    /** Opens a playlist's or smart list's liner notes (the v0.7 listening-room view) over the browse screen. */
    fun openList(dest: CrateDest, from: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero) {
        pullFrom = from
        wallDirect = true
        wallDest = dest
        wallOpen = true
    }

    // ---------- end v0.8 ----------

    val anyOpen: Boolean
        get() = report != null || deleteTrack != null || samsungCard || choice != null || menu != null || trackInfo != null || addToPlaylist != null || sleepDial ||
            eqScreen != null || mixtape != null || smartEdit != null || galleryOpen || outputOpen || searchOpen ||
            lyricsOpen || queueOpen || crateOpen || rearOpen || lightsDown || eggOpen || lookOpen || importResults != null ||
            wallOpen

    /**
     * Opens the browse screen in the active style (v0.8; it replaced the crate sheet), deep-linked to [tab] and
     * [dest] when given; [origin] is the screen point it grows from (the record box).
     */
    fun openCrate(tab: CrateTab? = null, dest: CrateDest? = null, origin: androidx.compose.ui.geometry.Offset? = null) {
        if (crateOpen && dest != null) {
            // 2.16.0: "Go to album / artist / folder" from inside the browse screen goes one level deeper (section kept),
            // so Back returns to the list, artist or folder the listener came from.
            if (crateStack.lastOrNull() != dest) crateStack = crateStack + dest
            if (dest is CrateDest.AlbumAt) pullFrom = androidx.compose.ui.geometry.Rect.Zero else browsePage = true
            lyricsOpen = false
            queueOpen = false
            searchOpen = false
            if (wallOpen) {
                wallDirect = false
                wallOpen = false
            }
            return
        }
        // 2.16.0: a plain open of the closed browse screen starts on the default view (its page, unless Albums).
        val home = !crateOpen && tab == null && dest == null
        val t = if (home) defaultCrateTab() else tab
        if (t != null) crateTab = t
        crateStack = if (dest != null) listOf(dest) else emptyList()
        if (dest is CrateDest.AlbumAt) pullFrom = androidx.compose.ui.geometry.Rect.Zero
        browsePage = if (home) t != CrateTab.ALBUMS else tab != null && dest !is CrateDest.AlbumAt
        if (!crateOpen) crateOrigin = origin
        // The lyrics belong to the room under the browse screen; Back should close the browse screen first.
        lyricsOpen = false
        // "Go to album / artist / folder" from the queue's or search's song menu: those overlays sit above the
        // browse screen and would hide the destination.
        queueOpen = false
        searchOpen = false
        // A link from the listening room (a song's "Go to album") leaves the wall for the browse screen.
        if (wallOpen) {
            wallDirect = false
            wallOpen = false
        }
        crateOpen = true
    }

    fun openLook() {
        if (lookOpen) return
        lookSnapshot = LookSnapshot(
            com.ondelune.player.Prefs.skinId, com.ondelune.player.Prefs.lowerStyle, com.ondelune.player.Prefs.portraitHero,
            com.ondelune.player.Prefs.browseStyle, // v0.9 A: Browse style is chosen in Look too
        )
        crateOpen = false
        lookOpen = true
    }

    /** Keeps whatever is showing now. */
    fun keepLook() {
        lookAsk = false
        lookSnapshot = null
        lookOpen = false
    }

    /** Leaves Look mode and restores what was active before it opened. */
    fun revertLook() {
        lookAsk = false
        val snap = lookSnapshot
        if (snap != null) {
            val p = com.ondelune.player.Prefs
            if (p.skinId != snap.skinId) p.skinId = snap.skinId
            if (p.lowerStyle != snap.lowerStyle) p.lowerStyle = snap.lowerStyle
            if (p.portraitHero != snap.portraitHero) p.portraitHero = snap.portraitHero
            if (snap.browseStyle.isNotEmpty() && p.browseStyle != snap.browseStyle) p.browseStyle = snap.browseStyle // v0.9 A
        }
        lookSnapshot = null
        lookOpen = false
    }

    /** Closes the topmost overlay. Returns false when nothing was open. */
    fun back(): Boolean {
        when {
            report != null -> report = null // 2.16.0: the analysis report is above everything
            deleteTrack != null -> deleteTrack = null
            lookOpen && lookAsk -> lookAsk = false // v2.8.0 C6: Back again closes the question, Look stays open
            lookOpen -> if (lookChanged()) lookAsk = true else revertLook()
            importResults != null -> importResults = null
            samsungCard -> {
                samsungCard = false
                com.ondelune.player.Prefs.samsungCardSeen = true
            }
            choice != null -> choice = null
            menu != null -> menu = null
            trackInfo != null -> trackInfo = null
            addToPlaylist != null -> addToPlaylist = null
            sleepDial -> sleepDial = false
            eqScreen != null -> eqScreen = null
            mixtape != null -> mixtape = null
            smartEdit != null -> smartEdit = null
            wallOpen && wallDest != null -> {
                wallDest = null
                if (wallDirect) {
                    wallDirect = false
                    wallOpen = false
                }
            }
            wallOpen -> wallOpen = false
            galleryOpen -> galleryOpen = false
            outputOpen -> outputOpen = false
            searchOpen -> searchOpen = false
            lyricsOpen -> lyricsOpen = false
            queueOpen -> queueOpen = false
            crateOpen && crateStack.isNotEmpty() -> crateStack = crateStack.dropLast(1)
            // 2.16.0: the default view's page is "home": Back closes the browse screen. In the crate style, Recent and
            // Playlists have no page step (browsePage changes nothing on screen), so Back closes there too.
            crateOpen && browsePage && (
                (crateTab != CrateTab.ALBUMS && crateTab == defaultCrateTab()) ||
                    (com.ondelune.player.Prefs.browseStyle == "crate" && (crateTab == CrateTab.RECENT || crateTab == CrateTab.PLAYLISTS))
                ) -> crateOpen = false
            crateOpen && browsePage -> browsePage = false
            crateOpen -> crateOpen = false
            rearOpen && settingsPage != null -> settingsPage = null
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

    /** Where the queue came from; null when playing from the full library. */
    var playContext by mutableStateOf(PlayContext.fromJson(com.ondelune.player.Prefs.playContext))
        private set

    fun setContext(ctx: PlayContext?) {
        playContext = ctx
        com.ondelune.player.Prefs.playContext = ctx?.toJson() ?: ""
    }

    /** Picks up a context written elsewhere (Android Auto's queues are recorded by the playback service). */
    fun syncContextFromPrefs() {
        val saved = PlayContext.fromJson(com.ondelune.player.Prefs.playContext)
        if (saved != playContext) playContext = saved
    }

    /** Returns the sleeve row to the full library without touching playback. */
    fun clearContext() = setContext(null)

    /** Plays [tracks]; [context] names the album or list it came from (null = the full library). */
    fun play(tracks: List<Track>, start: Int = 0, context: PlayContext? = null) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        setContext(context)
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
        val at = (c.currentMediaItemIndex + 1).coerceAtMost(c.mediaItemCount)
        c.addMediaItems(at, tracks.map { it.toMediaItem() })
        pinShuffled(c, at, tracks.size, false)
        toast(if (tracks.size == 1) "Playing next" else "${tracks.size} songs play next")
    }

    fun enqueue(tracks: List<Track>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        if (c.mediaItemCount == 0) {
            play(tracks)
            return
        }
        val at = c.mediaItemCount
        c.addMediaItems(tracks.map { it.toMediaItem() })
        pinShuffled(c, at, tracks.size, true)
        toast(if (tracks.size == 1) "Added to the queue" else "${tracks.size} songs added to the queue")
    }

    /** With shuffle on, asks the service to place the inserted items next ([end] = false) or last in the shuffle order. */
    private fun pinShuffled(c: MediaController, at: Int, n: Int, end: Boolean) {
        if (!c.shuffleModeEnabled) return
        c.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_PIN, Bundle.EMPTY),
            Bundle().apply { putInt("at", at); putInt("n", n); putBoolean("end", end) },
        )
    }

    fun toggleShuffle() {
        val c = controller ?: return
        val on = !c.shuffleModeEnabled
        c.shuffleModeEnabled = on
        toast(if (on) "Shuffle on" else "Shuffle off")
    }

    fun cycleRepeat() {
        val c = controller ?: return
        val next = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        c.repeatMode = next
        toast(
            when (next) {
                Player.REPEAT_MODE_ALL -> "Repeat all"
                Player.REPEAT_MODE_ONE -> "Repeat one"
                else -> "Repeat off"
            },
        )
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            // 2.16.0: the saved queue first (the app was closed), at its song and spot; the first album only without one.
            val f = c.sendCustomCommand(SessionCommand(PlaybackService.CMD_RESUME, Bundle.EMPTY), Bundle().apply { putBoolean("play", true) })
            f.addListener(
                {
                    val ok = runCatching { f.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                    if (!ok && controller === c && c.mediaItemCount == 0) library?.albums?.firstOrNull()?.let { play(it.tracks) }
                },
                ContextCompat.getMainExecutor(context),
            )
            return
        }
        if (c.playbackState == Player.STATE_ENDED) {
            // 2.16.0: again from the first song of the play order (with shuffle on, not queue item 0).
            c.seekTo(c.currentTimeline.getFirstWindowIndex(c.shuffleModeEnabled).coerceAtLeast(0), 0L)
            c.play()
            return
        }
        if (c.playWhenReady && c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun next() {
        controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() else toast("End of the queue") }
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
