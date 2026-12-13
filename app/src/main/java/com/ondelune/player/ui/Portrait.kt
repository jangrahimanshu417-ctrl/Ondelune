package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Shadow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.rememberLargeAlbumArt
import com.ondelune.player.skin.HeroSpec
import com.ondelune.player.skin.NightSpec
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.PortraitSpec
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore
import com.ondelune.player.skin.SleeveSpec
import com.ondelune.player.skin.VolumeSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Share of the portrait screen's height given to the lower area (30–35%); the hero takes the rest. */
const val PORTRAIT_LOWER = 0.32f

/**
 * The portrait screen is used for every portrait window that is not the unfolded Fold layout: the cover
 * screen, ordinary phones and split screen. The unfolded Fold (nearly square) keeps its room, and
 * tabletop keeps its own layout.
 */
fun usesPortrait(widthDp: Int, heightDp: Int, tabletop: Boolean): Boolean =
    !tabletop && (widthDp < 600 || heightDp > widthDp * 1.3f)

fun isMinimalView(view: String): Boolean = view == "minimal-record" || view == "minimal-album"

/**
 * The hero for [view]: the skin's own art and measurements, or a procedural scene composed like the
 * approved concepts. A procedural scene borrows the skin's own kind of volume control (fader or crank).
 */
fun portraitHero(spec: SkinSpec, view: String): HeroSpec {
    spec.portrait.hero(view)?.let { return it }
    val base = PortraitSpec.procedural(view)
    val dial = base.volume ?: return base
    val own = spec.unfolded.volume ?: return base
    val vol = when (own.type) {
        "fader" -> VolumeSpec(
            type = "fader", x1 = dial.cx, y1 = dial.cy - 0.045f, x2 = dial.cx, y2 = dial.cy + 0.045f,
            sprite = own.sprite, spriteW = 0.05f,
        )
        "crank" -> VolumeSpec(
            type = "crank", cx = dial.cx, cy = dial.cy, len = 0.07f, minDeg = own.minDeg, maxDeg = own.maxDeg,
            sprite = own.sprite, spriteW = 0.07f, pivotX = own.pivotX, pivotY = own.pivotY,
        )
        else -> dial
    }
    return base.copy(volume = vol)
}

/** The sprite a hero's fader or crank needs; dials need none. */
fun heroSpriteName(hero: HeroSpec): String? {
    val v = hero.volume ?: return null
    if (v.type == "dial") return null
    return v.sprite ?: if (hero.plate != null) "vol_sprite_portrait.png" else null
}

/** The small crescent brand mark. */
@Composable
fun CrescentMark(size: Dp = 14.dp, modifier: Modifier = Modifier, alpha: Float = 0.85f, tint: Color? = null) {
    val skin = LocalSkin.current
    Canvas(modifier.size(size)) {
        drawPath(crescentPath(Offset(this.size.width * 0.55f, this.size.height / 2f), this.size.minDimension * 0.42f), (tint ?: skin.accentBright).copy(alpha = alpha))
    }
}

/** Record-plane mapping for a circle. */
private fun circlePlane(c: Offset, r: Float): (Offset) -> Offset = { p -> Offset((p.x - c.x) / r, (p.y - c.y) / r) }

/** Record-plane mapping for a rectangle (its inscribed ellipse counts as "on the record"). */
private fun rectPlane(rect: Rect): (Offset) -> Offset = { p ->
    Offset((p.x - rect.center.x) / (rect.width / 2f).coerceAtLeast(1f), (p.y - rect.center.y) / (rect.height / 2f).coerceAtLeast(1f))
}

/** The small "Ondelune ☾" at the top-left: a tap toggles the lyrics (with a gold hairline), a hold opens the rear panel. */
/**
 * v1.0.4: true when the wordmark at [mark] (screen px) would cover the lamp at [lamp] (its shade, radius [lampR],
 * with the stem and base below), so the wordmark moves to the other top corner.
 */
internal fun wordmarkHitsLamp(mark: Rect, lamp: Offset?, lampR: Float): Boolean {
    if (lamp == null) return false
    val r = lampR.coerceAtLeast(1f)
    val keep = Rect(lamp.x - r * 1.4f, lamp.y - r * 1.8f, lamp.x + r * 1.4f, lamp.y + r * 3.5f)
    return mark.overlaps(keep)
}

/** v1.0.4: the wordmark goes top-right when on the left it would cover the lamp and on the right it would not. */
internal fun wordmarkOnRight(left: Rect, right: Rect, lamp: Offset?, lampR: Float): Boolean =
    wordmarkHitsLamp(left, lamp, lampR) && !wordmarkHitsLamp(right, lamp, lampR)

@Composable
fun PortraitWordmark(
    modifier: Modifier = Modifier,
    lyrics: () -> Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    ink: () -> Float = { -1f }, // v1.0.11: 0 light lettering .. 1 deep lettering (background-aware); < 0: the room's gold
) {
    val skin = LocalSkin.current
    val inkFn = rememberUpdatedState(ink)
    // Stepped, so a lamp fade recomposes only the wordmark, about fifty times at most.
    val inkT by remember { derivedStateOf { val v = inkFn.value(); if (v < 0f) -1f else (v * 50f).roundToInt() / 50f } }
    val mc = if (inkT >= 0f) markColors(inkT, skin.accent, skin.accentBright) else null
    Row(
        modifier
            .tapAndHold(onTap, onLongPress)
            .heightIn(min = 44.dp)
            .drawBehind {
                val a = lyrics().coerceIn(0f, 1f)
                if (a > 0.01f) {
                    val y = size.height - 9.dp.toPx()
                    val x0 = 8.dp.toPx()
                    val x1 = size.width - 30.dp.toPx()
                    drawLine(
                        Brush.horizontalGradient(listOf(skin.accentBright.copy(alpha = 0.95f * a), skin.accent.copy(alpha = 0.45f * a), Color.Transparent), x0, x1),
                        Offset(x0, y), Offset(x0 + (x1 - x0) * a, y), 1.dp.toPx(),
                    )
                }
            }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Ondelune",
            color = mc?.mid ?: skin.accentBright,
            fontFamily = skin.display,
            fontSize = 21.sp,
            letterSpacing = 1.2.sp,
            maxLines = 1,
            style = if (mc != null) TextStyle(shadow = Shadow(mc.halo, Offset(0f, 1f), 10f)) else TextStyle.Default,
        )
        Spacer(Modifier.width(9.dp))
        CrescentMark(13.dp, alpha = 0.95f, tint = mc?.hi)
    }
}

/**
 * The lyrics' dim over a scene: about 25% brightness (an overlay; the record keeps turning). Over the lamp's
 * night it is a little lighter and takes the night's shadow colour, so the two dims never crush to black.
 */
@Composable
fun LyricsScrim(motion: DeckMotion, reveal: () -> Float) {
    val pal = LocalSkin.current.spec.palette
    val shade = remember(pal) { nightShade(pal) }
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            val a = reveal().coerceIn(0f, 1f)
            if (a > 0.002f) {
                val d = motion.dim
                drawRect(lerp(Color.Black, shade, d), alpha = 0.75f * a * (1f - 0.3f * d))
            }
        },
    )
}

