package com.ondelune.player.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// Tonearm geometry, in units of the record radius. Angles are clockwise degrees from "pointing down".
const val ARM_REST = 1.5f
const val ARM_OUTER = 11.5f
const val ARM_INNER = 37f
const val ARM_PIVOT_X = 1.18f
const val ARM_PIVOT_Y = -0.95f
const val ARM_LENGTH = 1.30f

/** Square-crops artwork and draws it into a circle. */
fun DrawScope.drawCircularArt(art: ImageBitmap, center: Offset, radius: Float) {
    val side = min(art.width, art.height)
    val src = IntOffset((art.width - side) / 2, (art.height - side) / 2)
    val path = Path().apply { addOval(Rect(center, radius)) }
    clipPath(path) {
        drawImage(
            image = art,
            srcOffset = src,
            srcSize = IntSize(side, side),
            dstOffset = IntOffset((center.x - radius).roundToInt(), (center.y - radius).roundToInt()),
            dstSize = IntSize((radius * 2).roundToInt(), (radius * 2).roundToInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}

/** A vinyl record: grooves, a fixed light sheen and a rotating centre label. */
fun DrawScope.drawVinyl(
    center: Offset,
    radius: Float,
    rotation: Float,
    art: ImageBitmap?,
    labelColor: Color,
    accent: Color,
    sheenAngle: Float,
    detailed: Boolean = true,
    shadow: Boolean = true,
) {
    if (shadow) {
        drawCircle(
            color = Color.Black.copy(alpha = 0.45f),
            radius = radius * 1.01f,
            center = center + Offset(radius * 0.025f, radius * 0.05f),
        )
    }
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF1C1C1F), Color(0xFF0E0E10), Color(0xFF060607)),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )

    val grooveCount = if (detailed) 44 else 14
    for (i in 0 until grooveCount) {
        val f = i / (grooveCount - 1f)
        val r = radius * (0.37f + 0.60f * f)
        val gap = detailed && (i == 11 || i == 23 || i == 34)
        drawCircle(
            color = Color.White.copy(alpha = if (gap) 0.10f else if (i % 3 == 0) 0.045f else 0.022f),
            radius = r,
            center = center,
            style = Stroke(width = if (gap) 1.6f else 1f),
        )
    }

    // Light sheen stays still while the record spins under it, as on a real deck.
    rotate(sheenAngle, center) {
        drawCircle(
            brush = Brush.sweepGradient(
                0.00f to Color.Transparent,
                0.05f to Color.White.copy(alpha = 0.13f),
                0.10f to Color.Transparent,
                0.50f to Color.Transparent,
                0.55f to Color.White.copy(alpha = 0.11f),
                0.60f to Color.Transparent,
                1.00f to Color.Transparent,
                center = center,
            ),
            radius = radius * 0.985f,
            center = center,
        )
        drawCircle(
            brush = Brush.sweepGradient(
                0.20f to Color.Transparent,
                0.27f to accent.copy(alpha = 0.10f),
                0.34f to Color.Transparent,
                center = center,
            ),
            radius = radius * 0.985f,
            center = center,
        )
    }
    drawCircle(Color.White.copy(alpha = 0.10f), radius, center, style = Stroke(width = max(1f, radius * 0.008f)))

    val labelR = radius * 0.33f
    rotate(rotation, center) {
        if (art != null) {
            drawCircularArt(art, center, labelR)
        } else {
            drawCircle(
                brush = Brush.radialGradient(listOf(labelColor, labelColor.copy(alpha = 0.85f)), center, labelR),
                radius = labelR,
                center = center,
            )
            drawCircle(accent.copy(alpha = 0.55f), labelR * 0.78f, center, style = Stroke(width = max(1f, labelR * 0.02f)))
        }
        // A small mark so the rotation is visible even with plain artwork.
        drawCircle(Color.White.copy(alpha = 0.55f), labelR * 0.05f, center + Offset(0f, -labelR * 0.82f))
    }
    drawCircle(
        brush = Brush.radialGradient(
            0.70f to Color.Transparent,
            1.00f to Color.Black.copy(alpha = 0.35f),
            center = center,
            radius = labelR,
        ),
        radius = labelR,
        center = center,
    )
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFFF4F4F6), Color(0xFF8A8A90)), center, radius * 0.03f),
        radius = radius * 0.026f,
        center = center,
    )
}

