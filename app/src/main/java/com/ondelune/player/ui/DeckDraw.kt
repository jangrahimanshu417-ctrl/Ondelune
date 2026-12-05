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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class Metal(val dark: Color, val mid: Color, val light: Color, val spec: Color)

fun metalFor(style: String): Metal = when (style) {
    "chrome" -> Metal(Color(0xFF45484E), Color(0xFFB5BAC2), Color(0xFFE9EDF2), Color.White)
    "black" -> Metal(Color(0xFF050506), Color(0xFF1E1E22), Color(0xFF4A4A52), Color(0xFFA0A0AA))
    "brass" -> Metal(Color(0xFF5A3C14), Color(0xFFB4863A), Color(0xFFE6C27A), Color(0xFFFFEDC0))
    else -> Metal(Color(0xFF6A4C1E), Color(0xFFC9A35B), Color(0xFFEED596), Color(0xFFFFF5DA))
}

fun Color.shade(f: Float): Color = Color((red * f).coerceIn(0f, 1f), (green * f).coerceIn(0f, 1f), (blue * f).coerceIn(0f, 1f), alpha)

/** Draws a plate image through the crop-to-fill transform. */
fun DrawScope.drawPlate(plate: ImageBitmap, fit: PlateFit) {
    // Plates of a skin that was just switched away from are recycled a few seconds later.
    if (plate.asAndroidBitmap().isRecycled) return
    drawImage(
        image = plate,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(plate.width, plate.height),
        dstOffset = IntOffset(fit.ox.roundToInt(), fit.oy.roundToInt()),
        dstSize = IntSize(fit.dstW.roundToInt(), fit.dstH.roundToInt()),
        filterQuality = FilterQuality.High,
    )
}

