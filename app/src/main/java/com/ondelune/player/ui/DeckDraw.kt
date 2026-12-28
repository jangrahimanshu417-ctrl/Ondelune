package com.ondelune.player.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ondelune.player.skin.Palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class Metal(val dark: Color, val mid: Color, val light: Color, val spec: Color)

fun metalFor(style: String): Metal = when (style) {
    "chrome" -> Metal(Color(0xFF45484E), Color(0xFFB5BAC2), Color(0xFFE9EDF2), Color.White)
    "steel" -> Metal(Color(0xFF2E3136), Color(0xFF8C9199), Color(0xFFC9CDD3), Color(0xFFF2F4F7))
    "black" -> Metal(Color(0xFF050506), Color(0xFF1E1E22), Color(0xFF4A4A52), Color(0xFFA0A0AA))
    "brass" -> Metal(Color(0xFF5A3C14), Color(0xFFB4863A), Color(0xFFE6C27A), Color(0xFFFFEDC0))
    else -> Metal(Color(0xFF6A4C1E), Color(0xFFC9A35B), Color(0xFFEED596), Color(0xFFFFF5DA))
}

fun Color.shade(f: Float): Color = Color((red * f).coerceIn(0f, 1f), (green * f).coerceIn(0f, 1f), (blue * f).coerceIn(0f, 1f), alpha)

/**
 * Draws a plate image through the crop-to-fill transform. A night plate is drawn the same way over its day
 * plate with [alpha], so the cross-fade never moves anything.
 */
fun DrawScope.drawPlate(plate: ImageBitmap, fit: PlateFit, alpha: Float = 1f) {
    // Plates of a skin that was just switched away from are recycled a few seconds later.
    if (plate.asAndroidBitmap().isRecycled) return
    drawImage(
        image = plate,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(plate.width, plate.height),
        dstOffset = IntOffset(fit.ox.roundToInt(), fit.oy.roundToInt()),
        dstSize = IntSize(fit.dstW.roundToInt(), fit.dstH.roundToInt()),
        alpha = alpha.coerceIn(0f, 1f),
        filterQuality = FilterQuality.High,
    )
}

/**
 * 2.15.0: the procedural room's brushes and lamp shade, built once per geometry, palette, metal and height (they were
 * rebuilt every frame). The coordinates match [drawProceduralRoom]'s exactly.
 */
class ProceduralRoomCache(geo: RoomGeo, pal: Palette, metal: Metal, h: Float) {
    private val bg = pal.background
    private val armX = geo.fit.x(geo.spec.armBase.x)
    private val x0 = geo.center.x - geo.platRx * 1.38f
    private val x1 = max(armX + geo.platRx * 0.32f, geo.center.x + geo.platRx * 1.42f)
    private val y0 = geo.center.y - geo.platRy * 2.2f
    private val y1 = geo.plinthFrontY
    private val edge = geo.fit.dstH * 0.022f
    private val base = geo.fit.pt(geo.spec.armBase.x, geo.spec.armBase.y)
    private val tw = geo.platRx * 0.10f
    val wall: Brush = Brush.verticalGradient(0f to bg.shade(1.5f), 0.5f to bg, 1f to bg.shade(0.35f))
    val table: Brush = Brush.verticalGradient(listOf(bg.shade(0.7f), Color(0xFF030408)), geo.plinthFrontY, h)
    val plinth: Brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.10f)), y0, y1)
    val plinthEdge: Brush = Brush.verticalGradient(listOf(Color(0x66BFD3E6), Color(0x2240505C)), y1, y1 + edge)
    val foot: Brush = Brush.verticalGradient(listOf(metal.light, metal.dark))
    val platterSide: Brush = Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), geo.center.x - geo.platRx, geo.center.x + geo.platRx)
    val platterTop: Brush = Brush.radialGradient(listOf(Color(0xFF1A1A1E), Color(0xFF0A0A0C)), geo.center, geo.platRx)
    val tower: Brush = Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), base.x - tw * 0.5f, base.x + tw * 0.5f)
    val towerFoot: Brush = Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), base.x - tw, base.x + tw)
    val platterRim = Stroke(2f)
    private val lamp = geo.lamp
    private val r = geo.lampR
    val lampPole: Brush? = lamp?.let { Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), it.x - r * 0.06f, it.x + r * 0.06f) }
    val lampBase: Brush? = lamp?.let { Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), it.x - r * 0.5f, it.x + r * 0.5f) }
    val lampShade: Brush? = lamp?.let { Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), it.y - r * 0.6f, it.y + r * 0.25f) }
    val shadePath: Path? = lamp?.let {
        Path().apply {
            moveTo(it.x - r, it.y + r * 0.25f)
            cubicTo(it.x - r * 0.9f, it.y - r * 0.75f, it.x + r * 0.9f, it.y - r * 0.75f, it.x + r, it.y + r * 0.25f)
            close()
        }
    }
}

