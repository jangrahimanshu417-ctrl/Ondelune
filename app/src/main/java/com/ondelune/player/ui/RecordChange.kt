package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The four record-change styles; the value is what [com.ondelune.player.Prefs.recordChange] stores. */
object ChangeStyle {
    const val BUTLER = "butler"
    const val SLEEVE = "sleeve"
    const val CHANGER = "changer"
    const val DISSOLVE = "dissolve"
}

private fun ease(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun easeInOutCubic(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
}

private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

/**
 * Where the record is during a change, in abstract terms. The deck and the cover screens map it onto
 * their own geometry: [travel] 0 is on the platter and 1 at the destination (the record box, or the
 * sleeve on the shelf), [lift] raises the record off the mat, [hidden] slips it behind the box lid.
 */
class ChangePose {
    var showOld = false
    var travel = 0f
    var lift = 0f
    var hidden = 0f
    var squash = 1f
    var shadowSoft = 0f
    var alpha = 1f
    var shadowAlpha = 1f
    var underAlpha = 0f
    var crossfade = 0f
    var sheen = 1f
    var armRest = false
    var armLift = 0f
    var platterStop = false
    var sleeveLift = 0f

    fun reset() {
        showOld = false; travel = 0f; lift = 0f; hidden = 0f; squash = 1f; shadowSoft = 0f
        alpha = 1f; shadowAlpha = 1f; underAlpha = 0f; crossfade = 0f; sheen = 1f
        armRest = false; armLift = 0f; platterStop = false; sleeveLift = 0f
    }
}

/**
 * The record-change timeline. It only animates: playback has already moved on and the music starts on
 * time. A skip during a change never queues another one: the remaining outward motion is compressed to
 * about 350 ms and only the final record arrives with a full, calm settle.
 */
class RecordChange {
    var style: String = ChangeStyle.BUTLER
        private set
    var sameAlbum: Boolean = false
        private set
    var t by mutableFloatStateOf(1f)
        private set
    var outArt: ImageBitmap? = null
        private set
    private var rushRate = 0f
    val pose = ChangePose()

    val active: Boolean get() = t < 1f

    private val duration: Float get() = if (sameAlbum) 1.3f else 2.0f

    /** Starts (or retargets) a change. [outgoing] is the art of the record that is leaving. */
    fun start(newStyle: String, outgoing: ImageBitmap?, sameAlbumNow: Boolean, reduceMotion: Boolean) {
        val chosen = if (reduceMotion) ChangeStyle.DISSOLVE else newStyle
        if (active && !sameAlbum) {
            // A skip while a record is still moving: never start over, shorten gracefully.
            when (style) {
                ChangeStyle.BUTLER, ChangeStyle.SLEEVE -> {
                    if (t >= 0.5f) {
                        // The arriving record is now an intermediate one: send it back the way it came.
                        t = 1f - t
                        outArt = outgoing
                    }
                    rushRate = ((0.5f - t) / 0.35f).coerceAtLeast(0.01f)
                }
                else -> {
                    if (t > 0.3f) {
                        t = 0.3f
                        outArt = outgoing
                    }
                    rushRate = 0f
                }
            }
            return
        }
        style = chosen
        sameAlbum = sameAlbumNow
        outArt = outgoing
        rushRate = 0f
        t = 0f
    }

    fun advance(dt: Float) {
        if (t >= 1f) return
        val normal = 1f / duration
        val rate = if (rushRate > 0f && t < 0.5f) max(normal, rushRate) else normal
        val next = t + dt * rate
        if (rushRate > 0f && next >= 0.5f) rushRate = 0f
        t = min(1f, next)
        computePose()
    }

    fun computePose() {
        val p = pose
        p.reset()
        if (t >= 1f) return
        if (sameAlbum) {
            // The record stays; the arm lifts, moves in to the next track's band and lowers.
            p.armLift = if (t < 0.55f) 1f else 0f
            return
        }
        when (style) {
            ChangeStyle.BUTLER -> butler(p)
            ChangeStyle.SLEEVE -> sleeve(p)
            ChangeStyle.CHANGER -> changer(p)
            else -> dissolve(p)
        }
    }

    /** Outward half of the butler's path; the inward half is its mirror, so a reversal is seamless. */
    private fun butlerOut(u: Float, p: ChangePose) {
        p.lift = ease(seg(u, 0.20f, 0.36f))
        p.shadowSoft = p.lift
        p.travel = easeInOutCubic(seg(u, 0.36f, 0.88f))
        p.hidden = ease(seg(u, 0.88f, 1f))
    }

    private fun butler(p: ChangePose) {
        p.armRest = t < 0.90f
        p.platterStop = t < 0.88f
        if (t < 0.5f) {
            p.showOld = true
            butlerOut(t / 0.5f, p)
        } else {
            val u = (t - 0.5f) / 0.5f
            p.showOld = false
            butlerOut(1f - u, p)
            // The soft settle on the spindle: a tiny squash as the record meets the mat.
            val k = seg(u, 0.80f, 0.94f)
            if (k > 0f && k < 1f) p.squash = 1f - 0.018f * sin(PI.toFloat() * k)
        }
    }

    private fun sleeveOut(u: Float, p: ChangePose) {
        p.lift = 0.25f * ease(seg(u, 0.18f, 0.32f))
        p.shadowSoft = p.lift
        val k = seg(u, 0.30f, 1f)
        p.travel = k * k * (1.6f - 0.6f * k)
    }

    private fun sleeve(p: ChangePose) {
        p.armRest = t < 0.90f
        p.platterStop = t < 0.88f
        if (t < 0.5f) {
            p.showOld = true
            sleeveOut(t / 0.5f, p)
        } else {
            val u = (t - 0.5f) / 0.5f
            p.showOld = false
            sleeveOut(1f - u, p)
            // The next sleeve on the shelf lifts slightly while its record slides out.
            p.sleeveLift = sin(PI.toFloat() * seg(u, 0f, 0.6f))
            val k = seg(u, 0.84f, 0.96f)
            if (k > 0f && k < 1f) p.squash = 1f - 0.012f * sin(PI.toFloat() * k)
        }
    }

    private fun changer(p: ChangePose) {
        p.armRest = t < 0.86f
        p.showOld = false
        // A soft shadow first, then the record itself, hovering above the spindle.
        p.shadowAlpha = ease(seg(t, 0.14f, 0.30f))
        p.alpha = ease(seg(t, 0.22f, 0.36f))
        val fall = easeInOutCubic(seg(t, 0.36f, 0.78f))
        var hover = 1f - fall
        val b = seg(t, 0.78f, 0.92f)
        if (b > 0f && b < 1f) hover += 0.06f * sin(PI.toFloat() * b) * exp(-2f * b)
        p.lift = hover
        p.shadowSoft = hover
        p.underAlpha = 1f - ease(seg(t, 0.46f, 0.84f))
        val k = seg(t, 0.76f, 0.86f)
        if (k > 0f && k < 1f) p.squash = 1f - 0.015f * sin(PI.toFloat() * k)
    }

    private fun dissolve(p: ChangePose) {
        p.armLift = if (t > 0.04f && t < 0.80f) 0.5f else 0f
        // About 700 ms of the 2 s: the label art and the groove sheen cross-fade while the platter turns.
        val k = seg(t, 0.30f, 0.65f)
        p.crossfade = 1f - ease(k)
        p.sheen = 1f - 0.55f * sin(PI.toFloat() * k)
    }
}

/**
 * The simpler cover-screen version of the change: a slide or cross-fade consistent with the chosen style.
 * [offset] is in units of the screen's slide distance (negative = up), [fade] is the old art's overlay alpha.
 */
internal class SwapPose(var offset: Float = 0f, var zoom: Float = 1f, var old: Boolean = false, var fade: Float = 0f) {
    fun update(change: RecordChange) {
        offset = 0f
        zoom = 1f
        old = false
        fade = 0f
        val t = change.t
        if (t >= 1f || change.sameAlbum) return
        when (change.style) {
            ChangeStyle.BUTLER, ChangeStyle.SLEEVE -> {
                val dir = if (change.style == ChangeStyle.BUTLER) -1f else 1f
                if (t < 0.5f) {
                    old = true
                    val e = easeInOutCubic(seg(t, 0.15f, 0.5f))
                    offset = dir * e
                    zoom = 1f - 0.3f * e
                } else {
                    val e = easeInOutCubic(seg(t, 0.5f, 0.88f))
                    offset = dir * (1f - e)
                    zoom = 0.7f + 0.3f * e
                }
            }
            ChangeStyle.CHANGER -> {
                val e = easeInOutCubic(seg(t, 0.25f, 0.8f))
                zoom = 1.06f - 0.06f * e
                fade = 1f - e
            }
            else -> fade = 1f - ease(seg(t, 0.30f, 0.65f))
        }
    }
}

/** A small live preview of a record-change style for the rear panel: platter, record box and record. */
@Composable
fun RecordChangePreview(style: String, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val change = remember(style) { RecordChange() }
    LaunchedEffect(style) {
        var last = 0L
        var idle = 0f
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now
                if (change.active) {
                    change.advance(dt)
                } else {
                    idle += dt
                    if (idle > 0.8f) {
                        idle = 0f
                        change.start(style, null, sameAlbumNow = false, reduceMotion = false)
                    }
                }
            }
        }
    }
    val accent = skin.accent
    val bright = skin.accentBright
    Canvas(modifier) {
        val tick = change.t
        val p = change.pose
        if (tick >= 1f) p.reset()
        val w = size.width
        val h = size.height
        val c = Offset(w * 0.34f, h * 0.52f)
        val r = min(w * 0.24f, h * 0.40f)
        val box = Offset(w * 0.84f, h * 0.58f)
        val boxW = w * 0.24f
        val lidY = box.y - h * 0.12f
        drawRoundRect(Color.Black.copy(alpha = 0.35f), Offset(c.x - r * 1.15f, c.y - r * 1.15f), Size(r * 2.3f, r * 2.3f), androidx.compose.ui.geometry.CornerRadius(r * 0.2f))
        drawCircle(Color.White.copy(alpha = 0.06f), r * 1.02f, c)
        // Record box: back edge, then (after the record) the lid edge in front.
        drawRect(accent.copy(alpha = 0.25f), Offset(box.x - boxW / 2f, lidY), Size(boxW, h * 0.30f))
        val sleeveMode = style == ChangeStyle.SLEEVE
        val target = if (sleeveMode) Offset(w * 0.5f, h * 1.25f) else Offset(box.x, lidY - r * 0.28f)
        val scale = if (sleeveMode) 0.6f else 0.42f
        val e = p.travel
        val arc = if (sleeveMode) 0f else -h * 0.35f * sin(PI.toFloat() * e)
        var center = Offset(c.x + (target.x - c.x) * e, c.y + (target.y - c.y) * e + arc - p.lift * r * 0.18f)
        val sc = 1f + (scale - 1f) * e
        center = Offset(center.x, center.y + p.hidden * r * sc * 1.6f)
        val drawOne = { at: Offset, k: Float, a: Float, label: Color ->
            withTransform({ scale(k, k * p.squash, at) }) {
                drawCircle(Color(0xFF0D0D10).copy(alpha = a), r, at)
                for (i in 1..4) drawCircle(Color.White.copy(alpha = 0.05f * a), r * (0.45f + 0.12f * i), at, style = Stroke(1f))
                drawCircle(label.copy(alpha = a), r * 0.32f, at)
            }
        }
        val oldLabel = accent.shade(0.6f)
        val newLabel = Color(0xFF8C2F3F)
        if (p.underAlpha > 0f) drawOne(c, 1f, p.underAlpha, oldLabel)
        drawCircle(Color.Black.copy(alpha = 0.35f * p.shadowAlpha * (1f - 0.5f * p.shadowSoft)), r * (1f + 0.15f * p.shadowSoft) * sc, Offset(center.x, center.y + p.lift * r * 0.18f + r * 0.06f))
        val label = if (p.showOld) oldLabel else newLabel
        val clipBottom = if (!sleeveMode && e > 0.6f) lidY else h * 2f
        clipRect(0f, -h, w, clipBottom) {
            drawOne(center, sc * (1f + 0.04f * p.lift), p.alpha, label)
            if (p.crossfade > 0f) drawCircle(oldLabel.copy(alpha = p.crossfade), r * 0.32f, center)
        }
        drawLine(bright.copy(alpha = 0.6f), Offset(box.x - boxW / 2f, lidY), Offset(box.x + boxW / 2f, lidY), 1.5f)
    }
}
