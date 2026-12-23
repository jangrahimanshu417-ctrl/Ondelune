package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.9 A — "Lounge", the fifth portrait view (concept 1): the whole phone screen is the room. The pack's
 * portrait_lounge.webp (an EMPTY, full-height scene, about 1080x2340) is cover-cropped to the window, the deck
 * sits low and wide with its lamp and record box, and only a quiet title, the seek line and three small
 * buttons rest on the cabinet at the foot. Every deck gesture of the other heroes works here (the record, the
 * lamp, the record box, the volume control, the egg). A room without "portrait.lounge" plays it as "full".
 */

/** True when the room has its own Lounge art; the choosers hide the Lounge otherwise. */
// v0.9.8: the Lounge is retired from the cover screen at the user's request: no room offers it, and a saved
// "lounge" plays as the full deck. The view's code stays so a later version can bring it back.
@Suppress("UNUSED_PARAMETER")
fun hasLounge(spec: SkinSpec): Boolean = false

/** The view actually shown: the Lounge falls back to the full deck in a room without its art. */
// v2.2.0: a view the room hides (skin.json "hideViews") also plays as the full deck; the saved choice is kept for other rooms.
fun effectivePortraitView(spec: SkinSpec, view: String): String =
    if ((view == "lounge" && !hasLounge(spec)) || view in spec.hideViews) "full" else view

/** The portrait views a room can offer, in menu order (index into Prefs.PORTRAIT_VIEWS / PORTRAIT_LABELS). */
fun portraitViewChoices(spec: SkinSpec): List<Int> {
    val out = ArrayList<Int>()
    com.ondelune.player.Prefs.PORTRAIT_VIEWS.forEachIndexed { i, id ->
        if ((id != "lounge" || hasLounge(spec)) && id !in spec.hideViews) out.add(i)
    }
    return out
}

