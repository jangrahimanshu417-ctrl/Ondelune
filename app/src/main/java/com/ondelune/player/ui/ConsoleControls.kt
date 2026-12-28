package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.skin.ConsoleSpec
import kotlin.math.cos
import kotlin.math.sin

/*
 * v2.10.0 D1: the settings controls as the Signature console's concepts draw them: gold pill switches with a
 * brushed-gold knob, small brushed-gold selector knobs, gold buttons and chips, every word in the console's ink
 * so it reads on marble, lacquer and travertine. GoldButton, Chip, MetalToggle and RotaryDial switch to these
 * when [LocalConsoleSpec] is provided (only inside the console); everywhere else they are unchanged.
 */

internal val LocalConsoleSpec = compositionLocalOf<ConsoleSpec?> { null }

/** v2.11.0 F1: the chosen-option gold and its lettering (the room's pill colours, else its metal). */
internal val ConsoleSpec.pillTop: Color get() = pill ?: metalBright
internal val ConsoleSpec.pillLow: Color get() = pillDeep ?: metal
internal val ConsoleSpec.pillText: Color get() = pillInk ?: ink

/**
 * v2.12.0 G3: polished satin gold for the chosen pills and the band: a bright crown, the room's pill gold through
 * the middle and its deeper gold at the foot, so the gold reads as metal, not flat paint.
 */
internal fun ConsoleSpec.pillBrush(top: Float = 0f, bottom: Float = Float.POSITIVE_INFINITY): Brush = Brush.verticalGradient(
    0f to lerp(pillTop, Color.White, 0.38f),
    0.42f to pillTop,
    0.86f to pillLow,
    1f to lerp(pillLow, metalDeep, 0.30f),
    startY = top,
    endY = bottom,
)

/** v2.12.0 G1: the glass behind an unchosen pill: milky on the day glass, clear on the night glass. */
internal fun ConsoleSpec.offPill(a: Float): Color = Color.White.copy(alpha = a * (1f - nightK))

/** v2.12.0 G1: the console turned [k] of the way to its night look (the room's night glass and light ink). */
internal fun ConsoleSpec.atNight(k: Float): ConsoleSpec {
    val g = nightGlass ?: return this
    val t = k.coerceIn(0f, 1f)
    if (t <= 0f) return copy(nightK = 0f)
    return copy(
        glass = lerp(glass, g, t),
        ink = lerp(ink, nightInk ?: Color(0xFFF2E6CC), t),
        inkDim = lerp(inkDim, nightInkDim ?: Color(0xFFCDBB98), t),
        nightK = t,
    )
}

/** The console's button: a gold pill (filled) or a gold outline on the glass; dark ink either way. */
@Composable
internal fun ConsoleButton(cs: ConsoleSpec, text: String, modifier: Modifier, filled: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val shape = RoundedCornerShape(50)
    val fill = if (filled) {
        cs.pillBrush()
    } else {
        Brush.verticalGradient(listOf(cs.offPill(0.60f), cs.offPill(0.36f)))
    }
    Box(
        modifier
            .clip(shape)
            .background(fill)
            .border(0.8.dp, (if (filled) cs.metalDeep else cs.pillLow).copy(alpha = if (enabled) 0.7f else 0.25f), shape)
            .drawBehind {
                // A fine light line along the top edge, as on polished metal.
                drawRoundRect(
                    Color.White.copy(alpha = if (filled) 0.70f else 0.6f * (1f - cs.nightK)),
                    Offset(size.height * 0.3f, 1.2.dp.toPx()),
                    Size(size.width - size.height * 0.6f, 0.8.dp.toPx()),
                    CornerRadius(1f),
                )
            }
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
            color = if (!enabled) cs.inkDim.copy(alpha = 0.5f) else if (filled) cs.pillText else cs.ink,
            fontFamily = skin.body,
            fontSize = 13.sp,
            letterSpacing = 1.2.sp,
            maxLines = 1,
        )
    }
}

/** The console's chip: the chosen one is a gold pill, the others a gold outline; dark ink. */
@Composable
internal fun ConsoleChip(cs: ConsoleSpec, text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(50)
    val reg = RegisterChip(text, selected, onClick) // 2.15.0: the dial can reach every chip of its row
    Box(
        modifier
            .then(reg)
            .clip(shape)
            .background(
                if (selected) cs.pillBrush()
                else Brush.verticalGradient(listOf(cs.offPill(0.55f), cs.offPill(0.32f))),
            )
            .border(0.8.dp, if (selected) cs.metalDeep.copy(alpha = 0.55f) else cs.pillLow.copy(alpha = 0.75f), shape)
            .drawBehind {
                // v2.11.0 F1: the fine highlight along the top of the chosen pill.
                if (selected) {
                    drawRoundRect(
                        Color.White.copy(alpha = 0.70f),
                        Offset(size.height * 0.35f, 1.dp.toPx()),
                        Size(size.width - size.height * 0.7f, 0.8.dp.toPx()),
                        CornerRadius(1f),
                    )
                }
            }
            .tap(onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text,
            color = if (selected) cs.pillText else cs.ink.copy(alpha = 0.85f),
            fontSize = 12.sp,
            letterSpacing = 1.3.sp,
            fontFamily = skin.body,
            maxLines = 1,
        )
    }
}

