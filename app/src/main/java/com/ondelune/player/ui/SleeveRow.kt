package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Track
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.skin.Palette
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.Store
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The Gallery Rail's largest pendulum swing, in degrees. */
private const val MAX_SWING = 2f

/** 0 when the item sits in the middle of the row, 1 when it is a full item away or more. */
fun centerDistance(state: LazyListState, index: Int): Float {
    val info = state.layoutInfo
    val items = info.visibleItemsInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    for (i in items.indices) {
        val item = items[i]
        if (item.index != index) continue
        if (item.size <= 0) return 1f
        return (abs(item.offset + item.size / 2f - center) / item.size.toFloat()).coerceIn(0f, 1f)
    }
    return 1f
}

/** The signed distance of an item's centre from the row's centre, in items of [pitch]; right is positive. */
fun centerOffset(state: LazyListState, index: Int, pitch: Float): Float {
    val info = state.layoutInfo
    val items = info.visibleItemsInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    for (i in items.indices) {
        val item = items[i]
        if (item.index == index) return (item.offset + item.size / 2f - center) / pitch.coerceAtLeast(1f)
    }
    return 4f
}

/** A small top-down record with the label art, behind a sleeve; brushes and the label clip are built once per size. */
private fun Modifier.miniRecord(art: ImageBitmap?, label: Color): Modifier = drawWithCache {
    val c = Offset(size.width / 2f, size.height / 2f)
    val r = size.minDimension * 0.47f
    val lr = r * 0.34f
    val body = Brush.radialGradient(listOf(Color(0xFF1C1C1F), Color(0xFF070708)), c, r)
    val labelClip = Path().apply { addOval(Rect(c, lr)) }
    val groove = Stroke(1f)
    val rim = Stroke(1.2f)
    val shadowC = c + Offset(r * 0.03f, r * 0.05f)
    val grooveC = Color.White.copy(alpha = 0.04f)
    val rimC = Color.White.copy(alpha = 0.10f)
    val img = art
    val side = if (img != null) min(img.width, img.height) else 0
    val srcOff = if (img != null) IntOffset((img.width - side) / 2, (img.height - side) / 2) else IntOffset.Zero
    val dstOff = IntOffset((c.x - lr).roundToInt(), (c.y - lr).roundToInt())
    val dstSize = IntSize((lr * 2).roundToInt().coerceAtLeast(1), (lr * 2).roundToInt().coerceAtLeast(1))
    onDrawBehind {
        drawCircle(Color.Black, r * 1.02f, shadowC, alpha = 0.45f)
        drawCircle(body, r, c)
        for (i in 0 until 8) drawCircle(grooveC, r * (0.45f + 0.065f * i), c, style = groove)
        drawCircle(rimC, r, c, style = rim)
        if (img != null && side > 0 && img.isAlive()) {
            clipPath(labelClip) {
                drawImage(img, srcOffset = srcOff, srcSize = IntSize(side, side), dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Medium)
            }
        } else {
            drawCircle(label, lr, c)
        }
        drawCircle(Color(0xFFCFCFD4), r * 0.025f, c)
    }
}

/**
 * A mirror image of a [sleevePx] sleeve below its base: flipped, starting at [alpha] and fading out over
 * this element's height. Drawn offscreen so the fade can mask it.
 */
private fun Modifier.reflection(art: ImageBitmap?, seed: String, sleevePx: Float, alpha: Float): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val w = size.width
            val hh = size.height
            val fade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = alpha), Color.Transparent), 0f, hh)
            val placeholder = placeholderBrush(seed)
            val img = art
            val side = if (img != null) min(img.width, img.height) else 0
            val srcOff = if (img != null) IntOffset((img.width - side) / 2, (img.height - side) / 2) else IntOffset.Zero
            val dstOff = IntOffset(0, -sleevePx.roundToInt())
            val dstSize = IntSize(w.roundToInt().coerceAtLeast(1), sleevePx.roundToInt().coerceAtLeast(1))
            val pivot = Offset(w / 2f, 0f)
            onDrawBehind {
                clipRect(0f, 0f, w, hh) {
                    withTransform({ scale(1f, -1f, pivot) }) {
                        if (img != null && side > 0 && img.isAlive()) {
                            drawImage(img, srcOffset = srcOff, srcSize = IntSize(side, side), dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Low)
                        } else {
                            drawRect(placeholder, topLeft = Offset(0f, -sleevePx), size = Size(w, sleevePx))
                        }
                    }
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
            }
        }

@Composable
private fun PlayingDot(modifier: Modifier) {
    Canvas(modifier.size(10.dp)) {
        drawCircle(Color(0xFFFFD27A), this.size.minDimension / 3)
    }
}

/**
 * v1.0.10: the room's tile sprite behind every sleeve of the Gallery Rail and in the empty slots beyond the row's
 * ends, centred on each slot at the row's pitch and moving with the row, so a sleeve always hangs in its own bay on
 * every screen. A [seamless] tile (an open arch bay cut from pillar centre to pillar centre) is drawn exactly one
 * pitch wide from the rail to the row's foot, so neighbours share their pillars and form one colonnade standing on a
 * slim marble step; any other tile (a niche) keeps its shape. In a Signature room the lit night tile cross-fades in.
 */