fun DrawScope.drawPlatter(center: Offset, radius: Float, rotation: Float, skin: Skin) {
    drawCircle(Color.Black.copy(alpha = 0.5f), radius * 1.02f, center + Offset(radius * 0.02f, radius * 0.06f))
    if (skin.acrylic) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(skin.platter.copy(alpha = 0.10f), skin.platter, skin.platter.copy(alpha = 0.55f)),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )
        drawCircle(skin.platterRim, radius, center, style = Stroke(width = radius * 0.02f))
        drawCircle(Color.White.copy(alpha = 0.25f), radius * 0.965f, center, style = Stroke(width = radius * 0.006f))
        drawArc(
            color = Color.White.copy(alpha = 0.55f),
            startAngle = 200f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = center - Offset(radius, radius),
            size = Size(radius * 2, radius * 2),
            style = Stroke(width = radius * 0.012f, cap = StrokeCap.Round),
        )
    } else {
        drawCircle(
            brush = Brush.sweepGradient(
                listOf(skin.platter, skin.platterRim, skin.platter, skin.platterRim.copy(alpha = 0.7f), skin.platter),
                center,
            ),
            radius = radius,
            center = center,
        )
        drawCircle(skin.platterRim.copy(alpha = 0.8f), radius, center, style = Stroke(width = radius * 0.015f))
    }
    if (skin.strobe) {
        rotate(rotation, center) {
            val dots = 90
            for (i in 0 until dots) {
                val a = (i * 2 * PI / dots).toFloat()
                val p = center + Offset(cos(a) * radius * 0.975f, sin(a) * radius * 0.975f)
                drawCircle(Color(0xFFD8D8DC), radius * 0.009f, p)
            }
        }
    }
}

/** Tonearm with base, counterweight and headshell. */
fun DrawScope.drawTonearm(pivot: Offset, recordRadius: Float, angle: Float, lift: Float, skin: Skin) {
    val length = ARM_LENGTH * recordRadius
    val stroke = recordRadius * 0.035f

    // Base
    drawCircle(Color.Black.copy(alpha = 0.45f), recordRadius * 0.17f, pivot + Offset(recordRadius * 0.02f, recordRadius * 0.05f))
    drawCircle(
        brush = Brush.radialGradient(listOf(skin.armBase.copy(alpha = 0.9f), skin.armBase.copy(alpha = 0.5f)), pivot, recordRadius * 0.16f),
        radius = recordRadius * 0.16f,
        center = pivot,
    )
    drawCircle(skin.armHighlight.copy(alpha = 0.35f), recordRadius * 0.16f, pivot, style = Stroke(width = 1.5f))

    val shadowOffset = Offset(recordRadius * (0.03f + 0.05f * lift), recordRadius * (0.05f + 0.10f * lift))
    rotate(angle, pivot) {
        translate(shadowOffset.x, shadowOffset.y) {
            armShape(pivot, length, stroke, recordRadius, Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.35f), null)
        }
        armShape(pivot, length, stroke, recordRadius, skin.arm, skin.armHighlight, skin.accent)
    }
    drawCircle(
        brush = Brush.radialGradient(listOf(skin.armHighlight, skin.arm, skin.armBase), pivot - Offset(stroke * 0.6f, stroke * 0.6f), recordRadius * 0.09f),
        radius = recordRadius * 0.075f,
        center = pivot,
    )
}

