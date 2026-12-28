package com.ondelune.player.ui

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import kotlin.math.abs
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.normalize
import com.ondelune.player.skin.BrowseSpec
import com.ondelune.player.skin.CrateGeo
import com.ondelune.player.store.Playlist
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.8 · B — the Record crate. Sleeves stand in the room's empty crate plate (crate_phone.webp,
 * crate_unfolded.webp, measured by skin.json "browse.crate"), or in a dark-wood crate drawn in code. The back
 * sleeves stand higher and smaller with their top edges showing; every sleeve is cut at the front panel's
 * straight top edge (frontY). Drag down (or fling) to flip: the front sleeve tilts forward over the panel and
 * falls away; tap it for the sleeve pull. Lists (artists, genres, folders, songs, smart lists) open the
 * engraved directory card in front of the dimmed crate; an artist, a genre or a folder fills the crate.
 */

/** The falling sleeve's lean: -1 tips its top towards you. If it leans away on a device, make this 1f. */
private const val FLIP_SIGN = -1f

/** Sleeves visible behind the front one. */
private const val CRATE_DEPTH = 10

/** v0.9 A: how far the settled front sleeve leans towards you (degrees about its bottom edge). */
private const val FRONT_TIP = 13f

/* v0.9.5 T3: the approved, slower flip. One step of pos is a 770 ms clock: the front sleeve tips away over the
 * first 750 ms, the sleeves behind start 120 ms in and rise over 650 ms; the new front then leans 0° → 8°. */
private const val FRONT_LEAN = 8f
private const val FALL_MS = 750f
private const val RISE_DELAY_MS = 120f
private const val RISE_MS = 650f
private const val FLIP_CLOCK_MS = 770f
private const val FALL_SCALE_PEAK = 0.025f
private const val LABEL_OUT_MS = 220
private const val LABEL_IN_MS = 420
private const val LABEL_IN_DELAY_MS = 80L
private const val LEAN_STIFFNESS = 90f
/** The riffle decelerates 1.35× more slowly than v0.9 (spring period ∝ 1/√stiffness; fling reach × 1.35). */
private const val RIFFLE_SLOW = 1.35f
private const val RIFFLE_STIFFNESS = 110f / (RIFFLE_SLOW * RIFFLE_SLOW)
/** Flings faster than this (sleeves/s) or jumps further than [QUEUE_MAX] riffle on the spring; others flip one by one. */
private const val RIFFLE_V = 3f
private const val QUEUE_MAX = 3f
/** v0.9.8: a swipe moves at most ONE sleeve; the finger moves the sleeves at this fraction (a heavier feel). */
private const val DRAG_WEIGHT = 0.62f
/** v0.9.8: how far (in sleeves) a slow drag must travel, or how fast (sleeves/s) a flick must be, to turn one sleeve. */
private const val TURN_DIST = 0.22f
private const val TURN_V = 1.2f
private val FALL_EASE = CubicBezierEasing(0.45f, 0f, 0.2f, 1f)
private val RISE_EASE = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** The falling sleeve's tip progress (0..1) for its depth d < 0 on the flip clock. */
private fun fallT(d: Float): Float {
    if (d >= 0f) return 0f
    val ms = (-d).coerceAtMost(1f) * FLIP_CLOCK_MS
    return FALL_EASE.transform((ms / FALL_MS).coerceIn(0f, 1f))
}

/** The shown depth of a standing sleeve (d >= 0): each step waits 120 ms, then rises over 650 ms (ease-out). */
private fun riseD(d: Float): Float {
    if (d <= 0f) return d
    val m = ceil(d)
    val f = m - d
    val p = RISE_EASE.transform(((f * FLIP_CLOCK_MS - RISE_DELAY_MS) / RISE_MS).coerceIn(0f, 1f))
    return m - p
}

/** v0.9 A: where the name is printed below the crate when the plate gives no "labelY" (fraction of the plate's height). */
private const val LABEL_Y_PHONE = 0.78f
private const val LABEL_Y_UNFOLDED = 0.80f

private sealed class CrateItem(val key: String, val title: String) {
    class Record(val album: Album) : CrateItem("a:" + album.id, album.title)
    class Mix(val playlist: Playlist) : CrateItem("p:" + playlist.id, playlist.name)
}

/** Where the sleeves stand, in screen pixels: depth d = 0 is the front sleeve, larger d stand further back. */
private class CrateLayout(
    val cx: Float,
    val w0: Float,
    val frontY: Float,
    val bottom0: Float,
    val rise: Float,
    val shrink: Float,
) {
    fun width(d: Float): Float = w0 * (1f - shrink * d)
    fun bottom(d: Float): Float = bottom0 - rise * d
    fun top(d: Float): Float = bottom(d) - width(d)
}

/** A small, steady wobble per sleeve so the stack looks hand-filed rather than machined. */
private fun wobble(i: Int): Float = (Math.floorMod(i * 73 + 41, 17)) / 16f - 0.5f

private fun isListTab(tab: CrateTab): Boolean =
    tab == CrateTab.ARTISTS || tab == CrateTab.GENRES || tab == CrateTab.FOLDERS || tab == CrateTab.SONGS || tab == CrateTab.SMART

