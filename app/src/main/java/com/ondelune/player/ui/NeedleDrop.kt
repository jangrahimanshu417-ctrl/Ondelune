package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * v0.9 B: the needle drop. Touch the tonearm and the deck's camera glides in toward the record (the deck box's
 * eggCamera layer, so only a graphicsLayer moves); drag the arm across the record to choose the moment (the outer
 * groove is 0:00, the inner one the end, mapped like the arm's own travel); a brass plate near the needle shows
 * "2:41 / 4:58" and a warm arc lights the groove under it, with a haptic tick every 10 s. Release: the needle
 * lowers (the deck's own lift and drop sounds), the player seeks there (and plays, as a needle lowered on a
 * turning record does), and the camera glides back out. Drag the arm off the record and release to cancel.
 */

/** How much closer the camera comes: 1 + this at the end of the glide (about 1.5×). */
const val NEEDLE_ZOOM_EXTRA = 0.5f

/** Share of the way the platter's centre moves toward the middle of the deck while the camera is in. */
const val NEEDLE_CENTRE_PULL = 0.25f

/** The headshell's height above the platter, as drawRoomArm draws it. */
private fun headHeight(geo: RoomGeo, lift: Float): Float = geo.armH * 0.24f + lift * geo.armH * 0.24f

/** Where the headshell is on screen for an arm at [pos] lifted by [lift] (the same maths as drawRoomArm). */
internal fun armHeadAt(geo: RoomGeo, pos: Float, lift: Float): Offset {
    val solver = geo.arm
    val a = solver.angleAt(pos)
    val sx = solver.px + solver.length * cos(a)
    val sy = solver.py + solver.length * sin(a)
    return geo.project(sx, sy, headHeight(geo, lift))
}

/** True when [p] touches the drawn arm: within [headTol] of the headshell or [tubeTol] of the tube. */
internal fun armTouched(geo: RoomGeo, pos: Float, lift: Float, p: Offset, headTol: Float, tubeTol: Float): Boolean {
    val head = armHeadAt(geo, pos, lift)
    if (hypot(p.x - head.x, p.y - head.y) <= headTol) return true
    val pivot = geo.project(geo.arm.px, geo.arm.py, geo.armH)
    return segmentDistance(p, pivot, head) <= tubeTol
}

private fun segmentDistance(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val l2 = dx * dx + dy * dy
    if (l2 < 1e-3f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + dx * t), p.y - (a.y + dy * t))
}

private fun wrapPi(a: Float): Float {
    var x = a
    val twoPi = (2.0 * PI).toFloat()
    while (x > PI) x -= twoPi
    while (x < -PI) x += twoPi
    return x
}

/**
 * The arm position for a finger at [p]: the angle from the pivot to the finger (with the headshell's height
 * taken off), as a fraction of the outer-to-inner travel (0..1), or below 0 toward the rest post (as
 * [ArmSolver.angleAt] counts it). The second value is how far beyond the outer groove it is (> 0: off the record).
 */
private fun armPosFor(geo: RoomGeo, p: Offset, lift: Float, out: FloatArray) {
    val solver = geo.arm
    val qx = (p.x - geo.center.x) / geo.platRx.coerceAtLeast(1f)
    val qy = (p.y + headHeight(geo, lift) - geo.center.y) / geo.platRy.coerceAtLeast(1f)
    val a = atan2(qy - solver.py, qx - solver.px)
    val d = wrapPi(a - solver.outer)
    val span = wrapPi(solver.inner - solver.outer)
    val fwd = if (kotlin.math.abs(span) > 1e-4f) d / span else 0f
    if (fwd >= 0f) {
        out[0] = min(fwd, 1f)
        out[1] = 0f
    } else {
        val back = wrapPi(solver.rest - solver.outer)
        val x = if (kotlin.math.abs(back) > 1e-4f) (d / back).coerceIn(0f, 1f) else 0f
        out[0] = -x
        out[1] = -fwd
    }
}

/** True when the arm may be picked up now: a track with a length, no easter egg, and someone to seek. */
private fun needleAllowed(motion: DeckMotion): Boolean =
    motion.durationMs > 0L && motion.egg < 0f && !motion.eggActive && motion.onNeedleSeek != null && !motion.scrubbing

private fun labelFor(ms: Long, dur: Long): String = formatTime(ms) + " / " + formatTime(dur)

