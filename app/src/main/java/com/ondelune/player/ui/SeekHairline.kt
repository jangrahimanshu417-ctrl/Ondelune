package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * A thin seek hairline: always faintly there (line about 25%, times about 35%), it brightens to full
 * on touch with a 2 dp line, a small glowing thumb and a live preview time. It seeks on release.
 * The touch target is at least 44 dp tall. Colours are the skin's panel colours, so it reads everywhere.
 */
@Composable
fun SeekHairline(state: AppState, modifier: Modifier = Modifier, slim: Boolean = false) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val active = remember { Animatable(0f) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val motion = state.motion
    val now = state.now
    val pal = skin.spec.palette
    val lineColor = pal.sheetText
    val accent = pal.sheetAccent
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Box(
        modifier
            .heightIn(min = 44.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val dur = now.durationMs
                    if (dur <= 0L) return@awaitEachGesture
                    down.consume()
                    val pad = (if (slim) 34.dp else 46.dp).toPx()
                    val span = (size.width - pad * 2f).coerceAtLeast(1f)
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    scope.launch { active.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
                    drag = ((down.position.x - pad) / span).coerceIn(0f, 1f)
                    while (true) {
                        val event = awaitPointerEvent()
                        val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                        drag = ((ch.position.x - pad) / span).coerceIn(0f, 1f)
                    }
                    val target = drag
                    if (target != null) state.seekTo((target * dur).toLong())
                    drag = null
                    scope.launch { active.animateTo(0f, tween(180, easing = FastOutSlowInEasing)) }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val a = active.value
            val dur = now.durationMs
            val pos = drag?.let { (it * dur).toLong() } ?: motion.positionMs
            val frac = if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            val pad = (if (slim) 34.dp else 46.dp).toPx()
            val y = size.height / 2f
            val x0 = pad
            val x1 = size.width - pad
            val x = x0 + (x1 - x0) * frac
            val stroke = (1.dp.toPx() + 1.dp.toPx() * a)
            val lineAlpha = 0.25f + 0.75f * a
            drawLine(lineColor.copy(alpha = lineAlpha * 0.55f), Offset(x0, y), Offset(x1, y), stroke, cap = StrokeCap.Round)
            drawLine(lineColor.copy(alpha = lineAlpha), Offset(x0, y), Offset(x, y), stroke, cap = StrokeCap.Round)
            if (a > 0.01f) {
                drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.45f * a), Color.Transparent), Offset(x, y), 14.dp.toPx()), 14.dp.toPx(), Offset(x, y))
                drawCircle(accent.copy(alpha = a), 4.5.dp.toPx(), Offset(x, y))
            }
            val textAlpha = 0.35f + 0.65f * a
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                paint.typeface = skin.canvasDisplay
                paint.textSize = (if (slim) 10.sp else 11.sp).toPx()
                paint.letterSpacing = 0.06f
                paint.color = lineColor.copy(alpha = textAlpha).toArgb()
                val base = y + paint.textSize * 0.36f
                paint.textAlign = android.graphics.Paint.Align.RIGHT
                nc.drawText(formatTime(pos), x0 - 8.dp.toPx(), base, paint)
                paint.textAlign = android.graphics.Paint.Align.LEFT
                nc.drawText("−" + formatTime((dur - pos).coerceAtLeast(0L)), x1 + 8.dp.toPx(), base, paint)
                val d = drag
                if (d != null && a > 0.05f) {
                    // Live preview above the thumb while dragging.
                    paint.textAlign = android.graphics.Paint.Align.CENTER
                    paint.color = accent.copy(alpha = a).toArgb()
                    nc.drawText(formatTime(pos), x, y - 12.dp.toPx(), paint)
                }
            }
        }
    }
}
