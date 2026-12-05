package com.ondelune.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ondelune.player.MainActivity
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.BitPerfectController
import com.ondelune.player.audio.EqProcessor
import com.ondelune.player.audio.LevelMeterProcessor
import com.ondelune.player.audio.OutputMode
import com.ondelune.player.store.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Background playback with lock screen and notification controls.
 * Audio-only renderer chain with 16-bit integer output by default. The EQ and level meter
 * copy bytes unchanged in bit-perfect mode. An experimental float sink can be swapped in,
 * which rebuilds the player and hands it to the same media session.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var player: ExoPlayer? = null
    private lateinit var bitPerfect: BitPerfectController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var floatBuilt = false

    // Play statistics for the current item.
    private var statId = -1L
    private var listenedMs = 0L
    private var counted = false
    private var lastTick = 0L

    // Fade and sleep state.
    private var fadeGain = 1f
    private var sleepGain = 1f
    private var fadingOut = false
    private var fadeInStart = 0L
    private var sleepFadeStart = 0L
    private var currentAlbum: String? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            bitPerfect.onTrackChanged(mediaItem?.localConfiguration?.uri)
            onTransition(mediaItem, reason)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                AudioBus.levelLeft = 0f
                AudioBus.levelRight = 0f
            }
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

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        bitPerfect = BitPerfectController(this, scope)
        val p = buildPlayer(AudioBus.mode.value == OutputMode.BIT_PERFECT && AudioBus.hiResFloat.value)
        player = p

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, p)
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

        bitPerfect.start()

        scope.launch {
            combine(AudioBus.mode, AudioBus.hiResFloat) { mode, hiRes -> mode == OutputMode.BIT_PERFECT && hiRes }
                .distinctUntilChanged()
                .collect { wantFloat -> if (wantFloat != floatBuilt) rebuild(wantFloat) }
        }
        scope.launch {
            AudioBus.mode.collect { applyVolume() }
        }
        scope.launch {
            while (isActive) {
                delay(100)
                tick()
            }
        }
    }

    private fun buildPlayer(useFloat: Boolean): ExoPlayer {
        val sink = DefaultAudioSink.Builder(this)
            .setAudioProcessors(arrayOf<AudioProcessor>(EqProcessor(), LevelMeterProcessor()))
            .setEnableFloatOutput(useFloat)
            .build()

        val service = this
        val renderersFactory = RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf<Renderer>(
                MediaCodecAudioRenderer(service, MediaCodecSelector.DEFAULT, handler, audioListener, sink),
            )
        }

        val p = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(listener)
        floatBuilt = useFloat
        AudioBus.floatEngine.value = useFloat
        return p
    }

    /** The sink is fixed when a player is built, so switching it means a new player with the same queue. */
    private fun rebuild(useFloat: Boolean) {
        val old = player ?: return
        val s = session ?: return
        val items = ArrayList<MediaItem>(old.mediaItemCount)
        for (i in 0 until old.mediaItemCount) items += old.getMediaItemAt(i)
        val index = old.currentMediaItemIndex
        val position = old.currentPosition
        val playWhenReady = old.playWhenReady
        val repeat = old.repeatMode
        val shuffle = old.shuffleModeEnabled
        old.removeListener(listener)
        old.pause()
        val keptId = statId
        val keptListened = listenedMs
        val keptCounted = counted
        statId = -1L

        val p = buildPlayer(useFloat)
        p.repeatMode = repeat
        p.shuffleModeEnabled = shuffle
        if (items.isNotEmpty()) {
            p.setMediaItems(items, index.coerceIn(0, items.size - 1), position.coerceAtLeast(0L))
            p.prepare()
        }
        statId = keptId
        listenedMs = keptListened
        counted = keptCounted
        s.setPlayer(p)
        player = p
        old.release()
        applyVolume()
        p.playWhenReady = playWhenReady
        bitPerfect.onTrackChanged(p.currentMediaItem?.localConfiguration?.uri)
    }

    private fun applyVolume() {
        val p = player ?: return
        p.volume = if (AudioBus.mode.value == OutputMode.BIT_PERFECT) 1f else (fadeGain * sleepGain).coerceIn(0f, 1f)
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
        if (fadingOut && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            fadeInStart = SystemClock.elapsedRealtime()
        } else {
            fadeGain = 1f
            fadeInStart = 0L
        }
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

        val enhanced = AudioBus.mode.value == OutputMode.ENHANCED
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
                    val remain = dur - p.currentPosition
                    if (!sameAlbum && remain in 0..fadeMs) {
                        fadingOut = true
                        fadeGain = (remain.toFloat() / fadeMs).coerceIn(0f, 1f)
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
        bitPerfect.stop()
        Store.flush()
        val s = session
        if (s != null) {
            s.player.release()
            s.release()
        }
        session = null
        player = null
        AudioBus.floatEngine.value = false
        scope.cancel()
        super.onDestroy()
    }
}
