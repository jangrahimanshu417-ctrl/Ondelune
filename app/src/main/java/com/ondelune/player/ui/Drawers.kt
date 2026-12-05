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
import com.ondelune.player.Prefs
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.lyrics.Lyrics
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
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.now.index.coerceAtLeast(0))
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
                        Text(
                            if (ids.isEmpty()) "Nothing queued" else "${ids.size} records · hold to move, swipe to lift off",
                            color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                        )
                    }
                    GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) { ui.queueOpen = false }
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
                    itemsIndexed(ids, key = { i, id -> "$i:$id" }) { i, id ->
                        val t = state.track(id)
                        var swipe by remember(i, id) { mutableFloatStateOf(0f) }
                        val current = i == state.now.index
                        Row(
                            Modifier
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
                                            dragIndex = i
                                            dragOffset = 0f
                                            view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                        },
                                        onDragEnd = {
                                            val to = (i + (dragOffset / rowPx).roundToInt()).coerceIn(0, max(0, ids.size - 1))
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
                                        dragOffset += amount.y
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
                                    state.controller?.seekTo(i, 0L)
                                    state.controller?.play()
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

/** The lyrics, written on the back of the dust cover: smoked glass with faint engraved specifications. */
@Composable
fun LyricsDrawer(state: AppState, lyrics: Lyrics?, loading: Boolean) {
    val ui = state.ui
    val skin = LocalSkin.current
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(ui.lyricsOpen, enter = fadeIn(tween(250)), exit = fadeOut(tween(300))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) { detectTapGestures { ui.lyricsOpen = false } })
        }
        AnimatedVisibility(
            ui.lyricsOpen,
            enter = slideInHorizontally(tween(420)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(360)) { it } + fadeOut(tween(300)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            val listState = rememberLazyListState()
            val motion = state.motion
            val current by remember(lyrics) { derivedStateOf { lyrics?.indexAt(motion.positionMs) ?: -1 } }
            LaunchedEffect(current) {
                if (current >= 0 && !listState.isScrollInProgress) listState.animateScrollToItem(max(0, current - 3))
            }
            val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.9f)
                    .widthIn(max = 480.dp)
                    .clip(RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp))
                    .background(Brush.linearGradient(listOf(Color(0xE6181B22), Color(0xF00A0C10), Color(0xE61C1F26))))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp))
                    .pointerInput(Unit) {
                        var total = 0f
                        detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total > 80f * density) ui.lyricsOpen = false }) { _, dx -> total += dx }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    // Glass reflection and hinge marks
                    drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.07f), Color.Transparent), Offset.Zero, Offset(size.width * 0.6f, size.height * 0.4f)))
                    for (k in 0 until 2) {
                        drawRoundRect(Color.White.copy(alpha = 0.08f), Offset(size.width * (0.2f + 0.45f * k), 10f), Size(size.width * 0.15f, 6f), androidx.compose.ui.geometry.CornerRadius(3f))
                    }
                    drawIntoCanvas { c ->
                        val nc = c.nativeCanvas
                        paint.textSize = 9.sp.toPx()
                        paint.letterSpacing = 0.3f
                        paint.color = android.graphics.Color.argb(46, 255, 255, 255)
                        paint.typeface = skin.canvasBody
                        val lines = listOf(
                            "ONDELUNE  ·  MODEL OL-2  ·  BELT DRIVE  ·  33⅓ / 45 RPM",
                            "SMOKED ACRYLIC DUST COVER  ·  HANDLE WITH CARE",
                            "100–240 V ~ 50/60 Hz  ·  MADE FOR MUSIC BY MOONLIGHT",
                        )
                        lines.forEachIndexed { i, l -> nc.drawText(l, 24.dp.toPx(), size.height - 24.dp.toPx() - i * 14.sp.toPx(), paint) }
                    }
                }
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(bottom = 60.dp)) {
                    val t = state.current
                    Row(Modifier.padding(start = 24.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t?.title ?: "Lyrics", color = skin.text, fontFamily = skin.display, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                lyrics?.source?.let { "Lyrics · $it" } ?: (t?.artist ?: ""),
                                color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp,
                            )
                        }
                        GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) { ui.lyricsOpen = false }
                    }
                    if (lyrics == null || lyrics.lines.isEmpty()) {
                        Text(
                            when {
                                loading -> "Looking for the words…"
                                !Prefs.lyricsOnline -> "No lyrics beside this file. Online lyrics are switched off on the rear panel."
                                else -> "No lyrics for this one yet. Add a .lrc file next to the song, or connect to Wi-Fi."
                            },
                            color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 17.sp,
                            modifier = Modifier.padding(24.dp),
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp)) {
                            itemsIndexed(lyrics.lines) { i, line ->
                                val active = i == current
                                val past = current >= 0 && i < current
                                Text(
                                    line.text.ifEmpty { "♪" },
                                    color = when {
                                        active -> skin.accentBright
                                        past -> skin.text.copy(alpha = 0.35f)
                                        lyrics.synced -> skin.text.copy(alpha = 0.6f)
                                        else -> skin.text.copy(alpha = 0.85f)
                                    },
                                    fontFamily = skin.displayItalic,
                                    fontStyle = FontStyle.Italic,
                                    fontSize = if (active) 24.sp else 20.sp,
                                    lineHeight = if (active) 30.sp else 26.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .tap {
                                            if (lyrics.synced) state.seekTo(line.timeMs)
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