/**
 * The portrait screen (phones, the Fold's cover screen, split screen). The heroes ("close", "full",
 * "table") put the skin's plate, cover-cropped, above the listener's own lower style with the seek line on
 * the seam; the minimal views fill the screen with a record or an album cover and slim controls.
 */
@Composable
fun PortraitScreen(
    state: AppState,
    spec: SkinSpec,
    view: String,
    plate: ImageBitmap?,
    heroSprite: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    lyricLine: String?,
    lyrics: LyricsFeed,
    deckActions: DeckActions,
    lampActions: LampActions,
    lowerStyle: String,
    lowerArt: ImageBitmap?,
    nightPlate: ImageBitmap? = null,
) {
    val skin = LocalSkin.current
    val reduce = rememberReduceMotion()
    DayLightDriver(reduce)
    TrackRoomCover(state.motion, state)
    val reveal = rememberLyricsReveal(state.ui.lyricsOpen)
    BoxWithConstraints(Modifier.fillMaxSize().background(skin.background)) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val statusTop = with(dens) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(dens) { WindowInsets.navigationBars.getBottom(this).toDp() }
        if (isMinimalView(view)) {
            MinimalPortrait(state, spec, view == "minimal-album", plate, vinyl, art, lyrics, reveal, deckActions, lampActions, reduce, wPx, hPx, statusTop, navBottom)
        } else if (view == "lounge") {
            // v0.9 A: the full-height Lounge (LoungeView.kt); Root passes "full" for a room without its art.
            LoungePortrait(state, spec, plate, heroSprite, vinyl, art, lyrics, reveal, deckActions, lampActions, reduce, wPx, hPx, statusTop, navBottom, nightPlate)
        } else {
            HeroPortrait(
                state, spec, view, plate, heroSprite, vinyl, art, status, lyricLine, lyrics, reveal,
                deckActions, lampActions, lowerStyle, lowerArt, reduce, wPx, hPx, statusTop, navBottom, nightPlate,
            )
        }
    }
}

// ---------------------------------------------------------------- Heroes

