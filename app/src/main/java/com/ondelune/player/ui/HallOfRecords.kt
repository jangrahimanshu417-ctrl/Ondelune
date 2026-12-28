package com.ondelune.player.ui

import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.eggs.Eggs
import com.ondelune.player.history.ListenHistory
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.rememberAlbumArt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v2.2.0 The Hall of Records (approved concept A: a walnut-panelled wall of framed record awards under brass lights).
 * The wall is a photographed plate (assets/hall_cover.webp for the cover screen, hall_unfolded.webp unfolded,
 * hall_upright.webp unfolded and held upright) with
 * empty frames; the app places each album's sleeve, its disc and an engraved brass nameplate inside the mats.
 * A disc is earned by plays of songs from the album (the same counts as the record wear, history included).
 */

object HallUi {
    var open by mutableStateOf(false)
}

/** v2.8.0 C1: Settings stays open underneath, so Back returns to the Settings page it came from. */
@Suppress("UNUSED_PARAMETER")
fun openHall(state: AppState) {
    HallUi.open = true
}

enum class HallTier(val label: String, val plays: Int) {
    GOLD("Gold", 50),
    PLATINUM("Platinum", 100),
    DIAMOND("Diamond", 250),
}

fun hallTierFor(plays: Int): HallTier? = when {
    plays >= HallTier.DIAMOND.plays -> HallTier.DIAMOND
    plays >= HallTier.PLATINUM.plays -> HallTier.PLATINUM
    plays >= HallTier.GOLD.plays -> HallTier.GOLD
    else -> null
}

class HallEntry(val album: Album, val plays: Int, val tier: HallTier, val earnedAt: Long)

/** The wall's empty mats as fractions of its plate (x0, y0, x1, y1), row by row, measured on the plates. */
private class HallPlate(
    val asset: String,
    val mats: List<Rect>,
    val titleY: Float,
    val captionY: Float,
    val pxW: Int,
    val pxH: Int,
)

private val HALL_COVER = HallPlate(
    "hall_cover.webp",
    listOf(
        Rect(0.1177f, 0.4525f, 0.3358f, 0.5573f), Rect(0.3939f, 0.4499f, 0.6177f, 0.5586f), Rect(0.6788f, 0.4505f, 0.9041f, 0.5592f),
        Rect(0.1177f, 0.5931f, 0.3358f, 0.7038f), Rect(0.3968f, 0.5938f, 0.6192f, 0.7044f), Rect(0.6802f, 0.5944f, 0.9055f, 0.7044f),
        Rect(0.1177f, 0.7402f, 0.3372f, 0.8509f), Rect(0.3968f, 0.7402f, 0.6206f, 0.8509f), Rect(0.6817f, 0.7402f, 0.9070f, 0.8509f),
    ),
    titleY = 0.25f,
    captionY = 0.355f,
    pxW = 688,
    pxH = 1536,
)

private val HALL_UNFOLDED = HallPlate(
    "hall_unfolded.webp",
    listOf(
        Rect(0.1587f, 0.1787f, 0.2978f, 0.3867f), Rect(0.3409f, 0.1787f, 0.4801f, 0.3867f),
        Rect(0.5224f, 0.1787f, 0.6623f, 0.3867f), Rect(0.7046f, 0.1787f, 0.8446f, 0.3867f),
        Rect(0.1587f, 0.4551f, 0.2978f, 0.6641f), Rect(0.3401f, 0.4551f, 0.4801f, 0.6641f),
        Rect(0.5224f, 0.4551f, 0.6623f, 0.6641f), Rect(0.7046f, 0.4551f, 0.8446f, 0.6641f),
    ),
    titleY = 0.035f,
    captionY = 0.70f,
    pxW = 1229,
    pxH = 1024,
)

/** v2.3.2: the unfolded wall extended up and down (hall_upright.webp, 1229x1366) for the unfolded screen held upright;
 *  the original wall sits unchanged at rows 171..1195, so its mats are the unfolded ones mapped into the taller plate. */
