package com.ondelune.player.ui

import android.media.AudioManager
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.SoundFx
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** One transport button in the skin's style: gold-coin, chrome-round, rubber-pad, brass-ornate or line-glyph. */
@Composable
fun TransportButton(style: String, glyph: Glyph, size: Dp, glow: Boolean = false, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val cb by rememberUpdatedState(onClick)
    Canvas(
        Modifier
            .size(size)
            .graphicsLayer {
                val s = if (pressed) 0.93f else 1f
                scaleX = s
                scaleY = s
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        SoundFx.play(SoundFx.Kind.CLICK)
                        cb()
                    },
                )
            },
    ) {
        drawTransport(style, glyph, glow, skin)
    }
}

private fun DrawScope.drawTransport(style: String, glyph: Glyph, glow: Boolean, skin: SkinUi) {
    val c = Offset(size.width / 2, size.height / 2)
    val r = size.minDimension / 2f * 0.94f
    when (style) {
        "line-glyph" -> {
            translate(size.width * 0.2f, size.height * 0.2f) {
                val inner = Size(size.width * 0.6f, size.height * 0.6f)
                drawGlyphIn(inner, glyph, if (glow) skin.accentBright else skin.accent, 1.3f * density)
            }
        }
        "rubber-pad" -> {
            drawRoundRect(Color.Black.copy(alpha = 0.5f), Offset(c.x - r + 2f, c.y - r + 5f), Size(r * 2, r * 2), androidx.compose.ui.geometry.CornerRadius(r * 0.28f))
            drawRoundRect(
                Brush.verticalGradient(listOf(Color(0xFF34343A), Color(0xFF16161A)), c.y - r, c.y + r),
                Offset(c.x - r, c.y - r), Size(r * 2, r * 2), androidx.compose.ui.geometry.CornerRadius(r * 0.28f),
            )
            drawRoundRect(Color.White.copy(alpha = 0.07f), Offset(c.x - r, c.y - r), Size(r * 2, r * 2), androidx.compose.ui.geometry.CornerRadius(r * 0.28f), style = Stroke(1.5f))
            if (glow) drawCircle(skin.accent.copy(alpha = 0.25f), r * 0.9f, c)
            glyphCentered(glyph, skin.accent, r, c, 2.2f * density)
        }
        else -> {
            val metal = when (style) {
                "chrome-round" -> metalFor("chrome")
                "brass-ornate" -> metalFor("brass")
                else -> Metal(skin.accent.shade(0.55f), skin.accent, skin.accentBright, Color(0xFFFFF5DA))
            }
            drawCircle(Color.Black.copy(alpha = 0.55f), r, c + Offset(r * 0.04f, r * 0.12f))
            if (glow) drawCircle(skin.glow.copy(alpha = 0.18f), r * 1.12f, c)
            drawCircle(Brush.radialGradient(listOf(metal.light, metal.mid, metal.dark), c - Offset(r * 0.35f, r * 0.45f), r * 1.7f), r, c)
            // Brushed rings
            var rr = r * 0.2f
            var i = 0
            while (rr < r * 0.92f) {
                drawCircle(if (i % 2 == 0) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f), rr, c, style = Stroke(1f))
                rr += r * 0.045f
                i++
            }
            drawCircle(metal.light.copy(alpha = 0.7f), r * 0.98f, c, style = Stroke(r * 0.035f))
            drawCircle(metal.dark.copy(alpha = 0.6f), r * 0.86f, c, style = Stroke(r * 0.02f))
            if (style == "brass-ornate") {
                for (k in 0 until 24) {
                    val a = 2 * PI * k / 24
                    drawCircle(metal.light, r * 0.03f, c + Offset((cos(a) * r * 0.92f).toFloat(), (sin(a) * r * 0.92f).toFloat()))
                }
            }
            val ink = if (style == "chrome-round") Color(0xFF2A2C30) else metal.dark.shade(0.55f)
            glyphCentered(glyph, Color.White.copy(alpha = 0.35f), r, c + Offset(0f, 1.2f), 2.6f * density)
            glyphCentered(glyph, ink, r, c, 2.6f * density)
        }
    }
}

private fun DrawScope.glyphCentered(glyph: Glyph, color: Color, r: Float, c: Offset, stroke: Float) {
    val box = r * 0.78f
    translate(c.x - box / 2, c.y - box / 2) {
        drawGlyphIn(Size(box, box), glyph, color, stroke)
    }
}

