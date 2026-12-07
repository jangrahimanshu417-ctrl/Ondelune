package com.ondelune.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.audio.khz
import com.ondelune.player.library.Track
import com.ondelune.player.library.rememberLargeAlbumArt
import com.ondelune.player.skin.SkinSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Title and artist for the cover captions. */
private fun coverTitle(state: AppState): String = state.current?.title ?: state.now.title.ifEmpty { "Drop the needle" }

private fun coverArtist(state: AppState): String = state.current?.artist ?: state.now.artist.ifEmpty { "Swipe up for your crate" }

/** "FLAC · 24-bit · 96 kHz", or "AAC · 256 kbps · 44.1 kHz" for lossy files, from the real stream when known. */
fun formatLine(track: Track?, status: OutputStatus): String {
    val f = status.track
    val parts = ArrayList<String>()
    if (f != null && f.codecName != "Unknown") {
        parts += f.codecName
        if (f.isLossless) {
            f.bitsPerSample?.takeIf { it > 0 }?.let { parts += "$it-bit" }
        } else {
            f.bitrate?.takeIf { it > 0 }?.let { parts += "${(it + 500) / 1000} kbps" }
        }
        f.sampleRate?.takeIf { it > 0 }?.let { parts += khz(it) }
    } else if (track != null) {
        parts += track.codec
        if (track.isLossless) track.bits?.takeIf { it > 0 }?.let { parts += "$it-bit" }
        track.sampleRate?.takeIf { it > 0 }?.let { parts += khz(it) }
    }
    return parts.joinToString(" · ")
}

/** The small crescent brand mark. */
@Composable
fun CrescentMark(size: Dp = 14.dp, modifier: Modifier = Modifier, alpha: Float = 0.85f) {
    val skin = LocalSkin.current
    Canvas(modifier.size(size)) {
        drawPath(crescentPath(Offset(this.size.width * 0.55f, this.size.height / 2f), this.size.minDimension * 0.42f), skin.accentBright.copy(alpha = alpha))
    }
}

/** The cover screen in one of four styles. All share the v0.2 gesture map, the readout and the glow. */
@Composable
fun CoverScreen(
    state: AppState,
    spec: SkinSpec,
    style: String,
    backdrop: ImageBitmap?,
    tonearmArt: ImageBitmap?,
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
    val track = state.current
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val dens = LocalDensity.current
        val statusTop = with(dens) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(dens) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val scale = remember(prefsVersion) { Prefs.coverTitleScale }

        CoverBackdrop(backdrop, spec)
        when (style) {
            "record" -> RecordCover(state, vinyl, art, deckActions, statusTop, navBottom, scale)
            "tonearm" -> TonearmCover(state, tonearmArt, deckActions, navBottom, scale)
            "liner" -> LinerCover(state, vinyl, art, status, deckActions, statusTop, navBottom, scale)
            else -> SleeveCover(state, vinyl, deckActions, statusTop, navBottom, scale)
        }

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = chromeAlpha(motion) }) {
            val readout = status.track?.readout() ?: track?.let { t ->
                val r = t.sampleRate
                if (r != null) "${t.bits ?: 16}/${if (r % 1000 == 0) "${r / 1000}" else "%.1f".format(r / 1000.0)}" else t.codec
            } ?: ""
            Text(
                readout,
                color = if (status.directActive) LampGreen.copy(alpha = 0.9f) else skin.accent,
                fontFamily = skin.display,
                fontSize = 14.sp,
                letterSpacing = 1.4.sp,
                modifier = Modifier
                    .padding(start = 18.dp, top = statusTop + 10.dp)
                    .tapAndHold(onTap = { ui.outputOpen = true }, onLongPress = { ui.rearOpen = true })
                    .padding(8.dp),
            )
        }
        if (ui.lightsDown) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.45f).pointerInput(Unit) { detectTapGestures { } })
        }
        GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 6.dp, end = 10.dp))
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}

private fun chromeAlpha(motion: DeckMotion): Float =
    (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f)

