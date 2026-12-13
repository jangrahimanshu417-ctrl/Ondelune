package com.ondelune.player.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * v1.0.11: where the wordmark sits and how bright the picture is behind it.
 * [align] is -1 (left), 0 (centre) or 1 (right); [dayLum] and [nightLum] are the mean luminance (0..1) of the
 * day and night plates under the chosen spot, so the lettering can be dark on a bright sky and light on a dark room.
 */
class MarkSpot(val align: Int, val dayLum: Float, val nightLum: Float) {
    /** The luminance behind the mark at the lamp's night mix [d] (0 day .. 1 night). */
    fun lum(d: Float): Float = dayLum + (nightLum - dayLum) * d.coerceIn(0f, 1f)

    companion object {
        val LEFT_DARK = MarkSpot(-1, 0.1f, 0.05f)
    }
}

/**
 * Chooses the wordmark's spot among the top centre, top left and top right: never over the coin, the lamp, the crate
 * or the tonearm's head ([avoid], screen rects), and where the picture behind is calmest. The plates are drawn at
 * ([ox], [oy]) with displayed size [dw] x [dh]; a night plate shares the day plate's fractions.
 */
fun markSpot(
    w: Float,
    top: Float,
    markW: Float,
    markH: Float,
    leftPad: Float,
    rightPad: Float,
    avoid: List<Rect>,
    day: ImageBitmap?,
    night: ImageBitmap?,
    ox: Float,
    oy: Float,
    dw: Float,
    dh: Float,
): MarkSpot {
    val mw = min(markW, w - leftPad - rightPad).coerceAtLeast(1f)
    val cands = listOf(
        Triple(0, (w - mw) / 2f, 0f),
        Triple(-1, leftPad, 0.10f),
        Triple(1, w - rightPad - mw, 0.14f),
    )
    var best: Triple<Int, Rect, Float>? = null
    for ((a, x, pref) in cands) {
        val r = Rect(x, top, x + mw, top + markH)
        var ov = 0f
        for (z in avoid) ov += overlapArea(r, z)
        ov /= (mw * markH)
        val (_, busy) = sampleLum(day, ox, oy, dw, dh, r)
        val cost = ov * 10f + busy + pref
        if (best == null || cost < best.third) best = Triple(a, r, cost)
    }
    val b = best!!
    val dl = sampleLum(day, ox, oy, dw, dh, b.second).first
    val nl = if (night != null) sampleLum(night, ox, oy, dw, dh, b.second).first else dl * 0.3f
    return MarkSpot(b.first, dl, nl)
}

private fun overlapArea(a: Rect, b: Rect): Float {
    val w = min(a.right, b.right) - max(a.left, b.left)
    val h = min(a.bottom, b.bottom) - max(a.top, b.top)
    return if (w > 0f && h > 0f) w * h else 0f
}

/** Mean luminance and busyness (0..1) of [img] under the screen rect [r]; dark and calm when there is no picture. */
private fun sampleLum(img: ImageBitmap?, ox: Float, oy: Float, dw: Float, dh: Float, r: Rect): Pair<Float, Float> {
    val bmp = img?.takeIf { it.isAlive() }?.asAndroidBitmap() ?: return 0.1f to 0f
    if (bmp.config == Bitmap.Config.HARDWARE || dw <= 1f || dh <= 1f) return 0.1f to 0f
    val nx = 24
    val ny = 8
    val l = Array(ny) { FloatArray(nx) }
    var sum = 0f
    for (j in 0 until ny) {
        val y = r.top + (r.height * (j + 0.5f) / ny)
        val py = (((y - oy) / dh) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        for (i in 0 until nx) {
            val x = r.left + (r.width * (i + 0.5f) / nx)
            val px = (((x - ox) / dw) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val c = bmp.getPixel(px, py)
            val v = (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
            l[j][i] = v
            sum += v
        }
    }
    var d = 0f
    var n = 0
    for (j in 0 until ny) for (i in 0 until nx) {
        if (i > 0) { d += abs(l[j][i] - l[j][i - 1]); n++ }
        if (j > 0) { d += abs(l[j][i] - l[j - 1][i]); n++ }
    }
    return (sum / (nx * ny)) to min(1f, 6f * d / max(1, n))
}

/** 0 = light lettering (on a dark picture) .. 1 = deep lettering (on a bright picture). */
fun markInk(lum: Float): Float {
    val t = ((lum - 0.50f) / 0.14f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The wordmark's colours at ink [t]: (highlight, body, deep) for the gold gradient, plus its halo. */
class MarkColors(val hi: Color, val mid: Color, val lo: Color, val halo: Color)

fun markColors(t: Float, accent: Color, accentBright: Color): MarkColors {
    // Light: the room's own bright gold where it is bright enough, else champagne; deep: dark bronze.
    val lightMid = if (accentBright.luminance() > 0.32f) accentBright else Color(0xFFEBCB82)
    val lightHi = lerp(lightMid, Color(0xFFFFF4D6), 0.45f)
    val lightLo = if (accent.luminance() > 0.2f) accent else Color(0xFFC79A48)
    val deepMid = Color(0xFF4A3414)
    val deepHi = Color(0xFF6E5222)
    val deepLo = Color(0xFF2C1F0B)
    val k = t.coerceIn(0f, 1f)
    val halo = lerp(Color.Black.copy(alpha = 0.55f), Color(0xFFFFF8EC).copy(alpha = 0.55f), k)
    return MarkColors(lerp(lightHi, deepHi, k), lerp(lightMid, deepMid, k), lerp(lightLo, deepLo, k), halo)
}

/** The parts of a room the wordmark must never cover: the lamp (and its glow), the crate and the tonearm's head. */
fun markAvoid(geo: RoomGeo, dp: Float): List<Rect> {
    val out = ArrayList<Rect>(3)
    geo.lamp?.let { l ->
        val r = geo.lampR.coerceAtLeast(1f)
        out += Rect(l.x - r * 1.4f, l.y - r * 1.8f, l.x + r * 1.4f, l.y + r * 3.5f)
    }
    val b = geo.recordBox
    out += Rect(b.left - 4f * dp, b.top - 4f * dp, b.right + 4f * dp, b.bottom + 4f * dp)
    val at = geo.fit.pt(geo.spec.armTop.x, geo.spec.armTop.y)
    out += Rect(at.x - 14f * dp, at.y - 14f * dp, at.x + 14f * dp, at.y + 14f * dp)
    return out
}
