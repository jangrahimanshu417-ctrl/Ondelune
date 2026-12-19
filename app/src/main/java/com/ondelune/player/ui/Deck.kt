package com.ondelune.player.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.skin.UnfoldedSpec
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class DeckEvent { LIFT, DROP, LAMP }

val LAMP_WARMTHS = listOf(Color(0xFFFFB35C), Color(0xFFFF9E4A), Color(0xFFA9C4FF))

/**
 * Animated deck state. Values are written by [DeckDriver] once per frame and read only inside
 * draw blocks, so frames redraw without recomposing the tree.
 */
class DeckMotion {
    /**
     * v1.0.5: true while the room is hidden under a still picture of itself (browse, settings, the wall): the deck's
     * physics pause, so nothing under the blur invalidates and re-blurs the room on every frame (the frame report's
     * "no touch" stalls on the wall and the crate). Set by Modifier.roomFreeze.
     */
    var roomStill by mutableStateOf(false)
    var rotation by mutableFloatStateOf(0f)
    var velocity = 0f
    var armPos by mutableFloatStateOf(-1f)
    var armLift by mutableFloatStateOf(0f)
    var liftVel = 0f
    var progress by mutableFloatStateOf(0f)
    var positionMs by mutableLongStateOf(0L)
    var scrubbing = false
    var scrubOffsetMs = 0L
    /** Tilt-reactive light (v0.7), -1..1 for ±25° away from how the phone is being held; see [TiltSensor]. */
    var tiltX by mutableFloatStateOf(0f)
    var tiltY by mutableFloatStateOf(0f)

    /** True while something covers the whole room (settings, crate, EQ…): the tilt sensor is released. */
    var roomHidden by mutableStateOf(false)
    var time by mutableFloatStateOf(0f)
    /** The track change, a quiet dissolve; see [RecordChange]. */
    val change = RecordChange()

    /** Set by a track change: the arm glides to its new groove at the slight lift instead of hopping. */
    var calmTravel = false

    /** Where the current track starts within its album, and the album's length, for the arm's band. */
    var albumStartMs = 0L
    var albumTotalMs = 0L
    /** The lamp's night, linear 0..1: the day plate cross-fades to the night plate ("Suite"). */
    var night by mutableFloatStateOf(0f)
    var nightTarget = 0f
    /** v1.0.9: a Signature room's staged evening, in seconds (0: the ordinary 1.2 s in, 0.9 s out). */
    var eveningSeconds = 0f

    /** The lamp's second step, linear 0..1: "Candlelit" deepens the Suite further. */
    var candle by mutableFloatStateOf(0f)
    var candleTarget = 0f

    /** The easter egg's camera, linear 0..1: the deck zooms onto the record's run-out. */
    var eggZoomRaw by mutableFloatStateOf(0f)

    /** "Remove animations" is on: the lamp's steps cut instead of fading, and the egg does not zoom. */
    var reduceMotion = false

    /** The Suite night, eased in and out (0 = lights on, 1 = night plate); about 1200 ms in, 900 ms out. */
    val dim: Float get() = easeInOut(night)

    /** The Candlelit deepening, eased (about 1500 ms in). */
    val deep: Float get() = easeInOut(candle)

    /** The egg camera, eased (about 1.6 s in, 1.2 s out). */
    val eggZoom: Float get() = easeInOut(eggZoomRaw)

    /** How much the lower panel is darkened: 0.45 at Suite (55% brightness), 0.58 at Candlelit (42%). */
    val panelDim: Float get() = 0.13f * deep // v1.0.8: Suite no longer fades the panel text (LowerPanel grades the art)
    var lampOn by mutableFloatStateOf(1f)
    var lampTarget = 1f
    var sleepDim by mutableFloatStateOf(1f)
    var warmth by mutableStateOf(LAMP_WARMTHS[0])
    var egg by mutableFloatStateOf(-1f)
    var eggAlpha by mutableFloatStateOf(0f)
    var eggActive = false
    var restForced = false
    var onEvent: ((DeckEvent) -> Unit)? = null

