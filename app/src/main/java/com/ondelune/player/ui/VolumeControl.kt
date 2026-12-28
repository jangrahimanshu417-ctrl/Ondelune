package com.ondelune.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.skin.VolumeSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The level the deck's volume control moves. On the Android path that is the system media volume
 * (STREAM_MUSIC); in Ondelune Direct it is the DAC's own hardware volume (its Feature Unit). The
 * samples are never scaled on either path.
 */
class SystemVolume(private val am: AudioManager?) {
    private val sysMax: Int = runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()?.coerceAtLeast(1) ?: 15
    private val sysMin: Int = runCatching { am?.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrNull()?.coerceIn(0, sysMax) ?: 0
    private val sysFixed: Boolean = runCatching { am?.isVolumeFixed }.getOrNull() ?: false

    private val direct: Boolean get() = AudioBus.path.value == OutputPath.DIRECT && DirectEngine.isOpen

    val maxStep: Int get() = if (direct) DAC_STEPS else sysMax
    val minStep: Int get() = if (direct) 0 else sysMin

    /** In Direct without a DAC volume control there is nothing to move: "Use the DAC's own buttons". */
    val fixed: Boolean get() = if (direct) !DirectEngine.hasVolume else sysFixed

    var step by mutableIntStateOf(0)
        private set

    // 2.16.0: the max is state too, so Direct 15/30 -> Android 15/15 redraws the knob (same step, new level)
    var max by mutableIntStateOf(1)
        private set

    init {
        max = maxStep
        step = read()
    }

    private fun read(): Int =
        if (direct) {
            (DirectEngine.ui.value.volume * DAC_STEPS).roundToInt()
        } else {
            runCatching { am?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 0
        }

    val fraction: Float get() = (step.toFloat() / max).coerceIn(0f, 1f)

    fun refresh() {
        val m = maxStep
        if (m != max) max = m
        val v = read()
        if (v != step) step = v
    }

    /** Sets the volume to the step nearest [f]; returns true when the step changed. */
    fun setFraction(f: Float): Boolean {
        if (direct) {
            if (!DirectEngine.hasVolume) {
                DirectEngine.notice.value = "Use the DAC's own buttons"
                return false
            }
            val target = (f.coerceIn(0f, 1f) * DAC_STEPS).roundToInt()
            if (target == step) return false
            DirectEngine.setVolumeFraction(target / DAC_STEPS.toFloat())
            max = DAC_STEPS
            step = target
            return true
        }
        if (sysFixed) return false
        val target = (f.coerceIn(0f, 1f) * sysMax).roundToInt().coerceIn(sysMin, sysMax)
        if (target == step) return false
        val ok = runCatching { am?.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }.isSuccess
        if (!ok) {
            refresh()
            return false
        }
        max = sysMax
        step = target
        return true
    }

    companion object {
        const val DAC_STEPS = 30
    }
}

/** Remembers the volume and keeps it in sync with the volume keys, other apps and the DAC. */
@Composable
fun rememberSystemVolume(): SystemVolume {
    val context = LocalContext.current
    val vol = remember { SystemVolume(context.getSystemService(AudioManager::class.java)) }
    val dac by DirectEngine.ui.collectAsState()
    val path by AudioBus.path.collectAsState()
    LaunchedEffect(dac.volume, dac.open, path) { vol.refresh() }
    DisposableEffect(vol) {
        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                vol.refresh()
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                vol.refresh()
            }
        }
        val app = context.applicationContext
        runCatching { app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer) }
        val registered = runCatching {
            app.registerReceiver(receiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), Context.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)
        vol.refresh()
        onDispose {
            runCatching { app.contentResolver.unregisterContentObserver(observer) }
            if (registered) runCatching { app.unregisterReceiver(receiver) }
        }
    }
    return vol
}

/** Degrees clockwise from 12 o'clock of [p] around [c]. */
private fun clockAngle(c: Offset, p: Offset): Float =
    Math.toDegrees(atan2((p.x - c.x).toDouble(), (c.y - p.y).toDouble())).toFloat()

private fun wrap180(d: Float): Float {
    var x = d
    while (x > 180f) x -= 360f
    while (x < -180f) x += 360f
    return x
}

private fun pointAt(c: Offset, deg: Float, r: Float): Offset {
    val a = Math.toRadians(deg.toDouble())
    return Offset(c.x + (sin(a) * r).toFloat(), c.y - (cos(a) * r).toFloat())
}

