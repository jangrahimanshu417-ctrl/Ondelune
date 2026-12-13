package com.ondelune.player.ui

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v1.0.12: "ONDELUNE" engraved into the turntable's plinth (the file keeps its 1.0.11 name). The word sits on the
 * left of the plinth's front face and the pilot light right after it, like a maker's mark and its power lamp. The
 * letters are cut and gold-filled: a shadowed upper wall, a lit lower edge and a gold fill whose depth follows the
 * material (deep antique gold on ivory and marble, bright gold on black stone and glass) and the lamp's night.
 */

const val ETCH_TEXT = "ONDELUNE"
private const val ETCH_SPACING = 0.30f
private const val CAP_EM = 0.70f // a serif capital is about 0.7 em tall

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
    val ink: Float = -1f, // v1.0.12: the room's fixed gold depth (0..1); < 0: measured
) {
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
 */
fun etchLayout(
    spec: EtchSpec?,
    jewel: LampSpec?,
    jewelAt: Offset,
    fit: PlateFit,
    pilotR: Float,
    density: Float,
    typeface: android.graphics.Typeface,
): EtchLayout {
    val start: Offset
    var cap: Float
    if (spec != null) {
        start = fit.pt(spec.x, spec.y)
        cap = spec.h * fit.dstH
    } else {
        start = jewelAt
        cap = (jewel?.r ?: 0.007f) * fit.dstW * 1.5f
    }
    cap = cap.coerceIn(4.5f * density, 9f * density)
    val ts = cap / CAP_EM
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    p.typeface = typeface
    p.textSize = ts
    p.letterSpacing = ETCH_SPACING
    // measureText counts the spacing after the last letter too; take it off so the light sits a true gap away.
    val w = p.measureText(ETCH_TEXT) - ts * ETCH_SPACING
    val rot = spec?.rot ?: 0f
    val sk = spec?.skew ?: 0f
    val d = w + cap * 1.15f + pilotR
    val c = cos(Math.toRadians(rot.toDouble())).toFloat()
    val s = sin(Math.toRadians(rot.toDouble())).toFloat()
    // Along the (sheared, turned) baseline, as the canvas draws it.
    val jx = start.x + (c - s * sk) * d
    val jy = start.y + (s + c * sk) * d
    return EtchLayout(start, cap, ts, w, rot, spec?.skew ?: 0f, spec?.cartouche == true, Offset(jx, jy), pilotR, spec?.ink ?: -1f)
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
    val skin = LocalSkin.current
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
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val panel = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val dimPaint = remember { android.graphics.Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) } }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val n = night().coerceIn(0f, 1f)
            val lum = dayLum + (nightLum - dayLum) * n
            // 0 = dark material (bright gold, deep shadow) .. 1 = light material (antique gold, white lower edge).
            val k = if (layout.ink >= 0f) layout.ink * (1f - 0.6f * n) else ((lum - 0.22f) / 0.36f).coerceIn(0f, 1f)
            val cap = layout.cap
            val ts = layout.textSize
            val hair = max(0.8f, cap * 0.075f)
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                nc.translate(layout.start.x, layout.start.y)
                nc.rotate(layout.rot)
                if (layout.skew != 0f) nc.skew(0f, layout.skew) // vertical shear: the face recedes, the letters stay upright
                val layer = nc.saveLayer(null, null)
                if (layout.cartouche) {
                    // A plain marble panel set into the inlay: soft veined white, a fine gold fillet, a hairline shadow.
                    val padX = cap * 0.9f
                    val r = RectF(-padX, -cap * 1.25f, layout.textW + cap * 1.15f + layout.jewelR * 2f + padX * 1.1f, cap * 1.25f)
                    panel.shader = null
                    panel.style = android.graphics.Paint.Style.FILL
                    panel.color = android.graphics.Color.argb(90, 0, 0, 0)
                    nc.drawRoundRect(RectF(r.left, r.top + hair, r.right, r.bottom + hair * 1.6f), cap * 0.28f, cap * 0.28f, panel)
                    panel.shader = LinearGradient(
                        0f, r.top, 0f, r.bottom,
                        intArrayOf(0xFFFBF8F2.toInt(), 0xFFF1EBE1.toInt(), 0xFFE3DACB.toInt()), null, Shader.TileMode.CLAMP,
                    )
                    nc.drawRoundRect(r, cap * 0.28f, cap * 0.28f, panel)
                    panel.shader = null
                    panel.style = android.graphics.Paint.Style.STROKE
                    panel.strokeWidth = max(1f, cap * 0.09f)
                    panel.color = 0xFFC49A45.toInt()
                    nc.drawRoundRect(r, cap * 0.28f, cap * 0.28f, panel)
                    panel.strokeWidth = max(0.7f, cap * 0.04f)
                    panel.color = 0x66FFFFFF
                    val inset = cap * 0.22f
                    nc.drawRoundRect(RectF(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset), cap * 0.18f, cap * 0.18f, panel)
                }
                paint.typeface = skin.canvasDisplay
                paint.textSize = ts
                paint.letterSpacing = ETCH_SPACING
                paint.textAlign = android.graphics.Paint.Align.LEFT
                paint.shader = null
                val base = cap / 2f
                // The cut's upper wall, in shadow.
                paint.color = mix(0xD9000000.toInt(), 0x8C2A1A05.toInt(), k)
                nc.drawText(ETCH_TEXT, 0f, base - hair, paint)
                // Its lower edge, catching the light.
                paint.color = mix(0x30FFE9C0, 0xD9FFFFFF.toInt(), k)
                nc.drawText(ETCH_TEXT, 0f, base + hair, paint)
                // The gold fill.
                val top = mix(0xFFF6E2A6.toInt(), 0xFFB9913F.toInt(), k)
                val mid = mix(0xFFD8B263.toInt(), 0xFF97712C.toInt(), k)
                val bot = mix(0xFFB08436.toInt(), 0xFF6E501C.toInt(), k)
                paint.color = android.graphics.Color.WHITE
                paint.shader = LinearGradient(0f, base - cap, 0f, base, intArrayOf(top, mid, bot), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                nc.drawText(ETCH_TEXT, 0f, base, paint)
                paint.shader = null
                // The lamp's night: the panel and the letters darken like the room around them (the gold keeps a little).
                val dim = if (dayLum > 0.01f) (1f - (nightLum / dayLum).coerceIn(0f, 1f)) * n * 0.85f else 0f
                if (dim > 0.01f) {
                    dimPaint.color = android.graphics.Color.argb((dim * 255).roundToInt().coerceIn(0, 255), 6, 6, 10)
                    nc.drawRect(-cap * 3f, -cap * 3f, layout.textW + cap * 6f + layout.jewelR * 2f, cap * 3f, dimPaint)
                }
                nc.restoreToCount(layer)
                nc.restore()
            }
        }
        // The word itself is the touch area (the pilot light right after it keeps its own).
        val t = layout.textRect
        val b = Rect(t.left - layout.cap, t.top - layout.cap, t.right + layout.cap * 0.3f, t.bottom + layout.cap)
        val minW = with(dens) { 44f * density }
        val minH = with(dens) { 36f * density }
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