/** Fallback when no plate image is available: a gradient room with a plinth, platter and arm tower drawn from the coordinates. */
fun DrawScope.drawProceduralRoom(geo: RoomGeo, pal: Palette, metal: Metal) {
    val w = size.width
    val h = size.height
    val bg = pal.background
    drawRect(Brush.verticalGradient(0f to bg.shade(1.5f), 0.5f to bg, 1f to bg.shade(0.35f)))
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
        Brush.verticalGradient(listOf(bg.shade(0.7f), Color(0xFF030408)), geo.plinthFrontY, h),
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
    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.10f)), y0, y1), Offset(x0, y0), Size(x1 - x0, y1 - y0))
    drawLine(pal.accent.copy(alpha = 0.35f), Offset(x0, y0), Offset(x1, y0), 1.5f)
    val edge = geo.fit.dstH * 0.022f
    drawRect(Brush.verticalGradient(listOf(Color(0x66BFD3E6), Color(0x2240505C)), y1, y1 + edge), Offset(x0, y1), Size(x1 - x0, edge))
    drawLine(pal.accentBright.copy(alpha = 0.5f), Offset(x0, y1), Offset(x1, y1), 1.2f)
    for (fx in listOf(x0 + (x1 - x0) * 0.06f, x1 - (x1 - x0) * 0.06f)) {
        drawOval(Brush.verticalGradient(listOf(metal.light, metal.dark)), Offset(fx - edge * 1.6f, y1 + edge), Size(edge * 3.2f, edge * 1.1f))
    }
    // Platter
    val thick = geo.platRy * 0.22f
    drawOval(Color.Black.copy(alpha = 0.5f), Offset(geo.center.x - geo.platRx * 1.02f, geo.center.y - geo.platRy + thick * 1.6f), Size(geo.platRx * 2.04f, geo.platRy * 2.04f))
    drawOval(
        Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), geo.center.x - geo.platRx, geo.center.x + geo.platRx),
        Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy + thick),
        Size(geo.platRx * 2, geo.platRy * 2),
    )
    drawOval(
        Brush.radialGradient(listOf(Color(0xFF1A1A1E), Color(0xFF0A0A0C)), geo.center, geo.platRx),
        Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy),
        Size(geo.platRx * 2, geo.platRy * 2),
    )
    drawOval(metal.mid.copy(alpha = 0.8f), Offset(geo.center.x - geo.platRx, geo.center.y - geo.platRy), Size(geo.platRx * 2, geo.platRy * 2), style = Stroke(2f))
    // Arm tower
    val top = geo.fit.pt(geo.spec.armTop.x, geo.spec.armTop.y)
    val base = geo.fit.pt(geo.spec.armBase.x, geo.spec.armBase.y)
    val tw = geo.platRx * 0.10f
    drawOval(Color.Black.copy(alpha = 0.45f), Offset(base.x - tw * 1.4f, base.y - tw * 0.3f), Size(tw * 2.8f, tw * 0.9f))
    drawRect(
        Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), base.x - tw * 0.5f, base.x + tw * 0.5f),
        Offset(base.x - tw * 0.5f, top.y),
        Size(tw, base.y - top.y),
    )
    drawOval(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), base.x - tw, base.x + tw), Offset(base.x - tw, base.y - tw * 0.3f), Size(tw * 2f, tw * 0.6f))
    drawOval(metal.light, Offset(top.x - tw * 0.55f, top.y - tw * 0.2f), Size(tw * 1.1f, tw * 0.4f))
    // Lamp
    val lamp = geo.lamp
    if (lamp != null) {
        val r = geo.lampR
        val shade = Path().apply {
            moveTo(lamp.x - r, lamp.y + r * 0.25f)
            cubicTo(lamp.x - r * 0.9f, lamp.y - r * 0.75f, lamp.x + r * 0.9f, lamp.y - r * 0.75f, lamp.x + r, lamp.y + r * 0.25f)
            close()
        }
        drawRect(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), lamp.x - r * 0.06f, lamp.x + r * 0.06f), Offset(lamp.x - r * 0.06f, lamp.y), Size(r * 0.12f, geo.tabletopY - lamp.y))
        drawOval(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), lamp.x - r * 0.5f, lamp.x + r * 0.5f), Offset(lamp.x - r * 0.5f, geo.tabletopY - r * 0.12f), Size(r, r * 0.24f))
        drawPath(shade, Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), lamp.y - r * 0.6f, lamp.y + r * 0.25f))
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
    zoom: Float = 1f,
) {
    val c = cache.center
    val r = cache.r
    withTransform({
        translate(offset.x, offset.y)
        scale(zoom, zoom * ySquash, c)
    }) {
        drawCircle(cache.shadow, r * 1.08f, c + Offset(r * 0.02f, r * 0.06f))
        rotate(rotation, c) {
            if (art != null) {
                clipPath(cache.labelClip) {
                    val side = min(art.width, art.height)
                    drawImage(
                        image = art,
                        srcOffset = IntOffset((art.width - side) / 2, (art.height - side) / 2),
                        srcSize = IntSize(side, side),
                        dstOffset = IntOffset((c.x - r * 0.34f).roundToInt(), (c.y - r * 0.34f).roundToInt()),
                        dstSize = IntSize((r * 0.68f).roundToInt(), (r * 0.68f).roundToInt()),
                        filterQuality = FilterQuality.High,
                    )
                }
            } else {
                drawCircle(Brush.radialGradient(listOf(labelColor, labelColor.shade(0.7f)), c, r * 0.34f), r * 0.336f, c)
                drawCircle(cache.accentRing, r * 0.26f, c, style = Stroke(max(1f, r * 0.006f)))
                drawCircle(cache.accentRing, r * 0.018f, c + Offset(0f, -r * 0.22f))
            }
            if (vinyl != null) {
                drawImage(
                    image = vinyl,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(vinyl.width, vinyl.height),
                    dstOffset = IntOffset((c.x - r).roundToInt(), (c.y - r).roundToInt()),
                    dstSize = IntSize((r * 2).roundToInt(), (r * 2).roundToInt()),
                    filterQuality = FilterQuality.High,
                    colorFilter = tint,
                )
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
                        style = Stroke(width = if (gap) 1.6f else 1f),
                    )
                }
            }
        }
        clipPath(cache.annulus) {
            rotate(sheenAngle, c) { drawCircle(cache.sheen, r, c) }
            if (lampStrength > 0.01f) rotate(lampAngle, c) { drawCircle(cache.lampSheen, r, c, alpha = lampStrength.coerceIn(0f, 1f)) }
        }
        drawCircle(Color.White.copy(alpha = 0.10f), r, c, style = Stroke(max(1f, r * 0.007f)))
        drawArc(
            Color.White.copy(alpha = 0.22f), 200f, 140f, false,
            Offset(c.x - r, c.y - r), Size(r * 2, r * 2),
            style = Stroke(max(1f, r * 0.006f), cap = StrokeCap.Round),
        )
        drawCircle(cache.labelShade, r * 0.336f, c)
        drawCircle(cache.spindle, r * 0.024f, c)
    }
}