@Composable
private fun NicheTiles(
    listState: LazyListState,
    geo: LowerGeo,
    day: ImageBitmap?,
    night: ImageBitmap?,
    motion: DeckMotion,
    seamless: Boolean,
    pal: Palette,
    modifier: Modifier,
    dusk: ImageBitmap? = null,
) {
    val nightState = rememberUpdatedState(night)
    val duskState = rememberUpdatedState(dusk)
    Spacer(
        modifier.drawWithCache {
            val s = geo.sleeve
            val railY = geo.lineY - geo.rowTop
            val wire = (geo.sleeveY - railY).coerceAtLeast(0f)
            val pitch = geo.pitch.coerceAtLeast(1f)
            val top = if (seamless) railY else railY + max(2f * density, s * 0.015f)
            val bottom = if (seamless) geo.rowH else railY + 1.12f * (wire + s) + s * 0.05f
            val hN = (bottom - top).coerceAtLeast(1f)
            // The colonnade's step: a slim marble band with a gold arris, the width of the panel.
            val stepH = max(3f * density, s * 0.035f)
            // Below the step, the colonnade's marble floor down to the panel's foot (the transport stands on it).
            val floorTop = bottom + stepH
            val floorH = (geo.h - geo.rowTop - floorTop).coerceAtLeast(0f)
            val floorDay = Brush.verticalGradient(listOf(Color(0xFFE9E2D6), Color(0xFFD6CCBD), Color(0xFFB9AE9E)), floorTop, floorTop + floorH)
            val floorNight = Brush.verticalGradient(listOf(Color(0xFF2A2F3D), Color(0xFF151A26), Color(0xFF090C14)), floorTop, floorTop + floorH)
            val step = Brush.verticalGradient(
                listOf(pal.accentBright.copy(alpha = 0.9f), Color(0xFFF2ECE2), Color(0xFFCFC6B8), Color.Black.copy(alpha = 0.25f)),
                bottom - stepH * 0.2f, bottom + stepH,
            )
            onDrawBehind {
                val d = day?.takeIf { it.isAlive() } ?: return@onDrawBehind
                val info = listState.layoutInfo
                val items = info.visibleItemsInfo
                if (items.isEmpty()) return@onDrawBehind
                val src = tileBounds(d)
                val aspect = src.width.toFloat() / src.height.coerceAtLeast(1)
                // v2.2.0: a bay is exactly one pitch wide, its stand line on the row's base line.
                val bayH = pitch / aspect.coerceAtLeast(0.05f)
                val wN = if (seamless || geo.bays) pitch else min(max(hN * aspect, min(pitch * 0.97f, hN * aspect * 1.08f)), pitch * 0.99f)
                val tileTop = if (geo.bays) railY - geo.bayStand * bayH else top
                val tileH = if (geo.bays) bayH else hN
                val n = nightState.value?.takeIf { it.isAlive() }
                // v2.2.0: a dusk tile follows the room's plate exactly (same dusk and night ramps as the plate).
                val du = duskState.value?.takeIf { it.isAlive() }
                val na = if (n == null) 0f else if (du != null) max(Evening.nightAlpha(motion.night), DayLight.nightMix) else Evening.panelAlpha(motion.night)
                val da = if (du != null && na < 0.998f) max(Evening.duskAlpha(motion.night), DayLight.duskMix) else 0f
                val duSrc = if (du != null) tileBounds(du) else null
                val nSrc = if (n != null) tileBounds(n) else null
                val start = info.viewportStartOffset
                val dstSize = IntSize(wN.roundToInt().coerceAtLeast(1), tileH.roundToInt().coerceAtLeast(1))
                fun one(cx: Float) {
                    if (cx + wN / 2f < 0f || cx - wN / 2f > size.width) return
                    val dst = IntOffset((cx - wN / 2f).roundToInt(), tileTop.roundToInt())
                    if (na < 0.998f) drawImage(d, src.topLeft, src.size, dst, dstSize, filterQuality = FilterQuality.High)
                    if (du != null && duSrc != null && da > 0.002f) drawImage(du, duSrc.topLeft, duSrc.size, dst, dstSize, alpha = da, filterQuality = FilterQuality.High)
                    if (n != null && nSrc != null && na > 0.002f) drawImage(n, nSrc.topLeft, nSrc.size, dst, dstSize, alpha = na, filterQuality = FilterQuality.High)
                }
                for (it in items) one(it.offset - start + it.size / 2f)
                val first = items[0].offset - start + items[0].size / 2f
                val lastItem = items[items.size - 1]
                val last = lastItem.offset - start + lastItem.size / 2f
                var x = first - pitch
                while (x + wN / 2f > 0f) { one(x); x -= pitch }
                x = last + pitch
                while (x - wN / 2f < size.width) { one(x); x += pitch }
                if (seamless) {
                    if (floorH > 0f) {
                        if (na < 0.998f) drawRect(floorDay, Offset(0f, floorTop), Size(size.width, floorH))
                        if (na > 0.002f) drawRect(floorNight, Offset(0f, floorTop), Size(size.width, floorH), alpha = na)
                    }
                    drawRect(step, Offset(0f, bottom - stepH * 0.2f), Size(size.width, stepH * 1.2f))
                }
            }
        },
    )
}

/** The opaque bounds of a tile sprite (its transparent margins trimmed), measured once per bitmap. */
private val tileBoundsCache = java.util.WeakHashMap<android.graphics.Bitmap, IntRect>()

private fun tileBounds(img: ImageBitmap): IntRect {
    val bmp = img.asAndroidBitmap()
    synchronized(tileBoundsCache) { tileBoundsCache[bmp]?.let { return it } }
    val w = bmp.width
    val h = bmp.height
    var l = w
    var t = h
    var r = -1
    var b = -1
    val row = IntArray(w)
    val step = max(1, h / 256)
    var y = 0
    while (y < h) {
        bmp.getPixels(row, 0, w, 0, y, w, 1)
        for (x in 0 until w) {
            if ((row[x] ushr 24) > 128) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }
        y += step
    }
    val rect = if (r < l || b < t) IntRect(0, 0, w, h) else IntRect(l, t, (r + 1).coerceAtMost(w), (b + step).coerceAtMost(h))
    synchronized(tileBoundsCache) { tileBoundsCache[bmp] = rect }
    return rect
}

