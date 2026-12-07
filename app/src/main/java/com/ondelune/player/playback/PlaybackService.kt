package com.ondelune.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ondelune.player.MainActivity
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AndroidOutput
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.ClassicAudioSink
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.FormatProbe
import com.ondelune.player.audio.IntegerOnlySink
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.StudioAudioSink
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.TrackFormat
import com.ondelune.player.audio.UsbDirectAudioSink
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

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
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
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

    // Play statistics for the current item.
    private var statId = -1L
    private var listenedMs = 0L
    private var counted = false
    private var lastTick = 0L

    // Fade and sleep state (Android path only).
    private var fadeGain = 1f
    private var sleepGain = 1f
    private var fadingOut = false
    private var fadeInStart = 0L
    private var fadeInFromContent = false
    private var sleepFadeStart = 0L
    private var currentAlbum: String? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onTrackChanged()
            onTransition(mediaItem, reason)
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            probeNext()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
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

        session = MediaSession.Builder(this, sessionPlayerFor(p))
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val resolved = mediaItems.map { item ->
                        val uri = item.requestMetadata.mediaUri
                        if (item.localConfiguration == null && uri != null) {
                            item.buildUpon().setUri(uri).build()
                        } else {
                            item
                        }
                    }.toMutableList()
                    return Futures.immediateFuture(resolved)
                }
            })
            .build()

        scope.launch {
            combine(AudioBus.path, AudioBus.engine, AudioBus.studioFallback) { path, engine, fallback -> kindFor(path, engine, fallback) }
                .distinctUntilChanged()
                .collect { kind -> if (kind != builtKind) rebuild(kind) }
        }
        scope.launch {
            AudioBus.path.collect { applyVolume() }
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
                delay(100)
                tick()
            }
        }
        onTrackChanged()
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
        old.removeListener(listener)
        old.pause()
        val keptId = statId
        val keptListened = listenedMs
        val keptCounted = counted
        statId = -1L

        val p = buildPlayer(kind)
        p.repeatMode = repeat
        p.shuffleModeEnabled = shuffle
        if (items.isNotEmpty()) {
            p.setMediaItems(items, index.coerceIn(0, items.size - 1), position.coerceAtLeast(0L))
            p.prepare()
        }
        statId = keptId
        listenedMs = keptListened
        counted = keptCounted
        s.setPlayer(sessionPlayerFor(p))
        player = p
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
            if (builtPath == OutputPath.ANDROID && DirectEngine.canResumeFor(f.sampleRate)) DirectEngine.resumeDirect()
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
        StudioControl.targetGain = if (builtPath == OutputPath.DIRECT) 1f else (fadeGain * sleepGain).coerceIn(0f, 1f)
    }

    // ---------- Statistics ----------

    private fun onTransition(item: MediaItem?, reason: Int) {
        val previous = statId
        val previousAlbum = currentAlbum
        finishStats(reason)
        statId = item?.mediaId?.toLongOrNull() ?: -1L
        listenedMs = 0L
        counted = false
        currentAlbum = item?.mediaMetadata?.albumTitle?.toString()
        if (statId >= 0 && (statId == previous || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) {
            Store.recordReplay(statId)
        }
        if (fadeInFromContent && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            // The fade-in already began when the written audio reached this song; let it run.
        } else if (fadingOut && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            fadeInStart = SystemClock.elapsedRealtime()
        } else {
            fadeGain = 1f
            fadeInStart = 0L
        }
        fadeInFromContent = false
        fadingOut = false
        applyVolume()

        val sleep = AudioBus.sleep.value
        if (sleep != null && sleep.endOfAlbum && previousAlbum != null && currentAlbum != previousAlbum &&
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        ) {
            player?.pause()
            fireSleep()
        }
    }

    private fun finishStats(reason: Int) {
        val id = statId
        if (id < 0) return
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
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastTick == 0L) 0L else (now - lastTick).coerceAtMost(1000L)
        lastTick = now

        if (p.isPlaying && statId >= 0) {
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
                    fadeGain = f.coerceIn(0f, 1f)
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
                        fadeGain = (remain.toFloat() / fadeMs).coerceIn(0f, 1f)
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
                sleepGain = (1f - f).coerceIn(0f, 1f)
                if (f >= 1f) {
                    p.pause()
                    fireSleep()
                }
            }
        }
        applyVolume()
    }

    private fun fireSleep() {
        AudioBus.sleep.value = null
        sleepFadeStart = 0L
        sleepGain = 1f
        AudioBus.sleepFired.value = AudioBus.sleepFired.value + 1
        applyVolume()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        Store.flush()
        val s = session
        if (s != null) {
            s.player.release()
            s.release()
        }
        session = null
        player = null
        volumePlayer = null
        scope.cancel()
        super.onDestroy()
    }
}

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