private val HALL_UPRIGHT = HallPlate(
    "hall_upright.webp",
    listOf(
        Rect(0.1587f, 0.2591f, 0.2978f, 0.4151f), Rect(0.3409f, 0.2591f, 0.4801f, 0.4151f),
        Rect(0.5224f, 0.2591f, 0.6623f, 0.4151f), Rect(0.7046f, 0.2591f, 0.8446f, 0.4151f),
        Rect(0.1587f, 0.4663f, 0.2978f, 0.6230f), Rect(0.3401f, 0.4663f, 0.4801f, 0.6230f),
        Rect(0.5224f, 0.4663f, 0.6623f, 0.6230f), Rect(0.7046f, 0.4663f, 0.8446f, 0.6230f),
    ),
    titleY = 0.1514f,
    captionY = 0.6499f,
    pxW = 1229,
    pxH = 1366,
)

object HallStore {
    /** Every album with a disc: Diamond first, then Platinum and Gold, the newest first within a tier. */
    suspend fun load(lib: Library): List<HallEntry> = withContext(Dispatchers.Default) {
        val out = ArrayList<HallEntry>()
        val counts = runCatching { ListenHistory.albumPlayCounts() }.getOrDefault(emptyMap())
        // 2.15.0: work out every album's wanted play first, then fetch all the dates in one batched query.
        class Pending(val album: Album, val n: Int, val tier: HallTier, val nth: Int)
        val pending = ArrayList<Pending>()
        for (a in lib.albums) {
            val n = WearStore.plays(a.id)
            val t = hallTierFor(n) ?: continue
            // the history may hold fewer plays than the stats (plays before v2.2.0): offset by the missing ones
            val hist = counts[a.id.toString()] ?: 0
            pending += Pending(a, n, t, t.plays - (n - hist))
        }
        val want = HashMap<String, Int>()
        for (p in pending) if (p.nth >= 1) want[p.album.id.toString()] = p.nth
        val batch = runCatching { ListenHistory.nthPlaysAt(want) }.getOrNull()
        for (p in pending) {
            val key = p.album.id.toString()
            val at = when {
                p.nth < 1 -> 0L
                batch != null -> batch[key] ?: 0L
                else -> runCatching { ListenHistory.nthPlayAt(key, p.nth) }.getOrDefault(0L) // the batch failed: per album
            }
            out += HallEntry(p.album, p.n, p.tier, at)
        }
        out.sortedWith(compareByDescending<HallEntry> { it.tier.ordinal }.thenByDescending { it.earnedAt }.thenByDescending { it.plays })
    }

    /** The album nearest its next disc, for the empty wall ("38 of 50"). */
    fun nearest(lib: Library): Pair<Album, Int>? {
        var best: Album? = null
        var bestN = 0
        for (a in lib.albums) {
            val n = WearStore.plays(a.id)
            if (n < HallTier.GOLD.plays && n > bestN) {
                bestN = n
                best = a
            }
        }
        return best?.let { it to bestN }
    }
}

// ---------------------------------------------------------------- The quiet award when a disc is earned

private const val HALL_AWARD = "hall_"

fun isHallAward(kind: String): Boolean = kind.startsWith(HALL_AWARD)

/**
 * Watches the play counts; when an album crosses a tier, the award plaque shows once (the first count only
 * remembers the discs already earned, so an old library is not greeted by a flood of awards).
 */