    // ---------- v0.9 B: needle drop and record wear ----------

    /** The playing track's length (written by [DeckDriver]). */
    var durationMs = 0L

    /** The listener holds the tonearm ([NeedleDrop]): the arm follows [needlePos] at the cue height. */
    var needleActive = false

    /** Where the held arm points: 0..1 from the outer groove (0:00) to the inner one (the end); below 0 towards rest. */
    var needlePos by mutableFloatStateOf(0f)

    /** The held arm has been taken off the record: releasing it there cancels. */
    var needleOff by mutableStateOf(false)

    /** "2:41 / 4:58", written by the gesture only when the shown second changes. */
    var needleLabel by mutableStateOf("")

    /** The brass plate and the warm groove arc, 0..1. */
    var needleVis by mutableFloatStateOf(0f)

    /** The camera's glide toward the record, 0..1 (a critically damped spring; see [NEEDLE_ZOOM_EXTRA]). */
    var needleZoom by mutableFloatStateOf(0f)
    var needleZoomVel = 0f
    var needleZoomTarget = 0f

    /** [time] at which the camera glides back out after a drop (-1: not scheduled). */
    var needleOutAt = -1f

    /** Until this [time] the dropped needle stays down even before the player reports playing. */
    var needleDropUntil = -1f

    /** After a drop the arm follows this track's own length (not the album's) until the next track. */
    var needleHold = false

    /** Seeks the player to a dropped needle's moment (set by ListeningExtras). */
    var onNeedleSeek: ((Long) -> Unit)? = null

    /** The playing record's wear, 0..3 (10, 25 and 50 plays); see RecordWear.kt. */
    var wear by mutableIntStateOf(0)

    // ---------- end v0.9 B ----------

    /** Starts the quiet dissolve on a track change; the music has already moved on and never waits. */
    fun startChange(outgoing: ImageBitmap?) {
        change.start(outgoing)
        calmTravel = true
        needleHold = false // v0.9 B
    }
}

private const val PLAY_SPEED = 200f // degrees per second: 33 1/3 rpm
private const val CALM_LIFT = 0.3f
private const val NEEDLE_LIFT = 0.72f // v0.9 B

/**
 * v0.9 B: the needle drop's camera and plate. The camera is a critically damped spring (about 380 ms in, 450 ms
 * out, never overshooting); Remove animations keeps it still. The plate and the groove arc fade in 150 ms, out 300 ms.
 */
private fun stepNeedle(motion: DeckMotion, dt: Float) {
    if (motion.needleOutAt >= 0f && motion.time >= motion.needleOutAt) {
        motion.needleZoomTarget = 0f
        motion.needleOutAt = -1f
    }
    val target = if (motion.reduceMotion) 0f else motion.needleZoomTarget
    val x0 = motion.needleZoom
    val v0 = motion.needleZoomVel
    if (abs(x0 - target) < 0.0005f && abs(v0) < 0.002f) {
        if (x0 != target) motion.needleZoom = target
        motion.needleZoomVel = 0f
    } else if (dt > 0f) {
        // The exact step of a critically damped spring: no overshoot and stable at any frame rate.
        val w = if (target > x0) 15.5f else 12.5f
        val d = x0 - target
        val c = v0 + w * d
        val e = exp(-w * dt)
        motion.needleZoom = target + (d + c * dt) * e
        motion.needleZoomVel = (c - w * (d + c * dt)) * e
    }
    val visTarget = if (motion.needleActive) 1f else 0f
    val vis = motion.needleVis
    if (vis != visTarget) motion.needleVis = ramp(vis, visTarget, dt, 0.15f, 0.3f)
}

