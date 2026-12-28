package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.library.Track
import com.ondelune.player.store.Store
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private class JobHolder {
    var job: Job? = null
}

/** "FLAC · 24/96 · BIT-PERFECT" style badge. */
fun formatBadge(track: Track?, status: OutputStatus): String {
    val parts = ArrayList<String>()
    val fmt = status.track
    parts += fmt?.codecName?.takeIf { it != "Unknown" } ?: track?.codec ?: "—"
    val readout = fmt?.readout() ?: track?.let { t ->
        val r = t.sampleRate
        if (r != null) "${t.bits ?: 16}/${if (r % 1000 == 0) "${r / 1000}" else String.format(java.util.Locale.US, "%.1f", r / 1000.0)}" else null
    }
    if (readout != null && readout != parts.first()) parts += readout
    parts += when {
        status.directActive -> "DIRECT · UNTOUCHED"
        status.path == OutputPath.DIRECT -> "DIRECT"
        else -> "ANDROID"
    }
    return parts.joinToString(" · ")
}

/**
 * The quiet now-playing strip: a hairline, the title and the artist. Press and hold to brighten it and
 * reveal time, format, album and lyric; slide while holding to scrub; release to seek.
 */
@Composable
fun NowPlayingStrip(
    state: AppState,
    status: OutputStatus,
    lyricLine: String?,
    modifier: Modifier = Modifier,
    titleSize: TextUnit = 26.sp,
    artistSize: TextUnit = 19.sp,
    showHairline: Boolean = true,
    backing: Boolean = true, // 2.0.1: the unfolded panel shows no dark box behind the revealed details
    scrubbable: Boolean = true, // 2.0.2: the unfolded panel seeks only on the thin seam line, never here
    // v2.3.0 R6: when set (the landscape bar), the artist may take at most this share of the line, so the song
    // title keeps the rest and the artist is the one cut short.
    artistMaxFraction: Float? = null,
    // 2.14.0: LowerPanel and LandscapeBar already pad the strip themselves and pass a small value.
    contentPadding: Dp = 28.dp,
    onFormat: () -> Unit,
) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val now = state.now
    val track = state.current
    val reveal = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val hide = remember { JobHolder() }
    var scrub by remember { mutableStateOf<Float?>(null) }
    val shown by remember { derivedStateOf { reveal.value > 0.02f } }

    val title = track?.title ?: now.title.ifEmpty { "Drop the needle" }
    val artist = track?.artist ?: now.artist.ifEmpty { "Choose a record below" }

    Column(
        modifier.drawBehind {
            // A soft dark backing while the details are revealed over the sleeves.
            val a = reveal.value
            if (backing && a > 0.01f) {
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.62f * a), Color.Black.copy(alpha = 0.38f * a))),
                    cornerRadius = CornerRadius(14.dp.toPx()),
                )
            }
        },
    ) {
        if (showHairline) {
            Box(Modifier.fillMaxWidth().graphicsLayer { alpha = 0.55f + 0.45f * reveal.value }) {
                Hairline(skin.accent)
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        hide.job?.cancel()
                        scope.launch { reveal.animateTo(1f, tween(700, easing = LinearOutSlowInEasing)) }
                        // v1.0.7: press and hold the playing song's title for its menu (with "Delete from phone…").
                        val holdFor = state.current
                        val holdJob = if (holdFor == null) null else scope.launch {
                            delay(650)
                            view.haptic(HapticFeedbackConstants.LONG_PRESS)
                            state.ui.menu = MenuTarget(holdFor, null)
                        }
                        var scrubbing = false
                        var cancelled = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                // v2.2.0 final2: a cancelled touch (system back swipe, fold) arrives as a consumed "up"; it must not seek.
                                cancelled = ch.isConsumed
                                break
                            }
                            val moved = abs(ch.position.x - down.position.x)
                            if (moved > viewConfiguration.touchSlop / 2f) holdJob?.cancel()
                            if (scrubbable && !scrubbing && reveal.value > 0.35f && moved > viewConfiguration.touchSlop / 2f) {
                                scrubbing = true
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            if (scrubbing) {
                                scrub = (ch.position.x / size.width).coerceIn(0f, 1f)
                                ch.consume()
                            }
                        }
                        holdJob?.cancel()
                        val target = scrub
                        if (scrubbing && !cancelled && target != null && now.durationMs > 0) {
                            state.seekTo((target * now.durationMs).toLong())
                            view.haptic(HapticFeedbackConstants.CONFIRM)
                        }
                        scrub = null
                        hide.job = scope.launch {
                            delay(2600)
                            reveal.animateTo(0f, tween(1400))
                        }
                    }
                },
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = contentPadding, vertical = 10.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                // v2.3.0 R6 / 2.14.0: the artist may take at most its share of the line (a third by default), never 140 dp
                // of a narrow screen, so the song title keeps the rest.
                val artistCap = minOf(140.dp, ((maxWidth - 16.dp) * (artistMaxFraction ?: 0.34f).coerceIn(0.1f, 1f)).coerceAtLeast(40.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    // 2.14.0: the title shrinks (down to 75%) to fit its line before it is ever ellipsized.
                    BoxWithConstraints(Modifier.weight(1f, fill = false), contentAlignment = Alignment.BottomStart) {
                        val measurer = rememberTextMeasurer()
                        val titleStyle = LocalTextStyle.current.merge(TextStyle(fontFamily = skin.display, fontSize = titleSize))
                        val availPx = constraints.maxWidth
                        val fit = remember(title, availPx, titleStyle) {
                            val full = measurer.measure(title, titleStyle, maxLines = 1, softWrap = false)
                            var size = titleSize
                            if (titleSize.isSp && availPx > 0 && full.size.width > availPx) {
                                var s = titleSize.value
                                val floor = titleSize.value * 0.75f
                                while (s > floor) {
                                    s = (s - 0.5f).coerceAtLeast(floor)
                                    if (measurer.measure(title, titleStyle.copy(fontSize = s.sp), maxLines = 1, softWrap = false).size.width <= availPx) break
                                }
                                size = s.sp
                            }
                            size to full.size.height
                        }
                        val lineH = with(LocalDensity.current) { fit.second.toDp() }
                        // Keeps the line's full-size height (text on the bottom) so a shrunk title never moves the strip.
                        Box(Modifier.heightIn(min = lineH), contentAlignment = Alignment.BottomStart) {
                            Text(
                                title,
                                color = skin.text,
                                fontFamily = skin.display,
                                fontSize = fit.first,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Text(
                        artist,
                        color = skin.text.copy(alpha = 0.85f),
                        fontFamily = skin.displayItalic,
                        fontStyle = FontStyle.Italic,
                        fontSize = artistSize,
                        letterSpacing = 1.2.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // v2.2.0 polish: a long artist name no longer squeezes the title to nothing on the 369 dp cover screen.
                        modifier = Modifier.widthIn(max = artistCap).padding(bottom = 2.dp),
                    )
                    if (track != null && track.qualityLabel() != null) {
                        Spacer(Modifier.width(10.dp))
                        HiResBadge(track, Modifier.padding(bottom = 6.dp), small = true)
                    }
                }
                } // BoxWithConstraints
                if (shown) {
                    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = reveal.value }) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ElapsedText(state.motion, now.durationMs, scrub)
                            Spacer(Modifier.width(14.dp))
                            // v2.2.0 polish: the long Direct badge takes the free space and ellipsizes, never pushing the heart/plus off screen.
                            Box(Modifier.weight(1f)) {
                                Text(
                                    formatBadge(track, status),
                                    color = if (status.directActive) LampGreen else skin.accent,
                                    fontFamily = skin.body,
                                    fontSize = 11.sp,
                                    letterSpacing = 1.6.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.tap(onFormat),
                                )
                            }
                            if (track != null) {
                                val storeVersion by Store.version.collectAsState()
                                val fav = remember(track.id, storeVersion) { Store.isFavourite(track.id) }
                                GlyphIcon(if (fav) Glyph.HEART_FILLED else Glyph.HEART, skin.accentBright, 18.dp) {
                                    val nowFav = Store.toggleFavourite(track.id)
                                    state.toast(if (nowFav) "Added to favourites" else "Removed from favourites")
                                }
                                GlyphIcon(Glyph.PLUS, skin.accentBright, 18.dp) { state.ui.addToPlaylist = listOf(track.id) }
                            }
                        }
                        if (track != null) {
                            Text(
                                track.album + if (track.year > 0) " · ${track.year}" else "",
                                color = skin.textDim,
                                fontFamily = skin.body,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!lyricLine.isNullOrBlank()) {
                            Text(
                                lyricLine,
                                color = skin.accentBright.copy(alpha = 0.8f),
                                fontFamily = skin.displayItalic,
                                fontStyle = FontStyle.Italic,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (scrub != null) {
                Canvas(Modifier.matchParentSize()) {
                    val x = size.width * (scrub ?: 0f)
                    drawLine(skin.accentBright, Offset(x, 0f), Offset(x, size.height), 1.2f * density)
                    drawLine(skin.accentBright.copy(alpha = 0.5f), Offset(0f, size.height - 1f), Offset(x, size.height - 1f), 1f * density)
                    drawCircle(skin.glow.copy(alpha = 0.25f), 10f * density, Offset(x, size.height / 2))
                }
            }
        }
    }
}

/** Elapsed and remaining time; the only part that recomposes with the playhead. */
@Composable
private fun ElapsedText(motion: DeckMotion, durationMs: Long, scrub: Float?) {
    val skin = LocalSkin.current
    // v2.2.0 final2: positionMs changes every frame; derive the text so this recomposes once a second, not every frame.
    // 2.14.0: derive the whole second first, so the strings are built once a second rather than every frame.
    val sec by remember(motion) { derivedStateOf { motion.positionMs / 1000L } }
    val live = remember(sec, durationMs) { "${formatTime(sec * 1000L)}  ·  −${formatTime(durationMs - sec * 1000L)}" }
    val pos = if (scrub != null) (scrub * durationMs).toLong() else 0L
    Text(
        if (scrub != null) "${formatTime(pos)}  ·  −${formatTime(durationMs - pos)}" else live,
        color = if (scrub != null) skin.accentBright else skin.text.copy(alpha = 0.8f),
        fontFamily = skin.body,
        fontSize = 12.sp,
        letterSpacing = 0.8.sp,
    )
}

val LampGreen = Color(0xFF6BE38A)