/** The skin's cover backdrop (or its v1 cover plate), else a velvet gradient with a soft side glow. */
@Composable
private fun CoverBackdrop(backdrop: ImageBitmap?, spec: SkinSpec) {
    val bg = spec.palette.background
    val glow = spec.palette.glow
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val fit = backdrop?.let { CoverFit.of(size.width, size.height, it.width.toFloat(), it.height.toFloat(), 0.5f, 0.4f) }
                val velvet = Brush.verticalGradient(0f to bg.shade(1.25f), 0.6f to bg, 1f to bg.shade(0.4f))
                val sideGlow = Brush.radialGradient(listOf(glow.copy(alpha = 0.16f), Color.Transparent), Offset(0f, size.height * 0.38f), size.width * 0.8f)
                onDrawBehind {
                    drawRect(bg)
                    val drawn = backdrop != null && fit != null && drawCovered(backdrop, fit)
                    if (!drawn) {
                        drawRect(velvet)
                        drawRect(sideGlow)
                    }
                }
            },
    )
}

/** Record-plane mapping for a circle. */
private fun circlePlane(c: Offset, r: Float): (Offset) -> Offset = { p -> Offset((p.x - c.x) / r, (p.y - c.y) / r) }

/** Record-plane mapping for a rectangle (its inscribed ellipse counts as "on the record"). */
private fun rectPlane(rect: Rect): (Offset) -> Offset = { p ->
    Offset((p.x - rect.center.x) / (rect.width / 2f).coerceAtLeast(1f), (p.y - rect.center.y) / (rect.height / 2f).coerceAtLeast(1f))
}

private fun sheenFor(motion: DeckMotion): Float = 30f + motion.tiltX * 12f + 9f * sin(motion.time * 0.28f)

/** Lights-down and the inscription's darkness, with a pool around the record. */
private fun DrawScope.coverDarkness(motion: DeckMotion, c: Offset, r: Float, layer: Paint, pool: Brush) {
    val dark = max(motion.lights, motion.eggAlpha * 0.92f)
    drawDarkness(dark, c, r, r, null, 0f, layer, pool, null)
}

// ---------------------------------------------------------------- "record"

@Composable
private fun BoxWithConstraintsScope.RecordCover(
    state: AppState,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    actions: DeckActions,
    statusTop: Dp,
    navBottom: Dp,
    scale: Float,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val dens = LocalDensity.current
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val r = min(w * 0.56f, h * 0.34f)
    val c = Offset(w / 2f, max(h * 0.40f, with(dens) { (statusTop + 24.dp).toPx() } + r * 0.6f))
    val pose = remember { SwapPose() }
    val paints = remember { DeckPaints() }
    val plane = rememberUpdatedState(circlePlane(c, r))
    val acts = rememberUpdatedState(actions)
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val spec = skin.spec
                val rec = RecordCache(c, r, skin.accent, motion.warmth)
                val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                val label = skin.accent.shade(0.35f)
                val layer = Paint()
                val pool = Brush.radialGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent, center = c, radius = r * 1.5f)
                val slide = size.height * 0.6f
                onDrawBehind {
                    pose.update(motion.change)
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl?.takeIf { it.isAlive() },
                        art = if (pose.old) motion.change.outArt else art,
                        tint = tint,
                        labelColor = label,
                        ySquash = 1f,
                        sheenAngle = sheenFor(motion),
                        lampAngle = 160f + motion.tiltY * 8f,
                        lampStrength = 0.4f * motion.lampOn * motion.sleepDim,
                        offset = Offset(0f, pose.offset * slide),
                        zoom = pose.zoom,
                        overArt = if (!pose.old) motion.change.outArt else null,
                        overAlpha = pose.fade,
                    )
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(c, r * 0.36f, 1f, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    coverDarkness(motion, c, r, layer, pool)
                }
            }
            .deckGestures(plane, acts),
    )
    val top = with(dens) { (c.y + r).toDp() } + 22.dp
    Column(
        Modifier
            .offset(y = top)
            .fillMaxWidth()
            .padding(bottom = navBottom)
            .graphicsLayer { alpha = chromeAlpha(motion) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CoverCaption(coverTitle(state), coverArtist(state), scale, spaced = true)
        Spacer(Modifier.height(6.dp))
        SeekHairline(state, Modifier.fillMaxWidth(0.84f).height(44.dp), slim = true)
    }
    CrescentMark(12.dp, Modifier.align(Alignment.BottomCenter).padding(bottom = navBottom + 18.dp).graphicsLayer { alpha = chromeAlpha(motion) })
}