/** Fallback when no plate image is available: a gradient room with a plinth, platter and arm tower drawn from the coordinates. */
// 2.15.0: [cache] (built for this size) avoids rebuilding ~12 brushes and a Path every frame; null builds one here.
fun DrawScope.drawProceduralRoom(geo: RoomGeo, pal: Palette, metal: Metal, cache: ProceduralRoomCache? = null) {
    val w = size.width
    val h = size.height
    val k = cache ?: ProceduralRoomCache(geo, pal, metal, h)
    drawRect(k.wall)
    // Velvet pleats on the wall
    var x = 0f
    var i = 0
    while (x < w) {
        drawLine(Color.White.copy(alpha = if (i % 2 == 0) 0.022f else 0.012f), Offset(x, 0f), Offset(x, geo.tabletopY), strokeWidth = w * 0.012f)
        x += w * 0.028f
        i++
    }
    // Tabletop
    drawRect(
        k.table,
        topLeft = Offset(0f, geo.plinthFrontY - geo.platRy * 0.2f),
        size = Size(w, h - geo.plinthFrontY),
    )
    // Plinth
    val armX = geo.fit.x(geo.spec.armBase.x)
    val x0 = geo.center.x - geo.platRx * 1.38f
    val x1 = max(armX + geo.platRx * 0.32f, geo.center.x + geo.platRx * 1.42f)
    val y0 = geo.center.y - geo.platRy * 2.2f
    val y1 = geo.plinthFrontY
    drawRoundRect(Color.Black.copy(alpha = 0.45f), Offset(x0 + 6f, y0 + 12f), Size(x1 - x0, y1 - y0 + geo.fit.dstH * 0.03f), CornerRadius(8f))
    drawRect(k.plinth, Offset(x0, y0), Size(x1 - x0, y1 - y0))
    drawLine(pal.accent.copy(alpha = 0.35f), Offset(x0, y0), Offset(x1, y0), 1.5f)
    val edge = geo.fit.dstH * 0.022f
    drawRect(k.plinthEdge, Offset(x0, y1), Size(x1 - x0, edge))
    drawLine(pal.accentBright.copy(alpha = 0.5f), Offset(x0, y1), Offset(x1, y1), 1.2f)
    for (f in 0..1) { // 2.15.0: no per-frame list
        val fx = if (f == 0) x0 + (x1 - x0) * 0.06f else x1 - (x1 - x0) * 0.06f
        drawOval(k.foot, Offset(fx - edge * 1.6f, y1 + edge), Size(edge * 3.2f, edge * 1.1f))
    }
    // Platter
    val thick = geo.platRy * 0.22f
    drawOval(Color.Black.copy(alpha = 0.5f), Offset(geo.center.x - geo.platRx * 1.02f, geo.center.y - geo.platRy + thick * 1.6f), Size(geo.platRx * 2.04f, geo.platRy * 2.04f))
    drawOval(
        k.platterSide,
        Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy + thick),
        Size(geo.platRx * 2, geo.platRy * 2),
    )
    drawOval(
        k.platterTop,
        Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy),
        Size(geo.platRx * 2, geo.platRy * 2),
    )
    drawOval(metal.mid.copy(alpha = 0.8f), Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy), Size(geo.platRx * 2, geo.platRy * 2), style = k.platterRim)
    // Arm tower
    val top = geo.fit.pt(geo.spec.armTop.x, geo.spec.armTop.y)
    val base = geo.fit.pt(geo.spec.armBase.x, geo.spec.armBase.y)
    val tw = geo.platRx * 0.10f
    drawOval(Color.Black.copy(alpha = 0.45f), Offset(base.x - tw * 1.4f, base.y - tw * 0.3f), Size(tw * 2.8f, tw * 0.9f))
    drawRect(
        k.tower,
        Offset(base.x - tw * 0.5f, top.y),
        Size(tw, base.y - top.y),
    )
    drawOval(k.towerFoot, Offset(base.x - tw, base.y - tw * 0.3f), Size(tw * 2f, tw * 0.6f))
    drawOval(metal.light, Offset(top.x - tw * 0.55f, top.y - tw * 0.2f), Size(tw * 1.1f, tw * 0.4f))
    // Lamp
    val lamp = geo.lamp
    val shade = k.shadePath
    val lampPole = k.lampPole
    val lampBase = k.lampBase
    val lampShade = k.lampShade
    if (lamp != null && shade != null && lampPole != null && lampBase != null && lampShade != null) {
        val r = geo.lampR
        drawRect(lampPole, Offset(lamp.x - r * 0.06f, lamp.y), Size(r * 0.12f, geo.tabletopY - lamp.y))
        drawOval(lampBase, Offset(lamp.x - r * 0.5f, geo.tabletopY - r * 0.12f), Size(r, r * 0.24f))
        drawPath(shade, lampShade)
    }
}

/** Everything about a record that only depends on its size and colours, built once per geometry. */
class RecordCache(val center: Offset, val r: Float, accent: Color, warmth: Color) {
    val sheen: Brush = Brush.sweepGradient(
        0.00f to Color.Transparent,
        0.035f to Color.White.copy(alpha = 0.16f),
        0.075f to Color.Transparent,
        0.50f to Color.Transparent,
        0.535f to Color.White.copy(alpha = 0.12f),
        0.575f to Color.Transparent,
        1.00f to Color.Transparent,
        center = center,
    )
    val lampSheen: Brush = Brush.sweepGradient(
        0.00f to Color.Transparent,
        0.04f to warmth.copy(alpha = 0.22f),
        0.09f to Color.Transparent,
        1.00f to Color.Transparent,
        center = center,
    )
    val annulus: Path = Path().apply {
        fillType = PathFillType.EvenOdd
        addOval(Rect(center, r * 0.985f))
        addOval(Rect(center, r * 0.345f))
    }
    val labelClip: Path = Path().apply { addOval(Rect(center, r * 0.336f)) }
    val labelRingStroke = Stroke(max(1f, r * 0.006f))
    val grooveStroke = Stroke(1f)
    val gapStroke = Stroke(1.6f)
    val rimStroke = Stroke(max(1f, r * 0.007f))
    val rimArcStroke = Stroke(max(1f, r * 0.006f), cap = StrokeCap.Round)
    val runoutOuterStroke = Stroke(max(1f, r * 0.003f))
    val runoutInnerStroke = Stroke(max(1f, r * 0.002f))
    val shadow: Brush = Brush.radialGradient(
        0.80f to Color.Black.copy(alpha = 0.55f),
        1.00f to Color.Transparent,
        center = center,
        radius = r * 1.08f,
    )
    val body: Brush = Brush.radialGradient(listOf(Color(0xFF1C1C1F), Color(0xFF0E0E10), Color(0xFF060607)), center, r)
    val labelShade: Brush = Brush.radialGradient(0.72f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.35f), center = center, radius = r * 0.336f)
    val spindle: Brush = Brush.radialGradient(listOf(Color(0xFFF4F4F6), Color(0xFF8A8A90)), center - Offset(r * 0.008f, r * 0.008f), r * 0.03f)
    val accentRing: Color = accent.copy(alpha = 0.55f)
    val grooveRadii: FloatArray = FloatArray(40) { r * (0.37f + 0.60f * it / 39f) }

    // v1.0.11: every record carries the Ondelune etching in a smooth run-out band beside the label, like a
    // pressing plant's hand-cut matrix: the name at the top, a small matrix number opposite. Built once per size.
    val runout: Path = Path().apply {
        fillType = PathFillType.EvenOdd
        addOval(Rect(center, r * RUNOUT_OUTER))
        addOval(Rect(center, r * 0.338f))
    }
    val runoutGloss: Brush = Brush.radialGradient(
        0f to Color(0xFF151518), 0.84f to Color(0xFF151518), 0.93f to Color(0xFF1D1D21), 1f to Color(0xFF101013),
        center = center, radius = r * RUNOUT_OUTER,
    )
    val etchPath: android.graphics.Path = android.graphics.Path().apply {
        addCircle(center.x, center.y, r * RUNOUT_BASELINE, android.graphics.Path.Direction.CW)
    }
    val etchPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL)
        textSize = r * 0.036f
        letterSpacing = 0.42f
    }
    val matrixPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.NORMAL)
        textSize = r * 0.021f
        letterSpacing = 0.22f
    }
    private val etchCirc: Float = (2.0 * PI * r * RUNOUT_BASELINE).toFloat()
    // The name is centred at 12 o'clock (upright), the matrix number at 6 o'clock, as a cutter would scribe them.
    val etchOffset: Float = (etchCirc * 0.75f - etchPaint.measureText(ETCH_WORD) / 2f).coerceAtLeast(0f)
    val matrixOffset: Float = (etchCirc * 0.25f - matrixPaint.measureText(ETCH_MATRIX) / 2f).coerceAtLeast(0f)

    // v0.9 B: a well-played record's softer, warmer sheen, its glossier label, and the tilt's moving glint.
    val wornSheen: Brush = Brush.sweepGradient(
        0.00f to Color.Transparent,
        0.05f to warmth.copy(alpha = 0.10f),
        0.11f to Color.Transparent,
        0.50f to Color.Transparent,
        0.55f to warmth.copy(alpha = 0.07f),
        0.61f to Color.Transparent,
        1.00f to Color.Transparent,
        center = center,
    )
    val labelGloss: Brush = Brush.radialGradient(
        listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0.12f), Color.Transparent),
        center - Offset(r * 0.12f, r * 0.14f),
        r * 0.3f,
    )
    val glintCenter: Offset = center - Offset(r * 0.42f, r * 0.42f)
    val glint: Brush = Brush.radialGradient(
        listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.06f), Color.Transparent),
        glintCenter,
        r * 0.42f,
    )
    // v2.2.0 final: the art-less label's gradient was rebuilt every frame (60-120 Hz); cached per colour.
    private var plainLabelColor: Color = Color.Unspecified
    private var plainLabelBrush: Brush? = null
    fun plainLabel(color: Color): Brush {
        val b = plainLabelBrush
        if (b != null && color == plainLabelColor) return b
        val nb = Brush.radialGradient(listOf(color, color.shade(0.7f)), center, r * 0.34f)
        plainLabelColor = color
        plainLabelBrush = nb
        return nb
    }
}