/** Reusable paths and strokes for the tonearm, so frames do not allocate. */
class ArmPaths {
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

private fun DrawScope.metalTube(path: Path, metal: Metal, paths: ArmPaths, w: Float) {
    drawPath(path, metal.dark, style = paths.thick)
    translate(-w * 0.10f, -w * 0.14f) { drawPath(path, metal.mid, style = paths.mid) }
    translate(-w * 0.18f, -w * 0.26f) { drawPath(path, metal.light, style = paths.light) }
    translate(-w * 0.2f, -w * 0.3f) { drawPath(path, metal.spec.copy(alpha = 0.85f), style = paths.spec) }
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
fun DrawScope.drawRoomArm(geo: RoomGeo, pos: Float, lift: Float, metal: Metal, thickness: Float, sShape: Boolean, paths: ArmPaths, swayX: Float = 0f) {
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

    metalTube(tube, metal, paths, w)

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
    drawCircle(metal.spec.copy(alpha = 0.7f), w * 0.35f, Offset(pivotTop.x + swayX - w * 0.25f, pivotTop.y - w * 0.25f))
}

/** The top-down gold tonearm on the cover screen. */
fun DrawScope.drawCoverArm(geo: CoverGeo, pos: Float, lift: Float, metal: Metal, thickness: Float, paths: ArmPaths) {
    val solver = geo.arm
    val a = solver.angleAt(pos)
    val ux = cos(a)
    val uy = sin(a)
    val len = solver.length
    val sx = solver.px + len * ux
    val sy = solver.py + len * uy
    val head = len * 0.15f
    val hd = headDir(ux, uy, sx, sy, 0.42f)
    val h0x = sx - hd.x * head
    val h0y = sy - hd.y * head
    val w = geo.radius * 0.028f * thickness
    paths.strokes(w)
    val grow = 1f + lift * 0.05f
    val shadowOff = Offset(w * (1.0f + lift * 2.2f), w * (1.6f + lift * 3.2f))

    val pivot = geo.pivot
    val hStart = geo.fromPlane(h0x, h0y)
    val ctrl = geo.fromPlane(solver.px + (h0x - solver.px) * 0.55f + hd.y * len * 0.12f, solver.py + (h0y - solver.py) * 0.55f - hd.x * len * 0.12f)
    val tube = paths.tube
    tube.reset()
    tube.moveTo(pivot.x, pivot.y)
    tube.cubicTo(
        pivot.x + (ctrl.x - pivot.x) * 2f / 3f, pivot.y + (ctrl.y - pivot.y) * 2f / 3f,
        hStart.x + (ctrl.x - hStart.x) * 2f / 3f, hStart.y + (ctrl.y - hStart.y) * 2f / 3f,
        hStart.x, hStart.y,
    )
    translate(shadowOff.x, shadowOff.y) { drawPath(tube, Color.Black.copy(alpha = 0.35f), style = paths.shadowStroke) }
    metalTube(tube, metal, paths, w)

    val hEnd = geo.fromPlane(sx, sy)
    val dx = hEnd.x - hStart.x
    val dy = hEnd.y - hStart.y
    val dl = hypot(dx, dy).coerceAtLeast(1f)
    val nx = -dy / dl
    val ny = dx / dl
    val half = w * 1.5f * grow
    val shell = Path().apply {
        moveTo(hStart.x + nx * half * 0.7f, hStart.y + ny * half * 0.7f)
        lineTo(hEnd.x + nx * half, hEnd.y + ny * half)
        lineTo(hEnd.x - nx * half, hEnd.y - ny * half)
        lineTo(hStart.x - nx * half * 0.7f, hStart.y - ny * half * 0.7f)
        close()
    }
    translate(shadowOff.x, shadowOff.y) { drawPath(shell, Color.Black.copy(alpha = 0.4f)) }
    drawPath(shell, Brush.linearGradient(listOf(metal.light, metal.mid, metal.dark), Offset(hEnd.x + nx * half, hEnd.y + ny * half), Offset(hEnd.x - nx * half, hEnd.y - ny * half)))
    drawCircle(metal.dark, w * 0.28f, Offset(hStart.x + dx * 0.45f + nx * half * 0.35f, hStart.y + dy * 0.45f + ny * half * 0.35f))
    drawCircle(metal.dark, w * 0.28f, Offset(hStart.x + dx * 0.45f - nx * half * 0.35f, hStart.y + dy * 0.45f - ny * half * 0.35f))
    drawLine(Color(0xFF0C0C0E), Offset(hEnd.x - dx * 0.18f, hEnd.y - dy * 0.18f), Offset(hEnd.x + dx * 0.06f, hEnd.y + dy * 0.06f), w * 1.8f * grow, StrokeCap.Butt)
    drawLine(metal.light, Offset(hEnd.x - dx * 0.3f + nx * half, hEnd.y - dy * 0.3f + ny * half), Offset(hEnd.x - dx * 0.3f + nx * half * 2.2f, hEnd.y - dy * 0.3f + ny * half * 2.2f), w * 0.5f, StrokeCap.Round)
}

/** A breathing radial glow; [brush] is cached per warmth colour. */
fun DrawScope.drawLampGlow(c: Offset, r: Float, brush: Brush, intensity: Float) {
    drawCircle(brush, r, c, alpha = intensity.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
}

/** Two analogue VU meters side by side in [rect]. */
fun DrawScope.drawVuPair(rect: Rect, left: Float, right: Float, pal: Palette, lit: Boolean) {
    val gap = rect.width * 0.06f
    val w = (rect.width - gap) / 2f
    drawVuMeter(Rect(rect.left, rect.top, rect.left + w, rect.bottom), left, pal, lit)
    drawVuMeter(Rect(rect.left + w + gap, rect.top, rect.right, rect.bottom), right, pal, lit)
}

fun DrawScope.drawVuMeter(rect: Rect, value: Float, pal: Palette, lit: Boolean) {
    val corner = CornerRadius(rect.height * 0.08f)
    drawRoundRect(Color.Black.copy(alpha = 0.5f), rect.topLeft + Offset(3f, 5f), rect.size, corner)
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFFFFF1D2), Color(0xFFE9B868).copy(alpha = if (lit) 1f else 0.6f)), rect.top, rect.bottom),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = corner,
    )
    val pivot = Offset(rect.center.x, rect.bottom + rect.height * 0.30f)
    val radius = rect.height * 1.02f
    val sweep = 92f
    val start = -90f - sweep / 2
    val ink = Color(0xFF2A1C12)
    val zero = vuPosition(0f)
    drawArc(ink.copy(alpha = 0.75f), start, sweep * zero, false, pivot - Offset(radius * 0.82f, radius * 0.82f), Size(radius * 1.64f, radius * 1.64f), style = Stroke(rect.height * 0.018f))
    drawArc(Color(0xFFC62828), start + sweep * zero, sweep * (1f - zero), false, pivot - Offset(radius * 0.82f, radius * 0.82f), Size(radius * 1.64f, radius * 1.64f), style = Stroke(rect.height * 0.05f))
    clipPath(Path().apply { addRoundRect(RoundRect(rect, corner)) }) {
        val a = Math.toRadians((start + sweep * value.coerceIn(0f, 1.04f)).toDouble())
        val tip = pivot + Offset((cos(a) * radius * 0.97f).toFloat(), (sin(a) * radius * 0.97f).toFloat())
        drawLine(Color(0xFF1A1110), pivot, tip, rect.height * 0.02f, StrokeCap.Round)
        drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), rect.topLeft, Offset(rect.left + rect.width * 0.6f, rect.bottom)), rect.topLeft, rect.size)
    }
    drawRoundRect(pal.accent.copy(alpha = 0.5f), rect.topLeft, rect.size, corner, style = Stroke(1.5f))
}

