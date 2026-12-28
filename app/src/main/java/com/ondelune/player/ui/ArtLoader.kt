package com.ondelune.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.ArtCache
import com.ondelune.player.library.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.9 A — smooth sleeves for the browse screens (cards, crate, wall, the listening room).
 *
 * - [SleeveArt]: one shared, memory-bounded LRU of album art keyed by the album's art (its MediaStore album id,
 *   i.e. the art URI) and a size bucket. Art is decoded on Dispatchers.IO at the size it is drawn (MediaStore's
 *   thumbnailer samples it down; folder art is decoded with inSampleSize; anything still larger is scaled once),
 *   never on the main thread. The 384 px bucket is the deck's own ArtCache, so nothing is decoded twice. At most
 *   four decodes run at once, a request whose sleeve has already scrolled away is dropped before it decodes, and
 *   two sleeves asking for the same art share one decode.
 * - [CachedSleeve]: the album sleeve drawn in ONE draw node (a prerendered soft shadow, the placeholder, the
 *   centre-cropped art and the card-stock sheen): no Modifier.shadow (an elevation shadow per sleeve on the
 *   RenderThread), no clip layer, no Image node, nothing allocated per frame; the art fades in over the
 *   placeholder (or over a smaller cached size) when it arrives late, and simply appears when it was cached.
 * - [SoftShadow] / [softShadow]: a blurred-rectangle bitmap rendered once per blur radius and drawn nine-sliced,
 *   in place of Modifier.shadow on frames and sleeves that scroll or pan.
 */

@Stable
internal class LoadedArt(val id: Long?, val bucket: Int, val image: ImageBitmap?, val done: Boolean)

internal object SleeveArt {
    /** The deck's ArtCache size; requests up to [SMALL_MAX] px share it. */
    private const val SMALL = 384
    private const val SMALL_MAX = 420

