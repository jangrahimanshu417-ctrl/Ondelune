package com.ondelune.player.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LongSparseArray
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.Player
import com.ondelune.player.history.ListenHistory
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v0.9 B: record wear. Albums played often show it: from 10 plays a light patina, from 25 more, from 50 a
 * well-loved record (softer, warmer sheen, faint fine scuff arcs, a slightly glossier label) and, on the browse
 * sleeves, worn corners and a ring worn through the sleeve by the record inside. The overlays are rendered
 * once per level off the main thread; drawing them costs one bitmap blit.
 */

/** Plays (of any of its songs) at which an album reaches wear levels 1, 2 and 3. */
private val WEAR_STEPS = intArrayOf(10, 25, 50)

fun wearLevelFor(plays: Int): Int = when {
    plays >= WEAR_STEPS[2] -> 3
    plays >= WEAR_STEPS[1] -> 2
    plays >= WEAR_STEPS[0] -> 1
    else -> 0
}

/** Album plays, cached for the wear; refreshed when a play is written (ListenHistory.version) or the stats change. */
object WearStore {
    private var counts = LongSparseArray<Int>()
    private var keyed: Map<String, Int> = emptyMap()

    /** Bumped when the counts change, so the sleeves' and the record's caches refresh (snapshot state). */
    var version by mutableIntStateOf(0)
        private set

    /** v2.2.0: true once the counts were built with the library (the Hall of Records waits for it). */
    var loaded by mutableStateOf(false)
        private set

    internal fun set(byAlbum: LongSparseArray<Int>, byKey: Map<String, Int>, withLibrary: Boolean = false) {
        counts = byAlbum
        keyed = byKey
        if (withLibrary) loaded = true
        version++
    }

    /** The overlays finished rendering: everything that shows wear draws again. */
    internal fun touch() {
        version++
    }

    /** Plays of the album with this MediaStore id (0 when unknown). */
    fun plays(albumId: Long): Int = counts.get(albumId, 0)

    /** The wear level (0..3) of an album by its history key (its MediaStore id as text, or "t:album|artist"). */
    fun wearLevel(albumKey: String): Int {
        val id = albumKey.toLongOrNull()
        return wearLevelFor(if (id != null) plays(id) else keyed[albumKey] ?: 0)
    }

    fun wearLevel(albumId: Long): Int = wearLevelFor(plays(albumId))
}

/** The B5 helper: the wear level (0..3) of an album by its key. */
fun wearLevel(albumKey: String): Int = WearStore.wearLevel(albumKey)

/** Pre-rendered overlays: the record's scuffs (they turn with it) and the sleeve's ring and corners, per level. */
object WearArt {
    private val record = arrayOfNulls<ImageBitmap>(4)
    private val sleeve = arrayOfNulls<ImageBitmap>(4)

    /** The record overlay for [level], or null until it is rendered (never renders on the calling thread). */
    fun recordFor(level: Int): ImageBitmap? = if (level in 1..3) record[level] else null

    fun sleeveFor(level: Int): ImageBitmap? = if (level in 1..3) sleeve[level] else null

    /** Renders every level once; call off the main thread. */
    @Synchronized
    fun prepare() {
        for (l in 1..3) {
            if (record[l] == null) record[l] = runCatching { renderRecord(l).asImageBitmap() }.getOrNull()
            if (sleeve[l] == null) sleeve[l] = runCatching { renderSleeve(l).asImageBitmap() }.getOrNull()
        }
    }

    /** Fine scuff arcs, mostly along the grooves, a few across them, between the label and the rim (512 px). */
    private fun renderRecord(level: Int): Bitmap {
        val n = 512
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val c = n / 2f
        val r = n / 2f
        val rnd = java.util.Random(9001L + level)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val oval = RectF()
        val arcs = when (level) {
            1 -> 26
            2 -> 60
            else -> 110
        }
        for (i in 0 until arcs) {
            val rr = r * (0.38f + 0.58f * rnd.nextFloat())
            val start = 360f * rnd.nextFloat()
            val sweep = 6f + 34f * rnd.nextFloat() * rnd.nextFloat()
            p.strokeWidth = 0.5f + 0.8f * rnd.nextFloat()
            p.color = android.graphics.Color.argb(14 + rnd.nextInt(16 + 8 * level), 255, 246, 230)
            oval.set(c - rr, c - rr, c + rr, c + rr)
            cv.drawArc(oval, start, sweep, false, p)
        }
        // A few scratches across the grooves: short, very faint chords.
        val scratches = 3 * level
        for (i in 0 until scratches) {
            val a = (2.0 * Math.PI * rnd.nextDouble()).toFloat()
            val r0 = r * (0.42f + 0.5f * rnd.nextFloat())
            val len = r * (0.05f + 0.12f * rnd.nextFloat())
            val tilt = a + 1.2f + 0.6f * rnd.nextFloat()
            val x0 = c + r0 * cos(a)
            val y0 = c + r0 * sin(a)
            p.strokeWidth = 0.6f
            p.color = android.graphics.Color.argb(20 + 6 * level, 255, 248, 236)
            cv.drawLine(x0, y0, x0 + len * cos(tilt), y0 + len * sin(tilt), p)
        }
        // A warm, dusty haze in the run-out and at the rim, where hands and the stylus have been.
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.05f
        p.color = android.graphics.Color.argb(6 + 4 * level, 255, 226, 180)
        cv.drawCircle(c, c, r * 0.94f, p)
        p.strokeWidth = r * 0.04f
        cv.drawCircle(c, c, r * 0.4f, p)
        return bmp
    }