@Composable
fun HallWatcher(state: AppState) {
    val lib = state.library
    val wv = WearStore.version
    LaunchedEffect(wv, lib) {
        if (lib == null || lib.isEmpty || !WearStore.loaded) return@LaunchedEffect
        delay(2500) // the counts settle after a play is written
        try {
            val now = withContext(Dispatchers.Default) {
                val m = HashMap<String, Pair<Album, HallTier>>()
                for (a in lib.albums) {
                    val t = hallTierFor(WearStore.plays(a.id)) ?: continue
                    for (k in HallTier.values()) if (k.ordinal <= t.ordinal) m["${a.id}:${k.name}"] = a to k
                }
                m
            }
            val seen = Prefs.hallSeen
            if (!Prefs.hallInit) {
                Prefs.hallSeen = seen + now.keys
                Prefs.hallInit = true
                return@LaunchedEffect
            }
            val fresh = now.filterKeys { it !in seen }
            if (fresh.isEmpty()) return@LaunchedEffect
            if (Eggs.award != null) return@LaunchedEffect // another award is showing: this one waits for the next count
            Prefs.hallSeen = seen + fresh.keys
            val top = fresh.values.maxByOrNull { it.second.ordinal } ?: return@LaunchedEffect
            Eggs.show(HALL_AWARD + top.second.name, "${top.second.label} · ${top.first.title}")
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }
}

/** The award plaque for a new disc (drawn by the easter-egg layer's AwardOverlay). */
@Composable
fun HallAwardPlaque(kind: String, text: String) {
    val skin = LocalSkin.current
    val tier = runCatching { HallTier.valueOf(kind.removePrefix(HALL_AWARD)) }.getOrDefault(HallTier.GOLD)
    Column(
        Modifier
            .width(240.dp)
            .background(Brush.verticalGradient(listOf(Color(0xFF1A1714), Color(0xFF0D0C0B))), RoundedCornerShape(4.dp))
            .border(2.dp, Brush.linearGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD_DEEP, EGG_GOLD)), RoundedCornerShape(4.dp))
            .padding(10.dp)
            .background(MAT, RoundedCornerShape(2.dp))
            .padding(vertical = 18.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(150.dp)) { drawHallDisc(tier, null, center, size.minDimension / 2f) }
        Spacer(Modifier.height(14.dp))
        Text(
            text,
            color = Color(0xFF2A2218),
            fontFamily = skin.display,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text("Hall of Records", color = Color(0xFF76695A), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp)
    }
}

// ---------------------------------------------------------------- Drawing

private val MAT = Color(0xFFEFE6D2)
private val BRASS_HI = Color(0xFFE9CF8E)
private val BRASS = Color(0xFFC49A4E)
private val BRASS_LO = Color(0xFF8A6526)
private val ENGRAVE = Color(0xFF2E2112)

private fun tierColors(t: HallTier): List<Color> = when (t) {
    HallTier.GOLD -> listOf(Color(0xFFFFE9A8), Color(0xFFD4A43C), Color(0xFF8E6A1E), Color(0xFFE8C063), Color(0xFFFFF1C4), Color(0xFFB0872E), Color(0xFFFFE9A8))
    HallTier.PLATINUM -> listOf(Color(0xFFFFFFFF), Color(0xFFC9CDD3), Color(0xFF8C9199), Color(0xFFDDE1E6), Color(0xFFFFFFFF), Color(0xFFA5AAB2), Color(0xFFFFFFFF))
    // Diamond: an icy, faintly prismatic white (blue, rose and mint lights) so it never reads as platinum.
    HallTier.DIAMOND -> listOf(Color(0xFFF4FAFF), Color(0xFFBFDDFF), Color(0xFF8EA3C4), Color(0xFFFFD9EE), Color(0xFFCFFFEA), Color(0xFFA9B8DA), Color(0xFFF4FAFF))
}