    private val lock = Any()
    private val large = object : LruCache<String, ImageBitmap>(
        // v0.9.5 T2: sized from the app's heap (its memory class): a sixth of it, 16–128 MiB, so the large frames of the
        // unfolded wall (1024 px, 4 MiB each) are not evicted and decoded again on every pan back.
        (Runtime.getRuntime().maxMemory() / 1024L / 6L).coerceIn(16L * 1024L, 128L * 1024L).toInt(),
    ) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = (value.width * value.height * 4 / 1024).coerceAtLeast(1)
    }
    private val missingLarge = HashSet<String>() // keys "$albumId@$bucket": a failed large decode never hides another size

    private class Pending {
        var waiters = 0
        var deferred: Deferred<ImageBitmap?>? = null
    }

    private val inFlight = HashMap<String, Pending>()
    private val gate = Semaphore(4)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // v0.9.5 T2: prefetches (the wall's neighbours) run two at a time under their own parent, cancelled on a room switch.
    private val prefetchGate = Semaphore(2)
    private var prefetchParent = SupervisorJob()
    private val queued = HashSet<String>()

    /**
     * Decodes the art for a sleeve drawn [px] pixels wide in the background (fire and forget), so a sleeve that
     * scrolls or pans into view finds it in memory and draws it on its first frame.
     */
    fun prefetch(context: Context, albumId: Long?, track: Track?, px: Int) {
        if (albumId == null) return
        try {
            val b = bucket(px)
            if (peek(albumId, b) != null || isMissing(albumId, b)) return
            val k = key(albumId, b)
            val app = context.applicationContext
            val parent = synchronized(lock) {
                if (inFlight.containsKey(k) || !queued.add(k)) return
                prefetchParent
            }
            scope.launch(parent) {
                try {
                    prefetchGate.withPermit { load(app, albumId, track, b) }
                } catch (ignored: Exception) {
                } finally {
                    synchronized(lock) { queued.remove(k) }
                }
            }
        } catch (ignored: Exception) {
        }
    }

    /** Drops the queued prefetches (a room switch: the old wall's neighbours are no longer wanted). */
    fun cancelPrefetch() {
        val old = synchronized(lock) {
            val j = prefetchParent
            prefetchParent = SupervisorJob()
            queued.clear()
            j
        }
        runCatching { old.cancel() }
    }

    /** The size bucket for a sleeve drawn [px] pixels wide. */
    fun bucket(px: Int): Int = when {
        px <= SMALL_MAX -> SMALL
        px <= 600 -> 576
        px <= 860 -> 768
        else -> 1024
    }

    private fun key(albumId: Long, bucket: Int): String = "$albumId@$bucket"

    fun peek(albumId: Long, bucket: Int): ImageBitmap? =
        if (bucket == SMALL) ArtCache.peek(albumId) else synchronized(lock) { large.get(key(albumId, bucket)) }

    /** The best art already in memory for [albumId] (the exact size first, then larger, then smaller). */
    fun peekBest(albumId: Long, bucket: Int): ImageBitmap? {
        peek(albumId, bucket)?.let { return it }
        for (b in intArrayOf(1024, 768, 576)) {
            if (b != bucket) peek(albumId, b)?.let { return it }
        }
        return if (bucket != SMALL) ArtCache.peek(albumId) else null
    }

    fun isMissing(albumId: Long, bucket: Int): Boolean =
        ArtCache.isMissing(albumId) || (bucket != SMALL && synchronized(lock) { key(albumId, bucket) in missingLarge })

    fun initial(albumId: Long?, bucket: Int): LoadedArt {
        if (albumId == null) return LoadedArt(null, bucket, null, true)
        val exact = peek(albumId, bucket)
        if (exact != null) return LoadedArt(albumId, bucket, exact, true)
        return LoadedArt(albumId, bucket, peekBest(albumId, bucket), isMissing(albumId, bucket))
    }

    fun clear() {
        synchronized(lock) {
            large.evictAll()
            missingLarge.clear()
        }
    }

    /** Forgets the large-size misses (after a library rescan, art may have been added). */
    fun clearMissing() {
        synchronized(lock) { missingLarge.clear() }
    }

    /** The art at [bucket] px, decoded off the main thread (shared with any other sleeve asking for it). */
    suspend fun load(context: Context, albumId: Long, track: Track?, bucket: Int): ImageBitmap? {
        peek(albumId, bucket)?.let { return it }
        if (isMissing(albumId, bucket)) return null
        val k = key(albumId, bucket)
        val app = context.applicationContext
        val entry: Pending = synchronized(lock) {
            val e: Pending = inFlight[k] ?: Pending().also { p ->
                inFlight[k] = p
                p.deferred = scope.async { decodeFor(p, k, app, albumId, track, bucket) }
            }
            e.waiters++
            e
        }
        try {
            return entry.deferred?.await()
        } finally {
            synchronized(lock) { entry.waiters-- }
        }
    }

    private suspend fun decodeFor(p: Pending, k: String, context: Context, albumId: Long, track: Track?, bucket: Int): ImageBitmap? =
        gate.withPermit {
            // The sleeve that asked has scrolled away (and nobody else wants it): do not decode.
            val abandon = synchronized(lock) {
                if (p.waiters <= 0) {
                    inFlight.remove(k)
                    true
                } else {
                    false
                }
            }
            if (abandon) {
                null
            } else {
                val r = runCatching { decode(context, albumId, track, bucket) }
                val img = r.getOrNull()
                synchronized(lock) {
                    inFlight.remove(k)
                    if (bucket != SMALL) {
                        if (img != null) {
                            large.put(k, img)
                        } else if (r.isSuccess) {
                            missingLarge.add(k)
                        }
                    }
                    Unit
                }
                img
            }
        }

    private fun decode(context: Context, albumId: Long, track: Track?, bucket: Int): ImageBitmap? {
        if (bucket == SMALL) return ArtCache.load(context, albumId, track, SMALL)
        val raw = ArtCache.loadBitmap(context, albumId, track, bucket) ?: return null
        var bmp = raw
        val longest = max(raw.width, raw.height)
        if (raw.config != Bitmap.Config.HARDWARE && longest > bucket * 1.25f) {
            val s = bucket.toFloat() / longest
            val scaled = runCatching {
                Bitmap.createScaledBitmap(raw, (raw.width * s).roundToInt().coerceAtLeast(1), (raw.height * s).roundToInt().coerceAtLeast(1), true)
            }.getOrNull()
            if (scaled != null && scaled !== raw) {
                raw.recycle()
                bmp = scaled
            }
        }
        // Starts the GPU upload now, off the main thread, so the first frame that draws it does not stall.
        bmp.prepareToDraw()
        return bmp.asImageBitmap()
    }
}

