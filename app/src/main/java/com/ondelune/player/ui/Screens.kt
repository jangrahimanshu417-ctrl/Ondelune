package com.ondelune.player.ui

import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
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
import com.ondelune.player.audio.OutputMode
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.skin.SkinSpec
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

/** The unfolded room (and the tabletop posture, which animates the deck into the top half). */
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
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val view = LocalView.current
    val deckFrac by animateFloatAsState(if (tabletop) hingeFraction else 1f, tween(700), label = "deckFrac")
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val deckH = (hPx * deckFrac).coerceAtLeast(1f)
        val u = spec.unfolded
        val imgW = plate?.width?.toFloat() ?: u.imageW.toFloat()
        val imgH = plate?.height?.toFloat() ?: u.imageH.toFloat()
        val focusY = if (tabletop) u.platter.cy + 0.03f else 0.5f
        val geo = remember(wPx, deckH, u, imgW, imgH, focusY) {
            val fit = PlateFit.fill(
                wPx, deckH, imgW, imgH,
                focusX = u.platter.cx,
                focusY = focusY,
                keepX0 = u.platter.cx - u.platter.rx * 1.12f,
                keepX1 = max(u.armBase.x + 0.07f, u.platter.cx + u.platter.rx * 1.12f),
            )
            RoomGeo(u, fit)
        }
        val deckHdp = with(density) { deckH.toDp() }
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }

        RoomDeck(
            Modifier.fillMaxWidth().height(deckHdp).clipToBounds(),
            geo, plate, vinyl, art, motion, skin, deckActions,
        )
        if (tabletop || deckFrac < 0.98f) {
            Box(
                Modifier
                    .offset { IntOffset(0, deckH.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { (hPx - deckH).coerceAtLeast(0f).toDp() })
                    .background(Brush.verticalGradient(listOf(skin.background.shade(0.8f), Color(0xFF020306)))),
            )
        }

        val lamp = geo.lamp
        SideEffect { state.lampAnchor = lamp }
        val stripTopPx = if (tabletop || deckFrac < 0.98f) deckH else max(geo.tabletopY, hPx * 0.5f)

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            Box(
                Modifier
                    .offset { IntOffset((geo.crateTab.x - 60.dp.toPx()).roundToInt(), (geo.crateTab.y - 18.dp.toPx()).roundToInt()) }
                    .size(width = 120.dp, height = 36.dp)
                    .tap {
                        view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                        SoundFx.play(SoundFx.Kind.SLIDE)
                        ui.openCrate()
                    },
            )
            Wordmark(Modifier.padding(start = 28.dp, top = statusTop + 18.dp)) { ui.rearOpen = true }

            val stripTop = with(density) { stripTopPx.toDp() }
            val bottomRoom = with(density) { (hPx - stripTopPx).coerceAtLeast(0f).toDp() }
            Column(
                Modifier
                    .offset(y = stripTop)
                    .fillMaxWidth()
                    .height(bottomRoom),
            ) {
                NowPlayingStrip(state, status, lyricLine, Modifier.fillMaxWidth().padding(horizontal = 32.dp)) { ui.outputOpen = true }
                if (tabletop) {
                    Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                        TransportRow(spec.buttons, state.now.isPlaying, big = true, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() })
                    }
                    SleeveRow(state, Modifier.fillMaxWidth().weight(1f).padding(bottom = navBottom + 8.dp)) { ui.openCrate() }
                } else {
                    SleeveRow(state, Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp)) { ui.openCrate() }
                    Box(Modifier.fillMaxWidth().padding(bottom = navBottom + 22.dp, top = 4.dp), contentAlignment = Alignment.Center) {
                        TransportRow(spec.buttons, state.now.isPlaying, big = true, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() })
                    }
                }
            }
        }
        if (ui.lightsDown) {
            // In lights-down mode the hidden controls must not react; the record and the lamp still do.
            Box(
                Modifier
                    .offset { IntOffset(0, stripTopPx.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { (hPx - stripTopPx).coerceAtLeast(0f).toDp() })
                    .pointerInput(Unit) { detectTapGestures { } },
            )
        }
        // Hotspots sit on top so they stay active in lights-down mode.
        if (lamp != null) {
            LampHotspot(lamp, geo.lampR, lampActions)
        } else {
            GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 14.dp, end = 14.dp))
        }
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}