/** One sleeve in the row: an album from the library, or a queued track of the playing-from context. */
private class RowItem(
    val key: String,
    val artId: Long?,
    val artTrack: Track?,
    val title: String,
    val playing: Boolean,
    val onTap: () -> Unit,
    val onLongPress: () -> Unit,
    // 2.16.0: a playlist or smart list sleeve draws its wall cover instead of album art (and carries no quality plaque).
    val cover: (@Composable (Modifier) -> Unit)? = null,
)

/** 2.16.0: the sleeve's face: its album art, or the list cover in the same sleeve (shadow, corners and sheen). */
@Composable
private fun RowArt(item: RowItem, modifier: Modifier) {
    val c = item.cover
    if (c == null) {
        ArtSleeve(item.artId, item.artTrack, item.title, modifier)
    } else {
        val shape = RoundedCornerShape(3.dp)
        Box(modifier.shadow(10.dp, shape).clip(shape).background(placeholderBrush(item.title))) {
            c(Modifier.fillMaxSize())
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.16f)))),
            )
        }
    }
}

/** v0.7: the quality plaque at the lower-right corner of the centre sleeve only (it fades out as a sleeve leaves the centre). */
@Composable
private fun SleeveBadge(item: RowItem, listState: LazyListState, index: Int, sleeveDp: Dp, topY: Float = 0f) {
    if (item.cover != null) return
    val t = item.artTrack ?: return
    if (t.qualityLabel() == null) return
    Box(
        Modifier
            .offset { IntOffset(0, topY.roundToInt()) }
            .size(sleeveDp)
            .graphicsLayer { alpha = (1f - centerDistance(listState, index) * 4f).coerceIn(0f, 1f) },
        contentAlignment = Alignment.BottomEnd,
    ) {
        HiResBadge(t, Modifier.padding(5.dp), small = true)
    }
}

/** The tracks of a playing-from context when the queue is empty (after a restart): albums and playlists. */
private fun contextTracks(state: AppState, ctx: PlayContext): List<Track> {
    val lib = state.library ?: return emptyList()
    return when (ctx.kind) {
        PlayContext.ALBUM -> ctx.id.toLongOrNull()?.let { lib.albumById[it]?.tracks } ?: emptyList()
        PlayContext.PLAYLIST -> Store.playlist(ctx.id)?.trackIds?.mapNotNull { lib.byId[it] } ?: emptyList()
        else -> emptyList()
    }
}