/** Draws a record with rotating texture and label, a fixed sheen and an edge rim. [ySquash] tilts it into perspective. */
fun DrawScope.drawRecord(
    cache: RecordCache,
    rotation: Float,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    tint: ColorFilter?,
    labelColor: Color,
    ySquash: Float,
    sheenAngle: Float,
    lampAngle: Float,
    lampStrength: Float,
    offset: Offset = Offset.Zero,
    overArt: ImageBitmap? = null,
    overAlpha: Float = 0f,
    sheenAlpha: Float = 1f,
    rimShift: Float = 0f,
    wear: Int = 0,
    wearArt: ImageBitmap? = null,
    glintX: Float = 0f,
    glintY: Float = 0f,
    etched: Boolean = false, // v1.0.12: off; the engraving moved to the plinth (PlinthEtch)
    ring: ImageBitmap? = null, // v2.0: the room's label ring (LabelRings), turning with the record
) {
    val c = cache.center
    val r = cache.r
    // v0.9 B: wear (0..3) softens the white sheen and warms it; the tilt (glintX/Y, -1..1) moves a soft glint.
    val worn = wear.coerceIn(0, 3)
    val whiteSheen = sheenAlpha * (1f - 0.16f * worn)
    // The contact shadow on the mat.
    withTransform({
        translate(offset.x, offset.y)
        scale(1f, ySquash, c)
    }) {
        drawCircle(cache.shadow, r * 1.08f, c + Offset(r * 0.02f, r * 0.06f))
    }
    withTransform({
        translate(offset.x, offset.y)
        scale(1f, ySquash, c)
    }) {
        rotate(rotation, c) {
            if (art != null) {
                clipPath(cache.labelClip) {
                    val side = min(art.width, art.height)
                    drawSpun(art, IntOffset((art.width - side) / 2, (art.height - side) / 2), IntSize(side, side), c, r * 0.34f)
                }
            } else {
                drawCircle(cache.plainLabel(labelColor), r * 0.336f, c) // v2.2.0 final: cached, no per-frame Brush
                drawCircle(cache.accentRing, r * 0.26f, c, style = cache.labelRingStroke)
                drawCircle(cache.accentRing, r * 0.018f, c + Offset(0f, -r * 0.22f))
            }
            // The quiet dissolve (deck and cover screen): the old label fades out over the new one.
            if (overArt != null && overAlpha > 0.01f && overArt.isAlive()) {
                clipPath(cache.labelClip) {
                    val side = min(overArt.width, overArt.height)
                    drawSpun(
                        overArt, IntOffset((overArt.width - side) / 2, (overArt.height - side) / 2), IntSize(side, side), c, r * 0.34f,
                        alpha = overAlpha.coerceIn(0f, 1f),
                    )
                }
            }
            if (vinyl != null) {
                drawSpun(vinyl, IntOffset.Zero, IntSize(vinyl.width, vinyl.height), c, r, colorFilter = tint)
            } else {
                clipPath(cache.annulus) {
                    drawCircle(cache.body, r, c)
                }
                val g = cache.grooveRadii
                for (i in g.indices) {
                    val gap = i == 10 || i == 21 || i == 31
                    drawCircle(
                        Color.White.copy(alpha = if (gap) 0.10f else if (i % 3 == 0) 0.045f else 0.022f),
                        g[i],
                        c,
                        style = if (gap) cache.gapStroke else cache.grooveStroke,
                    )
                }
            }
            // v0.9 B: the scuffs turn with the record (rendered once per level, see RecordWear.kt).
            if (worn > 0 && wearArt != null && wearArt.isAlive()) {
                drawSpun(
                    wearArt, IntOffset.Zero, IntSize(wearArt.width, wearArt.height), c, r,
                    alpha = 0.55f + 0.15f * worn, filterQuality = FilterQuality.Low,
                )
            }
            // v2.0: the room's ring frames the label (its outer edge is the label's edge).
            if (ring != null) {
                drawSpun(ring, IntOffset.Zero, IntSize(ring.width, ring.height), c, r * 0.34f, colorFilter = tint)
            }
            if (etched) drawRunoutEtch(cache, ySquash, rotation, tint)
        }
        clipPath(cache.annulus) {
            rotate(sheenAngle, c) { drawCircle(cache.sheen, r, c, alpha = whiteSheen.coerceIn(0f, 1f)) }
            if (worn > 0) rotate(sheenAngle + 5f, c) { drawCircle(cache.wornSheen, r, c, alpha = (sheenAlpha * 0.45f * worn).coerceIn(0f, 1f)) }
            if (lampStrength > 0.01f) rotate(lampAngle, c) { drawCircle(cache.lampSheen, r, c, alpha = lampStrength.coerceIn(0f, 1f)) }
            // v0.9 B: the tilt's glint glides over the grooves, like a lamp's reflection when the record is turned to it.
            val gm = kotlin.math.abs(glintX) + kotlin.math.abs(glintY)
            if (gm > 0.02f) {
                translate(glintX * r * 0.55f, glintY * r * 0.55f) {
                    drawCircle(cache.glint, r * 0.42f, cache.glintCenter, alpha = (gm * 1.6f).coerceIn(0f, 1f) * sheenAlpha.coerceIn(0f, 1f))
                }
            }
        }
        drawCircle(Color.White.copy(alpha = 0.10f), r, c, style = cache.rimStroke)
        drawArc(
            Color.White.copy(alpha = 0.22f), 200f + rimShift, 140f, false,
            Offset(c.x - r, c.y - r), Size(r * 2, r * 2),
            style = cache.rimArcStroke,
        )
        drawCircle(cache.labelShade, r * 0.336f, c)
        // v0.9 B: a much-played label is a little glossier, from the hands.
        if (worn > 0) clipPath(cache.labelClip) { drawCircle(cache.labelGloss, r * 0.3f, c - Offset(r * 0.12f, r * 0.14f), alpha = 0.06f * worn) }
        drawCircle(cache.spindle, r * 0.024f, c)
    }
}

