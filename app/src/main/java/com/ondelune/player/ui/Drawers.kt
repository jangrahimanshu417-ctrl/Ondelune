package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import com.ondelune.player.Prefs
import com.ondelune.player.audio.SoundFx
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The queue as a stack of records seen edge-on. Long-press and drag to reorder, swipe to remove, tap to jump. */
@Composable
fun QueueDrawer(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(ui.queueOpen, enter = fadeIn(tween(250)), exit = fadeOut(tween(300))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).pointerInput(Unit) { detectTapGestures { ui.queueOpen = false } })
        }
        AnimatedVisibility(
            ui.queueOpen,
            enter = slideInHorizontally(tween(380)) { -it } + fadeIn(tween(250)),
            exit = slideOutHorizontally(tween(320)) { -it } + fadeOut(tween(250)),
        ) {
            val view = LocalView.current
            val rowPx = with(LocalDensity.current) { 66.dp.toPx() }
            var dragIndex by remember { mutableIntStateOf(-1) }
            var dragOffset by remember { mutableFloatStateOf(0f) }
            val ids = state.now.queueIds
            // Rows follow the order songs will actually play in (the shuffle order when shuffle is on).
            val order = state.now.playOrder.let { o -> if (o.size == ids.size) o else ids.indices.toList() }
            val idsNow by rememberUpdatedState(ids)
            val shuffleNow by rememberUpdatedState(state.now.shuffle)
            val rowPxNow by rememberUpdatedState(rowPx) // 2.15.0: a density change (fold/unfold) left the long-lived drag handler with the old row height
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = order.indexOf(state.now.index).coerceAtLeast(0))
            Column(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.88f)
                    .widthIn(max = 440.dp)
                    .clip(RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFA080A11), Color(0xF2141824))))
                    .border(1.dp, skin.accent.copy(alpha = 0.18f), RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("The stack", color = skin.text, fontFamily = skin.display, fontSize = 26.sp)
                        // v2.2.0 polish: "1 records" read wrong; the count now agrees with its noun.
                        Text(
                            if (ids.isEmpty()) "Nothing queued" else "${ids.size} record${if (ids.size == 1) "" else "s"} · hold to move, swipe to lift off",
                            color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                        )
                        Row(Modifier.padding(top = 2.dp)) {
                            val shuffleOn = state.now.shuffle
                            val repeatMode = state.now.repeat
                            Text(
                                "Shuffle",
                                color = if (shuffleOn) skin.accent else skin.textDim,
                                fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                                modifier = Modifier.tap {
                                    view.haptic(HapticFeedbackConstants.CONFIRM)
                                    state.toggleShuffle()
                                }.padding(end = 16.dp, top = 4.dp, bottom = 4.dp),
                            )
                            Text(
                                when (repeatMode) {
                                    Player.REPEAT_MODE_ONE -> "Repeat one"
                                    Player.REPEAT_MODE_ALL -> "Repeat all"
                                    else -> "Repeat"
                                },
                                color = if (repeatMode != Player.REPEAT_MODE_OFF) skin.accent else skin.textDim,
                                fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                                modifier = Modifier.tap {
                                    view.haptic(HapticFeedbackConstants.CONFIRM)
                                    state.cycleRepeat()
                                }.padding(end = 16.dp, top = 4.dp, bottom = 4.dp),
                            )
                        }
                    }
                    GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) { ui.queueOpen = false }
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
                    itemsIndexed(order, key = { _, qi -> "$qi:${ids.getOrNull(qi)}" }) { _, i ->
                        val id = ids.getOrNull(i) ?: return@itemsIndexed
                        val t = state.track(id)
                        var swipe by remember(i, id) { mutableFloatStateOf(0f) }
                        val current = i == state.now.index
                        Row(
                            Modifier
                                // 2.16.0: the lifted row draws above the rows after it while dragging down
                                .zIndex(if (i == dragIndex) 1f else 0f)
                                .fillMaxWidth()
                                .height(66.dp)
                                .graphicsLayer {
                                    translationY = if (i == dragIndex) dragOffset else 0f
                                    translationX = swipe
                                    val rowW = size.width
                                    alpha = if (rowW.isNaN() || rowW <= 0f) 1f else 1f - (abs(swipe) / (rowW * 0.6f)).coerceIn(0f, 0.8f)
                                    shadowElevation = if (i == dragIndex) 16f else 0f
                                }
                                .pointerInput(i, id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            if (shuffleNow) {
                                                state.toast("Turn shuffle off to reorder")
                                                return@detectDragGesturesAfterLongPress
                                            }
                                            dragIndex = i
                                            dragOffset = 0f
                                            view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                        },
                                        onDragEnd = {
                                            if (dragIndex != i) return@detectDragGesturesAfterLongPress
                                            val to = (i + (dragOffset / rowPxNow).roundToInt()).coerceIn(0, max(0, idsNow.size - 1))
                                            if (to != i) state.controller?.moveMediaItem(i, to)
                                            dragIndex = -1
                                            dragOffset = 0f
                                        },
                                        onDragCancel = {
                                            dragIndex = -1
                                            dragOffset = 0f
                                        },
                                    ) { change, amount ->
                                        change.consume()
                                        if (dragIndex == i) dragOffset += amount.y
                                    }
                                }
                                .pointerInput(i, id) {
                                    detectHorizontalDragGestures(
                                        onDragEnd = {
                                            if (abs(swipe) > size.width * 0.35f) {
                                                view.haptic(HapticFeedbackConstants.CONFIRM)
                                                SoundFx.play(SoundFx.Kind.SLIDE)
                                                state.controller?.removeMediaItem(i)
                                            }
                                            swipe = 0f
                                        },
                                        onDragCancel = { swipe = 0f },
                                    ) { change, dx ->
                                        change.consume()
                                        swipe += dx
                                    }
                                }
                                .tap {
                                    view.haptic(HapticFeedbackConstants.CONFIRM)
                                    // 2.16.0: after a playback error the player is idle; prepare before play
                                    state.controller?.let { c ->
                                        c.seekTo(i, 0L)
                                        if (c.playbackState == Player.STATE_IDLE) c.prepare()
                                        c.play()
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Canvas(Modifier.size(width = 16.dp, height = 58.dp)) {
                                val w = size.width
                                val h = size.height
                                drawOval(Color.Black.copy(alpha = 0.5f), Offset(w * 0.2f, 2f), Size(w * 0.8f, h))
                                drawOval(Brush.horizontalGradient(listOf(Color(0xFF26262A), Color(0xFF060607), Color(0xFF1A1A1D))), Offset(0f, 0f), Size(w * 0.8f, h - 2f))
                                drawOval(if (current) skin.accentBright else skin.accent.copy(alpha = 0.45f), Offset(w * 0.22f, h * 0.36f), Size(w * 0.36f, h * 0.28f))
                                drawOval(Color.White.copy(alpha = 0.12f), Offset(0f, 0f), Size(w * 0.8f, h - 2f), style = Stroke(1f))
                            }
                            Spacer(Modifier.width(8.dp))
                            ArtSleeve(t?.albumId, t, t?.album ?: "", Modifier.size(48.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t?.title ?: "Unknown", color = if (current) skin.accentBright else skin.text, fontFamily = skin.display, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(t?.artist ?: "", color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (current) GlyphIcon(Glyph.PLAY, skin.accent, 12.dp)
                        }
                    }
                }
            }
        }
    }
}
