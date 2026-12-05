package com.ondelune.player.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.skin.UnfoldedSpec
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

enum class DeckEvent { LIFT, DROP, SWAP, LAMP }

val LAMP_WARMTHS = listOf(Color(0xFFFFB35C), Color(0xFFFF9E4A), Color(0xFFA9C4FF))

/**
 * Animated deck state. Values are written by [DeckDriver] once per frame and read only inside
 * draw blocks, so frames redraw without recomposing the tree.
 */
class DeckMotion {
    var rotation by mutableFloatStateOf(0f)
    var velocity = 0f
    var armPos by mutableFloatStateOf(-1f)
    var armLift by mutableFloatStateOf(0f)
    var liftVel = 0f
    var progress by mutableFloatStateOf(0f)
    var positionMs by mutableLongStateOf(0L)
    var scrubbing = false
    var scrubOffsetMs = 0L
    var level by mutableFloatStateOf(0f)
    var vuLeft by mutableFloatStateOf(0f)
    var vuRight by mutableFloatStateOf(0f)
    var tiltX by mutableFloatStateOf(0f)
    var tiltY by mutableFloatStateOf(0f)
    var time by mutableFloatStateOf(0f)
    var swapT by mutableFloatStateOf(1f)
    var swapOutArt: ImageBitmap? = null
    var lights by mutableFloatStateOf(0f)
    var lightsTarget = 0f
    var lampOn by mutableFloatStateOf(1f)
    var lampTarget = 1f
    var sleepDim by mutableFloatStateOf(1f)
    var warmth by mutableStateOf(LAMP_WARMTHS[0])
    var egg by mutableFloatStateOf(-1f)
    var eggAlpha by mutableFloatStateOf(0f)
    var eggActive = false
    var restForced = false
    var onEvent: ((DeckEvent) -> Unit)? = null

    /** Starts the record-swap animation on a track change. */
    fun startSwap(outgoing: ImageBitmap?) {
        swapOutArt = outgoing
        swapT = 0f
    }
}

private const val PLAY_SPEED = 200f // degrees per second: 33 1/3 rpm