@Composable
internal fun LoungePortrait(
    state: AppState,
    spec: SkinSpec,
    plate: ImageBitmap?,
    heroSprite: ImageBitmap?,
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
    nightPlate: ImageBitmap?,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    val view0 = LocalView.current
    val dens = LocalDensity.current
    val hs = remember(spec) { portraitHero(spec, "lounge") }
    val plateImg = if (hs.plate != null) plate?.takeIf { it.isAlive() } else null
    val night = nightPlate.nightFor(plateImg)
    val imgW = plateImg?.width?.toFloat() ?: hs.imageW.toFloat()
    val imgH = plateImg?.height?.toFloat() ?: hs.imageH.toFloat()
    // The plate covers the whole window; every fraction maps through the same crop.
    val geo = remember(wPx, hPx, hs, imgW, imgH) {
        val cf = CoverFit.of(wPx, hPx, imgW, imgH)
        RoomGeo(hs.asUnfolded(), PlateFit(imgW, imgH, cf.dw / imgW, cf.ox, cf.oy))
    }
    val metal = remember(spec.arm.style) { metalFor(spec.arm.style) }
    val procedural: DrawScope.() -> Unit = remember(geo, hs, spec.palette, metal) {
        val f: DrawScope.() -> Unit = { drawProceduralPortrait(geo, hs, spec.palette, metal) }
        f
    }
    val pop = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val box = geo.recordBox
    val vol = hs.volume
    val volCtrl = if (vol != null) rememberVolumeController(geo, vol, heroSprite) else null
    val statusPx = with(dens) { statusTop.toPx() }
    val track = state.current

    // The foot: title, artist, the seek line and three small buttons, over a soft shade on the cabinet.
    val titleSp = 24f
    val artistSp = 15f
    val footH = with(dens) {
        (titleSp * 1.3f).sp.toPx() + 2.dp.toPx() + (artistSp * 1.4f).sp.toPx() + 6.dp.toPx() + 44.dp.toPx() + 54.dp.toPx() + 14.dp.toPx()
    }
    val footTop = max(hPx * 0.62f, hPx - with(dens) { navBottom.toPx() } - footH)

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .volumeGestures(volCtrl) { !ui.lightsDown && !ui.lookOpen }
                .eggCamera(motion, geo.center, geo.recRx),
        ) {
            RoomDeck(Modifier.fillMaxSize(), geo, plateImg, vinyl, art, motion, skin, deckActions, procedural = procedural, nightPlate = night)
            RecordBoxHighlight(box, { pop.value }, skin)
            if (volCtrl != null) VolumeLayer(volCtrl, motion, drawBase = plateImg == null, nightTint = night != null)
            DayLightLayer(motion, synth = night == null, reduceMotion = reduce, tabletopY = geo.tabletopY)
            val pool = spec.night.hero("lounge")
            val nightScene = remember(geo, pool, night != null) { NightScene.room(geo, pool, night != null) }
            NightLayer(motion, nightScene, reduce)
            EggEtchLayer(motion, geo.center, geo.recRx, geo.recRy, geo.lamp)
            LyricsScrim(motion) { reveal.value }
            if (!ui.lightsDown) {
                // The visible part of the record box, at least 44 dp, kept clear of the foot.
                val minPx = with(dens) { 44.dp.toPx() }
                val vl = box.left.coerceIn(0f, wPx)
                val vr = box.right.coerceIn(0f, wPx)
                val vt = box.top.coerceIn(0f, footTop)
                val vb = box.bottom.coerceIn(0f, footTop)
                val bw = max(vr - vl, minPx)
                val bh = max(vb - vt, minPx)
                val bx = ((vl + vr) / 2f - bw / 2f).coerceIn(0f, max(0f, wPx - bw))
                val by = ((vt + vb) / 2f - bh / 2f).coerceIn(0f, max(0f, footTop - bh))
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
        }

        // A soft shade under the foot so the lettering reads on any cabinet.
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val top = (footTop - 40.dp.toPx()).coerceAtLeast(0f)
                    val shade = Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f), Color.Black.copy(alpha = 0.62f)),
                        top,
                        size.height,
                    )
                    onDrawBehind {
                        val a = (1f - motion.eggAlpha).coerceIn(0f, 1f)
                        if (a > 0.01f) drawRect(shade, Offset(0f, top), androidx.compose.ui.geometry.Size(size.width, size.height - top), alpha = a)
                    }
                },
        )

        val dimText = { (1f - max(0.75f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }
        val dimControls = { (1f - max(0.5f * reveal.value, motion.panelDim) - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }
        Column(
            Modifier
                .offset { IntOffset(0, footTop.roundToInt()) }
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                track?.title ?: state.now.title.ifEmpty { "Drop the needle" },
                color = skin.text,
                fontFamily = skin.display,
                fontSize = titleSp.sp,
                letterSpacing = 0.5.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 28.dp).graphicsLayer { alpha = dimText() },
            )
            Spacer(Modifier.height(2.dp))
            Text(
                track?.artist ?: state.now.artist.ifEmpty { "Touch the record box for your music" },
                color = skin.accent,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = artistSp.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 28.dp).graphicsLayer { alpha = dimText() },
            )
            Spacer(Modifier.height(6.dp))
            SeekLine(state, Modifier.fillMaxWidth(0.9f).height(44.dp).graphicsLayer { alpha = dimControls() }) { up, _ ->
                if (up) {
                    ui.openCrate()
                } else {
                    ui.searchOpen = true
                }
            }
            Box(Modifier.graphicsLayer { alpha = dimControls() }) {
                TransportRow(
                    spec.buttons, state.now.isPlaying, big = false,
                    onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() },
                    mainSize = 52.dp, night = { state.motion.night },
                )
            }
        }

        // The lyrics in the upper part of the room, above the foot.
        val lyricsTop = statusTop + 60.dp
        LyricsOverlay(
            state, lyrics, reveal,
            Modifier
                .offset(y = lyricsTop)
                .fillMaxWidth()
                .height((with(dens) { (footTop * 0.92f).toDp() } - lyricsTop).coerceAtLeast(140.dp)),
        )

        // The lamp (tap: lights down, double-tap: colour, hold: sleep timer), kept on screen and touchable.
        val lampRaw = geo.lamp
        val m = with(dens) { 28.dp.toPx() }
        if (lampRaw != null) {
            val lc = Offset(lampRaw.x.coerceIn(m, max(m, wPx - m)), lampRaw.y.coerceIn(statusPx + m, max(statusPx + m, footTop - m)))
            SideEffect { state.lampAnchor = lc }
            LampHotspot(lc, min(geo.lampR, with(dens) { 60.dp.toPx() }), lampActions)
        } else {
            SideEffect { state.lampAnchor = null }
            GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 4.dp, end = 10.dp + COIN_CLEARANCE))
        }

        // The pilot light on the plinth.
        val jw = hs.jewel
        val jAt = if (jw != null) geo.fit.pt(jw.x, jw.y) else Offset(geo.center.x - geo.platRx * 1.05f, geo.plinthFrontY + geo.fit.dstH * 0.012f)
        val jm = with(dens) { 18.dp.toPx() }
        val jPx = pilotSizePx(jw?.r ?: 0.008f, geo.fit.dstW, dens.density)
        // v1.0.12: "ONDELUNE" engraved on the left of the plinth's front face, the pilot light right after it.
        val etch = remember(geo, hs.etch, jw, jAt, jPx, skin.canvasDisplay) {
            etchLayout(hs.etch, jw, jAt, geo.fit, jPx * 0.5f, dens.density, skin.canvasDisplay)
        }
        val jRaw = etch.jewel
        val jc = Offset(jRaw.x.coerceIn(jm, max(jm, wPx - jm)), jRaw.y.coerceIn(statusPx + jm, max(statusPx + jm, footTop - jm)))
        if (plateImg != null) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
                PlinthEtch(
                    etch, plateImg, night, geo.fit,
                    night = { max(motion.dim, DayLight.nightMix) },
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
        }
        PilotAt(state, jc, etch.pilotSize(jPx), wPx, statusPx + with(dens) { 48.dp.toPx() })

        // v0.9 B: the next-track slip, on a free part of the table above the foot (hidden when there is none).
        val slipPx = rememberSlipSizePx()
        val slipTop = statusPx + with(dens) { 60.dp.toPx() }
        val slipBottom = footTop - with(dens) { 6.dp.toPx() }
        val slipMargin = with(dens) { 12.dp.toPx() }
        val slipAt = remember(geo, hs, jc, wPx, slipTop, slipBottom, slipPx) {
            val extra = ArrayList<androidx.compose.ui.geometry.Rect>(2)
            volumeArea(geo, hs.volume)?.let { extra += it }
            extra += rectAround(jc, jm * 1.5f)
            deckSlipSpot(geo, wPx, slipTop, slipBottom, slipPx.width, slipPx.height, slipMargin, extra)
        }
        NowSlipLayer(state, slipAt) { reveal.value }

        // v1.0.12: no pasted wordmark; "Ondelune" is etched in the record's run-out.
        SettingsCoinCorner(state, top = statusTop + 4.dp)
        RightEdgeLyricsZone { ui.lyricsOpen = true }
    }
}