/** Screen geometry of a skin's volume control on the unfolded deck. */
internal class VolumeGeo(val spec: VolumeSpec, fit: PlateFit, sprite: ImageBitmap?, private val minHalf: Float) {
    val center: Offset = fit.pt(spec.cx, spec.cy)
    val r: Float = spec.r * fit.dstW
    val p1: Offset = fit.pt(spec.x1, spec.y1)
    val p2: Offset = fit.pt(spec.x2, spec.y2)
    val spriteW: Float = spec.spriteW * fit.dstW
    val spriteH: Float = if (sprite != null && sprite.width > 0) spriteW * sprite.height / sprite.width.toFloat() else spriteW * 0.6f
    val len: Float = spec.len * fit.dstW

    /** Generous but precise touch area: a circle for dials and cranks, a capsule along a fader's track. */
    fun hits(p: Offset): Boolean = when (spec.type) {
        "fader" -> {
            val pad = max(max(spriteW, spriteH) * 0.9f, minHalf * 0.75f)
            distToSegment(p, p1, p2) <= pad
        }
        "crank" -> (p - center).getDistance() <= max(max(len, spriteW * 0.85f) * 1.1f, minHalf)
        else -> (p - center).getDistance() <= max(r * 2.2f, minHalf)
    }

    private fun distToSegment(p: Offset, a: Offset, b: Offset): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 <= 1e-3f) return (p - a).getDistance()
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
        return (p - Offset(a.x + dx * t, a.y + dy * t)).getDistance()
    }

    fun angleFor(f: Float): Float = when (spec.type) {
        "crank" -> spec.minDeg + (spec.maxDeg - spec.minDeg) * f
        else -> spec.startDeg + spec.sweepDeg * f
    }

    fun faderPoint(f: Float): Offset = Offset(p2.x + (p1.x - p2.x) * f, p2.y + (p1.y - p2.y) * f)

    fun faderFraction(p: Offset): Float {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        val l2 = (dx * dx + dy * dy).coerceAtLeast(1f)
        return (((p.x - p2.x) * dx + (p.y - p2.y) * dy) / l2).coerceIn(0f, 1f)
    }

    /** Where the transient number appears. */
    fun labelAt(f: Float): Offset = when (spec.type) {
        "fader" -> {
            val p = faderPoint(f)
            val dx = p1.x - p2.x
            val dy = p1.y - p2.y
            val l = hypot(dx, dy).coerceAtLeast(1f)
            val side = max(spriteW, spriteH) * 1.1f + 14f
            // Perpendicular, on the upper-left side of the track.
            var nx = -dy / l
            var ny = dx / l
            if (ny > 0f || (ny == 0f && nx > 0f)) {
                nx = -nx
                ny = -ny
            }
            Offset(p.x + nx * side, p.y + ny * side)
        }
        "crank" -> Offset(center.x, center.y - max(len, spriteH) * 1.15f - 12f)
        else -> Offset(center.x, center.y - r * 2.1f - 6f)
    }
}

/** State of the deck's volume control: the system volume, the shown position and the touch glow. */
class VolumeController internal constructor(
    internal val spec: VolumeSpec,
    internal val sprite: ImageBitmap?,
    private val vg: VolumeGeo,
    internal val sv: SystemVolume,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val view: android.view.View,
) {
    internal val geo: VolumeGeo get() = vg
    val shown = Animatable(sv.fraction)
    val touch = Animatable(0f)
    val label = Animatable(0f)
    var dragging by mutableStateOf(false)

    internal fun hits(p: Offset): Boolean = vg.hits(p)

    internal fun begin(p: Offset): Float {
        dragging = true
        scope.launch { touch.animateTo(1f, tween(220)) }
        scope.launch { label.animateTo(1f, tween(180)) }
        var frac = sv.fraction
        if (spec.type == "fader") {
            frac = vg.faderFraction(p)
            if (sv.setFraction(frac)) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        }
        val f = frac
        scope.launch { shown.snapTo(f) }
        return frac
    }

    internal fun move(frac: Float, last: Offset, p: Offset): Float {
        val next = when (spec.type) {
            "fader" -> vg.faderFraction(p)
            "crank" -> {
                val range = spec.maxDeg - spec.minDeg
                (frac + wrap180(clockAngle(vg.center, p) - clockAngle(vg.center, last)) / range).coerceIn(0f, 1f)
            }
            else -> (frac + wrap180(clockAngle(vg.center, p) - clockAngle(vg.center, last)) / spec.sweepDeg).coerceIn(0f, 1f)
        }
        scope.launch { shown.snapTo(next) }
        if (sv.setFraction(next)) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        return next
    }

    internal fun end() {
        dragging = false
        scope.launch { touch.animateTo(0f, tween(700)) }
        scope.launch {
            delay(900)
            label.animateTo(0f, tween(600))
        }
    }
}