/** Two LED ladders, DJ style. */
fun DrawScope.drawLedPair(rect: Rect, left: Float, right: Float, pal: Palette) {
    val segs = 16
    val rowH = rect.height * 0.36f
    val gap = rect.width * 0.012f
    val segW = (rect.width - gap * (segs - 1)) / segs
    drawRoundRect(Color.Black.copy(alpha = 0.6f), rect.topLeft - Offset(6f, 6f), Size(rect.width + 12f, rect.height + 12f), CornerRadius(6f))
    for (row in 0 until 2) {
        val v = if (row == 0) left else right
        val y = rect.top + row * (rect.height - rowH)
        for (i in 0 until segs) {
            val f = i / (segs - 1f)
            val on = v >= f * 0.95f && v > 0.02f
            val base = when {
                f > 0.85f -> Color(0xFFFF3B30)
                f > 0.65f -> Color(0xFFFFB020)
                else -> pal.glow
            }
            drawRoundRect(if (on) base else base.copy(alpha = 0.12f), Offset(rect.left + i * (segW + gap), y), Size(segW, rowH), CornerRadius(2f))
        }
    }
}

/** Engraved small-caps text, drawn with the native canvas. */
fun DrawScope.drawEngraved(text: String, center: Offset, textSize: Float, color: Color, paint: android.graphics.Paint, typeface: android.graphics.Typeface) {
    drawIntoCanvas { canvas ->
        val nc = canvas.nativeCanvas
        paint.typeface = typeface
        paint.textSize = textSize
        paint.letterSpacing = 0.45f
        paint.textAlign = android.graphics.Paint.Align.CENTER
        val y = center.y + textSize * 0.35f
        paint.color = android.graphics.Color.argb(150, 0, 0, 0)
        nc.drawText(text, center.x, y - 1f, paint)
        paint.color = android.graphics.Color.argb(60, 255, 255, 255)
        nc.drawText(text, center.x, y + 1f, paint)
        paint.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        nc.drawText(text, center.x, y, paint)
    }
}

