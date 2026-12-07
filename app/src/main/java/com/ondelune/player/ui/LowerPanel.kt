package com.ondelune.player.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.SkinSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val LOWER_ART_W = 1536f
private const val LOWER_ART_H = 416f

/** The y (in panel pixels) of the line sleeves stand on, or of the crate rim, kept in a sensible band. */
fun lowerBaseLine(spec: SkinSpec, style: String, fit: CoverFit, h: Float): Float {
    val lower = spec.lower.forStyle(style)
    val frac = if (style == "crate") lower.rimY else lower.baseY
    return (fit.oy + frac * fit.dh).coerceIn(h * 0.44f, h * 0.76f)
}

/**
 * The lower panel's solid backdrop: the style's art covering the panel, or a rich procedural gradient in
 * the skin palette when the art is missing. Never transparent.
 */
fun DrawScope.drawLowerBackdrop(style: String, art: ImageBitmap?, fit: CoverFit, baseY: Float, pal: Palette) {
    val w = size.width
    val h = size.height
    val bg = pal.background
    drawRect(bg.shade(0.75f))
    if (art != null && drawCovered(art, fit)) return
    when (style) {
        "crate" -> {
            drawRect(Brush.verticalGradient(listOf(bg.shade(0.55f), bg.shade(0.3f)), 0f, baseY), Offset.Zero, Size(w, baseY))
            // Rows of sleeve tops seen from above, darker toward the back.
            val rows = 4
            val top = h * 0.14f
            for (r in 0 until rows) {
                val y0 = top + (baseY - top) * r / rows
                val rowH = (baseY - top) / rows
                var x = -((r * 13) % 7).toFloat() * w * 0.004f
                var k = r * 31
                while (x < w) {
                    k = (k * 1103515245 + 12345) and 0x7fffffff
                    val sw = w * (0.006f + 0.006f * ((k shr 8) % 5) / 4f)
                    val tone = when ((k shr 4) % 5) {
                        0 -> pal.accent.shade(0.42f)
                        1 -> bg.shade(2.2f)
                        2 -> Color(0xFF3A2E2A)
                        3 -> Color(0xFF26302E)
                        else -> pal.glow.shade(0.32f)
                    }
                    val lift = rowH * 0.18f * ((k shr 12) % 4) / 3f
                    drawRect(tone.copy(alpha = 0.55f + 0.1f * r), Offset(x, y0 + lift), Size(sw, rowH * 1.1f - lift))
                    drawLine(Color.White.copy(alpha = 0.07f), Offset(x, y0 + lift), Offset(x + sw, y0 + lift), 1f)
                    x += sw + w * 0.0015f
                }
                drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), y0, y0 + rowH * 0.5f), Offset(0f, y0), Size(w, rowH * 0.5f))
            }
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent), 0f, top * 1.6f), Offset.Zero, Size(w, top * 1.6f))
            // Crate front
            val wood = pal.accent.shade(0.30f)
            drawRect(Brush.verticalGradient(listOf(wood.shade(1.25f), wood.shade(0.55f), bg.shade(0.4f)), baseY, h), Offset(0f, baseY), Size(w, h - baseY))
            var gx = 0f
            var g = 0
            while (gx < w) {
                drawLine(Color.Black.copy(alpha = if (g % 2 == 0) 0.06f else 0.03f), Offset(gx, baseY + 2f), Offset(gx + w * 0.02f, h), 1f)
                gx += w * 0.013f
                g++
            }
            drawLine(pal.accentBright.copy(alpha = 0.35f), Offset(0f, baseY), Offset(w, baseY), 1.4f)
        }
        "tabletop" -> {
            drawRect(Brush.verticalGradient(listOf(bg.shade(1.15f), bg.shade(0.8f), bg.shade(0.38f)), 0f, h))
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, pal.glow.copy(alpha = 0.10f), Color.Transparent), baseY - h * 0.18f, baseY + h * 0.06f),
                Offset(0f, baseY - h * 0.18f),
                Size(w, h * 0.24f),
            )
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.05f), Color.Transparent), w * 0.2f, w * 0.8f), Offset(0f, baseY), Size(w, h - baseY))
        }
        "glass" -> {
            drawRect(Brush.verticalGradient(listOf(Color(0xFF15171C), Color(0xFF0B0C10), Color(0xFF050608)), 0f, h))
            drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = 0.35f), Color.Transparent), 0f, h))
            drawLine(pal.accent.copy(alpha = 0.75f), Offset(0f, h * 0.04f), Offset(w, h * 0.04f), 1.4f)
            drawLine(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.06f), Color.Transparent)), Offset(w * 0.1f, h), Offset(w * 0.55f, 0f), w * 0.08f)
        }
        else -> {
            // Shelf: a plank whose top surface is the base line, a front edge and a calm area for the buttons.
            drawRect(Brush.verticalGradient(listOf(bg.shade(1.2f), bg.shade(0.7f)), 0f, baseY), Offset.Zero, Size(w, baseY))
            val plank = pal.accent.shade(0.34f)
            val topH = h * 0.045f
            drawRect(Brush.verticalGradient(listOf(plank.shade(0.8f), plank.shade(1.25f)), baseY - topH, baseY), Offset(0f, baseY - topH), Size(w, topH))
            val edge = h * 0.07f
            drawRect(Brush.verticalGradient(listOf(plank.shade(0.9f), plank.shade(0.45f)), baseY, baseY + edge), Offset(0f, baseY), Size(w, edge))
            drawLine(pal.accentBright.copy(alpha = 0.3f), Offset(0f, baseY), Offset(w, baseY), 1.2f)
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), bg.shade(0.35f)), baseY + edge, h), Offset(0f, baseY + edge), Size(w, h - baseY - edge))
        }
    }
}