/** "Moonrise": the cover screen with a huge record rising from the top edge. */
@Composable
fun CoverScreen(
    state: AppState,
    spec: SkinSpec,
    plate: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    deckActions: DeckActions,
    lampActions: LampActions,
    prefsVersion: Int,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val now = state.now
    val track = state.current
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val dens = LocalDensity.current
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val geo = remember(w, h) { CoverGeo(w, h) }
        val statusTop = with(dens) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(dens) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val glow = skin.glow
        val bg = skin.background
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val fit = plate?.let { PlateFit.fill(size.width, size.height, it.width.toFloat(), it.height.toFloat(), 0.5f, 0.3f, 0f, 1f) }
                    val velvet = Brush.verticalGradient(0f to bg.shade(1.2f), 0.6f to bg, 1f to bg.shade(0.45f))
                    val sideGlow = Brush.radialGradient(listOf(glow.copy(alpha = 0.16f), Color.Transparent), Offset(0f, size.height * 0.42f), size.width * 0.7f)
                    onDrawBehind {
                        if (plate != null && fit != null) {
                            drawPlate(plate, fit)
                        } else {
                            drawRect(velvet)
                            drawRect(sideGlow)
                        }
                    }
                },
        )
        CoverRecord(Modifier.fillMaxSize(), geo, vinyl, art, motion, skin, deckActions)

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            val readout = status.track?.readout() ?: track?.let { t ->
                val r = t.sampleRate
                if (r != null) "${t.bits ?: 16}/${if (r % 1000 == 0) "${r / 1000}" else "%.1f".format(r / 1000.0)}" else t.codec
            } ?: ""
            Text(
                readout,
                color = if (status.bitPerfectActive) LampGreen.copy(alpha = 0.9f) else skin.accent,
                fontFamily = skin.display,
                fontSize = 15.sp,
                letterSpacing = 1.sp,
                modifier = Modifier
                    .padding(start = 22.dp, top = statusTop + 14.dp)
                    .tapAndHold(onTap = { ui.outputOpen = true }, onLongPress = { ui.rearOpen = true })
                    .padding(8.dp),
            )
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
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
                    .padding(bottom = navBottom + 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val scale = remember(prefsVersion) { Prefs.coverTitleScale }
                Text(
                    track?.title ?: now.title.ifEmpty { "Drop the needle" },
                    color = skin.text,
                    fontFamily = skin.display,
                    fontSize = (42f * scale).sp,
                    lineHeight = (46f * scale).sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 26.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    track?.artist ?: now.artist.ifEmpty { "Swipe up for your crate" },
                    color = skin.accent,
                    fontFamily = skin.displayItalic,
                    fontStyle = FontStyle.Italic,
                    fontSize = (24f * scale).sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 26.dp),
                )
                Spacer(Modifier.height(34.dp))
                TransportRow("line-glyph", now.isPlaying, big = true, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() })
                Spacer(Modifier.height(30.dp))
                VolumeLine(
                    bitPerfect = status.mode == OutputMode.BIT_PERFECT && status.deviceIsUsb,
                    modifier = Modifier.padding(horizontal = 44.dp),
                )
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier
                        .size(width = 64.dp, height = 22.dp)
                        .tap { ui.openCrate() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(width = 34.dp, height = 2.dp).background(skin.accent.copy(alpha = 0.45f)))
                }
            }
        }
        if (ui.lightsDown) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.55f).pointerInput(Unit) { detectTapGestures { } })
        }
        GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 10.dp, end = 10.dp).offset(x = (-30).dp, y = 30.dp))
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}