    /** Ring wear (the record's circle rubbed through the sleeve) and softened, lighter corners (256 px). */
    private fun renderSleeve(level: Int): Bitmap {
        val n = 256
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val c = n / 2f
        val rnd = java.util.Random(4242L + level)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        // The ring: a broken, pale circle a little inside the edges.
        val rr = n * 0.43f
        val oval = RectF(c - rr, c - rr, c + rr, c + rr)
        val segments = 18
        for (i in 0 until segments) {
            val start = i * 360f / segments + rnd.nextFloat() * 6f
            val sweep = 360f / segments * (0.35f + 0.6f * rnd.nextFloat())
            p.strokeWidth = n * (0.008f + 0.010f * rnd.nextFloat()) * (0.7f + 0.3f * level)
            p.color = android.graphics.Color.argb(16 + 12 * level + rnd.nextInt(10), 255, 248, 236)
            cv.drawArc(oval, start, sweep, false, p)
        }
        // Worn corners: small pale fans, the paper's colour showing through.
        p.style = Paint.Style.FILL
        val cr = n * (0.05f + 0.025f * level)
        val corners = floatArrayOf(0f, 0f, n.toFloat(), 0f, 0f, n.toFloat(), n.toFloat(), n.toFloat())
        for (k in 0 until 4) {
            val x = corners[k * 2]
            val y = corners[k * 2 + 1]
            val g = android.graphics.RadialGradient(
                x, y, cr,
                intArrayOf(android.graphics.Color.argb(40 + 18 * level, 250, 240, 222), android.graphics.Color.argb(0, 250, 240, 222)),
                null, android.graphics.Shader.TileMode.CLAMP,
            )
            p.shader = g
            cv.drawCircle(x, y, cr, p)
        }
        p.shader = null
        // Edge scuffs along the open side.
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f
        val edges = 8 * level
        for (i in 0 until edges) {
            val y = n * rnd.nextFloat()
            val len = n * (0.01f + 0.03f * rnd.nextFloat())
            p.color = android.graphics.Color.argb(26 + 8 * level, 255, 246, 230)
            cv.drawLine(n - 1.5f, y, n - 1.5f - len * 0.3f, y + len, p)
        }
        return bmp
    }
}

/** Draws an album's sleeve wear over its sleeve (nothing below 10 plays); one cached bitmap blit. */
fun Modifier.sleeveWear(albumId: Long): Modifier = this.drawWithCache {
    // Reading the version ties this cache to the counts (and the overlays) changing.
    val level = if (WearStore.version >= 0) WearStore.wearLevel(albumId) else 0
    val dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
    onDrawWithContent {
        drawContent()
        val img = WearArt.sleeveFor(level)
        if (img != null) {
            drawImage(
                img,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(img.width, img.height),
                dstOffset = IntOffset.Zero,
                dstSize = dstSize,
                filterQuality = FilterQuality.Low,
            )
        }
    }
}

/**
 * v0.9 B: the room's quiet helpers, composed once in Root: the needle drop's seek, the playing record's wear
 * (refreshed when a play is written) and the wear overlays (rendered once, off the main thread).
 */
@Composable
fun ListeningExtras(state: AppState) {
    val context = LocalContext.current
    val motion = state.motion
    val seek = remember(state) {
        val f: (Long) -> Unit = { ms ->
            val c = state.controller
            if (c != null && c.mediaItemCount > 0) {
                c.seekTo(ms.coerceAtLeast(0L))
                // A needle lowered on a turning record plays: start it if it was paused (at the listener's own volume).
                if (!c.isPlaying) {
                    if (c.playbackState == Player.STATE_IDLE) c.prepare()
                    c.play()
                }
            }
        }
        f
    }
    SideEffect { motion.onNeedleSeek = seek }

    val historyVersion by ListenHistory.version.collectAsState()
    val storeVersion by Store.version.collectAsState()
    val lib = state.library
    LaunchedEffect(Unit) {
        ListenHistory.init(context)
        withContext(Dispatchers.Default) { WearArt.prepare() }
        WearStore.touch()
    }
    LaunchedEffect(historyVersion, storeVersion, lib) {
        val byKey = ListenHistory.albumPlayCounts()
        val arr = withContext(Dispatchers.Default) {
            val out = LongSparseArray<Int>()
            // The statistics kept since v0.2 count too, so a well-played library shows its wear from day one.
            val trackPlays = Store.allStats()
            if (lib != null) {
                for ((id, st) in trackPlays) {
                    val t = lib.byId[id] ?: continue
                    if (st.playCount > 0) out.put(t.albumId, out.get(t.albumId, 0) + st.playCount)
                }
            }
            for ((k, n) in byKey) {
                val id = k.toLongOrNull() ?: continue
                out.put(id, max(out.get(id, 0), n))
            }
            out
        }
        WearStore.set(arr, byKey, lib != null)
    }
    val albumId = state.current?.albumId
    val wv = WearStore.version
    LaunchedEffect(albumId, wv) {
        motion.wear = if (albumId == null) 0 else WearStore.wearLevel(albumId)
    }
}
