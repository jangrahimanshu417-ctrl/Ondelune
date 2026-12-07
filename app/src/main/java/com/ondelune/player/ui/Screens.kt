package com.ondelune.player.ui

import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.skin.SkinSpec
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/** Gestures shared by the lamp and the glow dot. */
class LampActions(val onTap: () -> Unit, val onDoubleTap: () -> Unit, val onLongPress: () -> Unit)

/** The brushed-gold wordmark with its crescent and tagline. Long-press opens the rear panel. */
@Composable
fun Wordmark(modifier: Modifier = Modifier, onLongPress: () -> Unit) {
    val skin = LocalSkin.current
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val cb by rememberUpdatedState(onLongPress)
    Canvas(
        modifier
            .size(width = 320.dp, height = 92.dp)
            .pointerInput(Unit) { detectTapGestures(onLongPress = { cb() }) },
    ) {
        val textSize = 48.sp.toPx()
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            paint.typeface = skin.canvasDisplay
            paint.textSize = textSize
            paint.letterSpacing = 0.14f
            paint.color = android.graphics.Color.WHITE
            paint.shader = LinearGradient(
                0f, 0f, size.width * 0.85f, textSize * 0.3f,
                intArrayOf(skin.accent.shade(0.7f).toArgb(), skin.accentBright.toArgb(), skin.accent.toArgb(), skin.accentBright.toArgb(), skin.accent.shade(0.75f).toArgb()),
                floatArrayOf(0f, 0.3f, 0.55f, 0.75f, 1f),
                Shader.TileMode.CLAMP,
            )
            nc.drawText("Ondelune", 0f, textSize, paint)
            paint.shader = null
            paint.typeface = skin.canvasDisplayItalic
            paint.textSize = 13.sp.toPx()
            paint.letterSpacing = 0.42f
            paint.color = skin.accent.toArgb()
            nc.drawText("music by moonlight", 26.dp.toPx(), textSize + 24.dp.toPx(), paint)
        }
        drawPath(crescentPath(Offset(10.dp.toPx(), textSize + 19.dp.toPx()), 7.dp.toPx()), skin.accentBright)
    }
}

/** An invisible touch target over the lamp: tap for lights, double-tap for warmth, hold for the sleep dial. */
@Composable
fun LampHotspot(center: Offset, radiusPx: Float, actions: LampActions) {
    val density = LocalDensity.current
    val sizePx = max(radiusPx * 1.6f, with(density) { 56.dp.toPx() })
    val sizeDp = with(density) { sizePx.toDp() }
    val acts by rememberUpdatedState(actions)
    Box(
        Modifier
            .offset { IntOffset((center.x - sizePx / 2).roundToInt(), (center.y - sizePx / 2).roundToInt()) }
            .size(sizeDp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { acts.onTap() },
                    onDoubleTap = { acts.onDoubleTap() },
                    onLongPress = { acts.onLongPress() },
                )
            },
    )
}

/** A tiny breathing glow dot, for skins without a lamp and for the cover screen. */
@Composable
fun GlowDot(motion: DeckMotion, actions: LampActions, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val acts by rememberUpdatedState(actions)
    Canvas(
        modifier
            .size(44.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { acts.onTap() },
                    onDoubleTap = { acts.onDoubleTap() },
                    onLongPress = { acts.onLongPress() },
                )
            },
    ) {
        val c = Offset(size.width / 2, size.height / 2)
        val i = motion.lampOn * motion.sleepDim * (0.55f + 0.3f * motion.breath())
        drawCircle(Brush.radialGradient(listOf(motion.warmth.copy(alpha = 0.55f * i), Color.Transparent), c, size.minDimension / 2), size.minDimension / 2, c)
        drawCircle(motion.warmth.copy(alpha = 0.4f + 0.6f * i), 3.dp.toPx(), c)
    }
}