@Composable
private fun HeroPortrait(
    state: AppState,
    spec: SkinSpec,
    view: String,
    plate: ImageBitmap?,
    heroSprite: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    lyricLine: String?,
    lyrics: LyricsFeed,
    reveal: Animatable<Float, AnimationVector1D>,
    deckActions: DeckActions,
    lampActions: LampActions,
    lowerStyle: String,
    lowerArt: ImageBitmap?,
    reduce: Boolean,
    wPx: Float,
    hPx: Float,
    statusTop: Dp,
    navBottom: Dp,
    nightPlate: ImageBitmap?,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val view0 = LocalView.current
    val dens = LocalDensity.current
    val hs = remember(spec, view) { portraitHero(spec, view) }
    val plateImg = if (hs.plate != null) plate?.takeIf { it.isAlive() } else null
    // The hero's night plate, drawn only over its own plate; otherwise the night is synthesised in code.
    val night = if (NightSpec.heroPlate(view) != null) nightPlate.nightFor(plateImg) else null
    val heroH = (hPx * (1f - PORTRAIT_LOWER)).coerceAtLeast(1f)
    val imgW = plateImg?.width?.toFloat() ?: hs.imageW.toFloat()
    val imgH = plateImg?.height?.toFloat() ?: hs.imageH.toFloat()
    // The plate covers the hero box, cropped and centred exactly as the lower panel's art is; every
    // fraction (record, arm, lamp, box, volume, jewel) maps through the same crop.
    val geo = remember(wPx, heroH, hs, imgW, imgH) {
        val cf = CoverFit.of(wPx, heroH, imgW, imgH)
        RoomGeo(hs.asUnfolded(), PlateFit(imgW, imgH, cf.dw / imgW, cf.ox, cf.oy))
    }
    val metal = remember(spec.arm.style) { metalFor(spec.arm.style) }
    val track = state.current
    val sleeveArt = if (hs.sleeve != null) rememberLargeAlbumArt(track?.albumId, track) else null
    val tableSleeve = remember(geo, hs.sleeve, sleeveArt, track?.album) {
        hs.sleeve?.let { TableSleeve(geo, it, sleeveArt, track?.album ?: "Ondelune") }
    }
    val overRecord: (DrawScope.() -> Unit)? = remember(tableSleeve) {
        val ts = tableSleeve
        if (ts == null) {
            null
        } else {
            val f: DrawScope.() -> Unit = { ts.draw(this, motion) }
            f
        }
    }
    val procedural: DrawScope.() -> Unit = remember(geo, hs, spec.palette, metal) {
        val f: DrawScope.() -> Unit = { drawProceduralPortrait(geo, hs, spec.palette, metal) }
        f
    }
    val heroHdp = with(dens) { heroH.toDp() }
    val pop = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val box = geo.recordBox
    val vol = hs.volume
    val volCtrl = if (vol != null) rememberVolumeController(geo, vol, heroSprite) else null
    val statusPx = with(dens) { statusTop.toPx() }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(heroHdp)
                .clipToBounds()
                .volumeGestures(volCtrl) { !ui.lookOpen } // v1.0.3: works in Suite and Candlelit too
                .eggCamera(motion, geo.center, geo.recRx),
        ) {
            RoomDeck(Modifier.fillMaxSize(), geo, plateImg, vinyl, art, motion, skin, deckActions, procedural = procedural, overRecord = overRecord, nightPlate = night)
            RecordBoxHighlight(box, { pop.value }, skin)
            if (volCtrl != null) VolumeLayer(volCtrl, motion, drawBase = plateImg == null, nightTint = night != null)
            DayLightLayer(motion, synth = night == null, reduceMotion = reduce, tabletopY = geo.tabletopY) // v0.7 (B): Room follows the clock
            val pool = spec.night.hero(view)
            val nightScene = remember(geo, pool, night != null) { NightScene.room(geo, pool, night != null) }
            NightLayer(motion, nightScene, reduce)
            EggEtchLayer(motion, geo.center, geo.recRx, geo.recRy, geo.lamp)
            LyricsScrim(motion) { reveal.value }
        }

        LowerPanel(
            state, spec, lowerStyle, lowerArt, status, lyricLine,
            bottomInset = navBottom,
            modifier = Modifier
                .offset { IntOffset(0, heroH.roundToInt()) }
                .fillMaxWidth()
                .height(with(dens) { (hPx - heroH).coerceAtLeast(1f).toDp() }),
            lyricsDim = { reveal.value },
        )

        // The seek line on the seam, its 44 dp target shortened above only if the box or the volume come close.
        val half = with(dens) { SEEK_HALF.toPx() }
        val volBottom = vol?.let { geo.fit.y(maxOf(it.cy, it.y1, it.y2)) + maxOf(it.r, it.len) * geo.fit.dstW } ?: 0f
        val obstacle = maxOf(box.bottom.coerceAtMost(heroH), volBottom.coerceAtMost(heroH))
        val above = (heroH - obstacle).coerceIn(with(dens) { 10.dp.toPx() }, half)
        Box(
            Modifier
                .offset { IntOffset(0, (heroH - above).roundToInt()) }
                .fillMaxWidth()
                .height(with(dens) { (above + half).toDp() })
                .graphicsLayer { alpha = (1f - max(0.5f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) },
        ) {
            SeekLine(state, Modifier.fillMaxSize(), lineFromTop = with(dens) { above.toDp() }) { up, startY ->
                // Vertical swipes keep working here: up opens the crate, down on the hero opens search.
                if (up) {
                    ui.openCrate()
                } else if (startY < above) {
                    ui.searchOpen = true
                }
            }
        }

        // The lyrics in the upper-middle of the hero.
        val lyricsTop = statusTop + 60.dp
        LyricsOverlay(
            state, lyrics, reveal,
            Modifier
                .offset(y = lyricsTop)
                .fillMaxWidth()
                .height((with(dens) { (heroH * 0.74f).toDp() } - lyricsTop).coerceAtLeast(140.dp)),
        )

        // The lamp (tap: lights down, double-tap: colour, hold: sleep timer), kept on screen and touchable.
        val lampRaw = geo.lamp
        val m = with(dens) { 28.dp.toPx() }
        if (lampRaw != null) {
            val lc = Offset(lampRaw.x.coerceIn(m, max(m, wPx - m)), lampRaw.y.coerceIn(statusPx + m, max(statusPx + m, heroH - m)))
            SideEffect { state.lampAnchor = lc }
            LampHotspot(lc, min(geo.lampR, with(dens) { 60.dp.toPx() }), lampActions)
        } else {
            SideEffect { state.lampAnchor = null }
            GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 4.dp, end = 10.dp + COIN_CLEARANCE)) // v0.9 A: left of the coin
        }

        // The pilot light on the plinth (or on the table, near the platter).
        val jw = hs.jewel
        val jRaw = if (jw != null) geo.fit.pt(jw.x, jw.y) else jewelFallback(geo, hs)
        val jm = with(dens) { 18.dp.toPx() }
        val jc = Offset(jRaw.x.coerceIn(jm, max(jm, wPx - jm)), jRaw.y.coerceIn(statusPx + jm, max(statusPx + jm, heroH - jm)))
        val jPx = pilotSizePx(jw?.r ?: 0.008f, geo.fit.dstW, dens.density)
        PilotAt(state, jc, jPx, wPx, statusPx + with(dens) { 48.dp.toPx() })

        // v0.9 B: the next-track slip, on a free part of the table (hidden when there is none).
        val slipPx = rememberSlipSizePx()
        val slipTop = statusPx + with(dens) { 60.dp.toPx() }
        val slipBottom = heroH - with(dens) { SEEK_HALF.toPx() + 4.dp.toPx() }
        val slipMargin = with(dens) { 12.dp.toPx() }
        val slipAt = remember(geo, hs, jc, wPx, slipTop, slipBottom, slipPx) {
            val extra = ArrayList<Rect>(3)
            volumeArea(geo, hs.volume)?.let { extra += it }
            extra += rectAround(jc, jm * 1.5f)
            hs.sleeve?.let { sl -> extra += rectAround(geo.fit.pt(sl.cx, sl.cy), sl.size * geo.fit.dstW * 0.75f) }
            deckSlipSpot(geo, wPx, slipTop, slipBottom, slipPx.width, slipPx.height, slipMargin, extra)
        }
        NowSlipLayer(state, slipAt) { reveal.value }

        // v1.0.11: the wordmark is a small brass maker's plate on the plinth's front face (the pilot light's line),
        // clear of the pilot light, the volume control and the crate; the view above stays untouched.
        val badge = remember(geo, hs, jc, jPx, wPx, heroH, statusPx) {
            with(dens) {
                val avoid = ArrayList<Rect>(3)
                avoid += rectAround(jc, jPx + 6.dp.toPx())
                volumeArea(geo, hs.volume)?.let { avoid += it }
                avoid += geo.recordBox
                val cx = geo.center.x.coerceIn(wPx * 0.25f, wPx * 0.75f)
                badgeSpot(cx, jc.y, geo.platRx, wPx, statusPx + 56.dp.toPx(), heroH - SEEK_HALF.toPx() - 6.dp.toPx(), avoid, dens.density)
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            PlinthBadge(
                badge,
                night = { max(motion.dim, DayLight.nightMix) },
                lyrics = { reveal.value },
                onTap = {
                    view0.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    ui.lyricsOpen = !ui.lyricsOpen
                },
                onLongPress = {
                    view0.haptic(HapticFeedbackConstants.LONG_PRESS)
                    ui.rearOpen = true
                },
            )
        }
        RightEdgeLyricsZone { ui.lyricsOpen = true }
        if (!ui.lyricsOpen) { // v1.0.3: the crate opens in Suite and Candlelit too
            // v0.9.8: the crate's tap target sits ABOVE the right-edge lyrics strip (which used to swallow taps on
            // crates at the screen edge, as in every close-up). The visible part of the record box, at least 56 dp.
            val minPx = with(dens) { 56.dp.toPx() }
            val vl = box.left.coerceIn(0f, wPx)
            val vr = box.right.coerceIn(0f, wPx)
            val vt = box.top.coerceIn(0f, heroH)
            val vb = box.bottom.coerceIn(0f, heroH)
            val bw = max(vr - vl, minPx)
            val bh = max(vb - vt, minPx)
            val bx = ((vl + vr) / 2f - bw / 2f).coerceIn(0f, max(0f, wPx - bw))
            val by = ((vt + vb) / 2f - bh / 2f).coerceIn(0f, max(0f, heroH - bh))
            Box(
                Modifier
                    .offset { IntOffset(bx.roundToInt(), by.roundToInt()) }
                    .size(with(dens) { bw.toDp() }, with(dens) { bh.toDp() })
                    .tap {
                        view0.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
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
        SettingsCoinCorner(state, top = statusTop + 4.dp) // v0.9 A: the Settings coin (above the crate target)
    }
}

/** A spot for the pilot light when the skin gave none: the plinth's front-left, or the table near the platter's lower-left. */
private fun jewelFallback(geo: RoomGeo, hs: HeroSpec): Offset =
    if (hs.topDown) {
        Offset(geo.center.x - geo.platRx * 0.78f, geo.center.y + geo.platRy * 1.02f)
    } else {
        Offset(geo.center.x - geo.platRx * 1.05f, geo.plinthFrontY + geo.fit.dstH * 0.012f)
    }

/** The "table" view's album sleeve: a flat, turned square with a soft shadow, lying over the platter's left part. */
private class TableSleeve(geo: RoomGeo, spec: SleeveSpec, private val art: ImageBitmap?, seed: String) {
    private val c = geo.fit.pt(spec.cx, spec.cy)
    private val side = (spec.size * geo.fit.dstW).coerceAtLeast(2f)
    private val rot = spec.rotDeg
    private val tl = Offset(c.x - side / 2f, c.y - side / 2f)
    private val sz = Size(side, side)
    private val dst = IntOffset(tl.x.roundToInt(), tl.y.roundToInt())
    private val dstSize = IntSize(side.roundToInt().coerceAtLeast(1), side.roundToInt().coerceAtLeast(1))
    private val placeholder = placeholderBrush(seed)
    private val sheet = Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.18f)),
        tl, Offset(tl.x + side, tl.y + side),
    )
    private val corner = side * 0.006f
    private val ring = Stroke(max(1f, side * 0.004f))

    fun draw(scope: DrawScope, motion: DeckMotion) {
        with(scope) {
            rotate(rot, c) {
                // A soft shadow on the table, a little down and to the right.
                for (i in 1..5) {
                    val g = side * 0.011f * i
                    drawRoundRect(
                        Color.Black.copy(alpha = 0.085f),
                        Offset(tl.x - g * 0.3f + side * 0.012f, tl.y + g * 0.8f),
                        Size(side + g * 0.6f, side + g * 0.5f),
                        CornerRadius(g + corner),
                    )
                }
                val a = art
                if (a != null && a.isAlive()) {
                    square(this, a, 1f)
                } else {
                    drawRect(placeholder, tl, sz)
                    drawCircle(Color.White.copy(alpha = 0.18f), side * 0.18f, c, style = ring)
                }
                val out = motion.change.outArt
                val fade = motion.change.crossfade
                if (fade > 0.01f && out != null && out.isAlive()) square(this, out, fade)
                drawRect(sheet, tl, sz)
                drawLine(Color.White.copy(alpha = 0.25f), tl, Offset(tl.x + side, tl.y), 1f)
                drawRect(Color.Black.copy(alpha = 0.3f), tl, sz, style = Stroke(1f))
            }
        }
    }

    private fun square(scope: DrawScope, img: ImageBitmap, alpha: Float) {
        val s = min(img.width, img.height)
        scope.drawImage(
            img,
            srcOffset = IntOffset((img.width - s) / 2, (img.height - s) / 2),
            srcSize = IntSize(s, s),
            dstOffset = dst,
            dstSize = dstSize,
            alpha = alpha.coerceIn(0f, 1f),
            filterQuality = FilterQuality.High,
        )
    }
}

