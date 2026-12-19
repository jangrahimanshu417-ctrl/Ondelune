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

/**
 * The brushed-gold wordmark with its crescent and tagline. A tap toggles the lyrics (a thin gold hairline
 * appears under it while they show, [lyrics] 0..1); a long-press opens the rear panel.
 */
@Composable
fun Wordmark(
    modifier: Modifier = Modifier,
    lyrics: () -> Float = { 0f },
    onTap: () -> Unit = {},
    ink: () -> Float = { -1f }, // v1.0.11: 0 light lettering .. 1 deep lettering (background-aware); < 0: the room's gold
    onLongPress: () -> Unit,
) {
    val skin = LocalSkin.current
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val cb by rememberUpdatedState(onLongPress)
    val tapCb by rememberUpdatedState(onTap)
    Canvas(
        modifier
            .size(width = WORDMARK_W, height = 92.dp)
            .pointerInput(Unit) { detectTapGestures(onTap = { tapCb() }, onLongPress = { cb() }) },
    ) {
        // v1.0.10: a centred masthead. The word, and under it the crescent and tagline as one line, share one centre
        // line; the tagline is measured and tightened if needed so it is never clipped.
        val textSize = 46.sp.toPx()
        val reveal = lyrics().coerceIn(0f, 1f)
        val inkT = ink()
        val mc = if (inkT >= 0f) markColors(inkT, skin.accent, skin.accentBright) else null
        val cx = size.width / 2f
        val crescentR = 6.dp.toPx()
        val gap = 9.dp.toPx()
        var wordW = 0f
        var lineW = 0f
        val lineY = textSize + 26.dp.toPx()
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            paint.typeface = skin.canvasDisplay
            paint.textSize = textSize
            paint.letterSpacing = 0.12f
            paint.shader = null
            wordW = paint.measureText("Ondelune")
            val x0 = cx - wordW / 2f
            paint.color = android.graphics.Color.WHITE
            paint.shader = LinearGradient(
                x0, 0f, x0 + wordW, textSize * 0.3f,
                if (mc != null) {
                    intArrayOf(mc.lo.toArgb(), mc.hi.toArgb(), mc.mid.toArgb(), mc.hi.toArgb(), mc.lo.toArgb())
                } else {
                    intArrayOf(skin.accent.shade(0.7f).toArgb(), skin.accentBright.toArgb(), skin.accent.toArgb(), skin.accentBright.toArgb(), skin.accent.shade(0.75f).toArgb())
                },
                floatArrayOf(0f, 0.3f, 0.55f, 0.75f, 1f),
                Shader.TileMode.CLAMP,
            )
            // A soft shadow keeps the word legible over bright skies and dark rooms alike.
            paint.setShadowLayer(6.dp.toPx(), 0f, 1.dp.toPx(), mc?.halo?.toArgb() ?: android.graphics.Color.argb(110, 0, 0, 0))
            nc.drawText("Ondelune", x0, textSize, paint)
            paint.shader = null
            paint.typeface = skin.canvasDisplayItalic
            paint.textSize = 12.5f.sp.toPx()
            var spacing = 0.36f
            paint.letterSpacing = spacing
            var tagW = paint.measureText(TAGLINE)
            val room = size.width - 2f * crescentR - gap - 4.dp.toPx()
            while (tagW > room && spacing > 0.05f) {
                spacing -= 0.03f
                paint.letterSpacing = spacing
                tagW = paint.measureText(TAGLINE)
            }
            lineW = 2f * crescentR + gap + tagW
            paint.color = (mc?.mid ?: skin.accent).copy(alpha = 1f - 0.85f * reveal).toArgb()
            nc.drawText(TAGLINE, cx - lineW / 2f + 2f * crescentR + gap, lineY, paint)
            paint.clearShadowLayer()
        }
        val crescentC = Offset(cx - lineW / 2f + crescentR, lineY - 4.dp.toPx())
        drawPath(crescentPath(crescentC, crescentR), (mc?.hi ?: skin.accentBright).copy(alpha = 1f - 0.85f * reveal))
        if (reveal > 0.01f) {
            val y = textSize + 10.dp.toPx()
            val half = wordW / 2f * reveal
            drawLine(
                Brush.horizontalGradient(listOf(Color.Transparent, skin.accentBright.copy(alpha = 0.9f * reveal), Color.Transparent), cx - wordW / 2f, cx + wordW / 2f),
                Offset(cx - half, y), Offset(cx + half, y), 1.dp.toPx(),
            )
        }
    }
}