@Composable
private fun CoverCaption(title: String, artist: String, scale: Float, spaced: Boolean) {
    val skin = LocalSkin.current
    Text(
        title,
        color = skin.text,
        fontFamily = skin.display,
        fontSize = (26f * scale).sp,
        lineHeight = (31f * scale).sp,
        letterSpacing = if (spaced) 1.6.sp else 0.4.sp,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 30.dp),
    )
    Spacer(Modifier.height(4.dp))
    Text(
        artist,
        color = skin.accent,
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = (17f * scale).sp,
        letterSpacing = 0.6.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 30.dp),
    )
}

// ---------------------------------------------------------------- "sleeve" (default)

@Composable
private fun BoxWithConstraintsScope.SleeveCover(
    state: AppState,
    vinyl: ImageBitmap?,
    actions: DeckActions,
    statusTop: Dp,
    navBottom: Dp,
    scale: Float,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val dens = LocalDensity.current
    val track = state.current
    val bigArt = rememberLargeAlbumArt(track?.albumId, track)
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val captionPx = with(dens) { (150.dp + navBottom).toPx() }
    val topLimit = with(dens) { (statusTop + 52.dp).toPx() }
    val avail = (h - captionPx - topLimit).coerceAtLeast(h * 0.3f)
    val s = min(w * 0.86f, avail / (1f + 0.94f * 0.36f))
    val sleeveBottom = h - captionPx
    val sleeveTop = sleeveBottom - s
    val sleeve = Rect(w / 2f - s / 2f, sleeveTop, w / 2f + s / 2f, sleeveBottom)
    val recR = s * 0.47f

    val peek = remember { Animatable(if (state.now.isPlaying) 0.33f else 0.25f) }
    LaunchedEffect(state.now.isPlaying) {
        peek.animateTo(if (state.now.isPlaying) 0.33f else 0.25f, spring(dampingRatio = 0.82f, stiffness = 90f))
    }
    val pose = remember { SwapPose() }
    val paints = remember { DeckPaints() }
    val gestureRect = Rect(sleeve.left, sleeve.top - recR * 2f * 0.36f, sleeve.right, sleeve.bottom)
    val plane = rememberUpdatedState(rectPlane(gestureRect))
    val acts = rememberUpdatedState(actions)
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val spec = skin.spec
                val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                val label = skin.accent.shade(0.35f)
                val layer = Paint()
                val sheet = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.18f)),
                    sleeve.topLeft, sleeve.bottomRight,
                )
                val corner = CornerRadius(s * 0.008f)
                val rec = RecordCache(Offset(w / 2f, sleeveTop + recR), recR, skin.accent, motion.warmth)
                onDrawBehind {
                    pose.update(motion.change)
                    val out = peek.value * (1f - kotlin.math.abs(pose.offset))
                    // Sleeve shadow on the backdrop.
                    for (i in 1..4) {
                        val g = s * 0.012f * i
                        drawRoundRect(Color.Black.copy(alpha = 0.10f), Offset(sleeve.left - g * 0.6f, sleeve.top + g * 0.8f), Size(s + g * 1.2f, s + g * 0.9f), CornerRadius(g + corner.x))
                    }
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl?.takeIf { it.isAlive() },
                        art = if (pose.old) motion.change.outArt else bigArt,
                        tint = tint,
                        labelColor = label,
                        ySquash = 1f,
                        sheenAngle = sheenFor(motion),
                        lampAngle = 150f + motion.tiltY * 8f,
                        lampStrength = 0.35f * motion.lampOn * motion.sleepDim,
                        offset = Offset(0f, -out * recR * 2f),
                        overArt = if (!pose.old) motion.change.outArt else null,
                        overAlpha = pose.fade,
                    )
                    // The sleeve's mouth shades the record just above its edge.
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)), sleeve.top - s * 0.03f, sleeve.top),
                        Offset(sleeve.left, sleeve.top - s * 0.03f),
                        Size(s, s * 0.03f),
                    )
                    val cover = if (pose.old) motion.change.outArt else bigArt
                    if (cover != null && cover.isAlive()) {
                        val side = min(cover.width, cover.height)
                        drawImage(
                            cover,
                            srcOffset = IntOffset((cover.width - side) / 2, (cover.height - side) / 2),
                            srcSize = IntSize(side, side),
                            dstOffset = IntOffset(sleeve.left.roundToInt(), sleeve.top.roundToInt()),
                            dstSize = IntSize(s.roundToInt(), s.roundToInt()),
                            filterQuality = FilterQuality.High,
                        )
                    } else {
                        drawRect(placeholderBrush(track?.album ?: "Ondelune"), sleeve.topLeft, sleeve.size)
                        drawCircle(skin.accent.copy(alpha = 0.35f), s * 0.18f, sleeve.center, style = Stroke(1.2f * density))
                    }
                    val fading = motion.change.outArt
                    if (!pose.old && pose.fade > 0.01f && fading != null && fading.isAlive()) {
                        // The old cover dissolves away over the new one.
                        val fs = min(fading.width, fading.height)
                        drawImage(
                            fading,
                            srcOffset = IntOffset((fading.width - fs) / 2, (fading.height - fs) / 2),
                            srcSize = IntSize(fs, fs),
                            dstOffset = IntOffset(sleeve.left.roundToInt(), sleeve.top.roundToInt()),
                            dstSize = IntSize(s.roundToInt(), s.roundToInt()),
                            alpha = pose.fade.coerceIn(0f, 1f),
                            filterQuality = FilterQuality.High,
                        )
                    }
                    drawRect(sheet, sleeve.topLeft, sleeve.size)
                    drawLine(Color.White.copy(alpha = 0.28f), sleeve.topLeft, Offset(sleeve.right, sleeve.top), 1f * density)
                    drawRect(Color.Black.copy(alpha = 0.25f), sleeve.topLeft, sleeve.size, style = Stroke(1f))
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(sleeve.center, s * 0.3f, 1f, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    val pool = Brush.radialGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent, center = sleeve.center, radius = s * 0.8f)
                    coverDarkness(motion, sleeve.center, s * 0.62f, layer, pool)
                }
            }
            .deckGestures(plane, acts),
    )
    Column(
        Modifier
            .offset(y = with(dens) { sleeveBottom.toDp() } + 20.dp)
            .fillMaxWidth()
            .graphicsLayer { alpha = chromeAlpha(motion) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // A museum caption: title, artist, and the album in small caps.
        CoverCaption(coverTitle(state), coverArtist(state), scale * 0.92f, spaced = true)
        val album = track?.let { t -> t.album + if (t.year > 0) " · ${t.year}" else "" }
        if (!album.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            SmallCaps(album, skin.textDim, Modifier.padding(horizontal = 30.dp), size = 9.sp, spacing = 2.4.sp)
        }
        Spacer(Modifier.height(4.dp))
        SeekHairline(state, Modifier.fillMaxWidth(0.84f).height(44.dp), slim = true)
    }
    CrescentMark(12.dp, Modifier.align(Alignment.BottomCenter).padding(bottom = navBottom + 16.dp).graphicsLayer { alpha = chromeAlpha(motion) })
}