@Composable
internal fun RecordCrate(state: AppState, look: SettingsLook) {
    val ui = state.ui
    val skin = LocalSkin.current
    val spec = skin.spec
    val lib = state.library
    val storeVersion by Store.version.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val wide = maxWidth >= 600.dp && maxWidth.value > maxHeight.value * 0.75f
        val geo: CrateGeo? = if (wide) spec.browse.crateUnfolded else spec.browse.cratePhone
        val plate = rememberSkinImage(spec.id, if (geo != null) (if (wide) BrowseSpec.CRATE_UNFOLDED else BrowseSpec.CRATE_PHONE) else null, wPx.toInt(), hPx.toInt())
        val ink = spec.browse.ink ?: look.goldBright
        val headerPx = WindowInsets.statusBars.getTop(dens).toFloat() + with(dens) { 150.dp.toPx() }

        // The crate's inner walls, back and front edge on screen: from the plate's measurements, else the code crate.
        val img = plate
        val fit: CoverFit? = if (img != null && geo != null) CoverFit.of(wPx, hPx, img.width.toFloat(), img.height.toFloat(), 0.5f, 0.62f) else null
        val innerL: Float
        val innerR: Float
        val backY: Float
        val frontY: Float
        val labelRaw: Float
        if (fit != null && geo != null) {
            innerL = fit.ox + geo.innerL * fit.dw
            innerR = fit.ox + geo.innerR * fit.dw
            backY = fit.oy + geo.backY * fit.dh
            frontY = fit.oy + geo.frontY * fit.dh
            val ly = if (geo.labelY.isNaN()) (if (wide) LABEL_Y_UNFOLDED else LABEL_Y_PHONE) else geo.labelY
            labelRaw = fit.oy + ly * fit.dh
        } else {
            // v0.9 A: the hero crate drawn in code: wide and higher, its front panel ending well above the name.
            val span = if (wide) min(wPx * 0.56f, hPx * 0.7f) else wPx * 0.8f
            innerL = (wPx - span) / 2f
            innerR = (wPx + span) / 2f
            frontY = hPx * (if (wide) 0.64f else 0.62f)
            backY = frontY - span * 0.5f
            labelRaw = frontY + span * 0.36f + with(dens) { 34.dp.toPx() }
        }
        val navPx = WindowInsets.navigationBars.getBottom(dens).toFloat()
        val labelY = labelRaw.coerceAtMost(hPx - navPx - with(dens) { 40.dp.toPx() }).coerceAtLeast(frontY)
        val peekGap = with(dens) { 12.dp.toPx() }
        // v0.9 A: one large hero sleeve at the front, the others behind it with only their tops showing.
        val layout = remember(innerL, innerR, backY, frontY, headerPx, peekGap) {
            val inner = (innerR - innerL).coerceAtLeast(10f)
            // v1.0.11: the hero sleeve fills more of the crate (its peeking neighbours give up some height for it).
            val w0 = min(inner * 0.88f, ((frontY - headerPx) / 0.94f).coerceAtLeast(inner * 0.3f))
            val bottom0 = frontY + w0 * 0.14f
            val shrink = 0.022f
            val frontTop = bottom0 - w0
            val peek = min(w0 * 0.26f, (frontTop - headerPx - peekGap).coerceAtLeast(w0 * 0.04f))
            val rise = peek / CRATE_DEPTH + shrink * w0
            CrateLayout((innerL + innerR) / 2f, w0, frontY, bottom0, rise, shrink)
        }

        // ---- The art
        if (img != null && fit != null) {
            Spacer(
                Modifier.fillMaxSize().drawWithCache {
                    val top = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), 0f, headerPx)
                    onDrawBehind {
                        if (!drawCovered(img, fit)) drawRect(Color.Black.copy(alpha = 0.7f))
                        drawRect(top)
                    }
                },
            )
        } else {
            CodeCrate(look, innerL, innerR, backY, frontY, Modifier.fillMaxSize())
        }

        // ---- What the crate holds
        val top = detailDest(ui.crateStack)
        val fillNode = (top as? CrateDest.FolderAt)?.let { d -> lib?.folderByPath?.get(d.path) }
        val filling = top is CrateDest.ArtistAt || top is CrateDest.GenreAt || (fillNode != null && fillNode.children.isEmpty())
        val tab = ui.crateTab
        val cardOpen = ui.browsePage && isListTab(tab) && !filling
        // v1.0.11: a leaf folder fills the crate with its records, so a "Now playing" jump there pulls the album.
        LaunchedEffect(filling, ui.focusTrack) {
            if (filling && ui.focusTrack != null && ui.focusPlace.startsWith("folder:")) openPlayingAlbum(state)
        }
        // A list section without its card holds every record; its strip label stays lit on Albums.
        val shownTab = if (isListTab(tab) && !ui.browsePage && !filling) CrateTab.ALBUMS else tab
        val hi = ui.browseHiRes
        // 2.15.0: recentAlbums() sorts every play stat; it ran on the main thread on each play. The first value is computed
        // once when the section opens (no empty flash), refreshes run off-thread and keep the last list meanwhile.
        // 2.16.0: the order is frozen for the visit (a play no longer reshuffles the sleeves under the finger); it
        // refreshes when the section or the crate is opened again, or the library changes.
        val recent: List<Album>? = if (lib != null && shownTab == CrateTab.RECENT) {
            key(lib) {
                produceState(remember { recentAlbums(lib) }) {
                    snapshotFlow { ui.crateOpen }.drop(1).filter { it }.collect {
                        value = withContext(Dispatchers.Default) { recentAlbums(lib) }
                    }
                }.value
            }
        } else {
            null
        }
        // 2.16.0: the caption follows the list shown (recentAlbums falls back to lib.recentlyAdded itself).
        val recentPlayed = recent != null && lib != null && recent !== lib.recentlyAdded
        val items: List<CrateItem> = remember(lib, top, shownTab, hi, storeVersion, filling, recent) {
            val l = lib
            when {
                l == null -> emptyList()
                top is CrateDest.ArtistAt -> l.artistByName[top.name]?.albums.orEmpty().map { CrateItem.Record(it) }
                top is CrateDest.GenreAt -> l.genres.firstOrNull { it.name == top.name }?.albums.orEmpty().map { CrateItem.Record(it) }
                filling && fillNode != null -> folderAlbums(l, fillNode).map { CrateItem.Record(it) }
                shownTab == CrateTab.PLAYLISTS -> Store.playlists().sortedByDescending { it.createdAt }.map { CrateItem.Mix(it) }
                shownTab == CrateTab.RECENT -> (recent ?: recentAlbums(l)).map { CrateItem.Record(it) }
                else -> (if (hi) l.albums.filter { a -> a.tracks.any { it.isHiRes() } } else l.albums).map { CrateItem.Record(it) }
            }
        }
        val contentKey = "${top?.toString() ?: ""}|$shownTab|$hi"
        val railOn = !filling && shownTab == CrateTab.ALBUMS && items.size > 24

        if (lib == null || lib.isEmpty) {
            Box(Modifier.fillMaxSize().padding(top = with(dens) { headerPx.toDp() })) { BrowseEmpty(lib == null, look) }
        } else {
            CrateSleeves(state, look, items, contentKey, layout, wPx, hPx, headerPx, ink, railOn, labelY, wide, !cardOpen)
        }

        // ---- The header: the top bar, the brass strip of sections and a caption line
        Column(Modifier.fillMaxWidth()) {
            BrowseTopBar(state, look, "Ondelune · The crate")
            CrateStrip(state, look, if (filling) CrateTab.ALBUMS else shownTab)
            CrateCaption(state, lib, look, top, filling, fillNode?.name, shownTab, items.size, tagOn = !cardOpen, recentPlayed = recentPlayed)
        }

        // ---- The engraved directory card for the list sections, in front of the dimmed crate
        if (cardOpen && lib != null && !lib.isEmpty) {
            DirectoryPanel(state, look, tab.label, Modifier.fillMaxSize().padding(top = with(dens) { (headerPx - with(dens) { 40.dp.toPx() }).toDp() })) {
                SectionBody(state, lib, tab, top, look, if (wide) 3 else 2, Modifier.fillMaxSize())
            }
        }
    }
}

