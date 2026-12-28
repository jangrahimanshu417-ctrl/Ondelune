package com.ondelune.player.ui

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.history.RecapAudio
import com.ondelune.player.library.Track
import com.ondelune.player.library.toMediaItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * v0.9 B: the Ondelune Year's music, through the ordinary player.
 *
 * Hearing safety: the songs fade in from silence to at most [LEVEL] of the listener's own volume through
 * [RecapAudio] (a gain of 0..1 on the Android path, so never louder than before), and no volume, ceiling or
 * Direct setting is ever touched. In Ondelune Direct (sample-exact, no gain) and in the car the Year stays
 * silent. The listener's queue, position, shuffle and repeat are saved before the first song and given back,
 * paused, when the Year closes.
 */
object RecapPlayer {
    /** The Year plays softly: at most this share of the listener's own level. */
    private const val LEVEL = 0.85f

    private class Saved(
        val items: List<MediaItem>,
        val index: Int,
        val position: Long,
        val shuffle: Boolean,
        val repeat: Int,
    )

    private val scope = MainScope()
    private var job: Job? = null
    private var beatJob: Job? = null
    private var saved: Saved? = null
    private var playingId: Long? = null

    /** Music is allowed only on the Android path (where it can fade), never in Direct or in the car. */
    private fun allowed(): Boolean =
        AudioBus.path.value != OutputPath.DIRECT && !DirectEngine.isOpen && !AudioBus.carConnected.value

    /** Plays [track] from about 35% in, fading in over 1.5 s (after fading out whatever the Year played before). */
    fun cue(state: AppState, track: Track?) {
        if (track == null || track.id == playingId) return
        if (!allowed()) return
        val c = state.controller ?: return
        val prev = job
        job = scope.launch {
            prev?.cancelAndJoin()
            startBeat()
            if (saved == null) {
                val items = ArrayList<MediaItem>(c.mediaItemCount)
                for (i in 0 until c.mediaItemCount) items += c.getMediaItemAt(i)
                saved = Saved(items, c.currentMediaItemIndex, c.currentPosition, c.shuffleModeEnabled, c.repeatMode)
                if (c.isPlaying) {
                    RecapAudio.gain = 1f
                    RecapAudio.beat()
                    fadeTo(0f, 600L)
                }
            } else if (c.isPlaying) {
                fadeTo(0f, 650L)
            }
            if (!allowed()) {
                // 2.15.0: the car or Direct arrived during the fade: pause what was faded out (it no longer plays on
                // silently) and give the gain back, so the car's own playback is never held at zero while the Year is open.
                c.pause()
                beatJob?.cancel()
                beatJob = null
                RecapAudio.end()
                return@launch
            }
            RecapAudio.gain = 0f
            RecapAudio.beat()
            playingId = track.id
            val start = (track.durationMs * 0.35f).toLong().coerceAtLeast(0L)
            c.setMediaItems(listOf(track.toMediaItem()), 0, start)
            c.repeatMode = Player.REPEAT_MODE_ONE
            c.prepare()
            c.play()
            delay(150L)
            fadeTo(LEVEL, 1500L)
        }
    }

    /** Fades out, gives the listener's queue back (paused) and returns the gain to normal. */
    fun close(state: AppState) {
        val s = saved
        // Cleared now, so a cue() during the fade-out plays (and cancels this close) instead of returning early.
        playingId = null
        val prev = job
        job = scope.launch {
            prev?.cancelAndJoin()
            val c = state.controller
            if (s != null && c != null) {
                if (c.isPlaying) fadeTo(0f, 450L)
                c.pause()
                if (s.items.isEmpty()) {
                    c.clearMediaItems()
                } else {
                    // Rebuilt from the library where possible, so every item carries its own address again.
                    val items = s.items.map { state.track(it.mediaId)?.toMediaItem() ?: it }
                    c.setMediaItems(items, s.index.coerceIn(0, items.size - 1), s.position.coerceAtLeast(0L))
                    c.prepare()
                }
                c.shuffleModeEnabled = s.shuffle
                c.repeatMode = s.repeat
                c.pause()
                // Still "the Year" for a moment, so the switch back is not counted as a skip.
                RecapAudio.beat()
                delay(500L)
            }
            saved = null
            playingId = null
            beatJob?.cancel()
            beatJob = null
            RecapAudio.end()
        }
    }

    /**
     * v0.9.1: the activity is going away while the Year is open. Runs at once (no coroutine), while the
     * controller is still connected: the Year's song stops and the listener's queue comes back, paused. The
     * heartbeat simply stops, so the gain and the statistics return to normal within three seconds.
     */
    fun abandon(state: AppState) {
        job?.cancel()
        job = null
        beatJob?.cancel()
        beatJob = null
        val s = saved
        val c = state.controller
        if (s != null && c != null) {
            runCatching {
                c.pause()
                if (s.items.isEmpty()) {
                    c.clearMediaItems()
                } else {
                    val items = s.items.map { state.track(it.mediaId)?.toMediaItem() ?: it }
                    c.setMediaItems(items, s.index.coerceIn(0, items.size - 1), s.position.coerceAtLeast(0L))
                    c.prepare()
                }
                c.shuffleModeEnabled = s.shuffle
                c.repeatMode = s.repeat
                c.pause()
            }
        }
        saved = null
        playingId = null
    }

    private fun startBeat() {
        if (beatJob?.isActive == true) return
        beatJob = scope.launch {
            while (isActive) {
                RecapAudio.beat()
                delay(500L)
            }
        }
    }

    private suspend fun fadeTo(target: Float, ms: Long) {
        val from = RecapAudio.gain
        val t0 = SystemClock.uptimeMillis()
        while (true) {
            val f = ((SystemClock.uptimeMillis() - t0).toFloat() / ms.coerceAtLeast(1L)).coerceIn(0f, 1f)
            RecapAudio.gain = (from + (target - from) * f).coerceIn(0f, 1f)
            RecapAudio.beat()
            if (f >= 1f) break
            delay(20L)
        }
    }
}