@Composable
fun rememberVolumeController(geo: RoomGeo, spec: VolumeSpec, sprite: ImageBitmap?): VolumeController {
    val view = LocalView.current
    val dens = LocalDensity.current
    val sv = rememberSystemVolume()
    val scope = rememberCoroutineScope()
    val minHalf = with(dens) { 30.dp.toPx() }
    val vg = remember(geo, spec, sprite, minHalf) { VolumeGeo(spec, geo.fit, sprite, minHalf) }
    val ctrl = remember(vg, sv) { VolumeController(spec, sprite, vg, sv, scope, view) }
    LaunchedEffect(ctrl, sv.step, sv.max, ctrl.dragging) {
        if (!ctrl.dragging) ctrl.shown.animateTo(sv.fraction, spring(dampingRatio = 0.85f, stiffness = 220f))
    }
    return ctrl
}

/**
 * Touches for the volume control, on the deck's container. It watches the Initial pass and only claims a
 * gesture that starts inside the control's precise area, consuming it so the record below ignores it.
 */
fun Modifier.volumeGestures(ctrl: VolumeController?, enabled: () -> Boolean): Modifier {
    if (ctrl == null) return this
    return this.pointerInput(ctrl) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!enabled() || !ctrl.hits(down.position)) return@awaitEachGesture
            down.consume()
            var frac = ctrl.begin(down.position)
            var last = down.position
            // v2.2.0 polish: a cancelled gesture (fold, rotation, screen change) must still end, or the knob stays "dragging" and never resyncs.
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                    event.changes.forEach { it.consume() }
                    if (!ch.pressed) break
                    frac = ctrl.move(frac, last, ch.position)
                    last = ch.position
                }
            } finally {
                ctrl.end()
            }
        }
    }
}

/** The skin's volume control drawn over its art: dial indicator and tick scale, fader cap or crank handle. */
@Composable
fun VolumeLayer(ctrl: VolumeController, motion: DeckMotion, drawBase: Boolean, nightTint: Boolean = false) {
    val skin = LocalSkin.current
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val layer = remember { androidx.compose.ui.graphics.Paint() }
    val vg = ctrl.geo
    val sprite = ctrl.sprite
    val sv = ctrl.sv
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val accent = skin.accent
                val bright = skin.accentBright
                val glow = skin.glow
                val tickStroke = max(1f, 1.1f * density)
                val bounds = androidx.compose.ui.geometry.Rect(Offset.Zero, size)
                // v0.7 tilt-reactive light: a soft specular glint on the knob that slides against the tilt.
                val glintR = max(vg.r * 0.55f, 1f)
                val knobGlint = Brush.radialGradient(listOf(Color.White.copy(alpha = 0.9f), Color.Transparent), Offset.Zero, glintR)
                val isDial = vg.spec.type != "fader" && vg.spec.type != "crank"
                onDrawBehind {
                    // The lamp's night: over a night plate the sprite is tinted with the room; without one,
                    // NightLayer (drawn above) relights the control with everything else.
                    val vis = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f)
                    if (vis <= 0.01f) return@onDrawBehind
                    val f = ctrl.shown.value.coerceIn(0f, 1f)
                    val t = ctrl.touch.value
                    val d = if (nightTint) max(motion.dim, DayLight.nightMix) else 0f
                    if (d > 0.002f) drawIntoCanvas { it.saveLayer(bounds, layer) }
                    if (drawBase) drawVolumeBase(vg, vis)
                    when (vg.spec.type) {
                        "fader" -> drawFader(vg, sprite, f, t, vis, accent, bright, glow, tickStroke)
                        "crank" -> drawCrank(vg, sprite, f, t, vis, accent, bright, tickStroke)
                        else -> drawDial(vg, f, t, vis, accent, bright, tickStroke)
                    }
                    if (isDial && vg.r > 2f) {
                        val tm = min(1f, hypot(motion.tiltX, motion.tiltY))
                        if (tm > 0.02f) {
                            translate(vg.center.x - (motion.tiltX + 0.4f) * vg.r * 0.35f, vg.center.y - (motion.tiltY + 0.5f) * vg.r * 0.35f) {
                                drawCircle(knobGlint, glintR, Offset.Zero, alpha = (0.16f * tm * vis).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                            }
                        }
                    }
                    if (d > 0.002f) {
                        drawRect(lerp(Color.White, NIGHT_TINT, d), blendMode = BlendMode.Modulate)
                        drawIntoCanvas { it.restore() }
                    }
                    val la = ctrl.label.value * vis
                    if (la > 0.01f) {
                        val at = vg.labelAt(f)
                        val text = if (sv.fixed) "—" else (f * 100f).roundToInt().toString()
                        drawIntoCanvas { c ->
                            paint.typeface = skin.canvasDisplay
                            paint.textSize = 24f * density
                            paint.textAlign = android.graphics.Paint.Align.CENTER
                            paint.letterSpacing = 0.06f
                            paint.color = bright.copy(alpha = la).toArgb()
                            paint.setShadowLayer(6f * density, 0f, 0f, Color.Black.copy(alpha = 0.8f * la).toArgb())
                            c.nativeCanvas.drawText(text, at.x, at.y, paint)
                            paint.clearShadowLayer()
                        }
                    }
                }
            },
    )
}