/** The brass label strip: every section engraved, the active one lit gold. */
@Composable
private fun CrateStrip(state: AppState, look: SettingsLook, active: CrateTab) {
    val ui = state.ui
    val skin = LocalSkin.current
    val view = LocalView.current
    val shape = RoundedCornerShape(3.dp)
    // v1.0.11: a deep bronze strip with ivory lettering (it read as dull olive on light rooms).
    val brassHi = lerp(look.gold, Color.Black, 0.52f)
    val brassLo = lerp(look.gold, Color.Black, 0.78f)
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .shadow(4.dp, shape)
                .clip(shape)
                .drawWithCache {
                    val plate = Brush.verticalGradient(listOf(brassHi, lerp(brassHi, brassLo, 0.5f), brassLo))
                    val lipHi = Color.White.copy(alpha = 0.18f)
                    val lipLo = Color.Black.copy(alpha = 0.35f)
                    onDrawBehind {
                        drawRect(plate)
                        drawRect(lipHi, Offset(0f, 0f), Size(size.width, 1f))
                        drawRect(lipLo, Offset(0f, size.height - 1f), Size(size.width, 1f))
                    }
                }
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BROWSE_SECTIONS.forEachIndexed { i, t ->
                if (i > 0) Text("·", color = IVORY.copy(alpha = 0.45f), fontFamily = skin.display, fontSize = 14.sp)
                val on = t == active
                Box(
                    Modifier
                        .tap {
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            SoundFx.play(SoundFx.Kind.CLICK)
                            ui.crateStack = emptyList()
                            ui.crateTab = t
                            ui.browsePage = isListTab(t)
                        }
                        .padding(horizontal = 9.dp, vertical = 9.dp),
                ) {
                    // Engraved: a light lower lip under dark lettering; the lit one glows in gold.
                    Text(
                        t.label,
                        color = if (on) Color.Transparent else Color.Black.copy(alpha = 0.35f),
                        fontFamily = skin.display,
                        fontSize = 16.sp,
                        maxLines = 1,
                        modifier = Modifier.offset(y = 1.dp),
                    )
                    Text(
                        t.label,
                        color = if (on) Color(0xFFFFF7E6) else IVORY.copy(alpha = 0.78f),
                        fontFamily = skin.display,
                        fontSize = 16.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** One quiet line under the strip: what the crate holds now, with Play and Shuffle for an artist, a genre or a folder. */
@Composable
private fun CrateCaption(
    state: AppState,
    lib: Library?,
    look: SettingsLook,
    top: CrateDest?,
    filling: Boolean,
    folderName: String?,
    shownTab: CrateTab,
    count: Int,
    tagOn: Boolean = false, // v1.0.11: the "Now playing" tag (the list card carries its own)
    recentPlayed: Boolean = false,
) {
    val ui = state.ui
    val skin = LocalSkin.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp).height(38.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (lib == null) {
            Spacer(Modifier.width(1.dp))
        } else if (filling) {
            val name = when (top) {
                is CrateDest.ArtistAt -> top.name
                is CrateDest.GenreAt -> top.name
                else -> folderName ?: "Folder"
            }
            val tracks = when (top) {
                is CrateDest.ArtistAt -> lib.artistByName[top.name]?.tracks.orEmpty()
                is CrateDest.GenreAt -> lib.genres.firstOrNull { it.name == top.name }?.tracks.orEmpty()
                is CrateDest.FolderAt -> lib.folderByPath[top.path]?.let { folderTracks(it) }.orEmpty()
                else -> emptyList()
            }
            Text(name, color = look.ink, fontFamily = skin.display, fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            BrassPlaque("Play", enabled = tracks.isNotEmpty(), compact = true) { playAndClose(state, tracks) }
            BrassPlaque("Shuffle", enabled = tracks.size > 1, compact = true) { playAndClose(state, tracks.shuffled()) }
        } else {
            when (shownTab) {
                CrateTab.PLAYLISTS -> {
                    BrassPlaque("New playlist", compact = true) { ui.mixtape = "" }
                    BrassPlaque("The listening room", compact = true) {
                        ui.wallDirect = false
                        ui.wallOpen = true
                    }
                }
                CrateTab.RECENT -> {
                    // 2.16.0: named after the list actually shown (no stats copy on the main thread per play).
                    SmallCaps("${if (recentPlayed) "Recently played" else "Recently added"} · $count records", look.inkDim, size = 9.sp)
                }
                else -> {
                    SmallCaps("${"%,d".format(count)} records", look.inkDim, size = 9.sp)
                    Chip("Hi-res only", ui.browseHiRes) { ui.browseHiRes = !ui.browseHiRes }
                }
            }
        }
        // v1.0.11: the sleeves in the crate are records, so the tag pulls the playing one.
        if (tagOn && lib != null) NowPlayingTag(state, look, onTap = { openPlayingAlbum(state) })
    }
}

/** The standing sleeves, the flip gesture, the riffle tick, the alphabet rail and the name printed below the crate. */
@Composable
private fun CrateSleeves(
    state: AppState,
    look: SettingsLook,
    items: List<CrateItem>,
    contentKey: String,
    layout: CrateLayout,
    wPx: Float,
    hPx: Float,
    headerPx: Float,
    ink: Color,
    railOn: Boolean,
    labelY: Float,
    wide: Boolean,
    labelOn: Boolean,
) {
    val ui = state.ui
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val reduce = rememberReduceMotion()
    val dens = LocalDensity.current
    val n = items.size
    // The gesture handlers outlive a recomposition; they always read the crate's current sleeves.
    val itemsNow by rememberUpdatedState(items)
    val pos = remember { Animatable(0f) }
    val dragPos = remember { floatArrayOf(0f) }
    val lastSound = remember { longArrayOf(0L) }
    val stepPx = (layout.w0 * 0.42f).coerceAtLeast(1f)
    val w0Dp = with(dens) { layout.w0.toDp() }
    // v0.9 A: true while a finger is on the sleeves (the name below fades while anything moves).
    var dragging by remember { mutableStateOf(false) }

    // The riffle: a soft tick for every sleeve that goes by.
    LaunchedEffect(Unit) {
        var last = floor(pos.value).toInt()
        snapshotFlow { floor(pos.value).toInt() }.collect { k ->
            if (k != last) {
                last = k
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                val now = SystemClock.uptimeMillis()
                if (now - lastSound[0] > 70L) {
                    lastSound[0] = now
                    SoundFx.play(SoundFx.Kind.CLICK, 1.5f)
                }
            }
        }
    }

    // v0.9.5 T3: the front sleeve's lean (0° → 8°, critically damped) once a new sleeve has settled at the front.
    val lean = remember { Animatable(FRONT_LEAN) }
    var leanIdx by remember { mutableStateOf(0) }
    val restingFront by remember {
        derivedStateOf {
            if (!dragging && !pos.isRunning && abs(pos.value - pos.value.roundToInt()) < 0.001f) pos.value.roundToInt() else -1
        }
    }
    LaunchedEffect(restingFront) {
        val k = restingFront
        if (k >= 0) {
            if (k != leanIdx) {
                leanIdx = k
                lean.snapTo(if (reduce) FRONT_LEAN else 0f)
            }
            if (lean.value != FRONT_LEAN) {
                if (reduce) lean.snapTo(FRONT_LEAN) else lean.animateTo(FRONT_LEAN, spring(dampingRatio = 1f, stiffness = LEAN_STIFFNESS))
            }
        }
    }

    // v0.9.5 T3: flips queue on one runner: near steps play one by one on the linear flip clock (the sleeves map it
    // to the approved curves); long jumps and hard flings riffle on a weighted spring.
    val goal = remember { floatArrayOf(0f) }
    val flipJob = remember { arrayOfNulls<Job>(1) }

    // A new content (another section, an artist…) starts at its first sleeve.
    // 2.16.0: also stops a running flip (it carried on to the old section's goal after the snap).
    LaunchedEffect(contentKey) {
        flipJob[0]?.cancel()
        goal[0] = 0f
        pos.snapTo(0f)
    }
    // 2.16.0: the list shrank under the front sleeve (playlists deleted, a rescan): stand at its last sleeve.
    LaunchedEffect(n) {
        if (n > 0 && pos.value > n - 1) {
            flipJob[0]?.cancel()
            goal[0] = (n - 1).toFloat()
            pos.snapTo((n - 1).toFloat())
        } else if (n > 0 && goal[0] > n - 1) {
            goal[0] = (n - 1).toFloat() // a running flip stops at the new last sleeve
        }
    }

    fun settle(target: Float, velocity: Float) {
        val t = target.roundToInt().coerceIn(0, (n - 1).coerceAtLeast(0)).toFloat()
        goal[0] = t
        if (reduce) {
            scope.launch { pos.snapTo(t) }
            return
        }
        val running = flipJob[0]
        if (running != null && running.isActive && abs(velocity) < RIFFLE_V) return
        running?.cancel()
        flipJob[0] = scope.launch {
            var v0 = velocity
            while (abs(goal[0] - pos.value) > 0.0005f) {
                val g = goal[0]
                val rem = g - pos.value
                if (abs(rem) > QUEUE_MAX || abs(v0) >= RIFFLE_V) {
                    pos.animateTo(g, spring(dampingRatio = 0.92f, stiffness = RIFFLE_STIFFNESS), initialVelocity = v0)
                    v0 = 0f
                } else {
                    val next = if (abs(rem) <= 1f) g else if (rem > 0f) floor(pos.value) + 1f else ceil(pos.value) - 1f
                    val ms = (FLIP_CLOCK_MS * abs(next - pos.value)).roundToInt().coerceAtLeast(1)
                    pos.animateTo(next, tween(ms, easing = LinearEasing))
                    v0 = 0f
                }
            }
        }
    }

    fun frontRect(): Rect {
        val x = layout.cx - layout.w0 / 2f
        return Rect(x, layout.bottom0 - layout.w0, x + layout.w0, layout.bottom0)
    }

    fun openFront() {
        val k = pos.value.roundToInt()
        val item = itemsNow.getOrNull(k) ?: return
        view.haptic(HapticFeedbackConstants.CONFIRM)
        when (item) {
            is CrateItem.Record -> openAlbum(state, item.album, frontRect())
            is CrateItem.Mix -> ui.openList(CrateDest.PlaylistAt(item.playlist.id), frontRect())
        }
    }

    fun holdFront() {
        val item = itemsNow.getOrNull(pos.value.roundToInt()) ?: return
        view.haptic(HapticFeedbackConstants.LONG_PRESS)
        when (item) {
            is CrateItem.Record -> ui.menu = MenuTarget(null, item.album)
            is CrateItem.Mix -> playlistMenu(state, item.playlist)
        }
    }

    val base by remember { derivedStateOf { floor(pos.value).toInt() } }
    val left = layout.cx - layout.w0 * 0.55f
    val right = layout.cx + layout.w0 * 0.55f
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(layout, n, contentKey) {
                detectTapGestures(
                    onTap = { p ->
                        if (p.x in left..right && p.y > headerPx && p.y < layout.frontY) {
                            val front = if (flipJob[0]?.isActive == true) goal[0] else pos.value.roundToInt().toFloat()
                            if (p.y >= layout.top(0f)) {
                                openFront()
                            } else {
                                // A top edge further back: riffle forward to that sleeve.
                                var d = 1
                                while (d < CRATE_DEPTH && layout.top(d.toFloat()) > p.y) d++
                                settle(front + d, 0f)
                            }
                        }
                    },
                    onLongPress = { p -> if (p.x in left..right && p.y > headerPx && p.y < layout.frontY) holdFront() },
                )
            }
            .pointerInput(layout, n, contentKey) {
                val tracker = VelocityTracker()
                // v0.9.8: weighted, one sleeve per swipe: the drag is held to the sleeves either side of the one in
                // front when it began, and a flick (however hard) turns just one.
                val dragFrom = floatArrayOf(0f)
                detectVerticalDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        dragFrom[0] = if (flipJob[0]?.isActive == true) goal[0] else pos.value.roundToInt().toFloat()
                        dragPos[0] = pos.value
                        dragging = true
                        scope.launch { pos.stop() }
                    },
                    onDragEnd = {
                        dragging = false
                        val v = tracker.calculateVelocity().y / stepPx
                        val delta = dragPos[0] - dragFrom[0]
                        val dir = when {
                            delta > TURN_DIST || (v > TURN_V && delta > 0.02f) -> 1f
                            delta < -TURN_DIST || (v < -TURN_V && delta < -0.02f) -> -1f
                            else -> 0f
                        }
                        settle(dragFrom[0] + dir, 0f)
                    },
                    onDragCancel = {
                        dragging = false
                        settle(dragPos[0], 0f)
                    },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        // Pull down to tip the front sleeve towards you; push up to bring the last one back.
                        val lo = max(-0.35f, dragFrom[0] - 1f)
                        val hi = min((n - 1).coerceAtLeast(0) + 0.35f, dragFrom[0] + 1f)
                        dragPos[0] = (dragPos[0] + dy * DRAG_WEIGHT / stepPx).coerceIn(lo, max(lo, hi))
                        val p = dragPos[0]
                        scope.launch { pos.snapTo(p) }
                    },
                )
            },
    ) {
        val first = base.coerceAtLeast(0)
        val last = min(n - 1, base + CRATE_DEPTH + 1)
        if (last >= first) {
            for (i in last downTo first) {
                key(items[i].key) {
                    CrateSleeve(state, items[i], i, pos, layout, w0Dp, wPx, hPx, look, lean, { leanIdx })
                }
            }
        }
        if (railOn) {
            AlphabetRail(items, pos, scope, reduce, ink, Modifier.align(Alignment.TopEnd).padding(top = with(dens) { headerPx.toDp() }, end = 2.dp).width(24.dp).height(with(dens) { (layout.frontY - headerPx).coerceAtLeast(40f).toDp() }))
        }
        if (n == 0) {
            Box(Modifier.fillMaxSize().padding(top = with(dens) { headerPx.toDp() }), contentAlignment = Alignment.Center) {
                Text("Nothing in this crate yet.", color = look.inkDim, fontFamily = LocalSkin.current.displayItalic, fontStyle = FontStyle.Italic, fontSize = 17.sp)
            }
        } else if (labelOn) {
            CrateLabel(state, items, pos, { dragging }, labelY, wide, ink, reduce)
        }
    }
}