/**
 * The row of sleeves in the lower panel, laid out by [geo] for its style, keeping the same swipe, fling,
 * snap, tap and long-press behaviour in every style. With a playing-from context it shows only that
 * context's tracks, in queue (play) order.
 *
 * - Gallery Rail: sleeves hang on two fine wires under the rail, each lit by a small brass picture light;
 *   the centre one is larger and brighter, and they all swing very slightly with the swipe.
 * - Velvet Drawer: sleeves rest in velvet slots; the centre one lifts with its record peeking out.
 * - Carousel: sleeves stand on the gold arc, turned away with perspective at the sides, mirrored below.
 * - Shelf and Smoked glass: sleeves stand on the base line with a soft contact shadow (and a faint
 *   reflection on glass); the centre one is larger with its record peeking out.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SleeveRow(
    state: AppState,
    geo: LowerGeo,
    modifier: Modifier = Modifier,
    onSwipeUp: () -> Unit,
) {
    val library = state.library ?: return
    val albums = library.albums
    if (albums.isEmpty()) return
    val skin = LocalSkin.current
    val view = LocalView.current
    val currentAlbumId = state.current?.albumId
    val ctx = state.playContext
    val now = state.now
    // 2.16.0: with nothing queued the row follows the default crate view (Settings): playlists, smart lists, recently
    // added albums, else every album as before. Re-read when the prefs or the store change.
    val prefsVersion by Prefs.version.collectAsState()
    val crate = remember(prefsVersion) { Prefs.crateDefault }
    val storeVersion by Store.version.collectAsState()
    val playlists = remember(crate, storeVersion) {
        if (crate == "PLAYLISTS") Store.playlists().sortedByDescending { it.createdAt } else emptyList()
    }
    val smartLists = remember(crate, storeVersion) {
        // distinctBy: LazyRow keys must be unique (a saved list never shares a preset's id, but a crash is not worth the risk).
        if (crate == "SMART") (Store.smartLists() + SmartEngine.presets + SmartEngine.moodLists).distinctBy { it.id } else emptyList()
    }
    val scope = rememberCoroutineScope()
    val items: List<RowItem> = remember(ctx, albums, now.queueIds, now.playOrder, now.index, currentAlbumId, crate, playlists, smartLists) {
        val queued = if (ctx != null) now.playOrder.mapNotNull { qi -> now.queueIds.getOrNull(qi)?.let { id -> state.track(id)?.let { qi to it } } } else emptyList()
        when {
            ctx != null && queued.isNotEmpty() -> queued.map { (qi, t) ->
                RowItem(
                    key = "q$qi:${t.id}", artId = t.albumId, artTrack = t, title = t.album, playing = qi == now.index,
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        SoundFx.play(SoundFx.Kind.SLIDE)
                        state.controller?.let { c -> if (qi < c.mediaItemCount) c.seekTo(qi, 0L) }
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.menu = MenuTarget(t, null)
                    },
                )
            }
            ctx != null && contextTracks(state, ctx).isNotEmpty() -> {
                val list = contextTracks(state, ctx)
                list.mapIndexed { i, t ->
                    RowItem(
                        key = "c$i:${t.id}", artId = t.albumId, artTrack = t, title = t.album, playing = state.current?.id == t.id,
                        onTap = {
                            view.haptic(HapticFeedbackConstants.CONFIRM)
                            SoundFx.play(SoundFx.Kind.SLIDE)
                            state.play(list, i, ctx)
                        },
                        onLongPress = {
                            view.haptic(HapticFeedbackConstants.LONG_PRESS)
                            state.ui.menu = MenuTarget(t, null)
                        },
                    )
                }
            }
            playlists.isNotEmpty() -> playlists.map { p ->
                val tracks = p.trackIds.mapNotNull { library.byId[it] }
                val first = tracks.firstOrNull()
                RowItem(
                    key = "p${p.id}", artId = first?.albumId, artTrack = first, title = p.name,
                    playing = ctx != null && ctx.kind == PlayContext.PLAYLIST && ctx.id == p.id,
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        if (tracks.isEmpty()) {
                            state.toast("Nothing to play here yet")
                        } else {
                            SoundFx.play(SoundFx.Kind.SLIDE)
                            state.play(tracks, 0, playlistContext(p))
                        }
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.openList(CrateDest.PlaylistAt(p.id))
                    },
                    cover = { m -> PlaylistCover(p, library, m) },
                )
            }
            smartLists.isNotEmpty() -> smartLists.map { l ->
                RowItem(
                    key = "s${l.id}", artId = null, artTrack = null, title = l.name.ifBlank { "Untitled" },
                    playing = ctx != null && ctx.kind == PlayContext.SMART && ctx.id == l.id,
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        scope.launch {
                            val tracks = smartTracksCached(l, library, Store.version.value)
                            if (tracks.isEmpty()) {
                                state.toast("Nothing to play here yet")
                            } else {
                                SoundFx.play(SoundFx.Kind.SLIDE)
                                state.play(tracks, 0, smartContext(l))
                            }
                        }
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.openList(CrateDest.SmartAt(l))
                    },
                    cover = { m -> SmartListCover(l, library, storeVersion, m) },
                )
            }
            else -> (if (crate == "RECENT") library.recentlyAdded.ifEmpty { albums } else albums).map { album ->
                RowItem(
                    key = "a${album.id}", artId = album.id, artTrack = album.tracks.firstOrNull(), title = album.title, playing = album.id == currentAlbumId,
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        SoundFx.play(SoundFx.Kind.SLIDE)
                        // Playing from the full library clears any playing-from context.
                        state.play(album.tracks)
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.menu = MenuTarget(null, album)
                    },
                )
            }
        }
    }
    val currentIndex = items.indexOfFirst { it.playing }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val swipeUp by rememberUpdatedState(onSwipeUp)
    val pal = skin.spec.palette
    val label = skin.accent.shade(0.35f)
    val dens = LocalDensity.current
    val sleeveDp = with(dens) { geo.sleeve.toDp() }
    val rowHDp = with(dens) { geo.rowH.toDp() }
    val sideDp = with(dens) { ((geo.w - geo.sleeve) / 2f).coerceAtLeast(0f).toDp() }
    val spacingDp = with(dens) { geo.spacing.toDp() }
    val swing = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(currentIndex, items.size, ctx) {
        if (currentIndex >= 0) listState.animateScrollToItem(currentIndex)
    }
    if (geo.style == "gallery") PendulumEffect(listState, geo.pitch, swing)

    Box(
        modifier.pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (total < -48f * density) swipeUp() },
            ) { change, dy ->
                total += dy
                change.consume()
            }
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (geo.style == "drawer") DrawerDividers(listState, geo, Modifier.fillMaxSize())
        // v1.0.10: the room's tile (an arch niche) behind every sleeve, moving with the row so each sleeve hangs in its own.
        val tiles = LocalLowerTiles.current
        if (geo.style == "gallery" && tiles.first != null) {
            NicheTiles(listState, geo, tiles.first, tiles.second, state.motion, skin.spec.lower.gallery.tileAspect > 0.1f, pal, Modifier.fillMaxSize())
        } else if (geo.bays && tiles.first != null) {
            // v2.2.0: shelf/glass bays (the Taj's glowing jali), one per sleeve, moving with the row; with the room's dusk.
            NicheTiles(listState, geo, tiles.first, tiles.second, state.motion, false, pal, Modifier.fillMaxSize(), LocalLowerDusk.current.second)
        }
        // v2.4.0: shelf/glass: each sleeve's soft shadow on the wall, cast away from the room's light (behind the row).
        val cast = geo.castShadow
        if (cast != null && (geo.style == "shelf" || geo.style == "glass")) CastShadows(listState, geo, cast, Modifier.fillMaxSize())
        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            contentPadding = PaddingValues(horizontal = sideDp),
            horizontalArrangement = Arrangement.spacedBy(spacingDp),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().height(rowHDp),
        ) {
            itemsIndexed(items, key = { _, row -> row.key }) { index, item ->
                when (geo.style) {
                    "gallery" -> GallerySleeve(item, geo, listState, index, sleeveDp, rowHDp, pal, swing)
                    "drawer" -> DrawerSleeve(item, geo, listState, index, sleeveDp, rowHDp, label)
                    "carousel" -> CarouselSleeve(item, geo, listState, index, sleeveDp, rowHDp)
                    else -> StandingSleeve(item, geo, listState, index, sleeveDp, rowHDp, label)
                }
            }
        }
    }
}

/**
 * Drives the Gallery Rail's pendulum swing from the row's scroll velocity: a damped spring towards a
 * lean of at most [MAX_SWING] degrees while swiping, settling back to rest with a few small swings.
 * Runs only while the row scrolls or a swing is still dying away.
 */
