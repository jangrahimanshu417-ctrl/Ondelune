package com.ondelune.player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * v2.0 Minimal, held sideways (phones and tablets): the room's material macro (its landscape picture when the room
 * has one, else the portrait one, cropped), the record alone in the middle with the room's label ring, and the
 * same darkened bar of controls as the Full deck sideways. The record keeps the deck's gestures.
 */
@Composable
fun LandscapeMinimal(
    state: AppState,
    spec: SkinSpec,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    status: OutputStatus,
    lyricLine: String?,
    deckActions: DeckActions,
    lyrics: LyricsFeed? = null, // 2.15.0: the lyrics, as in the full sideways room (null: none here)
    lampActions: LampActions? = null, // 2.15.0: the glow dot's lamp / sleep gestures (null: no dot)
) {
    val skin = LocalSkin.current
    val motion = state.motion
    // 2.15.0: keep the time of day on the clock and the tilt/room-hidden flag current here too, as the other views do.
    DayLightDriver(rememberReduceMotion())
    TrackRoomCover(motion, state)
    // Without lyrics here a stale open flag would swallow the first Back; with them, an open overlay simply carries over.
    LaunchedEffect(lyrics == null) { if (lyrics == null && state.ui.lyricsOpen) state.ui.lyricsOpen = false } // 2.15.0
    val reveal = rememberLyricsReveal(lyrics != null && state.ui.lyricsOpen) // 2.15.0
    // 2.16.0: the fallback is chosen by whether the room ships its landscape picture, not by which decode lands
    // first (the cropped portrait backdrop used to show, then jump to the landscape one).
    val context = LocalContext.current
    val packVersion by SkinStore.packVersion.collectAsState()
    val hasWide by produceState<Boolean?>(null, spec.id, packVersion) {
        value = withContext(Dispatchers.IO) { hasPackFile(context, spec.id, LANDSCAPE_MINIMAL) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val wide = rememberSkinImage(spec.id, LANDSCAPE_MINIMAL, wPx.roundToInt(), hPx.roundToInt())
        val tall = rememberSkinImage(spec.id, if (hasWide == false) spec.portrait.minimalBackdrop else null, hPx.roundToInt(), wPx.roundToInt())
        val backdrop = wide ?: tall
        val barH = hPx * LANDSCAPE_BAR_FRACTION
        val upper = hPx - barH
        val recR = min(upper * 0.44f, wPx * 0.22f)
        val recC = Offset(wPx / 2f, upper * 0.52f)
        val plane = rememberUpdatedState<(Offset) -> Offset> { p -> Offset((p.x - recC.x) / recR, (p.y - recC.y) / recR) }
        val acts = rememberUpdatedState(deckActions)
        Box(Modifier.fillMaxSize()) {
            // The material, cover-fitted, with the deck's soft vignette; a velvet gradient until it is ready.
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val b = backdrop?.takeIf { it.isAlive() }
                        val fit = b?.let { CoverFit.of(size.width, size.height, it.width.toFloat(), it.height.toFloat()) }
                        val bg = spec.palette.background
                        val velvet = Brush.verticalGradient(0f to bg.shade(1.3f), 0.5f to bg, 1f to bg.shade(0.45f))
                        val vignette = Brush.radialGradient(
                            0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.5f),
                            center = recC, radius = max(size.width, size.height) * 0.62f,
                        )
                        val pool = Brush.radialGradient(listOf(spec.palette.glow.copy(alpha = 0.10f), Color.Transparent), recC, recR * 2.2f)
                        onDrawBehind {
                            drawRect(bg)
                            val drawn = b != null && fit != null && drawCovered(b, fit)
                            if (!drawn) drawRect(velvet)
                            drawRect(pool)
                            drawRect(vignette)
                        }
                    },
            )
            // The record, turning, with the room's ring; the deck's gestures on it.
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                        val label = skin.accent.shade(0.35f)
                        val rec = RecordCache(recC, recR, skin.accent, skin.glow)
                        val ring = LabelRings.forRoom(spec.id)
                        val shadow = Brush.radialGradient(
                            0.80f to Color.Black.copy(alpha = 0.55f), 1f to Color.Transparent,
                            center = recC + Offset(recR * 0.04f, recR * 0.09f), radius = recR * 1.14f,
                        )
                        onDrawBehind {
                            drawCircle(shadow, recR * 1.14f, recC + Offset(recR * 0.04f, recR * 0.09f))
                            val fade = motion.change.crossfade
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
                                wear = motion.wear,
                                wearArt = WearArt.recordFor(motion.wear),
                                glintX = motion.tiltX,
                                glintY = motion.tiltY,
                                ring = ring,
                            )
                        }
                    }
                    .deckGestures(plane, acts),
            )
            if (lyrics != null) LyricsScrim(motion) { reveal.value } // 2.15.0: the room dims under the lyrics
            LandscapeBar(
                state, spec, status, lyricLine,
                lyricsDim = { reveal.value }, // 2.15.0
                modifier = Modifier
                    .offset { IntOffset(0, upper.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { barH.toDp() }),
            )
            // The seek line on the bar's top edge, as in the regular sideways room.
            val half = with(density) { SEEK_HALF.toPx() }
            Box(
                Modifier
                    .offset { IntOffset(0, (upper - half).roundToInt()) }
                    .fillMaxWidth()
                    .height(SEEK_HALF * 2)
                    .graphicsLayer { alpha = (1f - 0.5f * reveal.value).coerceIn(0f, 1f) }, // 2.15.0: as in the full view
            ) {
                SeekLine(state, Modifier.fillMaxSize(), lineFromTop = SEEK_HALF, rest = 0.42f) { up, _ ->
                    if (up) state.ui.openCrate()
                }
            }
            val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
            // 2.15.0: the lyrics, the glow dot (lamp / sleep) and the right-edge lyrics strip, as in the full sideways room.
            if (lyrics != null) {
                val lyricsTop = statusTop + 118.dp
                LyricsOverlay(
                    state, lyrics, reveal,
                    Modifier
                        .offset(y = lyricsTop)
                        .fillMaxWidth()
                        .height(with(density) { (hPx * 0.86f).toDp() - lyricsTop }.coerceAtLeast(120.dp)),
                )
            }
            if (lampActions != null) {
                GlowDot(motion, lampActions, Modifier.align(Alignment.TopEnd).padding(top = statusTop + 14.dp, end = 14.dp + COIN_CLEARANCE))
            }
            // 2.15.0: the strip spans the room above the bar only (as the full view's deck box), so it never sits over the seek line or bar.
            if (lyrics != null) {
                Box(Modifier.fillMaxWidth().height(with(density) { upper.toDp() })) {
                    RightEdgeLyricsZone { state.ui.lyricsOpen = true }
                }
            }
            SettingsCoinCorner(state, top = statusTop + 14.dp, end = 14.dp)
        }
    }
}

/** 2.16.0: whether a pack has [name] (the same lookup as SkinStore.readFile, without reading it). */
private fun hasPackFile(context: android.content.Context, id: String, name: String): Boolean = runCatching {
    if (id == SkinStore.BUILT_IN) {
        context.assets.list("skins/$id")?.contains(name) == true
    } else {
        java.io.File(SkinStore.dir(context, id), name).exists()
    }
}.getOrDefault(false)

/** v2.0: a room's own landscape Minimal picture (optional; the portrait one is cropped when it is missing). */
const val LANDSCAPE_MINIMAL = "landscape_minimal.webp"