/**
 * The art for a sleeve drawn [px] pixels wide: what is in memory at once (the exact size, else the nearest one),
 * then the decoded size. Never the previous album's art after [albumId] changes.
 */
@Composable
internal fun rememberSleeveArt(albumId: Long?, track: Track?, px: Int): LoadedArt {
    val context = LocalContext.current
    val b = SleeveArt.bucket(px)
    val first = remember(albumId, b) { SleeveArt.initial(albumId, b) }
    val st = produceState(initialValue = first, albumId, b) {
        val id = albumId
        if (id == null) {
            value = LoadedArt(null, b, null, true)
            return@produceState
        }
        val now = SleeveArt.initial(id, b)
        value = now
        if (now.done) return@produceState
        val img = SleeveArt.load(context, id, track, b)
        value = LoadedArt(id, b, img ?: SleeveArt.peekBest(id, b), true)
    }
    val v = st.value
    return if (v.id == albumId && v.bucket == b) v else first
}

/** What a sleeve shows now, and what it fades from. */
private class SleeveFade(start: ImageBitmap?) {
    var cur by mutableStateOf(start)
    var under by mutableStateOf<ImageBitmap?>(null)
}

/**
 * An album sleeve (the browse screens' replacement for [ArtSleeve], drawn the same): the art centre-cropped in a
 * square, a soft shadow under it, the card-stock sheen over it, the album's title on its placeholder when it has
 * no art. [px] is about how many pixels wide it is drawn (the art is decoded near that size).
 */
@Composable
internal fun CachedSleeve(
    albumId: Long?,
    track: Track?,
    title: String,
    modifier: Modifier = Modifier,
    corner: Dp = 3.dp,
    px: Int = 384,
    shadow: Boolean = true,
) {
    val loaded = rememberSleeveArt(albumId, track, px)
    val art = loaded.image?.takeIf { it.isAlive() }
    val reduce = rememberReduceMotion()
    val fade = remember(albumId) { SleeveFade(art) }
    val reveal = remember(albumId) { Animatable(1f) }
    // v0.9.5 T2: the draw block is remembered, so a recomposition does not hand drawWithCache a new lambda (which
    // would throw its cache away and build the Path, brushes, crops and shadow plan again).
    val draw: CacheDrawScope.() -> DrawResult = remember<CacheDrawScope.() -> DrawResult>(title, corner, shadow, fade, reveal) {
        {
            val w = size.width
            val h = size.height
            val r = corner.toPx()
            val placeholder = placeholderBrush(title)
            val sheet = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.16f)))
            val round: Path? = if (r > 0.5f) Path().apply { addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(r))) } else null
            val shade = if (shadow) SoftShadow.plan(this, 10.dp.toPx(), w, h) else null
            val top = fade.cur?.takeIf { it.isAlive() }
            val low = fade.under?.takeIf { it.isAlive() }
            val topCrop = if (top != null) CenterCrop(top, w, h) else null
            val lowCrop = if (low != null) CenterCrop(low, w, h) else null
            onDrawBehind {
                shade?.draw(this)
                val a = reveal.value
                if (round != null) {
                    clipPath(round) { sleeveBody(placeholder, sheet, top, topCrop, low, lowCrop, a) }
                } else {
                    sleeveBody(placeholder, sheet, top, topCrop, low, lowCrop, a)
                }
            }
        }
    }
    LaunchedEffect(art, albumId) {
        if (art !== fade.cur) {
            fade.under = fade.cur
            fade.cur = art
            if (art == null || reduce) {
                reveal.snapTo(1f)
            } else {
                reveal.snapTo(0f)
                reveal.animateTo(1f, tween(220))
            }
            fade.under = null
        }
    }
    Box(
        modifier.drawWithCache(draw),
        contentAlignment = Alignment.BottomStart,
    ) {
        // v0.9 B: a wear overlay may be added to this sleeve's modifier.
        if (art == null && loaded.done) {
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
    }
}