/**
 * v0.9 A: the name of the settled front sleeve, printed below the crate at [labelY] (concept 2): the title in the
 * room's serif and a small letter-spaced caption ("Playlist · 24 songs", "Album · Artist"). While a flip, a fling
 * or a riffle is moving it fades out (220 ms); 80 ms after the crate settles it fades in for the new sleeve
 * (420 ms) with a slight 6 dp rise.
 */
@Composable
private fun CrateLabel(
    state: AppState,
    items: List<CrateItem>,
    pos: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    dragging: () -> Boolean,
    labelY: Float,
    wide: Boolean,
    ink: Color,
    reduce: Boolean,
) {
    val skin = LocalSkin.current
    val dens = LocalDensity.current
    val lib = state.library
    val isDragging by rememberUpdatedState(dragging)
    val moving by remember {
        derivedStateOf { isDragging() || pos.isRunning || abs(pos.value - pos.value.roundToInt()) > 0.02f }
    }
    val settledIndex by remember { derivedStateOf { pos.value.roundToInt() } }
    val alpha = remember { Animatable(0f) }
    val rise = remember { Animatable(1f) }
    var shownIndex by remember { mutableStateOf(-1) }
    val itemsKey = items.firstOrNull()?.key + "|" + items.size
    LaunchedEffect(moving, settledIndex, itemsKey) {
        if (moving) {
            if (reduce) alpha.snapTo(0f) else alpha.animateTo(0f, tween(LABEL_OUT_MS))
        } else {
            if (shownIndex != settledIndex && alpha.value > 0.01f) {
                if (reduce) alpha.snapTo(0f) else alpha.animateTo(0f, tween(LABEL_OUT_MS))
            }
            shownIndex = settledIndex
            if (reduce) {
                rise.snapTo(0f)
                alpha.snapTo(1f)
            } else if (alpha.value < 0.99f) {
                rise.snapTo(1f)
                delay(LABEL_IN_DELAY_MS)
                launch { rise.animateTo(0f, tween(LABEL_IN_MS, easing = FastOutSlowInEasing)) }
                alpha.animateTo(1f, tween(LABEL_IN_MS, easing = FastOutSlowInEasing))
            }
        }
    }
    val item = items.getOrNull(shownIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))) ?: return
    val title: String
    val caption: String
    when (item) {
        is CrateItem.Record -> {
            title = item.album.title
            caption = "Album · " + item.album.artist
        }
        is CrateItem.Mix -> {
            title = item.playlist.name.ifBlank { "Untitled" }
            val count = if (lib != null) item.playlist.trackIds.count { lib.byId.containsKey(it) } else item.playlist.trackIds.size
            caption = "Playlist · $count song" + (if (count == 1) "" else "s")
        }
    }
    val boxH = with(dens) { 96.dp.toPx() }
    val risePx = with(dens) { 6.dp.toPx() }
    Column(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .graphicsLayer {
                translationY = labelY - boxH / 2f + risePx * rise.value
                this.alpha = alpha.value
            }
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            color = ink,
            fontFamily = skin.display,
            fontSize = if (wide) 34.sp else 30.sp,
            lineHeight = if (wide) 38.sp else 34.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = TextStyle(shadow = Shadow(labelHalo(ink), Offset(0f, 2f), 8f)), // v1.0.11: a halo that suits the ink
        )
        Spacer(Modifier.height(6.dp))
        Text(
            caption.uppercase(),
            color = ink.copy(alpha = 0.78f),
            fontFamily = skin.body,
            fontSize = 10.sp,
            letterSpacing = 3.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = TextStyle(shadow = Shadow(labelHalo(ink), Offset(0f, 1f), 4f)),
        )
    }
}

