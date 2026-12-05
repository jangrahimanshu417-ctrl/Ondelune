package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.ondelune.player.audio.AudioBus
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Animated state for the deck. Read only inside draw blocks so that frames redraw without recomposing. */
class DeckMotion {
    var rotation by mutableFloatStateOf(0f)
    var velocity = 0f
    var armAngle by mutableFloatStateOf(ARM_REST)
    var armLift by mutableFloatStateOf(0f)
    var vuLeft by mutableFloatStateOf(0f)
    var vuRight by mutableFloatStateOf(0f)
    var tiltX by mutableFloatStateOf(0f)
    var scrubbing by mutableStateOf(false)
    var scrubOffsetMs by mutableLongStateOf(0L)
    var positionMs by mutableLongStateOf(0L)
    var progress by mutableFloatStateOf(0f)
}

/** Geometry computed during drawing and used by the gesture handlers. */
private class DeckGeometry {
    var center = Offset.Zero
    var recordRadius = 1f
    var pivot = Offset.Zero
}

private const val PLAY_SPEED = 200f // degrees per second: 33 1/3 rpm

/**
 * Runs the physics: platter spin-up and slow-down, tonearm travel, VU ballistics.
 */
@Composable
fun DeckDriver(
    motion: DeckMotion,
    isPlaying: Boolean,
    durationMs: Long,
    positionProvider: () -> Long,
) {
    val playing by rememberUpdatedState(isPlaying)
    val duration by rememberUpdatedState(durationMs)
    val position by rememberUpdatedState(positionProvider)
    LaunchedEffect(motion) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now

                val pos = position()
                motion.positionMs = pos
                val dur = duration
                motion.progress = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f

                if (!motion.scrubbing) {
                    val target = if (playing) PLAY_SPEED else 0f
                    val rate = if (target > motion.velocity) 4.5f else 1.8f
                    motion.velocity += (target - motion.velocity) * (1f - exp(-dt * rate))
                    if (abs(motion.velocity) < 0.5f && !playing) motion.velocity = 0f
                    motion.rotation = (motion.rotation + motion.velocity * dt) % 360f
                }

                val armTarget = if (playing || motion.scrubbing) {
                    ARM_OUTER + (ARM_INNER - ARM_OUTER) * motion.progress
                } else {
                    ARM_REST
                }
                motion.armAngle += (armTarget - motion.armAngle) * (1f - exp(-dt * 3.2f))
                motion.armLift = (abs(armTarget - motion.armAngle) / 6f).coerceIn(0f, 1f)

                val l = if (playing) levelToVu(AudioBus.levelLeft) else 0f
                val r = if (playing) levelToVu(AudioBus.levelRight) else 0f
                motion.vuLeft += (l - motion.vuLeft) * (1f - exp(-dt * 9f))
                motion.vuRight += (r - motion.vuRight) * (1f - exp(-dt * 9f))
            }
        }
    }
}

/**
 * The turntable. Wide boxes get the full listening-room plinth with VU meters built in;
 * squarer boxes get the compact deck.
 */