/** A mirror-polished award disc: a metal sweep, fine grooves, a lip, and the album's cover as its label. */
internal fun DrawScope.drawHallDisc(tier: HallTier, art: ImageBitmap?, c: Offset, r: Float) {
    drawCircle(Color.Black.copy(alpha = 0.35f), r * 1.01f, c + Offset(r * 0.03f, r * 0.05f))
    drawCircle(Brush.sweepGradient(tierColors(tier), c), r, c)
    val groove = tierColors(tier)[2].copy(alpha = 0.22f)
    var k = 0.42f
    while (k < 0.95f) {
        drawCircle(groove, r * k, c, style = Stroke(max(0.6f, r * 0.006f)))
        k += 0.035f
    }
    // A soft highlight across the face, as under the picture light.
    drawCircle(
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.32f), Color.Transparent, Color.White.copy(alpha = 0.10f)), c - Offset(r, r), c + Offset(r, r)),
        r,
        c,
    )
    drawCircle(tierColors(tier)[2].copy(alpha = 0.7f), r * 0.985f, c, style = Stroke(max(1f, r * 0.02f)))
    if (tier == HallTier.DIAMOND) {
        // A few cold sparkles.
        for (i in 0 until 11) {
            val a = i * 0.57f + 0.3f
            val d = 0.38f + 0.05f * i
            val p = c + Offset(cos(a) * r * d, sin(a) * r * d)
            val s = r * (if (i % 3 == 0) 0.075f else 0.045f)
            drawLine(Color.White.copy(alpha = 0.85f), p - Offset(s, 0f), p + Offset(s, 0f), max(1f, r * 0.012f))
            drawLine(Color.White.copy(alpha = 0.85f), p - Offset(0f, s), p + Offset(0f, s), max(1f, r * 0.012f))
        }
    }
    val lr = r * 0.30f
    if (art != null) {
        val clip = Path().apply { addOval(Rect(c.x - lr, c.y - lr, c.x + lr, c.y + lr)) }
        clipPath(clip) {
            val side = min(art.width, art.height)
            drawImage(
                art,
                srcOffset = IntOffset((art.width - side) / 2, (art.height - side) / 2),
                srcSize = IntSize(side, side),
                dstOffset = IntOffset((c.x - lr).roundToInt(), (c.y - lr).roundToInt()),
                dstSize = IntSize((lr * 2).roundToInt(), (lr * 2).roundToInt()),
                filterQuality = FilterQuality.High,
            )
        }
    } else {
        drawCircle(Color(0xFF1E2433), lr, c)
    }
    drawCircle(tierColors(tier)[2], lr, c, style = Stroke(max(1f, r * 0.015f)))
    drawCircle(Color(0xFF151515), r * 0.035f, c)
}

private fun DrawScope.drawNameplate(r: Rect) {
    val cr = androidx.compose.ui.geometry.CornerRadius(r.height * 0.08f)
    drawRoundRect(Color.Black.copy(alpha = 0.28f), Offset(r.left + 1.5f, r.top + 2f), r.size, cr)
    drawRoundRect(Brush.verticalGradient(listOf(BRASS_HI, BRASS, BRASS_LO), r.top, r.bottom), r.topLeft, r.size, cr)
    drawRoundRect(BRASS_LO, Offset(r.left + 1f, r.top + 1f), Size(r.width - 2f, r.height - 2f), cr, style = Stroke(1f))
    val sr = max(1.2f, r.height * 0.035f)
    for (p in listOf(Offset(r.left + sr * 3f, r.center.y), Offset(r.right - sr * 3f, r.center.y))) {
        drawCircle(BRASS_LO, sr, p)
        drawCircle(BRASS_HI, sr * 0.5f, p - Offset(sr * 0.25f, sr * 0.25f))
    }
}

// ---------------------------------------------------------------- The wall

@Composable
fun HallOverlay(state: AppState) {
    val open = HallUi.open
    val reduce = rememberReduceMotion()
    val fade = remember { Animatable(0f) }
    LaunchedEffect(open) {
        if (reduce) fade.snapTo(if (open) 1f else 0f) else fade.animateTo(if (open) 1f else 0f, tween(if (open) 520 else 380, easing = FastOutSlowInEasing))
    }
    val shown by remember { derivedStateOf { fade.value > 0.001f } }
    if (!open && !shown) return
    var zoom by remember { mutableStateOf<HallEntry?>(null) }
    BackHandler(enabled = open) { if (zoom != null) zoom = null else HallUi.open = false }
    Box(
        Modifier
            .fillMaxSize()
            // v2.8.0 C1: Settings stays open underneath, so the overlay takes every touch (nothing reaches the rows below).
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .graphicsLayer { alpha = fade.value }
            .background(Color(0xFF120D09)),
    ) {
        HallWall(state, onZoom = { zoom = it })
        val z = zoom
        if (z != null) HallZoom(state, z) { zoom = null }
    }
}

