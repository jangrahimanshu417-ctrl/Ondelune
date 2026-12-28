package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val SEEK_INSET = 0.06f
private const val SEEK_ANIM_MS = 180

/** A time label that is formatted again only when its whole second changes. */
private class TimeLabel(private val prefix: String) {
    private var key = Long.MIN_VALUE
    private var text = ""

    fun of(ms: Long): String {
        val k = ms.coerceAtLeast(0L) / 1000L
        if (k != key) {
            key = k
            text = prefix + formatTime(ms)
        }
        return text
    }
}

/**
 * The seek line. At rest: a 1 px line in the panel text colour at about 22%, the played part in the accent
 * at about 45%, no thumb, and tiny elapsed / remaining times just above each end (body font, 10 sp, about
 * 30%, tabular figures). On touch, over about 180 ms with ease-out: the line grows to 2 dp at full opacity
 * with a soft accent glow on the played part, an 8 dp thumb fades in, the times come to full opacity and a
 * preview time floats above the thumb while dragging; a haptic tick on grab. It seeks on release, and a tap
 * anywhere on the line seeks there.
 *
 * The whole box (give it 44 dp of height) is the touch target, with the line through its middle (or at
 * [lineFromTop]) and 6% insets at each end. Only taps and horizontal drags are taken: a vertical swipe
 * that starts here is reported through [onVerticalSwipe] (up = true, and where it started) so the screen
 * can do what it would have done.
 */
@Composable
fun SeekLine(
    state: AppState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    lineFromTop: Dp? = null,
    rest: Float = 0.22f, // 2.0.1: the line's strength at rest (the unfolded seam uses a clearer line)
    onVerticalSwipe: ((up: Boolean, startY: Float) -> Unit)? = null,
) {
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
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum" }
    }
    // v2.2.0 final2: the times redraw every frame while playing; String.format only when the second changes.
    val elapsedLabel = remember { TimeLabel("") }
    val remainLabel = remember { TimeLabel("−") }
    val previewLabel = remember { TimeLabel("") }
    val swipe by rememberUpdatedState(onVerticalSwipe)
    val on by rememberUpdatedState(enabled)
    Box(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val dur = now.durationMs
                // 2.16.0: remember the song under the finger; a track change during the hold cancels the seek
                val startId = now.mediaId
                val startIndex = now.index
                if (!on) return@awaitEachGesture
                val pad = size.width * SEEK_INSET
                val span = (size.width - pad * 2f).coerceAtLeast(1f)
                fun fraction(x: Float): Float = ((x - pad) / span).coerceIn(0f, 1f)
                val slop = viewConfiguration.touchSlop
                var horizontal = false
                var vertical = false
                var lastY = down.position.y
                if (dur > 0L) {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    scope.launch { active.animateTo(1f, tween(SEEK_ANIM_MS, easing = LinearOutSlowInEasing)) }
                    drag = fraction(down.position.x)
                }
                while (true) {
                    val event = awaitPointerEvent()
                    val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) {
                        // A tap seeks where it landed; a horizontal drag seeks on release.
                        // v2.2.0 final2: a cancelled touch (system back swipe, fold) arrives as a consumed "up"; it must not seek (it restarted the song from the edge).
                        if (!vertical && dur > 0L && !ch.isConsumed) {
                            ch.consume()
                            val target = drag
                            val sameSong = now.mediaId == startId && now.index == startIndex
                            val endDur = now.durationMs.takeIf { it > 0L } ?: dur
                            if (target != null && sameSong) state.seekTo((target * endDur).toLong())
                        }
                        break
                    }
                    lastY = ch.position.y
                    val dx = ch.position.x - down.position.x
                    val dy = ch.position.y - down.position.y
                    if (!horizontal && !vertical) {
                        if (abs(dy) > slop && abs(dy) > abs(dx)) {
                            vertical = true
                            drag = null
                            scope.launch { active.animateTo(0f, tween(SEEK_ANIM_MS, easing = LinearOutSlowInEasing)) }
                        } else if (abs(dx) > slop) {
                            horizontal = true
                        }
                    }
                    if (vertical) continue
                    if (dur > 0L) {
                        ch.consume()
                        drag = fraction(ch.position.x)
                    }
                }
                if (vertical) {
                    val total = lastY - down.position.y
                    val need = 48.dp.toPx()
                    if (abs(total) > need) swipe?.invoke(total < 0f, down.position.y)
                } else {
                    drag = null
                    scope.launch { active.animateTo(0f, tween(SEEK_ANIM_MS, easing = LinearOutSlowInEasing)) }
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val a = active.value
            val dur = now.durationMs
            val pos = drag?.let { (it * dur).toLong() } ?: motion.positionMs
            val frac = if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            val y = lineFromTop?.toPx() ?: (size.height / 2f)
            val x0 = size.width * SEEK_INSET
            val x1 = size.width - x0
            val x = x0 + (x1 - x0) * frac
            val restW = if (rest > 0.3f) 1.6f else 1f
            val stroke = restW + (2.dp.toPx() - restW).coerceAtLeast(0f) * a
            drawLine(lineColor.copy(alpha = rest + (1f - rest) * a), Offset(x0, y), Offset(x1, y), stroke, cap = StrokeCap.Round)
            if (a > 0.01f && x > x0) {
                // A soft accent glow under the played part.
                drawLine(accent.copy(alpha = 0.10f * a), Offset(x0, y), Offset(x, y), 10.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent.copy(alpha = 0.18f * a), Offset(x0, y), Offset(x, y), 5.dp.toPx(), cap = StrokeCap.Round)
            }
            if (x > x0) drawLine(accent.copy(alpha = 0.45f + 0.55f * a), Offset(x0, y), Offset(x, y), stroke, cap = StrokeCap.Round)
            if (a > 0.01f) drawCircle(accent.copy(alpha = a), 4.dp.toPx(), Offset(x, y))
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                paint.typeface = skin.canvasBody
                paint.textSize = 10.sp.toPx()
                paint.letterSpacing = 0.04f
                paint.color = lineColor.copy(alpha = 0.30f + 0.70f * a).toArgb()
                val base = y - 6.dp.toPx()
                paint.textAlign = android.graphics.Paint.Align.LEFT
                nc.drawText(elapsedLabel.of(pos), x0, base, paint)
                paint.textAlign = android.graphics.Paint.Align.RIGHT
                nc.drawText(remainLabel.of((dur - pos).coerceAtLeast(0L)), x1, base, paint)
                if (drag != null && a > 0.05f) {
                    paint.textAlign = android.graphics.Paint.Align.CENTER
                    paint.textSize = 11.sp.toPx()
                    paint.color = accent.copy(alpha = a).toArgb()
                    // v2.2.0 polish: measure the real label (an hour-long track's "1:02:03" was clipped at the ends) and never let the clamp invert.
                    val preview = previewLabel.of(pos)
                    val half = (paint.measureText(preview) / 2f).coerceAtMost(size.width / 2f)
                    nc.drawText(preview, x.coerceIn(half, size.width - half), y - 16.dp.toPx(), paint)
                }
            }
        }
    }
}
