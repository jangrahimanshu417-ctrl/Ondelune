package com.ondelune.player.ui

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import com.ondelune.player.skin.EtchSpec
import com.ondelune.player.skin.LampSpec
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v1.0.14: "ONDELUNE" machined into the turntable's plinth (the file keeps its 1.0.11 name), tone on tone: thin
 * geometric capitals milled with a V-cut and no colour fill, read only through the light on their bevels (a
 * shadowed upper wall, a lit lower wall, a fine catch-light on the cut's edge). The crescent pilot light sits right
 * after the word. Busy faces (veined marble, glass) get a honed panel; the Taj keeps its marble cartouche.
 */

const val ETCH_TEXT = "ONDELUNE"
private const val ETCH_SW = 0.085f // stroke, in caps
private const val ETCH_TRACK = 0.62f // gap between letters, in caps
private const val ETCH_GAP = 0.95f // word to pilot light, in caps

/** The letters' widths in caps (the geometric O, N, D, E, L, U). */
private fun glyphW(ch: Char): Float = when (ch) {
    'O' -> 1.00f
    'N' -> 0.74f
    'D' -> 0.76f
    'E' -> 0.56f
    'L' -> 0.52f
    'U' -> 0.74f
    else -> 0.6f
}

/** The word's width in caps. */
val ETCH_WIDTH: Float = ETCH_TEXT.sumOf { glyphW(it).toDouble() }.toFloat() + ETCH_TRACK * (ETCH_TEXT.length - 1)

/** The word as monoline strokes in caps: x from 0, y from -0.5 (cap top) to 0.5 (baseline). Built once. */
private val ETCH_PATH: android.graphics.Path by lazy {
    val p = android.graphics.Path()
    val h = ETCH_SW / 2f
    var x = 0f
    for (ch in ETCH_TEXT) {
        val w = glyphW(ch)
        when (ch) {
            'O' -> p.addOval(RectF(x + h, -0.5f + h, x + w - h, 0.5f - h), android.graphics.Path.Direction.CW)
            'N' -> {
                p.moveTo(x + h, 0.5f); p.lineTo(x + h, -0.5f); p.lineTo(x + w - h, 0.5f); p.lineTo(x + w - h, -0.5f)
            }
            'D' -> {
                p.moveTo(x + h, -0.5f); p.lineTo(x + h, 0.5f)
                val r = 0.5f - h
                val cx = x + w - h - r
                p.moveTo(x + h, -r); p.lineTo(cx, -r)
                p.arcTo(RectF(cx - r, -r, cx + r, r), -90f, 180f, false)
                p.lineTo(x + h, r)
            }
            'E' -> {
                p.moveTo(x + w, -0.5f + h); p.lineTo(x + h, -0.5f + h); p.lineTo(x + h, 0.5f - h); p.lineTo(x + w, 0.5f - h)
                p.moveTo(x + h, 0f); p.lineTo(x + w - 0.06f, 0f)
            }
            'L' -> {
                p.moveTo(x + h, -0.5f); p.lineTo(x + h, 0.5f - h); p.lineTo(x + w, 0.5f - h)
            }
            'U' -> {
                val r = w / 2f - h
                val cy = 0.5f - h - r
                p.moveTo(x + h, -0.5f); p.lineTo(x + h, cy)
                p.arcTo(RectF(x + h, cy - r, x + w - h, cy + r), 180f, -180f, false)
                p.lineTo(x + w - h, -0.5f)
            }
        }
        x += w + ETCH_TRACK
    }
    p
}

/** Screen geometry of the engraving: [start] is where the word begins on its centre line. */
class EtchLayout(
    val start: Offset,
    val cap: Float,
    val textSize: Float,
    val textW: Float,
    val rot: Float,
    val skew: Float,
    val cartouche: Boolean,
    val jewel: Offset,
    val jewelR: Float,
    val ink: Float = -1f, // the room's fixed material tone (0 dark .. 1 light); < 0: measured
    val panel: Boolean = false, // v1.0.14: a honed panel behind the word
    val baked: Boolean = false, // v1.0.15: the word is painted into the pictures; nothing is drawn
    val bakedPilot: Float = 0f, // v1.0.15: the lit crescent's size over the painted slot, px
) {
    /** The pilot light's size: over a painted slot its own size, else [default]. */
    fun pilotSize(default: Float): Float = if (bakedPilot > 0f) bakedPilot else default

    // The word's direction: along x, sheared by [skew] (a receding face keeps its letters upright), turned by [rot].
    private val ux = cos(Math.toRadians(rot.toDouble())).toFloat() - sin(Math.toRadians(rot.toDouble())).toFloat() * skew
    private val uy = sin(Math.toRadians(rot.toDouble())).toFloat() + cos(Math.toRadians(rot.toDouble())).toFloat() * skew

    /** The word plus the pilot light, axis-aligned (for the touch area and the picture sample). */
    val bounds: Rect = run {
        val end = Offset(start.x + ux * (textW + cap * 1.2f + jewelR * 2f), start.y + uy * (textW + cap * 1.2f + jewelR * 2f))
        val h = cap * 1.6f
        Rect(min(start.x, end.x) - cap * 0.6f, min(start.y, end.y) - h, max(start.x, end.x) + cap * 0.6f, max(start.y, end.y) + h)
    }

    /** The letters only (for the picture sample). */
    val textRect: Rect = run {
        val ey = start.y + uy * textW
        Rect(start.x, min(start.y, ey) - cap * 0.6f, start.x + max(1f, ux * textW), max(start.y, ey) + cap * 0.6f)
    }
}

/**
 * Lays out the engraving from the room's [spec] (or, without one, from the pilot light's spot [jewelAt], the
 * word starting there) on the plate drawn by [fit]; the pilot light, of radius [pilotR], moves right after it.
 * [typeface] is unused since v1.0.14 (the letters are drawn strokes) and kept for the call sites.
 */
@Suppress("UNUSED_PARAMETER")
fun etchLayout(
    spec: EtchSpec?,
    jewel: LampSpec?,
    jewelAt: Offset,
    fit: PlateFit,
    pilotR: Float,
    density: Float,
    typeface: android.graphics.Typeface,
): EtchLayout {
    if (spec != null && spec.baked) {
        // v1.0.15: painted into the pictures; the layout only places the touch area and the lit crescent.
        val s0 = fit.pt(spec.x, spec.y)
        val e0 = fit.pt(if (spec.x2 > spec.x) spec.x2 else spec.px, spec.y)
        val capB = max(1f, spec.h * fit.dstH)
        // v1.0.18: the crescent is the logo's: as tall as the letters (its outer disc 1.15 x the cap height) and set
        // one letter-gap after the word on the word's own centre line, so it never grows past the lettering, never
        // touches a cartouche's end and never drifts off the line. Without a measured word end it keeps the
        // painted spot.
        val hasEnd = spec.x2 > spec.x
        val pilot = (capB * 1.15f / 0.8f).coerceIn(3.5f * density, 20f * density)
        val cresR = pilot * 0.4f
        val jc = if (hasEnd) Offset(e0.x + capB * 0.9f + cresR, s0.y) else fit.pt(spec.px, spec.py)
        return EtchLayout(
            s0, capB, capB, max(1f, e0.x - s0.x), 0f, 0f, false, jc, pilot * 0.5f, -1f, false, true, pilot,
        )
    }
    val start: Offset
    var cap: Float
    if (spec != null) {
        start = fit.pt(spec.x, spec.y)
        cap = spec.h * fit.dstH
    } else {
        start = jewelAt
        cap = (jewel?.r ?: 0.007f) * fit.dstW * 1.5f
    }
    // 2.0.6: an engraving measured against its panel keeps its exact size.
    val exact = spec?.exact == true
    if (!exact) cap = cap.coerceIn(5.2f * density, 9.5f * density)
    val w = ETCH_WIDTH * cap
    val rot = spec?.rot ?: 0f
    val sk = spec?.skew ?: 0f
    // v1.0.18: the crescent is the logo's, as tall as the letters, one letter-gap after the word.
    val pSize = if (exact) cap * 1.15f / 0.8f else (cap * 1.15f / 0.8f).coerceIn(3.5f * density, 20f * density)
    val d = w + cap * 0.9f + pSize * 0.4f
    val c = cos(Math.toRadians(rot.toDouble())).toFloat()
    val s = sin(Math.toRadians(rot.toDouble())).toFloat()
    // Along the (sheared, turned) baseline, as the canvas draws it.
    val jx = start.x + (c - s * sk) * d
    val jy = start.y + (s + c * sk) * d
    return EtchLayout(
        start, cap, cap, w, rot, sk, spec?.cartouche == true, Offset(jx, jy), pSize * 0.5f, spec?.ink ?: -1f, spec?.panel == true,
        bakedPilot = pSize,
    )
}

/** Mean luminance (0..1) of [img] under the screen rect [r], the plate being drawn by [fit]; null when unreadable. */
private fun lumUnder(img: ImageBitmap?, fit: PlateFit, r: Rect): Float? {
    val bmp = img?.takeIf { it.isAlive() }?.asAndroidBitmap() ?: return null
    if (bmp.config == Bitmap.Config.HARDWARE || fit.dstW <= 1f || fit.dstH <= 1f) return null
    var sum = 0f
    val nx = 16
    val ny = 5
    for (j in 0 until ny) {
        val y = r.top + r.height * (j + 0.5f) / ny
        val py = (((y - fit.oy) / fit.dstH) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        for (i in 0 until nx) {
            val x = r.left + r.width * (i + 0.5f) / nx
            val px = (((x - fit.ox) / fit.dstW) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val c = bmp.getPixel(px, py)
            sum += (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
        }
    }
    return sum / (nx * ny)
}

/** Mean colour (opaque ARGB) of [img] under the screen rect [r], the plate being drawn by [fit]; null when unreadable. */
private fun colorUnder(img: ImageBitmap?, fit: PlateFit, r: Rect): Int? {
    val bmp = img?.takeIf { it.isAlive() }?.asAndroidBitmap() ?: return null
    if (bmp.config == Bitmap.Config.HARDWARE || fit.dstW <= 1f || fit.dstH <= 1f) return null
    var rs = 0f
    var gs = 0f
    var bs = 0f
    val nx = 16
    val ny = 5
    for (j in 0 until ny) {
        val y = r.top + r.height * (j + 0.5f) / ny
        val py = (((y - fit.oy) / fit.dstH) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        for (i in 0 until nx) {
            val x = r.left + r.width * (i + 0.5f) / nx
            val px = (((x - fit.ox) / fit.dstW) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val c = bmp.getPixel(px, py)
            rs += ((c shr 16) and 0xFF)
            gs += ((c shr 8) and 0xFF)
            bs += (c and 0xFF)
        }
    }
    val n = (nx * ny).toFloat()
    return android.graphics.Color.rgb((rs / n).roundToInt(), (gs / n).roundToInt(), (bs / n).roundToInt())
}

/** [c] brightened until its strongest channel is full, then mixed [t] toward a warm white: the light on a bevel. */
private fun bevelLight(c: Int, t: Float): Int {
    val r = (c shr 16) and 0xFF
    val g = (c shr 8) and 0xFF
    val b = c and 0xFF
    val m = max(1, max(r, max(g, b))).toFloat()
    val br = android.graphics.Color.rgb((r * 255f / m).roundToInt(), (g * 255f / m).roundToInt(), (b * 255f / m).roundToInt())
    return mix(br, 0xFFFFFAF0.toInt(), t)
}

private fun mix(a: Int, b: Int, t: Float): Int {
    val k = t.coerceIn(0f, 1f)
    fun ch(s: Int) = (((a shr s) and 0xFF) + ((((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * k)).roundToInt().coerceIn(0, 255)
    return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/**
 * The engraving, drawn over the room at [layout]. [plate]/[nightPlate] (drawn by [fit]) tell the material's
 * brightness under the word by day and by night; [night] 0..1 is the lamp's night. Tap: lyrics; hold: rear panel.
 */
@Composable
fun PlinthEtch(
    layout: EtchLayout,
    plate: ImageBitmap?,
    nightPlate: ImageBitmap?,
    fit: PlateFit,
    night: () -> Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val dens = LocalDensity.current
    val tapCb by rememberUpdatedState(onTap)
    val holdCb by rememberUpdatedState(onLongPress)
    // The material under the word, by day and by night (a cartouche is plain white marble by day).
    val dayLum = remember(layout, plate, fit) { if (layout.cartouche) 0.86f else lumUnder(plate, fit, layout.textRect) ?: 0.2f }
    val nightLum = remember(layout, nightPlate, plate, fit, dayLum) {
        val n = lumUnder(nightPlate, fit, layout.textRect)
        when {
            layout.cartouche && n != null -> {
                val d = lumUnder(plate, fit, layout.textRect)
                if (d != null && d > 0.01f) (0.86f * n / d).coerceIn(0.1f, 0.86f) else 0.4f
            }
            n != null -> n
            else -> dayLum * 0.45f
        }
    }
    // v1.0.14: the face's own colour under the word (the bevels catch its light; a honed panel takes its tone).
    val dayCol = remember(layout, plate, fit) { colorUnder(plate, fit, layout.textRect) ?: 0xFF2A2622.toInt() }
    val nightCol = remember(layout, nightPlate, fit, dayCol) { colorUnder(nightPlate, fit, layout.textRect) ?: mix(dayCol, 0xFF000000.toInt(), 0.55f) }
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
    }
    val panel = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Box(Modifier.fillMaxSize()) {
        if (!layout.baked) Canvas(Modifier.fillMaxSize()) {
            val n = night().coerceIn(0f, 1f)
            val lum = dayLum + (nightLum - dayLum) * n
            val cap = layout.cap
            val sw = max(1.1f / cap, ETCH_SW) // at least about a pixel
            val padX = 0.85f
            val panelR = RectF(-padX, -1.05f, layout.textW / cap + ETCH_GAP + 2f * layout.jewelR / cap + padX, 1.05f)
            // The face the letters are cut into: a honed panel takes the face's tone (no texture), a cartouche is white marble.
            val face = mix(dayCol, nightCol, n)
            val faceLum = when {
                layout.cartouche -> lum
                layout.panel -> {
                    val r = (face shr 16) and 0xFF
                    val g = (face shr 8) and 0xFF
                    val bb = face and 0xFF
                    (0.2126f * r + 0.7152f * g + 0.0722f * bb) / 255f
                }
                else -> lum
            }
            // 0 = dark face (bright bevels) .. 1 = light face (deeper cut, softer light).
            val k = if (layout.ink >= 0f) layout.ink * (1f - 0.6f * n) else ((faceLum - 0.22f) / 0.40f).coerceIn(0f, 1f)
            // The lamp's night dims the bevels' light with the room.
            val nightKeep = if (dayLum > 0.01f) 1f - 0.5f * n * (1f - (nightLum / dayLum).coerceIn(0f, 1f)) else 1f
            val light = bevelLight(if (layout.cartouche) 0xFFF4EEE4.toInt() else face, 0.45f)
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                nc.translate(layout.start.x, layout.start.y)
                nc.rotate(layout.rot)
                if (layout.skew != 0f) nc.skew(0f, layout.skew) // vertical shear: the face recedes, the letters stay upright
                nc.scale(cap, cap)
                if (layout.cartouche) {
                    // A plain marble panel set into the inlay: soft veined white, a fine gold fillet, a hairline shadow.
                    val rr = 0.28f
                    panel.shader = null
                    panel.style = android.graphics.Paint.Style.FILL
                    panel.color = android.graphics.Color.argb(90, 0, 0, 0)
                    nc.drawRoundRect(RectF(panelR.left, panelR.top + 0.08f, panelR.right, panelR.bottom + 0.12f), rr, rr, panel)
                    panel.shader = LinearGradient(
                        0f, panelR.top, 0f, panelR.bottom,
                        intArrayOf(0xFFFBF8F2.toInt(), 0xFFF1EBE1.toInt(), 0xFFE3DACB.toInt()), null, Shader.TileMode.CLAMP,
                    )
                    nc.drawRoundRect(panelR, rr, rr, panel)
                    panel.shader = null
                    panel.style = android.graphics.Paint.Style.STROKE
                    panel.strokeWidth = max(1f / cap, 0.09f)
                    panel.color = 0xFFC49A45.toInt()
                    nc.drawRoundRect(panelR, rr, rr, panel)
                    // The marble darkens with the room's night.
                    val dim = if (dayLum > 0.01f) (1f - (nightLum / dayLum).coerceIn(0f, 1f)) * n * 0.85f else 0f
                    if (dim > 0.01f) {
                        panel.style = android.graphics.Paint.Style.FILL
                        panel.color = android.graphics.Color.argb((dim * 255).roundToInt().coerceIn(0, 255), 6, 6, 10)
                        nc.drawRoundRect(panelR, rr, rr, panel)
                    }
                } else if (layout.panel) {
                    // A honed panel: the face's own tone with the veins polished out, feathered into the stone, and a
                    // hairline bevel (shadow above, light below).
                    panel.shader = null
                    panel.style = android.graphics.Paint.Style.FILL
                    val rr = 0.22f
                    for (i in 0..3) {
                        val g = 0.06f * (3 - i)
                        panel.color = (face and 0x00FFFFFF) or (((if (i == 3) 0.86f else 0.18f) * 255).roundToInt() shl 24)
                        nc.drawRoundRect(RectF(panelR.left - g, panelR.top - g, panelR.right + g, panelR.bottom + g), rr + g, rr + g, panel)
                    }
                    panel.style = android.graphics.Paint.Style.STROKE
                    panel.strokeWidth = max(0.8f / cap, 0.05f)
                    panel.color = android.graphics.Color.argb(64, 0, 0, 0)
                    nc.drawLine(panelR.left + rr, panelR.top, panelR.right - rr, panelR.top, panel)
                    panel.color = (light and 0x00FFFFFF) or (((0.10f + 0.16f * (1f - k)) * nightKeep * 255).roundToInt() shl 24)
                    nc.drawLine(panelR.left + rr, panelR.bottom, panelR.right - rr, panelR.bottom, panel)
                }
                val path = ETCH_PATH
                fun stroke(width: Float, dy: Float, color: Int) {
                    paint.strokeWidth = width
                    paint.color = color
                    nc.save()
                    nc.translate(0f, dy)
                    nc.drawPath(path, paint)
                    nc.restore()
                }
                fun a(v: Float) = (v.coerceIn(0f, 1f) * 255).roundToInt() shl 24
                // The cut's outer edge, just below each stroke, catching a little light.
                stroke(sw, sw * 0.55f, (light and 0x00FFFFFF) or a((0.08f + 0.22f * (1f - k)) * nightKeep))
                // The groove, darker than the face (deeper on light faces).
                stroke(sw, 0f, a(0.50f - 0.14f * k))
                // Its upper wall in shadow.
                stroke(sw * 0.45f, -sw * 0.38f, a(0.30f))
                // Its lower wall, lit.
                stroke(sw * 0.42f, sw * 0.40f, (light and 0x00FFFFFF) or a((0.78f - 0.33f * k) * nightKeep))
                nc.restore()
            }
        }
        // The word itself is the touch area (the pilot light right after it keeps its own).
        val t = layout.textRect
        val b = Rect(t.left - layout.cap, t.top - layout.cap, t.right + layout.cap * 0.3f, t.bottom + layout.cap)
        // v2.2.0 polish: the invisible touch area is at least 48 dp (it was 44 x 36).
        val minW = with(dens) { 48f * density }
        val minH = with(dens) { 48f * density }
        val bw = max(minW, b.width)
        val bh = max(minH, b.height)
        val wDp = with(dens) { bw.toDp() }
        val hDp = with(dens) { bh.toDp() }
        Box(
            Modifier
                .offset { IntOffset((b.center.x - bw / 2f).roundToInt(), (b.center.y - bh / 2f).roundToInt()) }
                .size(wDp, hDp)
                .pointerInput(Unit) { detectTapGestures(onTap = { tapCb() }, onLongPress = { holdCb() }) },
        )
    }
}