@Composable
private fun PendulumEffect(listState: LazyListState, pitch: Float, swing: MutableFloatState) {
    val vRef = with(LocalDensity.current) { 1400.dp.toPx() }
    LaunchedEffect(listState, pitch, vRef) {
        var theta = 0f
        var omega = 0f
        var vel = 0f
        while (true) {
            snapshotFlow { listState.isScrollInProgress }.first { it }
            var lastPos = listState.firstVisibleItemIndex * pitch + listState.firstVisibleItemScrollOffset
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                if (last == 0L) {
                    last = now
                    continue
                }
                val dt = ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                last = now
                val pos = listState.firstVisibleItemIndex * pitch + listState.firstVisibleItemScrollOffset
                vel += ((pos - lastPos) / dt - vel) * min(1f, dt * 14f)
                lastPos = pos
                val scrolling = listState.isScrollInProgress
                // Sleeves trail the rail: moving left leans their bottoms right (counter-clockwise).
                val target = if (scrolling) -(vel / vRef).coerceIn(-1f, 1f) * MAX_SWING else 0f
                omega += (70f * (target - theta) - 3.2f * omega) * dt
                theta = (theta + omega * dt).coerceIn(-MAX_SWING, MAX_SWING)
                swing.floatValue = theta
                if (!scrolling && abs(theta) < 0.01f && abs(omega) < 0.05f) {
                    theta = 0f
                    omega = 0f
                    vel = 0f
                    swing.floatValue = 0f
                    break
                }
            }
        }
    }
}

/** Shelf and Smoked glass: the sleeve stands on the base line; the centre one is larger with its record out. */
@Composable
private fun StandingSleeve(item: RowItem, geo: LowerGeo, listState: LazyListState, index: Int, sleeveDp: Dp, rowHDp: Dp, label: Color) {
    val art = rememberAlbumArt(item.artId, item.artTrack)
    val px = geo.sleeve
    val reflect = geo.style == "glass"
    // v2.2.0: in bays the row box starts at the bays' top, so the sleeve sits geo.sleeveY lower; every sleeve keeps its size.
    val bays = geo.bays
    val topPx = if (bays) geo.sleeveY.coerceAtLeast(0f) else 0f
    val topDp = with(LocalDensity.current) { topPx.toDp() }
    val pivotY = ((topPx + px) / geo.rowH).coerceIn(0.5f, 1f)
    val extraDp = (rowHDp - topDp - sleeveDp).coerceAtLeast(0.dp)
    Box(
        Modifier
            .width(sleeveDp)
            .height(rowHDp)
            .graphicsLayer {
                val d = centerDistance(listState, index)
                transformOrigin = TransformOrigin(0.5f, pivotY)
                val s = if (bays) 1f else 1f - 0.3f * d
                scaleX = s
                scaleY = s
                alpha = if (bays) 1f else 1f - 0.25f * d
            }
            .tapAndHold(item.onTap, item.onLongPress)
            .padding(top = topDp),
    ) {
        // Soft contact shadow where the sleeve meets the surface.
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val w = size.width
                val contact = Brush.radialGradient(
                    listOf(Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.25f), Color.Transparent),
                    Offset(w / 2f, px),
                    w * 0.62f,
                )
                val topLeft = Offset(-w * 0.08f, px - px * 0.05f)
                val ovalSize = Size(w * 1.16f, px * 0.13f)
                onDrawBehind { drawOval(contact, topLeft = topLeft, size = ovalSize) }
            },
        )
        Spacer(
            Modifier
                .size(sleeveDp)
                .graphicsLayer {
                    val d = centerDistance(listState, index)
                    translationX = px * 0.34f * (1f - d)
                    alpha = 1f - d
                }
                .miniRecord(art, label),
        )
        RowArt(item, Modifier.size(sleeveDp))
        if (reflect && extraDp > 0.dp) {
            Spacer(
                Modifier
                    .offset { IntOffset(0, px.roundToInt()) }
                    .size(width = sleeveDp, height = extraDp)
                    .reflection(art, item.title, px, 0.26f),
            )
        }
        SleeveBadge(item, listState, index, sleeveDp)
        if (item.playing) PlayingDot(Modifier.align(Alignment.TopEnd))
    }
}

/**
 * Gallery Rail: the sleeve hangs below the rail on two 1 px wires from small hooks to its top corners,
 * under a slim brass picture light whose warm pool lights the wall over the sleeve's top half. The centre
 * one is 12% larger with a brighter light and a soft drop shadow; all swing by [swing] degrees about the rail.
 */
