package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Track
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.store.Store
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** 0 when the item sits in the middle of the row, 1 when it is a full item away or more. */
fun centerDistance(state: LazyListState, index: Int): Float {
    val info = state.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return 1f
    if (item.size <= 0) return 1f
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    return (abs(item.offset + item.size / 2f - center) / item.size.toFloat()).coerceIn(0f, 1f)
}

/** A small top-down record with the label art, for sleeves. */
fun DrawScope.drawMiniRecord(center: Offset, r: Float, art: ImageBitmap?, label: Color) {
    drawCircle(Color.Black.copy(alpha = 0.45f), r * 1.02f, center + Offset(r * 0.03f, r * 0.05f))
    drawCircle(Brush.radialGradient(listOf(Color(0xFF1C1C1F), Color(0xFF070708)), center, r), r, center)
    for (i in 0 until 8) drawCircle(Color.White.copy(alpha = 0.04f), r * (0.45f + 0.065f * i), center, style = Stroke(1f))
    drawCircle(Color.White.copy(alpha = 0.10f), r, center, style = Stroke(1.2f))
    val lr = r * 0.34f
    if (art != null && art.isAlive()) {
        val side = min(art.width, art.height)
        clipPath(Path().apply { addOval(Rect(center, lr)) }) {
            drawImage(
                art,
                srcOffset = IntOffset((art.width - side) / 2, (art.height - side) / 2),
                srcSize = IntSize(side, side),
                dstOffset = IntOffset((center.x - lr).roundToInt(), (center.y - lr).roundToInt()),
                dstSize = IntSize((lr * 2).roundToInt(), (lr * 2).roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
    } else {
        drawCircle(label, lr, center)
    }
    drawCircle(Color(0xFFCFCFD4), r * 0.025f, center)
}

/**
 * The row of sleeves in the lower panel; the centred one is larger with its record peeking out.
 *
 * Standing styles ("shelf", "tabletop", "glass"): every item is [sleeve] tall plus [extra] below the
 * baseline, where a soft contact shadow and (when [reflect]) a faint mirrored reflection are drawn.
 * Crate style: sleeves sink by their distance from the centre; the caller clips the row at the rim.
 */
/** One sleeve in the row: an album from the library, or a queued track of the playing-from context. */
private class RowItem(
    val key: String,
    val artId: Long,
    val artTrack: Track?,
    val title: String,
    val playing: Boolean,
    val onTap: () -> Unit,
    val onLongPress: () -> Unit,
)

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
 * The row of sleeves in the lower panel; the centred one is larger with its record peeking out.
 * With a playing-from context it shows only that context's tracks, in queue (play) order.
 *
 * Standing styles ("shelf", "tabletop", "glass"): every item is [sleeve] tall plus [extra] below the
 * baseline, where a soft contact shadow and (when [reflect]) a faint mirrored reflection are drawn.
 * Crate style: sleeves sink by their distance from the centre; the caller clips the row at the rim.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SleeveRow(
    state: AppState,
    style: String,
    sleeve: Dp,
    extra: Dp,
    reflect: Boolean,
    modifier: Modifier = Modifier,
    onSwipeUp: () -> Unit,
) {
    val library = state.library ?: return
    val albums = library.albums
    if (albums.isEmpty()) return
    val skin = LocalSkin.current
    val view = LocalView.current
    val crate = style == "crate"
    val currentAlbumId = state.current?.albumId
    val ctx = state.playContext
    val now = state.now
    val items: List<RowItem> = remember(ctx, albums, now.queueIds, now.playOrder, now.index, currentAlbumId) {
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
            else -> albums.map { album ->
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

    LaunchedEffect(currentIndex, items.size, ctx) {
        if (currentIndex >= 0) listState.animateScrollToItem(currentIndex)
    }

    BoxWithConstraints(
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
        val side = ((maxWidth - sleeve) / 2).coerceAtLeast(0.dp)
        val itemH = if (crate) sleeve else sleeve + extra
        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            contentPadding = PaddingValues(horizontal = side),
            horizontalArrangement = Arrangement.spacedBy(sleeve * (if (crate) 0.04f else 0.12f)),
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().height(itemH),
        ) {
            itemsIndexed(items, key = { _, row -> row.key }) { index, item ->
                RowSleeve(
                    artId = item.artId,
                    artTrack = item.artTrack,
                    title = item.title,
                    sleeve = sleeve,
                    extra = if (crate) 0.dp else extra,
                    crate = crate,
                    reflect = reflect && !crate,
                    listState = listState,
                    index = index,
                    playing = item.playing,
                    motion = state.motion,
                    onTap = item.onTap,
                    onLongPress = item.onLongPress,
                    label = skin.accent.shade(0.35f),
                )
            }
        }
    }
}

@Composable
private fun RowSleeve(
    artId: Long,
    artTrack: Track?,
    title: String,
    sleeve: Dp,
    extra: Dp,
    crate: Boolean,
    reflect: Boolean,
    listState: LazyListState,
    index: Int,
    playing: Boolean,
    motion: DeckMotion,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    label: Color,
) {
    val first = artTrack
    val art = rememberAlbumArt(artId, first)
    val density = LocalDensity.current
    val px = with(density) { sleeve.toPx() }
    val total = sleeve + extra
    val pivotY = if (crate) 1f else (sleeve / total).coerceIn(0.5f, 1f)
    Box(
        Modifier
            .width(sleeve)
            .height(total)
            .graphicsLayer {
                val d = centerDistance(listState, index)
                transformOrigin = TransformOrigin(0.5f, pivotY)
                // Sleeve swap: the next sleeve lifts slightly while its record slides out.
                val lift = if (playing) motion.change.pose.sleeveLift * motion.change.t.let { if (it < 1f) 1f else 0f } else 0f
                if (crate) {
                    // Seen slightly from above: the centre sleeve is lifted above the rim, the others sink behind it.
                    val s = 1f - 0.12f * d
                    scaleX = s
                    scaleY = s * 0.94f
                    translationY = px * 0.56f * d - px * 0.08f * lift
                    alpha = 1f - 0.15f * d
                } else {
                    val s = 1f - 0.3f * d
                    scaleX = s
                    scaleY = s
                    translationY = -px * 0.08f * lift
                    alpha = 1f - 0.25f * d
                }
            }
            .tapAndHold(onTap, onLongPress),
    ) {
        if (!crate) {
            // Soft contact shadow where the sleeve meets the surface.
            Canvas(Modifier.fillMaxSize()) {
                val baseY = px
                val w = this.size.width
                drawOval(
                    Brush.radialGradient(
                        listOf(Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.25f), Color.Transparent),
                        Offset(w / 2f, baseY),
                        w * 0.62f,
                    ),
                    topLeft = Offset(-w * 0.08f, baseY - px * 0.05f),
                    size = Size(w * 1.16f, px * 0.13f),
                )
            }
            Canvas(
                Modifier
                    .size(sleeve)
                    .graphicsLayer {
                        val d = centerDistance(listState, index)
                        translationX = px * 0.34f * (1f - d)
                        alpha = 1f - d
                    },
            ) {
                drawMiniRecord(Offset(this.size.width / 2f, this.size.height / 2f), this.size.minDimension * 0.47f, art, label)
            }
        }
        ArtSleeve(artId, first, title, Modifier.size(sleeve))
        if (crate) {
            // The card-stock edge seen from above.
            Canvas(Modifier.size(sleeve)) {
                drawLine(Color.White.copy(alpha = 0.22f), Offset(0f, 0.5f), Offset(this.size.width, 0.5f), 1.4f)
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black.copy(alpha = 0.45f)), this.size.height * 0.45f, this.size.height),
                    topLeft = Offset(0f, this.size.height * 0.45f),
                    size = Size(this.size.width, this.size.height * 0.55f),
                )
            }
        }
        if (reflect && extra > 0.dp) {
            val seed = title
            Canvas(
                Modifier
                    .offset(y = sleeve)
                    .size(width = sleeve, height = extra)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
            ) {
                val w = this.size.width
                val img = art
                withTransform({ scale(1f, -1f, Offset(w / 2f, 0f)) }) {
                    if (img != null && img.isAlive()) {
                        drawImage(
                            img,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(img.width, img.height),
                            dstOffset = IntOffset(0, -px.roundToInt()),
                            dstSize = IntSize(w.roundToInt(), px.roundToInt()),
                            filterQuality = FilterQuality.Low,
                        )
                    } else {
                        drawRect(placeholderBrush(seed), topLeft = Offset(0f, -px), size = Size(w, px))
                    }
                }
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.26f), Color.Transparent), 0f, this.size.height),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        if (playing) {
            Canvas(Modifier.size(10.dp).align(Alignment.TopEnd)) {
                drawCircle(Color(0xFFFFD27A), this.size.minDimension / 3)
            }
        }
    }
}

