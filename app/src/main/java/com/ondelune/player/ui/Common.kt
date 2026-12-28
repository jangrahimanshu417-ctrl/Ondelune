package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding // v2.3.0 R6
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.library.Track
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

fun View.haptic(kind: Int = HapticFeedbackConstants.CLOCK_TICK) {
    if (Prefs.haptics) Haptics.play(context, kind)
}

/** A tap without ripple, keeping the latest callback. */
fun Modifier.tap(onClick: () -> Unit): Modifier = composed {
    val cb by rememberUpdatedState(onClick)
    pointerInput(Unit) { detectTapGestures(onTap = { cb() }) }
}

fun Modifier.tapAndHold(onTap: () -> Unit, onLongPress: () -> Unit): Modifier = composed {
    val tapCb by rememberUpdatedState(onTap)
    val holdCb by rememberUpdatedState(onLongPress)
    pointerInput(Unit) { detectTapGestures(onTap = { tapCb() }, onLongPress = { holdCb() }) }
}

fun formatTime(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private val placeholderPalettes = listOf(
    listOf(Color(0xFF1F2F5F), Color(0xFF0A0F22)),
    listOf(Color(0xFF6B1E2E), Color(0xFF1C0A10)),
    listOf(Color(0xFF8C5A1F), Color(0xFF24150A)),
    listOf(Color(0xFF1F4E5F), Color(0xFF0A161C)),
    listOf(Color(0xFF4A3B6B), Color(0xFF14101E)),
    listOf(Color(0xFF2F5D3A), Color(0xFF0C1A10)),
)

fun placeholderBrush(seed: String): Brush {
    val palette = placeholderPalettes[Math.floorMod(seed.hashCode(), placeholderPalettes.size)]
    return Brush.linearGradient(palette)
}

@Composable
fun SmallCaps(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: TextUnit = 11.sp,
    spacing: TextUnit = 2.6.sp,
) {
    val skin = LocalSkin.current
    Text(
        text.uppercase(),
        color = color,
        fontSize = size,
        letterSpacing = spacing,
        fontFamily = skin.body,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun Hairline(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            brush = Brush.horizontalGradient(listOf(Color.Transparent, color, color, Color.Transparent)),
            start = Offset(0f, size.height / 2),
            end = Offset(size.width, size.height / 2),
            strokeWidth = 1f,
        )
    }
}

enum class Glyph { PLAY, PAUSE, PREV, NEXT, HEART, HEART_FILLED, PLUS, SEARCH, CLOSE, QUEUE, BACK, MOON, MORE, CHECK, DRAG, TRASH, FOLDER }

/** Thin line-art glyphs drawn to fill the current draw area. */
fun DrawScope.drawGlyph(glyph: Glyph, color: Color, strokeWidth: Float) {
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        Glyph.PLAY -> {
            val p = Path().apply {
                moveTo(w * 0.28f, h * 0.16f); lineTo(w * 0.84f, h * 0.5f); lineTo(w * 0.28f, h * 0.84f); close()
            }
            drawPath(p, color, style = stroke)
        }
        Glyph.PAUSE -> {
            drawLine(color, Offset(w * 0.36f, h * 0.14f), Offset(w * 0.36f, h * 0.86f), strokeWidth, StrokeCap.Round)
            drawLine(color, Offset(w * 0.64f, h * 0.14f), Offset(w * 0.64f, h * 0.86f), strokeWidth, StrokeCap.Round)
        }
        Glyph.PREV, Glyph.NEXT -> {
            val flip = glyph == Glyph.NEXT
            fun x(v: Float) = if (flip) w - v else v
            drawLine(color, Offset(x(w * 0.2f), h * 0.2f), Offset(x(w * 0.2f), h * 0.8f), strokeWidth, StrokeCap.Round)
            val p = Path().apply {
                moveTo(x(w * 0.8f), h * 0.22f); lineTo(x(w * 0.34f), h * 0.5f); lineTo(x(w * 0.8f), h * 0.78f); close()
            }
            drawPath(p, color, style = stroke)
        }
        Glyph.HEART, Glyph.HEART_FILLED -> {
            val p = Path().apply {
                moveTo(w * 0.5f, h * 0.86f)
                cubicTo(w * 0.1f, h * 0.6f, w * 0.02f, h * 0.3f, w * 0.26f, h * 0.18f)
                cubicTo(w * 0.4f, h * 0.12f, w * 0.48f, h * 0.22f, w * 0.5f, h * 0.3f)
                cubicTo(w * 0.52f, h * 0.22f, w * 0.6f, h * 0.12f, w * 0.74f, h * 0.18f)
                cubicTo(w * 0.98f, h * 0.3f, w * 0.9f, h * 0.6f, w * 0.5f, h * 0.86f)
                close()
            }
            if (glyph == Glyph.HEART_FILLED) drawPath(p, color) else drawPath(p, color, style = stroke)
        }
        Glyph.PLUS -> {
            drawLine(color, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.82f), strokeWidth, StrokeCap.Round)
            drawLine(color, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), strokeWidth, StrokeCap.Round)
        }
        Glyph.SEARCH -> {
            drawCircle(color, w * 0.26f, Offset(w * 0.43f, h * 0.43f), style = stroke)
            drawLine(color, Offset(w * 0.62f, h * 0.62f), Offset(w * 0.86f, h * 0.86f), strokeWidth, StrokeCap.Round)
        }
        Glyph.CLOSE -> {
            drawLine(color, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), strokeWidth, StrokeCap.Round)
            drawLine(color, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), strokeWidth, StrokeCap.Round)
        }
        Glyph.QUEUE -> {
            for (i in 0 until 3) {
                val y = h * (0.26f + 0.24f * i)
                drawLine(color, Offset(w * 0.18f, y), Offset(w * 0.82f, y), strokeWidth, StrokeCap.Round)
            }
        }
        Glyph.BACK -> {
            val p = Path().apply { moveTo(w * 0.62f, h * 0.18f); lineTo(w * 0.3f, h * 0.5f); lineTo(w * 0.62f, h * 0.82f) }
            drawPath(p, color, style = stroke)
        }
        Glyph.MOON -> {
            val p = Path().apply {
                moveTo(w * 0.62f, h * 0.12f)
                cubicTo(w * 0.18f, h * 0.18f, w * 0.14f, h * 0.84f, w * 0.62f, h * 0.88f)
                cubicTo(w * 0.36f, h * 0.7f, w * 0.36f, h * 0.3f, w * 0.62f, h * 0.12f)
                close()
            }
            drawPath(p, color)
        }
        Glyph.MORE -> {
            for (i in 0 until 3) drawCircle(color, strokeWidth * 0.9f, Offset(w * (0.26f + 0.24f * i), h * 0.5f))
        }
        Glyph.CHECK -> {
            val p = Path().apply { moveTo(w * 0.2f, h * 0.52f); lineTo(w * 0.42f, h * 0.74f); lineTo(w * 0.82f, h * 0.28f) }
            drawPath(p, color, style = stroke)
        }
        Glyph.DRAG -> {
            for (i in 0 until 2) {
                val y = h * (0.4f + 0.2f * i)
                drawLine(color, Offset(w * 0.24f, y), Offset(w * 0.76f, y), strokeWidth, StrokeCap.Round)
            }
        }
        Glyph.TRASH -> {
            drawLine(color, Offset(w * 0.2f, h * 0.28f), Offset(w * 0.8f, h * 0.28f), strokeWidth, StrokeCap.Round)
            val p = Path().apply { moveTo(w * 0.28f, h * 0.3f); lineTo(w * 0.34f, h * 0.84f); lineTo(w * 0.66f, h * 0.84f); lineTo(w * 0.72f, h * 0.3f) }
            drawPath(p, color, style = stroke)
            drawLine(color, Offset(w * 0.42f, h * 0.16f), Offset(w * 0.58f, h * 0.16f), strokeWidth, StrokeCap.Round)
        }
        Glyph.FOLDER -> {
            val p = Path().apply {
                moveTo(w * 0.14f, h * 0.28f); lineTo(w * 0.4f, h * 0.28f); lineTo(w * 0.48f, h * 0.36f)
                lineTo(w * 0.86f, h * 0.36f); lineTo(w * 0.86f, h * 0.78f); lineTo(w * 0.14f, h * 0.78f); close()
            }
            drawPath(p, color, style = stroke)
        }
    }
}