// ---------------------------------------------------------------- "tonearm"

@Composable
private fun BoxWithConstraintsScope.TonearmCover(
    state: AppState,
    tonearmArt: ImageBitmap?,
    actions: DeckActions,
    navBottom: Dp,
    scale: Float,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val dens = LocalDensity.current
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val upper = Rect(0f, 0f, w, h * 0.60f)
    val plane = rememberUpdatedState(rectPlane(upper))
    val acts = rememberUpdatedState(actions)
    val paints = remember { DeckPaints() }
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val fit = tonearmArt?.let { CoverFit.of(size.width, size.height, it.width.toFloat(), it.height.toFloat(), 0.5f, 0.3f) }
                val bg = skin.background
                val grooveC = Offset(w * 0.5f, h * 1.2f)
                val fade = Brush.verticalGradient(listOf(Color.Transparent, bg.shade(0.6f)), h * 0.42f, h * 0.66f)
                val sheen = Brush.sweepGradient(
                    0f to Color.Transparent,
                    0.47f to Color.Transparent,
                    0.5f to Color.White.copy(alpha = 0.55f),
                    0.53f to Color.Transparent,
                    1f to Color.Transparent,
                    center = grooveC,
                )
                val metal = metalFor(skin.spec.arm.style)
                val layer = Paint()
                val pool = Brush.radialGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent, center = Offset(w / 2f, h * 0.3f), radius = w * 0.6f)
                onDrawBehind {
                    val drawn = tonearmArt != null && fit != null && drawCovered(tonearmArt, fit)
                    if (!drawn) drawProceduralTonearm(w, h, grooveC, metal, skin)
                    // A slow groove sheen while the record turns; nothing here follows the music's level.
                    val playing = (motion.velocity / 200f).coerceIn(0f, 1f)
                    if (playing > 0.01f) {
                        clipRect(0f, 0f, w, h * 0.6f) {
                            rotate(motion.time * 7f % 360f, grooveC) {
                                drawCircle(sheen, h * 1.2f, grooveC, alpha = 0.13f * playing, blendMode = BlendMode.Screen)
                            }
                        }
                    }
                    drawRect(fade, Offset(0f, h * 0.42f), Size(w, h * 0.58f))
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(Offset(w / 2f, h * 0.3f), w * 0.3f, 1f, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    coverDarkness(motion, Offset(w / 2f, h * 0.3f), w * 0.4f, layer, pool)
                }
            }
            .deckGestures(plane, acts),
    )
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(bottom = navBottom + 14.dp)
            .graphicsLayer { alpha = chromeAlpha(motion) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            coverTitle(state).uppercase(),
            color = skin.text,
            fontFamily = skin.display,
            fontSize = (18f * scale).sp,
            letterSpacing = 4.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 30.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            coverArtist(state),
            color = skin.accent,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = (16f * scale).sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 30.dp),
        )
        Spacer(Modifier.height(with(dens) { (h * 0.03f).toDp() }.coerceIn(12.dp, 30.dp)))
        TransportRow("line-glyph", state.now.isPlaying, big = false, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() }, mainSize = 54.dp)
        Spacer(Modifier.height(14.dp))
        CrescentMark(12.dp)
    }
}

