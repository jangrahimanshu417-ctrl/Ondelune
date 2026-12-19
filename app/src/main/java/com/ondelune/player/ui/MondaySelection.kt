package com.ondelune.player.ui

import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.ondelune.player.history.ListenHistory
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v2.2.0 The Monday Selection (approved concept E: a midnight-navy lacquered presentation case with a gold crescent
 * crest on dark marble). Every Monday at 06:00 seven albums you own (three songs or more) that you have not heard
 * in six months, or ever, are laid in the case's velvet slots. The case is a photographed plate
 * (assets/monday_cover.webp, monday_unfolded.webp); the app stands the real sleeves in its slots, each tilted back
 * with its record behind it, and writes the deckled card.
 */

object MondayUi {
    var open by mutableStateOf(false)
}

fun openMonday(state: AppState) {
    state.ui.rearOpen = false
    MondayUi.open = true
}

class MondayPick(val album: Album, val lastPlayed: Long)

object MondaySelection {
    const val COUNT = 7
    private const val MIN_SONGS = 3
    private const val UNHEARD_MS = 182L * 86_400_000L

    /** This week's Monday at 06:00 (before that on a Monday, last week's). */
    fun weekStart(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, 6)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        val back = (c.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
        c.add(Calendar.DAY_OF_YEAR, -back)
        if (c.timeInMillis > now) c.add(Calendar.DAY_OF_YEAR, -7)
        return c.timeInMillis
    }

    /** True while this week's selection has not been opened (the crate shows its crescent). */
    fun isNew(): Boolean = Prefs.mondayOpened != weekStart()

    /** This week's seven, chosen once and kept all week; the last-heard dates are read fresh. */
    suspend fun load(lib: Library): List<MondayPick> = withContext(Dispatchers.Default) {
        val week = weekStart()
        val last = lastPlayedByAlbum(lib)
        val saved = if (Prefs.mondayWeek == week) ids(Prefs.mondayIds).mapNotNull { lib.albumById[it] } else emptyList()
        val albums = if (saved.size == COUNT) {
            saved
        } else {
            // v2.2.0 audit: an album gone mid-week only opens its own place; the others stay.
            val chosen = if (Prefs.mondayWeek == week) (saved + choose(lib, last, week)).distinct().take(COUNT) else choose(lib, last, week)
            if (Prefs.mondayWeek != week) Prefs.mondayPrev = Prefs.mondayIds
            Prefs.mondayWeek = week
            Prefs.mondayIds = chosen.joinToString(",") { it.id.toString() }
            chosen
        }
        albums.map { MondayPick(it, last[it.id] ?: 0L) }
    }

    private fun ids(s: String): List<Long> = s.split(',').mapNotNull { it.trim().toLongOrNull() }

    private suspend fun lastPlayedByAlbum(lib: Library): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        // The song statistics kept since v0.2 count too, so an older library is judged by its real history.
        for ((id, st) in Store.allStats()) {
            if (st.lastPlayed <= 0L) continue
            val t = lib.byId[id] ?: continue
            out[t.albumId] = max(out[t.albumId] ?: 0L, st.lastPlayed)
        }
        for ((k, at) in runCatching { ListenHistory.albumLastPlayed() }.getOrDefault(emptyMap())) {
            val id = k.toLongOrNull() ?: continue
            out[id] = max(out[id] ?: 0L, at)
        }
        return out
    }

    /**
     * Albums of three songs or more not heard in six months (or never), shuffled by the week so the order is
     * stable all week; the last two weeks' albums wait; if too few qualify, the longest-unheard fill the case.
     */
    private fun choose(lib: Library, last: Map<Long, Long>, week: Long): List<Album> {
        val now = System.currentTimeMillis()
        val prev = ids(Prefs.mondayPrev).toSet() + ids(Prefs.mondayIds).toSet()
        val full = lib.albums.filter { it.tracks.size >= MIN_SONGS }
        val rnd = java.util.Random(week)
        val unheard = full.filter { now - (last[it.id] ?: 0L) >= UNHEARD_MS }.shuffled(rnd)
        val fresh = unheard.filter { it.id !in prev }
        val pick = LinkedHashSet<Album>()
        for (a in fresh) if (pick.size < COUNT) pick += a
        for (a in unheard) if (pick.size < COUNT) pick += a
        if (pick.size < COUNT) {
            for (a in full.sortedBy { last[it.id] ?: 0L }) if (pick.size < COUNT) pick += a
        }
        return pick.toList()
    }

    fun lastHeardLabel(at: Long): String {
        if (at <= 0L) return "Never played"
        val month = runCatching { SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(at)) }.getOrDefault("")
        return "Last heard $month"
    }
}

