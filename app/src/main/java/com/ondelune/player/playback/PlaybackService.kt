package com.ondelune.player.playback

import android.app.PendingIntent
import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.ondelune.player.MainActivity
import com.ondelune.player.Prefs
import com.ondelune.player.R
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AndroidOutput
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.ClassicAudioSink
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.FormatProbe
import com.ondelune.player.audio.IntegerOnlySink
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.ReplayGain
import com.ondelune.player.audio.StudioAudioSink
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.TrackFormat
import com.ondelune.player.audio.UsbDirectAudioSink
import com.ondelune.player.history.HistoryRecorder // v0.9 B
import com.ondelune.player.history.RecapAudio // v0.9 B
import com.ondelune.player.store.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Background playback with lock screen and notification controls.
 *
 * Three player builds, swapped with the same queue whenever the path changes (never for EQ changes):
 * - Ondelune Direct: [UsbDirectAudioSink] feeds our own USB driver. No EQ, no fades, no ReplayGain,
 *   sample-exact; the media session exposes the DAC's hardware volume as remote volume.
 * - Studio (the Android path's default): [StudioAudioSink], float with Ondelune's HQ resampler to the
 *   Android mixer's rate, the float EQ and fades, then Android's mixer.
 * - Classic 16-bit (compatibility, or automatically when Studio cannot start): v0.4.1's integer chain.
 * Direct and Studio decode with FFmpeg first; the phone's own decoders are a fallback that only ever
 * delivers integer PCM. The player's own volume always stays at 1.
 *
 * v0.6: a MediaLibraryService, so Android Auto can browse the library (see [CarLibrary]), search, play
 * from voice and show Shuffle and Repeat buttons. The phone keeps connecting through a MediaController.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private val worker: ListeningExecutorService = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    // 2.16.0: playback-critical work (a resume, a tapped album or voice request, the car start) has its own lane, so it
    // never waits behind Android Auto's tab prefetch or a browse list being built on [worker].
    private val playWorker: ListeningExecutorService = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    // 2.16.0: pre-rendering for the car (warm-up on connect, the next album's turntable) blocks neither lane.
    private val warmWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // Android Auto: the browsers connected from its package, and what was changed for the car.
    private val carControllers = HashSet<MediaSession.ControllerInfo>()
    private val carSince = HashMap<MediaSession.ControllerInfo, Long>() // 2.16.0: when each car browser connected
    private var projectionEndedAt = 0L // 2.16.0: when Android Auto last stopped projecting (elapsedRealtime)
    private var artEpoch = 0 // 2.16.0: busts the session's artwork cache when the car connects or disconnects
    @Volatile private var lastSearch: SearchHit? = null // 2.16.0: the car's search, run once for count and results
    private var sameQueueAt = 0L // 2.16.0: the loaded queue was just set again (resume): the same song goes on
    private val notifyCar = Runnable { notifyCarTree() }
    private var carTicks = 0
    private var tickMs = 100L
    private var carHadDirect = false
    private var carHadClassic = false
    private var player: ExoPlayer? = null
    private var volumePlayer: DirectVolumePlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private enum class Kind { DIRECT, STUDIO, CLASSIC }

    private var builtKind = Kind.STUDIO
    private val builtPath: OutputPath get() = if (builtKind == Kind.DIRECT) OutputPath.DIRECT else OutputPath.ANDROID
    private var probeJob: Job? = null
    private var resumeAfterGate = false
    private var handledDecline = 0
    private var rebuildTarget: Pair<Int, Long>? = null
    private var errorSkips = 0 // v2.2.0 final3: broken items skipped since playback last ran

    // Play statistics for the current item.
    private var statId = -1L
    private var listenedMs = 0L
    private var counted = false
    private var lastTick = 0L

    // v0.9 B: the on-device listening history (The Ondelune Year, record wear).
    private var history: HistoryRecorder? = null

    // Fade and sleep state (Android path only).
    private var fadeGain = 1f
    private var sleepGain = 1f
    private var fadingOut = false
    private var fadeInStart = 0L
    private var fadeInFromContent = false
    private var sleepFadeStart = 0L
    private var currentAlbum: String? = null

    // v2.12.2: shuffle order and the saved queue (car restarts, a stopped service).
    private var freshQueue = false // a new queue was asked for: when shuffle is on it gets a fresh order
    private var pendingOrder: IntArray? = null // a saved shuffle order waiting for its queue to load
    private var keepOrderUntil = 0L // a carried-over order is not replaced by a fresh one before this time
    private var saveJob: Job? = null
    private var lastSaveAt = 0L
    private val mainExecutor = Executor { main.post(it) }
    private val carStart = Runnable { startForCar() }

    // v2.14.0: Android Auto's own connection state is the truth for "in the car" (a browser that went away is not always
    // reported). Until it has reported a projection in this process, the connected browsers are used as before.
    private var carConn: androidx.car.app.connection.CarConnection? = null
    private var carProjecting = false
    private var carSeen = false
    private var driveStarted = false // the car start already ran (or is due) for this drive
    private val carObserver = androidx.lifecycle.Observer<Int> { type -> onCarConnection(type) }
    private var declinedMediaId: String? = null // v2.14.0: a song Direct turned down stays on Android

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onTrackChanged()
            onTransition(mediaItem, reason)
            updateWidget()
            updateCustomLayout() // v2.13.0: the heart follows the song
            saveSoon()
            prepareNextArt() // 2.16.0
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // v2.2.0 final: listening time counts from the moment play starts, not from the last (slower, idle) tick.
            if (isPlaying) {
                lastTick = SystemClock.elapsedRealtime()
                errorSkips = 0 // v2.2.0 final3
            } else {
                saveSoon(300L) // v2.12.2: the exact spot where it paused (the car switched off)
            }
            updateWidget()
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            updateWidget()
        }

        // 2.15.0 RG: volume levelling follows the ReplayGain tags of the track that is playing.
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            applyLevelling(tracks)
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                errorSkips = 0 // v2.2.0 final3: a new queue gets a fresh broken-file allowance
                onQueueChanged()
                carTreeChanged() // 2.16.0: "Now spinning" follows the queue in the car
            }
            probeNext()
            saveSoon()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            updateCustomLayout()
            // v2.12.2: shuffle switched on starts a fresh random order from the song that is playing, so every
            // other song comes once before any repeats (unless a carried-over order was just restored).
            if (shuffleModeEnabled) main.post { if (SystemClock.elapsedRealtime() >= keepOrderUntil) player?.let { if (it.shuffleModeEnabled) freshShuffle(it) } }
            saveSoon()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            updateCustomLayout()
            saveSoon()
        }

        // v0.9.5 T4: headphones unplugged on the Android path: Media3 already paused; say so gently.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY &&
                builtKind != Kind.DIRECT && AudioBus.path.value == OutputPath.ANDROID && !DirectEngine.isOpen
            ) {
                runCatching { DirectEngine.gentle("Headphones unplugged · paused") }
            }
        }

        // v0.9.5 T4: a Direct error caused by the DAC being unplugged is the unplug, not a failure: stay paused
        // and rebuild on the Android path with the same queue and position (the errored player is discarded).
        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            if (builtKind == Kind.DIRECT) {
                val unplug = runCatching { DirectEngine.absorbPlayerError() }.getOrDefault(false)
                if (unplug) {
                    AudioBus.pauseOnNextRebuild = true
                    if (p.mediaItemCount > 0) rebuildTarget = Pair(p.currentMediaItemIndex, p.currentPosition.coerceAtLeast(0L))
                    p.pause()
                    return
                }
            }
            // v2.2.0 final3: a broken, unreadable or vanished file is skipped instead of stopping the queue.
            // Sink errors (Studio→Classic fallback) are not in this list; a pending rebuild, repeat-one, the
            // queue end and a queue where every item fails all stop as before.
            val brokenItem = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
                else -> false
            }
            if (!brokenItem || p.repeatMode == Player.REPEAT_MODE_ONE || !p.hasNextMediaItem()) return
            if (kindFor(AudioBus.path.value, AudioBus.engine.value, AudioBus.studioFallback.value) != builtKind) return
            if (errorSkips >= p.mediaItemCount) return
            errorSkips++
            main.post {
                if (player === p && p.playerError != null) {
                    p.seekToNextMediaItem()
                    p.prepare()
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                history?.onEnded() // v0.9 B
                finishStats(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                statId = -1L
                val sleep = AudioBus.sleep.value
                if (sleep != null && sleep.endOfAlbum) fireSleep()
            }
        }
    }

    // The build depends only on the path and the Android engine, never on the EQ state.
    private fun kindFor(path: OutputPath, engine: AndroidEngine, fallback: String?): Kind = when {
        path == OutputPath.DIRECT && DirectEngine.isOpen -> Kind.DIRECT
        engine == AndroidEngine.CLASSIC || fallback != null -> Kind.CLASSIC
        else -> Kind.STUDIO
    }

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        history = HistoryRecorder(this) // v0.9 B
        // Hearing safety: a mixer preference left by v0.3 must not linger.
        AndroidOutput.clearAllMixerPreferences()
        val p = buildPlayer(kindFor(AudioBus.path.value, AudioBus.engine.value, AudioBus.studioFallback.value))
        player = p

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // The notification's small icon (a monochrome disc with a crescent) is res/drawable/media3_notification_small_icon.xml,
        // which overrides Media3's default by resource name, so the default notification provider is kept as it is.

        session = MediaLibrarySession.Builder(this, sessionPlayerFor(p), LibraryCallback())
            .setSessionActivity(openApp)
            .build()
        // Session-wide Shuffle and Repeat buttons (MediaSession.setCustomLayout, present since Media3 1.0).
        updateCustomLayout()
        // v2.14.0: follow Android Auto connecting and disconnecting (also when the app stayed open between drives).
        carConn = runCatching { androidx.car.app.connection.CarConnection(this) }.getOrNull()
        runCatching { carConn?.type?.observeForever(carObserver) }

        scope.launch {
            combine(AudioBus.path, AudioBus.engine, AudioBus.studioFallback) { path, engine, fallback -> kindFor(path, engine, fallback) }
                .distinctUntilChanged()
                .collect { kind -> if (kind != builtKind) rebuild(kind) }
        }
        scope.launch {
            // No Direct while Android Auto is connected: a DAC opened meanwhile is handed back to Android.
            combine(AudioBus.path, AudioBus.carConnected) { path, car -> car && path == OutputPath.DIRECT }
                .distinctUntilChanged()
                .collect { blocked -> if (blocked) DirectEngine.chooseAndroid() }
        }
        scope.launch {
            AudioBus.path.collect { applyVolume() }
        }
        scope.launch {
            // 2.15.0 RG: a new levelling choice (the Sound row, or a restored backup) applies at once to the song playing.
            Prefs.version.map { Prefs.levelling }.distinctUntilChanged().collect { applyLevelling(player?.currentTracks) }
        }
        scope.launch {
            // v2.13.0: the heart follows favourites changed on the phone (or by sync) while a song plays.
            Store.version
                .map { player?.currentMediaItem?.mediaId?.toLongOrNull()?.let { id -> id to Store.isFavourite(id) } }
                .distinctUntilChanged()
                .collect { updateCustomLayout() }
        }
        scope.launch {
            // 2.16.0: the car's Record Room and Crates follow plays, playlists and favourites changed on the phone.
            Store.version.collect { carTreeChanged() }
        }
        scope.launch {
            // 2.16.0: ... and what is "Now spinning" (the play context, also written by the car's own requests).
            Prefs.version.map { Prefs.playContext }.distinctUntilChanged().collect { carTreeChanged() }
        }
        scope.launch {
            // 2.16.0: ... and a finished library sync (songs added or removed).
            com.ondelune.player.library.LibrarySync.state.map { it.running }.distinctUntilChanged().collect { running -> if (!running) carTreeChanged() }
        }
        scope.launch {
            var first = true
            DirectEngine.pauseRequests.collect {
                if (first) {
                    first = false
                } else {
                    val pl = player
                    if (pl != null) {
                        if (DirectEngine.gated) resumeAfterGate = resumeAfterGate || pl.playWhenReady
                        pl.pause()
                    }
                }
            }
        }
        scope.launch {
            var first = true
            DirectEngine.resumeRequests.collect {
                if (first) {
                    first = false
                } else if (resumeAfterGate) {
                    resumeAfterGate = false
                    player?.play()
                }
            }
        }
        scope.launch {
            DirectEngine.declines.collect { d -> if (d != null && d.id != handledDecline) onDecline(d) }
        }
        scope.launch {
            DirectEngine.ui.map { it.volume }.distinctUntilChanged().collect { volumePlayer?.notifyVolume() }
        }
        scope.launch {
            while (isActive) {
                // v2.2.0 final: 10 ticks a second only while playing; paused, twice a second is plenty (battery).
                tickMs = if (player?.isPlaying == true) 100L else 500L
                delay(tickMs)
                tick()
            }
        }
        onTrackChanged()
        current = this
        updateWidget()
    }

    // ---------- v0.7 (B): the home-screen widget ----------

    /** Sends what is playing to the widget (it renders off the main thread, and only when one is placed). */
    private fun updateWidget() {
        val p = session?.player ?: player ?: return
        val md = p.mediaMetadata
        val art = md.artworkUri
        val albumId = if (art != null && art.authority == CarArt.AUTHORITY && art.pathSegments.size == 2 && art.pathSegments[0] == "album") {
            art.pathSegments[1].toLongOrNull()
        } else {
            null
        }
        val hasMedia = p.mediaItemCount > 0
        WidgetState.push(
            applicationContext,
            WidgetNow(
                title = md.title?.toString()?.takeIf { hasMedia && it.isNotBlank() } ?: "Ondelune",
                artist = md.artist?.toString()?.takeIf { hasMedia && it.isNotBlank() } ?: "Drop the needle",
                albumId = if (hasMedia) albumId else null,
                playing = p.isPlaying,
            ),
        )
    }

    /** The widget's previous, play/pause and next buttons, on the main thread, through the session's player. */
    fun widgetCommand(action: String) {
        main.post {
            val p = session?.player ?: return@post
            when (action) {
                WidgetTurntable.ACTION_PREV -> p.seekToPrevious()
                WidgetTurntable.ACTION_NEXT -> if (p.hasNextMediaItem()) p.seekToNextMediaItem()
                WidgetTurntable.ACTION_PLAY -> when {
                    p.mediaItemCount == 0 -> resumeSaved(play = true, done = null) // 2.16.0: the saved queue, where it stopped
                    p.playbackState == Player.STATE_ENDED -> {
                        // 2.16.0: again from the first song of the play order (with shuffle on, not queue item 0).
                        p.seekTo(p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled).coerceAtLeast(0), 0L)
                        p.play()
                    }
                    p.isPlaying -> p.pause()
                    else -> {
                        if (p.playbackState == Player.STATE_IDLE) p.prepare()
                        p.play()
                    }
                }
            }
        }
    }

    // ---------- Android Auto: library callback, custom buttons, car connection ----------

    private fun resolveUris(items: List<MediaItem>): MutableList<MediaItem> = items.map { item ->
        val uri = item.requestMetadata.mediaUri
        withArtwork(if (item.localConfiguration == null && uri != null) item.buildUpon().setUri(uri).build() else item)
    }.toMutableList()

    /**
     * v0.9.5: every queued item carries high-res artwork for the lock screen / Now Bar (the provider's album
     * cover, up to 1024 px). Items that arrive without any (an outside controller) get it from the loaded library.
     */
    private fun withArtwork(item: MediaItem): MediaItem = runCatching {
        val md = item.mediaMetadata
        if (md.artworkUri != null || md.artworkData != null) return@runCatching item
        val t = CarLibrary.cachedTrack(item.mediaId) ?: return@runCatching item
        item.buildUpon().setMediaMetadata(md.buildUpon().setArtworkUri(CarArt.nowPlaying(t.albumId)).build()).build()
    }.getOrDefault(item)

    // 2.15.0: also Media3's own checks, so cars with Android Automotive built in count as the car too.
    private fun isCar(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == GEARHEAD || session?.let { s ->
            runCatching { s.isAutoCompanionController(controller) || s.isAutomotiveController(controller) }.getOrDefault(false)
        } == true

    /** Shuffle (on/off) and Repeat (off, all, one): shown by Android Auto and in the notification. */
    private fun customLayout(p: Player): ImmutableList<CommandButton> {
        val shuffle = p.shuffleModeEnabled
        val repeat = p.repeatMode
        val shuffleButton = CommandButton.Builder()
            .setDisplayName(if (shuffle) "Shuffle on" else "Shuffle off")
            .setIconResId(if (shuffle) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle_off)
            .setSessionCommand(CMD_SHUFFLE)
            .build()
        val repeatButton = CommandButton.Builder()
            .setDisplayName(
                when (repeat) {
                    Player.REPEAT_MODE_ALL -> "Repeat all"
                    Player.REPEAT_MODE_ONE -> "Repeat one"
                    else -> "Repeat off"
                },
            )
            .setIconResId(
                when (repeat) {
                    Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat_all
                    Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one
                    else -> R.drawable.ic_repeat_off
                },
            )
            .setSessionCommand(CMD_REPEAT)
            .build()
        // v2.13.0: favourite the song that is playing (the heart), beside Shuffle and Repeat.
        val id = p.currentMediaItem?.mediaId?.toLongOrNull()
        val fav = id != null && runCatching { Store.isFavourite(id) }.getOrDefault(false)
        val heartButton = CommandButton.Builder()
            .setDisplayName(if (fav) "Favourite" else "Add to favourites")
            .setIconResId(if (fav) R.drawable.ic_heart_on else R.drawable.ic_heart_off)
            .setSessionCommand(CMD_FAV)
            .build()
        return ImmutableList.of(shuffleButton, repeatButton, heartButton)
    }

    private fun updateCustomLayout() {
        val s = session ?: return
        s.setCustomLayout(customLayout(s.player))
    }

    /** Android Auto is connected: its browser is, or the phone is in car mode. */
    private fun updateCar() {
        val uiCar = runCatching { getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_CAR }.getOrDefault(false)
        val connected = (if (carSeen) carProjecting else carControllers.isNotEmpty()) || uiCar
        if (connected == AudioBus.carConnected.value) return
        AudioBus.carConnected.value = connected
        // 2.16.0: the now-playing art looks different in and out of the car; the session reloads it for the song playing.
        main.post { refreshNowPlayingArt() }
        if (connected) {
            // 2.16.0: library, search index, first tiles and the turntable are ready before Android Auto asks.
            val app = applicationContext
            runCatching { warmWorker.execute { runCatching { CarLibrary.prewarm(app) } } }
            // The car plays through Android (Studio); Direct and Classic come back afterwards. Nothing resumes by itself.
            if (AudioBus.path.value == OutputPath.DIRECT || DirectEngine.isOpen) {
                carHadDirect = true
                DirectEngine.chooseAndroid()
            }
            if (AudioBus.engine.value == AndroidEngine.CLASSIC) {
                carHadClassic = true
                AudioBus.engine.value = AndroidEngine.STUDIO
            }
        } else {
            if (carHadClassic) {
                carHadClassic = false
                if (Prefs.androidEngine == "classic") AudioBus.engine.value = AndroidEngine.CLASSIC
            }
            if (carHadDirect) {
                carHadDirect = false
                // Direct starts again at its safe level, as on every connect.
                if (runCatching { DirectEngine.findAudioDevice() }.getOrNull() != null) DirectEngine.chooseDirect(null)
            }
        }
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (isCar(controller)) {
                val first = carControllers.isEmpty()
                carControllers += controller
                carSince[controller] = SystemClock.elapsedRealtime() // 2.16.0
                updateCar()
                // v2.12.2: the car switched on: carry on with the last song (Android Auto's own resume goes first).
                // v2.14.0: once Android Auto's connection state is known, it decides (once per drive).
                if (if (carSeen) carProjecting else first) scheduleCarStart()
            }
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(CMD_SHUFFLE)
                .add(CMD_REPEAT)
                .add(CMD_FAV)
                .add(CMD_PIN_SC)
                .add(CMD_RESUME_SC) // 2.16.0
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setCustomLayout(customLayout(session.player))
                .build()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            carSince.remove(controller) // 2.16.0
            if (carControllers.remove(controller)) {
                updateCar()
                if (carControllers.isEmpty()) {
                    if (!carSeen) {
                        main.removeCallbacks(carStart)
                        driveStarted = false
                    }
                    saveNow()
                }
            }
        }

        /**
         * v2.12.2: Play pressed with nothing loaded (Android Auto starting up, a Bluetooth play button, the
         * system's resume card): the saved queue, at the same song and spot, with its shuffle and repeat.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val app = applicationContext
            val restored = playWorker.submit(Callable { QueueMemory.restore(app) ?: throw IllegalStateException("No saved queue") }) // 2.16.0
            return Futures.transform(
                restored,
                com.google.common.base.Function<QueueMemory.Restored, MediaSession.MediaItemsWithStartPosition> { r ->
                    val p = player
                    if (p != null) prepareModes(p, r)
                    MediaSession.MediaItemsWithStartPosition(r.items, r.index.coerceIn(0, r.items.size - 1), r.positionMs.coerceAtLeast(0L))
                },
                mainExecutor,
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val p = session.player
            when (customCommand.customAction) {
                ACTION_SHUFFLE -> p.shuffleModeEnabled = !p.shuffleModeEnabled
                ACTION_FAV -> {
                    // v2.13.0: the heart in the car and the notification.
                    val id = p.currentMediaItem?.mediaId?.toLongOrNull()
                    if (id != null && !RecapAudio.isActive()) runCatching { Store.toggleFavourite(id) }
                    updateCustomLayout()
                }
                PlaybackService.CMD_PIN -> {
                    // v2.14.0: "Play next" / "Add to queue" with shuffle on: the new songs go right after the current one
                    // (or last) in the play order, not at random places.
                    val pl = player
                    if (pl != null && pl.shuffleModeEnabled) pinInOrder(pl, args.getInt("at", -1), args.getInt("n", 0), args.getBoolean("end", false))
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                PlaybackService.CMD_RESUME -> {
                    // 2.16.0: the app's Play with nothing loaded (the app was closed): the saved queue at its song and spot.
                    // Succeeds only when something is loaded; the app falls back to its first album otherwise.
                    val done = SettableFuture.create<SessionResult>()
                    resumeSaved(args.getBoolean("play", false)) { ok ->
                        done.set(SessionResult(if (ok) SessionResult.RESULT_SUCCESS else SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                    }
                    return done
                }
                ACTION_REPEAT -> p.repeatMode = when (p.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                else -> return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
            updateCustomLayout()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootParams = LibraryParams.Builder().setExtras(CarLibrary.rootExtras()).build()
            return Futures.immediateFuture(LibraryResult.ofItem(CarLibrary.rootItem(), rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val app = applicationContext
            return worker.submit(
                Callable {
                    val items = runCatching { CarLibrary.children(app, parentId, page, pageSize) }.getOrDefault(emptyList())
                    LibraryResult.ofItemList(items, params)
                },
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val app = applicationContext
            return worker.submit(
                Callable {
                    val item = runCatching { CarLibrary.item(app, mediaId) }.getOrNull()
                    if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError<MediaItem>(LibraryResult.RESULT_ERROR_BAD_VALUE)
                },
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val app = applicationContext
            return worker.submit(
                Callable {
                    val count = carSearch(app, query).size // 2.16.0: kept for onGetSearchResult
                    main.post { runCatching { session.notifySearchResultChanged(browser, query, count, params) } }
                    LibraryResult.ofVoid()
                },
            )
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val app = applicationContext
            return worker.submit(
                Callable {
                    val all = carSearch(app, query) // 2.16.0: the search onSearch already ran
                    val from = (page.toLong() * pageSize.toLong()).coerceAtLeast(0L)
                    val list = if (pageSize <= 0) all else if (from >= all.size) emptyList() else all.subList(from.toInt(), minOf(all.size.toLong(), from + pageSize).toInt())
                    LibraryResult.ofItemList(list, params)
                },
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            // 2.16.0: "Now spinning" is what is loaded already; it is never added again.
            val asked = mediaItems.filter { it.mediaId != CarLibrary.NOW_SPINNING_ID }
            if (asked.none { CarLibrary.isBrowseId(it.mediaId) }) return Futures.immediateFuture(resolveUris(asked))
            val app = applicationContext
            val requested = ArrayList(asked)
            return playWorker.submit( // 2.16.0
                Callable {
                    val out = ArrayList<MediaItem>()
                    for (item in requested) {
                        if (CarLibrary.isBrowseId(item.mediaId)) {
                            val q = runCatching { CarLibrary.resolve(app, item.mediaId) }.getOrNull()
                            if (q != null) out += CarLibrary.mediaItems(q)
                        } else {
                            out += resolveUris(listOf(item))
                        }
                    }
                    out.toMutableList()
                },
            )
        }

        /**
         * The phone's own requests (track ids with their URIs) keep the v0.5 behaviour. A car request (a browse id
         * or a voice search) becomes the right queue: an album from the tapped track, a playlist, a smart list,
         * an artist, or the whole library shuffled; an empty search resumes the queue or shuffles everything.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val single = mediaItems.singleOrNull()
            val query = single?.requestMetadata?.searchQuery
            val id = single?.mediaId.orEmpty()
            // 2.16.0: "Now spinning" in the car carries on with what is loaded (no restart from the first song).
            val spinning = single != null && id == CarLibrary.NOW_SPINNING_ID
            val browse = single != null && !spinning && CarLibrary.isBrowseId(id)
            val search = single != null && query != null && !browse && !spinning
            if (!browse && !search && !spinning) {
                freshQueue = true // v2.12.2
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(resolveUris(mediaItems), startIndex, startPositionMs))
            }
            val p = mediaSession.player
            var target = id
            if (spinning || (search && query.isNullOrBlank())) {
                // "Play music on Ondelune": the queue that is loaded, where it was; else everything, shuffled.
                if (p.mediaItemCount > 0) return Futures.immediateFuture(loadedQueue(p)) // 2.16.0: shared with "Now spinning"
                // v2.14.0: nothing loaded (the app was closed): the saved queue where it stopped; only without one, everything shuffled.
                // 2.16.0: for "Now spinning" without a saved queue, the album or list it names.
                val app0 = applicationContext
                val fallback = if (spinning) contextTarget() ?: CarLibrary.SHUFFLE else CarLibrary.SHUFFLE
                val shuffleOn = p.shuffleModeEnabled
                val saved = playWorker.submit(Callable { runCatching { QueueMemory.restore(app0) }.getOrNull() })
                return Futures.transformAsync(
                    saved,
                    com.google.common.util.concurrent.AsyncFunction<QueueMemory.Restored?, MediaSession.MediaItemsWithStartPosition> { r ->
                        val pl = player
                        if (r != null && r.items.isNotEmpty()) {
                            if (pl != null) prepareModes(pl, r)
                            Futures.immediateFuture(
                                MediaSession.MediaItemsWithStartPosition(r.items, r.index.coerceIn(0, r.items.size - 1), r.positionMs.coerceAtLeast(0L)),
                            )
                        } else {
                            if (pl != null && fallback == CarLibrary.SHUFFLE) pl.shuffleModeEnabled = true
                            val all = playWorker.submit(
                                Callable {
                                    val q = CarLibrary.resolve(app0, fallback) ?: throw IllegalArgumentException("Nothing to play")
                                    CarLibrary.remember(q)
                                    val random = fallback == CarLibrary.SHUFFLE || shuffleOn
                                    val start = if (random && q.tracks.size > 1) Random.nextInt(q.tracks.size) else q.start
                                    MediaSession.MediaItemsWithStartPosition(CarLibrary.mediaItems(q), start, 0L)
                                },
                            )
                            Futures.transform(
                                all,
                                com.google.common.base.Function<MediaSession.MediaItemsWithStartPosition, MediaSession.MediaItemsWithStartPosition> { x ->
                                    freshQueue = true
                                    x
                                },
                                mainExecutor,
                            )
                        }
                    },
                    mainExecutor,
                )
            }
            if (target == CarLibrary.SHUFFLE) p.shuffleModeEnabled = true
            val app = applicationContext
            val extras = single?.requestMetadata?.extras
            val spoken = if (search && target != CarLibrary.SHUFFLE) query.orEmpty() else null
            // v2.12.2: with shuffle on, a playlist, album, artist or folder starts at a random song (a tapped song stays).
            val randomStart = p.shuffleModeEnabled && spoken == null && !target.startsWith("track:")
            val resolved = playWorker.submit( // 2.16.0
                Callable {
                    val q = if (spoken != null) CarLibrary.playFromSearch(app, spoken, extras) else CarLibrary.resolve(app, target)
                    if (q == null) throw IllegalArgumentException("Nothing to play for this request")
                    CarLibrary.remember(q)
                    val start = if (randomStart && q.tracks.size > 1) Random.nextInt(q.tracks.size) else q.start
                    MediaSession.MediaItemsWithStartPosition(CarLibrary.mediaItems(q), start, 0L)
                },
            )
            // v2.12.2: only a request that found something counts as a new queue (a failed one changes nothing).
            return Futures.transform(
                resolved,
                com.google.common.base.Function<MediaSession.MediaItemsWithStartPosition, MediaSession.MediaItemsWithStartPosition> { r ->
                    freshQueue = true
                    r
                },
                mainExecutor,
            )
        }
    }

    /**
     * 2.16.0: the loaded queue, set again where it is (its shuffle order kept; the song playing goes on without a skip
     * or replay being counted). A finished queue starts over from the first song of its play order.
     */
    private fun loadedQueue(p: Player): MediaSession.MediaItemsWithStartPosition {
        val items = ArrayList<MediaItem>(p.mediaItemCount)
        for (i in 0 until p.mediaItemCount) items += p.getMediaItemAt(i)
        // v2.12.2: the same queue is set again; its shuffle order is put back unchanged.
        pendingOrder = if (p.shuffleModeEnabled) QueueMemory.shuffleOrderOf(p) else null
        freshQueue = false
        if (p.playbackState == Player.STATE_ENDED) {
            val first = p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled).coerceIn(0, items.size - 1)
            return MediaSession.MediaItemsWithStartPosition(items, first, 0L)
        }
        sameQueueAt = SystemClock.elapsedRealtime()
        return MediaSession.MediaItemsWithStartPosition(items, p.currentMediaItemIndex, p.currentPosition.coerceAtLeast(0L))
    }

    /** 2.16.0: the browse id of the album or list the loaded queue came from ("Now spinning"), or null. */
    private fun contextTarget(): String? {
        val c = com.ondelune.player.ui.PlayContext.fromJson(Prefs.playContext) ?: return null
        return when (c.kind) {
            com.ondelune.player.ui.PlayContext.ALBUM -> "album:${c.id}"
            com.ondelune.player.ui.PlayContext.PLAYLIST -> "playlist:${c.id}"
            com.ondelune.player.ui.PlayContext.SMART -> "smart:${c.id}"
            else -> null
        }
    }

    /** 2.16.0: the car's search, run once for onSearch's count and reused by onGetSearchResult (worker thread). */
    private fun carSearch(app: android.content.Context, query: String): List<MediaItem> {
        val now = SystemClock.elapsedRealtime()
        val hit = lastSearch
        if (hit != null && hit.query == query && now - hit.at < 60_000L) return hit.items
        val items = runCatching { CarLibrary.search(app, query) }.getOrDefault(emptyList())
        lastSearch = SearchHit(query, now, items)
        return items
    }

    /**
     * 2.16.0: nothing loaded: the saved queue at its song and spot (the app's Play after the app was closed, the
     * widget). [done] gets true once something is loaded.
     */
    private fun resumeSaved(play: Boolean, done: ((Boolean) -> Unit)?) {
        val p0 = player
        if (p0 == null) {
            done?.invoke(false)
            return
        }
        if (p0.mediaItemCount > 0) {
            if (play) {
                if (p0.playbackState == Player.STATE_IDLE) p0.prepare()
                p0.play()
            }
            done?.invoke(true)
            return
        }
        val app = applicationContext
        val queued = runCatching {
            playWorker.execute {
                val r = runCatching { QueueMemory.restore(app) }.getOrNull()
                main.post {
                    val q = player
                    if (q == null) {
                        done?.invoke(false)
                        return@post
                    }
                    if (q.mediaItemCount == 0) {
                        if (r == null || r.items.isEmpty()) {
                            done?.invoke(false)
                            return@post
                        }
                        prepareModes(q, r)
                        q.setMediaItems(r.items, r.index.coerceIn(0, r.items.size - 1), r.positionMs.coerceAtLeast(0L))
                        q.prepare()
                    } else if (q.playbackState == Player.STATE_IDLE && play) {
                        q.prepare()
                    }
                    if (play) q.play()
                    done?.invoke(true)
                }
            }
        }.isSuccess
        if (!queued) done?.invoke(false)
    }

    /** 2.16.0: the car's live browse nodes (Record Room, Crates, root) are re-read about a second after a change. */
    private fun carTreeChanged() {
        if (carControllers.isEmpty() && !AudioBus.carConnected.value) return
        main.removeCallbacks(notifyCar)
        main.postDelayed(notifyCar, 1000L)
    }

    private fun notifyCarTree() {
        val s = session ?: return
        if (carControllers.isEmpty() && !AudioBus.carConnected.value) return
        for (id in CarLibrary.LIVE_PARENTS) runCatching { s.notifyChildrenChanged(id, Int.MAX_VALUE, null) }
    }

    /** 2.16.0: the album now-playing art for an artwork uri of ours (album/<id>) as it should look now, or null. */
    private fun liveArt(u: Uri): Uri? {
        if (u.authority != CarArt.AUTHORITY || u.pathSegments.size != 2 || u.pathSegments[0] != "album") return null
        val id = u.pathSegments[1].toLongOrNull() ?: return null
        return runCatching { CarArt.nowPlaying(id) }.getOrNull()
    }

    /**
     * 2.16.0: gives queue item [i] the art uri for the current car state. Same media and uri, so playback is not
     * interrupted; with [bump] a uri that did not change still gets a new one, so the session loads the art again.
     */
    private fun refreshArtAt(p: ExoPlayer, i: Int, bump: Boolean): Uri? {
        if (i !in 0 until p.mediaItemCount) return null
        val item = p.getMediaItemAt(i)
        val u = item.mediaMetadata.artworkUri ?: return null
        val live = liveArt(u) ?: return null
        val target = when {
            live != u -> live
            bump -> live.buildUpon().appendQueryParameter("v", (++artEpoch).toString()).build()
            else -> return u
        }
        // 2.16.0: should the player report the swap as a transition, the same song goes on: no skip or replay counted.
        if (i == p.currentMediaItemIndex) sameQueueAt = SystemClock.elapsedRealtime()
        runCatching { p.replaceMediaItem(i, item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(target).build()).build()) }
        return target
    }

    /** 2.16.0: the car connected or disconnected: the song playing and the next one get the matching art. */
    private fun refreshNowPlayingArt() {
        val p = player ?: return
        refreshArtAt(p, p.currentMediaItemIndex, bump = true)
        prepareNextArt()
    }

    /** 2.16.0: the next song carries the art for the current car state, drawn ahead in the car (a cache hit on change). */
    private fun prepareNextArt() {
        main.post {
            val p = player ?: return@post
            val next = p.nextMediaItemIndex
            if (next == C.INDEX_UNSET) return@post
            val u = refreshArtAt(p, next, bump = false) ?: return@post
            if (!AudioBus.carConnected.value) return@post
            if (u.path == p.currentMediaItem?.mediaMetadata?.artworkUri?.path) return@post // same album: already drawn
            val app = applicationContext
            runCatching { warmWorker.execute { runCatching { app.contentResolver.openFileDescriptor(u, "r")?.close() } } }
        }
    }

    private fun sessionPlayerFor(p: ExoPlayer): Player {
        val direct = builtPath == OutputPath.DIRECT && DirectEngine.ui.value.hasVolume
        val wrapper = if (direct) DirectVolumePlayer(p) else null
        volumePlayer = wrapper
        return wrapper ?: p
    }

    private fun buildPlayer(kind: Kind): ExoPlayer {
        val direct = kind == Kind.DIRECT
        // Never ask the phone's own decoders for float: on One UI their float output was distorted for
        // 16-bit files. FFmpeg decodes first (its float is exact: 16-bit = s/32768, 24-bit = s/2^23); the
        // MediaCodec fallback sees the sink through IntegerOnlySink, so it only ever delivers integer PCM.
        val service = this
        val renderersFactory: RenderersFactory = when (kind) {
            Kind.DIRECT -> ffmpegFirst(UsbDirectAudioSink(DefaultAudioSink.Builder(this).setEnableFloatOutput(true).build()))
            Kind.STUDIO -> ffmpegFirst(StudioAudioSink(this))
            Kind.CLASSIC -> {
                val sink: AudioSink = ClassicAudioSink(this)
                RenderersFactory { handler, _, audioListener, _, _ ->
                    arrayOf<Renderer>(MediaCodecAudioRenderer(service, MediaCodecSelector.DEFAULT, handler, audioListener, sink))
                }
            }
        }

        val p = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            // Direct claims the DAC from Android, which Android reports as "audio becoming noisy";
            // Direct handles a real unplug itself (pause, release, fall back).
            .setHandleAudioBecomingNoisy(!direct)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(listener)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                AudioBus.decoder.value = decoderName
            }
        })
        builtKind = kind
        AudioBus.decoder.value = null
        if (direct) {
            StudioControl.info.value = null
        } else {
            AudioBus.engineInUse.value = if (kind == Kind.CLASSIC) AndroidEngine.CLASSIC else AndroidEngine.STUDIO
        }
        StudioControl.leadMs = 0L
        return p
    }

    private fun ffmpegFirst(sink: AudioSink): RenderersFactory {
        val service = this
        return RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf<Renderer>(
                FfmpegAudioRenderer(handler, audioListener, sink),
                MediaCodecAudioRenderer(service, MediaCodecSelector.DEFAULT, handler, audioListener, IntegerOnlySink(sink)),
            )
        }
    }

    /** The sink is fixed when a player is built, so switching it means a new player with the same queue. */
    private fun rebuild(kind: Kind) {
        val old = player ?: return
        val s = session ?: return
        val items = ArrayList<MediaItem>(old.mediaItemCount)
        for (i in 0 until old.mediaItemCount) items += old.getMediaItemAt(i)
        val target = rebuildTarget
        rebuildTarget = null
        val index = target?.first ?: old.currentMediaItemIndex
        val position = target?.second ?: old.currentPosition
        var playWhenReady = old.playWhenReady
        if (AudioBus.pauseOnNextRebuild) {
            AudioBus.pauseOnNextRebuild = false
            playWhenReady = false
        }
        val repeat = old.repeatMode
        val shuffle = old.shuffleModeEnabled
        val order = if (shuffle) QueueMemory.shuffleOrderOf(old) else null // v2.12.2: the same shuffle order goes on
        keepOrderUntil = SystemClock.elapsedRealtime() + 1500L
        old.removeListener(listener)
        old.pause()
        val keptId = statId
        val keptListened = listenedMs
        val keptCounted = counted
        statId = -1L
        val keptHistory = history?.detach() // v0.9 B: the same play goes on in the new player

        val p = buildPlayer(kind)
        p.repeatMode = repeat
        p.shuffleModeEnabled = shuffle
        if (items.isNotEmpty()) {
            p.setMediaItems(items, index.coerceIn(0, items.size - 1), position.coerceAtLeast(0L))
            if (order != null && order.size == items.size) applyOrder(p, order)
            p.prepare()
        }
        statId = keptId
        listenedMs = keptListened
        counted = keptCounted
        history?.attach(keptHistory) // v0.9 B
        s.setPlayer(sessionPlayerFor(p))
        player = p
        updateCustomLayout()
        old.release()
        applyVolume()
        p.playWhenReady = playWhenReady
        onTrackChanged()
    }

    // ---------- Formats, declined tracks ----------

    private fun uriAt(p: Player, index: Int): Uri? =
        if (index in 0 until p.mediaItemCount) p.getMediaItemAt(index).localConfiguration?.uri else null

    private fun onTrackChanged() {
        val p = player ?: return
        val uri = p.currentMediaItem?.localConfiguration?.uri
        probeJob?.cancel()
        if (uri == null) {
            AudioBus.track.value = null
            DirectEngine.currentSourceBits = null
            return
        }
        probeJob = scope.launch {
            val f: TrackFormat = withContext(Dispatchers.IO) { FormatProbe.probe(this@PlaybackService, uri) }
            AudioBus.track.value = f
            DirectEngine.currentSourceBits = f.bitsPerSample?.takeIf { f.isLossless }
            // A Direct session lent to Android for one track comes back as soon as a track fits again.
            // v2.14.0: never for the song Direct just turned down (that went back and forth without end).
            if (builtPath == OutputPath.ANDROID && p.currentMediaItem?.mediaId != declinedMediaId &&
                DirectEngine.canResumeFor(f.sampleRate, f.channels)
            ) {
                DirectEngine.resumeDirect()
            }
            probeNext()
        }
    }

    private fun probeNext() {
        val p = player ?: return
        val next = p.nextMediaItemIndex
        val uri = if (next != C.INDEX_UNSET) uriAt(p, next) else null
        if (uri == null) {
            DirectEngine.nextSourceBits = null
            return
        }
        scope.launch {
            val f = withContext(Dispatchers.IO) { FormatProbe.probe(this@PlaybackService, uri) }
            DirectEngine.nextSourceBits = f.bitsPerSample?.takeIf { f.isLossless }
        }
    }

    /** Direct declined a track (a rate or format the DAC cannot take untouched): play it through Android. */
    private fun onDecline(d: DirectEngine.Decline) {
        handledDecline = d.id
        val p = player ?: return
        val index = if (d.next && p.nextMediaItemIndex != C.INDEX_UNSET) p.nextMediaItemIndex else p.currentMediaItemIndex
        val position = if (d.next) 0L else p.currentPosition
        declinedMediaId = runCatching { p.getMediaItemAt(index).mediaId }.getOrNull()
        scope.launch {
            var waited = 0
            while (DirectEngine.pendingFrames() > 0L && waited < 2000) {
                delay(50)
                waited += 50
            }
            rebuildTarget = Pair(index, position)
            DirectEngine.suspendForDecline()
        }
    }

    private fun applyVolume() {
        val p = player ?: return
        // The player's own volume always stays at 1. On the Android path, fades are a smooth float gain inside
        // the sink; Direct is sample-exact and has none.
        if (p.volume != 1f) p.volume = 1f
        // v0.9 B: RecapAudio only ever lowers the gain (0..1, back to 1 when the Ondelune Year stops); Direct is untouched.
        StudioControl.targetGain = if (builtPath == OutputPath.DIRECT) 1f else (fadeGain * sleepGain * RecapAudio.effectiveGain()).coerceIn(0f, 1f)
    }

    // ---------- 2.15.0 RG: volume levelling (ReplayGain) ----------

    /**
     * Sets the levelling gain the Android-path EQ core glides to: off, Direct, or a track without tags is exactly 1
     * (untouched). While a new item is still loading (no audio track known yet) the current gain is kept.
     */
    private fun applyLevelling(tracks: androidx.media3.common.Tracks?) {
        val mode = Prefs.levelling
        if (mode == "off" || builtPath == OutputPath.DIRECT) {
            AudioBus.levelGain = 1f
            AudioBus.levelDb.value = null
            return
        }
        val format = tracks?.let { audioFormatOf(it) }
        if (format == null) {
            // 2.15.0: an emptied queue drops the last song's gain (and its "this record" hint) instead of keeping it.
            if (player?.currentMediaItem == null) {
                AudioBus.levelGain = 1f
                AudioBus.levelDb.value = null
            }
            return
        }
        val level = ReplayGain.level(format, mode)
        AudioBus.levelGain = level?.gain ?: 1f
        AudioBus.levelDb.value = level?.db
    }

    /** The selected audio track's format (it carries the file's tags as metadata), or null. */
    private fun audioFormatOf(tracks: androidx.media3.common.Tracks): androidx.media3.common.Format? {
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO || !g.isSelected) continue
            for (i in 0 until g.length) if (g.isTrackSelected(i)) return g.getTrackFormat(i)
        }
        return null
    }

    // ---------- Statistics ----------

    private fun onTransition(item: MediaItem?, reason: Int) {
        // 2.16.0: the loaded queue set again (resume, "Now spinning"): the same song goes on, no skip or replay counted.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && sameQueueAt > 0L) {
            val recent = SystemClock.elapsedRealtime() - sameQueueAt < 3000L
            sameQueueAt = 0L
            if (recent && statId >= 0 && item?.mediaId?.toLongOrNull() == statId) return
        }
        history?.onTransition(item, reason) // v0.9 B
        val previous = statId
        val previousAlbum = currentAlbum
        finishStats(reason)
        statId = item?.mediaId?.toLongOrNull() ?: -1L
        listenedMs = 0L
        counted = false
        currentAlbum = item?.mediaMetadata?.albumTitle?.toString()
        if (statId >= 0 && !RecapAudio.isActive() && (statId == previous || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) { // v0.9 B: not the Year's songs
            Store.recordReplay(statId)
        }
        // v2.3.0 R6: a repeat-one loop (REASON_REPEAT) is a natural hand-over too: it fades back in like a new song.
        val handOver = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        if (fadeInFromContent && handOver) {
            // The fade-in already began when the written audio reached this song; let it run.
        } else if (fadingOut && handOver) {
            fadeInStart = SystemClock.elapsedRealtime()
        } else {
            fadeGain = 1f
            fadeInStart = 0L
        }
        fadeInFromContent = false
        fadingOut = false
        applyVolume()

        val sleep = AudioBus.sleep.value
        if (sleep != null && sleep.endOfAlbum && previousAlbum != null) {
            val auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            // 2.16.0: with Repeat the album never changes: the wrap back to the first song of the play order (Repeat all),
            // or a Repeat-one loop, is the end of the album too.
            val wrapped = auto && player?.let { it.currentMediaItemIndex == it.currentTimeline.getFirstWindowIndex(it.shuffleModeEnabled) } == true
            if ((auto && (currentAlbum != previousAlbum || wrapped)) || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                player?.pause()
                fireSleep()
            }
        }
    }

    private fun finishStats(reason: Int) {
        val id = statId
        if (id < 0) return
        if (RecapAudio.isActive()) return // v0.9 B: the Ondelune Year's songs are not plays or skips
        val natural = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        if (natural) {
            Store.recordCompleted(id)
        } else if (!counted && listenedMs < 30_000L) {
            Store.recordSkip(id)
        }
    }

    // ---------- Ticker: stats, fades and the sleep timer ----------

    private fun tick() {
        val p = player ?: return
        // v2.12.2: while playing, the spot is saved every 15 seconds (a car switched off mid-song resumes close by).
        if (p.isPlaying && SystemClock.elapsedRealtime() - lastSaveAt > 15_000L) saveNow()
        // Car mode can start or end without a browser connecting (every two seconds is plenty).
        carTicks += tickMs.toInt()
        if (carTicks >= 2000) {
            carTicks = 0
            updateCar()
        }
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastTick == 0L) 0L else (now - lastTick).coerceAtMost(1000L)
        lastTick = now

        history?.tick(p, dt) // v0.9 B
        if (p.isPlaying && statId >= 0 && !RecapAudio.isActive()) { // v0.9 B: not during the Ondelune Year
            listenedMs += dt
            if (!counted) {
                val dur = p.duration
                val threshold = if (dur > 0) minOf(dur / 2, 240_000L) else 240_000L
                if (listenedMs >= threshold) {
                    counted = true
                    Store.recordPlay(statId)
                }
            }
        }

        val enhanced = builtPath == OutputPath.ANDROID
        val fadeMs = AudioBus.fadeSec.value * 1000L
        if (enhanced && fadeMs > 0) {
            if (fadeInStart > 0L) {
                val f = (now - fadeInStart).toFloat() / fadeMs
                if (f >= 1f) {
                    fadeGain = 1f
                    fadeInStart = 0L
                } else {
                    // v2.3.0 R6: equal-power fade-in (quarter sine), same length.
                    fadeGain = sin(f.coerceIn(0f, 1f) * (PI / 2.0).toFloat())
                }
            } else if (p.isPlaying) {
                val dur = p.duration
                val next = p.nextMediaItemIndex
                if (dur > 0 && next != C.INDEX_UNSET) {
                    val nextAlbum = p.getMediaItemAt(next).mediaMetadata.albumTitle?.toString()
                    val sameAlbum = nextAlbum != null && nextAlbum == currentAlbum
                    // The sink is writing about leadMs ahead of what is heard; the fade follows the written audio.
                    val remain = dur - p.currentPosition - StudioControl.leadMs
                    if (!sameAlbum && remain in 1..fadeMs) {
                        fadingOut = true
                        // v2.3.0 R6: equal-power fade-out (quarter cosine of the elapsed part), same length.
                        fadeGain = sin((remain.toFloat() / fadeMs).coerceIn(0f, 1f) * (PI / 2.0).toFloat())
                    } else if (fadingOut && remain <= 0L) {
                        // The written audio has reached the next song: its fade-in starts now, from silence.
                        fadingOut = false
                        fadeGain = 0f
                        fadeInStart = now
                        fadeInFromContent = true
                    } else if (fadingOut && remain > fadeMs) {
                        fadingOut = false
                        fadeGain = 1f
                    }
                }
            }
        } else {
            fadeGain = 1f
            fadingOut = false
            fadeInStart = 0L
            fadeInFromContent = false
        }

        val sleep = AudioBus.sleep.value
        if (sleep == null) {
            sleepFadeStart = 0L
            sleepGain = 1f
        } else if (!sleep.endOfAlbum && now >= sleep.endElapsed) {
            if (!p.isPlaying || !enhanced) {
                p.pause()
                fireSleep()
            } else {
                if (sleepFadeStart == 0L) sleepFadeStart = now
                val f = (now - sleepFadeStart) / 8000f
                // 2.6.0 S1: the same equal-power curve as the song fades (quarter cosine), not a straight line.
                sleepGain = sin((1f - f).coerceIn(0f, 1f) * (PI / 2.0).toFloat())
                if (f >= 1f) {
                    p.pause()
                    fireSleep()
                }
            }
        }
        applyVolume()
    }

    // ---------- v2.12.2: shuffle order, the saved queue and the car start ----------

    /** A fresh random order that starts with the current song, so every other song plays once before repeats. */
    @OptIn(UnstableApi::class)
    private fun freshShuffle(p: ExoPlayer) {
        val n = p.mediaItemCount
        if (n < 2) return
        val cur = p.currentMediaItemIndex.coerceIn(0, n - 1)
        val rest = (0 until n).filter { it != cur }.shuffled()
        val order = IntArray(n)
        order[0] = cur
        rest.forEachIndexed { i, v -> order[i + 1] = v }
        applyOrder(p, order)
    }

    /** Sets a shuffle order (a permutation of the queue's indexes); anything else is ignored. */
    @OptIn(UnstableApi::class)
    private fun applyOrder(p: ExoPlayer, order: IntArray) {
        val n = p.mediaItemCount
        if (order.size != n || n == 0) return
        val seen = BooleanArray(n)
        for (v in order) {
            if (v < 0 || v >= n || seen[v]) return
            seen[v] = true
        }
        runCatching { p.setShuffleOrder(DefaultShuffleOrder(order, SystemClock.elapsedRealtime())) }
    }

    /** A new queue arrived: a saved order is put back, or (shuffle on) a fresh one starts from the chosen song. */
    private fun onQueueChanged() {
        val p = player ?: return
        val saved = pendingOrder
        if (saved != null) {
            pendingOrder = null
            freshQueue = false
            if (saved.size == p.mediaItemCount) {
                keepOrderUntil = SystemClock.elapsedRealtime() + 1500L
                main.post { player?.let { applyOrder(it, saved) } }
                return
            }
            freshQueue = true
        }
        if (!freshQueue) return
        freshQueue = false
        if (SystemClock.elapsedRealtime() < keepOrderUntil) return // an order was just carried over
        if (p.shuffleModeEnabled) main.post { player?.let { if (it.shuffleModeEnabled) freshShuffle(it) } }
    }

    /** Shuffle, repeat and the saved order for a restored queue (set before its songs load). */
    private fun prepareModes(p: ExoPlayer, r: QueueMemory.Restored) {
        // A saved order is protected from the shuffle-on fresh order; without one, a fresh order is wanted.
        keepOrderUntil = if (r.shuffle && r.order != null) SystemClock.elapsedRealtime() + 1500L else 0L
        p.repeatMode = r.repeat
        p.shuffleModeEnabled = r.shuffle
        pendingOrder = if (r.shuffle) r.order else null
        freshQueue = r.shuffle && r.order == null
    }

    private fun saveSoon(delayMs: Long = 1500L) {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(delayMs)
            saveNow()
        }
    }

    /** Saves the queue as it is now (the file is written on the worker thread). */
    private fun saveNow() {
        val p = player ?: return
        lastSaveAt = SystemClock.elapsedRealtime()
        if (RecapAudio.isActive()) return // the Ondelune Year's songs are not the listener's queue
        val app = applicationContext
        val s = QueueMemory.capture(p) ?: run {
            // v2.14.0: a queue too long to keep must not leave an older one to resume.
            if (p.mediaItemCount > QueueMemory.MAX_ITEMS) runCatching { worker.execute { QueueMemory.clear(app) } }
            return
        }
        runCatching { worker.execute { QueueMemory.write(app, s) } }
    }

    /** Android Auto connected: play on from where it stopped; with nothing loaded, the saved queue. */
    private fun startForCar() {
        if (!inCar()) return
        val p = player ?: return
        if (p.mediaItemCount > 0) {
            if (!p.playWhenReady || p.playbackState != Player.STATE_READY) {
                // 2.16.0: a finished queue starts over from the first song of its play order (not just its last song).
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled).coerceAtLeast(0), 0L)
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                p.play()
            }
            return
        }
        val app = applicationContext
        runCatching {
            playWorker.execute { // 2.16.0
                val r = runCatching { QueueMemory.restore(app) }.getOrNull() ?: return@execute
                main.post {
                    val pl = player ?: return@post
                    if (pl.mediaItemCount > 0 || !inCar()) return@post
                    prepareModes(pl, r)
                    pl.setMediaItems(r.items, r.index.coerceIn(0, r.items.size - 1), r.positionMs.coerceAtLeast(0L))
                    pl.prepare()
                    pl.play()
                }
            }
        }
    }

    /** v2.14.0: in the car now (Android Auto's state once known, else a connected car browser). */
    private fun inCar(): Boolean = if (carSeen) carProjecting else carControllers.isNotEmpty()

    /** v2.14.0: the car start runs once per drive, a moment after Android Auto's own resume. */
    private fun scheduleCarStart() {
        if (driveStarted) return
        driveStarted = true
        main.removeCallbacks(carStart)
        main.postDelayed(carStart, CAR_START_DELAY_MS)
    }

    /** v2.14.0: Android Auto connected or disconnected (projection state from the car connection provider). */
    private fun onCarConnection(type: Int) {
        val projecting = type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_PROJECTION
        if (projecting) carSeen = true
        if (projecting == carProjecting) return
        carProjecting = projecting
        if (projecting) {
            // 2.16.0: a car browser from an earlier drive whose going-away was never reported is forgotten (it connected
            // before the last projection ended), so it cannot start Ondelune over another app's drive.
            val ended = projectionEndedAt
            if (ended > 0L) {
                carControllers.removeAll { (carSince[it] ?: 0L) < ended }
                carSince.keys.retainAll(carControllers)
            }
            // Only when Ondelune has been the car's player (its browser connected): never takes over another app's drive.
            if (carControllers.isNotEmpty()) scheduleCarStart()
        } else {
            projectionEndedAt = SystemClock.elapsedRealtime() // 2.16.0
            main.removeCallbacks(carStart)
            driveStarted = false
            saveNow()
        }
        updateCar()
    }

    /** v2.14.0: moves the queue positions [at, at+n) right after the current song in the shuffle order (or to its end). */
    private fun pinInOrder(p: ExoPlayer, at: Int, n: Int, end: Boolean) {
        val count = p.mediaItemCount
        if (n <= 0 || at < 0 || at + n > count) return
        val order = QueueMemory.shuffleOrderOf(p) ?: return
        val added = (at until at + n).toList()
        val rest = order.filter { it < at || it >= at + n }.toMutableList()
        val cur = p.currentMediaItemIndex
        val pos = if (end) rest.size else rest.indexOf(cur).let { if (it < 0) 0 else it + 1 }
        rest.addAll(pos, added)
        keepOrderUntil = SystemClock.elapsedRealtime() + 1500L
        applyOrder(p, rest.toIntArray())
    }

    private fun fireSleep() {
        AudioBus.sleep.value = null
        sleepFadeStart = 0L
        sleepGain = 1f
        AudioBus.sleepFired.value = AudioBus.sleepFired.value + 1
        applyVolume()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        // v2.2.0 final: a finished queue (STATE_ENDED keeps playWhenReady true) no longer keeps the service alive.
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        main.removeCallbacks(carStart)
        main.removeCallbacks(notifyCar) // 2.16.0
        runCatching { carConn?.type?.removeObserver(carObserver) }
        saveJob?.cancel()
        saveNow() // v2.12.2
        history?.onStop() // v0.9 B
        Store.flush()
        val s = session
        if (s != null) {
            s.player.release()
            s.release()
        }
        session = null
        player = null
        volumePlayer = null
        if (AudioBus.carConnected.value) AudioBus.carConnected.value = false
        worker.shutdown()
        playWorker.shutdown() // 2.16.0
        warmWorker.shutdown()
        scope.cancel()
        super.onDestroy()
        // The widget goes idle: its buttons now open the app.
        WidgetState.push(applicationContext, null)
    }

    companion object {
        /** The running service, for the widget's buttons (main thread only; null when it is not running). */
        @Volatile
        @android.annotation.SuppressLint("StaticFieldLeak")
        var current: PlaybackService? = null
            private set

        /** v2.14.0: custom command from the app: args "at", "n", "end" (see pinInOrder). */
        const val CMD_PIN = "com.ondelune.player.PIN"

        /** 2.16.0: custom command from the app: Play with nothing loaded resumes the saved queue; arg "play". */
        const val CMD_RESUME = "com.ondelune.player.RESUME"
    }

    /** 2.16.0: the car's last search (query, when, results). */
    private class SearchHit(val query: String, val at: Long, val items: List<MediaItem>)
}

