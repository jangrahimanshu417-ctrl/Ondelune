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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
fun TransportButton(style: String, glyph: Glyph, size: Dp, glow: Boolean = false, night: () -> Float = { 0f }, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    // v2.11.0 F3: the room's own button art, when it has it.
    val artName = skin.spec.transportArt[
        when (glyph) {
            Glyph.PREV -> "prev"
            Glyph.NEXT -> "next"
            Glyph.PAUSE -> "pause"
            else -> "play"
        },
    ]
    val px = with(LocalDensity.current) { size.toPx() }.roundToInt().coerceIn(64, 512)
    val art = rememberSkinImage(skin.spec.id, artName, px, px)
    val hasArt = art?.isAlive() == true
    var pressed by remember { mutableStateOf(false) }
    val cb by rememberUpdatedState(onClick)
    // 2.15.0: a named button with a click action, so TalkBack and Voice Access can operate the transport.
    val label = when (glyph) {
        Glyph.PLAY -> "Play"
        Glyph.PAUSE -> "Pause"
        Glyph.PREV -> "Previous"
        Glyph.NEXT -> "Next"
        else -> glyph.name.lowercase().replaceFirstChar { it.uppercase() }
    }
    Canvas(
        Modifier
            .size(size)
            .semantics {
                role = Role.Button
                contentDescription = label
                this.onClick(label = label) {
                    view.haptic(HapticFeedbackConstants.CONFIRM)
                    SoundFx.play(SoundFx.Kind.CLICK)
                    cb()
                    true
                }
            }
            .graphicsLayer {
                val s = if (pressed) 0.93f else 1f
                scaleX = s
                scaleY = s
                // v2.11.0 F3: the light blends with the button art only (offscreen just for art plates: it clips to the button).
                compositingStrategy = if (hasArt) CompositingStrategy.Offscreen else CompositingStrategy.Auto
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
        val img = art?.takeIf { it.isAlive() }
        if (img != null) drawTransportArt(img, glow, night(), skin) else drawTransport(style, glyph, glow, skin)
    }
}

/**
 * v2.11.0 F3: an art-plate button lit by the room. The plate itself never fades or darkens: by day a cool crisp
 * highlight, at dusk a rosy sheen, at night warm lamp glints, each laid over the metal and enamel the art shows.
 */
private fun DrawScope.drawTransportArt(img: ImageBitmap, glow: Boolean, n: Float, skin: SkinUi) {
    val c = Offset(size.width / 2f, size.height / 2f)
    // Smaller than the code styles' plate, so the shadow and the glow stay inside the (offscreen) button.
    val r = size.minDimension / 2f * 0.84f
    val dusk = Evening.duskAlpha(n) * (1f - Evening.nightAlpha(n))
    val lit = Evening.nightAlpha(n)
    val day = (1f - dusk - lit).coerceIn(0f, 1f)
    // A soft contact shadow on the panel (the same in every light).
    drawCircle(
        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.38f), Color.Transparent), c + Offset(0f, r * 0.08f), r * 1.08f),
        r * 1.08f,
        c + Offset(0f, r * 0.08f),
    )
    if (glow) drawCircle(Brush.radialGradient(listOf(skin.glow.copy(alpha = 0.30f), Color.Transparent), c, r * 1.18f), r * 1.18f, c)
    val side = (r * 2f).roundToInt()
    drawImage(img, dstOffset = IntOffset((c.x - r).roundToInt(), (c.y - r).roundToInt()), dstSize = IntSize(side, side))
    // The room's light, over the art only (a circle the size of the plate).
    if (day > 0.01f) {
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFFF4F8FF).copy(alpha = 0.22f * day), Color.Transparent), c + Offset(-r * 0.35f, -r * 0.42f), r * 0.9f),
            r,
            c,
            blendMode = BlendMode.Screen,
        )
    }
    if (dusk > 0.01f) {
        drawCircle(Color(0xFFFF9C72).copy(alpha = 0.16f * dusk), r, c, blendMode = BlendMode.Overlay)
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFFFFC9A0).copy(alpha = 0.22f * dusk), Color.Transparent), c + Offset(r * 0.35f, -r * 0.35f), r * 0.85f),
            r,
            c,
            blendMode = BlendMode.Screen,
        )
    }
    if (lit > 0.01f) {
        drawCircle(Color(0xFFFFB45C).copy(alpha = 0.20f * lit), r, c, blendMode = BlendMode.Overlay)
        // The lamp's glint, small and warm, up to the left.
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFFFFE2A8).copy(alpha = 0.45f * lit), Color.Transparent), c + Offset(-r * 0.42f, -r * 0.48f), r * 0.42f),
            r,
            c,
            blendMode = BlendMode.Screen,
        )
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
fun TransportRow(
    style: String,
    isPlaying: Boolean,
    big: Boolean,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    mainSize: Dp? = null,
    night: () -> Float = { 0f },
) {
    val main = mainSize ?: if (big) 74.dp else 64.dp
    val small = main * 0.78f
    val gap = if (style == "line-glyph") main * 0.54f else main * 0.35f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        TransportButton(style, Glyph.PREV, small, night = night, onClick = onPrev)
        Spacer(Modifier.width(gap))
        TransportButton(style, if (isPlaying) Glyph.PAUSE else Glyph.PLAY, main, glow = isPlaying, night = night, onClick = onPlayPause)
        Spacer(Modifier.width(gap))
        TransportButton(style, Glyph.NEXT, small, night = night, onClick = onNext)
    }
}

fun crescentPath(c: Offset, r: Float): Path = Path().apply {
    moveTo(c.x + r * 0.25f, c.y - r)
    cubicTo(c.x - r * 1.3f, c.y - r * 0.8f, c.x - r * 1.3f, c.y + r * 0.8f, c.x + r * 0.25f, c.y + r)
    cubicTo(c.x - r * 0.6f, c.y + r * 0.45f, c.x - r * 0.6f, c.y - r * 0.45f, c.x + r * 0.25f, c.y - r)
    close()
}