@Composable
private fun GallerySleeve(
    item: RowItem,
    geo: LowerGeo,
    listState: LazyListState,
    index: Int,
    sleeveDp: Dp,
    rowHDp: Dp,
    pal: Palette,
    swing: MutableFloatState,
) {
    val s = geo.sleeve
    val railY = geo.lineY - geo.rowTop
    val topY = geo.sleeveY
    val originY = (railY / geo.rowH).coerceIn(0f, 1f)
    val tiledBay = LocalLowerTiles.current.first != null
    Box(
        Modifier
            .width(sleeveDp)
            .height(rowHDp)
            .drawWithCache {
                val w = size.width
                val cx = w / 2f
                val dp = density
                // The pool of light on the wall, an ellipse over the sleeve's top half.
                val poolC = Offset(cx, topY + s * 0.08f)
                val poolR = s * 0.8f
                val pool = Brush.radialGradient(
                    listOf(pal.glow.copy(alpha = 0.26f), pal.glow.copy(alpha = 0.09f), Color.Transparent),
                    poolC, poolR,
                )
                // The picture light: a clamp on the rail, a slim arm and a hood about 18% of the sleeve wide.
                val hw0 = s * 0.075f
                val hw1 = s * 0.09f
                val hy0 = railY + s * 0.022f
                val hy1 = railY + s * 0.064f
                val hood = Path().apply {
                    moveTo(cx - hw0, hy0)
                    lineTo(cx + hw0, hy0)
                    lineTo(cx + hw1, hy1)
                    lineTo(cx - hw1, hy1)
                    close()
                }
                val brass = Brush.horizontalGradient(
                    listOf(pal.accent.shade(0.45f), pal.accentBright, pal.accent, pal.accent.shade(0.4f)),
                    cx - hw1, cx + hw1,
                )
                val hoodTop = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent), cx - hw0, cx + hw0)
                val lip = Brush.horizontalGradient(listOf(Color.Transparent, pal.glow, Color.Transparent), cx - hw1, cx + hw1)
                val cone = Path().apply {
                    moveTo(cx - hw1 * 0.9f, hy1)
                    lineTo(cx + hw1 * 0.9f, hy1)
                    lineTo(cx + s * 0.5f, topY + s * 0.02f)
                    lineTo(cx - s * 0.5f, topY + s * 0.02f)
                    close()
                }
                val coneBrush = Brush.verticalGradient(listOf(pal.glow.copy(alpha = 0.10f), pal.glow.copy(alpha = 0.02f)), hy1, topY)
                val armW = max(1f, 1.2f * dp)
                val armTop = Offset(cx - armW / 2f, railY - 2f * dp)
                val armSize = Size(armW, hy0 - railY + 2f * dp)
                val knobH = max(4f * dp, s * 0.045f)
                val knobTopLeft = Offset(cx - s * 0.022f, railY - knobH / 2f)
                val knobSize = Size(s * 0.044f, knobH)
                val knobR = CornerRadius(knobH * 0.3f)
                val lipW = max(1f, 1.4f * dp)
                val lipA = Offset(cx - hw1 * 0.92f, hy1)
                val lipB = Offset(cx + hw1 * 0.92f, hy1)
                onDrawWithContent {
                    // v1.0.10: in a tiled colonnade the sleeve hangs free in its arch (no picture light on a rail).
                    if (tiledBay) {
                        drawContent()
                        return@onDrawWithContent
                    }
                    val lit = 1f - centerDistance(listState, index)
                    val glowA = 0.55f + 0.45f * lit
                    withTransform({ scale(1f, 0.6f, poolC) }) { drawCircle(pool, poolR, poolC, alpha = glowA) }
                    drawPath(cone, coneBrush, alpha = glowA)
                    drawContent()
                    drawRect(brass, armTop, armSize)
                    drawRoundRect(brass, knobTopLeft, knobSize, knobR)
                    drawPath(hood, brass)
                    drawLine(hoodTop, Offset(cx - hw0, hy0 + 0.5f), Offset(cx + hw0, hy0 + 0.5f), 1f)
                    drawLine(lip, lipA, lipB, lipW, alpha = 0.5f + 0.5f * lit)
                }
            }
            .tapAndHold(item.onTap, item.onLongPress),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val d = centerDistance(listState, index)
                    val sc = 1f + 0.12f * (1f - d)
                    transformOrigin = TransformOrigin(0.5f, originY)
                    scaleX = sc
                    scaleY = sc
                    rotationZ = swing.floatValue
                }
                .drawWithCache {
                    val w = size.width
                    val cx = w / 2f
                    val wire = Brush.verticalGradient(listOf(pal.accentBright.copy(alpha = 0.95f), pal.accent.copy(alpha = 0.85f)), railY, topY)
                    val hookL = Offset(cx - s * 0.36f, railY)
                    val hookR = Offset(cx + s * 0.36f, railY)
                    val cornerL = Offset(cx - s / 2f + 1f, topY + 1f)
                    val cornerR = Offset(cx + s / 2f - 1f, topY + 1f)
                    val hookRad = max(1.5f, s * 0.012f)
                    val shadowOff = Offset(s * 0.02f, s * 0.045f)
                    onDrawBehind {
                        val lit = 1f - centerDistance(listState, index)
                        // A soft drop shadow on the wall, layered to stay blur-free; stronger for the centre.
                        val a = 0.05f + 0.09f * lit
                        for (i in 0 until 4) {
                            val g = s * (0.012f + 0.022f * i)
                            drawRoundRect(
                                Color.Black,
                                topLeft = Offset(cx - s / 2f - g + shadowOff.x, topY - g + shadowOff.y),
                                size = Size(s + 2f * g, s + 2f * g),
                                cornerRadius = CornerRadius(g + 2f),
                                alpha = a * (1f - 0.2f * i),
                            )
                        }
                        drawLine(wire, hookL, cornerL, 1f)
                        drawLine(wire, hookR, cornerR, 1f)
                        drawCircle(pal.accentBright, hookRad, hookL)
                        drawCircle(pal.accentBright, hookRad, hookR)
                    }
                },
        ) {
            RowArt(item, Modifier.offset { IntOffset(0, topY.roundToInt()) }.size(sleeveDp))
            // The light falls warm on the sleeve's top half too.
            Spacer(
                Modifier
                    .offset { IntOffset(0, topY.roundToInt()) }
                    .size(sleeveDp)
                    .drawWithCache {
                        val washH = size.height * 0.55f
                        val wash = Brush.verticalGradient(listOf(pal.glow.copy(alpha = 0.14f), Color.Transparent), 0f, washH)
                        val washSize = Size(size.width, washH)
                        onDrawBehind {
                            drawRect(wash, size = washSize, alpha = 0.35f + 0.65f * (1f - centerDistance(listState, index)))
                        }
                    },
            )
            SleeveBadge(item, listState, index, sleeveDp, topY)
            if (item.playing) PlayingDot(Modifier.offset { IntOffset((s - 10f * density).roundToInt(), topY.roundToInt()) })
        }
    }
}