/** The thin divider between the deck and the lower panel. */
fun DrawScope.drawLowerDivider(pal: Palette) {
    val w = size.width
    drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), 0f, 10f * density), Offset.Zero, Size(w, 10f * density))
    drawLine(
        Brush.horizontalGradient(listOf(Color.Transparent, pal.accent.copy(alpha = 0.55f), pal.accent.copy(alpha = 0.55f), Color.Transparent)),
        Offset(0f, 0.5f), Offset(w, 0.5f), 1f * density,
    )
}

/**
 * The lower 30% of the unfolded screen (or the lower half in tabletop): the chosen style's art as a
 * solid background, the title line, the sleeve row standing on the base line, and the transport.
 */
@Composable
fun LowerPanel(
    state: AppState,
    spec: SkinSpec,
    style: String,
    art: ImageBitmap?,
    status: OutputStatus,
    lyricLine: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val skin = LocalSkin.current
    val motion = state.motion
    val ui = state.ui
    BoxWithConstraints(modifier.clipToBounds()) {
        val dens = LocalDensity.current
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val crate = style == "crate"
        val fit = CoverFit.of(w, h, art?.width?.toFloat() ?: LOWER_ART_W, art?.height?.toFloat() ?: LOWER_ART_H)
        val baseY = lowerBaseLine(spec, style, fit, h)
        val pal = spec.palette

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
                    onDrawBehind {
                        drawLowerBackdrop(style, art, fit, baseY, pal)
                        drawLowerDivider(pal)
                    }
                },
        )

        val ctx = state.playContext
        val tagPx = if (ctx != null) with(dens) { 18.dp.toPx() } else 0f
        val titleTopPx = with(dens) { 6.dp.toPx() } + tagPx
        val titleHPx = with(dens) { 42.dp.toPx() }
        val rowTopPx = titleTopPx + titleHPx
        val minSleeve = with(dens) { 44.dp.toPx() }
        val maxSleeve = with(dens) { 220.dp.toPx() }
        val reflect = style == "tabletop" || style == "glass"

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.lights.coerceIn(0f, 1f) * 0.98f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            if (crate) {
                val sleevePx = ((baseY - rowTopPx) / 0.82f).coerceIn(minSleeve, maxSleeve)
                val sleeveDp = with(dens) { sleevePx.toDp() }
                val clipTop = (baseY - sleevePx * 0.82f).coerceAtLeast(0f)
                Box(
                    Modifier
                        .offset { IntOffset(0, clipTop.roundToInt()) }
                        .fillMaxWidth()
                        .height(with(dens) { (baseY - clipTop).coerceAtLeast(1f).toDp() })
                        .clipToBounds(),
                ) {
                    SleeveRow(
                        state, style, sleeveDp, 0.dp, reflect = false,
                        modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(sleeveDp),
                    ) { ui.openCrate() }
                }
                // The rim catches the light in front of the sinking sleeves.
                Spacer(
                    Modifier
                        .offset { IntOffset(0, (baseY - 2f).roundToInt()) }
                        .fillMaxWidth()
                        .height(6.dp)
                        .drawWithCache {
                            val rim = Brush.horizontalGradient(listOf(Color.Transparent, pal.accentBright.copy(alpha = 0.35f), pal.accentBright.copy(alpha = 0.35f), Color.Transparent))
                            onDrawBehind {
                                drawLine(rim, Offset(0f, 2f), Offset(size.width, 2f), 1.2f * density)
                                drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent), 3f, size.height), Offset(0f, 3f), Size(size.width, size.height - 3f))
                            }
                        },
                )
            } else {
                val sleevePx = (baseY - rowTopPx - with(dens) { 4.dp.toPx() }).coerceIn(minSleeve, maxSleeve)
                val extraPx = if (reflect) sleevePx * 0.30f else sleevePx * 0.10f
                val sleeveDp = with(dens) { sleevePx.toDp() }
                val extraDp = with(dens) { extraPx.toDp() }
                SleeveRow(
                    state, style, sleeveDp, extraDp, reflect,
                    modifier = Modifier
                        .offset { IntOffset(0, (baseY - sleevePx).roundToInt()) }
                        .fillMaxWidth()
                        .height(sleeveDp + extraDp),
                ) { ui.openCrate() }
            }

            // The seek hairline just above the transport, then the transport below it.
            val hairHpx = with(dens) { 44.dp.toPx() }
            val hairCenter = baseY + maxOf(h * 0.045f, with(dens) { 14.dp.toPx() })
            Box(
                Modifier
                    .offset { IntOffset(0, (hairCenter - hairHpx / 2f).roundToInt()) }
                    .fillMaxWidth()
                    .height(44.dp),
                contentAlignment = Alignment.Center,
            ) {
                SeekHairline(state, Modifier.fillMaxWidth(0.80f).height(44.dp))
            }

            // Transport below the hairline (on the crate front for the crate style).
            val regionTop = hairCenter + with(dens) { 10.dp.toPx() }
            val insetPx = with(dens) { bottomInset.toPx() }
            val regionH = (h - insetPx - regionTop).coerceAtLeast(with(dens) { 40.dp.toPx() })
            val mainPx = (regionH * 0.80f).coerceIn(with(dens) { 40.dp.toPx() }, with(dens) { 68.dp.toPx() })
            val mainDp = with(dens) { mainPx.toDp() }
            val top = (regionTop + (regionH - mainPx) / 2f).coerceAtMost(h - mainPx)
            Box(
                Modifier
                    .offset { IntOffset(0, top.roundToInt()) }
                    .fillMaxWidth()
                    .height(mainDp),
                contentAlignment = Alignment.Center,
            ) {
                TransportRow(spec.buttons, state.now.isPlaying, big = true, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() }, mainSize = mainDp)
            }

            if (ctx != null) PlayingFromTag(ctx.name, Modifier.padding(start = 22.dp, top = 6.dp)) { state.clearContext() }

            NowPlayingStrip(
                state, status, lyricLine,
                Modifier
                    .offset { IntOffset(0, titleTopPx.roundToInt()) }
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                titleSize = 22.sp,
                artistSize = 17.sp,
                showHairline = false,
            ) { ui.outputOpen = true }
        }
    }
}