/**
 * A tasteful scene drawn from the palette, for a skin without portrait art: a velvet wall over a table,
 * the plinth and platter seen from the front ("full", "close"), or a velvet table seen from above with the
 * lamp, the platter, the arm pillar and the record box ("table").
 */
fun DrawScope.drawProceduralPortrait(geo: RoomGeo, hs: HeroSpec, pal: Palette, metal: Metal) {
    val w = size.width
    val h = size.height
    val bg = pal.background
    val c = geo.center
    val prx = geo.platRx
    val pry = geo.platRy
    if (hs.topDown) {
        drawRect(Brush.verticalGradient(0f to bg.shade(1.3f), 1f to bg.shade(0.55f)))
        var y = -h * 0.1f
        var i = 0
        while (y < h * 1.1f) {
            drawLine(Color.White.copy(alpha = if (i % 2 == 0) 0.026f else 0.012f), Offset(0f, y), Offset(w, y + h * 0.05f), w * 0.012f)
            y += h * 0.032f
            i++
        }
        val lamp = geo.lamp
        if (lamp != null) {
            val pool = lamp + Offset(0f, geo.lampR * 0.7f)
            drawCircle(Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.24f), Color.Transparent), pool, geo.lampR * 2.4f), geo.lampR * 2.4f, pool)
            val lr = geo.lampR * 0.6f
            drawCircle(Color.Black.copy(alpha = 0.45f), lr * 1.05f, lamp + Offset(lr * 0.08f, lr * 0.18f))
            drawCircle(Brush.radialGradient(listOf(metal.spec, metal.light, metal.mid, metal.dark), lamp - Offset(lr * 0.25f, lr * 0.25f), lr * 1.25f), lr, lamp)
            drawCircle(metal.dark.copy(alpha = 0.6f), lr * 0.55f, lamp, style = Stroke(max(1f, lr * 0.04f)))
        }
        drawCircle(Color.Black.copy(alpha = 0.5f), prx * 1.04f, c + Offset(prx * 0.03f, prx * 0.06f))
        drawCircle(Brush.sweepGradient(listOf(metal.mid, metal.light, metal.dark, metal.mid, metal.spec, metal.mid), c), prx, c)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF1A1A1E), Color(0xFF0A0A0C)), c, prx * 0.97f), prx * 0.965f, c)
        val base = geo.fit.pt(hs.armBase.x, hs.armBase.y)
        val pw = prx * 0.075f
        drawCircle(Color.Black.copy(alpha = 0.45f), pw * 1.5f, base + Offset(pw * 0.3f, pw * 0.5f))
        drawCircle(Brush.radialGradient(listOf(metal.spec, metal.light, metal.dark), base - Offset(pw * 0.3f, pw * 0.3f), pw * 1.6f), pw * 1.3f, base)
        val box = geo.recordBox
        val cr = CornerRadius(box.width * 0.03f)
        drawRoundRect(Color.Black.copy(alpha = 0.5f), box.topLeft + Offset(box.width * 0.04f, box.height * 0.06f), box.size, cr)
        drawRoundRect(Brush.linearGradient(listOf(bg.shade(1.9f), bg.shade(0.8f)), box.topLeft, box.bottomRight), box.topLeft, box.size, cr)
        drawRoundRect(pal.accent.copy(alpha = 0.6f), box.topLeft, box.size, cr, style = Stroke(max(1f, box.width * 0.012f)))
        drawPath(crescentPath(box.center, min(box.width, box.height) * 0.12f), pal.accentBright.copy(alpha = 0.85f))
        return
    }
    // Front views: a velvet wall, a dark table, the plinth and the platter.
    val horizon = geo.fit.y(hs.tabletopTopY).coerceIn(h * 0.12f, h * 0.8f)
    drawRect(Brush.verticalGradient(0f to bg.shade(1.5f), 1f to bg.shade(0.85f), startY = 0f, endY = horizon))
    var x = 0f
    var k = 0
    while (x < w) {
        drawLine(Color.White.copy(alpha = if (k % 2 == 0) 0.022f else 0.011f), Offset(x, 0f), Offset(x, horizon), w * 0.014f)
        x += w * 0.032f
        k++
    }
    drawRect(Brush.verticalGradient(listOf(bg.shade(0.75f), Color(0xFF030408)), horizon, h), Offset(0f, horizon), Size(w, h - horizon))
    drawLine(pal.accent.copy(alpha = 0.10f), Offset(0f, horizon), Offset(w, horizon), 1f)
    val lamp = geo.lamp
    if (lamp != null) {
        val r = geo.lampR
        drawCircle(Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.14f), Color.Transparent), lamp, r * 2.2f), r * 2.2f, lamp)
        if (lamp.y < horizon) {
            drawRect(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), lamp.x - r * 0.06f, lamp.x + r * 0.06f), Offset(lamp.x - r * 0.06f, lamp.y), Size(r * 0.12f, horizon + r * 0.3f - lamp.y))
            drawOval(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), lamp.x - r * 0.5f, lamp.x + r * 0.5f), Offset(lamp.x - r * 0.5f, horizon + r * 0.18f), Size(r, r * 0.24f))
        }
        val shade = Path().apply {
            moveTo(lamp.x - r, lamp.y + r * 0.25f)
            cubicTo(lamp.x - r * 0.9f, lamp.y - r * 0.75f, lamp.x + r * 0.9f, lamp.y - r * 0.75f, lamp.x + r, lamp.y + r * 0.25f)
            close()
        }
        drawPath(shade, Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), lamp.y - r * 0.6f, lamp.y + r * 0.25f))
        drawOval(pal.glow.copy(alpha = 0.55f), Offset(lamp.x - r * 0.85f, lamp.y + r * 0.12f), Size(r * 1.7f, r * 0.22f))
    }
    // The plinth: a glassy slab with a bright front edge.
    val armX = geo.fit.x(hs.armBase.x)
    val x0 = c.x - prx * 1.3f
    val x1 = max(armX + prx * 0.3f, c.x + prx * 1.4f)
    val y0 = c.y - pry * 2.1f
    val y1 = max(geo.plinthFrontY, c.y + pry * 1.25f)
    val edge = max((y1 - y0) * 0.12f, h * 0.012f)
    drawRoundRect(Color.Black.copy(alpha = 0.5f), Offset(x0 + prx * 0.02f, y0 + pry * 0.3f), Size(x1 - x0, y1 - y0 + edge * 1.6f), CornerRadius(prx * 0.04f))
    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.05f), Color.White.copy(alpha = 0.10f)), y0, y1), Offset(x0, y0), Size(x1 - x0, y1 - y0))
    drawLine(pal.accent.copy(alpha = 0.35f), Offset(x0, y0), Offset(x1, y0), 1.5f)
    drawRect(Brush.verticalGradient(listOf(metal.light.copy(alpha = 0.55f), metal.dark.copy(alpha = 0.6f)), y1, y1 + edge), Offset(x0, y1), Size(x1 - x0, edge))
    drawLine(pal.accentBright.copy(alpha = 0.5f), Offset(x0, y1), Offset(x1, y1), 1.2f)
    // The platter.
    val thick = pry * 0.22f
    drawOval(Color.Black.copy(alpha = 0.5f), Offset(c.x - prx * 1.02f, c.y - pry + thick * 1.6f), Size(prx * 2.04f, pry * 2.04f))
    drawOval(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), c.x - prx, c.x + prx), Offset(c.x - prx, c.y - pry + thick), Size(prx * 2, pry * 2))
    drawOval(Brush.radialGradient(listOf(Color(0xFF1A1A1E), Color(0xFF0A0A0C)), c, prx), Offset(c.x - prx, c.y - pry), Size(prx * 2, pry * 2))
    drawOval(metal.mid.copy(alpha = 0.8f), Offset(c.x - prx, c.y - pry), Size(prx * 2, pry * 2), style = Stroke(2f))
    // The arm's pillar.
    val top = geo.fit.pt(hs.armTop.x, hs.armTop.y)
    val base = geo.fit.pt(hs.armBase.x, hs.armBase.y)
    val tw = prx * 0.10f
    drawOval(Color.Black.copy(alpha = 0.45f), Offset(base.x - tw * 1.4f, base.y - tw * 0.3f), Size(tw * 2.8f, tw * 0.9f))
    drawRect(
        Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.mid, metal.dark), base.x - tw * 0.5f, base.x + tw * 0.5f),
        Offset(base.x - tw * 0.5f, min(top.y, base.y)),
        Size(tw, kotlin.math.abs(base.y - top.y)),
    )
    drawOval(Brush.horizontalGradient(listOf(metal.dark, metal.light, metal.dark), base.x - tw, base.x + tw), Offset(base.x - tw, base.y - tw * 0.3f), Size(tw * 2f, tw * 0.6f))
    drawOval(metal.light, Offset(top.x - tw * 0.55f, top.y - tw * 0.2f), Size(tw * 1.1f, tw * 0.4f))
    drawProceduralRecordBox(geo.recordBox, pal)
}