/**
 * The tonearm's gesture, added after the deck's own gestures so it sees a touch first: a touch that lands on the
 * arm is taken (the record's tap, scrub, flick and backspin never see it); any other touch passes untouched.
 */
internal fun Modifier.needleGestures(geo: State<RoomGeo>, motion: DeckMotion, view: View): Modifier = this.pointerInput(motion) {
    val pos = FloatArray(2)
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!needleAllowed(motion)) return@awaitEachGesture
        val g0 = geo.value
        if (!armTouched(g0, motion.armPos, motion.armLift, down.position, 30.dp.toPx(), 15.dp.toPx())) return@awaitEachGesture
        down.consume()
        val dur = motion.durationMs
        // 2.16.0: a track change during the hold (new length, or the record-change dissolve restarting) cancels the drop
        var lastChangeT = motion.change.t
        var trackChanged = false
        val slop = viewConfiguration.touchSlop
        var moved = false
        var finished = false
        var bucket = -1L
        var lastShownSec = -1L
        motion.needleOff = false
        motion.needlePos = motion.armPos.coerceIn(-1f, 1f)
        // v2.14.0: on an album the arm rests at the album's spot, but a drop seeks within THIS track: the drop is
        // measured from where the song is now, so a small nudge is a small seek (the arm itself stays under the finger).
        val shift = if (dur > 0L && motion.armPos >= 0f) (motion.positionMs.toFloat() / dur).coerceIn(0f, 1f) - motion.armPos else 0f
        var seekFrac = -1f
        motion.needleLabel = labelFor(motion.positionMs, dur)
        motion.needleActive = true
        motion.needleOutAt = -1f
        if (!motion.reduceMotion) motion.needleZoomTarget = 1f
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        try {
            while (true) {
                val event = awaitPointerEvent()
                val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                val changeT = motion.change.t
                if (changeT < lastChangeT || motion.durationMs != dur) trackChanged = true
                lastChangeT = changeT
                if (!ch.pressed) {
                    ch.consume()
                    finished = true
                    val seekPos = seekFrac
                    val commit = moved && !trackChanged && !motion.needleOff && motion.needlePos >= 0f && seekPos >= 0f
                    motion.needleActive = false
                    if (commit) {
                        val ms = (seekPos * dur).toLong().coerceIn(0L, (dur - 1500L).coerceAtLeast(0L))
                        motion.needleHold = true
                        motion.needleDropUntil = motion.time + 0.9f
                        motion.onNeedleSeek?.invoke(ms)
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        // The needle lowers first, then the camera glides back out (about 450 ms).
                        motion.needleOutAt = motion.time + 0.3f
                    } else {
                        motion.needleOutAt = motion.time
                    }
                    break
                }
                val delta = ch.position - ch.previousPosition
                if (delta.x != 0f || delta.y != 0f) {
                    ch.consume()
                    if (!moved && (ch.position - down.position).getDistance() > slop) moved = true
                    if (moved) {
                        armPosFor(geo.value, ch.position, motion.armLift, pos)
                        val off = pos[1] > 0.04f
                        if (off != motion.needleOff) {
                            motion.needleOff = off
                            if (off) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        motion.needlePos = pos[0]
                        seekFrac = if (pos[0] >= 0f) (pos[0] + shift).coerceIn(0f, 1f) else -1f
                        if (off || pos[0] < 0f) {
                            if (lastShownSec != -2L) {
                                lastShownSec = -2L
                                motion.needleLabel = "Release to cancel"
                            }
                        } else {
                            val ms = (seekFrac * dur).toLong()
                            val sec = ms / 1000L
                            if (sec != lastShownSec) {
                                lastShownSec = sec
                                motion.needleLabel = labelFor(ms, dur)
                            }
                            val b = ms / 10_000L
                            if (bucket >= 0L && b != bucket) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            bucket = b
                        }
                    }
                }
            }
        } finally {
            // Cancelled (the deck left the screen) or the pointer vanished: put the arm back, no seek.
            if (!finished) {
                motion.needleActive = false
                motion.needleOutAt = motion.time
            }
        }
    }
}