/** The hand-etched run-out inscription, written letter by letter along the dead-wax ring. */
fun DrawScope.drawInscription(
    center: Offset,
    radius: Float,
    ySquash: Float,
    rotation: Float,
    text: String,
    chars: Int,
    alpha: Float,
    color: Color,
    paint: android.graphics.Paint,
    path: android.graphics.Path,
    typeface: android.graphics.Typeface,
) {
    if (chars <= 0 || alpha <= 0.01f) return
    val shown = text.substring(0, chars.coerceAtMost(text.length))
    drawIntoCanvas { canvas ->
        val nc = canvas.nativeCanvas
        nc.save()
        nc.translate(center.x, center.y)
        nc.scale(1f, ySquash)
        nc.rotate(rotation)
        path.reset()
        path.addCircle(0f, 0f, radius, android.graphics.Path.Direction.CW)
        paint.typeface = typeface
        paint.textSize = radius * 0.17f
        paint.letterSpacing = 0.06f
        paint.textAlign = android.graphics.Paint.Align.LEFT
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        paint.color = android.graphics.Color.argb(a, (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        paint.setShadowLayer(radius * 0.04f, 0f, 0f, android.graphics.Color.argb(a / 2, 255, 200, 120))
        val circumference = (2 * PI * radius).toFloat()
        nc.drawTextOnPath(shown, path, circumference * 0.62f, -radius * 0.02f, paint)
        paint.clearShadowLayer()
        nc.restore()
    }
}

/** Darkness for "Lights down" and the inscription: everything dims except soft pools around the record and the lamp. */
fun DrawScope.drawDarkness(
    amount: Float,
    recordCenter: Offset,
    recordRx: Float,
    recordRy: Float,
    lamp: Offset?,
    lampR: Float,
    layerPaint: Paint,
    recordPool: Brush,
    lampPool: Brush?,
) {
    if (amount <= 0.01f) return
    drawIntoCanvas { canvas ->
        canvas.saveLayer(Rect(Offset.Zero, size), layerPaint)
        drawRect(Color.Black.copy(alpha = 0.88f * amount))
        withTransform({ scale(1f, (recordRy / recordRx).coerceIn(0.2f, 1f), recordCenter) }) {
            drawCircle(recordPool, recordRx * 1.5f, recordCenter, blendMode = BlendMode.DstOut)
        }
        if (lamp != null && lampPool != null) drawCircle(lampPool, lampR * 2.4f, lamp, blendMode = BlendMode.DstOut)
        canvas.restore()
    }
}

/** Strobe dots on the platter rim; they appear to stand still at the right speed, like a real direct-drive deck. */
fun DrawScope.drawStrobe(center: Offset, r: Float, ySquash: Float, rotation: Float, velocity: Float) {
    val lit = (velocity / 200f).coerceIn(0f, 1f)
    withTransform({ scale(1f, ySquash, center) }) {
        rotate(rotation, center) {
            val dots = 90
            for (i in 0 until dots) {
                val a = (i * 2 * PI / dots).toFloat()
                val p = Offset(center.x + cos(a) * r, center.y + sin(a) * r)
                drawCircle(Color(0xFFD8D8DC).copy(alpha = 0.35f + 0.4f * lit), r * 0.006f, p)
            }
        }
    }
    drawArc(Color(0xFFFF3B30).copy(alpha = 0.18f * lit), 60f, 60f, false, Offset(center.x - r, center.y - r * ySquash), Size(r * 2, r * 2 * ySquash), style = Stroke(r * 0.01f))
}