/** When the skin has no plate art, the control's fixed parts are drawn too (knob, fader slot, crank boss). */
private fun DrawScope.drawVolumeBase(vg: VolumeGeo, vis: Float) {
    when (vg.spec.type) {
        "fader" -> {
            drawLine(Color.Black.copy(alpha = 0.7f * vis), vg.p1, vg.p2, max(3f, vg.spriteW * 0.22f), StrokeCap.Round)
            drawLine(Color.White.copy(alpha = 0.12f * vis), vg.p1, vg.p2, 1f)
        }
        "crank" -> {
            val r = max(vg.len * 0.14f, 6f)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFE6C27A), Color(0xFF5A3C14)), vg.center, r), r, vg.center, alpha = vis)
        }
        else -> {
            val c = vg.center
            val r = vg.r
            drawCircle(Color.Black.copy(alpha = 0.5f * vis), r * 1.05f, c + Offset(r * 0.06f, r * 0.12f))
            drawCircle(Brush.sweepGradient(listOf(Color(0xFF8A8D94), Color(0xFFDDE0E5), Color(0xFF6A6D74), Color(0xFFC9CCD2), Color(0xFF8A8D94)), c), r, c, alpha = vis)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF4A4D54), Color(0xFF26282D)), c, r * 0.8f), r * 0.8f, c, alpha = vis)
        }
    }
}

private fun DrawScope.drawDial(vg: VolumeGeo, f: Float, t: Float, vis: Float, accent: Color, bright: Color, stroke: Float) {
    val c = vg.center
    val r = vg.r
    if (r < 2f) return
    val spec = vg.spec
    val n = 31
    for (i in 0 until n) {
        val tf = i / (n - 1f)
        val deg = spec.startDeg + spec.sweepDeg * tf
        val major = i % 5 == 0
        val inner = r * 1.30f
        val outer = r * (if (major) 1.52f else 1.42f)
        val lit = tf <= f + 0.0001f
        val a = (if (lit) 0.30f + 0.62f * t else 0.10f + 0.10f * t) * vis
        val p0 = pointAt(c, deg, inner)
        val p1 = pointAt(c, deg, outer)
        if (lit && t > 0.02f) drawLine(bright.copy(alpha = 0.22f * t * vis), p0, p1, stroke * 4f, StrokeCap.Round)
        drawLine((if (lit) bright else accent).copy(alpha = a), p0, p1, stroke, StrokeCap.Round)
    }
    // Indicator on the knob face.
    val deg = vg.angleFor(f)
    val a0 = pointAt(c, deg, r * 0.34f)
    val a1 = pointAt(c, deg, r * 0.80f)
    val w = max(1.5f, r * 0.075f)
    drawLine(Color.Black.copy(alpha = 0.5f * vis), a0 + Offset(0.8f, 1.2f), a1 + Offset(0.8f, 1.2f), w, StrokeCap.Round)
    drawLine(bright.copy(alpha = 0.92f * vis), a0, a1, w, StrokeCap.Round)
    drawCircle(bright.copy(alpha = (0.5f + 0.5f * t) * vis), w * 0.75f, pointAt(c, deg, r * 0.90f))
}