/** Fallback for a missing tonearm macro: a giant record's grooves and a headshell drawn in code. */
private fun DrawScope.drawProceduralTonearm(w: Float, h: Float, grooveC: Offset, metal: Metal, skin: SkinUi) {
    val bg = skin.background
    drawRect(Brush.verticalGradient(listOf(Color(0xFF060607), bg.shade(0.7f)), 0f, h))
    clipRect(0f, 0f, w, h * 0.66f) {
        drawCircle(Brush.radialGradient(listOf(Color(0xFF161618), Color(0xFF050506)), grooveC, h * 1.2f), h * 1.2f, grooveC)
        var r = h * 0.62f
        var i = 0
        while (r < h * 1.2f) {
            drawCircle(Color.White.copy(alpha = if (i % 7 == 0) 0.07f else 0.025f), r, grooveC, style = Stroke(1f))
            r += h * 0.0045f
            i++
        }
    }
    // Headshell and cartridge resting in the groove.
    val tip = Offset(w * 0.47f, h * 0.36f)
    val dir = Offset(0.62f, -0.78f)
    val len = h * 0.42f
    val end = Offset(tip.x + dir.x * len, tip.y + dir.y * len)
    drawLine(Color.Black.copy(alpha = 0.5f), tip + Offset(w * 0.02f, h * 0.02f), end + Offset(w * 0.02f, h * 0.02f), w * 0.05f)
    drawLine(metal.dark, tip + Offset(dir.x * len * 0.18f, dir.y * len * 0.18f), end, w * 0.04f)
    drawLine(metal.light, tip + Offset(dir.x * len * 0.18f, dir.y * len * 0.18f), end, w * 0.012f)
    val shell = Rect(tip.x - w * 0.09f, tip.y - h * 0.07f, tip.x + w * 0.11f, tip.y + h * 0.01f)
    rotate(-38f, tip) {
        drawRoundRect(Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), shell.top, shell.bottom), shell.topLeft, shell.size, CornerRadius(w * 0.012f))
        drawRect(Color(0xFF0C0C0E), Offset(tip.x - w * 0.05f, tip.y - h * 0.005f), Size(w * 0.09f, h * 0.035f))
    }
    drawLine(metal.spec.copy(alpha = 0.8f), tip, tip + Offset(0f, h * 0.012f), 1.5f * density)
}