/**
 * One sleeve standing in the crate at depth i - pos, cut at the front panel; past it, it tips forward unclipped.
 * v0.9 A: the settled front sleeve leans towards you ([FRONT_LEAN] since v0.9.5; was [FRONT_TIP]) and is drawn from art decoded at its size.
 */
@Composable
private fun CrateSleeve(
    state: AppState,
    item: CrateItem,
    i: Int,
    pos: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    layout: CrateLayout,
    w0Dp: androidx.compose.ui.unit.Dp,
    wPx: Float,
    hPx: Float,
    look: SettingsLook,
    lean: Animatable<Float, AnimationVector1D>,
    leanIdx: () -> Int,
) {
    val lib = state.library
    val jitter = wobble(i)
    // The two front sleeves use art decoded at the hero size; the ones behind, the smaller shared size.
    val near by remember(i) { derivedStateOf { i - pos.value < 1.5f } }
    val artPx = if (near) layout.w0.roundToInt() else (layout.w0 * 0.5f).roundToInt()
    Box(
        Modifier
            .size(w0Dp)
            // In screen space (the sleeve is laid out at the screen's corner): cut at the front panel's edge.
            .drawWithContent {
                val d = i - pos.value
                if (fallT(d) > 0.16f) {
                    drawContent()
                } else {
                    clipRect(-wPx, -hPx, wPx * 2f, layout.frontY) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
            .graphicsLayer {
                val d = i - pos.value
                val w0 = layout.w0
                transformOrigin = TransformOrigin(0.5f, 1f)
                cameraDistance = 12f * this.density
                // v0.9.5 T3: only the settled front sleeve carries the lean (0° → 8°); it fades as that sleeve goes back.
                val leanNow = if (i == leanIdx()) lean.value else 0f
                if (d >= 0f) {
                    val dd = riseD(d)
                    val wd = layout.width(dd)
                    val s = wd / w0
                    // The settled front sleeve leans towards you; the next one rises straight and leans once settled.
                    val tip = leanNow * (1f - dd).coerceIn(0f, 1f)
                    translationX = layout.cx - w0 / 2f + jitter * w0 * 0.025f * min(dd, 1f)
                    translationY = layout.bottom(dd) - w0
                    scaleX = s
                    scaleY = s
                    rotationX = FLIP_SIGN * tip
                    rotationZ = jitter * 1.2f * min(dd, 1f) - 1.6f * (1f - dd).coerceIn(0f, 1f)
                    alpha = (CRATE_DEPTH + 1f - dd).coerceIn(0f, 1f)
                } else {
                    // Falling away: it tips further forward about its bottom edge (750 ms, eased), swells 2.5 % mid-tip and fades.
                    val t = fallT(d)
                    val s = 1f + FALL_SCALE_PEAK * sin(PI.toFloat() * t)
                    translationX = layout.cx - w0 / 2f
                    translationY = layout.bottom(0f) - w0 + w0 * 0.22f * t
                    scaleX = s
                    scaleY = s
                    rotationX = FLIP_SIGN * (leanNow + (86f - leanNow) * t)
                    rotationZ = -1.6f * (1f - t)
                    alpha = (1f - ((t - 0.55f) / 0.45f).coerceIn(0f, 1f))
                }
            }
            .drawWithContent {
                drawContent()
                val d = i - pos.value
                val dd = riseD(d)
                if (dd > 0.02f) drawRect(Color.Black, alpha = (0.075f * dd).coerceAtMost(0.6f))
                // The sleeve's top edge catches the light.
                drawRect(Color.White.copy(alpha = 0.16f), Offset.Zero, Size(size.width, 1.5f))
            },
    ) {
        when (item) {
            is CrateItem.Record -> CachedSleeve(item.album.id, item.album.tracks.firstOrNull(), item.album.title, Modifier.fillMaxSize().sleeveWear(item.album.id), corner = 1.dp, px = artPx) // v0.9 B: wear
            is CrateItem.Mix -> if (lib != null) {
                Box(Modifier.fillMaxSize().brassFrame(look, 4.dp)) { PlaylistCover(item.playlist, lib, Modifier.fillMaxSize()) }
            }
        }
    }
}

/** A small engraved A–Z rail at the side of a big crate: touch a letter to riffle there. */
@Composable
private fun AlphabetRail(
    items: List<CrateItem>,
    pos: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    scope: kotlinx.coroutines.CoroutineScope,
    reduce: Boolean,
    ink: Color,
    modifier: Modifier,
) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val index: Map<Char, Int> = remember(items) {
        val m = LinkedHashMap<Char, Int>()
        items.forEachIndexed { i, item ->
            val c = normalize(item.title).firstOrNull()?.let { ch -> if (ch.isLetter()) ch.uppercaseChar() else '#' } ?: '#'
            if (c !in m) m[c] = i
        }
        m
    }
    val letters = remember(index) { index.keys.toList() }
    if (letters.size < 2) return
    val lastLetter = remember { intArrayOf(-1) }
    // v2.2.0 final2: one letter's slot (the theme's 24 sp line, scaled by font size) so the rail never overflows its height
    val lineH = LocalTextStyle.current.lineHeight
    val slotDp = with(LocalDensity.current) { max(if (lineH.isSp) lineH.toDp().value else 0f, 10.sp.toDp().value * 1.25f) }
    BoxWithConstraints(
        modifier
            .pointerInput(letters, index) {
                fun jump(y: Float) {
                    val k = ((y / size.height) * letters.size).toInt().coerceIn(0, letters.size - 1)
                    if (k == lastLetter[0]) return
                    lastLetter[0] = k
                    val target = (index[letters[k]] ?: return).toFloat()
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    scope.launch { if (reduce) pos.snapTo(target) else pos.animateTo(target, tween(260, easing = FastOutSlowInEasing)) }
                }
                detectVerticalDragGestures(
                    onDragStart = {
                        lastLetter[0] = -1
                        jump(it.y)
                    },
                    onDragEnd = { lastLetter[0] = -1 },
                ) { change, _ ->
                    change.consume()
                    jump(change.position.y)
                }
            }
            .pointerInput(letters, index) {
                detectTapGestures { p ->
                    lastLetter[0] = -1
                    val k = ((p.y / size.height) * letters.size).toInt().coerceIn(0, letters.size - 1)
                    val target = (index[letters[k]] ?: return@detectTapGestures).toFloat()
                    scope.launch { if (reduce) pos.snapTo(target) else pos.animateTo(target, tween(260, easing = FastOutSlowInEasing)) }
                }
            },
    ) {
        // v2.2.0 final2: a Latin + Devanagari library has 60+ initials; they ran past the rail over the crate and off the touch map, so show an even sample (each where a touch lands)
        val cap = (maxHeight.value / slotDp).toInt().coerceAtLeast(2)
        val shown = if (letters.size <= cap) letters else List(cap) { j -> letters[(((j + 0.5f) * letters.size) / cap).toInt().coerceIn(0, letters.size - 1)] }
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (c in shown) {
                Box {
                    Text(c.toString(), color = Color.Black.copy(alpha = 0.55f), fontSize = 10.sp, fontFamily = skin.body, modifier = Modifier.offset(y = 1.dp))
                    Text(c.toString(), color = ink, fontSize = 10.sp, fontFamily = skin.body)
                }
            }
        }
    }
}

