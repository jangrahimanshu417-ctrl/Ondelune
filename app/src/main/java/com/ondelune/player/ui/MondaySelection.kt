package com.ondelune.player.ui

import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.blur
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.sync.withLock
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

/** v2.8.0 C1: whatever opened the case (Settings or the crate) stays open underneath, so Back returns to it. */
@Suppress("UNUSED_PARAMETER")
fun openMonday(state: AppState) {
    MondayUi.open = true
}

class MondayPick(val album: Album, val lastPlayed: Long)

object MondaySelection {
    const val COUNT = 7
    private const val MIN_SONGS = 3
    private const val UNHEARD_MS = 182L * 86_400_000L

    /*
     * v2.7.0 The Rediscovery Case (was The Monday Selection): no longer tied to Monday. The case keeps its seven;
     * an album leaves once any of its songs has been played since it was laid in the case, and the next forgotten
     * album takes its very slot. Prefs.mondayIds holds "albumId:placedAt" pairs (older "albumId" entries count as
     * placed at Prefs.mondayWeek). Prefs.mondayOpened holds a hash of the case's albums when it was last opened.
     */
    private class Placed(val id: Long, val at: Long)

    private fun parse(s: String, legacyAt: Long): List<Placed> = s.split(',').mapNotNull { e ->
        val parts = e.trim().split(':')
        val id = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        Placed(id, parts.getOrNull(1)?.toLongOrNull() ?: legacyAt)
    }

    private fun idsKey(s: String): Long {
        val ids = parse(s, 0L).map { it.id }
        return if (ids.isEmpty()) 0L else ids.joinToString(",").hashCode().toLong() or (1L shl 40)
    }

    /** True while the case holds albums that have not been seen yet (the crate shows its crescent). */
    fun isNew(): Boolean = Prefs.mondayIds.isNotBlank() && Prefs.mondayOpened != idsKey(Prefs.mondayIds)

    /** Called when the case is opened: its current albums count as seen. */
    fun markSeen() {
        Prefs.mondayOpened = idsKey(Prefs.mondayIds)
    }

    /** The case's seven: played albums leave and the next forgotten ones take their slots; last-heard dates are read fresh. */
    private val loadLock = kotlinx.coroutines.sync.Mutex()