/** The console's switch: a gold pill track and a brushed-gold knob that slides right when on. */
@Composable
internal fun ConsoleSwitch(cs: ConsoleSpec, checked: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val view = LocalView.current
    val at by animateFloatAsState(if (checked) 1f else 0f, spring(dampingRatio = 0.72f, stiffness = 520f), label = "consoleSwitch")
    Canvas(
        modifier
            .size(width = 54.dp, height = 44.dp)
            .tap {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                onChange(!checked)
            },
    ) {
        val th = 26.dp.toPx()
        val tw = 50.dp.toPx()
        val left = (size.width - tw) / 2f
        val top = (size.height - th) / 2f
        val rad = CornerRadius(th / 2f)
        // The track: a recessed slot; gilded when on.
        drawRoundRect(Color.Black.copy(alpha = 0.12f), Offset(left, top + 1.5f), Size(tw, th), rad)
        drawRoundRect(
            Brush.verticalGradient(listOf(cs.metalDeep.copy(alpha = 0.85f), cs.metal), top, top + th),
            Offset(left, top),
            Size(tw, th),
            rad,
            alpha = 0.25f + 0.75f * at,
        )
        drawRoundRect(
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.18f), Color.Transparent), top, top + th * 0.5f),
            Offset(left, top),
            Size(tw, th),
            rad,
        )
        drawRoundRect(cs.metalDeep.copy(alpha = 0.55f), Offset(left, top), Size(tw, th), rad, style = Stroke(1.dp.toPx()))
        // The knob: brushed gold with its highlight up and to the left, a soft shadow under it.
        val r = th * 0.42f
        val cx = left + th / 2f + (tw - th) * at
        val cy = top + th / 2f
        drawCircle(Color.Black.copy(alpha = 0.28f), r, Offset(cx, cy + 2.dp.toPx()))
        drawCircle(
            Brush.sweepGradient(listOf(cs.metal, cs.metalBright, cs.metal, cs.metalDeep, cs.metal, cs.metalBright, cs.metal), Offset(cx, cy)),
            r,
            Offset(cx, cy),
        )
        drawCircle(
            Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), Offset(cx - r * 0.35f, cy - r * 0.4f), r * 0.9f),
            r,
            Offset(cx, cy),
        )
        drawCircle(cs.metalDeep.copy(alpha = 0.6f), r, Offset(cx, cy), style = Stroke(0.8.dp.toPx()))
    }
}

/** The console's selector: a small brushed-gold knob with its scale; each tap turns it to the next option. */
@Composable
internal fun ConsoleSelector(cs: ConsoleSpec, options: List<String>, selected: Int, modifier: Modifier, size: Dp, onSelect: (Int) -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val n = options.size.coerceAtLeast(2)
    val target = -135f + 270f * selected.coerceIn(0, n - 1) / (n - 1)
    val angle by animateFloatAsState(target, tween(240), label = "consoleSelector")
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
            val r = this.size.minDimension * 0.34f
            for (i in 0 until n) {
                val a = Math.toRadians((-135.0 + 270.0 * i / (n - 1)) - 90.0)
                val p0 = c + Offset((cos(a) * r * 1.2f).toFloat(), (sin(a) * r * 1.2f).toFloat())
                val p1 = c + Offset((cos(a) * r * 1.38f).toFloat(), (sin(a) * r * 1.38f).toFloat())
                drawLine(if (i == selected) cs.needle else cs.inkDim.copy(alpha = 0.6f), p0, p1, if (i == selected) 2f else 1.4f, StrokeCap.Round)
            }
            drawCircle(Color.Black.copy(alpha = 0.25f), r * 1.02f, c + Offset(1f, 2.5f))
            drawCircle(
                Brush.sweepGradient(listOf(cs.metalDeep, cs.metal, cs.metalBright, cs.metal, cs.metalDeep, cs.metal, cs.metalBright, cs.metal, cs.metalDeep), c),
                r,
                c,
            )
            drawCircle(
                Brush.sweepGradient(listOf(cs.metal, cs.metalBright, cs.metal, cs.metalDeep, cs.metal, cs.metalBright, cs.metal), c),
                r * 0.8f,
                c,
            )
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent), c - Offset(r * 0.3f, r * 0.35f), r * 0.8f), r * 0.8f, c)
            drawCircle(cs.metalDeep.copy(alpha = 0.6f), r * 0.8f, c, style = Stroke(1f))
            rotate(angle, c) {
                drawLine(cs.metalDeep, c + Offset(0f, -r * 0.25f), c + Offset(0f, -r * 0.72f), r * 0.11f, StrokeCap.Round)
            }
        }
        Text(
            options.getOrElse(selected) { "" },
            color = cs.ink,
            fontSize = 11.sp,
            fontFamily = skin.body,
            maxLines = 1,
            modifier = Modifier.padding(top = 1.dp),
        )
    }
}