/** The fallback crate, drawn in code when the room's plate is not downloaded yet: dark wood, brass corners. */
@Composable
private fun CodeCrate(look: SettingsLook, innerL: Float, innerR: Float, backY: Float, frontY: Float, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val span = innerR - innerL
            val wall = span * 0.045f
            val frontH = span * 0.36f
            val wood = Color(0xFF3A2414)
            val woodDark = Color(0xFF1C110A)
            val woodHi = Color(0xFF5A3A22)
            val veil = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.48f), Color.Black.copy(alpha = 0.7f)))
            val pool = Brush.radialGradient(
                listOf(look.glow.copy(alpha = 0.14f), Color.Transparent),
                Offset((innerL + innerR) / 2f, backY),
                span * 0.9f,
            )
            // The back panel and the floor seen through the crate.
            val back = Brush.verticalGradient(listOf(woodDark, lerp(woodDark, wood, 0.4f)), backY, frontY)
            // The side walls in perspective: from the front corners up to the back corners.
            val leftWall = Path().apply {
                moveTo(innerL - wall, frontY + frontH)
                lineTo(innerL - wall, frontY)
                lineTo(innerL + span * 0.04f, backY)
                lineTo(innerL + span * 0.07f, backY)
                lineTo(innerL, frontY)
                close()
            }
            val rightWall = Path().apply {
                moveTo(innerR + wall, frontY + frontH)
                lineTo(innerR + wall, frontY)
                lineTo(innerR - span * 0.04f, backY)
                lineTo(innerR - span * 0.07f, backY)
                lineTo(innerR, frontY)
                close()
            }
            val sideBrush = Brush.horizontalGradient(listOf(woodDark, wood, woodDark), innerL - wall, innerR + wall)
            val front = Brush.verticalGradient(listOf(woodHi, wood, woodDark), frontY, frontY + frontH)
            // Fine grain across the front panel.
            val grain = Path()
            val rnd = java.util.Random(23L)
            var gy = frontY + 4f
            while (gy < frontY + frontH - 3f) {
                grain.moveTo(innerL - wall, gy)
                var gx = innerL - wall
                var yy = gy
                while (gx < innerR + wall) {
                    val nx = gx + span * (0.12f + 0.1f * rnd.nextFloat())
                    val ny = yy + (rnd.nextFloat() - 0.5f) * 3f
                    grain.cubicTo(gx + (nx - gx) * 0.4f, yy + (rnd.nextFloat() - 0.5f) * 4f, gx + (nx - gx) * 0.7f, ny, nx, ny)
                    gx = nx
                    yy = ny
                }
                gy += 4f + rnd.nextFloat() * 8f
            }
            val grainColor = Color.Black.copy(alpha = 0.22f)
            val grainStroke = Stroke(1f)
            val brass = Brush.verticalGradient(listOf(look.goldBright, look.gold, look.goldDeep))
            val rodY = frontY + frontH * 0.22f
            val rodH = max(3f, frontH * 0.05f)
            val corner = frontH * 0.3f
            val lip = Color.White.copy(alpha = 0.18f)
            val shadow = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), frontY + frontH, frontY + frontH + span * 0.08f)
            val round = CornerRadius(2f)
            onDrawBehind {
                drawRect(veil)
                drawRect(pool)
                drawRect(back, Offset(innerL, backY), Size(span, frontY - backY))
                drawPath(leftWall, sideBrush)
                drawPath(rightWall, sideBrush)
                drawRect(shadow, Offset(innerL - wall, frontY + frontH), Size(span + wall * 2f, span * 0.08f))
                drawRect(front, Offset(innerL - wall, frontY), Size(span + wall * 2f, frontH))
                drawPath(grain, grainColor, style = grainStroke)
                drawRect(lip, Offset(innerL - wall, frontY), Size(span + wall * 2f, 1.5f))
                drawRoundRect(brass, Offset(innerL - wall * 0.5f, rodY), Size(span + wall, rodH), round)
                drawRect(brass, Offset(innerL - wall, frontY), Size(corner * 0.5f, corner))
                drawRect(brass, Offset(innerR + wall - corner * 0.5f, frontY), Size(corner * 0.5f, corner))
                drawRect(brass, Offset(innerL - wall, frontY + frontH - corner), Size(corner * 0.5f, corner))
                drawRect(brass, Offset(innerR + wall - corner * 0.5f, frontY + frontH - corner), Size(corner * 0.5f, corner))
            }
        },
    )
}

