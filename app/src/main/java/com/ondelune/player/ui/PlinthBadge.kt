package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v1.0.11: the wordmark moved off the sky. "Ondelune" is now a small brass maker's plate on the front of the
 * turntable's plinth, like a real hi-fi badge: it moves with the deck, never covers the view (the Taj, the sea,
 * the skyline), and reads on any room because it carries its own brass. Tap: lyrics; hold: the rear panel.
 */
class BadgeSpot(val center: Offset, val w: Float, val h: Float) {
    val rect: Rect get() = Rect(center.x - w / 2f, center.y - h / 2f, center.x + w / 2f, center.y + h / 2f)
}

/**
 * Where the plate sits: on the plinth's front face (the pilot light's line, [faceY]), centred under the platter
 * ([cx]) when that is free, otherwise slid sideways clear of the pilot light, the volume control and the crate
 * ([avoid]) and kept on screen between [minY] and [maxY].
 */
fun badgeSpot(
    cx: Float,
    faceY: Float,
    platRx: Float,
    screenW: Float,
    minY: Float,
    maxY: Float,
    avoid: List<Rect>,
    density: Float,
): BadgeSpot {
    val w = (platRx * 0.62f).coerceIn(74f * density, 124f * density)
    val h = (w * 0.17f).coerceIn(13f * density, 19f * density)
    val m = 10f * density
    val y = faceY.coerceIn(minY + h / 2f, max(minY + h / 2f, maxY - h / 2f))
    var best: BadgeSpot? = null
    for (k in intArrayOf(0, 1, -1, 2, -2, 3, -3, 4, -4)) {
        val x = (cx + k * w * 0.55f).coerceIn(m + w / 2f, max(m + w / 2f, screenW - m - w / 2f))
        val s = BadgeSpot(Offset(x, y), w, h)
        val r = s.rect.inflate(4f * density)
        if (avoid.none { it.overlaps(r) }) { best = s; break }
    }
    return best ?: BadgeSpot(Offset(cx.coerceIn(m + w / 2f, max(m + w / 2f, screenW - m - w / 2f)), y), w, h)
}

/**
 * The brass plate itself, drawn at [spot] (screen pixels in the parent). [night] 0..1 dims the brass with the
 * room's lamp; [lyrics] 0..1 lights a thin gold rule under the word while the lyrics show.
 */
@Composable
fun PlinthBadge(
    spot: BadgeSpot,
    night: () -> Float,
    lyrics: () -> Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val skin = LocalSkin.current
    val dens = LocalDensity.current
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val tapCb by rememberUpdatedState(onTap)
    val holdCb by rememberUpdatedState(onLongPress)
    // A generous touch area around the small plate.
    val padPx = with(dens) { 12.dp.toPx() }
    val wDp = with(dens) { (spot.w + 2f * padPx).toDp() }
    val hDp = with(dens) { (spot.h + 2f * padPx).toDp() }
    Canvas(
        Modifier
            .offset { IntOffset((spot.center.x - spot.w / 2f - padPx).roundToInt(), (spot.center.y - spot.h / 2f - padPx).roundToInt()) }
            .size(wDp, hDp)
            .pointerInput(Unit) { detectTapGestures(onTap = { tapCb() }, onLongPress = { holdCb() }) }
            .padding(12.dp),
    ) {
        val w = size.width
        val h = size.height
        val r = CornerRadius(min(h * 0.22f, 3.dp.toPx()))
        val n = night().coerceIn(0f, 1f)
        // Soft contact shadow, then the brass with a brushed sheen and a darker bevel.
        drawRoundRect(Color.Black.copy(alpha = 0.35f), Offset(0f, 1.2.dp.toPx()), Size(w, h), r)
        drawRoundRect(
            Brush.verticalGradient(listOf(Color(0xFFF3DFA2), Color(0xFFD9B566), Color(0xFFB08A3E), Color(0xFF8C6A2C))),
            Offset.Zero, Size(w, h), r,
        )
        drawRoundRect(
            Brush.horizontalGradient(
                0f to Color.White.copy(alpha = 0f),
                0.38f to Color.White.copy(alpha = 0.22f),
                0.5f to Color.White.copy(alpha = 0.05f),
                1f to Color.White.copy(alpha = 0f),
            ),
            Offset.Zero, Size(w, h), r,
        )
        drawRoundRect(Color(0xFF5A4219), Offset.Zero, Size(w, h), r, style = Stroke(max(1f, 0.8.dp.toPx())))
        val inset = max(2f, h * 0.16f)
        drawRoundRect(
            Color(0xFF6B4F1F).copy(alpha = 0.55f), Offset(inset, inset), Size(w - 2f * inset, h - 2f * inset),
            CornerRadius(r.x * 0.6f), style = Stroke(max(0.6f, 0.5.dp.toPx())),
        )
        // The engraving: deep bronze letters with a fine light edge below, and a small crescent before the word.
        val ts = h * 0.52f
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            paint.typeface = skin.canvasDisplay
            paint.textSize = ts
            paint.letterSpacing = 0.34f
            paint.shader = null
            paint.clearShadowLayer()
            val word = "ONDELUNE"
            val tw = paint.measureText(word)
            val cr = ts * 0.30f
            val gap = ts * 0.45f
            val total = cr * 2f + gap + tw
            val x0 = (w - total) / 2f
            val base = h / 2f + ts * 0.36f
            paint.color = android.graphics.Color.argb(150, 255, 244, 214)
            nc.drawText(word, x0 + cr * 2f + gap, base + max(0.8f, h * 0.05f), paint)
            paint.color = android.graphics.Color.rgb(0x3A, 0x28, 0x10)
            nc.drawText(word, x0 + cr * 2f + gap, base, paint)
            // Crescent: a disc with a brass disc cut from it.
            val cc = Offset(x0 + cr, h / 2f)
            drawCircle(Color(0xFF3A2810), cr, cc)
            drawCircle(Color(0xFFC9A458), cr * 0.86f, Offset(cc.x + cr * 0.42f, cc.y - cr * 0.18f))
        }
        val ly = lyrics().coerceIn(0f, 1f)
        if (ly > 0.01f) {
            drawRect(
                skin.accentBright.copy(alpha = 0.9f * ly),
                Offset(w * 0.18f, h + 3.dp.toPx()), Size(w * 0.64f, max(1f, 1.dp.toPx())),
            )
        }
        // The lamp's night dims the brass (it keeps a faint warm catch-light so it is still found in the dark).
        if (n > 0.002f) drawRoundRect(Color(0xFF0B0A10).copy(alpha = 0.36f * n), Offset.Zero, Size(w, h), r)
    }
}