// ---------------------------------------------------------------- "liner"

@Composable
private fun BoxWithConstraintsScope.LinerCover(
    state: AppState,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    actions: DeckActions,
    statusTop: Dp,
    navBottom: Dp,
    scale: Float,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val dens = LocalDensity.current
    val track = state.current
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val r = min(w * 0.175f, h * 0.12f)
    val c = Offset(w / 2f, with(dens) { (statusTop + 56.dp).toPx() } + r)
    val pose = remember { SwapPose() }
    val paints = remember { DeckPaints() }
    val plane = rememberUpdatedState(circlePlane(c, r * 1.4f))
    val acts = rememberUpdatedState(actions)
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val spec = skin.spec
                val rec = RecordCache(c, r, skin.accent, motion.warmth)
                val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                val label = skin.accent.shade(0.35f)
                val layer = Paint()
                val pool = Brush.radialGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent, center = c, radius = r * 1.6f)
                onDrawBehind {
                    pose.update(motion.change)
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl?.takeIf { it.isAlive() },
                        art = if (pose.old) motion.change.outArt else art,
                        tint = tint,
                        labelColor = label,
                        ySquash = 1f,
                        sheenAngle = sheenFor(motion),
                        lampAngle = 160f,
                        lampStrength = 0.3f * motion.lampOn * motion.sleepDim,
                        offset = Offset(0f, -pose.offset * (c.y + r * 1.2f)),
                        zoom = pose.zoom,
                        overArt = if (!pose.old) motion.change.outArt else null,
                        overAlpha = pose.fade,
                    )
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(c, r * 0.36f, 1f, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    coverDarkness(motion, c, r, layer, pool)
                }
            }
            .deckGestures(plane, acts),
    )
    val top = with(dens) { (c.y + r).toDp() }
    val below = with(dens) { (h - c.y - r).coerceAtLeast(0f).toDp() }
    Column(
        Modifier
            .offset(y = top)
            .fillMaxWidth()
            .height(below)
            .padding(bottom = navBottom + 34.dp)
            .graphicsLayer { alpha = chromeAlpha(motion) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            coverTitle(state),
            color = skin.text,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = (40f * scale).sp,
            lineHeight = (44f * scale).sp,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            coverArtist(state).uppercase(),
            color = skin.accent,
            fontFamily = skin.display,
            fontSize = (13f * scale).sp,
            letterSpacing = 4.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 30.dp),
        )
        Spacer(Modifier.height(18.dp))
        Box(Modifier.width(48.dp).height(1.dp).background(skin.accent.copy(alpha = 0.7f)))
        Spacer(Modifier.height(18.dp))
        val album = track?.let { t -> t.album + if (t.year > 0) " · ${t.year}" else "" } ?: state.now.album
        if (album.isNotBlank()) {
            Text(
                album,
                color = skin.text.copy(alpha = 0.78f),
                fontFamily = skin.display,
                fontSize = 15.sp,
                letterSpacing = 0.8.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 30.dp),
            )
            Spacer(Modifier.height(10.dp))
        }
        val fmt = formatLine(track, status)
        if (fmt.isNotEmpty()) {
            Text(
                fmt.uppercase(),
                color = if (status.directActive) LampGreen.copy(alpha = 0.85f) else skin.textDim,
                fontFamily = skin.body,
                fontSize = 9.sp,
                letterSpacing = 2.6.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
    Text(
        "Ondelune",
        color = skin.accent.copy(alpha = 0.75f),
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = 12.sp,
        letterSpacing = 1.2.sp,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = navBottom + 14.dp)
            .graphicsLayer { alpha = chromeAlpha(motion) },
    )
}