@Composable
fun GlyphIcon(
    glyph: Glyph,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    strokeDp: Dp = 1.4.dp,
    onClick: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val m = if (onClick != null) {
        // v2.3.0 R6: touch box is at least 48 x 48 dp; the glyph itself stays `size`, centred.
        val touch = if (size + 20.dp < 48.dp) 48.dp else size + 20.dp
        modifier.size(touch).tap {
            view.haptic()
            onClick()
        }
    } else {
        modifier.size(size)
    }
    Box(m, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) { drawGlyph(glyph, color, strokeDp.toPx()) }
    }
}

/** A smoked-glass panel that slides up from the bottom. */
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 720.dp,
    heightFraction: Float = 0.88f,
    content: @Composable ColumnScope.() -> Unit,
) {
    val skin = LocalSkin.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * heightFraction).dp
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(tween(260)), exit = fadeOut(tween(260))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .tap { onDismiss() }, // 2.15.0: keeps the latest onDismiss (pointerInput(Unit) kept the first one)
            )
        }
        AnimatedVisibility(
            visible,
            enter = slideInVertically(tween(380)) { it } + fadeIn(tween(300)),
            exit = slideOutVertically(tween(320)) { it } + fadeOut(tween(260)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xF21A1E2A), Color(0xFA07090F))))
                    .border(1.dp, skin.accent.copy(alpha = 0.18f), RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .navigationBarsPadding()
                    .imePadding() // v2.3.0 R6: lift sheet content above the keyboard (no-op without one; overlaps nav-bar inset, not added twice)
                    .padding(horizontal = 22.dp, vertical = 12.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 38.dp, height = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(skin.accent.copy(alpha = 0.45f)),
                )
                Spacer(Modifier.height(12.dp))
                content()
            }
        }
    }
}