private fun DrawScope.sleeveBody(
    placeholder: Brush,
    sheet: Brush,
    top: ImageBitmap?,
    topCrop: CenterCrop?,
    low: ImageBitmap?,
    lowCrop: CenterCrop?,
    reveal: Float,
) {
    val full = top != null && topCrop != null && reveal >= 0.999f
    if (!full) {
        if (low != null && lowCrop != null) lowCrop.draw(this, low, 1f) else drawRect(placeholder)
    }
    if (top != null && topCrop != null) topCrop.draw(this, top, reveal)
    drawRect(sheet)
}

/** The source and destination of an image centre-cropped to fill a box (ContentScale.Crop), worked out once. */
private class CenterCrop(img: ImageBitmap, w: Float, h: Float) {
    private val srcOffset: IntOffset
    private val srcSize: IntSize
    private val dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))

    init {
        val iw = img.width.coerceAtLeast(1)
        val ih = img.height.coerceAtLeast(1)
        val s = max(w / iw, h / ih).coerceAtLeast(0.0001f)
        val sw = (w / s).roundToInt().coerceIn(1, iw)
        val sh = (h / s).roundToInt().coerceIn(1, ih)
        srcOffset = IntOffset((iw - sw) / 2, (ih - sh) / 2)
        srcSize = IntSize(sw, sh)
    }

    fun draw(scope: DrawScope, img: ImageBitmap, alpha: Float) {
        scope.drawImage(
            img,
            srcOffset = srcOffset,
            srcSize = srcSize,
            dstOffset = IntOffset.Zero,
            dstSize = dstSize,
            alpha = alpha.coerceIn(0f, 1f),
            filterQuality = FilterQuality.Low,
        )
    }
}

/**
 * A soft drop shadow drawn from one prerendered blurred rectangle (per blur radius), nine-sliced to any size so the
 * blur stays the same width; it looks like Modifier.shadow's elevation shadow (light from above) without a
 * RenderThread shadow per item.
 */
internal object SoftShadow {
    private val images = HashMap<Int, ImageBitmap>()

    /** Renders the shadow bitmap for an elevation of [elevationPx] ahead of time (call off the main thread). */
    fun warm(elevationPx: Float) {
        runCatching { image((elevationPx * 0.8f).roundToInt().coerceIn(1, 64)) }
    }