private const val TAGLINE = "music by moonlight"
private val WORDMARK_W = 340.dp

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
    lyrics: LyricsFeed,
    tabletop: Boolean,
    hingeFraction: Float,
    deckActions: DeckActions,
    lampActions: LampActions,
    lowerStyle: String,
    lowerArt: ImageBitmap?,
    volSprite: ImageBitmap?,
    nightPlate: ImageBitmap? = null,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val view = LocalView.current
    val reduce = rememberReduceMotion()
    DayLightDriver(reduce)
    TrackRoomCover(motion, state)
    val reveal = rememberLyricsReveal(ui.lyricsOpen)
    // v2.0: a phone or tablet held sideways: the room fills the screen and the controls sit in a darkened bar.
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val bar = !tabletop && cfg.screenWidthDp.toFloat() / (cfg.screenHeightDp * DECK_FRACTION).coerceAtLeast(1f) > LANDSCAPE_BAR_ASPECT
    val deckFrac by animateFloatAsState(
        if (tabletop) hingeFraction else if (bar) 1f else DECK_FRACTION,
        spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessLow),
        label = "deckFrac",
    )
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        // v2.2.0 final2: whole px, so the deck box (dp height) and the lower panel (px offset) round alike: no 1 px seam gap
        val deckH = (hPx * deckFrac).roundToInt().toFloat().coerceAtLeast(1f)
        val u = spec.unfolded
        val imgW = plate?.width?.toFloat() ?: u.imageW.toFloat()
        val imgH = plate?.height?.toFloat() ?: u.imageH.toFloat()
        // v2.4.0: the soft join: the room is drawn this far past the seam (under the panel's fade-in); off on the hinge and sideways.
        val blendPx = if (tabletop || bar) 0f else (spec.lower.blend * density.density).roundToInt().toFloat().coerceIn(0f, ((hPx - deckH) * 0.4f).coerceAtLeast(0f))
        val roomH = deckH + blendPx
        val geo = remember(wPx, roomH, u, imgW, imgH, tabletop) {
            val keep0 = u.platter.cx - u.platter.rx * 1.12f
            // v1.0.11: the crate stays whole on screen too (wide plates such as the Taj and the Riviera crop at the sides).
            val keep1 = max(max(u.armBase.x + 0.07f, u.platter.cx + u.platter.rx * 1.12f), u.recordBox?.let { (it.x + it.w + 0.01f).coerceAtMost(1f) } ?: 0f)
            val fit = if (tabletop) {
                PlateFit.fill(wPx, roomH, imgW, imgH, focusX = u.platter.cx, focusY = u.platter.cy + 0.03f, keepX0 = keep0, keepX1 = keep1)
            } else {
                val boxBottom = u.recordBox?.let { it.y + it.h } ?: 0f
                val volBottom = u.volume?.let { maxOf(it.cy, it.y1, it.y2) } ?: 0f
                val front = maxOf(u.plinthFrontY, u.platter.cy + u.platter.ry * 2f, maxOf(boxBottom, volBottom)) + 0.03f
                // v2.4.0: the front still stays above the seam (not just above the soft join below it).
                PlateFit.top(wPx, roomH, imgW, imgH, focusX = u.platter.cx, keepX0 = keep0, keepX1 = keep1, needY = front * roomH / deckH)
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
                .height(with(density) { roomH.toDp() })
                .clipToBounds()
                .volumeGestures(volCtrl) { !ui.lookOpen } // v1.0.3: works in Suite and Candlelit too
                .eggCamera(motion, geo.center, geo.recRx),
        ) {
            // The night plate is only drawn over a real plate; otherwise the night is synthesised in code.
            val night = nightPlate.nightFor(plate)
            RoomDeck(Modifier.fillMaxSize(), geo, plate, vinyl, art, motion, skin, deckActions, nightPlate = night)
            RecordBoxHighlight(box, { pop.value }, skin)
            if (volCtrl != null) VolumeLayer(volCtrl, motion, drawBase = plate == null, nightTint = night != null)
            DayLightLayer(motion, synth = night == null, reduceMotion = reduce, tabletopY = geo.tabletopY) // v0.7 (B): Room follows the clock
            val nightScene = remember(geo, spec.night.unfolded, night != null) { NightScene.room(geo, spec.night.unfolded, night != null) }
            NightLayer(motion, nightScene, reduce)
            AmbientLayer(u.ambient, geo.fit, motion, night = { max(motion.dim, DayLight.nightMix) }, reduceMotion = reduce) // v2.0
            EggEtchLayer(motion, geo.center, geo.recRx, geo.recRy, geo.lamp)
            LyricsScrim(motion) { reveal.value }
        }
        // v2.0: sideways, the bar lies over the bottom of the room; its seam (the seek line) is the bar's top.
        val barH = hPx * LANDSCAPE_BAR_FRACTION
        val seamY = if (bar) hPx - barH else deckH
        if (bar) {
            LandscapeBar(
                state, spec, status, lyricLine,
                lyricsDim = { reveal.value },
                modifier = Modifier
                    .offset { IntOffset(0, seamY.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { barH.toDp() }),
            )
        } else {
            LowerPanel(
                state, spec, lowerStyle, lowerArt, status, lyricLine,
                bottomInset = navBottom,
                lyricsDim = { reveal.value },
                blendPx = blendPx,
                modifier = Modifier
                    .offset { IntOffset(0, deckH.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { (hPx - deckH).coerceAtLeast(1f).toDp() }),
            )
        }
        // The seek line on the seam where the deck's tabletop ends and the lower panel begins. Its 44 dp
        // touch target is centred on the line, shortened above only if the record box or the volume
        // control comes closer than 22 dp to the seam.
        val half = with(density) { SEEK_HALF.toPx() }
        val volBottom = vol?.let { geo.fit.y(maxOf(it.cy, it.y1, it.y2)) + maxOf(it.r, it.len) * geo.fit.dstW } ?: 0f
        val obstacle = maxOf(box.bottom, volBottom)
        val above = if (bar) half else (deckH - obstacle).coerceIn(with(density) { 10.dp.toPx() }, half)
        Box(
            Modifier
                .offset { IntOffset(0, (seamY - above).roundToInt()) }
                .fillMaxWidth()
                .height(with(density) { (above + half).toDp() })
                .graphicsLayer { alpha = (1f - max(0.5f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) },
        ) {
            SeekLine(
                state,
                Modifier.fillMaxSize(),
                lineFromTop = with(density) { above.toDp() },
                rest = 0.42f, // 2.0.1: a clearer thin line on the unfolded seam
            ) { up, startY ->
                // Vertical swipes keep working here: up opens the crate (deck and lower panel), down on the deck opens search.
                if (up) {
                    ui.openCrate()
                } else if (startY < above) {
                    ui.searchOpen = true
                }
            }
        }
        // The pilot light on the plinth's front face: the skin's spot, else one near the front-left corner.
        val jw = u.jewel
        val jewelAt = if (jw != null) {
            geo.fit.pt(jw.x, jw.y)
        } else {
            Offset(
                max(geo.center.x - geo.platRx * 1.15f, with(density) { 28.dp.toPx() }),
                geo.plinthFrontY + geo.fit.dstH * 0.012f,
            )
        }
        val pilotPx = pilotSizePx(jw?.r ?: 0.007f, geo.fit.dstW, density.density)
        // v1.0.12: "ONDELUNE" engraved on the left of the plinth's front face, the pilot light right after it.
        val etch = remember(geo, u.etch, jw, jewelAt, pilotPx, skin.canvasDisplay) {
            etchLayout(u.etch, jw, jewelAt, geo.fit, pilotPx * 0.5f, density.density, skin.canvasDisplay)
        }
        val jewelC = etch.jewel
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            PlinthEtch(
                etch, plate, nightPlate.nightFor(plate), geo.fit,
                night = { max(motion.dim, DayLight.nightMix) },
                onTap = {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    ui.lyricsOpen = !ui.lyricsOpen
                },
                onLongPress = { ui.rearOpen = true },
            )
        }
        if (jewelC.y in 0f..(deckH - with(density) { 8.dp.toPx() }) && jewelC.x in 0f..wPx) {
            PilotAt(state, jewelC, etch.pilotSize(pilotPx), wPx, with(density) { statusTop.toPx() })
        }
        // v0.9 B: the next-track slip, on a free part of the table (hidden when there is none).
        val slipPx = rememberSlipSizePx()
        val slipTop = with(density) { statusTop.toPx() + 120.dp.toPx() }
        val slipBottom = deckH - with(density) { SEEK_HALF.toPx() + 4.dp.toPx() }
        val slipMargin = with(density) { 20.dp.toPx() }
        val slipAt = remember(geo, jewelC, wPx, slipTop, slipBottom, slipPx) {
            val extra = ArrayList<Rect>(2)
            volumeArea(geo, u.volume)?.let { extra += it }
            extra += rectAround(jewelC, with(density) { 24.dp.toPx() })
            deckSlipSpot(geo, wPx, slipTop, slipBottom, slipPx.width, slipPx.height, slipMargin, extra)
        }
        NowSlipLayer(state, slipAt) { reveal.value }
        // The lyrics, in the upper-middle of the deck, over the dimmed scene.
        val lyricsTop = statusTop + 118.dp
        LyricsOverlay(
            state, lyrics, reveal,
            Modifier
                .offset(y = lyricsTop)
                .fillMaxWidth()
                .height(with(density) { (deckH * 0.86f).toDp() - lyricsTop }.coerceAtLeast(120.dp)),
        )
        // v1.0.11: no wordmark over the room: "Ondelune" is etched in every record's run-out (see drawRunoutEtch).
        // Lyrics: the right-edge strip; the rear panel: the settings coin.
        // Hotspots sit on top so they stay active in lights-down mode.
        if (lamp != null && lamp.y < deckH) {
            LampHotspot(lamp, geo.lampR, lampActions)
        } else {
            GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 14.dp, end = 14.dp + COIN_CLEARANCE)) // v0.9 A: left of the coin
        }
        RightEdgeLyricsZone { ui.lyricsOpen = true }
        // v0.9.8: the crate's tap target sits above the right-edge lyrics strip and every other hotspot but the coin
        // (the strip used to swallow taps on crates at the screen edge). At least 56 dp, centred on the box.
        if (!ui.lyricsOpen) { // v1.0.3: the crate opens in Suite and Candlelit too
            val minT = with(density) { 56.dp.toPx() }
            val tw = max(box.width, minT)
            val th = max(box.height, minT)
            val tx = (box.center.x - tw / 2f).coerceIn(0f, max(0f, wPx - tw))
            val ty = (box.center.y - th / 2f).coerceIn(0f, max(0f, deckH - th))
            Box(
                Modifier
                    .offset { IntOffset(tx.roundToInt(), ty.roundToInt()) }
                    .size(with(density) { tw.toDp() }, with(density) { th.toDp() })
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
        SettingsCoinCorner(state, top = statusTop + 14.dp, end = 14.dp) // v0.9 A: the Settings coin
    }
}

/** Share of the unfolded window height given to the deck; the lower panel takes the rest. */
const val DECK_FRACTION = 0.70f

/** Half of the seek line's 44 dp touch target; the lower panel keeps its own content below it. */
val SEEK_HALF = 22.dp

/** A thin warm glow along the record box's top edge and a soft highlight that pops, as if the lid lifted. */
@Composable
fun RecordBoxHighlight(box: Rect, progress: () -> Float, skin: SkinUi) {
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