private const val GEARHEAD = "com.google.android.projection.gearhead"
private const val CAR_START_DELAY_MS = 2500L // v2.12.2: after Android Auto's own resume, before ours
private const val ACTION_SHUFFLE = "com.ondelune.player.SHUFFLE"
private const val ACTION_REPEAT = "com.ondelune.player.REPEAT"
private val CMD_SHUFFLE = SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY)
private val CMD_REPEAT = SessionCommand(ACTION_REPEAT, Bundle.EMPTY)
private const val ACTION_FAV = "com.ondelune.player.FAVOURITE"
private val CMD_FAV = SessionCommand(ACTION_FAV, Bundle.EMPTY)
private val CMD_PIN_SC = SessionCommand(PlaybackService.CMD_PIN, Bundle.EMPTY)
private val CMD_RESUME_SC = SessionCommand(PlaybackService.CMD_RESUME, Bundle.EMPTY) // 2.16.0

/**
 * Exposes the DAC's hardware volume as remote device volume, so the volume keys move the DAC even when
 * Ondelune is in the background. Only used in Direct when the DAC has a Feature Unit volume.
 */
@OptIn(UnstableApi::class)
private class DirectVolumePlayer(player: Player) : ForwardingPlayer(player) {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private val info: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(STEPS).build()

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
        super.removeListener(listener)
    }

    override fun getDeviceInfo(): DeviceInfo = info

    override fun getDeviceVolume(): Int = (DirectEngine.ui.value.volume * STEPS).roundToInt().coerceIn(0, STEPS)

    override fun isDeviceMuted(): Boolean = false

    // Only the non-deprecated "with flags" variants (Media3 1.1+) are overridden and advertised; the media
    // session calls these for the remote volume provider. The deprecated no-flag overloads are left to
    // ForwardingPlayer so this class cannot break on their signatures.
    override fun setDeviceVolume(volume: Int, flags: Int) {
        // Hearing safety: a system request for an absolute level only ever moves one step in its direction.
        DirectEngine.requestSystemVolume(volume, STEPS)
    }

    override fun increaseDeviceVolume(flags: Int) {
        DirectEngine.stepVolume(1)
    }

    override fun decreaseDeviceVolume(flags: Int) {
        DirectEngine.stepVolume(-1)
    }

    override fun setDeviceMuted(muted: Boolean, flags: Int) = Unit

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().addAll(*EXTRA_COMMANDS).build()

    override fun isCommandAvailable(command: Int): Boolean = command in EXTRA_COMMANDS || super.isCommandAvailable(command)

    fun notifyVolume() {
        val v = getDeviceVolume()
        for (l in listeners) l.onDeviceVolumeChanged(v, false)
    }

    companion object {
        const val STEPS = 30

        val EXTRA_COMMANDS: IntArray = intArrayOf(
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
    }
}