/**
 * A square image of half-size [half] centred exactly on [c] inside the record's rotation. The destination is whole
 * pixels, so the sub-pixel remainder is a translate: rounding the corner and the size separately left the label and
 * the vinyl up to half a pixel off the spindle, and they wobbled as they turned.
 */
private fun DrawScope.drawSpun(
    image: ImageBitmap,
    srcOffset: IntOffset,
    srcSize: IntSize,
    c: Offset,
    half: Float,
    alpha: Float = 1f,
    filterQuality: FilterQuality = FilterQuality.High,
    colorFilter: ColorFilter? = null,
) {
    // v2.2.0 final2: exact centring on the spindle (no eccentric wobble of the label art / grooves while spinning)
    val side = (half * 2f).roundToInt().coerceAtLeast(1)
    val x0 = c.x - side / 2f
    val y0 = c.y - side / 2f
    val ix = floor(x0).toInt()
    val iy = floor(y0).toInt()
    translate(x0 - ix, y0 - iy) {
        drawImage(
            image = image,
            srcOffset = srcOffset,
            srcSize = srcSize,
            dstOffset = IntOffset(ix, iy),
            dstSize = IntSize(side, side),
            alpha = alpha,
            colorFilter = colorFilter,
            filterQuality = filterQuality,
        )
    }
}

/**
 * Only the record's groove sheen and lamp glint, drawn again over a night-tinted record (at a partial
 * [alpha]) so its own shine survives the night tint.
 */
fun DrawScope.drawGrooveSheen(cache: RecordCache, ySquash: Float, sheenAngle: Float, lampAngle: Float, lampStrength: Float, alpha: Float) {
    if (alpha <= 0.01f) return
    val c = cache.center
    val r = cache.r
    withTransform({ scale(1f, ySquash, c) }) {
        clipPath(cache.annulus) {
            rotate(sheenAngle, c) { drawCircle(cache.sheen, r, c, alpha = alpha.coerceIn(0f, 1f)) }
            if (lampStrength > 0.01f) rotate(lampAngle, c) { drawCircle(cache.lampSheen, r, c, alpha = (lampStrength * alpha).coerceIn(0f, 1f)) }
        }
    }
}

/** Reusable paths and strokes for the tonearm, so frames do not allocate. */
class ArmPaths {
    /** v2.0: the photographed arm's matrices and paints. */
    val photoPaints = ArmSpritePaints()
    val tube = Path()
    val shadow = Path()
    private var lastW = -1f
    var thick = Stroke(1f)
    var mid = Stroke(1f)
    var light = Stroke(1f)
    var spec = Stroke(1f)
    var shadowStroke = Stroke(1f)

