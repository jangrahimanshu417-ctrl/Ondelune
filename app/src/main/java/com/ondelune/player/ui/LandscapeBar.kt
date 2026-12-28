package com.ondelune.player.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.skin.SkinSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** v2.0: the share of a sideways screen's height that the landscape bar's gradient covers. */
const val LANDSCAPE_BAR_FRACTION = 0.31f

/** v2.0: a deck box wider than this (width over 70% of the height) is a phone or tablet held sideways. */
const val LANDSCAPE_BAR_ASPECT = 2.0f

/**
 * v2.0 landscape bar (a phone or tablet held sideways): the room fills the screen and darkens softly into the
 * controls along its bottom, with no glass and no hard edge. The gradient takes the room's own shadow colour
 * and eases from clear to about 82% dark, so the title reads while the room still shows through. Records sit
 * on the left (the same sleeves as the lower panel, standing), the title in the middle and the room's own
 * buttons on the right. A swipe up opens the crate, as on the lower panel.
 */
@Composable
fun LandscapeBar(
    state: AppState,
    spec: SkinSpec,
    status: OutputStatus,
    lyricLine: String?,
    modifier: Modifier = Modifier,
    lyricsDim: () -> Float = { 0f },
) {
    val motion = state.motion
    val ui = state.ui
    val shadow = remember(spec.palette.background) { lerp(spec.palette.background, Color.Black, 0.35f) }
    BoxWithConstraints(modifier) {
        val dens = LocalDensity.current
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        // The gradient: clear at the top of the bar, about 82% of the room's shadow at the bottom (eased).
        Spacer(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    var total = 0f
                    detectVerticalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = { if (total < -48f * density) ui.openCrate() },
                    ) { change, dy ->
                        total += dy
                        change.consume()
                    }
                }
                .drawWithCache {
                    val g = Brush.verticalGradient(
                        0f to shadow.copy(alpha = 0f),
                        0.25f to shadow.copy(alpha = 0.12f),
                        0.5f to shadow.copy(alpha = 0.31f),
                        0.75f to shadow.copy(alpha = 0.55f),
                        1f to shadow.copy(alpha = 0.82f),
                    )
                    onDrawBehind {
                        drawRect(g)
                        val ly = 0.75f * lyricsDim().coerceIn(0f, 1f)
                        if (ly > 0.002f) drawRect(Color.Black.copy(alpha = ly))
                    }
                },
        )
        val padPx = with(dens) { 14.dp.toPx() }
        // Sleeves about 62% of the bar's height, between 56 and 120 dp; the room's buttons a little smaller.
        val sleeve = (h * 0.62f).coerceIn(with(dens) { 56.dp.toPx() }, with(dens) { 120.dp.toPx() })
        val rowW = w * 0.46f
        val rowH = sleeve * 1.12f
        val geo = remember(rowW, rowH, sleeve) {
            LowerGeo(
                style = "shelf", w = rowW, h = rowH, fit = CoverFit(0f, 0f, rowW, rowH),
                tagTop = 0f, titleTop = 0f, minTop = 0f, inlineTransport = true, transportTop = 0f, transportSize = 0f,
                sleeve = sleeve, spacing = sleeve * 0.16f, rowTop = 0f, rowH = rowH, sleeveY = 0f, lineY = sleeve,
            )
        }
        val mainDp: Dp = with(dens) { min(sleeve * 0.72f, 64.dp.toPx()).toDp() }
        val ctx = state.playContext
        // v2.2.0 polish: sideways the camera cutout sits on a short edge (edge-to-edge); keep the sleeves and buttons clear of it
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout))
                .graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) },
        ) {
            val innerW = constraints.maxWidth.toFloat()
            val titleX = rowW + padPx * 2.2f
            // v2.2.0 polish: the title stops short of the transport (about 3.7 main buttons wide plus its 18 dp margin)
            // 2.14.0: no 96 dp floor any more: on a narrow bar it pushed the title box under the transport.
            val titleW = min(w * 0.30f, innerW - titleX - with(dens) { mainDp.toPx() * 3.7f + 30.dp.toPx() }).coerceAtLeast(0f)
            SleeveRow(
                state, geo,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset { IntOffset(padPx.roundToInt(), (-padPx * 0.6f).roundToInt()) }
                    .width(with(dens) { rowW.toDp() })
                    .height(with(dens) { rowH.toDp() }),
            ) { ui.openCrate() }
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .offset { IntOffset(titleX.roundToInt(), (-max(padPx, rowH * 0.28f)).roundToInt()) }
                    .width(with(dens) { titleW.toDp() }),
            ) {
                if (ctx != null) {
                    PlayingFromTag(ctx.name, Modifier.offset { IntOffset(0, (-rowH * 0.42f).roundToInt()) }) { state.clearContext() }
                }
                NowPlayingStrip(
                    state, status, lyricLine,
                    Modifier,
                    titleSize = 20.sp,
                    artistSize = 15.sp,
                    showHairline = false,
                    artistMaxFraction = 1f / 3f, // v2.3.0 R6: the song title keeps at least two thirds of the line
                    contentPadding = 6.dp,
                ) { ui.outputOpen = true }
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = with(dens) { max(padPx, (rowH - mainDp.toPx()) * 0.45f).toDp() })
                    .graphicsLayer { alpha = (1f - 0.5f * lyricsDim().coerceIn(0f, 1f)).coerceIn(0f, 1f) },
            ) {
                TransportRow(
                    spec.buttons, state.now.showPause, big = true,
                    onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() },
                    mainSize = mainDp, night = { state.motion.night },
                )
            }
        }
    }
}