/** Brushes, strokes and the plate's text paint for one geometry; nothing here is built per frame. */
internal class NeedlePaints(density: Float, typeface: android.graphics.Typeface, private val warm: Color) {
    val plateH = 26f * density
    val pad = 11f * density
    val gap = 20f * density
    val corner = CornerRadius(4f * density)
    val brass: Brush = Brush.verticalGradient(
        0f to Color(0xFFF3D99A),
        0.45f to Color(0xFFD9B26A),
        1f to Color(0xFF9A7232),
        startY = 0f,
        endY = plateH,
    )
    val bevel = Stroke(max(1f, 0.8f * density))
    val arc = Stroke(max(1.2f, 1.8f * density), cap = StrokeCap.Round)
    val ring = Stroke(max(1f, 0.8f * density))
    val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = 13.5f * density
        letterSpacing = 0.06f
        textAlign = android.graphics.Paint.Align.CENTER
        color = Color(0xFF2A1C08).toArgb()
    }
    val margin = 8f * density

    /** The text's baseline inside the plate (measured once; getFontMetrics allocates). */
    val baseline: Float = run {
        val fm = text.fontMetrics
        plateH / 2f - (fm.ascent + fm.descent) / 2f
    }
    val warmColor: Color get() = warm
}

/**
 * The warm arc on the groove under the needle and the brass time plate above the headshell. The plate is drawn
 * at a constant size on screen whatever the camera's zoom, and kept inside the visible part of the deck.
 */
internal fun DrawScope.drawNeedleOverlay(geo: RoomGeo, motion: DeckMotion, paints: NeedlePaints) {
    val vis = motion.needleVis.coerceIn(0f, 1f)
    if (vis <= 0.01f) return
    val solver = geo.arm
    val pos = motion.needlePos
    val c = geo.center
    if (!motion.needleOff && pos >= 0f) {
        val st = solver.stylus(solver.angleAt(pos))
        val rr = hypot(st.x, st.y)
        val radius = rr * geo.platRx
        val theta = Math.toDegrees(atan2(st.y, st.x).toDouble()).toFloat()
        val sq = (geo.platRy / geo.platRx.coerceAtLeast(1f)).coerceIn(0.05f, 1f)
        val warm = paints.warmColor
        withTransform({ scale(1f, sq, c) }) {
            drawCircle(warm.copy(alpha = 0.10f * vis), radius, c, style = paints.ring)
            drawArc(
                warm.copy(alpha = 0.85f * vis), theta - 26f, 52f, false,
                Offset(c.x - radius, c.y - radius), Size(radius * 2f, radius * 2f), style = paints.arc,
            )
        }
    }
    // The plate: constant screen size under the camera's zoom, inside what the camera shows.
    val z = motion.needleZoom
    val s = 1f + NEEDLE_ZOOM_EXTRA * z
    val head = armHeadAt(geo, pos.coerceIn(-1f, 1f), motion.armLift)
    val label = motion.needleLabel
    val textW = paints.text.measureText(label)
    val w = (textW + paints.pad * 2f) / s
    val h = paints.plateH / s
    val tx = (size.width / 2f - c.x) * NEEDLE_CENTRE_PULL * z
    val ty = (size.height / 2f - c.y) * NEEDLE_CENTRE_PULL * z
    val visL = c.x + (0f - tx - c.x) / s
    val visR = c.x + (size.width - tx - c.x) / s
    val visT = c.y + (0f - ty - c.y) / s
    val visB = c.y + (size.height - ty - c.y) / s
    val m = paints.margin / s
    val x = (head.x - w / 2f).coerceIn(visL + m, max(visL + m, visR - m - w))
    val y = (head.y - paints.gap / s - h).coerceIn(visT + m, max(visT + m, visB - m - h))
    withTransform({
        translate(x, y)
        scale(1f / s, 1f / s, Offset.Zero)
    }) {
        val pw = w * s
        val ph = paints.plateH
        drawRoundRect(Color.Black.copy(alpha = 0.35f * vis), Offset(1.5f, 2.5f), Size(pw, ph), paints.corner)
        drawRoundRect(paints.brass, Offset.Zero, Size(pw, ph), paints.corner, alpha = vis)
        drawRoundRect(Color(0xFFFFF0C8).copy(alpha = 0.55f * vis), Offset.Zero, Size(pw, ph), paints.corner, style = paints.bevel)
        drawIntoCanvas { cv ->
            paints.text.alpha = (255f * vis).toInt().coerceIn(0, 255)
            cv.nativeCanvas.drawText(label, pw / 2f, paints.baseline, paints.text)
        }
    }
    // A hair-thin line from the plate to the needle.
    drawLine(
        Color(0xFFD9B26A).copy(alpha = 0.6f * vis),
        Offset(min(max(head.x, x), x + w), y + h),
        head,
        max(1f, 0.8f * density) / s,
    )
}