    fun strokes(w: Float) {
        if (w == lastW) return
        lastW = w
        thick = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        mid = Stroke(w * 0.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        light = Stroke(w * 0.3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        spec = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        shadowStroke = Stroke(w * 1.3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
}

/** [sx], [sy]: the tilt's shift of the highlights, in tube widths (v0.7 tilt-reactive light). */
private fun DrawScope.metalTube(path: Path, metal: Metal, paths: ArmPaths, w: Float, sx: Float = 0f, sy: Float = 0f) {
    drawPath(path, metal.dark, style = paths.thick)
    translate(-w * 0.10f + w * sx * 0.5f, -w * 0.14f + w * sy * 0.5f) { drawPath(path, metal.mid, style = paths.mid) }
    translate(-w * 0.18f + w * sx, -w * 0.26f + w * sy) { drawPath(path, metal.light, style = paths.light) }
    translate(-w * 0.2f + w * sx * 1.2f, -w * 0.3f + w * sy * 1.2f) { drawPath(path, metal.spec.copy(alpha = 0.85f), style = paths.spec) }
}

/** Headshell direction: the arm direction turned toward the record centre by the offset angle. */
private fun headDir(ux: Float, uy: Float, sx: Float, sy: Float, offset: Float): Offset {
    val ca = cos(offset)
    val sa = sin(offset)
    val ax = ux * ca - uy * sa
    val ay = ux * sa + uy * ca
    val bx = ux * ca + uy * sa
    val by = -ux * sa + uy * ca
    // Prefer the direction pointing more toward the centre (-S).
    return if (-(ax * sx + ay * sy) > -(bx * sx + by * sy)) Offset(ax, ay) else Offset(bx, by)
}

/** The tonearm in perspective, built in platter-plane coordinates and projected with height. */
fun DrawScope.drawRoomArm(
    geo: RoomGeo,
    pos: Float,
    lift: Float,
    metal: Metal,
    thickness: Float,
    sShape: Boolean,
    paths: ArmPaths,
    swayX: Float = 0f,
    specX: Float = 0f,
    specY: Float = 0f,
    photo: ArmDesign? = null,
) {
    // v2.0: the photographed arm (cut from the approved concepts) when the room has one; else the code arm.
    if (photo != null && drawPhotoArm(geo, pos, lift, photo, paths.photoPaints, swayX)) return
    val solver = geo.arm
    val a = solver.angleAt(pos)
    val ux = cos(a)
    val uy = sin(a)
    val len = solver.length
    val px = solver.px
    val py = solver.py
    val sx = px + len * ux
    val sy = py + len * uy
    val head = len * 0.16f
    val hd = headDir(ux, uy, sx, sy, 0.38f)
    val h0x = sx - hd.x * head
    val h0y = sy - hd.y * head
    val liftH = lift * geo.armH * 0.24f
    val hHead = geo.armH * 0.24f + liftH
    val w = geo.recRx * 0.022f * thickness
    paths.strokes(w)

    val ax = h0x - px
    val ay = h0y - py
    val al = hypot(ax, ay).coerceAtLeast(1e-4f)
    val nx = -ay / al
    val ny = ax / al
    val tube = paths.tube
    val shadow = paths.shadow
    tube.reset()
    shadow.reset()
    val n = 14
    for (i in 0..n) {
        val t = i / n.toFloat()
        val lateral = if (sShape) 0.075f * al * sin(2f * PI.toFloat() * t) * (1f - 0.25f * t) else 0f
        val qx = px + ax * t + nx * lateral
        val qy = py + ay * t + ny * lateral
        val hh = geo.armH + (hHead - geo.armH) * t
        val p = geo.project(qx, qy, hh)
        val ps = geo.project(qx, qy, 0f)
        if (i == 0) tube.moveTo(p.x + swayX, p.y) else tube.lineTo(p.x + swayX, p.y)
        if (t >= 0.4f) {
            if (shadow.isEmpty) shadow.moveTo(ps.x + w * 1.2f, ps.y + w * 0.9f) else shadow.lineTo(ps.x + w * 1.2f, ps.y + w * 0.9f)
        }
    }
    val hs0 = geo.project(h0x, h0y, 0f)
    val ss = geo.project(sx, sy, 0f)
    shadow.lineTo(hs0.x + w * 1.2f, hs0.y + w * 0.9f)
    shadow.lineTo(ss.x + w * 1.2f, ss.y + w * 0.9f)
    drawPath(shadow, Color.Black.copy(alpha = 0.28f * (1f - lift * 0.6f)), style = paths.shadowStroke)

    // Counterweight stub behind the pivot, joining the tower.
    val pivotTop = geo.project(px, py, geo.armH)
    val bx = -ux
    val by = -uy
    val stubEnd = geo.project(px + bx * len * 0.26f, py + by * len * 0.26f, geo.armH - liftH * 0.2f)
    val cw0 = geo.project(px + bx * len * 0.15f, py + by * len * 0.15f, geo.armH - liftH * 0.12f)
    drawLine(metal.dark, Offset(pivotTop.x + swayX, pivotTop.y), Offset(stubEnd.x + swayX, stubEnd.y), w * 0.8f, StrokeCap.Round)
    drawLine(metal.mid, Offset(pivotTop.x + swayX, pivotTop.y - w * 0.15f), Offset(stubEnd.x + swayX, stubEnd.y - w * 0.15f), w * 0.4f, StrokeCap.Round)
    drawLine(Color.Black.copy(alpha = 0.6f), Offset(cw0.x + swayX, cw0.y), Offset(stubEnd.x + swayX, stubEnd.y), w * 3.6f, StrokeCap.Butt)
    drawLine(metal.dark, Offset(cw0.x + swayX, cw0.y), Offset(stubEnd.x + swayX, stubEnd.y), w * 3.2f, StrokeCap.Butt)
    drawLine(metal.mid, Offset(cw0.x + swayX, cw0.y - w * 0.5f), Offset(stubEnd.x + swayX, stubEnd.y - w * 0.5f), w * 1.8f, StrokeCap.Butt)
    drawLine(metal.light, Offset(cw0.x + swayX, cw0.y - w * 0.9f), Offset(stubEnd.x + swayX, stubEnd.y - w * 0.9f), w * 0.5f, StrokeCap.Butt)

    metalTube(tube, metal, paths, w, specX, specY)

    // Headshell, cartridge and finger lift
    val hA = geo.project(h0x, h0y, hHead)
    val hB = geo.project(sx, sy, hHead)
    val stylus = geo.project(sx, sy, liftH)
    val cartTop = geo.project(sx - hd.x * head * 0.3f, sy - hd.y * head * 0.3f, hHead)
    drawLine(metal.dark, Offset(hA.x + swayX, hA.y), Offset(hB.x + swayX, hB.y), w * 2.4f, StrokeCap.Round)
    drawLine(metal.mid, Offset(hA.x + swayX, hA.y - w * 0.3f), Offset(hB.x + swayX, hB.y - w * 0.3f), w * 1.5f, StrokeCap.Round)
    drawLine(metal.light, Offset(hA.x + swayX, hA.y - w * 0.6f), Offset(hB.x + swayX, hB.y - w * 0.6f), w * 0.5f, StrokeCap.Round)
    drawLine(Color(0xFF0C0C0E), Offset(cartTop.x + swayX, cartTop.y + w * 0.6f), Offset(stylus.x + swayX, stylus.y), w * 1.6f, StrokeCap.Butt)
    drawLine(metal.mid.copy(alpha = 0.7f), Offset(cartTop.x + swayX, cartTop.y + w * 0.6f), Offset(stylus.x + swayX, stylus.y), w * 0.25f, StrokeCap.Butt)
    val fx0 = h0x + hd.x * head * 0.45f
    val fy0 = h0y + hd.y * head * 0.45f
    val side = if (fx0 * hd.y - fy0 * hd.x > 0f) 1f else -1f
    val f0 = geo.project(fx0, fy0, hHead)
    val f1 = geo.project(fx0 + hd.y * head * 0.5f * side, fy0 - hd.x * head * 0.5f * side, hHead + w * 0.5f)
    drawLine(metal.light, Offset(f0.x + swayX, f0.y), Offset(f1.x + swayX, f1.y), w * 0.45f, StrokeCap.Round)
    drawCircle(metal.light, w * 0.9f, Offset(pivotTop.x + swayX, pivotTop.y))
    drawCircle(metal.spec.copy(alpha = 0.7f), w * 0.35f, Offset(pivotTop.x + swayX - w * 0.25f + w * specX, pivotTop.y - w * 0.25f + w * specY))
}

/** A breathing radial glow; [brush] is cached per warmth colour. */
fun DrawScope.drawLampGlow(c: Offset, r: Float, brush: Brush, intensity: Float) {
    drawCircle(brush, r, c, alpha = intensity.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
}

/** Fine strobe dots on the platter rim; they appear to stand still at the right speed. No coloured light. */
fun DrawScope.drawStrobe(center: Offset, r: Float, ySquash: Float, rotation: Float, velocity: Float) {
    val lit = (velocity / 200f).coerceIn(0f, 1f)
    withTransform({ scale(1f, ySquash, center) }) {
        rotate(rotation, center) {
            val dots = 90
            for (i in 0 until dots) {
                val a = (i * 2 * PI / dots).toFloat()
                val p = Offset(center.x + cos(a) * r, center.y + sin(a) * r)
                drawCircle(Color(0xFFD8D8DC).copy(alpha = 0.22f + 0.18f * lit), r * 0.005f, p)
            }
        }
    }
}

/** 2.15.0: the code-drawn record box's front rect and two brushes, built once per box and palette (were per frame). */
class RecordBoxCache(val box: Rect, val pal: Palette) {
    val front = Rect(box.left, box.top + box.height * 0.38f, box.right, box.bottom)
    val shadow: Brush = Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), Offset(box.center.x, box.bottom), box.width * 0.62f)
    val face: Brush = pal.background.shade(1.9f).let { wood -> Brush.verticalGradient(listOf(wood, wood.shade(0.55f)), front.top, front.bottom) }
}

/** A small record box drawn in code, for skins without one in their art (or without art at all). */
// 2.15.0: [cache] is used when it was built for this same box and palette; else one is built here as before.
fun DrawScope.drawProceduralRecordBox(box: Rect, pal: Palette, cache: RecordBoxCache? = null) {
    val w = box.width
    val h = box.height
    if (w <= 2f || h <= 2f) return
    val k = if (cache != null && cache.box == box && cache.pal == pal) cache else RecordBoxCache(box, pal)
    val front = k.front
    // Contact shadow
    drawOval(
        k.shadow,
        Offset(box.left - w * 0.1f, box.bottom - h * 0.12f),
        Size(w * 1.2f, h * 0.3f),
    )
    // Sleeves standing in the box
    val sleeves = 7
    for (i in 0 until sleeves) {
        val f = i / (sleeves - 1f)
        val x0 = box.left + w * (0.08f + 0.80f * f)
        val top = box.top + h * (0.06f + 0.10f * ((i * 37) % 5) / 4f)
        val col = when (i % 4) {
            0 -> pal.accent.shade(0.55f)
            1 -> pal.background.shade(2.6f)
            2 -> Color(0xFF2A2522)
            else -> pal.glow.shade(0.45f)
        }
        drawRect(col, Offset(x0, top), Size(w * 0.1f, front.top - top + 2f))
        drawLine(Color.White.copy(alpha = 0.12f), Offset(x0, top), Offset(x0 + w * 0.1f, top), 1f)
    }
    // Front face
    drawRoundRect(
        k.face,
        front.topLeft, front.size, CornerRadius(h * 0.05f),
    )
    drawLine(pal.accent.copy(alpha = 0.55f), Offset(front.left, front.top), Offset(front.right, front.top), 1.4f)
    drawLine(Color.Black.copy(alpha = 0.35f), Offset(front.left, front.top + 2f), Offset(front.right, front.top + 2f), 1f)
    // A finger notch
    drawRoundRect(
        Color.Black.copy(alpha = 0.45f),
        Offset(front.center.x - w * 0.12f, front.top + front.height * 0.28f),
        Size(w * 0.24f, front.height * 0.16f),
        CornerRadius(front.height * 0.08f),
    )
}

// ---------------------------------------------------------------- The dead-wax etching (the easter egg)

/** The run-out ("dead wax") band between the label and the last groove, as fractions of the record radius. */
/** v1.0.11: the run-out band's outer edge and the etching's baseline, as fractions of the record radius. */
const val RUNOUT_OUTER = 0.402f
const val RUNOUT_BASELINE = 0.357f
const val ETCH_WORD = "ONDELUNE"
const val ETCH_MATRIX = "ODL · 001 · A1"

/**
 * v1.0.11: the Ondelune etching, drawn in the record's own turning plane (it spins with the record). A smooth
 * run-out band, then each letter as a dark cut with a hair-thin bright edge one screen pixel towards the top,
 * so the engraving catches the room's light whichever way the record has turned. Skipped on tiny records.
 */
private fun DrawScope.drawRunoutEtch(cache: RecordCache, sq: Float, rotation: Float, tint: ColorFilter?) {
    val c = cache.center
    val r = cache.r
    if (r < 48f) return
    drawPath(cache.runout, cache.runoutGloss, colorFilter = tint)
    drawCircle(Color.Black.copy(alpha = 0.5f), r * RUNOUT_OUTER, c, style = cache.runoutOuterStroke)
    drawCircle(Color.White.copy(alpha = 0.07f), r * (RUNOUT_OUTER - 0.005f), c, style = cache.runoutInnerStroke)
    // One screen pixel up, expressed in the rotated, squashed record plane.
    val a = Math.toRadians(-rotation.toDouble())
    val oy = -1.1f / sq.coerceAtLeast(0.05f)
    val ex = (-sin(a) * oy).toFloat()
    val ey = (cos(a) * oy).toFloat()
    val p = cache.etchPaint
    val m = cache.matrixPaint
    drawIntoCanvas { cv ->
        val nc = cv.nativeCanvas
        p.color = android.graphics.Color.argb(215, 3, 3, 4)
        m.color = android.graphics.Color.argb(185, 3, 3, 4)
        nc.drawTextOnPath(ETCH_WORD, cache.etchPath, cache.etchOffset, 0f, p)
        nc.drawTextOnPath(ETCH_MATRIX, cache.etchPath, cache.matrixOffset, 0f, m)
        nc.save()
        nc.translate(ex, ey)
        p.color = android.graphics.Color.argb(135, 255, 242, 218)
        m.color = android.graphics.Color.argb(95, 255, 242, 218)
        nc.drawTextOnPath(ETCH_WORD, cache.etchPath, cache.etchOffset, 0f, p)
        nc.drawTextOnPath(ETCH_MATRIX, cache.etchPath, cache.matrixOffset, 0f, m)
        nc.restore()
    }
}

const val DEAD_WAX_INNER = 0.343f
const val DEAD_WAX_OUTER = 0.44f
private const val ETCH_BASELINE = 0.362f

/** The egg's timeline, in seconds after the backspin: the raking light crosses the record once. */
const val EGG_SWEEP_START = 1.4f
const val EGG_SWEEP_END = 4.5f

/** The camera scale at which the run-out ring fills about 85% of the smaller side of a [boxW] x [boxH] deck. */
fun eggScaleFor(boxW: Float, boxH: Float, recR: Float): Float =
    (0.85f * min(boxW, boxH) / (2f * DEAD_WAX_OUTER * recR.coerceAtLeast(1f))).coerceIn(1f, 10f)

/**
 * Everything the etching draws with: paints, the ring and disc paths, the light's brushes and the text's
 * measured offsets. [prepare] rebuilds them only when the record's centre, size or typeface changes, so a
 * frame allocates nothing.
 */
class EggEtch {
    val script = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val sans = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val circle = android.graphics.Path()
    val layer = Paint()
    val glintLayer = Paint()
    val fadeLayer = Paint()
    var ring = Path()
        private set
    var disc = Path()
        private set
    var gloss: Brush = Brush.radialGradient(listOf(Color.Transparent, Color.Transparent))
        private set
    var sheen: Brush = gloss
        private set
    var band: Brush = gloss
        private set
    var glintMask: Brush = gloss
        private set
    var reveal: Brush = gloss
        private set
    var medallion: Brush = gloss
        private set
    var bounds: Rect = Rect.Zero
        private set
    var waxOuterHi = Stroke(1f)
        private set
    var waxOuterEdge = Stroke(1f)
        private set
    var waxInnerHi = Stroke(1f)
        private set
    var bandW = 1f
        private set
    var mainOffset = 0f
        private set
    var matrixOffset = 0f
        private set
    private var lastC = Offset(-1f, -1f)
    private var lastR = -1f
    private var lastScript: android.graphics.Typeface? = null
    private var lastBody: android.graphics.Typeface? = null // 2.15.0: a new body face re-derives the thin face
    private var thin: android.graphics.Typeface? = null

    fun prepare(c: Offset, r: Float, display: android.graphics.Typeface, body: android.graphics.Typeface) {
        if (c == lastC && r == lastR && display === lastScript && body === lastBody) return
        lastC = c
        lastR = r
        if (display !== lastScript || body !== lastBody) {
            lastScript = display
            lastBody = body
            thin = runCatching { android.graphics.Typeface.create(body, 300, false) }.getOrNull() ?: body
        }
        ring = Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(Rect(c, r * DEAD_WAX_OUTER))
            addOval(Rect(c, r * DEAD_WAX_INNER))
        }
        disc = Path().apply { addOval(Rect(c, r * 0.985f)) }
        gloss = Brush.radialGradient(
            0f to Color(0xFF1B1B1F), 0.82f to Color(0xFF1B1B1F), 0.9f to Color(0xFF222227), 1f to Color(0xFF121215),
            center = c, radius = r * DEAD_WAX_OUTER,
        )
        sheen = Brush.sweepGradient(
            0.00f to Color.Transparent, 0.06f to Color.White.copy(alpha = 0.13f), 0.14f to Color.Transparent,
            0.50f to Color.Transparent, 0.56f to Color.White.copy(alpha = 0.09f), 0.64f to Color.Transparent,
            1.00f to Color.Transparent,
            center = c,
        )
        bandW = r * 0.16f
        val warmWhite = Color(0xFFFFF3E0)
        band = Brush.horizontalGradient(
            0f to Color.Transparent,
            0.28f to warmWhite.copy(alpha = 0.06f),
            0.42f to warmWhite.copy(alpha = 0.34f),
            0.5f to warmWhite.copy(alpha = 0.78f),
            0.58f to warmWhite.copy(alpha = 0.34f),
            0.72f to warmWhite.copy(alpha = 0.06f),
            1f to Color.Transparent,
            startX = -bandW, endX = bandW,
        )
        glintMask = Brush.horizontalGradient(
            0f to Color.Transparent, 0.3f to Color.Black.copy(alpha = 0.35f), 0.5f to Color.Black,
            0.7f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent,
            startX = -bandW * 1.5f, endX = bandW * 1.5f,
        )
        reveal = Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = -bandW * 0.7f, endX = bandW * 0.7f)
        medallion = Brush.radialGradient(
            0f to Color(0xF20B0B0D), 0.78f to Color(0xF20B0B0D), 0.9f to Color(0x990B0B0D), 1f to Color.Transparent,
            center = c, radius = r * 0.56f,
        )
        bounds = Rect(c, r * 0.6f)
        waxOuterHi = Stroke(max(1f, r * 0.003f))
        waxOuterEdge = Stroke(max(1f, r * 0.004f))
        waxInnerHi = Stroke(max(1f, r * 0.002f))
        // The inscription and the matrix number share the ring; both shrink together if they would not fit.
        val rb = r * ETCH_BASELINE
        circle.reset()
        circle.addCircle(0f, 0f, rb, android.graphics.Path.Direction.CW)
        val circ = (2.0 * PI * rb).toFloat()
        var t = r * 0.07f
        script.typeface = display
        script.letterSpacing = 0.08f
        script.textAlign = android.graphics.Paint.Align.LEFT
        sans.typeface = thin
        sans.letterSpacing = 0.18f
        sans.textAlign = android.graphics.Paint.Align.LEFT
        for (pass in 0 until 2) {
            script.textSize = t
            sans.textSize = t * 0.6f
            val total = script.measureText(EGG_INSCRIPTION) + sans.measureText(EGG_MATRIX) + r * 0.24f
            val fit = 0.92f * circ / total.coerceAtLeast(1f)
            if (fit >= 1f) break
            t *= fit
        }
        // Both are centred at the path's 9 o'clock (half way along it); the canvas turns them into place.
        mainOffset = (circ / 2f - script.measureText(EGG_INSCRIPTION) / 2f).coerceAtLeast(0f)
        matrixOffset = (circ / 2f - sans.measureText(EGG_MATRIX) / 2f).coerceAtLeast(0f)
    }
}

const val EGG_INSCRIPTION = "pressed by hand · Himanshu Jangra · aka Ansh"
const val EGG_MATRIX = "No. 1 of 1"

/** The run-out band as a smooth, slightly glossy ring with no grooves (part of the record; [vis] fades it in). */
fun DrawScope.drawDeadWax(etch: EggEtch, c: Offset, sq: Float, sheenAngle: Float, vis: Float, medallion: Boolean = false) {
    if (vis <= 0.01f) return
    val a = vis.coerceIn(0f, 1f)
    val r = etch.bounds.width / 1.2f
    withTransform({ scale(1f, sq, c) }) {
        if (medallion) drawCircle(etch.medallion, r * 0.56f, c, alpha = a)
        drawPath(etch.ring, etch.gloss, alpha = a)
        rotate(sheenAngle, c) { drawPath(etch.ring, etch.sheen, alpha = a) }
        drawCircle(Color.White.copy(alpha = 0.07f * a), r * (DEAD_WAX_OUTER - 0.004f), c, style = etch.waxOuterHi)
        drawCircle(Color.Black.copy(alpha = 0.55f * a), r * DEAD_WAX_OUTER, c, style = etch.waxOuterEdge)
        drawCircle(Color.White.copy(alpha = 0.05f * a), r * (DEAD_WAX_INNER + 0.003f), c, style = etch.waxInnerHi)
    }
}

/**
 * The etched inscription, written once around the dead wax with the matrix number opposite, and the raking
 * light that sweeps across the record once (left to right) between [EGG_SWEEP_START] and [EGG_SWEEP_END]:
 * the letters appear as it passes and catch it most where it is, then stay faintly visible. Each glyph is a
 * dark cut with a hair-thin bright edge offset towards the light. [zoom] is the camera's current scale (so
 * the edge stays about one screen pixel); [sweep] false (Remove animations) simply fades the text in.
 */
fun DrawScope.drawEtching(
    etch: EggEtch,
    c: Offset,
    sq: Float,
    rotation: Float,
    egg: Float,
    vis: Float,
    zoom: Float,
    boxW: Float,
    sweep: Boolean,
    lampDir: Offset,
) {
    if (egg < 0f || vis <= 0.01f) return
    val r = etch.bounds.width / 1.2f
    val p = ((egg - EGG_SWEEP_START) / (EGG_SWEEP_END - EGG_SWEEP_START)).coerceIn(0f, 1f)
    val sweeping = sweep && egg >= EGG_SWEEP_START && p < 1f
    val pe = 0.5f - 0.5f * cos(PI.toFloat() * p)
    val span = max(r * 0.6f, boxW * 0.5f / zoom.coerceAtLeast(1f)) * 1.1f
    val bandX = c.x - span + 2f * span * pe
    val textA = if (sweep) {
        if (egg < EGG_SWEEP_START) 0f else 0.55f
    } else {
        0.8f * ((egg - 1.2f) / 1.2f).coerceIn(0f, 1f)
    }
    // The light's side, in screen terms: towards the band while it passes, then towards the lamp.
    var lx = if (sweeping) (if (bandX >= c.x) 1f else -1f) else lampDir.x
    var ly = if (sweeping) -0.35f else lampDir.y
    val ll = hypot(lx, ly).coerceAtLeast(0.001f)
    val px = 1.25f / zoom.coerceAtLeast(1f)
    lx = lx / ll * px
    ly = ly / ll * px
    val dark = android.graphics.Color.argb(235, 4, 4, 5)
    val bright = android.graphics.Color.argb(255, 255, 244, 226)
    val brightSoft = android.graphics.Color.argb(150, 255, 244, 226)
    val sqv = sq.coerceAtLeast(0.05f)
    if (textA > 0.01f) {
        etch.layer.alpha = (textA * vis).coerceIn(0f, 1f)
        drawIntoCanvas { canvas ->
            canvas.saveLayer(etch.bounds, etch.layer)
            val nc = canvas.nativeCanvas
            etchText(nc, etch, c, sqv, rotation, 0f, 0f, dark)
            etchText(nc, etch, c, sqv, rotation, lx, ly / sqv, brightSoft)
        }
        if (sweeping) {
            withTransform({
                scale(1f, sq, c)
                translate(bandX, c.y)
                rotate(14f, Offset.Zero)
            }) {
                drawRect(etch.reveal, Offset(-r * 3f, -r * 3f), Size(r * 6f, r * 6f), blendMode = BlendMode.DstIn)
            }
        }
        drawIntoCanvas { it.restore() }
    }
    if (!sweeping) return
    val env = min(1f, min(p * 7f, (1f - p) * 7f)).coerceIn(0f, 1f)
    // The letters catch the light most where the band is.
    etch.glintLayer.alpha = (vis * env).coerceIn(0f, 1f)
    drawIntoCanvas { canvas ->
        canvas.saveLayer(etch.bounds, etch.glintLayer)
        etchText(canvas.nativeCanvas, etch, c, sqv, rotation, lx, ly / sqv, bright)
    }
    withTransform({
        scale(1f, sq, c)
        translate(bandX, c.y)
        rotate(14f, Offset.Zero)
    }) {
        // The mask covers the whole layer (it is clear beyond the band), so DstIn removes every other letter.
        drawRect(etch.glintMask, Offset(-r * 3f, -r * 3f), Size(r * 6f, r * 6f), blendMode = BlendMode.DstIn)
    }
    drawIntoCanvas { it.restore() }
    // The raking light itself: a narrow, soft, warm-white band crossing the record at a low angle.
    withTransform({ scale(1f, sq, c) }) {
        clipPath(etch.disc) {
            withTransform({
                translate(bandX, c.y)
                rotate(14f, Offset.Zero)
            }) {
                drawRect(etch.band, Offset(-etch.bandW, -r * 3f), Size(etch.bandW * 2f, r * 6f), alpha = 0.55f * vis * env, blendMode = BlendMode.Plus)
            }
        }
    }
}

/** One pass of the inscription and the matrix number, offset by ([dx], [dy]) in the squashed record plane. */
private fun etchText(nc: android.graphics.Canvas, etch: EggEtch, c: Offset, sq: Float, rotation: Float, dx: Float, dy: Float, color: Int) {
    etch.script.color = color
    etch.sans.color = color
    nc.save()
    nc.translate(c.x, c.y)
    nc.scale(1f, sq)
    nc.translate(dx, dy)
    nc.save()
    nc.rotate(rotation + 90f)
    nc.drawTextOnPath(EGG_INSCRIPTION, etch.circle, etch.mainOffset, 0f, etch.script)
    nc.restore()
    nc.rotate(rotation - 90f)
    nc.drawTextOnPath(EGG_MATRIX, etch.circle, etch.matrixOffset, 0f, etch.sans)
    nc.restore()
}