/** A small still of the Lounge for the setup and the choosers: the full-height plate with a record and the arm. */
@Composable
internal fun LoungePreview(spec: SkinSpec, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val hs = remember(spec) { portraitHero(spec, "lounge") }
    val plateName = hs.plate
    val thumb by produceState<ImageBitmap?>(null, spec.id, plateName) {
        value = if (plateName == null) null else withContext(Dispatchers.IO) { runCatching { SkinStore.thumb(context, spec.id, plateName, 360, 780) }.getOrNull() }
    }
    val pal = spec.palette
    Spacer(
        modifier
            .clipToBounds()
            .drawWithCache {
                val img = thumb?.takeIf { it.isAlive() }
                val iw = img?.width?.toFloat() ?: hs.imageW.toFloat()
                val ih = img?.height?.toFloat() ?: hs.imageH.toFloat()
                val cf = CoverFit.of(size.width, size.height, iw, ih)
                val geo = RoomGeo(hs.asUnfolded(), PlateFit(iw, ih, cf.dw / iw, cf.ox, cf.oy))
                val metal = metalFor(spec.arm.style)
                val rec = RecordCache(geo.center, geo.recRx, pal.accent, pal.glow)
                val ySquash = (geo.recRy / geo.recRx).coerceIn(0.1f, 1f)
                val arm = ArmPaths()
                val shade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)), size.height * 0.72f, size.height)
                onDrawBehind {
                    if (img != null) drawPlate(img, geo.fit) else drawProceduralPortrait(geo, hs, pal, metal)
                    drawRecord(rec, 0f, null, null, null, pal.accent.shade(0.35f), ySquash, 32f, 200f, 0.25f)
                    drawRoomArm(geo, 0.3f, 0f, metal, spec.arm.thickness, spec.arm.shape == "s", arm, photo = ArmSprites.forSpec(spec))
                    drawRect(shade, Offset(0f, size.height * 0.72f), androidx.compose.ui.geometry.Size(size.width, size.height * 0.28f))
                    drawLine(pal.accentBright.copy(alpha = 0.8f), Offset(size.width * 0.06f, size.height * 0.05f), Offset(size.width * 0.3f, size.height * 0.05f), 2f)
                    val ty = size.height * 0.86f
                    drawLine(pal.text.copy(alpha = 0.6f), Offset(size.width * 0.3f, ty), Offset(size.width * 0.7f, ty), 3f)
                    drawLine(pal.accent.copy(alpha = 0.7f), Offset(size.width * 0.08f, size.height * 0.91f), Offset(size.width * 0.92f, size.height * 0.91f), 1f)
                }
            },
    )
}