    /** The bitmap for a blur of [blurPx]: a black core of 3 blurs, a margin of 1.5 blurs round it. */
    private fun image(blurPx: Int): ImageBitmap = synchronized(images) {
        images.getOrPut(blurPx) {
            val pad = pad(blurPx)
            val core = core(blurPx)
            val n = core + pad * 2
            val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                maskFilter = BlurMaskFilter(blurPx.coerceAtLeast(1).toFloat(), BlurMaskFilter.Blur.NORMAL)
            }
            c.drawRect(pad.toFloat(), pad.toFloat(), (pad + core).toFloat(), (pad + core).toFloat(), p)
            bmp.prepareToDraw()
            bmp.asImageBitmap()
        }
    }

    private fun pad(blur: Int): Int = ceil(blur * 1.5f).toInt().coerceAtLeast(2)
    private fun core(blur: Int): Int = (blur * 3).coerceAtLeast(6)

    /**
     * The shadow under a [w] x [h] box for an elevation of about [elevationPx]: blurred by 0.8 of it, dropped by
     * 0.4 of it, a little narrower than the box, at 0.38 alpha. Built once per size (in drawWithCache).
     */
    fun plan(density: androidx.compose.ui.unit.Density, elevationPx: Float, w: Float, h: Float, alpha: Float = 0.38f): Plan {
        val blur = (elevationPx * 0.8f).roundToInt().coerceIn(1, 64)
        val inset = with(density) { 1.dp.toPx() }
        return Plan(image(blur), pad(blur), core(blur), inset, elevationPx * 0.4f, w, h, alpha)
    }

    class Plan(
        private val img: ImageBitmap,
        pad: Int,
        core: Int,
        inset: Float,
        dy: Float,
        w: Float,
        h: Float,
        private val alpha: Float,
    ) {
        // Nine slices: source and destination rectangles as value types, worked out once.
        private val src = arrayOfNulls<IntRect4>(9)
        private val dst = arrayOfNulls<IntRect4>(9)

        init {
            val n = core + pad * 2
            val half = pad + core / 2
            // The destination: the box grown by the margin, inset a little at the sides, dropped by dy.
            val l = (inset - pad).roundToInt()
            val t = (dy - pad + inset).roundToInt()
            val r = (w - inset + pad).roundToInt()
            val b = (h + dy + pad - inset * 0.5f).roundToInt()
            val dw = (r - l).coerceAtLeast(2)
            val dh = (b - t).coerceAtLeast(2)
            val cw = min(half, dw / 2)
            val ch = min(half, dh / 2)
            val sxs = intArrayOf(0, half, n - half, n)
            val sys = intArrayOf(0, half, n - half, n)
            val dxs = intArrayOf(l, l + cw, l + dw - cw, l + dw)
            val dys = intArrayOf(t, t + ch, t + dh - ch, t + dh)
            var k = 0
            for (j in 0 until 3) {
                for (i in 0 until 3) {
                    // The centre slices of the source are zero wide (n - half == half): use one middle pixel.
                    val sx0 = if (i == 1) half - 1 else sxs[i]
                    val sx1 = if (i == 1) half + 1 else sxs[i + 1]
                    val sy0 = if (j == 1) half - 1 else sys[j]
                    val sy1 = if (j == 1) half + 1 else sys[j + 1]
                    src[k] = IntRect4(sx0, sy0, sx1 - sx0, sy1 - sy0)
                    dst[k] = IntRect4(dxs[i], dys[j], dxs[i + 1] - dxs[i], dys[j + 1] - dys[j])
                    k++
                }
            }
        }

        fun draw(scope: DrawScope) {
            if (!img.isAlive()) return
            for (k in 0 until 9) {
                val s = src[k] ?: continue
                val d = dst[k] ?: continue
                if (d.w <= 0 || d.h <= 0 || s.w <= 0 || s.h <= 0) continue
                scope.drawImage(
                    img,
                    srcOffset = IntOffset(s.x, s.y),
                    srcSize = IntSize(s.w, s.h),
                    dstOffset = IntOffset(d.x, d.y),
                    dstSize = IntSize(d.w, d.h),
                    alpha = alpha,
                    filterQuality = FilterQuality.Low,
                )
            }
        }
    }

    class IntRect4(val x: Int, val y: Int, val w: Int, val h: Int)
}

/** A soft shadow under this box (see [SoftShadow]); use it where Modifier.shadow would be drawn on many moving items. */
internal fun Modifier.softShadow(elevation: Dp, alpha: Float = 0.38f): Modifier = this.drawWithCache {
    val plan = SoftShadow.plan(this, elevation.toPx(), size.width, size.height, alpha)
    onDrawBehind { plan.draw(this) }
}

/** Playlists' own cover photos, decoded once at 384 px (keyed by the photo's path). */
internal object CoverPhotos {
    private val cache = object : LruCache<String, ImageBitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = (value.width * value.height * 4 / 1024).coerceAtLeast(1)
    }

    @Synchronized
    fun peek(path: String): ImageBitmap? = cache.get(path)

    @Synchronized
    fun put(path: String, img: ImageBitmap) {
        cache.put(path, img)
    }
}

/** A sleeve's decode size from its drawn width in pixels. */
internal fun sleevePx(sizePx: Float): Int = sizePx.roundToInt().coerceAtLeast(1)