/** The case's velvet tray as fractions of its plate: the back and front slot lines and their ends. */
private class MondayPlate(
    val asset: String,
    val backY: Float,
    val backL: Float,
    val backR: Float,
    val frontY: Float,
    val frontL: Float,
    val frontR: Float,
    val titleY: Float,
    val noteY: Float,
    val buttonsY: Float,
    val card: androidx.compose.ui.geometry.Rect,
    /** The sleeve's share of its slot's width, and how far in from the slot's left end it stands. */
    val sleeve: Float,
    val inset: Float,
)

private val MONDAY_COVER = MondayPlate(
    "monday_cover.webp", 0.445f, 0.095f, 0.700f, 0.675f, 0.075f, 0.955f,
    titleY = 0.085f, noteY = 0.80f, buttonsY = 0.865f,
    card = androidx.compose.ui.geometry.Rect(0.56f, 0.585f, 0.95f, 0.69f),
    sleeve = 0.42f,
    inset = 0.05f,
)

private val MONDAY_UNFOLDED = MondayPlate(
    "monday_unfolded.webp", 0.365f, 0.180f, 0.715f, 0.700f, 0.150f, 0.860f,
    titleY = 0.012f, noteY = 0.845f, buttonsY = 0.905f,
    card = androidx.compose.ui.geometry.Rect(0.60f, 0.56f, 0.84f, 0.70f),
    sleeve = 0.33f,
    inset = 0.08f,
)

private val CARD_PAPER = Color(0xFFF2E9D6)
private val CARD_INK = Color(0xFF2A2218)
private val SEAL = Color(0xFFB08A3A)

@Composable
fun MondayOverlay(state: AppState) {
    val open = MondayUi.open
    val reduce = rememberReduceMotion()
    val fade = remember { Animatable(0f) }
    LaunchedEffect(open) {
        if (open) Prefs.mondayOpened = MondaySelection.weekStart()
        if (reduce) fade.snapTo(if (open) 1f else 0f) else fade.animateTo(if (open) 1f else 0f, tween(if (open) 520 else 380, easing = FastOutSlowInEasing))
    }
    val shown by remember { derivedStateOf { fade.value > 0.001f } }
    if (!open && !shown) return
    BackHandler(enabled = open) { MondayUi.open = false }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(Color(0xFF07090F)),
    ) {
        MondayCase(state, reduce)
    }
}