// ---------------------------------------------------------------- Minimal views

@Composable
private fun MinimalPortrait(
    state: AppState,
    spec: SkinSpec,
    album: Boolean,
    backdrop: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    lyrics: LyricsFeed,
    reveal: Animatable<Float, AnimationVector1D>,
    deckActions: DeckActions,
    lampActions: LampActions,
    reduce: Boolean,
    wPx: Float,
    hPx: Float,
    statusTop: Dp,
    navBottom: Dp,
) {
    val skin = LocalSkin.current
    val pal = spec.palette
    val motion = state.motion
    val ui = state.ui
    val dens = LocalDensity.current
    val view0 = LocalView.current
    val prefsVersion by Prefs.version.collectAsState()
    val scale = remember(prefsVersion) { Prefs.coverTitleScale.coerceIn(0.8f, 1.3f) }
    val track = state.current
    val bigArt = if (album) rememberLargeAlbumArt(track?.albumId, track) else null

    // Controls from the bottom up: title, artist, seek line, three buttons and the volume arc.
    val titleSp = 30f * scale
    val artistSp = 18f * scale
    val controlsH = with(dens) {
        (titleSp * 1.25f).sp.toPx() + 4.dp.toPx() + (artistSp * 1.35f).sp.toPx() + 10.dp.toPx() +
            44.dp.toPx() + 4.dp.toPx() + 64.dp.toPx() + 6.dp.toPx() + 44.dp.toPx()
    }
    val statusPx = with(dens) { statusTop.toPx() }
    val controlsTop = max(hPx * 0.45f, hPx - with(dens) { navBottom.toPx() + 16.dp.toPx() } - controlsH)
    val artTop = statusPx + with(dens) { 60.dp.toPx() }
    val region = max(controlsTop - with(dens) { 18.dp.toPx() } - artTop, with(dens) { 120.dp.toPx() })
    val cy = artTop + region * 0.5f
    val recR = min(wPx * 0.41f, region * 0.47f)
    val recC = Offset(wPx / 2f, cy)
    val side = min(wPx * 0.68f, region * 0.86f)
    val coverCx = min(wPx / 2f, wPx - with(dens) { 10.dp.toPx() } - side * 0.64f)
    val cover = Rect(coverCx - side / 2f, cy - side / 2f, coverCx + side / 2f, cy + side / 2f)
    val peekC = Offset(coverCx + side * 0.15f, cy)
    val peekR = side * 0.47f

    val plane = rememberUpdatedState(if (album) rectPlane(cover) else circlePlane(recC, recR))
    val acts = rememberUpdatedState(deckActions)
    val paints = remember { DeckPaints() }
    // The record the egg's camera moves onto: the big record, or the one peeking out of the album.
    val eggC = if (album) peekC else recC
    val eggR = if (album) peekR else recR

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().eggCamera(motion, eggC, eggR)) {
            // Backdrop: the skin's material, else a velvet gradient with a warm glow and a vignette.
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val b = backdrop?.takeIf { it.isAlive() }
                        val fit = b?.let { CoverFit.of(size.width, size.height, it.width.toFloat(), it.height.toFloat()) }
                        val bg = pal.background
                        val velvet = Brush.verticalGradient(0f to bg.shade(1.3f), 0.5f to bg, 1f to bg.shade(0.45f))
                        val glow = Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.16f), Color.Transparent), Offset(size.width / 2f, size.height * 0.3f), size.width * 0.9f)
                        val vignette = Brush.radialGradient(
                            0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f),
                            center = Offset(size.width / 2f, size.height * 0.42f), radius = max(size.width, size.height) * 0.75f,
                        )
                        onDrawBehind {
                            drawRect(bg)
                            val drawn = b != null && fit != null && drawCovered(b, fit)
                            if (!drawn) {
                                drawRect(velvet)
                                drawRect(glow)
                                drawRect(vignette)
                            }
                        }
                    },
            )
            // The record (or the album with its record peeking out), with the deck's gestures.
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                        val label = skin.accent.shade(0.35f)
                        val metal = metalFor(spec.arm.style)
                        val bounds = Rect(Offset.Zero, size)
                        val rc = eggC
                        val rr = eggR
                        val rec = RecordCache(rc, rr, skin.accent, skin.glow)
                        // The slim arm from the right edge to the record's rim (minimal record).
                        val head = Offset(recC.x + recR * 0.93f, recC.y + recR * 0.12f)
                        val ctrl = Offset(min(size.width - 2f, recC.x + recR * 1.13f), recC.y - recR * 0.02f)
                        val pivot = Offset(size.width + 8.dp.toPx(), recC.y - recR * 0.32f)
                        val arm = Path().apply {
                            moveTo(pivot.x, pivot.y)
                            // The quadratic curve pivot -> ctrl -> head, written as a cubic.
                            cubicTo(
                                pivot.x + (ctrl.x - pivot.x) * 2f / 3f, pivot.y + (ctrl.y - pivot.y) * 2f / 3f,
                                head.x + (ctrl.x - head.x) * 2f / 3f, head.y + (ctrl.y - head.y) * 2f / 3f,
                                head.x, head.y,
                            )
                        }
                        val tubeW = max(2f, recR * 0.022f)
                        val tube = Stroke(tubeW, cap = StrokeCap.Round)
                        val tubeHi = Stroke(tubeW * 0.35f, cap = StrokeCap.Round)
                        val headDeg = Math.toDegrees(atan2((head.y - ctrl.y).toDouble(), (head.x - ctrl.x).toDouble())).toFloat()
                        val shellL = recR * 0.15f
                        val shellW = recR * 0.065f
                        val shell = Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), head.y - shellW / 2f, head.y + shellW / 2f)
                        // The album: rounded cover, soft shadow and a warm glow behind it.
                        val corner = CornerRadius(side * 0.035f)
                        val round = Path().apply { addRoundRect(RoundRect(cover, corner)) }
                        val warmGlow = Brush.radialGradient(
                            listOf(pal.glow.copy(alpha = 0.30f), pal.glow.copy(alpha = 0.08f), Color.Transparent),
                            Offset(cover.center.x, cover.center.y - side * 0.06f), side * 0.95f,
                        )
                        val sheet = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent, Color.Black.copy(alpha = 0.16f)), cover.topLeft, cover.bottomRight)
                        val placeholder = placeholderBrush(track?.album ?: "Ondelune")
                        val rim = Stroke(max(1f, 1.2.dp.toPx()))
                        val edge = Stroke(1f)
                        onDrawBehind {
                            val fade = motion.change.crossfade
                            val zoom = motion.eggZoom
                            val etchOnRecord = motion.egg >= 0f && !motion.reduceMotion
                            if (album) drawCircle(warmGlow, side * 0.95f, Offset(cover.center.x, cover.center.y - side * 0.06f), alpha = 1f - zoom)
                            drawRecord(
                                cache = rec,
                                rotation = motion.rotation,
                                vinyl = vinyl?.takeIf { it.isAlive() },
                                art = art,
                                tint = tint,
                                labelColor = label,
                                ySquash = 1f,
                                sheenAngle = 30f + motion.tiltX * 12f + 9f * sin(motion.time * 0.28f),
                                lampAngle = 160f + motion.tiltY * 8f,
                                lampStrength = 0.4f * motion.lampOn * motion.sleepDim,
                                overArt = if (fade > 0f) motion.change.outArt else null,
                                overAlpha = fade,
                                sheenAlpha = motion.change.sheen,
                                wear = motion.wear, // v0.9 B: record wear and the tilt's glint
                                wearArt = WearArt.recordFor(motion.wear),
                                glintX = motion.tiltX,
                                glintY = motion.tiltY,
                            )
                            drawCircle(skin.accent.copy(alpha = 0.5f), rr, rc, style = rim)
                            if (etchOnRecord) {
                                paints.egg.prepare(rc, rr, skin.canvasDisplayItalic, skin.canvasBody)
                                drawDeadWax(paints.egg, rc, 1f, 30f + motion.tiltX * 12f, motion.eggAlpha)
                            }
                            // The cover (or the arm) steps out of the egg's close-up.
                            val fadeOut = zoom > 0.003f
                            if (fadeOut) {
                                paints.fade.alpha = (1f - zoom).coerceIn(0f, 1f)
                                drawIntoCanvas { it.saveLayer(bounds, paints.fade) }
                            }
                            if (zoom >= 0.995f) {
                                // Fully in the close-up: nothing else to draw over the record.
                            } else if (album) {
                                for (i in 1..5) {
                                    val g = side * 0.012f * i
                                    drawRoundRect(
                                        Color.Black.copy(alpha = 0.08f),
                                        Offset(cover.left - g * 0.5f, cover.top + g * 0.9f),
                                        Size(side + g, side + g * 0.6f),
                                        CornerRadius(corner.x + g),
                                    )
                                }
                                clipPath(round) {
                                    val img = bigArt
                                    if (img != null && img.isAlive()) {
                                        drawSquareInto(img, cover, 1f)
                                    } else {
                                        drawRect(placeholder, cover.topLeft, cover.size)
                                    }
                                    val out = motion.change.outArt
                                    if (fade > 0.01f && out != null && out.isAlive()) drawSquareInto(out, cover, fade)
                                    drawRect(sheet, cover.topLeft, cover.size)
                                }
                                drawPath(round, Color.White.copy(alpha = 0.14f), style = edge)
                            } else {
                                drawPath(arm, Color.Black.copy(alpha = 0.35f), style = tube)
                                drawPath(arm, metal.mid, style = tube)
                                drawPath(arm, metal.light.copy(alpha = 0.8f), style = tubeHi)
                                rotate(headDeg, head) {
                                    drawRoundRect(shell, Offset(head.x - shellL * 0.25f, head.y - shellW / 2f), Size(shellL, shellW), CornerRadius(shellW * 0.25f))
                                    drawRect(Color(0xFF0C0C0E), Offset(head.x + shellL * 0.15f, head.y + shellW * 0.35f), Size(shellL * 0.45f, shellW * 0.45f))
                                }
                            }
                            if (fadeOut) drawIntoCanvas { it.restore() }
                        }
                    }
                    .deckGestures(plane, acts),
            )
            val nightScene = remember(eggC, eggR) { NightScene.minimal(eggC, eggR) }
            NightLayer(motion, nightScene, reduce)
            EggEtchLayer(motion, eggC, eggR, eggR, null)
        }
        LyricsScrim(motion) { reveal.value }

        // Title, artist, seek line, transport and the volume arc.
        val dimText = { (1f - max(0.75f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }
        val dimControls = { (1f - max(0.5f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }
        Column(
            Modifier
                .offset { IntOffset(0, controlsTop.roundToInt()) }
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                track?.title ?: state.now.title.ifEmpty { "Drop the needle" },
                color = skin.text,
                fontFamily = skin.display,
                fontSize = titleSp.sp,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 28.dp).graphicsLayer { alpha = dimText() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                track?.artist ?: state.now.artist.ifEmpty { "Swipe up for your crate" },
                color = skin.accent,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = artistSp.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 28.dp).graphicsLayer { alpha = dimText() },
            )
            Spacer(Modifier.height(10.dp))
            SeekLine(state, Modifier.fillMaxWidth(0.9f).height(44.dp).graphicsLayer { alpha = dimControls() })
            Spacer(Modifier.height(4.dp))
            Box(Modifier.graphicsLayer { alpha = dimControls() }) {
                TransportRow(
                    spec.buttons, state.now.isPlaying, big = false,
                    onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() },
                    mainSize = 64.dp,
                )
            }
            Spacer(Modifier.height(6.dp))
            VolumeArc(Modifier.fillMaxWidth(0.52f).height(44.dp).graphicsLayer { alpha = dimControls() })
        }

        LyricsOverlay(
            state, lyrics, reveal,
            Modifier
                .offset(y = statusTop + 58.dp)
                .fillMaxWidth()
                .height(with(dens) { (controlsTop - statusPx).toDp() - 70.dp }.coerceAtLeast(140.dp)),
        )

        // The wordmark (lyrics) with the pilot light small at its right; the whisper below them.
        // v1.0.11: its lettering follows the backdrop behind it (deep on a bright sky, light on a dark room).
        val minimalSpot = remember(backdrop, wPx, hPx, statusPx) {
            val b = backdrop?.takeIf { it.isAlive() }
            if (b == null) {
                MarkSpot.LEFT_DARK
            } else {
                val cf = CoverFit.of(wPx, hPx, b.width.toFloat(), b.height.toFloat())
                with(dens) {
                    markSpot(
                        wPx, statusPx + 6.dp.toPx(), 150.dp.toPx(), 44.dp.toPx(), 12.dp.toPx(), 12.dp.toPx(), listOf(Rect(162.dp.toPx(), 0f, wPx, statusPx + 60.dp.toPx())), // the wordmark stays at the left here
                        b, null, cf.ox, cf.oy, cf.dw, cf.dh,
                    )
                }
            }
        }
        val whisper = remember { Whisper() }
        Row(
            Modifier
                .padding(start = 12.dp, top = statusTop + 6.dp)
                .graphicsLayer { alpha = (1f - 0.3f * motion.dim - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PortraitWordmark(
                lyrics = { reveal.value },
                onTap = {
                    view0.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    ui.lyricsOpen = !ui.lyricsOpen
                },
                onLongPress = {
                    view0.haptic(HapticFeedbackConstants.LONG_PRESS)
                    ui.rearOpen = true
                },
                ink = { markInk(minimalSpot.lum(max(motion.dim, DayLight.nightMix))) },
            )
            PilotLight(state, 13.dp, whisper)
        }
        WhisperText(whisper, Modifier.padding(start = 22.dp, top = statusTop + 52.dp, end = 22.dp))
        // v0.9 B: the next-track slip, in a lower corner beside the record or the album when there is room.
        val slipPx = rememberSlipSizePx()
        val slipMargin = with(dens) { 12.dp.toPx() }
        val slipBottom = controlsTop - with(dens) { 10.dp.toPx() }
        val slipAt = remember(album, wPx, artTop, slipBottom, slipPx, recC, recR, peekC, peekR, cover) {
            val low = slipBottom - slipPx.height
            slipSpot(
                listOf(Offset(slipMargin, low), Offset(wPx - slipMargin - slipPx.width, low)),
                slipPx.width, slipPx.height,
                Rect(0f, artTop, wPx, slipBottom),
                if (album) listOf(cover) else emptyList(),
                if (album) peekC else recC,
                if (album) peekR else recR * 1.02f,
            )
        }
        NowSlipLayer(state, slipAt) { reveal.value }
        SideEffect { state.lampAnchor = null }
        GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 6.dp, end = 10.dp + COIN_CLEARANCE)) // v0.9 A: left of the coin
        SettingsCoinCorner(state, top = statusTop + 4.dp) // v0.9 A: the Settings coin
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}