@Composable
fun SheetTitle(title: String, subtitle: String? = null) {
    val skin = LocalSkin.current
    Text(title, color = skin.text, fontFamily = skin.display, fontSize = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (subtitle != null) {
        Text(subtitle, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: a long subtitle was cut mid-word
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
fun GoldButton(
    text: String,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val shape = RoundedCornerShape(50)
    RegisterPress(text, enabled, onClick) // v2.9.0 C12: the console's dial can press it
    // v2.10.0 D1: inside the Signature console, the console's own gold button.
    val cs = LocalConsoleSpec.current
    if (cs != null) {
        ConsoleButton(cs, text, modifier, filled, enabled, onClick)
        return
    }
    Box(
        modifier
            .clip(shape)
            .background(if (filled) Brush.verticalGradient(listOf(skin.accentBright, skin.accent)) else SolidColor(Color.White.copy(alpha = 0.04f)))
            .border(1.dp, skin.accent.copy(alpha = if (enabled) 0.7f else 0.25f), shape)
            .tap {
                if (enabled) {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                }
            }
            .padding(horizontal = 18.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (filled) Color(0xFF1A1208) else if (enabled) skin.accentBright else skin.textDim,
            fontFamily = skin.body,
            fontSize = 13.sp,
            letterSpacing = 1.2.sp,
            maxLines = 1,
        )
    }
}

/** A chip used for filters and choices. */
@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = LocalConsoleSpec.current // v2.10.0 D1
    if (cs != null) {
        ConsoleChip(cs, text, selected, modifier, onClick)
        return
    }
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            // v0.7 (A): an elegant gold-outlined pill; the chosen one is lightly gilded.
            .background(if (selected) skin.accent.copy(alpha = 0.20f) else Color.Transparent)
            .border(if (selected) 1.dp else 0.7.dp, if (selected) skin.accentBright.copy(alpha = 0.9f) else skin.accent.copy(alpha = 0.42f), shape)
            .tap(onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(text, color = if (selected) skin.accentBright else skin.text.copy(alpha = 0.7f), fontSize = 12.sp, letterSpacing = 1.3.sp, fontFamily = skin.body, maxLines = 1)
    }
}

/** A metal bat-handle toggle switch. */
@Composable
fun MetalToggle(checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val angle by animateFloatAsState(if (checked) 32f else -32f, tween(220), label = "toggle") // v0.6.2: lever leans RIGHT when on
    RegisterToggle(checked, onChange) // v2.9.0 C12: the console's dial can flip it
    val cs = LocalConsoleSpec.current // v2.10.0 D1: the console's gold switch
    if (cs != null) {
        ConsoleSwitch(cs, checked, modifier, onChange)
        return
    }
    Canvas(
        modifier
            .size(width = 44.dp, height = 44.dp)
            .tap {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                onChange(!checked)
            },
    ) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension * 0.30f
        drawCircle(Brush.radialGradient(listOf(Color(0xFF3A3D44), Color(0xFF111216)), c, r * 1.3f), r * 1.25f, c)
        drawCircle(Color.White.copy(alpha = 0.10f), r * 1.25f, c, style = Stroke(1f))
        drawCircle(Brush.radialGradient(listOf(Color(0xFFE6E8EC), Color(0xFF6B6E75)), c - Offset(r * 0.2f, r * 0.2f), r * 0.7f), r * 0.55f, c)
        rotate(angle, c) {
            drawLine(Color.Black.copy(alpha = 0.4f), c + Offset(2f, 2f), c + Offset(2f, -r * 1.55f), r * 0.32f, StrokeCap.Round)
            drawLine(Color(0xFFB9BDC5), c, c + Offset(0f, -r * 1.6f), r * 0.30f, StrokeCap.Round)
            drawLine(Color.White.copy(alpha = 0.8f), c + Offset(-r * 0.06f, 0f), c + Offset(-r * 0.06f, -r * 1.55f), r * 0.08f, StrokeCap.Round)
            drawCircle(Color(0xFFDADDE2), r * 0.24f, c + Offset(0f, -r * 1.62f))
        }
        // Engraved OFF and ON dots under the lever's two positions; the ON dot glows when on.
        val dotY = c.y + r * 1.45f
        drawCircle(Color.White.copy(alpha = if (checked) 0.10f else 0.35f), r * 0.10f, Offset(c.x - r * 0.95f, dotY))
        drawCircle(if (checked) skin.glow else Color(0xFF2A2A2A), r * 0.16f, Offset(c.x + r * 0.95f, dotY))
    }
}

/** A rotary selector knob; each tap turns it to the next detent. */
@Composable
fun RotaryDial(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    onSelect: (Int) -> Unit,
) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val n = options.size.coerceAtLeast(2)
    val target = -135f + 270f * selected.coerceIn(0, n - 1) / (n - 1)
    val angle by animateFloatAsState(target, tween(240), label = "dial")
    RegisterChoice(options, selected, onSelect) // v2.9.0 C12: the console's dial can turn through it
    val cs = LocalConsoleSpec.current // v2.10.0 D1: the console's gold selector
    if (cs != null) {
        ConsoleSelector(cs, options, selected, modifier, size, onSelect)
        return
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier
                .size(size)
                .tap {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect((selected + 1) % options.size.coerceAtLeast(1))
                },
        ) {
            val c = Offset(this.size.width / 2, this.size.height / 2)
            val r = this.size.minDimension * 0.36f
            for (i in 0 until n) {
                val a = Math.toRadians((-135.0 + 270.0 * i / (n - 1)) - 90.0)
                val p0 = c + Offset((cos(a) * r * 1.18f).toFloat(), (sin(a) * r * 1.18f).toFloat())
                val p1 = c + Offset((cos(a) * r * 1.34f).toFloat(), (sin(a) * r * 1.34f).toFloat())
                drawLine(if (i == selected) skin.accentBright else skin.textDim.copy(alpha = 0.6f), p0, p1, 1.5f, StrokeCap.Round)
            }
            drawCircle(Color.Black.copy(alpha = 0.5f), r * 1.04f, c + Offset(1.5f, 3f))
            drawCircle(Brush.sweepGradient(listOf(Color(0xFF8A8D94), Color(0xFFDDE0E5), Color(0xFF6A6D74), Color(0xFFC9CCD2), Color(0xFF8A8D94)), c), r, c)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF4A4D54), Color(0xFF26282D)), c, r * 0.8f), r * 0.78f, c)
            rotate(angle, c) {
                drawLine(skin.accentBright, c + Offset(0f, -r * 0.2f), c + Offset(0f, -r * 0.7f), r * 0.12f, StrokeCap.Round)
            }
        }
        Text(
            options.getOrElse(selected) { "" },
            color = skin.accentBright,
            fontSize = 11.sp,
            fontFamily = skin.body,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/** Album art in a square sleeve with a soft card-stock sheen. */
@Composable
fun ArtSleeve(albumId: Long?, track: Track?, title: String, modifier: Modifier = Modifier, corner: Dp = 3.dp) {
    // 2.15.0: the shared, memory-bounded, id-guarded sleeve loader (same 384 px decode as before, so the same pixels; a row
    // scrolled away before its decode starts is dropped, and a recycled bitmap is never drawn).
    val art = rememberSleeveArt(albumId, track, 384).image?.takeIf { it.isAlive() }
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .shadow(10.dp, shape)
            .clip(shape)
            .background(placeholderBrush(title)),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (art != null) {
            Image(art, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                title,
                color = Color.White.copy(alpha = 0.85f),
                fontFamily = FontFamily.Serif,
                fontSize = 12.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.16f)))),
        )
    }
}