@Composable
private fun HallWall(state: AppState, onZoom: (HallEntry) -> Unit) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val view = LocalView.current
    val lib = state.library
    val wv = WearStore.version
    val entries by produceState<List<HallEntry>?>(null, lib, wv) {
        value = if (lib == null) emptyList() else runCatching { HallStore.load(lib) }.getOrDefault(emptyList())
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val wide = wPx > hPx * 0.8f
        // v2.3.2: the upright unfolded screen (about 0.9) gets the taller wall; landscape keeps the original.
        val plate = if (!wide) HALL_COVER else if (wPx / hPx < 1.04f) HALL_UPRIGHT else HALL_UNFOLDED
        val pic by produceState<ImageBitmap?>(null, plate.asset) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.assets.open(plate.asset).use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
            }
        }
        // The plate covers the screen; it is centred, so the frames stay whole on both screens (the plates are cut
        // to each screen's shape, a little crop at most on other phones).
        val p = pic
        val pw = (p?.width ?: plate.pxW).toFloat()
        val ph = (p?.height ?: plate.pxH).toFloat()
        // v2.2.0 audit: fill only when the screen is near the plate's shape; otherwise show the whole plate
        // (the cover screen held sideways, tablets), so no frame is ever cut off.
        // v2.3.2: fill the screen (no dark bars) whenever every frame and the title stay whole, with a small margin,
        // at the covering scale, e.g. the unfolded screen held upright; otherwise show the whole plate as before.
        val cover = max(wPx / pw, hPx / ph)
        val fill = run {
            val cw = pw * cover
            val ch = ph * cover
            val cx0 = (wPx - cw) / 2f
            val cy0 = (hPx - ch) / 2f
            val marginX = wPx * 0.02f
            var ok = cy0 + plate.titleY * ch >= 0f
            for (m in plate.mats) {
                if (cx0 + m.left * cw < marginX || cx0 + m.right * cw > wPx - marginX) ok = false
                if (cy0 + m.top * ch < 0f || cy0 + m.bottom * ch > hPx) ok = false
            }
            ok
        }
        val sc = if (fill) cover else min(wPx / pw, hPx / ph)
        val short = hPx < with(dens) { 520.dp.toPx() }
        val dw = pw * sc
        val dh = ph * sc
        val dx = (wPx - dw) / 2f
        val dy = (hPx - dh) / 2f
        fun mat(i: Int): Rect {
            val m = plate.mats[i]
            return Rect(dx + m.left * dw, dy + m.top * dh, dx + m.right * dw, dy + m.bottom * dh)
        }
        Canvas(Modifier.fillMaxSize()) {
            if (p != null) {
                drawImage(
                    p,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(p.width, p.height),
                    dstOffset = IntOffset(dx.roundToInt(), dy.roundToInt()),
                    dstSize = IntSize(dw.roundToInt(), dh.roundToInt()),
                    filterQuality = FilterQuality.High,
                )
            }
        }
        val list = entries ?: emptyList()
        val per = plate.mats.size
        val pages = max(1, ceil(list.size / per.toFloat()).toInt())
        var page by remember { mutableIntStateOf(0) }
        if (page > pages - 1) page = pages - 1
        val turn = remember { Animatable(1f) }
        LaunchedEffect(page) {
            turn.snapTo(0f)
            turn.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
        }
        val swipe = with(dens) { 56.dp.toPx() }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(pages) {
                    var acc = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { acc = 0f },
                        onDragEnd = {
                            if (acc < -swipe && page < pages - 1) {
                                page++
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            } else if (acc > swipe && page > 0) {
                                page--
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        },
                    ) { _, d -> acc += d }
                },
        ) {
            val shown = list.drop(page * per).take(per)
            for ((i, e) in shown.withIndex()) {
                val r = mat(i)
                HallFrame(e, r, Modifier.graphicsLayer { alpha = turn.value }) {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    onZoom(e)
                }
            }
        }
        // The engraved title, its rule and the count.
        val insetTop = WindowInsets.statusBars.getTop(dens).toFloat()
        val titleTop = max(dy + plate.titleY * dh, insetTop + with(dens) { 6.dp.toPx() })
        Column(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, titleTop.roundToInt()) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Hall of Records",
                color = Color(0xFFE2C68A),
                fontFamily = skin.display,
                fontSize = if (short) 22.sp else if (wide) 38.sp else 34.sp,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .width(if (wide) 360.dp else 260.dp)
                    .height(1.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xCCC9A257), Color.Transparent))),
            )
        }
        val gold = list.count { it.tier == HallTier.GOLD }
        val plat = list.count { it.tier == HallTier.PLATINUM }
        val dia = list.count { it.tier == HallTier.DIAMOND }
        val caption = when {
            entries == null -> ""
            list.isEmpty() -> {
                val near = lib?.let { HallStore.nearest(it) }
                if (near != null) "Your first gold disc: ${near.first.title} · ${near.second} of ${HallTier.GOLD.plays} plays"
                else "A gold disc comes with ${HallTier.GOLD.plays} plays of one album"
            }
            else -> listOfNotNull(
                if (gold > 0) "$gold gold" else null,
                if (plat > 0) "$plat platinum" else null,
                if (dia > 0) "$dia diamond" else null,
            ).joinToString("  ·  ")
        }
        val capY = if (wide) dy + plate.captionY * dh else titleTop + with(dens) { 62.dp.toPx() }
        Text(
            caption,
            color = Color(0xFFD9C08A),
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, capY.roundToInt()) }
                .padding(horizontal = 28.dp),
        )
        if (pages > 1) {
            val dotsY = if (wide) capY + with(dens) { 30.dp.toPx() } else mat(per - 1).bottom + with(dens) { 14.dp.toPx() }
            Row(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, dotsY.roundToInt()) },
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                for (k in 0 until pages) {
                    Box(
                        Modifier
                            .size(if (k == page) 7.dp else 5.dp)
                            .background(if (k == page) Color(0xFFE2C68A) else Color(0x66E2C68A), RoundedCornerShape(50)),
                    )
                }
            }
        }
        Box(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp)) {
            GlyphIcon(Glyph.BACK, Color(0xFFE2C68A), 18.dp) { HallUi.open = false }
        }
    }
}