/**
 * Velvet Drawer: the sleeve rests in its velvet slot with a soft inset shadow under its bottom edge; the
 * centre one lifts (1.1x, with a stronger shadow) and its record peeks out about 25% to the right.
 */
@Composable
private fun DrawerSleeve(item: RowItem, geo: LowerGeo, listState: LazyListState, index: Int, sleeveDp: Dp, rowHDp: Dp, label: Color) {
    val art = rememberAlbumArt(item.artId, item.artTrack)
    val s = geo.sleeve
    val topY = geo.sleeveY
    val bottomY = topY + s
    val originY = (bottomY / geo.rowH).coerceIn(0f, 1f)
    Box(
        Modifier
            .width(sleeveDp)
            .height(rowHDp)
            .drawWithCache {
                val w = size.width
                val inset = Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.6f), Color.Black.copy(alpha = 0.22f), Color.Transparent),
                    bottomY - s * 0.015f, bottomY + s * 0.07f,
                )
                val insetTopLeft = Offset(-s * 0.03f, bottomY - s * 0.015f)
                val insetSize = Size(w + s * 0.06f, s * 0.085f)
                val liftC = Offset(w / 2f, bottomY)
                val lift = Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent), liftC, s * 0.72f)
                onDrawBehind {
                    val lit = 1f - centerDistance(listState, index)
                    drawRect(inset, insetTopLeft, insetSize)
                    if (lit > 0.01f) {
                        withTransform({ scale(1f, 0.2f, liftC) }) { drawCircle(lift, s * 0.72f, liftC, alpha = lit) }
                    }
                }
            }
            .tapAndHold(item.onTap, item.onLongPress),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val lit = 1f - centerDistance(listState, index)
                    val sc = 1f + 0.1f * lit
                    transformOrigin = TransformOrigin(0.5f, originY)
                    scaleX = sc
                    scaleY = sc
                    translationY = -s * 0.035f * lit
                },
        ) {
            Spacer(
                Modifier
                    .offset { IntOffset(0, topY.roundToInt()) }
                    .size(sleeveDp)
                    .graphicsLayer {
                        val lit = 1f - centerDistance(listState, index)
                        translationX = s * 0.25f * lit
                        alpha = lit
                    }
                    .miniRecord(art, label),
            )
            RowArt(item, Modifier.offset { IntOffset(0, topY.roundToInt()) }.size(sleeveDp))
            SleeveBadge(item, listState, index, sleeveDp, topY)
            if (item.playing) PlayingDot(Modifier.offset { IntOffset((s - 10f * density).roundToInt(), topY.roundToInt()) })
        }
    }
}

/**
 * Carousel: the sleeve stands on the gold arc. The centre one faces forward; the others turn about Y
 * with perspective (up to 28 degrees), smaller and dimmer, with a mirror reflection below the base.
 */
@Composable
private fun CarouselSleeve(item: RowItem, geo: LowerGeo, listState: LazyListState, index: Int, sleeveDp: Dp, rowHDp: Dp) {
    val art = rememberAlbumArt(item.artId, item.artTrack)
    val s = geo.sleeve
    val pitch = geo.pitch
    val base0 = geo.lineY
    val originY = (s / geo.rowH).coerceIn(0.5f, 1f)
    val camera = (s * 5f / 72f).coerceIn(4f, 64f)
    val extraDp = (rowHDp - sleeveDp).coerceAtLeast(0.dp)
    Box(
        Modifier
            .width(sleeveDp)
            .height(rowHDp)
            .graphicsLayer {
                val o = centerOffset(listState, index, pitch)
                val a = min(abs(o), 2.2f)
                val sc = 1f - 0.12f * a
                transformOrigin = TransformOrigin(0.5f, originY)
                cameraDistance = camera
                rotationY = (o * 24f).coerceIn(-28f, 28f)
                scaleX = sc
                scaleY = sc
                // The base follows the arc; never let a side sleeve rise into the title band.
                var dy = geo.arcY(geo.w / 2f + o * pitch) - base0
                val top = base0 + dy - s * sc
                if (top < geo.minTop) dy += geo.minTop - top
                translationY = dy
            }
            .tapAndHold(item.onTap, item.onLongPress),
    ) {
        RowArt(
            item,
            Modifier
                .size(sleeveDp)
                .drawWithContent {
                    drawContent()
                    val a = min(abs(centerOffset(listState, index, pitch)), 1.5f)
                    if (a > 0.01f) drawRoundRect(Color.Black, cornerRadius = CornerRadius(3.dp.toPx()), alpha = 0.24f * a)
                },
        )
        if (extraDp > 0.dp) {
            Spacer(
                Modifier
                    .offset { IntOffset(0, s.roundToInt()) }
                    .size(width = sleeveDp, height = extraDp)
                    .reflection(art, item.title, s, 0.25f),
            )
        }
        SleeveBadge(item, listState, index, sleeveDp)
        if (item.playing) PlayingDot(Modifier.align(Alignment.TopEnd))
    }
}