private fun DrawScope.armShape(
    pivot: Offset,
    length: Float,
    stroke: Float,
    recordRadius: Float,
    body: Color,
    highlight: Color,
    accent: Color?,
) {
    val tip = pivot + Offset(0f, length)
    // Counterweight behind the pivot
    drawRoundRect(
        color = body,
        topLeft = pivot + Offset(-recordRadius * 0.075f, -length * 0.27f),
        size = Size(recordRadius * 0.15f, length * 0.12f),
        cornerRadius = CornerRadius(recordRadius * 0.03f),
    )
    drawLine(body, pivot + Offset(0f, -length * 0.16f), tip - Offset(0f, length * 0.06f), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(highlight.copy(alpha = 0.6f), pivot + Offset(-stroke * 0.25f, 0f), tip - Offset(stroke * 0.25f, length * 0.08f), strokeWidth = stroke * 0.25f, cap = StrokeCap.Round)
    // Headshell, angled like a real offset headshell
    rotate(-24f, tip) {
        drawRoundRect(
            color = body,
            topLeft = tip + Offset(-recordRadius * 0.045f, -length * 0.07f),
            size = Size(recordRadius * 0.09f, recordRadius * 0.16f),
            cornerRadius = CornerRadius(recordRadius * 0.015f),
        )
        if (accent != null) {
            drawRoundRect(
                color = accent,
                topLeft = tip + Offset(-recordRadius * 0.03f, recordRadius * 0.02f),
                size = Size(recordRadius * 0.06f, recordRadius * 0.04f),
                cornerRadius = CornerRadius(recordRadius * 0.008f),
            )
        }
    }
}

/** Analogue VU meter. [value] is 0..1 along the scale. */
fun DrawScope.drawVuMeter(rect: Rect, value: Float, skin: Skin, lit: Boolean) {
    val corner = CornerRadius(rect.height * 0.08f)
    drawRoundRect(Color.Black.copy(alpha = 0.5f), rect.topLeft + Offset(3f, 5f), rect.size, corner)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(skin.vuTop, skin.vuBottom.copy(alpha = if (lit) 1f else 0.6f)),
            rect.top,
            rect.bottom,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = corner,
    )
    val pivot = Offset(rect.center.x, rect.bottom + rect.height * 0.30f)
    val radius = rect.height * 1.02f
    val sweep = 92f
    val start = -90f - sweep / 2
    val ink = Color(0xFF2A1C12)

    // Scale arc with red zone
    val zeroPos = vuPosition(0f)
    drawArc(
        ink.copy(alpha = 0.75f), start, sweep * zeroPos, false,
        pivot - Offset(radius * 0.82f, radius * 0.82f), Size(radius * 1.64f, radius * 1.64f),
        style = Stroke(width = rect.height * 0.018f),
    )
    drawArc(
        Color(0xFFC62828), start + sweep * zeroPos, sweep * (1f - zeroPos), false,
        pivot - Offset(radius * 0.82f, radius * 0.82f), Size(radius * 1.64f, radius * 1.64f),
        style = Stroke(width = rect.height * 0.05f),
    )
    for (db in listOf(-20f, -10f, -7f, -5f, -3f, -2f, -1f, 0f, 1f, 2f, 3f)) {
        val p = vuPosition(db)
        val a = Math.toRadians((start + sweep * p).toDouble())
        val inner = radius * 0.82f
        val outer = radius * (if (db == 0f || db == -10f || db == -20f) 0.93f else 0.89f)
        drawLine(
            if (db > 0f) Color(0xFFC62828) else ink,
            pivot + Offset((cos(a) * inner).toFloat(), (sin(a) * inner).toFloat()),
            pivot + Offset((cos(a) * outer).toFloat(), (sin(a) * outer).toFloat()),
            strokeWidth = rect.height * 0.018f,
        )
    }

    clipPath(Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(rect, corner)) }) {
        val a = Math.toRadians((start + sweep * value.coerceIn(0f, 1.04f)).toDouble())
        val tip = pivot + Offset((cos(a) * radius * 0.97f).toFloat(), (sin(a) * radius * 0.97f).toFloat())
        drawLine(Color.Black.copy(alpha = 0.25f), pivot + Offset(3f, 2f), tip + Offset(3f, 2f), strokeWidth = rect.height * 0.022f)
        drawLine(Color(0xFF1A1110), pivot, tip, strokeWidth = rect.height * 0.02f, cap = StrokeCap.Round)
        drawCircle(Color(0xFF1A1110), rect.height * 0.16f, Offset(pivot.x, rect.bottom))
        // Glass reflection
        drawRect(
            brush = Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.22f), Color.Transparent),
                rect.topLeft,
                Offset(rect.left + rect.width * 0.6f, rect.bottom),
            ),
            topLeft = rect.topLeft,
            size = rect.size,
        )
    }
    drawRoundRect(skin.plinthEdge, rect.topLeft, rect.size, corner, style = Stroke(width = 2f))
}

/** Position (0..1) of a VU dB value along the scale; VU scales are close to linear in voltage. */
fun vuPosition(db: Float): Float {
    val v = 10.0.pow(db / 20.0).toFloat()
    val lo = 10.0.pow(-20.0 / 20.0).toFloat()
    val hi = 10.0.pow(3.0 / 20.0).toFloat()
    return ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
}

/** RMS level (0..1 full scale) to scale position, with 0 VU at -18 dBFS. */
fun levelToVu(rms: Float): Float {
    if (rms <= 0.00001f) return 0f
    val dbfs = 20f * log10(rms)
    return vuPosition(dbfs + 18f)
}
