package com.ondelune.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.skin.ConsoleSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v2.9.0 C9: the Signature console's dial. It turns with the finger around its own centre (1:1), clicks into a
 * detent per position, can be flicked (it spins on, slows and settles in a detent, clicking each one it passes),
 * and bounces softly at either end. The knurled ring, the pointer and the crescent turn; the brushed light stays
 * where the lamp is, which is what makes metal look real.
 *
 * Press and hold (HOLD_MS) anywhere on the knob: it sinks, bottoms out with a heavy clunk and calls [onPress].
 * A quick brush does nothing, so turning never selects by accident.
 * Push the cap (the inner part) from right to left: it slides and tilts, springs back and calls [onPushLeft].
 *
 * Feel: a faint knurl tick every microTickDeg, a firm click per detent (stronger when turned faster, slightly
 * different each time), the room's own click sound with a little pitch and volume jitter. All from [spec].
 */

private const val HOLD_MS = 320L

/** v2.10.0 D3: the art knob's face radius as a share of the whole knob (the ring is the rest). */
private const val KNOB_FACE = 0.8f

@Composable
internal fun ConsoleDial(
    spec: ConsoleSpec,
    count: Int,
    index: Int,
    onIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Dial",
    onPress: () -> Unit = {},
    canPress: () -> Boolean = { true },
    onPushLeft: () -> Unit = {},
    faceArt: ImageBitmap? = null,
    ringArt: ImageBitmap? = null,
    marksArt: ImageBitmap? = null,
) {
    val context = LocalContext.current
    // v2.10.0 D3: the room's knob art when it has it (a still face and a turning ring); else the drawn knob.
    val faceImg = faceArt?.takeIf { it.isAlive() }
    val ringImg = ringArt?.takeIf { it.isAlive() }
    val marksImg = marksArt?.takeIf { it.isAlive() }
    val scope = rememberCoroutineScope()
    val reduce = rememberReduceMotion()
    val deg = spec.detentDeg
    val maxDeg = (count - 1).coerceAtLeast(0) * deg
    val angle = remember { Animatable(index.coerceIn(0, (count - 1).coerceAtLeast(0)) * deg) }
    val press = remember { Animatable(0f) }
    val push = remember { Animatable(0f) }
    // The last index this dial reported, and whether a finger is on it, so an outside change (a tap on the scale)
    // glides the dial there without fighting a turn in progress.
    val state = remember { DialState(index) }
    val onIndexNow by rememberUpdatedState(onIndex)
    val onPressNow by rememberUpdatedState(onPress)
    val canPressNow by rememberUpdatedState(canPress)
    val onPushNow by rememberUpdatedState(onPushLeft)

    LaunchedEffect(index, count, deg) {
        if (!state.dragging && index != state.reported) {
            state.reported = index
            val target = index.coerceIn(0, (count - 1).coerceAtLeast(0)) * deg
            if (reduce) angle.snapTo(target) else angle.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 260f))
        }
    }

    // Every movement of the dial, by finger, fling or glide: knurl ticks, detent clicks and the reported index.
    LaunchedEffect(spec, count) {
        var lastMicro = floor(angle.value / spec.microTickDeg).toInt()
        var lastDetent = (angle.value / deg).roundToInt()
        var lastA = angle.value
        var lastT = System.nanoTime()
        snapshotFlow { angle.value }.collect { a ->
            val now = System.nanoTime()
            val dt = ((now - lastT) / 1_000_000f).coerceAtLeast(1f)
            val dps = abs(a - lastA) / dt * 1000f
            lastA = a
            lastT = now
            val micro = floor(a / spec.microTickDeg).toInt()
            if (micro != lastMicro) {
                lastMicro = micro
                if (spec.tickStrength > 0f) Haptics.dial(context, Haptics.DialFeel.KNURL, spec.tickStrength * 2f)
            }
            val detent = (a / deg).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))
            if (detent != lastDetent) {
                lastDetent = detent
                val faster = 0.85f + (dps / 720f).coerceAtMost(0.35f)
                val jitter = 0.88f + 0.12f * state.rnd.nextFloat()
                Haptics.dial(context, Haptics.DialFeel.DETENT, spec.detentStrength * faster * jitter)
                SoundFx.play(SoundFx.Kind.CLICK, rate = 0.94f + 0.12f * state.rnd.nextFloat(), gain = spec.soundVolume * (0.85f + 0.15f * state.rnd.nextFloat()))
                // Only a finger turn or its fling chooses; a glide to an outside choice just clicks on the way.
                if (state.dragging) {
                    state.reported = detent
                    onIndexNow(detent)
                }
            }
        }
    }

    Box(
        modifier
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick(label = "Select") {
                    onPressNow()
                    true
                }
            }
            .pointerInput(count, deg) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = min(size.width, size.height) / 2f
                    if ((down.position - c).getDistance() > r * 1.12f) return@awaitEachGesture
                    down.consume()
                    val onCap = (down.position - c).getDistance() < r * 0.5f
                    val slop = viewConfiguration.touchSlop
                    val sink = scope.launch { press.animateTo(1f, tween(HOLD_MS.toInt(), easing = LinearEasing)) }
                    // 0 still holding, 1 moved, 2 lifted.
                    var phase = 0
                    var moved = down.position
                    withTimeoutOrNull(HOLD_MS) {
                        while (phase == 0) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id }
                            if (ch == null || !ch.pressed) {
                                phase = 2
                            } else if ((ch.position - down.position).getDistance() > slop) {
                                phase = 1
                                moved = ch.position
                                ch.consume()
                            }
                        }
                    }
                    if (phase == 0) {
                        // Held still: the knob bottoms out and selects.
                        sink.cancel()
                        scope.launch { press.snapTo(1f) }
                        if (canPressNow()) {
                            Haptics.dial(context, Haptics.DialFeel.CLUNK, spec.detentStrength)
                            SoundFx.play(SoundFx.Kind.CLICK, rate = 0.78f, gain = spec.soundVolume)
                        } else {
                            // 2.14.0 I2: an info-only row: a light bump, so the hand learns it is read-only.
                            Haptics.dial(context, Haptics.DialFeel.BUMP, spec.detentStrength * 0.6f)
                        }
                        onPressNow()
                        try {
                            while (true) {
                                val e = awaitPointerEvent()
                                if (e.changes.none { it.pressed }) break
                            }
                        } finally {
                            scope.launch { press.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 420f)) }
                        }
                        return@awaitEachGesture
                    }
                    sink.cancel()
                    scope.launch { press.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 500f)) }
                    if (phase == 2) return@awaitEachGesture // a quick brush does nothing

                    val d0 = moved - down.position
                    if (onCap && d0.x < 0f && abs(d0.x) > abs(d0.y) * 1.4f) {
                        // Pushing the cap to the left: Back.
                        var p = 0f
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            val dx = ch.position.x - down.position.x
                            p = (-dx / (r * 0.6f)).coerceIn(0f, 1f)
                            scope.launch { push.snapTo(p) }
                        }
                        if (p > 0.55f) {
                            Haptics.dial(context, Haptics.DialFeel.BUMP, spec.detentStrength)
                            SoundFx.play(SoundFx.Kind.CLICK, rate = 0.86f, gain = spec.soundVolume * 0.8f)
                            onPushNow()
                        }
                        scope.launch { push.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 380f)) }
                        return@awaitEachGesture
                    }

                    // Turning: the angle follows the finger around the centre, one to one.
                    state.dragging = true
                    val gen = ++state.gen
                    val start = angle.value
                    var acc = 0f
                    var lastTheta = theta(moved, c)
                    var raw = start
                    var bumped = false
                    val times = LongArray(6)
                    val accs = FloatArray(6)
                    var n = 0
                    var upAt = 0L
                    try {
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == down.id }
                        if (ch == null) {
                            upAt = if (n > 0) times[(n - 1) % 6] + 1000L else 0L
                            break
                        }
                        if (!ch.pressed) {
                            upAt = ch.uptimeMillis
                            break
                        }
                        ch.consume()
                        if ((ch.position - c).getDistance() < r * 0.15f) continue // too near the centre to read an angle
                        val t = theta(ch.position, c)
                        var dth = t - lastTheta
                        if (dth > 180f) dth -= 360f
                        if (dth < -180f) dth += 360f
                        lastTheta = t
                        acc += dth
                        raw = start + acc
                        times[n % 6] = ch.uptimeMillis
                        accs[n % 6] = acc
                        n++
                        val shown = when {
                            raw < 0f -> raw * 0.25f
                            raw > maxDeg -> maxDeg + (raw - maxDeg) * 0.25f
                            else -> raw
                        }
                        val out = raw < -deg * 0.15f || raw > maxDeg + deg * 0.15f
                        if (out && !bumped && spec.endBounce) {
                            bumped = true
                            Haptics.dial(context, Haptics.DialFeel.BUMP, spec.detentStrength)
                        } else if (!out) {
                            bumped = false
                        }
                        scope.launch { angle.snapTo(shown) }
                    }
                    } catch (e: CancellationException) {
                        if (state.gen == gen) state.dragging = false
                        throw e
                    }
                    // Release: the flick's speed (degrees per second over the last few samples) carries it on.
                    var v = 0f
                    if (n >= 2) {
                        val last = (n - 1) % 6
                        val first = (n - minOf(n, 6)) % 6
                        val dtMs = (times[last] - times[first]).coerceAtLeast(1L)
                        // A finger that stopped before lifting (no move for 40 ms) does not fling.
                        if (dtMs < 160L && upAt - times[last] <= 40L) v = (accs[last] - accs[first]) / dtMs * 1000f
                    }
                    val from = angle.value
                    val targetIndex = ((from + v * 0.12f) / deg).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))
                    scope.launch {
                        try {
                            if (reduce) angle.snapTo(targetIndex * deg)
                            else angle.animateTo(targetIndex * deg, spring(dampingRatio = 0.72f, stiffness = 170f), initialVelocity = v.coerceIn(-1600f, 1600f))
                        } finally {
                            if (state.gen == gen) state.dragging = false // a newer turn keeps its own claim
                        }
                    }
                }
            },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = press.value
                    val s = 1f - 0.035f * p
                    scaleX = s
                    scaleY = s
                    translationX = -push.value * size.width * 0.06f
                    rotationY = push.value * 9f
                    cameraDistance = 12f * density
                },
        ) {
            val c = center
            val r = size.minDimension / 2f
            val p = press.value
            val a = angle.value
            // The shadow under the knob: shorter and lighter as it sinks.
            val drop = Offset(0f, r * 0.09f * (1f - 0.6f * p))
            drawCircle(
                Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.42f * (1f - 0.4f * p)), Color.Transparent), c + drop, r * 1.12f),
                r * 1.12f,
                c + drop,
            )
            if (faceImg != null && ringImg != null) {
                // The art knob: the ring turns with the dial, the face keeps its light; the marks are engraved on top.
                val side = (r * 2f).roundToInt()
                rotate(a, c) {
                    drawImage(ringImg, dstOffset = IntOffset((c.x - r).roundToInt(), (c.y - r).roundToInt()), dstSize = IntSize(side, side))
                }
                val fr = r * KNOB_FACE
                val fs = (fr * 2f).roundToInt()
                drawImage(faceImg, dstOffset = IntOffset((c.x - fr).roundToInt(), (c.y - fr).roundToInt()), dstSize = IntSize(fs, fs))
                if (marksImg != null) {
                    rotate(a, c) {
                        drawImage(marksImg, dstOffset = IntOffset((c.x - fr).roundToInt(), (c.y - fr).roundToInt()), dstSize = IntSize(fs, fs))
                    }
                } else rotate(a, c) {
                    val pw = (r * 0.032f).coerceAtLeast(1.5f)
                    drawLine(spec.metalDeep.copy(alpha = 0.85f), Offset(c.x, c.y - fr * 0.94f), Offset(c.x, c.y - fr * 0.55f), pw, cap = StrokeCap.Round)
                    drawLine(Color.White.copy(alpha = 0.45f), Offset(c.x + pw * 0.6f, c.y - fr * 0.94f), Offset(c.x + pw * 0.6f, c.y - fr * 0.55f), pw * 0.4f, cap = StrokeCap.Round)
                    val mr = fr * 0.16f
                    val disc = Path().apply { addOval(Rect(c, mr)) }
                    val bite = Path().apply { addOval(Rect(c + Offset(mr * 0.42f, -mr * 0.22f), mr * 0.86f)) }
                    val moon = Path.combine(PathOperation.Difference, disc, bite)
                    translate(0.8f, 1.2f) { drawPath(moon, Color.White.copy(alpha = 0.35f)) }
                    drawPath(moon, spec.metalDeep.copy(alpha = 0.8f))
                }
                if (p > 0f) drawCircle(Color.Black.copy(alpha = 0.12f * p), fr, c)
                return@Canvas
            }
            // The knurled ring: the metal's fixed light, then its ridges, which turn.
            drawCircle(
                Brush.sweepGradient(
                    listOf(spec.metalDeep, spec.metal, spec.metalBright, spec.metal, spec.metalDeep, spec.metal, spec.metalBright, spec.metal, spec.metalDeep),
                    c,
                ),
                r,
                c,
            )
            rotate(a, c) {
                val ridge = spec.metalDeep.copy(alpha = 0.55f)
                val w = (r * 0.012f).coerceAtLeast(1f)
                for (k in 0 until 96) {
                    val rad = Math.toRadians(k * 3.75).toFloat()
                    val dx = sin(rad)
                    val dy = -cos(rad)
                    drawLine(ridge, Offset(c.x + dx * r * 0.85f, c.y + dy * r * 0.85f), Offset(c.x + dx * r * 0.985f, c.y + dy * r * 0.985f), w)
                }
            }
            // The face: brushed metal lit from the lamp (fixed), a soft dome highlight and a bevel.
            val face = r * 0.8f
            drawCircle(
                Brush.sweepGradient(
                    listOf(spec.metal, spec.metalBright, spec.metal, spec.metalDeep, spec.metal, spec.metalBright, spec.metal, spec.metalDeep, spec.metal),
                    c,
                ),
                face,
                c,
            )
            drawCircle(
                Brush.radialGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), c + Offset(-face * 0.3f, -face * 0.35f), face * 0.95f),
                face,
                c,
            )
            drawCircle(spec.metalDeep.copy(alpha = 0.7f), face, c, style = Stroke((r * 0.022f).coerceAtLeast(1f)))
            // The pointer and the crescent turn with the dial.
            rotate(a, c) {
                val pw = (r * 0.034f).coerceAtLeast(1.5f)
                drawLine(spec.metalDeep, Offset(c.x, c.y - face * 0.93f), Offset(c.x, c.y - face * 0.5f), pw, cap = StrokeCap.Round)
                drawLine(spec.metalBright.copy(alpha = 0.7f), Offset(c.x + pw * 0.45f, c.y - face * 0.93f), Offset(c.x + pw * 0.45f, c.y - face * 0.5f), pw * 0.35f, cap = StrokeCap.Round)
                val mr = face * 0.17f
                val disc = Path().apply { addOval(Rect(c, mr)) }
                val bite = Path().apply { addOval(Rect(c + Offset(mr * 0.42f, -mr * 0.22f), mr * 0.86f)) }
                drawPath(Path.combine(PathOperation.Difference, disc, bite), spec.metalDeep.copy(alpha = 0.75f))
            }
            if (p > 0f) drawCircle(Color.Black.copy(alpha = 0.12f * p), face, c)
        }
    }
}

/** The dial's mutable bits that gestures and effects share without recomposing. */
private class DialState(var reported: Int) {
    @Volatile var dragging = false
    @Volatile var gen = 0
    val rnd = java.util.Random()
}

/** The finger's angle around [c] in degrees, clockwise from 12 o'clock. */
private fun theta(p: Offset, c: Offset): Float =
    Math.toDegrees(atan2((p.x - c.x).toDouble(), (c.y - p.y).toDouble())).toFloat()