/** Runs the physics: platter inertia, cue lever, tonearm travel, lamp, meters and the swap timeline. */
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
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now
                motion.time += dt

                val pos = position()
                motion.positionMs = pos
                val dur = duration
                motion.progress = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f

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

                // Swap timeline
                if (motion.swapT < 1f) motion.swapT = min(1f, motion.swapT + dt / 1.6f)
                val swapping = motion.swapT < 0.62f

                // Tonearm
                val wantRest = !media || finished || motion.restForced || swapping
                val live = if (dur > 0) ((pos + motion.scrubOffsetMs).toFloat() / dur).coerceIn(0f, 1f) else 0f
                val target = when {
                    wantRest -> -1f
                    playing -> live
                    else -> motion.armPos
                }
                val gap = abs(target - motion.armPos)
                val travel = gap > 0.015f
                val atRest = motion.armPos < -0.9f && target < -0.9f
                val liftTarget = when {
                    travel -> 1f
                    atRest || wantRest -> 0f
                    playing -> 0f
                    else -> 1f
                }
                val k = if (liftTarget > motion.armLift) 110f else 13f
                val c = if (liftTarget > motion.armLift) 21f else 9.5f
                motion.liftVel += (k * (liftTarget - motion.armLift) - c * motion.liftVel) * dt
                motion.armLift = (motion.armLift + motion.liftVel * dt).coerceIn(0f, 1.08f)
                if (!travel) {
                    motion.armPos += (target - motion.armPos) * (1f - exp(-dt * 10f))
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

                // Lamp, lights and level
                motion.lights += (motion.lightsTarget - motion.lights) * (1f - exp(-dt * 2.2f))
                val lampRate = if (motion.lampTarget < motion.lampOn) 14f else 3f
                motion.lampOn += (motion.lampTarget - motion.lampOn) * (1f - exp(-dt * lampRate))
                motion.eggAlpha += ((if (motion.eggActive) 1f else 0f) - motion.eggAlpha) * (1f - exp(-dt * 1.6f))
                if (motion.eggActive) motion.egg += dt else if (motion.eggAlpha < 0.01f) motion.egg = -1f

                val raw = if (playing) AudioBus.level() else 0f
                motion.level += (raw - motion.level) * (1f - exp(-dt * 3f))
                val l = if (playing) levelToVu(AudioBus.levelLeft) else 0f
                val r = if (playing) levelToVu(AudioBus.levelRight) else 0f
                motion.vuLeft += (l - motion.vuLeft) * (1f - exp(-dt * 9f))
                motion.vuRight += (r - motion.vuRight) * (1f - exp(-dt * 9f))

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

/** Position (0..1) of a VU dB value along the scale. */
fun vuPosition(db: Float): Float {
    val v = 10.0.pow(db / 20.0).toFloat()
    val lo = 10.0.pow(-20.0 / 20.0).toFloat()
    val hi = 10.0.pow(3.0 / 20.0).toFloat()
    return ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
}

/** RMS level (0..1 full scale) to scale position, with 0 VU at -18 dBFS. */
fun levelToVu(rms: Float): Float {
    if (rms <= 0.00001f) return 0f
    return vuPosition(20f * log10(rms) + 18f)
}

/** The lamp's breathing, 0..1: follows the music gently when there is level data, else a slow sine. */
fun DeckMotion.breath(): Float {
    val lv = level
    return if (lv > 0.002f) (0.55f + 0.45f * levelToVu(lv)).coerceIn(0f, 1f) else 0.5f + 0.5f * sin(time * 0.9f)
}

@Composable
fun TiltSensor(motion: DeckMotion, enabled: Boolean) {
    val context = LocalContext.current
    DisposableEffect(enabled) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = (event.values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
                val y = (event.values[1] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
                motion.tiltX += (x - motion.tiltX) * 0.12f
                motion.tiltY += (y - motion.tiltY) * 0.12f
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (enabled && sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        if (!enabled) {
            motion.tiltX = 0f
            motion.tiltY = 0f
        }
        onDispose { sm.unregisterListener(listener) }
    }
}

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
) {
    val d = hypot(px, py)
    val length = d * 0.97f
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
        preferBack = true,
    )
    val lamp: Offset? = spec.lamp?.let { fit.pt(it.x, it.y) }
    val lampR: Float = (spec.lamp?.r ?: 0.08f) * fit.dstW
    val plinthFrontY: Float = fit.y(spec.plinthFrontY)
    val crateTab: Offset = Offset(fit.x(0.5f), plinthFrontY + fit.dstH * 0.012f)
    val tabletopY: Float = fit.y(spec.tabletopTopY)
    val meters: Rect = Rect(fit.x(0.66f), fit.y(0.05f), fit.x(0.95f), fit.y(0.15f))

    fun project(x: Float, y: Float, h: Float): Offset = Offset(center.x + x * platRx, center.y + y * platRy - h)

    /** Touch point to record-plane coordinates (unit = record radius). */
    fun toRecordPlane(p: Offset): Offset = Offset((p.x - center.x) / recRx, (p.y - center.y) / recRy)
}

/** Screen geometry of the Moonrise cover layout: a huge top-down record cropped by the top edge. */
class CoverGeo(w: Float, h: Float) {
    val center = Offset(w * 0.5f, h * 0.06f)
    val radius = (w * 0.62f).coerceAtLeast(1f)
    private val pivotPx = Offset(w * 1.04f, -h * 0.035f)
    val pivot: Offset get() = pivotPx
    val arm = ArmSolver((pivotPx.x - center.x) / radius, (pivotPx.y - center.y) / radius, 1f, preferBack = false)
    val visibleStart: Float
    val visibleSweep: Float

    init {
        // Visible lower rim: angles (degrees, clockwise from 3 o'clock) whose rim point lies on screen.
        val right = Math.toDegrees(acos(((w - center.x) / radius).coerceIn(-1f, 1f).toDouble())).toFloat()
        val left = 180f - Math.toDegrees(acos((center.x / radius).coerceIn(-1f, 1f).toDouble())).toFloat()
        visibleStart = left
        visibleSweep = -(left - right)
    }

    fun toRecordPlane(p: Offset): Offset = Offset((p.x - center.x) / radius, (p.y - center.y) / radius)
    fun fromPlane(x: Float, y: Float): Offset = Offset(center.x + x * radius, center.y + y * radius)
}