@Composable
fun Turntable(
    modifier: Modifier,
    skin: Skin,
    art: ImageBitmap?,
    motion: DeckMotion,
    onScrubStart: () -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    onTapDeck: () -> Unit,
) {
    val geometry = remember { DeckGeometry() }
    val skinState = rememberUpdatedState(skin)
    val callbacks = rememberUpdatedState(listOf(onScrubStart, onScrubEnd, onTapDeck))
    val scrubCallback = rememberUpdatedState(onScrub)

    Box(modifier) {
        // Static plinth layer, cached until size or skin changes.
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val s = skinState.value
                    val corner = CornerRadius(size.minDimension * 0.05f)
                    val grain = buildGrain(size, s.texture)
                    onDrawBehind {
                        drawRoundRect(Color.Black.copy(alpha = 0.55f), Offset(0f, size.height * 0.015f), size, corner)
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(s.plinthTop, s.plinthBottom)),
                            size = Size(size.width, size.height * 0.985f),
                            cornerRadius = corner,
                        )
                        grain?.let { drawPath(it, Color.White.copy(alpha = if (s.texture == PlinthTexture.WOOD) 0.06f else 0.03f), style = Stroke(1f)) }
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent), 0f, size.height * 0.25f),
                            size = Size(size.width, size.height * 0.985f),
                            cornerRadius = corner,
                        )
                        drawRoundRect(s.plinthEdge, Offset.Zero, Size(size.width, size.height * 0.985f), corner, style = Stroke(width = 2f))
                    }
                },
        )

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { callbacks.value[2]() }
                }
                .pointerInput(Unit) {
                    var active = false
                    detectDragGestures(
                        onDragStart = { start ->
                            val d = hypot(start.x - geometry.center.x, start.y - geometry.center.y)
                            active = d <= geometry.recordRadius * 1.05f
                            if (active) callbacks.value[0]()
                        },
                        onDragEnd = { if (active) callbacks.value[1](); active = false },
                        onDragCancel = { if (active) callbacks.value[1](); active = false },
                        onDrag = { change, _ ->
                            if (active) {
                                val c = geometry.center
                                val a0 = atan2(change.previousPosition.y - c.y, change.previousPosition.x - c.x)
                                val a1 = atan2(change.position.y - c.y, change.position.x - c.x)
                                var delta = Math.toDegrees((a1 - a0).toDouble()).toFloat()
                                if (delta > 180f) delta -= 360f
                                if (delta < -180f) delta += 360f
                                change.consume()
                                scrubCallback.value(delta)
                            }
                        },
                    )
                },
        ) {
            val s = skinState.value
            val w = size.width
            val h = size.height
            val wide = w / h >= 1.25f

            val recordRadius: Float
            val center: Offset
            if (wide) {
                recordRadius = h * 0.39f
                center = Offset(h * 0.52f, h * 0.52f)
            } else {
                recordRadius = min(w * 0.375f, h * 0.38f)
                center = Offset(w * 0.45f, h * 0.53f)
            }
            val platterRadius = recordRadius * 1.06f
            val pivot = center + Offset(recordRadius * ARM_PIVOT_X, recordRadius * ARM_PIVOT_Y)
            geometry.center = center
            geometry.recordRadius = recordRadius
            geometry.pivot = pivot

            val sheen = 32f + motion.tiltX * 14f

            // Progress ring around the platter
            drawArc(
                color = s.accent.copy(alpha = 0.18f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = center - Offset(platterRadius * 1.045f, platterRadius * 1.045f),
                size = Size(platterRadius * 2.09f, platterRadius * 2.09f),
                style = Stroke(width = recordRadius * 0.012f),
            )
            drawArc(
                color = s.accent,
                startAngle = -90f,
                sweepAngle = 360f * motion.progress,
                useCenter = false,
                topLeft = center - Offset(platterRadius * 1.045f, platterRadius * 1.045f),
                size = Size(platterRadius * 2.09f, platterRadius * 2.09f),
                style = Stroke(width = recordRadius * 0.014f, cap = StrokeCap.Round),
            )

            drawPlatter(center, platterRadius, motion.rotation, s)
            drawVinyl(
                center = center,
                radius = recordRadius,
                rotation = motion.rotation,
                art = art,
                labelColor = s.label,
                accent = s.accent,
                sheenAngle = sheen,
            )
            drawTonearm(pivot, recordRadius, motion.armAngle, motion.armLift, s)

            // Speed and power lamps on the plinth
            val lampY = h * 0.92f
            val lampX = if (wide) h * 0.08f else w * 0.06f
            val lit = motion.velocity > 20f
            drawCircle(if (lit) s.accent else s.accent.copy(alpha = 0.2f), h * 0.012f, Offset(lampX, lampY))
            if (lit) drawCircle(s.accent.copy(alpha = 0.25f), h * 0.028f, Offset(lampX, lampY))

            if (wide) {
                val left = center.x + recordRadius * 1.62f
                val right = w - h * 0.06f
                val available = right - left
                if (available > h * 0.25f) {
                    val meterW = min(available, h * 0.62f)
                    val meterH = meterW * 0.42f
                    val x = left + (available - meterW) / 2f
                    drawVuMeter(Rect(Offset(x, h * 0.10f), Size(meterW, meterH)), motion.vuLeft, s, lit)
                    drawVuMeter(Rect(Offset(x, h * 0.10f + meterH * 1.18f), Size(meterW, meterH)), motion.vuRight, s, lit)
                }
            }
        }
    }
}

private fun buildGrain(size: Size, texture: PlinthTexture): Path? {
    val path = Path()
    when (texture) {
        PlinthTexture.BRUSHED -> {
            var y = 2f
            while (y < size.height) {
                path.moveTo(0f, y)
                path.lineTo(size.width, y)
                y += 5f
            }
        }
        PlinthTexture.WOOD -> {
            var y = 6f
            var i = 0
            while (y < size.height) {
                path.moveTo(0f, y)
                var x = 0f
                while (x <= size.width) {
                    val wobble = sin((x / size.width) * 6.28f * (1.5f + (i % 3)) + i) * 6f
                    path.lineTo(x, y + wobble)
                    x += 24f
                }
                y += 9f + (i % 4) * 3f
                i++
            }
        }
        PlinthTexture.MATTE -> return null
    }
    return path
}

/** Two small meters for compact layouts. */
@Composable
fun VuStrip(modifier: Modifier, skin: Skin, motion: DeckMotion) {
    Canvas(modifier) {
        val gap = size.width * 0.04f
        val meterW = (size.width - gap) / 2f
        val lit = motion.velocity > 20f
        drawVuMeter(Rect(Offset(0f, 0f), Size(meterW, size.height)), motion.vuLeft, skin, lit)
        drawVuMeter(Rect(Offset(meterW + gap, 0f), Size(meterW, size.height)), motion.vuRight, skin, lit)
    }
}