@Composable
private fun MondayCase(state: AppState, reduce: Boolean) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val view = LocalView.current
    val lib = state.library
    val picks by produceState<List<MondayPick>?>(null, lib) {
        value = if (lib == null) emptyList() else runCatching { MondaySelection.load(lib) }.getOrDefault(emptyList())
    }
    var chosen by remember { mutableIntStateOf(-1) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val wide = wPx > hPx * 0.8f
        val plate = if (wide) MONDAY_UNFOLDED else MONDAY_COVER
        val pic by produceState<ImageBitmap?>(null, plate.asset) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.assets.open(plate.asset).use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
            }
        }
        val p = pic
        val pw = (p?.width ?: if (wide) 1229 else 688).toFloat()
        val ph = (p?.height ?: if (wide) 1024 else 1536).toFloat()
        // v2.2.0 audit: fill only when the screen is near the plate's shape; otherwise show the whole case.
        val fill = abs((wPx / hPx) / (pw / ph) - 1f) < 0.15f
        val sc = if (fill) max(wPx / pw, hPx / ph) else min(wPx / pw, hPx / ph)
        val short = hPx < with(dens) { 520.dp.toPx() }
        val dw = pw * sc
        val dh = ph * sc
        val dx = (wPx - dw) / 2f
        val dy = (hPx - dh) / 2f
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
        val list = picks ?: emptyList()
        val n = list.size
        val front = n - 1
        val sel = if (chosen in 0 until n) chosen else front
        val selNow by rememberUpdatedState(sel)
        // Each sleeve stands in a slot (the front one in the front slot), leaning back with its record behind it.
        data class Slot(val left: Float, val bottom: Float, val w: Float)
        val slots = List(n) { i ->
            // Slot positions from the back of the tray (0.03) to the front (0.762); fewer sleeves keep the front slots.
            val k = 0.03f + 0.122f * (i + (MondaySelection.COUNT - n))
            val y = plate.backY + (plate.frontY - plate.backY) * k
            val l = plate.backL + (plate.frontL - plate.backL) * k
            val r = plate.backR + (plate.frontR - plate.backR) * k
            val sw = (r - l) * dw
            Slot(dx + l * dw + sw * plate.inset, dy + y * dh, sw * plate.sleeve)
        }
        for (i in 0 until n) {
            val s = slots[i]
            val pk = list[i]
            val lifted by animateFloatAsState(if (i == sel) 1f else 0f, tween(if (reduce) 1 else 420, easing = FastOutSlowInEasing), label = "lift$i")
            MondaySleeve(pk.album, s.left, s.bottom, s.w, lifted)
        }
        // Taps: the front-most sleeve whose visible band holds the touch.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(slots) {
                    detectTapGestures { o ->
                        for (i in n - 1 downTo 0) {
                            val s = slots[i]
                            // The chosen sleeve stands raised (0.30 w), so its band moves up with it.
                            val rise = if (i == selNow) s.w * 0.30f else 0f
                            val top = s.bottom - s.w * 0.77f - rise
                            if (o.x >= s.left && o.x <= s.left + s.w * 1.35f && o.y >= top && o.y <= s.bottom - rise) {
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                chosen = i
                                break
                            }
                        }
                    }
                },
        )
        // The deckled card with its wax seal: this week's line, or the chosen album and when it was last heard.
        val c = plate.card
        val cardL = dx + c.left * dw
        val cardT = dy + c.top * dh
        val cardW = (c.right - c.left) * dw
        val cardH = (c.bottom - c.top) * dh
        val pick = list.getOrNull(sel)
        Box(
            Modifier
                .offset { IntOffset(cardL.roundToInt(), cardT.roundToInt()) }
                .size(with(dens) { cardW.toDp() }, with(dens) { cardH.toDp() })
                .graphicsLayer {
                    rotationZ = -4f
                    shadowElevation = 10.dp.toPx()
                }
                .background(CARD_PAPER),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                // A deckled edge: small bites along the bottom and right, and a gold wax seal at the lower right.
                val bite = size.minDimension * 0.025f
                var x = 0f
                while (x < size.width) {
                    drawCircle(Color(0xFF07090F).copy(alpha = 0.10f), bite, Offset(x, size.height))
                    x += bite * 2.6f
                }
                val sr = size.minDimension * 0.15f
                val sc0 = Offset(size.width - sr * 1.3f, size.height - sr * 1.2f)
                drawCircle(Color.Black.copy(alpha = 0.25f), sr, sc0 + Offset(1.5f, 2.5f))
                drawCircle(Brush.radialGradient(listOf(Color(0xFFE6C77E), SEAL, Color(0xFF7A5A1E)), sc0 - Offset(sr * 0.3f, sr * 0.3f), sr * 1.4f), sr, sc0)
                drawCircle(Color(0xFF7A5A1E), sr * 0.72f, sc0, style = Stroke(max(1f, sr * 0.06f)))
                val m = Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(sc0.x - sr * 0.42f, sc0.y - sr * 0.42f, sc0.x + sr * 0.42f, sc0.y + sr * 0.42f))
                }
                drawPath(m, Color(0xFF7A5A1E))
                drawCircle(SEAL, sr * 0.38f, sc0 + Offset(sr * 0.16f, -sr * 0.10f))
            }
            val big = with(dens) { (cardH * 0.17f).toSp() }
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = with(dens) { (cardH * 0.12f).toDp() }, vertical = with(dens) { (cardH * 0.10f).toDp() }),
                verticalArrangement = Arrangement.Center,
            ) {
                if (pick == null) {
                    Text(
                        if (picks == null) "" else "Your case fills when your library has albums of three songs or more",
                        color = CARD_INK, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = big * 0.8f, lineHeight = big,
                    )
                } else {
                    Text(pick.album.title, color = CARD_INK, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = big, lineHeight = big * 1.1f, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(pick.album.artist, color = CARD_INK.copy(alpha = 0.78f), fontFamily = skin.body, fontSize = big * 0.62f, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(with(dens) { (cardH * 0.04f).toDp() }))
                    Text(MondaySelection.lastHeardLabel(pick.lastPlayed), color = CARD_INK.copy(alpha = 0.78f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = big * 0.66f, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: end cleanly, like the lines above
                }
            }
        }
        // Title, the week's line and the two brass plaques.
        val insetTop = WindowInsets.statusBars.getTop(dens).toFloat()
        val titleTop = max(dy + plate.titleY * dh, insetTop + with(dens) { 6.dp.toPx() })
        Column(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, titleTop.roundToInt()) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("The Monday Selection", color = Color(0xFFE2C68A), fontFamily = skin.display, fontSize = if (short) 22.sp else if (wide) 34.sp else 31.sp, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .width(if (wide) 340.dp else 250.dp)
                    .height(1.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xCCC9A257), Color.Transparent))),
            )
        }
        // The line and the plaques follow the plate, but never fall below the screen (landscape phones, tablets).
        val navBottom = WindowInsets.navigationBars.getBottom(dens).toFloat()
        val plaqueH = with(dens) { 48.dp.toPx() }
        val buttonsTop = min(dy + plate.buttonsY * dh, hPx - navBottom - plaqueH - with(dens) { 12.dp.toPx() })
        val noteTop = min(dy + plate.noteY * dh, buttonsTop - with(dens) { 28.dp.toPx() })
        Text(
            if (n >= MondaySelection.COUNT) "Seven from your collection, waiting to be heard again" else if (n > 0) "From your collection, waiting to be heard again" else "",
            color = Color(0xFFD9C08A),
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, noteTop.roundToInt()) }
                .padding(horizontal = 24.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, buttonsTop.roundToInt()) },
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        ) {
            BrassPlaque("Play this one", enabled = pick != null, compact = !wide) {
                val a = pick?.album ?: return@BrassPlaque
                state.play(a.tracks, 0, albumContext(a))
                MondayUi.open = false
            }
            BrassPlaque("Play the selection", enabled = n > 0, compact = !wide) {
                val all = list.flatMap { it.album.tracks }
                if (all.isNotEmpty()) {
                    state.play(all, 0, null)
                    MondayUi.open = false
                }
            }
        }
        Box(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp)) {
            GlyphIcon(Glyph.BACK, Color(0xFFE2C68A), 18.dp) { MondayUi.open = false }
        }
    }
}

