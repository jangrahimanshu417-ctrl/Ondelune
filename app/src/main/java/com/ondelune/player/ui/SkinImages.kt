package com.ondelune.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Loads an optional image of a skin pack off the main thread; null while loading or when the pack lacks it. */
@Composable
fun rememberSkinImage(skinId: String, name: String?, targetW: Int, targetH: Int): ImageBitmap? {
    val context = LocalContext.current
    val packVersion by com.ondelune.player.skin.SkinStore.packVersion.collectAsState()
    val img by produceState<ImageBitmap?>(null, skinId, name, packVersion, targetW, targetH) {
        value = if (name.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { runCatching { SkinStore.image(context, skinId, name, targetW, targetH) }.getOrNull() }
        }
    }
    return img
}

/** Bitmaps of a skin that was switched away from are recycled a few seconds later; never draw those. */
fun ImageBitmap.isAlive(): Boolean = !asAndroidBitmap().isRecycled

/**
 * This night plate when it is alive and has its [day] plate's proportions (the same geometry), else null; a
 * plate still decoding for another view (after a fold or a view change) is never drawn over the wrong one.
 */
fun ImageBitmap?.nightFor(day: ImageBitmap?): ImageBitmap? {
    val n = this ?: return null
    if (day == null || !n.isAlive() || n.height <= 0 || day.height <= 0) return null
    val a = n.width.toFloat() / n.height
    val b = day.width.toFloat() / day.height
    return if (kotlin.math.abs(a - b) <= 0.02f * b) n else null
}

/** Where an image lands when it covers a box (crop to fill), centred. */
class CoverFit(val ox: Float, val oy: Float, val dw: Float, val dh: Float) {
    companion object {
        fun of(boxW: Float, boxH: Float, imgW: Float, imgH: Float, focusX: Float = 0.5f, focusY: Float = 0.5f): CoverFit {
            val iw = imgW.coerceAtLeast(1f)
            val ih = imgH.coerceAtLeast(1f)
            val s = max(boxW / iw, boxH / ih)
            val dw = iw * s
            val dh = ih * s
            val ox = (boxW / 2f - focusX * dw).coerceIn(min(boxW - dw, 0f), 0f)
            val oy = (boxH / 2f - focusY * dh).coerceIn(min(boxH - dh, 0f), 0f)
            return CoverFit(ox, oy, dw, dh)
        }
    }
}

/** Draws [image] through a [CoverFit]; returns false (and draws nothing) when the bitmap is gone. */
fun DrawScope.drawCovered(image: ImageBitmap, fit: CoverFit, alpha: Float = 1f, colorFilter: ColorFilter? = null, offset: Offset = Offset.Zero): Boolean {
    if (!image.isAlive()) return false
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset((fit.ox + offset.x).roundToInt(), (fit.oy + offset.y).roundToInt()),
        dstSize = IntSize(fit.dw.roundToInt().coerceAtLeast(1), fit.dh.roundToInt().coerceAtLeast(1)),
        alpha = alpha.coerceIn(0f, 1f),
        colorFilter = colorFilter,
        filterQuality = FilterQuality.High,
    )
    return true
}