/** A thin zone along the right edge: swipe in to open the lyrics. */
@Composable
fun BoxScope.RightEdgeLyricsZone(onOpen: () -> Unit) {
    val cb by rememberUpdatedState(onOpen)
    Box(
        Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight(0.7f)
            .width(22.dp)
            .pointerInput(Unit) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total < -36f * density) cb() },
                ) { change, dx ->
                    total += dx
                    change.consume()
                }
            },
    )
}

/** The unfolded room: the deck in the top 70% and the lower panel below (the lower half in tabletop). */
@Composable
fun RoomScreen(
    state: AppState,
    spec: SkinSpec,
    plate: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    lyricLine: String?,
    tabletop: Boolean,
    hingeFraction: Float,
    deckActions: DeckActions,
    lampActions: LampActions,
    lowerStyle: String,
    lowerArt: ImageBitmap?,
    volSprite: ImageBitmap?,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val view = LocalView.current
    val deckFrac by animateFloatAsState(
        if (tabletop) hingeFraction else DECK_FRACTION,
        spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessLow),
        label = "deckFrac",
    )
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val deckH = (hPx * deckFrac).coerceAtLeast(1f)
        val u = spec.unfolded
        val imgW = plate?.width?.toFloat() ?: u.imageW.toFloat()
        val imgH = plate?.height?.toFloat() ?: u.imageH.toFloat()
        val geo = remember(wPx, deckH, u, imgW, imgH, tabletop) {
            val keep0 = u.platter.cx - u.platter.rx * 1.12f
            val keep1 = max(u.armBase.x + 0.07f, u.platter.cx + u.platter.rx * 1.12f)
            val fit = if (tabletop) {
                PlateFit.fill(wPx, deckH, imgW, imgH, focusX = u.platter.cx, focusY = u.platter.cy + 0.03f, keepX0 = keep0, keepX1 = keep1)
            } else {
                val boxBottom = u.recordBox?.let { it.y + it.h } ?: 0f
                val volBottom = u.volume?.let { maxOf(it.cy, it.y1, it.y2) } ?: 0f
                val front = maxOf(u.plinthFrontY, u.platter.cy + u.platter.ry * 2f, maxOf(boxBottom, volBottom)) + 0.03f
                PlateFit.top(wPx, deckH, imgW, imgH, focusX = u.platter.cx, keepX0 = keep0, keepX1 = keep1, needY = front)
            }
            RoomGeo(u, fit)
        }
        val deckHdp = with(density) { deckH.toDp() }
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }

        val lamp = geo.lamp
        SideEffect { state.lampAnchor = lamp }

        // The record box: a warm highlight that lifts and the crate opens from it.
        val pop = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val box = geo.recordBox
        val vol = u.volume
        val volCtrl = if (vol != null) rememberVolumeController(geo, vol, volSprite) else null
        Box(
            Modifier
                .fillMaxWidth()
                .height(deckHdp)
                .clipToBounds()
                .volumeGestures(volCtrl) { !ui.lightsDown && !ui.lookOpen },
        ) {
            RoomDeck(Modifier.fillMaxSize(), geo, plate, vinyl, art, motion, skin, deckActions)
            RecordBoxHighlight(box, { pop.value }, skin)
            if (volCtrl != null) VolumeLayer(volCtrl, motion, drawBase = plate == null)
            if (!ui.lightsDown) {
                Box(
                    Modifier
                        .offset { IntOffset(box.left.roundToInt(), box.top.roundToInt()) }
                        .size(with(density) { box.width.coerceAtLeast(48f).toDp() }, with(density) { box.height.coerceAtLeast(48f).toDp() })
                        .tap {
                            view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                            SoundFx.play(SoundFx.Kind.SLIDE)
                            scope.launch {
                                pop.snapTo(0f)
                                pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 520f))
                                pop.animateTo(0f, tween(650))
                            }
                            ui.openCrate(origin = box.center)
                        },
                )
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            Wordmark(Modifier.padding(start = 28.dp, top = statusTop + 18.dp)) { ui.rearOpen = true }
        }

        LowerPanel(
            state, spec, lowerStyle, lowerArt, status, lyricLine,
            bottomInset = navBottom,
            modifier = Modifier
                .offset { IntOffset(0, deckH.roundToInt()) }
                .fillMaxWidth()
                .height(with(density) { (hPx - deckH).coerceAtLeast(1f).toDp() }),
        )
        // The seek line on the seam where the deck's tabletop ends and the lower panel begins. Its 44 dp
        // touch target is centred on the line, shortened above only if the record box or the volume
        // control comes closer than 22 dp to the seam.
        val half = with(density) { SEEK_HALF.toPx() }
        val volBottom = vol?.let { geo.fit.y(maxOf(it.cy, it.y1, it.y2)) + maxOf(it.r, it.len) * geo.fit.dstW } ?: 0f
        val obstacle = maxOf(box.bottom, volBottom)
        val above = (deckH - obstacle).coerceIn(with(density) { 10.dp.toPx() }, half)
        Box(
            Modifier
                .offset { IntOffset(0, (deckH - above).roundToInt()) }
                .fillMaxWidth()
                .height(with(density) { (above + half).toDp() })
                .graphicsLayer { alpha = (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) },
        ) {
            SeekLine(
                state,
                Modifier.fillMaxSize(),
                enabled = !ui.lightsDown,
                lineFromTop = with(density) { above.toDp() },
            ) { up, startY ->
                // Vertical swipes keep working here: up opens the crate (deck and lower panel), down on the deck opens search.
                if (up) {
                    ui.openCrate()
                } else if (startY < above) {
                    ui.searchOpen = true
                }
            }
        }
        if (ui.lightsDown) {
            // In lights-down mode the hidden controls must not react; the record and the lamp still do.
            Box(
                Modifier
                    .offset { IntOffset(0, deckH.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { (hPx - deckH).coerceAtLeast(0f).toDp() })
                    .pointerInput(Unit) { detectTapGestures { } },
            )
        }
        // Hotspots sit on top so they stay active in lights-down mode.
        if (lamp != null && lamp.y < deckH) {
            LampHotspot(lamp, geo.lampR, lampActions)
        } else {
            GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 14.dp, end = 14.dp))
        }
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}