/** Draws a glyph into a box of [box] size at the current origin. */
fun DrawScope.drawGlyphIn(box: Size, glyph: Glyph, color: Color, stroke: Float) {
    val w = box.width
    val h = box.height
    when (glyph) {
        Glyph.PLAY -> {
            val p = Path().apply { moveTo(w * 0.28f, h * 0.14f); lineTo(w * 0.86f, h * 0.5f); lineTo(w * 0.28f, h * 0.86f); close() }
            drawPath(p, color, style = Stroke(stroke, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        Glyph.PAUSE -> {
            drawLine(color, Offset(w * 0.36f, h * 0.12f), Offset(w * 0.36f, h * 0.88f), stroke, StrokeCap.Round)
            drawLine(color, Offset(w * 0.64f, h * 0.12f), Offset(w * 0.64f, h * 0.88f), stroke, StrokeCap.Round)
        }
        Glyph.PREV, Glyph.NEXT -> {
            val flip = glyph == Glyph.NEXT
            fun x(v: Float) = if (flip) w - v else v
            drawLine(color, Offset(x(w * 0.18f), h * 0.2f), Offset(x(w * 0.18f), h * 0.8f), stroke, StrokeCap.Round)
            val p = Path().apply { moveTo(x(w * 0.82f), h * 0.2f); lineTo(x(w * 0.32f), h * 0.5f); lineTo(x(w * 0.82f), h * 0.8f); close() }
            drawPath(p, color, style = Stroke(stroke, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        else -> Unit
    }
}

@Composable
fun TransportRow(style: String, isPlaying: Boolean, big: Boolean, onPrev: () -> Unit, onPlayPause: () -> Unit, onNext: () -> Unit) {
    val small = if (big) 58.dp else 50.dp
    val main = if (big) 74.dp else 64.dp
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        TransportButton(style, Glyph.PREV, small, onClick = onPrev)
        Spacer(Modifier.width(if (style == "line-glyph") 40.dp else 26.dp))
        TransportButton(style, if (isPlaying) Glyph.PAUSE else Glyph.PLAY, main, glow = isPlaying, onClick = onPlayPause)
        Spacer(Modifier.width(if (style == "line-glyph") 40.dp else 26.dp))
        TransportButton(style, Glyph.NEXT, small, onClick = onNext)
    }
}

fun crescentPath(c: Offset, r: Float): Path = Path().apply {
    moveTo(c.x + r * 0.25f, c.y - r)
    cubicTo(c.x - r * 1.3f, c.y - r * 0.8f, c.x - r * 1.3f, c.y + r * 0.8f, c.x + r * 0.25f, c.y + r)
    cubicTo(c.x - r * 0.6f, c.y + r * 0.45f, c.x - r * 0.6f, c.y - r * 0.45f, c.x + r * 0.25f, c.y - r)
    close()
}

/** Hairline media volume with a crescent-moon thumb, or a quiet hint in bit-perfect mode. */
@Composable
fun VolumeLine(bitPerfect: Boolean, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    if (bitPerfect) {
        Box(modifier.height(36.dp), contentAlignment = Alignment.Center) {
            Text(
                "Set the level on your DAC",
                color = skin.accent.copy(alpha = 0.8f),
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 15.sp,
                letterSpacing = 0.6.sp,
            )
        }
        return
    }
    val context = LocalContext.current
    val view = LocalView.current
    val am = remember { context.getSystemService(AudioManager::class.java) }
    val maxVol = remember { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15 }
    var frac by remember { mutableFloatStateOf((am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0) / maxVol.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1200)
            if (!dragging) frac = (am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0) / maxVol.toFloat()
        }
    }
    fun set(f: Float) {
        if (f.isNaN()) return
        val newStep = (f.coerceIn(0f, 1f) * maxVol).roundToInt()
        val old = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: newStep
        if (newStep != old) {
            runCatching { am?.setStreamVolume(AudioManager.STREAM_MUSIC, newStep, 0) }
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
        }
        frac = f.coerceIn(0f, 1f)
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(Unit) {
                detectTapGestures { p -> set(p.x / size.width) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    set(change.position.x / size.width)
                }
            },
    ) {
        val y = size.height / 2
        val x = size.width * frac
        drawLine(
            Brush.horizontalGradient(listOf(Color.Transparent, skin.accentBright), 0f, size.width * 0.15f),
            Offset(0f, y), Offset(x, y), 1.2f * density,
        )
        drawLine(
            Brush.horizontalGradient(listOf(skin.accent.copy(alpha = 0.35f), Color.Transparent), size.width * 0.85f, size.width),
            Offset(x, y), Offset(size.width, y), 0.8f * density,
        )
        val r = 7f * density
        drawCircle(skin.glow.copy(alpha = 0.15f), r * 1.8f, Offset(x, y))
        drawPath(crescentPath(Offset(x, y), r), skin.accentBright)
    }
}
