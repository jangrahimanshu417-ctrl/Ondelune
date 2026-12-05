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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Album
import com.ondelune.player.library.rememberAlbumArt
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
    if (art != null) {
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

/** The horizontal row of sleeves under the deck; the centred one is larger with its record peeking out. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SleeveRow(
    state: AppState,
    modifier: Modifier = Modifier,
    onSwipeUp: () -> Unit,
) {
    val library = state.library ?: return
    val albums = library.albums
    if (albums.isEmpty()) return
    val skin = LocalSkin.current
    val view = LocalView.current
    val currentAlbumId = state.current?.albumId
    val startIndex = remember(albums) { albums.indexOfFirst { it.id == currentAlbumId }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)

    LaunchedEffect(currentAlbumId, albums) {
        val i = albums.indexOfFirst { it.id == currentAlbumId }
        if (i >= 0) listState.animateScrollToItem(i)
    }

    BoxWithConstraints(
        modifier.pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (total < -48f * density) onSwipeUp() },
            ) { change, dy ->
                total += dy
                change.consume()
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        val item = min(maxHeight.value * 0.86f, maxWidth.value * 0.30f).dp
        val side = ((maxWidth - item) / 2).coerceAtLeast(0.dp)
        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            contentPadding = PaddingValues(horizontal = side),
            horizontalArrangement = Arrangement.spacedBy(item * 0.12f),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(albums, key = { _, a -> a.id }) { index, album ->
                RowSleeve(
                    album = album,
                    size = item,
                    listState = listState,
                    index = index,
                    playing = album.id == currentAlbumId,
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        SoundFx.play(SoundFx.Kind.SLIDE)
                        state.play(album.tracks)
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.menu = MenuTarget(null, album)
                    },
                    label = skin.accent.shade(0.35f),
                )
            }
        }
    }
}

@Composable
private fun RowSleeve(
    album: Album,
    size: Dp,
    listState: LazyListState,
    index: Int,
    playing: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    label: Color,
) {
    val first = album.tracks.firstOrNull()
    val art = rememberAlbumArt(album.id, first)
    val px = with(LocalDensity.current) { size.toPx() }
    Box(
        Modifier
            .size(size)
            .graphicsLayer {
                val d = centerDistance(listState, index)
                val s = 1f - 0.3f * d
                scaleX = s
                scaleY = s
                alpha = 1f - 0.25f * d
            }
            .tapAndHold(onTap, onLongPress),
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val d = centerDistance(listState, index)
                    translationX = px * 0.34f * (1f - d)
                    alpha = 1f - d
                },
        ) {
            drawMiniRecord(Offset(this.size.width / 2f, this.size.height / 2f), this.size.minDimension * 0.47f, art, label)
        }
        ArtSleeve(album.id, first, album.title, Modifier.fillMaxSize())
        if (playing) {
            Canvas(Modifier.size(10.dp).align(Alignment.TopEnd)) {
                drawCircle(Color(0xFFFFD27A), this.size.minDimension / 3)
            }
        }
    }
}