@Composable
fun TrackRow(
    track: Track,
    modifier: Modifier = Modifier,
    tag: String? = null,
    highlight: Boolean = false,
    showArt: Boolean = true,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val skin = LocalSkin.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .tapAndHold(onClick, onLongPress)
            .padding(vertical = 7.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArt) {
            ArtSleeve(track.albumId, track, track.album, Modifier.size(42.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                color = if (highlight) skin.accentBright else skin.text,
                fontFamily = skin.display,
                fontSize = 17.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${track.artist} · ${track.album}",
                color = skin.textDim,
                fontFamily = skin.body,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (tag != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                tag,
                color = skin.accent,
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                fontFamily = skin.body,
                maxLines = 1,
                modifier = Modifier
                    .border(1.dp, skin.accent.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatTime(track.durationMs), color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
    }
}

/** A plain text field in the skin's colours. */
@Composable
fun FieldText(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    fontSize: TextUnit = 18.sp,
    hand: Boolean = false,
    onDone: (() -> Unit)? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val skin = LocalSkin.current
    val m = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier
    Box(m, contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) {
            Text(placeholder, color = skin.textDim.copy(alpha = 0.7f), fontSize = fontSize, fontFamily = if (hand) skin.hand else skin.displayItalic, fontStyle = if (hand) FontStyle.Normal else FontStyle.Italic, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = skin.text, fontSize = fontSize, fontFamily = if (hand) skin.hand else skin.display),
            cursorBrush = SolidColor(skin.accentBright),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A small engraved label used on the rear panel. */
@Composable
fun Engraved(text: String, modifier: Modifier = Modifier, size: TextUnit = 10.sp) {
    Box(modifier) {
        Text(text.uppercase(), color = Color.Black.copy(alpha = 0.6f), fontSize = size, letterSpacing = 2.4.sp, modifier = Modifier.padding(top = 1.dp), maxLines = 1)
        Text(text.uppercase(), color = Color(0xFFB8BCC4).copy(alpha = 0.75f), fontSize = size, letterSpacing = 2.4.sp, maxLines = 1)
    }
}

@Composable
fun BoxScope.Toast(text: String?) {
    val skin = LocalSkin.current
    // v2.2.0 final2: keep the last words while it fades out (it shrank to an empty pill for the 500 ms fade)
    val last = remember { arrayOf("") }
    if (text != null) last[0] = text
    AnimatedVisibility(
        text != null,
        enter = fadeIn(tween(300)),
        exit = fadeOut(tween(500)),
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp),
    ) {
        Text(
            text ?: last[0],
            color = skin.text,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 16.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0xE60B0E16))
                .border(1.dp, skin.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** A progress ring, 0..1, drawn in the accent colour. */
fun DrawScope.drawProgressRing(progress: Float, color: Color, track: Color, strokePx: Float) {
    val d = min(size.width, size.height) - strokePx
    val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
    drawArc(track, 0f, 360f, false, tl, Size(d, d), style = Stroke(strokePx))
    drawArc(color, -90f, 360f * progress.coerceIn(0f, 1f), false, tl, Size(d, d), style = Stroke(strokePx, cap = StrokeCap.Round))
}

@Composable
fun VerticalSpacer(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun FullHeightDivider(color: Color) {
    Box(Modifier.width(1.dp).fillMaxHeight().background(color))
}