/** Share of the unfolded window height given to the deck; the lower panel takes the rest. */
const val DECK_FRACTION = 0.70f

/** Half of the seek line's 44 dp touch target; the lower panel keeps its own content below it. */
val SEEK_HALF = 22.dp

/** A thin warm glow along the record box's top edge and a soft highlight that pops, as if the lid lifted. */
@Composable
private fun RecordBoxHighlight(box: Rect, progress: () -> Float, skin: SkinUi) {
    val glow = skin.glow
    val bright = skin.accentBright
    Canvas(Modifier.fillMaxSize()) {
        val t = progress()
        if (t <= 0.003f) return@Canvas
        val w = box.width
        val h = box.height
        val lift = h * 0.07f * t
        val pop = 0.9f + 0.18f * t
        val c = Offset(box.center.x, box.top + h * 0.35f)
        drawOval(
            Brush.radialGradient(listOf(glow.copy(alpha = 0.32f * t), Color.Transparent), c, w * 0.6f * pop),
            topLeft = Offset(c.x - w * 0.62f * pop, c.y - h * 0.55f * pop),
            size = Size(w * 1.24f * pop, h * 1.1f * pop),
        )
        val y = box.top - lift
        drawLine(
            Brush.horizontalGradient(listOf(Color.Transparent, glow.copy(alpha = 0.55f * t), Color.Transparent), box.left, box.right),
            Offset(box.left, y), Offset(box.right, y), 6f * density,
        )
        drawLine(
            Brush.horizontalGradient(listOf(Color.Transparent, bright.copy(alpha = 0.95f * t), Color.Transparent), box.left, box.right),
            Offset(box.left + w * 0.04f, y), Offset(box.right - w * 0.04f, y), 1.4f * density,
        )
    }
}
