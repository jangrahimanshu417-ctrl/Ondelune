package com.ondelune.player.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private fun ease(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * The track change: one calm style, the quiet dissolve, for every change (within an album too). The arm
 * lifts very slightly, the label art and the groove sheen cross-fade over about 700 ms while the platter
 * keeps turning, and the arm settles. It only animates: playback has already moved on and the music never
 * waits. A fast skip retargets the cross-fade from what is showing now to the newest record.
 *
 * The getters read [t], a snapshot state, so a draw block that uses them redraws while the change runs.
 */
class RecordChange {
    var t by mutableFloatStateOf(1f)
        private set

    /** The art that fades out over the new label. */
    var outArt: ImageBitmap? = null
        private set

    val active: Boolean get() = t < 1f

    /** Old label alpha: 1 at the start of the cross-fade, 0 at its end. */
    val crossfade: Float get() = if (t >= 1f) 0f else 1f - ease(fadeProgress(t))

    /** Groove sheen strength; it dips softly halfway through the cross-fade. */
    val sheen: Float get() = if (t >= 1f) 1f else 1f - 0.55f * sin(PI.toFloat() * fadeProgress(t))

    /** The slight lift of the arm (0 = resting on the record). */
    val armLift: Float get() = if (t > LIFT_FROM && t < LIFT_TO) ARM_LIFT else 0f

    /** Starts (or retargets) the change. [outgoing] is the art showing before this track. */
    fun start(outgoing: ImageBitmap?) {
        if (active) {
            val x = fadeProgress(t)
            // Keep whichever record is showing more, at the weight it has now, and fade it into the newest one.
            val keepOld = 1f - ease(x) >= 0.5f
            val nx = if (keepOld) x else 1f - x
            if (!keepOld) outArt = outgoing
            t = FADE_FROM + nx * (FADE_TO - FADE_FROM)
            return
        }
        outArt = outgoing
        t = 0f
    }

    fun advance(dt: Float) {
        if (t >= 1f) return
        t = min(1f, t + dt / DURATION)
        if (t >= 1f) outArt = null
    }

    private fun fadeProgress(tt: Float): Float = ((tt - FADE_FROM) / (FADE_TO - FADE_FROM)).coerceIn(0f, 1f)

    private companion object {
        /** Seconds: a short lift, 700 ms of cross-fade, then the settle. */
        const val DURATION = 1.2f
        const val FADE_FROM = 0.15f / DURATION
        const val FADE_TO = (0.15f + 0.70f) / DURATION
        const val LIFT_FROM = 0.02f
        const val LIFT_TO = 0.95f / DURATION
        const val ARM_LIFT = 0.3f
    }
}