// ---------------------------------------------------------------- The engraved directory panel (crate and wall)

/**
 * The engraved directory (the C-opened look): a dark-wood frame round navy velvet, gold hairlines and the
 * section's name in the display serif, over the dimmed crate or wall. A tap outside it, or Back, closes it.
 */
@Composable
internal fun DirectoryPanel(state: AppState, look: SettingsLook, title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val ui = state.ui
    val skin = LocalSkin.current
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 600.dp
        val panelW = if (wide) minOf(maxWidth * 0.72f, 760.dp) else maxWidth * 0.94f
        Spacer(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { if (!ui.back()) ui.crateOpen = false } }
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.58f)) },
        )
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .width(panelW)
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
                .shadow(16.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .drawWithCache {
                    val frame = 9.dp.toPx()
                    val wood = Brush.linearGradient(
                        listOf(Color(0xFF4A2E18), Color(0xFF2A190C), Color(0xFF5A3A20), Color(0xFF24150A)),
                        Offset.Zero,
                        Offset(size.width, size.height),
                    )
                    val velvet = Brush.radialGradient(
                        listOf(lerp(look.stock, Color.White, 0.05f), lerp(look.stock, Color.Black, 0.45f)),
                        Offset(size.width / 2f, size.height * 0.3f),
                        max(size.width, size.height) * 0.8f,
                    )
                    val inner = Size(size.width - frame * 2f, size.height - frame * 2f)
                    val rule = Stroke(0.8.dp.toPx())
                    val ruleInset = frame + 5.dp.toPx()
                    val ruleColor = look.gold.copy(alpha = 0.75f)
                    val lipDark = Color.Black.copy(alpha = 0.55f)
                    val lipLight = Color.White.copy(alpha = 0.12f)
                    onDrawBehind {
                        drawRect(wood)
                        drawRect(velvet, Offset(frame, frame), inner)
                        drawRect(lipDark, Offset(frame, frame), Size(inner.width, 2f))
                        drawRect(lipLight, Offset(frame, size.height - frame - 1f), Size(inner.width, 1f))
                        drawRect(ruleColor, Offset(ruleInset, ruleInset), Size(size.width - ruleInset * 2f, size.height - ruleInset * 2f), style = rule)
                    }
                }
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.align(Alignment.CenterStart)) { GlyphIcon(Glyph.BACK, look.goldBright, 17.dp) { if (!ui.back()) ui.crateOpen = false } }
                Text(title, color = look.goldBright, fontFamily = skin.display, fontSize = 32.sp, maxLines = 1, modifier = Modifier.align(Alignment.Center))
            }
            Hairline(look.gold.copy(alpha = 0.8f), Modifier.padding(horizontal = 26.dp, vertical = 4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        }
    }
}

/** v1.0.11: the crate strip's ivory lettering. */
private val IVORY = Color(0xFFF3EAD6)

/** v1.0.11: dark lettering gets a soft ivory halo, light lettering a dark one (never a black smudge under dark ink). */
private fun labelHalo(ink: Color): Color =
    if (ink.luminance() < 0.3f) Color(0xFFFFF8EC).copy(alpha = 0.7f) else Color.Black.copy(alpha = 0.6f)