/** Static preview sleeves for the onboarding shelf cards (no library needed). */
fun DrawScope.drawPreviewSleeves(style: String, baseY: Float, palette: List<Color>) {
    val crate = style == "crate"
    val w = size.width
    val n = 5
    val sleeve = if (crate) (baseY * 0.72f) else (baseY * 0.62f)
    val gap = sleeve * 0.16f
    val totalW = n * sleeve + (n - 1) * gap
    val x0 = (w - totalW) / 2f
    for (i in 0 until n) {
        val d = abs(i - n / 2).toFloat().coerceAtMost(1f)
        val s = if (crate) 1f - 0.12f * d else 1f - 0.3f * d
        val sw = sleeve * s
        val cx = x0 + i * (sleeve + gap) + sleeve / 2f
        val top = if (crate) baseY - sw * (0.82f - 0.56f * d) else baseY - sw
        val col = palette[i % palette.size]
        if (!crate) {
            drawOval(
                Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent), Offset(cx, baseY), sw * 0.62f),
                topLeft = Offset(cx - sw * 0.58f, baseY - sw * 0.05f),
                size = Size(sw * 1.16f, sw * 0.13f),
            )
            if (i == n / 2) {
                val r = sw * 0.47f
                val rc = Offset(cx + sw * 0.34f, top + sw / 2f)
                drawCircle(Color(0xFF0B0B0D), r, rc)
                drawCircle(Color.White.copy(alpha = 0.08f), r, rc, style = Stroke(1f))
                drawCircle(col.shade(0.6f), r * 0.34f, rc)
            }
        }
        val bottom = if (crate) baseY else baseY
        val h = if (crate) (bottom - top).coerceAtLeast(0f) else sw
        drawRect(Brush.linearGradient(listOf(col, col.shade(0.45f)), Offset(cx - sw / 2, top), Offset(cx + sw / 2, top + sw)), Offset(cx - sw / 2, top), Size(sw, h))
        drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.12f), Color.Transparent)), Offset(cx - sw / 2, top), Size(sw, h))
        if (style == "tabletop" || style == "glass") {
            drawRect(
                Brush.verticalGradient(listOf(col.copy(alpha = 0.22f), Color.Transparent), baseY, baseY + sw * 0.28f),
                Offset(cx - sw / 2, baseY),
                Size(sw, sw * 0.28f),
            )
        }
    }
}