/** Draws the centre square of [img] into [dst]. */
private fun DrawScope.drawSquareInto(img: ImageBitmap, dst: Rect, alpha: Float) {
    val s = min(img.width, img.height)
    drawImage(
        img,
        srcOffset = IntOffset((img.width - s) / 2, (img.height - s) / 2),
        srcSize = IntSize(s, s),
        dstOffset = IntOffset(dst.left.roundToInt(), dst.top.roundToInt()),
        dstSize = IntSize(dst.width.roundToInt().coerceAtLeast(1), dst.height.roundToInt().coerceAtLeast(1)),
        alpha = alpha.coerceIn(0f, 1f),
        filterQuality = FilterQuality.High,
    )
}

/**
 * The minimal views' slim arc volume. It drives exactly what the deck's control drives ([SystemVolume]):
 * Android's media volume, or in Direct the DAC's hardware volume through DirectEngine with every v0.5.1
 * safety cap (the ceiling, at most three steps up per move, one-step volume keys). It only moves with a
 * drag, relative to the current level, so a stray tap can never jump the volume.
 */
@Composable
fun VolumeArc(modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val sv = rememberSystemVolume()
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(sv.fraction) }
    val touch = remember { Animatable(0f) }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(sv.step, touching) {
        if (!touching) shown.animateTo(sv.fraction, spring(dampingRatio = 0.85f, stiffness = 220f))
    }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Spacer(
        modifier
            .pointerInput(sv) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    touching = true
                    scope.launch { touch.animateTo(1f, tween(200)) }
                    var frac = sv.fraction
                    val start = frac
                    scope.launch { shown.snapTo(start) }
                    var lastX = down.position.x
                    val span = (size.width * 0.86f).coerceAtLeast(1f)
                    while (true) {
                        val event = awaitPointerEvent()
                        val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val dx = ch.position.x - lastX
                        lastX = ch.position.x
                        if (dx != 0f) {
                            ch.consume()
                            frac = (frac + dx / span).coerceIn(0f, 1f)
                            val f = frac
                            scope.launch { shown.snapTo(f) }
                            if (sv.setFraction(frac)) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    touching = false
                    scope.launch { touch.animateTo(0f, tween(700)) }
                }
            }
            .drawWithCache {
                val w = size.width
                val h = size.height
                val x0 = w * 0.07f
                val x1 = w * 0.93f
                val yMid = h * 0.55f
                val bow = 7.dp.toPx()
                val p0 = Offset(x0, yMid + bow)
                val p1 = Offset((x0 + x1) / 2f, yMid - bow)
                val p2 = Offset(x1, yMid + bow)
                val arc = Path().apply {
                    moveTo(p0.x, p0.y)
                    cubicTo(
                        p0.x + (p1.x - p0.x) * 2f / 3f, p0.y + (p1.y - p0.y) * 2f / 3f,
                        p2.x + (p1.x - p2.x) * 2f / 3f, p2.y + (p1.y - p2.y) * 2f / 3f,
                        p2.x, p2.y,
                    )
                }
                val line = Stroke(max(1f, 1.dp.toPx()), cap = StrokeCap.Round)
                val accent = skin.spec.palette.sheetAccent
                val bright = skin.accentBright
                val glowR = 9.dp.toPx()
                val dotR = 3.5.dp.toPx()
                fun at(t: Float): Offset {
                    val u = 1f - t
                    return Offset(u * u * p0.x + 2f * u * t * p1.x + t * t * p2.x, u * u * p0.y + 2f * u * t * p1.y + t * t * p2.y)
                }
                onDrawBehind {
                    val f = shown.value.coerceIn(0f, 1f)
                    val tt = touch.value
                    drawPath(arc, accent.copy(alpha = 0.32f + 0.2f * tt), style = line)
                    // The played part, as short segments along the curve.
                    val n = 24
                    var prev = p0
                    for (i in 1..n) {
                        val t = f * i / n
                        val p = at(t)
                        drawLine(bright.copy(alpha = 0.85f), prev, p, line.width, StrokeCap.Round)
                        prev = p
                    }
                    val thumb = at(f)
                    if (tt > 0.01f) drawCircle(bright.copy(alpha = 0.25f * tt), glowR, thumb)
                    drawCircle(bright, dotR, thumb)
                    if (tt > 0.05f) {
                        drawIntoCanvas { c ->
                            paint.typeface = skin.canvasDisplay
                            paint.textSize = 15.sp.toPx()
                            paint.textAlign = android.graphics.Paint.Align.CENTER
                            paint.color = bright.copy(alpha = tt).toArgb()
                            val text = if (sv.fixed) "—" else (f * 100f).roundToInt().toString()
                            c.nativeCanvas.drawText(text, thumb.x, thumb.y - 12.dp.toPx(), paint)
                        }
                    }
                }
            },
    )
}