/** One framed award inside its mat: the sleeve at the left, the disc beside it, the brass nameplate below. */
@Composable
private fun HallFrame(e: HallEntry, mat: Rect, modifier: Modifier, onTap: () -> Unit) {
    val dens = LocalDensity.current
    val skin = LocalSkin.current
    val art = rememberAlbumArt(e.album.id, e.album.tracks.firstOrNull())
    val tap by rememberUpdatedState(onTap) // the entry refreshes with every play; the tap opens the current one
    // Everything is sized from the mat's width (the same in every row), and the group is centred in the mat, so
    // every frame on a screen matches exactly; the nameplate never grows past 0.36 of the width.
    val w = mat.width
    val pad = w * 0.09f
    val s = (w - pad * 2f) / 1.72f
    val gap = pad * 0.7f
    val plateH = min(w * 0.36f, mat.height - s - gap - pad * 1.6f).coerceAtLeast(1f)
    val group = s + gap + plateH
    val artTop = mat.top + max(pad * 0.8f, (mat.height - group) / 2f)
    val sleeveRect = Rect(mat.left + pad, artTop, mat.left + pad + s, artTop + s)
    val discC = Offset(sleeveRect.right + s * 0.22f, sleeveRect.center.y)
    val plateTop = sleeveRect.bottom + gap
    val plateRect = Rect(mat.left + pad * 0.8f, plateTop, mat.right - pad * 0.8f, plateTop + plateH)
    Box(
        modifier
            .offset { IntOffset(mat.left.roundToInt(), mat.top.roundToInt()) }
            .size(with(dens) { mat.width.toDp() }, with(dens) { mat.height.toDp() })
            .pointerInput(e.album.id) { detectTapGestures { tap() } },
    )
    Canvas(modifier.fillMaxSize()) {
        drawHallDisc(e.tier, art, discC, s * 0.47f)
        // The sleeve, with a thin shadow so it sits on the mat.
        drawRect(Color.Black.copy(alpha = 0.30f), sleeveRect.topLeft + Offset(1.5f, 2.5f), sleeveRect.size)
        if (art != null) {
            drawImage(
                art,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(art.width, art.height),
                dstOffset = IntOffset(sleeveRect.left.roundToInt(), sleeveRect.top.roundToInt()),
                dstSize = IntSize(sleeveRect.width.roundToInt(), sleeveRect.height.roundToInt()),
                filterQuality = FilterQuality.High,
            )
        } else {
            drawRect(Color(0xFF2B3040), sleeveRect.topLeft, sleeveRect.size)
        }
        drawNameplate(plateRect)
    }
    // The engraving: album, artist, the tier and its plays, the date it was earned.
    val lineSp = with(dens) { min(plateRect.height / 4.6f, plateRect.width / 11.5f).toSp() }
    Column(
        modifier
            .offset { IntOffset(plateRect.left.roundToInt(), plateRect.top.roundToInt()) }
            .size(with(dens) { plateRect.width.toDp() }, with(dens) { plateRect.height.toDp() })
            .padding(horizontal = with(dens) { (plateRect.height * 0.14f).toDp() }),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val lines = listOfNotNull(
            e.album.title,
            e.album.artist,
            "${e.tier.label} · ${e.plays} plays",
            if (e.earnedAt > 0) Eggs.dateLabel(e.earnedAt) else null,
        )
        for ((k, t) in lines.withIndex()) {
            Text(
                t,
                color = ENGRAVE,
                fontFamily = if (k == 0) skin.display else skin.body,
                fontSize = lineSp * (if (k == 0) 1.08f else 0.86f),
                lineHeight = lineSp * 1.06f,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A tapped frame comes forward, readable, with "Play album". */
@Composable
private fun HallZoom(state: AppState, e: HallEntry, onClose: () -> Unit) {
    val skin = LocalSkin.current
    val art = rememberAlbumArt(e.album.id, e.album.tracks.firstOrNull())
    val rise = remember(e) { Animatable(0f) }
    LaunchedEffect(e) { rise.animateTo(1f, tween(360, easing = FastOutSlowInEasing)) }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = rise.value }
            .background(Color.Black.copy(alpha = 0.62f))
            .pointerInput(Unit) { detectTapGestures { onClose() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .graphicsLayer {
                    val k = 0.92f + 0.08f * rise.value
                    scaleX = k
                    scaleY = k
                }
                .verticalScroll(rememberScrollState())
                .width(300.dp)
                .pointerInput(Unit) { detectTapGestures { } }
                .background(Color(0xFF0E0C0B), RoundedCornerShape(3.dp))
                .border(2.dp, Brush.linearGradient(listOf(Color(0xFF3A3129), Color(0xFF0B0908), Color(0xFF2A231D))), RoundedCornerShape(3.dp))
                .padding(14.dp)
                .background(MAT)
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                val s = size.height * 0.92f
                val left = (size.width - s * 1.72f) / 2f
                val sleeve = Rect(left, (size.height - s) / 2f, left + s, (size.height + s) / 2f)
                drawHallDisc(e.tier, art, Offset(sleeve.right + s * 0.22f, sleeve.center.y), s * 0.47f)
                drawRect(Color.Black.copy(alpha = 0.3f), sleeve.topLeft + Offset(2f, 4f), sleeve.size)
                if (art != null) {
                    drawImage(
                        art,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(art.width, art.height),
                        dstOffset = IntOffset(sleeve.left.roundToInt(), sleeve.top.roundToInt()),
                        dstSize = IntSize(sleeve.width.roundToInt(), sleeve.height.roundToInt()),
                        filterQuality = FilterQuality.High,
                    )
                } else {
                    drawRect(Color(0xFF2B3040), sleeve.topLeft, sleeve.size)
                }
            }
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(BRASS_HI, BRASS, BRASS_LO)), RoundedCornerShape(3.dp))
                    .border(1.dp, BRASS_LO, RoundedCornerShape(3.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(e.album.title, color = ENGRAVE, fontFamily = skin.display, fontSize = 19.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(e.album.artist, color = ENGRAVE.copy(alpha = 0.85f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text("${e.tier.label.uppercase()}  ·  ${e.plays} PLAYS", color = ENGRAVE, fontFamily = skin.body, fontSize = 10.sp, letterSpacing = 2.sp)
                if (e.earnedAt > 0) Text("Earned ${Eggs.dateLabel(e.earnedAt)}", color = ENGRAVE.copy(alpha = 0.85f), fontFamily = skin.body, fontSize = 11.sp)
            }
            Spacer(Modifier.height(14.dp))
            BrassPlaque("Play album", compact = true) {
                state.play(e.album.tracks, 0, albumContext(e.album))
                onClose()
                HallUi.open = false
            }
        }
    }
}