/** A still preview of one lower style with the current skin, for onboarding and the Look picker. */
@Composable
fun LowerStylePreview(spec: SkinSpec, style: String, art: ImageBitmap?, modifier: Modifier = Modifier) {
    val pal = spec.palette
    val sleeves = listOf(pal.accent.shade(0.8f), Color(0xFF6B1E2E), pal.background.shade(3f), Color(0xFF8C5A1F), Color(0xFF1F4E5F))
    Spacer(
        modifier
            .clipToBounds()
            .drawWithCache {
                val fit = CoverFit.of(size.width, size.height, art?.width?.toFloat() ?: LOWER_ART_W, art?.height?.toFloat() ?: LOWER_ART_H)
                val baseY = lowerBaseLine(spec, style, fit, size.height)
                onDrawBehind {
                    drawLowerBackdrop(style, art, fit, baseY, pal)
                    drawLowerDivider(pal)
                    drawPreviewSleeves(style, baseY, sleeves)
                    // Three coin-sized buttons below the base line.
                    val r = min(size.height * 0.07f, size.width * 0.035f)
                    val y = baseY + (size.height - baseY) * 0.55f
                    for (i in -1..1) {
                        val c = Offset(size.width / 2f + i * r * 3.2f, y)
                        val rr = if (i == 0) r * 1.25f else r
                        drawCircle(Color.Black.copy(alpha = 0.5f), rr, c + Offset(0f, rr * 0.15f))
                        drawCircle(Brush.radialGradient(listOf(pal.accentBright, pal.accent, pal.accent.shade(0.5f)), c - Offset(rr * 0.3f, rr * 0.4f), rr * 1.6f), rr, c)
                    }
                    val lineY = max(size.height * 0.08f, 6f)
                    drawLine(pal.text.copy(alpha = 0.55f), Offset(size.width * 0.08f, lineY), Offset(size.width * 0.34f, lineY), 2f)
                    drawLine(pal.accent.copy(alpha = 0.55f), Offset(size.width * 0.36f, lineY), Offset(size.width * 0.5f, lineY), 2f)
                }
            },
    )
}

/** "Playing from · <name>", engraved in the skin's panel colours; a tap (or its ×) returns to the full library. */
@Composable
fun PlayingFromTag(name: String, modifier: Modifier = Modifier, onClear: () -> Unit) {
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    androidx.compose.foundation.layout.Row(
        modifier.tap(onClear).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Text(
            "PLAYING FROM · " + name.uppercase(),
            color = pal.sheetTextDim.copy(alpha = 0.85f),
            fontFamily = skin.display,
            fontSize = 10.sp,
            letterSpacing = 2.2.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            style = androidx.compose.ui.text.TextStyle(
                shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 1.2f), 1.5f),
            ),
            modifier = Modifier.widthIn(max = 420.dp),
        )
        androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 8.dp))
        androidx.compose.material3.Text("×", color = pal.sheetAccent.copy(alpha = 0.9f), fontSize = 13.sp, fontFamily = skin.display)
    }
}