/**
 * Velvet Drawer: thin velvet slot dividers between the sleeves (darker bands with a soft highlight edge),
 * moving with the row and continuing as empty slots past its ends. One brush, translated per divider.
 */
@Composable
private fun DrawerDividers(listState: LazyListState, geo: LowerGeo, modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val ft = geo.floorTop - geo.rowTop
            val fb = geo.floorBottom - geo.rowTop
            val bandW = max(geo.spacing * 0.55f, 3f * density)
            val band = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.3f to Color.Black.copy(alpha = 0.5f),
                0.7f to Color.Black.copy(alpha = 0.62f),
                0.85f to Color.White.copy(alpha = 0.10f),
                1f to Color.Transparent,
                startX = 0f,
                endX = bandW,
            )
            val bandSize = Size(bandW, (fb - ft).coerceAtLeast(1f))
            val pitch = geo.pitch.coerceAtLeast(1f)
            val half = geo.spacing / 2f
            onDrawBehind {
                val info = listState.layoutInfo
                val items = info.visibleItemsInfo
                if (items.isEmpty()) return@onDrawBehind
                val start = info.viewportStartOffset
                // A divider in the gap before every visible sleeve, and after the last one.
                for (i in items.indices) {
                    val x = items[i].offset - start - half
                    translate(x - bandW / 2f, ft) { drawRect(band, size = bandSize) }
                }
                val first = items[0].offset - start - half
                val lastItem = items[items.size - 1]
                val last = lastItem.offset + lastItem.size - start + half
                translate(last - bandW / 2f, ft) { drawRect(band, size = bandSize) }
                // Empty slots beyond the ends of the row.
                var x = first - pitch
                while (x > -bandW) {
                    translate(x - bandW / 2f, ft) { drawRect(band, size = bandSize) }
                    x -= pitch
                }
                x = last + pitch
                while (x < size.width + bandW) {
                    translate(x - bandW / 2f, ft) { drawRect(band, size = bandSize) }
                    x += pitch
                }
            }
        },
    )
}

/**
 * v2.4.0: the shelf's cast shadows: for every visible sleeve, a soft quadrilateral on the wall behind it, its foot on
 * the sleeve's foot and its top leaning away from the light by [CastShadow.skew] plus [CastShadow.lean] times the
 * sleeve's distance from the light, so the shadows swing as the row slides. It follows each sleeve's size and fade
 * exactly as [StandingSleeve] draws them, darkest at the foot. Blurred once as a layer (no per-shadow blur).
 */
@Composable
private fun CastShadows(listState: LazyListState, geo: LowerGeo, cast: com.ondelune.player.skin.CastShadow, modifier: Modifier) {
    val path = remember { Path() }
    // The layer reaches above the row by as much as the tallest shadow plus its blur, so nothing is cut flat.
    val padTop = run {
        val px = geo.sleeve
        val base = (if (geo.bays) geo.sleeveY.coerceAtLeast(0f) else 0f) + px
        (px * cast.height - base).coerceAtLeast(0f) + px * cast.blur * 3f
    }.roundToInt()
    Spacer(
        modifier
            .layout { measurable, constraints ->
                val h = if (constraints.hasBoundedHeight) constraints.maxHeight + padTop else constraints.minHeight + padTop
                val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, -padTop) }
            }
            .graphicsLayer {
                val r = (geo.sleeve * cast.blur).coerceAtLeast(0f)
                renderEffect = if (r > 0.5f) BlurEffect(r, r, TileMode.Decal) else null
                clip = false
            }
            .drawWithCache {
                val px = geo.sleeve
                // Row coordinates shifted down by the layer's extra top.
                val base = (if (geo.bays) geo.sleeveY.coerceAtLeast(0f) else 0f) + px + padTop
                val tint = Color(cast.color)
                val lightX = cast.lightX * geo.w
                onDrawBehind {
                    if (px <= 0f) return@onDrawBehind
                    val info = listState.layoutInfo
                    val items = info.visibleItemsInfo
                    if (items.isEmpty()) return@onDrawBehind
                    val start = info.viewportStartOffset
                    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                    for (it in items) {
                        if (it.size <= 0) continue
                        val cxL = it.offset + it.size / 2f
                        val d = (abs(cxL - center) / it.size.toFloat()).coerceIn(0f, 1f)
                        val k = if (geo.bays) 1f else 1f - 0.3f * d
                        val a = if (geo.bays) 1f else 1f - 0.25f * d
                        val w = px * k
                        val cx = cxL - start
                        val off = w * (cast.skew + cast.lean * (cx - lightX) / geo.w.coerceAtLeast(1f))
                        val top = base - w * cast.height
                        path.rewind()
                        path.moveTo(cx - w / 2f, base)
                        path.lineTo(cx + w / 2f, base)
                        path.lineTo(cx + w / 2f + off, top)
                        path.lineTo(cx - w / 2f + off, top)
                        path.close()
                        val alpha = (cast.strength * a).coerceIn(0f, 1f)
                        drawPath(
                            path,
                            Brush.verticalGradient(
                                listOf(tint.copy(alpha = alpha), tint.copy(alpha = alpha * cast.topFade)),
                                startY = base,
                                endY = top,
                            ),
                        )
                    }
                }
            },
    )
}