/**
 * One sleeve standing in its slot: [left] and [bottom] in px, [w] its width; it leans back 40 degrees (a lifted one
 * rises by 0.3 of its height and straightens to 32) with its record half drawn out behind it to the right.
 */
@Composable
private fun MondaySleeve(album: Album, left: Float, bottom: Float, w: Float, lifted: Float) {
    val dens = LocalDensity.current
    val art = rememberAlbumArt(album.id, album.tracks.firstOrNull())
    val boxW = w * 1.42f
    Box(
        Modifier
            .offset { IntOffset(left.roundToInt(), (bottom - w).roundToInt()) }
            .size(with(dens) { boxW.toDp() }, with(dens) { w.toDp() })
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.35f, 1f)
                rotationX = 40f - 8f * lifted
                translationY = -w * 0.30f * lifted
                cameraDistance = 9f * density
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // The record behind, drawn out to the right.
            val rr = w * 0.48f
            val rc = Offset(w * 0.5f + w * 0.40f, w * 0.5f)
            drawCircle(Color(0xFF0B0B0C), rr, rc)
            var k = 0.45f
            while (k < 0.97f) {
                drawCircle(Color(0xFF2A2A2E), rr * k, rc, style = Stroke(max(0.6f, rr * 0.006f)))
                k += 0.05f
            }
            drawCircle(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent), rc - Offset(rr, rr), rc + Offset(rr, rr)), rr, rc)
            drawCircle(Color(0xFFC9A257), rr * 0.30f, rc)
            // The sleeve.
            drawRect(Color.Black.copy(alpha = 0.35f), Offset(2f, 3f), Size(w, w))
            if (art != null) {
                drawImage(
                    art,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(art.width, art.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(w.roundToInt(), w.roundToInt()),
                    filterQuality = FilterQuality.High,
                )
            } else {
                drawRect(Color(0xFF2B3040), Offset.Zero, Size(w, w))
            }
            // A soft light from above across the top edge.
            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.12f), Color.Transparent), 0f, w * 0.3f), Offset.Zero, Size(w, w * 0.3f))
        }
    }
}

/** The crate's small gold crescent: shown from Monday 06:00 until this week's selection is opened. */
@Composable
fun MondayCrescent(state: AppState) {
    val view = LocalView.current
    val open = MondayUi.open
    // v2.2.0 final2: Monday 06:00 passing while the browse screen is open now lights the crescent (was read once)
    val fresh by produceState(MondaySelection.isNew(), open) {
        value = MondaySelection.isNew()
        while (!value) {
            val next = MondaySelection.weekStart() + 7L * 86_400_000L
            kotlinx.coroutines.delay((next - System.currentTimeMillis()).coerceIn(1_000L, 60_000L))
            value = MondaySelection.isNew()
        }
    }
    if (!fresh || state.library?.isEmpty != false) return
    Box(
        Modifier
            .size(40.dp)
            .pointerInput(Unit) {
                detectTapGestures {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    state.ui.crateOpen = false
                    openMonday(state)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) {
            val r = size.minDimension / 2f
            val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center.x - r, center.y - r, center.x + r, center.y + r)) }
            val bite = Path().apply {
                val bc = center + Offset(r * 0.42f, -r * 0.22f)
                val br = r * 0.86f
                addOval(androidx.compose.ui.geometry.Rect(bc.x - br, bc.y - br, bc.x + br, bc.y + br))
            }
            val moon = Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, disc, bite)
            drawCircle(Brush.radialGradient(listOf(Color(0x55E2C68A), Color.Transparent), center, r * 1.9f), r * 1.9f, center)
            drawPath(moon, Brush.linearGradient(listOf(Color(0xFFF3DDA0), Color(0xFFC9A257), Color(0xFF8A6A2E)), Offset.Zero, Offset(size.width, size.height)))
        }
    }
}
