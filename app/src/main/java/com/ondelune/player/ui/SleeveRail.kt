package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.Album
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.library.rememberAlbumArt
import kotlin.math.abs

enum class RailMode(val label: String) { ALBUMS("Albums"), TRACKS("Tracks") }

/** 0 when the item sits in the middle of the rail, 1 when it is a full item away or more. */
private fun centerDistance(state: LazyListState, index: Int): Float {
    val info = state.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return 1f
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    return (abs(item.offset + item.size / 2f - center) / item.size.toFloat()).coerceIn(0f, 1f)
}

@Composable
fun SleeveRail(
    library: Library,
    skin: Skin,
    mode: RailMode,
    onModeChange: (RailMode) -> Unit,
    playingAlbumId: Long?,
    onPlayAlbum: (Album) -> Unit,
    onPeekAlbum: (Album) -> Unit,
    onPlayTrack: (List<Track>, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RailMode.entries.forEach { m ->
                Pill(m.label, skin, selected = m == mode) { onModeChange(m) }
            }
        }
        Spacer(Modifier.height(6.dp))
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val itemSize = min(maxHeight - 52.dp, 210.dp).coerceAtLeast(84.dp)
            val sidePad = ((maxWidth - itemSize) / 2).coerceAtLeast(0.dp)
            when (mode) {
                RailMode.ALBUMS -> AlbumRail(library.albums, skin, itemSize, sidePad, playingAlbumId, onPlayAlbum, onPeekAlbum)
                RailMode.TRACKS -> TrackRail(library.tracks, skin, itemSize, sidePad, onPlayTrack)
            }
        }
    }
}

@Composable
private fun AlbumRail(
    albums: List<Album>,
    skin: Skin,
    itemSize: Dp,
    sidePad: Dp,
    playingAlbumId: Long?,
    onPlayAlbum: (Album) -> Unit,
    onPeekAlbum: (Album) -> Unit,
) {
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = albums.indexOfFirst { it.id == playingAlbumId }.coerceAtLeast(0),
    )
    val centered by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - center) }?.index ?: 0
        }
    }
    val view = LocalView.current
    LaunchedEffect(centered) { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = state),
            contentPadding = PaddingValues(horizontal = sidePad),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(itemSize + 24.dp),
        ) {
            itemsIndexed(albums, key = { _, a -> a.id }) { index, album ->
                Sleeve(
                    album = album,
                    skin = skin,
                    size = itemSize,
                    state = state,
                    index = index,
                    playing = album.id == playingAlbumId,
                    onTap = { onPlayAlbum(album) },
                    onLongPress = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onPeekAlbum(album)
                    },
                )
            }
        }
        val current = albums.getOrNull(centered)
        if (current != null) {
            Text(
                current.title,
                color = skin.text,
                fontFamily = FontFamily.Serif,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
            Text(
                "${current.artist} · ${current.tracks.size} tracks",
                color = skin.textMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
        }
    }
}

@Composable
private fun Sleeve(
    album: Album,
    skin: Skin,
    size: Dp,
    state: LazyListState,
    index: Int,
    playing: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val art = rememberAlbumArt(album.id, album.tracks.firstOrNull()?.uri)
    val sizePx = with(LocalDensity.current) { size.toPx() }
    Box(
        Modifier
            .size(size)
            .graphicsLayer {
                val d = centerDistance(state, index)
                val s = 1f - 0.14f * d
                scaleX = s
                scaleY = s
                translationY = -12.dp.toPx() * (1f - d)
                alpha = 1f - 0.4f * d
            }
            .pointerInput(album.id) {
                detectTapGestures(onTap = { onTap() }, onLongPress = { onLongPress() })
            },
    ) {
        // Vinyl sliding out of the sleeve when centred
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val d = centerDistance(state, index)
                    translationX = sizePx * 0.30f * (1f - d)
                    rotationZ = 40f * (1f - d)
                },
        ) {
            drawVinyl(
                center = Offset(this.size.width / 2f, this.size.height / 2f),
                radius = this.size.minDimension * 0.47f,
                rotation = 0f,
                art = art,
                labelColor = skin.label,
                accent = skin.accent,
                sheenAngle = 30f,
                detailed = false,
                shadow = true,
            )
        }
        SleeveCover(album.title, art, Modifier.fillMaxSize())
        if (playing) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(10.dp)
                    .shadow(6.dp, RoundedCornerShape(50), ambientColor = skin.accent, spotColor = skin.accent)
                    .clip(RoundedCornerShape(50))
                    .background(skin.accent),
            )
        }
    }
}

@Composable
fun SleeveCover(title: String, art: androidx.compose.ui.graphics.ImageBitmap?, modifier: Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier
            .shadow(14.dp, shape)
            .clip(shape)
            .background(placeholderBrush(title)),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (art != null) {
            Image(art, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                title,
                color = Color.White.copy(alpha = 0.9f),
                fontFamily = FontFamily.Serif,
                fontSize = 14.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(10.dp),
            )
        }
        // Card-stock edge light
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.Black.copy(alpha = 0.18f)),
                    ),
                ),
        )
    }
}

private val placeholderPalettes = listOf(
    listOf(Color(0xFF6B1E2E), Color(0xFF1C0A10)),
    listOf(Color(0xFF8C5A1F), Color(0xFF24150A)),
    listOf(Color(0xFF1F4E5F), Color(0xFF0A161C)),
    listOf(Color(0xFF4A3B6B), Color(0xFF14101E)),
    listOf(Color(0xFF2F5D3A), Color(0xFF0C1A10)),
    listOf(Color(0xFF7A2F1C), Color(0xFF1E0B06)),
)

fun placeholderBrush(seed: String): Brush {
    val palette = placeholderPalettes[Math.floorMod(seed.hashCode(), placeholderPalettes.size)]
    return Brush.linearGradient(palette)
}

@Composable
private fun TrackRail(
    tracks: List<Track>,
    skin: Skin,
    itemSize: Dp,
    sidePad: Dp,
    onPlayTrack: (List<Track>, Int) -> Unit,
) {
    val state = rememberLazyListState()
    val recordSize = itemSize * 0.82f
    val pad = sidePad + (itemSize - recordSize) / 2
    LazyRow(
        state = state,
        flingBehavior = rememberSnapFlingBehavior(lazyListState = state),
        contentPadding = PaddingValues(horizontal = pad),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
            val art = rememberAlbumArt(track.albumId, track.uri)
            Column(
                Modifier
                    .width(recordSize)
                    .graphicsLayer {
                        val d = centerDistance(state, index)
                        val s = 1f - 0.15f * d
                        scaleX = s
                        scaleY = s
                        alpha = 1f - 0.45f * d
                    }
                    .pointerInput(track.id) { detectTapGestures(onTap = { onPlayTrack(tracks, index) }) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Canvas(Modifier.size(recordSize)) {
                    drawVinyl(
                        center = Offset(size.width / 2f, size.height / 2f),
                        radius = size.minDimension * 0.48f,
                        rotation = 0f,
                        art = art,
                        labelColor = skin.label,
                        accent = skin.accent,
                        sheenAngle = 30f,
                        detailed = false,
                    )
                }
                Text(
                    track.title,
                    color = skin.text,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    track.artist,
                    color = skin.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