    suspend fun load(lib: Library): List<MondayPick> = loadLock.withLock { withContext(Dispatchers.Default) {
        // v2.7.0 migration: a week already opened under the old Monday rule counts as seen.
        if (Prefs.mondayIds.isNotBlank() && ':' !in Prefs.mondayIds && Prefs.mondayOpened == Prefs.mondayWeek) markSeen()
        val now = System.currentTimeMillis()
        val last = lastPlayedByAlbum(lib)
        val saved = parse(Prefs.mondayIds, Prefs.mondayWeek)
        // Keep an album while it is still in the library and nothing from it has been played since it was placed.
        val kept: List<Placed?> = saved.map { p -> if (lib.albumById[p.id] != null && (last[p.id] ?: 0L) <= p.at) p else null }
        val keptIds = kept.mapNotNull { it?.id }.toSet()
        val need = COUNT - keptIds.size
        val fresh = if (need > 0) choose(lib, last, keptIds + saved.map { it.id }, now, need).toMutableList() else mutableListOf()
        val out = ArrayList<Placed>()
        // A new album takes the very slot of the one that left; the case only grows to seven.
        for (p in kept) {
            if (p != null) out += p else if (fresh.isNotEmpty()) out += Placed(fresh.removeAt(0).id, now)
        }
        while (out.size < COUNT && fresh.isNotEmpty()) out += Placed(fresh.removeAt(0).id, now)
        val list = out.distinctBy { it.id }.take(COUNT)
        val str = list.joinToString(",") { "${it.id}:${it.at}" }
        if (str != Prefs.mondayIds) Prefs.mondayIds = str
        list.mapNotNull { p -> lib.albumById[p.id]?.let { MondayPick(it, last[p.id] ?: 0L) } }
    } }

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
     * [need] albums of three songs or more not heard in six months (or never), in a random order; albums in [skip]
     * (in the case now, or just left it) wait; if too few qualify, the longest-unheard fill the gap.
     */
    private fun choose(lib: Library, last: Map<Long, Long>, skip: Set<Long>, seed: Long, need: Int): List<Album> {
        val now = System.currentTimeMillis()
        val full = lib.albums.filter { it.tracks.size >= MIN_SONGS && it.id !in skip }
        val rnd = java.util.Random(seed)
        val unheard = full.filter { now - (last[it.id] ?: 0L) >= UNHEARD_MS }.shuffled(rnd)
        val pick = LinkedHashSet<Album>()
        for (a in unheard) if (pick.size < need) pick += a
        if (pick.size < need) {
            for (a in full.sortedBy { last[it.id] ?: 0L }) if (pick.size < need) pick += a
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
    sleeve = 0.50f, // v2.7.0: filed neatly, centred in their slots
    inset = 0.05f,
)

private val MONDAY_UNFOLDED = MondayPlate(
    "monday_unfolded.webp", 0.365f, 0.180f, 0.715f, 0.700f, 0.150f, 0.860f,
    titleY = 0.012f, noteY = 0.845f, buttonsY = 0.905f,
    card = androidx.compose.ui.geometry.Rect(0.60f, 0.56f, 0.84f, 0.70f),
    sleeve = 0.40f,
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
        if (reduce) fade.snapTo(if (open) 1f else 0f) else fade.animateTo(if (open) 1f else 0f, tween(if (open) 520 else 380, easing = FastOutSlowInEasing))
    }
    val shown by remember { derivedStateOf { fade.value > 0.001f } }
    if (!open && !shown) return
    BackHandler(enabled = open) { MondayUi.open = false }
    Box(
        Modifier
            .fillMaxSize()
            // v2.8.0 C1: Settings stays open underneath, so the overlay takes every touch (nothing reaches the rows below).
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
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
        val r = if (lib == null) null else runCatching { MondaySelection.load(lib) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        value = r?.getOrNull() ?: emptyList()
        if (r?.isSuccess == true) MondaySelection.markSeen() // v2.7.0: the albums in the case now count as seen
    }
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
        // v2.7.0: how far a lifted record has risen (0 resting in its slot, 1 in front of you).
        val rise = remember { Animatable(0f) }
        Canvas(Modifier.fillMaxSize().blur((16f * rise.value.coerceIn(0f, 1f)).dp)) {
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
        // Each sleeve stands in a slot (the front one in the front slot), leaning back with its record behind it.
        data class Slot(val left: Float, val bottom: Float, val w: Float)
        val slots = List(n) { i ->
            // Slot positions from the back of the tray (0.03) to the front (0.762); fewer sleeves keep the front slots.
            // v2.7.0: one sleeve every 1.25 grooves (back 0.03 to front 0.95), centred with its record peeking out
            val k = 0.03f + 0.153f * (i + (MondaySelection.COUNT - n))
            val y = plate.backY + (plate.frontY - plate.backY) * k
            val l = plate.backL + (plate.frontL - plate.backL) * k
            val r = plate.backR + (plate.frontR - plate.backR) * k
            val sw = (r - l) * dw
            val sleeveW = sw * plate.sleeve
            Slot(dx + l * dw + (sw - sleeveW * SLEEVE_SPAN) / 2f, dy + y * dh, sleeveW)
        }
        // v2.7.0 The Rediscovery Case: the sleeves rest filed in their slots; a tap lifts one gently out of the case
        // (a calm spring, like a hand lifting it), the case softens behind it, and its record slides half out.
        // Swipe between the seven; tap a song to play it, or use the three plaques.
        val scope = rememberCoroutineScope()
        val draw = remember { Animatable(0f) }
        var openAt by remember { mutableIntStateOf(-1) }
        var flyAt by remember { mutableIntStateOf(-1) }
        var closing by remember { mutableStateOf(false) }
        var page by remember { mutableIntStateOf(-1) } // the record in front (follows swipes)
        val r = rise.value
        val settledOpen = openAt >= 0 && !closing && r >= 0.995f
        val hiddenSlot = when {
            openAt < 0 -> -1
            settledOpen -> page
            else -> flyAt
        }
        val insetTop = WindowInsets.statusBars.getTop(dens).toFloat()
        val navBottom = WindowInsets.navigationBars.getBottom(dens).toFloat()
        // Where a lifted sleeve comes to rest: tall screens above the songs, wide screens on the left half.
        val liftW = if (wide) min(wPx * 0.30f, hPx * 0.52f) else min(wPx * 0.58f, hPx * 0.30f)
        val liftL = if (wide) wPx * 0.27f - liftW * 0.79f else wPx / 2f - liftW * 0.79f
        val liftT = if (wide) (hPx - liftW) / 2f - with(dens) { 10.dp.toPx() } else insetTop + with(dens) { 58.dp.toPx() }

        fun openRecord(i: Int) {
            if (openAt >= 0 || i !in 0 until n) return
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            page = i
            scope.launch {
                draw.snapTo(0f)
                flyAt = i
                openAt = i
                if (reduce) rise.snapTo(1f) else rise.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 115f))
            }
        }
        fun closeRecord() {
            if (openAt < 0 || closing) return
            closing = true
            scope.launch {
                flyAt = page
                // Only a drawn-out record slides back in first; mid-rise the sleeve turns back at once.
                if (draw.value > 0.001f && !reduce) draw.animateTo(0f, tween(300, easing = FastOutSlowInEasing)) else draw.snapTo(0f)
                if (reduce) rise.snapTo(0f) else rise.animateTo(0f, spring(dampingRatio = 1f, stiffness = 150f))
                openAt = -1
                flyAt = -1
                closing = false
            }
        }
        BackHandler(enabled = openAt >= 0) { closeRecord() }

        // The case, its sleeves, title and line: softened (blur from Android 12) and veiled while a record is out.
        Box(Modifier.fillMaxSize().blur((16f * r.coerceIn(0f, 1f)).dp)) {
            for (i in 0 until n) {
                if (i == hiddenSlot) continue
                key(list[i].album.id) { // each sleeve keeps its own cover when one is lifted out
                    val s = slots[i]
                    MondaySleeve(list[i].album, s.left, s.bottom - s.w, s.w, LEAN_DEG, 0f)
                }
            }
            val titleTop = max(dy + plate.titleY * dh, insetTop + with(dens) { 6.dp.toPx() })
            Column(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, titleTop.roundToInt()) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("The Rediscovery Case", color = GOLD, fontFamily = skin.display, fontSize = if (short) 22.sp else if (wide) 34.sp else 31.sp, letterSpacing = 0.6.sp)
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .width(if (wide) 340.dp else 250.dp)
                        .height(1.dp)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xCCC9A257), Color.Transparent))),
                )
            }
            val noteTop = min(dy + plate.noteY * dh, hPx - navBottom - with(dens) { 64.dp.toPx() })
            Column(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, noteTop.roundToInt()) }
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (n >= MondaySelection.COUNT) "Seven from your collection, waiting to be heard again" else if (n > 0) "From your collection, waiting to be heard again" else if (picks == null) "" else "Your case fills when your library has albums of three songs or more",
                    color = Color(0xFFD9C08A), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, textAlign = TextAlign.Center,
                )
                if (n > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text("Tap a record", color = CREAM.copy(alpha = 0.55f), fontFamily = skin.body, fontSize = 12.sp, letterSpacing = 1.2.sp)
                }
            }
        }
        // Taps on the resting case: the front-most sleeve whose visible band holds the touch.
        if (openAt < 0) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(slots) {
                        detectTapGestures { o ->
                            for (i in n - 1 downTo 0) {
                                val s = slots[i]
                                val top = s.bottom - s.w * LEAN_H
                                if (o.x >= s.left && o.x <= s.left + s.w * SLEEVE_SPAN && o.y >= top && o.y <= s.bottom) {
                                    openRecord(i)
                                    break
                                }
                            }
                        }
                    },
            )
        }
        if (openAt >= 0) {
            // The veil: a tap on it puts the record back.
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = rise.value.coerceIn(0f, 1f) }
                    .background(Color(0xFF05070C).copy(alpha = 0.62f))
                    .pointerInput(Unit) { detectTapGestures { closeRecord() } },
            )
            if (settledOpen) {
                key(openAt) {
                    val pager = rememberPagerState(initialPage = openAt.coerceIn(0, max(0, n - 1))) { n.coerceAtLeast(1) }
                    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { page = it } }
                    // Once a sleeve has settled (and again after every swipe), its record slides calmly half out.
                    LaunchedEffect(pager.settledPage) {
                        draw.snapTo(0f)
                        if (reduce) draw.snapTo(1f) else draw.animateTo(1f, tween(720, easing = FastOutSlowInEasing))
                    }
                    HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { pg ->
                        val pk = list.getOrNull(pg)
                        if (pk != null) {
                            // A tap beside the record puts it back in the case.
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .pointerInput(liftL, liftT, liftW) {
                                        detectTapGestures { o ->
                                            val onRecord = o.x >= liftL && o.x <= liftL + liftW * 1.6f && o.y >= liftT && o.y <= liftT + liftW
                                            if (!onRecord) closeRecord()
                                        }
                                    },
                            ) {
                                MondaySleeve(pk.album, liftL, liftT, liftW, 0f, if (pg == pager.settledPage) draw.value else 0f)
                            }
                        }
                    }
                }
            } else {
                val s = slots.getOrNull(flyAt)
                val pk = list.getOrNull(flyAt)
                if (s != null && pk != null) {
                    // The flight: slot to front, the lean easing out as it rises (the spring may settle a hair past 1).
                    val p = r
                    MondaySleeve(
                        pk.album,
                        s.left + (liftL - s.left) * p,
                        (s.bottom - s.w) + (liftT - (s.bottom - s.w)) * p,
                        s.w + (liftW - s.w) * p,
                        LEAN_DEG * (1f - p),
                        draw.value,
                    )
                }
            }
            val shownAt = if (settledOpen) page else flyAt
            val shown = list.getOrNull(shownAt)
            if (shown != null) {
                RediscoveryInfo(
                    state, shown, list, shownAt, n, wide,
                    top = if (wide) insetTop + with(dens) { 24.dp.toPx() } else liftT + liftW + with(dens) { 14.dp.toPx() },
                    left = if (wide) wPx * 0.52f else 0f,
                    bottomPad = navBottom,
                    alpha = ((r - 0.55f) / 0.45f).coerceIn(0f, 1f),
                )
            }
        }
        Box(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp)) {
            GlyphIcon(Glyph.BACK, GOLD, 18.dp) { if (openAt >= 0) closeRecord() else MondayUi.open = false }
        }
    }
}