/** Runs the physics: platter inertia, cue lever, tonearm travel, lamp and the track-change timeline. */
@Composable
fun DeckDriver(
    motion: DeckMotion,
    isPlaying: Boolean,
    hasMedia: Boolean,
    ended: Boolean,
    durationMs: Long,
    positionProvider: () -> Long,
) {
    val playing by rememberUpdatedState(isPlaying)
    val media by rememberUpdatedState(hasMedia)
    val finished by rememberUpdatedState(ended)
    val duration by rememberUpdatedState(durationMs)
    val position by rememberUpdatedState(positionProvider)
    LaunchedEffect(motion) {
        var last = 0L
        var wasLifted = false
        while (true) {
            if (motion.roomStill) {
                // v1.0.5: the room is a still picture: wait (no frames) until it shows again.
                androidx.compose.runtime.snapshotFlow { motion.roomStill }.first { !it }
                last = 0L
                continue
            }
            withFrameNanos { now ->
                // v2.2.0 final2: a gap over 250 ms means frames were paused (app/screen off): restart at 0, no 50 ms lurch on resume
                val dt = if (last == 0L || now - last > 250_000_000L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now
                motion.time += dt

                val pos = position()
                motion.positionMs = pos
                val dur = duration
                motion.durationMs = dur // v0.9 B
                motion.progress = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f

                // Track-change timeline (it never touches playback); the platter keeps turning through it.
                val change = motion.change
                change.advance(dt)
                val changeLift = change.armLift

                // Platter
                if (!motion.scrubbing) {
                    val target = when {
                        playing -> PLAY_SPEED
                        motion.eggActive -> 26f
                        else -> 0f
                    }
                    val rate = if (target > motion.velocity) 4.5f else 1.6f
                    motion.velocity += (target - motion.velocity) * (1f - exp(-dt * rate))
                    if (abs(motion.velocity) < 0.4f && target == 0f) motion.velocity = 0f
                    motion.rotation = (motion.rotation + motion.velocity * dt) % 360f
                }

                // Tonearm: across the whole album, so the next track on the same record is further in.
                val wantRest = !media || finished || motion.restForced
                if (wantRest) motion.needleHold = false // v0.9 B
                val albumTotal = motion.albumTotalMs
                val needle = motion.needleActive // v0.9 B
                val dropping = !needle && motion.time < motion.needleDropUntil // v0.9 B
                val live = if (motion.needleHold && dur > 0) {
                    // v0.9 B: after a needle drop the arm stays where it was dropped (this track's own span).
                    ((pos + motion.scrubOffsetMs).toFloat() / dur).coerceIn(0f, 1f)
                } else if (albumTotal > 0L && dur > 0) {
                    ((motion.albumStartMs + pos + motion.scrubOffsetMs).toFloat() / albumTotal).coerceIn(0f, 1f)
                } else if (dur > 0) {
                    ((pos + motion.scrubOffsetMs).toFloat() / dur).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val target = when {
                    needle -> motion.needlePos.coerceIn(-1f, 1f) // v0.9 B
                    wantRest -> -1f
                    playing || dropping -> live
                    else -> motion.armPos
                }
                val gap = abs(target - motion.armPos)
                val travel = gap > 0.015f
                val atRest = motion.armPos < -0.9f && target < -0.9f
                // After a track change the arm only lifts slightly and glides to the new groove (no hop).
                if (motion.calmTravel && (needle || wantRest || motion.scrubbing || (!travel && !change.active))) motion.calmTravel = false
                val calm = motion.calmTravel
                val liftTarget = when {
                    needle -> NEEDLE_LIFT // v0.9 B: held at the cue height
                    dropping && !travel -> 0f // v0.9 B: the dropped needle lowers at once
                    calm && travel -> CALM_LIFT
                    travel -> 1f
                    changeLift > 0f && !wantRest -> changeLift
                    atRest || wantRest -> 0f
                    playing -> 0f
                    else -> 1f
                }
                val k = if (liftTarget > motion.armLift) 110f else 13f
                val c = if (liftTarget > motion.armLift) 21f else 9.5f
                motion.liftVel += (k * (liftTarget - motion.armLift) - c * motion.liftVel) * dt
                motion.armLift = (motion.armLift + motion.liftVel * dt).coerceIn(0f, 1.08f)
                if (needle) {
                    // v0.9 B: the held arm follows the finger closely.
                    motion.armPos += (target - motion.armPos) * (1f - exp(-dt * 26f))
                } else if (!travel) {
                    motion.armPos += (target - motion.armPos) * (1f - exp(-dt * 10f))
                } else if (calm && motion.armLift > CALM_LIFT * 0.6f) {
                    val step = (target - motion.armPos) * (1f - exp(-dt * 5.5f))
                    val maxStep = 1.8f * dt
                    motion.armPos += step.coerceIn(-maxStep, maxStep)
                } else if (motion.armLift > 0.75f) {
                    val step = (target - motion.armPos) * (1f - exp(-dt * 3.4f))
                    val maxStep = 1.6f * dt
                    motion.armPos += step.coerceIn(-maxStep, maxStep)
                }
                if (!wasLifted && motion.armLift > 0.5f) {
                    wasLifted = true
                    motion.onEvent?.invoke(DeckEvent.LIFT)
                } else if (wasLifted && motion.armLift < 0.05f && liftTarget == 0f) {
                    wasLifted = false
                    if (!wantRest) motion.onEvent?.invoke(DeckEvent.DROP)
                }

                // The lamp's night: Suite (night plate) and Candlelit (deeper); the egg asks for both.
                val egging = motion.eggActive
                if (motion.reduceMotion) {
                    if (motion.night != motion.nightTarget) motion.night = motion.nightTarget
                    if (motion.candle != motion.candleTarget) motion.candle = motion.candleTarget
                    if (motion.eggZoomRaw != 0f) motion.eggZoomRaw = 0f
                } else {
                    val ev = motion.eveningSeconds
                    motion.night = if (ev > 0f) {
                        ramp(motion.night, motion.nightTarget, dt, ev, ev * 0.75f)
                    } else {
                        ramp(motion.night, motion.nightTarget, dt, 1.2f, 0.9f)
                    }
                    val candleOut = if (motion.nightTarget > 0.5f) 1.2f else 0.9f
                    motion.candle = ramp(motion.candle, motion.candleTarget, dt, if (egging) 1.2f else 1.5f, candleOut)
                    motion.eggZoomRaw = ramp(motion.eggZoomRaw, if (egging) 1f else 0f, dt, 1.6f, 1.2f)
                }
                val lampRate = if (motion.lampTarget < motion.lampOn) 14f else 3f
                motion.lampOn += (motion.lampTarget - motion.lampOn) * (1f - exp(-dt * lampRate))
                motion.eggAlpha += ((if (egging) 1f else 0f) - motion.eggAlpha) * (1f - exp(-dt * 1.6f))
                if (egging) {
                    motion.egg += dt
                } else if (motion.eggAlpha < 0.01f && motion.eggZoomRaw <= 0f) {
                    motion.egg = -1f
                }

                stepNeedle(motion, dt) // v0.9 B

                val sleep = AudioBus.sleep.value
                motion.sleepDim = if (sleep == null || sleep.endOfAlbum || sleep.totalMs <= 0L) {
                    if (sleep != null) 0.75f else 1f
                } else {
                    val left = (sleep.endElapsed - SystemClock.elapsedRealtime()).toFloat() / sleep.totalMs
                    0.3f + 0.7f * left.coerceIn(0f, 1f)
                }
            }
        }
    }
}

/** Smooth ease-in-out of a linear 0..1 ramp. */
fun easeInOut(v: Float): Float {
    val x = v.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** Moves [v] linearly toward [target]: a full 0..1 rise takes [upSeconds], a full fall [downSeconds]. */
private fun ramp(v: Float, target: Float, dt: Float, upSeconds: Float, downSeconds: Float): Float = when {
    target > v -> min(target, v + dt / upSeconds)
    target < v -> max(target, v - dt / downSeconds)
    else -> v
}

/** The lamp's slow breathing, 0..1. It never follows the music. */
fun DeckMotion.breath(): Float = 0.5f + 0.5f * sin(time * 0.9f)

// ---------------------------------------------------------------- Geometry

/** Crop-to-fill transform from plate fractions to screen pixels, with a focal point that keeps the deck. */
class PlateFit(val imgW: Float, val imgH: Float, val scale: Float, val ox: Float, val oy: Float) {
    val dstW: Float get() = imgW * scale
    val dstH: Float get() = imgH * scale
    fun x(f: Float): Float = ox + f * dstW
    fun y(f: Float): Float = oy + f * dstH
    fun pt(fx: Float, fy: Float): Offset = Offset(x(fx), y(fy))

    companion object {
        fun fill(boxW: Float, boxH: Float, imgW: Float, imgH: Float, focusX: Float, focusY: Float, keepX0: Float, keepX1: Float): PlateFit {
            val s = max(boxW / imgW, boxH / imgH)
            val dw = imgW * s
            val dh = imgH * s
            var ox = boxW / 2f - focusX * dw
            if (ox + keepX0 * dw < 0f) ox = -keepX0 * dw
            if (ox + keepX1 * dw > boxW) ox = boxW - keepX1 * dw
            // min(..., 0f) keeps the range valid when float rounding makes dw a hair smaller than boxW.
            ox = ox.coerceIn(min(boxW - dw, 0f), 0f)
            var oy = boxH / 2f - focusY * dh
            oy = oy.coerceIn(min(boxH - dh, 0f), 0f)
            return PlateFit(imgW, imgH, s, ox, oy)
        }

        /**
         * The unfolded deck: the plate's width fills the box and its top part fills the box height,
         * cropping below. When the window is so wide that the plate would be cut above [needY]
         * (the front of the deck), it scales down to keep [needY] and centres horizontally.
         */
        fun top(boxW: Float, boxH: Float, imgW: Float, imgH: Float, focusX: Float, keepX0: Float, keepX1: Float, needY: Float): PlateFit {
            var s = max(boxW / imgW, boxH / imgH)
            val need = needY.coerceIn(0.3f, 1f)
            if (imgH * s * need > boxH) s = boxH / (imgH * need)
            val dw = imgW * s
            var ox: Float
            if (dw >= boxW) {
                ox = boxW / 2f - focusX * dw
                if (ox + keepX0 * dw < 0f) ox = -keepX0 * dw
                if (ox + keepX1 * dw > boxW) ox = boxW - keepX1 * dw
                ox = ox.coerceIn(min(boxW - dw, 0f), 0f)
            } else {
                ox = (boxW - dw) / 2f
            }
            return PlateFit(imgW, imgH, s, ox, 0f)
        }
    }
}

/**
 * Solves tonearm angles in a plane where the stylus must land on given radii.
 * Angles are radians in the plane; positive y points toward the viewer (down the screen).
 */
class ArmSolver(
    val px: Float,
    val py: Float,
    recordR: Float,
    preferBack: Boolean,
    trim: Float = 0f, // 2.0.3: a shorter arm (record radii); it must still reach the last groove
) {
    val d = hypot(px, py)
    val length = if (trim > 0f) max(d - trim, d - recordR * 0.38f) else d * 0.97f
    private val phi = atan2(py, px)
    private val sign: Float
    val rest: Float
    val outer: Float
    val inner: Float

    init {
        val outerR = recordR * 0.95f
        val a = angleFor(outerR, 1f)
        val b = angleFor(outerR, -1f)
        val ya = py + length * sin(a)
        val yb = py + length * sin(b)
        sign = if (preferBack) (if (ya < yb) 1f else -1f) else (if (ya > yb) 1f else -1f)
        outer = angleFor(outerR, sign)
        inner = angleFor(recordR * 0.40f, sign)
        rest = angleFor(min(recordR * 1.14f, d + length - 0.01f), sign)
    }

    private fun angleFor(r: Float, s: Float): Float {
        val c = ((r * r - d * d - length * length) / (2f * length * d)).coerceIn(-1f, 1f)
        return phi + s * acos(c)
    }

    /** -1 = rest, 0 = outer groove, 1 = inner groove. */
    fun angleAt(pos: Float): Float =
        if (pos < 0f) outer + (rest - outer) * (-pos).coerceAtMost(1f) else outer + (inner - outer) * pos.coerceAtMost(1f)

    fun stylus(angle: Float): Offset = Offset(px + length * cos(angle), py + length * sin(angle))
}

/** Screen geometry of the deck drawn on the unfolded plate. */
class RoomGeo(val spec: UnfoldedSpec, val fit: PlateFit) {
    val center: Offset = fit.pt(spec.platter.cx, spec.platter.cy)
    val platRx: Float = spec.platter.rx * fit.dstW
    val platRy: Float = spec.platter.ry * fit.dstH
    val recRx: Float = platRx * 0.96f
    val recRy: Float = platRy * 0.96f
    val armH: Float = (spec.armBase.y - spec.armTop.y).coerceAtLeast(0f) * fit.dstH
    val arm = ArmSolver(
        (spec.armBase.x - spec.platter.cx) / spec.platter.rx,
        (spec.armBase.y - spec.platter.cy) / spec.platter.ry,
        0.96f,
        preferBack = !spec.armFront, // 2.0.3: low views play across the near half, where the grooves are visible
        trim = spec.armTrim,
    )
    val lamp: Offset? = spec.lamp?.let { fit.pt(it.x, it.y) }
    val lampR: Float = (spec.lamp?.r ?: 0.08f) * fit.dstW
    val plinthFrontY: Float = fit.y(spec.plinthFrontY)
    val tabletopY: Float = fit.y(spec.tabletopTopY)

    /** True when the skin measured its own record box; otherwise a small one is drawn at the tabletop's right. */
    val hasRecordBox: Boolean = spec.recordBox != null

    /** The record box tap target in screen pixels. */
    val recordBox: Rect = spec.recordBox?.let { Rect(fit.x(it.x), fit.y(it.y), fit.x(it.x + it.w), fit.y(it.y + it.h)) } ?: run {
        val right = max(spec.armBase.x + 0.05f, spec.platter.cx + spec.platter.rx + 0.03f)
        val w = 0.12f
        val x0 = right.coerceIn(0.70f, 0.97f - w)
        val bottom = (spec.tabletopTopY + 0.045f).coerceAtMost(0.95f)
        val h = 0.085f
        Rect(fit.x(x0), fit.y(bottom - h), fit.x(x0 + w), fit.y(bottom))
    }

    fun project(x: Float, y: Float, h: Float): Offset = Offset(center.x + x * platRx, center.y + y * platRy - h)

    /**
     * 2.0.3: the longest the arm ever looks on screen (pivot top to stylus, from the rest to the last groove). A
     * photographed arm is sized to this, so as it turns toward the camera it foreshortens like a real one instead
     * of being stretched beyond its photograph.
     */
    val armReach: Float by lazy {
        val p0 = project(arm.px, arm.py, armH)
        var best = 1f
        for (k in 0..16) {
            val s = project(arm.stylus(arm.angleAt(-1f + k / 8f)).x, arm.stylus(arm.angleAt(-1f + k / 8f)).y, 0f)
            best = max(best, hypot(s.x - p0.x, s.y - p0.y))
        }
        best
    }

    /** Touch point to record-plane coordinates (unit = record radius). */
    fun toRecordPlane(p: Offset): Offset = Offset((p.x - center.x) / recRx, (p.y - center.y) / recRy)
}