private fun DrawScope.drawFader(vg: VolumeGeo, sprite: ImageBitmap?, f: Float, t: Float, vis: Float, accent: Color, bright: Color, glow: Color, stroke: Float) {
    val p = vg.faderPoint(f)
    if (t > 0.02f) {
        // A faint amber scale glows beside the track while dragging.
        val dx = vg.p1.x - vg.p2.x
        val dy = vg.p1.y - vg.p2.y
        val l = hypot(dx, dy).coerceAtLeast(1f)
        val nx = -dy / l
        val ny = dx / l
        val off = max(vg.spriteW, vg.spriteH) * 0.75f
        val n = 11
        for (i in 0 until n) {
            val tf = i / (n - 1f)
            val q = vg.faderPoint(tf)
            val len = if (i % 5 == 0) off * 0.45f else off * 0.28f
            val lit = tf <= f + 0.0001f
            val a = (if (lit) 0.75f else 0.25f) * t * vis
            val s = Offset(q.x + nx * off, q.y + ny * off)
            val e = Offset(q.x + nx * (off + len), q.y + ny * (off + len))
            drawLine(glow.copy(alpha = a * 0.35f), s, e, stroke * 4f, StrokeCap.Round)
            drawLine((if (lit) bright else accent).copy(alpha = a), s, e, stroke, StrokeCap.Round)
        }
    }
    val w = vg.spriteW
    val h = vg.spriteH
    drawOval(Color.Black.copy(alpha = 0.35f * vis), Offset(p.x - w * 0.55f, p.y - h * 0.1f), Size(w * 1.1f, h * 0.75f))
    if (sprite != null && sprite.isAlive()) {
        drawImage(
            sprite,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(sprite.width, sprite.height),
            dstOffset = IntOffset((p.x - w / 2f).roundToInt(), (p.y - h / 2f).roundToInt()),
            dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
            alpha = vis,
            filterQuality = FilterQuality.High,
        )
    } else {
        val tl = Offset(p.x - w / 2f, p.y - h / 2f)
        drawRoundRect(
            Brush.verticalGradient(listOf(Color(0xFFE3E5E9), Color(0xFF8E9299), Color(0xFF4A4D53)), tl.y, tl.y + h),
            tl, Size(w, h), CornerRadius(h * 0.18f), alpha = vis,
        )
        drawLine(Color(0xFF1A1B1E).copy(alpha = vis), Offset(tl.x + w * 0.12f, p.y), Offset(tl.x + w * 0.88f, p.y), max(1f, h * 0.08f))
        drawLine(bright.copy(alpha = 0.8f * vis), Offset(tl.x + w * 0.12f, p.y - 1f), Offset(tl.x + w * 0.88f, p.y - 1f), 1f)
    }
}

private fun DrawScope.drawCrank(vg: VolumeGeo, sprite: ImageBitmap?, f: Float, t: Float, vis: Float, accent: Color, bright: Color, stroke: Float) {
    val c = vg.center
    val spec = vg.spec
    val deg = vg.angleFor(f)
    if (t > 0.02f) {
        val rr = max(vg.len, max(vg.spriteW, vg.spriteH)) * 1.08f
        val n = 21
        for (i in 0 until n) {
            val tf = i / (n - 1f)
            val d = spec.minDeg + (spec.maxDeg - spec.minDeg) * tf
            val lit = tf <= f + 0.0001f
            val a = (if (lit) 0.8f else 0.22f) * t * vis
            val p0 = pointAt(c, d, rr)
            val p1 = pointAt(c, d, rr + (if (i % 5 == 0) 10f else 6f) * density)
            drawLine((if (lit) bright else accent).copy(alpha = a), p0, p1, stroke, StrokeCap.Round)
        }
    }
    if (sprite != null && sprite.isAlive()) {
        val w = vg.spriteW
        val h = vg.spriteH
        val left = c.x - spec.pivotX * w
        val top = c.y - spec.pivotY * h
        rotate(deg, c) {
            drawImage(
                sprite,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(sprite.width, sprite.height),
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                alpha = vis,
                filterQuality = FilterQuality.High,
            )
        }
    } else {
        val len = max(vg.len, 12f)
        val end = pointAt(c, deg, len)
        val w = max(2f, len * 0.09f)
        drawLine(Color.Black.copy(alpha = 0.4f * vis), c + Offset(1.5f, 2.5f), end + Offset(1.5f, 2.5f), w, StrokeCap.Round)
        drawLine(Color(0xFFB4863A).copy(alpha = vis), c, end, w, StrokeCap.Round)
        drawLine(Color(0xFFFFEDC0).copy(alpha = 0.6f * vis), c, end, w * 0.3f, StrokeCap.Round)
        drawCircle(Color(0xFF3A2410).copy(alpha = vis), w * 1.6f, end)
        drawCircle(Color(0xFFE6C27A).copy(alpha = vis), w * 0.9f, c)
    }
    drawCircle(bright.copy(alpha = 0.12f * t * vis), max(vg.spriteW, vg.len) * 0.25f, c, style = Stroke(stroke))
}