// ---------------------------------------------------------------- Previews (setup and Look)

/**
 * A small still of one portrait view in the current skin: its plate (or the procedural scene) with a
 * record, the arm and, for the heroes, the listener's lower style below; for the minimal views the record
 * or the album with slim controls.
 */
@Composable
fun PortraitViewPreview(spec: SkinSpec, view: String, lowerStyle: String, modifier: Modifier = Modifier) {
    if (view == "lounge") {
        LoungePreview(spec, modifier) // v0.9 A: the full-height Lounge
        return
    }
    val context = LocalContext.current
    val hs = remember(spec, view) { portraitHero(spec, view) }
    val minimal = isMinimalView(view)
    val plateName = if (minimal) spec.portrait.minimalBackdrop else hs.plate
    val thumb by produceState<ImageBitmap?>(null, spec.id, plateName) {
        value = if (plateName == null) null else withContext(Dispatchers.IO) { runCatching { SkinStore.thumb(context, spec.id, plateName, 360, 640) }.getOrNull() }
    }
    val lowerName = spec.lower.forStyle(lowerStyle).image
    val lower by produceState<ImageBitmap?>(null, spec.id, lowerName, minimal) {
        value = if (minimal) null else withContext(Dispatchers.IO) { runCatching { SkinStore.thumb(context, spec.id, lowerName, 512, 140) }.getOrNull() }
    }
    val pal = spec.palette
    if (minimal) {
        Spacer(
            modifier
                .clipToBounds()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val img = thumb?.takeIf { it.isAlive() }
                    val fit = img?.let { CoverFit.of(w, h, it.width.toFloat(), it.height.toFloat()) }
                    val bg = pal.background
                    val velvet = Brush.verticalGradient(0f to bg.shade(1.3f), 0.5f to bg, 1f to bg.shade(0.45f))
                    val glow = Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.18f), Color.Transparent), Offset(w / 2f, h * 0.3f), w * 0.9f)
                    val c = Offset(w / 2f, h * 0.36f)
                    val r = w * 0.38f
                    val rec = RecordCache(if (view == "minimal-album") Offset(w * 0.56f, c.y) else c, if (view == "minimal-album") w * 0.31f else r, pal.accent, pal.glow)
                    val s = w * 0.66f
                    val cover = Rect(w * 0.45f - s / 2f, c.y - s / 2f, w * 0.45f + s / 2f, c.y + s / 2f)
                    val coverBrush = placeholderBrush(spec.name)
                    val coin = Brush.radialGradient(listOf(pal.accentBright, pal.accent, pal.accent.shade(0.5f)))
                    onDrawBehind {
                        drawRect(bg)
                        if (!(img != null && fit != null && drawCovered(img, fit))) {
                            drawRect(velvet)
                            drawRect(glow)
                        }
                        drawRecord(rec, 0f, null, null, null, pal.accent.shade(0.35f), 1f, 32f, 160f, 0.3f)
                        if (view == "minimal-album") {
                            drawRoundRect(Color.Black.copy(alpha = 0.35f), cover.topLeft + Offset(0f, s * 0.03f), cover.size, CornerRadius(s * 0.04f))
                            drawRoundRect(coverBrush, cover.topLeft, cover.size, CornerRadius(s * 0.04f))
                        }
                        val ty = h * 0.68f
                        drawLine(pal.text.copy(alpha = 0.6f), Offset(w * 0.3f, ty), Offset(w * 0.7f, ty), 3f)
                        drawLine(pal.accent.copy(alpha = 0.6f), Offset(w * 0.38f, ty + h * 0.025f), Offset(w * 0.62f, ty + h * 0.025f), 2f)
                        drawLine(pal.accent.copy(alpha = 0.7f), Offset(w * 0.08f, h * 0.74f), Offset(w * 0.92f, h * 0.74f), 1f)
                        for (i in -1..1) {
                            val cr = if (i == 0) w * 0.07f else w * 0.055f
                            val cc = Offset(w / 2f + i * w * 0.19f, h * 0.80f)
                            drawCircle(Color.Black.copy(alpha = 0.4f), cr, cc + Offset(0f, cr * 0.15f))
                            drawCircle(coin, cr, cc)
                        }
                        drawLine(pal.accent.copy(alpha = 0.6f), Offset(w * 0.32f, h * 0.87f), Offset(w * 0.68f, h * 0.87f), 1.5f)
                    }
                },
        )
        return
    }
    Column(modifier) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .weight(1f - PORTRAIT_LOWER)
                .clipToBounds()
                .drawWithCache {
                    val img = thumb?.takeIf { it.isAlive() && hs.plate != null }
                    val iw = img?.width?.toFloat() ?: hs.imageW.toFloat()
                    val ih = img?.height?.toFloat() ?: hs.imageH.toFloat()
                    val cf = CoverFit.of(size.width, size.height, iw, ih)
                    val geo = RoomGeo(hs.asUnfolded(), PlateFit(iw, ih, cf.dw / iw, cf.ox, cf.oy))
                    val metal = metalFor(spec.arm.style)
                    val rec = RecordCache(geo.center, geo.recRx, pal.accent, pal.glow)
                    val ySquash = (geo.recRy / geo.recRx).coerceIn(0.1f, 1f)
                    val arm = ArmPaths()
                    val sleeve = hs.sleeve?.let { TableSleeve(geo, it, null, spec.name) }
                    val still = DeckMotion()
                    onDrawBehind {
                        if (img != null) drawPlate(img, geo.fit) else drawProceduralPortrait(geo, hs, pal, metal)
                        drawRecord(rec, 0f, null, null, null, pal.accent.shade(0.35f), ySquash, 32f, 200f, 0.25f)
                        sleeve?.draw(this, still)
                        drawRoomArm(geo, 0.3f, 0f, metal, spec.arm.thickness, spec.arm.shape == "s", arm)
                        drawLine(pal.accentBright.copy(alpha = 0.8f), Offset(size.width * 0.06f, size.height * 0.07f), Offset(size.width * 0.3f, size.height * 0.07f), 2f)
                    }
                },
        )
        LowerStylePreview(spec, lowerStyle, lower, Modifier.fillMaxWidth().weight(PORTRAIT_LOWER))
    }
}