private const val SLEEVE_SPAN = 1.16f // a resting sleeve and the edge of its record
private const val LEAN_DEG = 56f // how far a resting sleeve leans back in its slot
private const val LEAN_H = 0.55f // its visible height, as a share of its width
private val GOLD = Color(0xFFE2C68A)
private val CREAM = Color(0xFFF2E9D6)

/** Under (or beside) a lifted record: the dots, the album, its songs and the three plaques. */
@Composable
private fun RediscoveryInfo(
    state: AppState,
    pick: MondayPick,
    list: List<MondayPick>,
    index: Int,
    n: Int,
    wide: Boolean,
    top: Float,
    left: Float,
    bottomPad: Float,
    alpha: Float,
) {
    val skin = LocalSkin.current
    val dens = LocalDensity.current
    val a = pick.album
    fun done() {
        MondayUi.open = false
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(start = with(dens) { left.toDp() })
            .padding(top = with(dens) { top.toDp() }, bottom = with(dens) { bottomPad.toDp() } + 14.dp)
            .padding(horizontal = 26.dp)
            .graphicsLayer { this.alpha = alpha },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until n) {
                Box(Modifier.size(if (i == index) 7.dp else 5.dp).background(if (i == index) GOLD else GOLD.copy(alpha = 0.45f), androidx.compose.foundation.shape.CircleShape))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(a.title, color = GOLD, fontFamily = skin.display, fontSize = if (wide) 30.sp else 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(
            a.artist + "  ·  " + MondaySelection.lastHeardLabel(pick.lastPlayed),
            color = CREAM.copy(alpha = 0.8f), fontFamily = skin.body, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(GOLD.copy(alpha = 0.35f)))
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(a.tracks, key = { _, t -> t.id }) { i, t ->
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .tap {
                                state.play(a.tracks, i, albumContext(a))
                                done()
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}", color = GOLD.copy(alpha = 0.8f), fontFamily = skin.body, fontSize = 13.sp, modifier = Modifier.width(30.dp))
                        Text(t.title, color = CREAM, fontFamily = skin.display, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        GlyphIcon(Glyph.PLAY, GOLD, 14.dp)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(GOLD.copy(alpha = 0.16f)))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BrassPlaque("Play this album", Modifier.fillMaxWidth()) {
            state.play(a.tracks, 0, albumContext(a))
            done()
        }
        Spacer(Modifier.height(8.dp))
        BrassPlaque("Shuffle this album", Modifier.fillMaxWidth()) {
            state.play(a.tracks.shuffled(), 0, albumContext(a))
            done()
        }
        Spacer(Modifier.height(8.dp))
        BrassPlaque("Rediscover all songs again", Modifier.fillMaxWidth()) {
            val all = list.flatMap { it.album.tracks }.shuffled()
            if (all.isNotEmpty()) {
                state.play(all, 0, null)
                done()
            }
        }
    }
}

/**
 * One sleeve with its record behind it: [left]/[top] in px, [w] its width. It leans back [leanDeg] about its bottom
 * edge (0 = facing you); [drawOut] slides the record from peeking at the right edge to half out of the sleeve.
 */
@Composable
private fun MondaySleeve(album: Album, left: Float, top: Float, w: Float, leanDeg: Float, drawOut: Float) {
    val dens = LocalDensity.current
    val art = rememberAlbumArt(album.id, album.tracks.firstOrNull())
    val boxW = w * 1.62f
    Box(
        Modifier
            .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
            .size(with(dens) { boxW.toDp() }, with(dens) { w.toDp() })
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.36f, 1f)
                rotationX = leanDeg
                cameraDistance = 9f * density
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // The record behind, peeking out at the right; drawn out, it shows half its face.
            val rr = w * 0.48f
            val rc = Offset(w * (0.68f + 0.42f * drawOut.coerceIn(0f, 1.2f)), w * 0.5f)
            drawCircle(Color.Black.copy(alpha = 0.30f), rr, rc + Offset(2f, 4f))
            drawCircle(Color(0xFF0B0B0C), rr, rc)
            var k = 0.45f
            while (k < 0.97f) {
                drawCircle(Color(0xFF2A2A2E), rr * k, rc, style = Stroke(max(0.6f, rr * 0.006f)))
                k += 0.05f
            }
            drawCircle(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent), rc - Offset(rr, rr), rc + Offset(rr, rr)), rr, rc)
            drawCircle(Color(0xFFC9A257), rr * 0.30f, rc)
            drawCircle(Color(0xFF07090F), rr * 0.025f, rc)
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

/** The crate's small gold crescent: shown while the Rediscovery Case holds albums not seen yet (v2.7.0: no Monday). */
@Composable
fun MondayCrescent(state: AppState) {
    val view = LocalView.current
    val open = MondayUi.open
    val lib = state.library
    // v2.7.0: the case refills as you play, so the crate checks it (and refills it) each time it shows.
    val fresh by produceState(MondaySelection.isNew(), open, lib) {
        if (lib != null && !open) runCatching { MondaySelection.load(lib) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        value = !open && MondaySelection.isNew()
    }
    // v2.8.0 C3: always in the crate (a quiet door to the case); bright with a glow only when new albums wait.
    if (state.library?.isEmpty != false) return
    Box(
        Modifier
            .size(40.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (fresh) "The Rediscovery Case, new albums waiting" else "The Rediscovery Case"
                role = Role.Button
                onClick(label = "Open") {
                    openMonday(state)
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    openMonday(state) // v2.8.0 C1: the crate stays open underneath
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp).graphicsLayer { alpha = if (fresh) 1f else 0.42f }) {
            val r = size.minDimension / 2f
            val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center.x - r, center.y - r, center.x + r, center.y + r)) }
            val bite = Path().apply {
                val bc = center + Offset(r * 0.42f, -r * 0.22f)
                val br = r * 0.86f
                addOval(androidx.compose.ui.geometry.Rect(bc.x - br, bc.y - br, bc.x + br, bc.y + br))
            }
            val moon = Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, disc, bite)
            if (fresh) drawCircle(Brush.radialGradient(listOf(Color(0x55E2C68A), Color.Transparent), center, r * 1.9f), r * 1.9f, center)
            drawPath(moon, Brush.linearGradient(listOf(Color(0xFFF3DDA0), Color(0xFFC9A257), Color(0xFF8A6A2E)), Offset.Zero, Offset(size.width, size.height)))
        }
    }
}
