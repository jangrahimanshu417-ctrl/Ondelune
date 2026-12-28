package com.ondelune.player.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.SkinSpec
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.rememberUpdatedState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val LOWER_ART_W = 1536f
private const val LOWER_ART_H = 416f

/**
 * Where everything in the lower panel goes, in panel pixels, for one style and panel size. Built once per
 * size (see [lowerGeo]); the title band, the "Playing from" tag, the sleeve row and the transport never
 * overlap.
 */
@Immutable
class LowerGeo(
    val style: String,
    val w: Float,
    val h: Float,
    /** How the style's art covers the panel (cropped, never stretched; a positive [CoverFit.oy] is mirrored). */
    val fit: CoverFit,
    val tagTop: Float,
    val titleTop: Float,
    /** Nothing of the sleeve row may rise above this line (the title band's bottom plus a gap). */
    val minTop: Float,
    /** True when the panel is too short for a transport below the sleeves: it sits at the end of the title band. */
    val inlineTransport: Boolean,
    val transportTop: Float,
    val transportSize: Float,
    /** Sleeve side before any centre scaling; 0 when the panel is too short for sleeves (the row is hidden). */
    val sleeve: Float,
    val spacing: Float,
    val rowTop: Float,
    val rowH: Float,
    /** Top of an unscaled sleeve, in row coordinates. */
    val sleeveY: Float,
    /** The style's line: the base line (shelf, glass, carousel centre), the rail (gallery) or the slot floor (drawer). */
    val lineY: Float,
    val floorTop: Float = 0f,
    val floorBottom: Float = 0f,
    val frontY: Float = 0f,
    val baseFrac: Float = 0.62f,
    val arcRise: Float = 0f,
    /** Carousel: how far the sleeves' base was moved from the art's arc to make room for the transport. */
    val arcShift: Float = 0f,
    /** v2.2.0: shelf/glass bays: where the sleeves stand in the bay tile (fraction of its height); 0: no bays. */
    val bayStand: Float = 0f,
    /** v2.4.0: shelf/glass: the sleeves' cast shadow on the wall behind them; null: none. */
    val castShadow: com.ondelune.player.skin.CastShadow? = null,
) {
    val pitch: Float get() = sleeve + spacing
    val showRow: Boolean get() = sleeve > 0f
    /** v2.2.0: true when every sleeve stands in its own bay tile (the row box starts at the bays' top). */
    val bays: Boolean get() = bayStand > 0f

    /** Carousel: the y of the arc under panel x [x] (the art's parabola mapped through the crop). */
    fun arcY(x: Float): Float {
        val t = 2f * (x - fit.ox) / fit.dw - 1f
        return fit.oy + (baseFrac - arcRise * t * t) * fit.dh + arcShift
    }
}

/**
 * v1.0.9: [fit] moved so the art's line ([artLine], a fraction of the art's height) lands exactly on [lineY], where
 * the sleeves stand. When moving up would open a gap at the bottom, the art grows about the line until it covers
 * the panel again (a gap at the top is mirrored by drawLowerArt). Unchanged when the line is already in place.
 */
internal fun fitToLine(fit: CoverFit, w: Float, h: Float, artLine: Float, lineY: Float): CoverFit {
    if (kotlin.math.abs(fit.oy + artLine * fit.dh - lineY) < 0.5f) return fit
    var dw = fit.dw
    var dh = fit.dh
    var oy = lineY - artLine * dh
    if (oy + dh < h) {
        val k = (h - lineY) / ((1f - artLine) * dh).coerceAtLeast(1f)
        dw *= k
        dh *= k
        oy = lineY - artLine * dh
    }
    val ox = (fit.ox + (fit.dw - dw) / 2f).coerceIn(min(w - dw, 0f), 0f)
    return CoverFit(ox, oy, dw, dh)
}

/**
 * A cover fit for the Gallery Rail that keeps its rail ([railY] of the art) at or below [railMin], under
 * the title: first by using the cropped margin, then by mirroring the plain wall above the rail into the
 * top (at most 85% of it), then by a zoom (at most 1.6x, only on small panels).
 */
private fun railFit(w: Float, h: Float, aw: Float, ah: Float, railY: Float, railMin: Float): CoverFit {
    val base = CoverFit.of(w, h, aw, ah)
    if (base.oy + railY * base.dh >= railMin) return base
    val oy = min(0f, railMin - railY * base.dh)
    if (oy + railY * base.dh >= railMin - 0.5f) return CoverFit(base.ox, oy, base.dw, base.dh)
    val band = railY * base.dh
    if (railMin <= band * 1.85f) return CoverFit(base.ox, railMin - band, base.dw, base.dh)
    val z = min(1.6f, railMin / (band * 1.85f))
    val dw = base.dw * z
    val dh = base.dh * z
    val zBand = railY * dh
    return CoverFit((w - dw) / 2f, min(zBand * 0.85f, railMin - zBand), dw, dh)
}

/**
 * Lays out the lower panel for [style] in a [w] x [h] panel. [density] and [fontScale] size the title band;
 * [tag] is true while a "Playing from" tag shows; [inset] is the navigation bar's height.
 */
fun lowerGeo(
    spec: SkinSpec,
    style: String,
    w: Float,
    h: Float,
    artW: Float,
    artH: Float,
    density: Float,
    fontScale: Float,
    tag: Boolean,
    inset: Float,
    cover: Boolean = false,
): LowerGeo {
    val dp = density
    val art = spec.lower.forStyle(style, cover)
    // v2.2.0: a slot may borrow another style's layout (skin.json "layout"); the art stays the slot's own.
    val lay = art.layout ?: style
    val seekHalf = SEEK_HALF.value * dp
    val tagH = (4f + 10f * fontScale * 1.4f) * dp
    val titleH = (10f + 22f * fontScale * 1.32f) * dp
    val gap = 6f * dp
    val minT = 40f * dp
    val maxT = 64f * dp
    val minS = 40f * dp
    // Below this the row is hidden rather than overlapping the title (only on very short panels).
    val minRow = 20f * dp
    val maxS = max(minS, min(220f * dp, w * 0.3f))
    val bottom = max(h - inset - 4f * dp, h * 0.5f)
    val contentTop = seekHalf + if (tag) tagH else 0f
    val inlineSize = max(36f * dp, min(titleH, 44f * dp))

    // On narrow (portrait) screens about three sleeves show, the side ones cut off by the screen edges.
    fun sideGap(s: Float, base: Float): Float = if (w < 600f * dp && s > 0f) max(base, min(s, w * 0.44f - s)) else base

    // The transport in the region [a, b]: as large as fits (40-64 dp), centred, never below b.
    fun tSize(a: Float, b: Float, fill: Float): Float = ((b - a) * fill).coerceIn(minT, maxT)
    fun tTop(a: Float, b: Float, size: Float): Float = if (b - a >= size) a + (b - a - size) / 2f else b - size

    when (lay) {
        "gallery" -> {
            val knob = 4f * dp
            // The tag's room is kept (unless the panel is short), so the art never jumps when a tag appears.
            val reserveTag = tag || h >= 200f * dp
            val railMin = seekHalf + (if (reserveTag) tagH else 0f) + titleH + gap + knob
            val fit = railFit(w, h, artW, artH, art.railY, railMin)
            val rail = fit.oy + art.railY * fit.dh
            val titleTop = max(contentTop, rail - knob - gap - titleH)
            val minTop = titleTop + titleH + gap
            // A sleeve hangs on wires 0.2 of its size long; the centre one is 1.12x about the rail; a soft shadow below.
            // v1.0.10: with a niche tile the wires are longer (the arch's crown shows above each sleeve) and the
            // sleeves farther apart (each niche is wider than its sleeve).
            val tiled = art.tile != null
            val wireK = if (tiled) 0.55f else 0.2f
            fun sizeFor(space: Float): Float {
                var s = space / (1.12f * (1f + wireK) + 0.08f)
                val forced = minTop - rail
                if (forced > s * wireK) s = (space - 1.12f * forced) / (1.12f + 0.08f)
                return s
            }
            var inline = false
            var t = tSize(rail, bottom, 0.24f)
            var s = sizeFor(bottom - t - gap - rail)
            if (s < minS) {
                inline = true
                s = sizeFor(bottom - rail)
            }
            s = min(s, maxS)
            if (s < minRow) s = 0f
            val wire = max(s * wireK, minTop - rail)
            val sleeveBottom = rail + 1.12f * (wire + s)
            val tTopPx: Float
            if (inline) {
                t = inlineSize
                tTopPx = titleTop + (titleH - t) / 2f
            } else {
                val a = sleeveBottom + s * 0.08f
                t = tSize(a, bottom, 0.8f)
                tTopPx = tTop(a, bottom, t)
            }
            val rowTop = rail - knob - 2f * dp
            val rowBottom = sleeveBottom + s * 0.1f
            // v1.0.10: with a tile (an open arch bay, pillar centre to pillar centre) the pitch is the tile's width at
            // the row's height, so neighbouring bays share their pillars and form one colonnade.
            val tilePitch = if (tiled && art.tileAspect > 0.1f && s > 0f) (rowBottom - rail) * art.tileAspect else 0f
            return LowerGeo(
                lay, w, h, fit, seekHalf, titleTop, minTop, inline, tTopPx, t, s, if (tilePitch > s) tilePitch - s else sideGap(s, s * (if (tiled) 0.62f else 0.35f)),
                rowTop, rowBottom - rowTop, rail + wire - rowTop, rail,
            )
        }
        "drawer" -> {
            val fit = CoverFit.of(w, h, artW, artH)
            val ft = fit.oy + art.floorTop * fit.dh
            val fb = fit.oy + art.floorBottom * fit.dh
            val fy = fit.oy + art.frontY * fit.dh
            val minTop = contentTop + titleH + gap
            val rest = fb - 0.05f * (fb - ft)
            // The transport sits on the drawer front.
            val a = fy + 3f * dp
            var t = tSize(a, bottom, 0.86f)
            var tTopPx = tTop(a, bottom, t)
            var inline = false
            // The centre sleeve is 1.1x about its bottom and lifted by 0.035 of its size.
            fun sizeFor(sb: Float): Float = min((sb - minTop) / 1.135f, (sb - ft) * art.fill) // v1.0.10: the room's fill
            var sb = min(rest, tTopPx - gap)
            var s = sizeFor(sb)
            if (s < minS) {
                inline = true
                sb = min(bottom, max(rest, fy))
                s = sizeFor(sb)
                t = inlineSize
                tTopPx = contentTop + (titleH - t) / 2f
            }
            s = min(s, maxS)
            if (s < minRow) s = 0f
            val rowTop = min(ft, sb - 1.135f * s) - 2f * dp
            val rowBottom = max(fb, sb + 0.1f * s)
            return LowerGeo(
                lay, w, h, fit, seekHalf, contentTop, minTop, inline, tTopPx, t, s, sideGap(s, s * (if (art.fill < 0.9f) 0.5f else 0.3f)),
                rowTop, rowBottom - rowTop, sb - s - rowTop, sb,
                floorTop = ft, floorBottom = fb, frontY = fy,
            )
        }
        "carousel" -> {
            val fit = CoverFit.of(w, h, artW, artH)
            val minTop = contentTop + titleH + gap
            val tc = 2f * (w / 2f - fit.ox) / fit.dw - 1f
            val artBase = fit.oy + (art.baseY - art.arcRise * tc * tc) * fit.dh
            val maxC = min(maxS, w * 0.28f)
            var shift = min(0f, (bottom - minT - gap) - artBase)
            var base = artBase + shift
            var s = min(base - minTop, maxC)
            var inline = false
            var t: Float
            var tTopPx: Float
            if (s < minS) {
                inline = true
                base = bottom - 4f * dp
                shift = base - artBase
                s = min(base - minTop, maxC)
                t = inlineSize
                tTopPx = contentTop + (titleH - t) / 2f
            } else {
                t = tSize(base + gap, bottom, 0.8f)
                tTopPx = tTop(base + gap, bottom, t)
            }
            if (s < minRow) s = 0f
            // v1.0.9: the art moves with the sleeves, so they always stand on its arc.
            val moved = fitToLine(fit, w, h, art.baseY - art.arcRise * tc * tc, base)
            return LowerGeo(
                lay, w, h, moved, seekHalf, contentTop, minTop, inline, tTopPx, t, s, s * 0.1f,
                base - s, s * 1.3f, 0f, base,
                baseFrac = art.baseY, arcRise = art.arcRise, arcShift = 0f,
            )
        }
        else -> {
            // Shelf and Smoked glass: sleeves stand on the base line.
            val fit = CoverFit.of(w, h, artW, artH)
            val minTop = contentTop + titleH + gap
            var base = (fit.oy + art.baseY * fit.dh).coerceIn(h * 0.44f, h * 0.76f)
            val below = max(h * 0.03f, 8f * dp)
            base = min(base, bottom - minT - below)
            var s = min(base - minTop, maxS)
            var inline = false
            var t: Float
            var tTopPx: Float
            if (s < minS) {
                inline = true
                base = bottom - 4f * dp
                s = min(base - minTop, maxS)
                t = inlineSize
                tTopPx = contentTop + (titleH - t) / 2f
            } else {
                t = tSize(base + below, bottom, 0.8f)
                tTopPx = tTop(base + below, bottom, t)
            }
            if (s < minRow) s = 0f
            val extra = if (lay == "glass") s * 0.30f else s * 0.10f
            // v1.0.9: the art moves with the sleeves, so they always stand on its ledge.
            val moved = fitToLine(fit, w, h, art.baseY, base)
            // v2.2.0: bays (a tile per sleeve, e.g. the Taj's glowing jali): each sleeve stands in its own bay, the bays
            // touch (pitch = one bay), a bay never rises above the tag line, and on narrow screens (the cover screen)
            // the sleeves are 15% smaller so the side bays show. Every sleeve keeps the same size, centred.
            val bayAspect = if (art.tile != null && art.tileAspect > 0.1f) art.tileAspect else 0f
            if (bayAspect > 0f && s > 0f) {
                val perS = 1f / (art.tileFill * bayAspect)
                var bs = min(s, base / (art.tileStand * perS)) // the bays may rise to the panel's top; the title reads over them
                if (w < 600f * dp) bs *= 0.85f
                if (bs >= minRow) {
                    val th = bs * perS
                    val tw = th * bayAspect
                    val bayTop = base - art.tileStand * th
                    val rowBottom = max(bayTop + th, base + bs * 0.1f)
                    return LowerGeo(
                        lay, w, h, moved, seekHalf, contentTop, minTop, inline, tTopPx, t, bs, tw - bs,
                        bayTop, rowBottom - bayTop, base - bs - bayTop, base,
                        bayStand = art.tileStand,
                        castShadow = art.castShadow,
                    )
                }
            }
            return LowerGeo(
                lay, w, h, moved, seekHalf, contentTop, minTop, inline, tTopPx, t, s, sideGap(s, s * 0.12f),
                base - s, s + extra, 0f, base,
                castShadow = art.castShadow,
            )
        }
    }
}

/**
 * Draws the style's art through [fit]. A positive [CoverFit.oy] (the Gallery Rail moved below the title)
 * is filled with the art's own top band, mirrored, so the panel stays covered without stretching.
 * Returns false (drawing nothing) when the bitmap is gone.
 */
fun DrawScope.drawLowerArt(img: ImageBitmap, fit: CoverFit): Boolean {
    if (!img.isAlive()) return false
    val ox = fit.ox.roundToInt()
    val top = fit.oy.roundToInt()
    val dw = fit.dw.roundToInt().coerceAtLeast(1)
    val dh = fit.dh.roundToInt().coerceAtLeast(1)
    drawImage(
        image = img,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(img.width, img.height),
        dstOffset = IntOffset(ox, top),
        dstSize = IntSize(dw, dh),
        filterQuality = FilterQuality.High,
    )
    if (top > 0) {
        val srcH = (top * img.height.toFloat() / dh).roundToInt().coerceIn(1, img.height)
        withTransform({ scale(1f, -1f, Offset(0f, top.toFloat())) }) {
            drawImage(
                image = img,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(img.width, srcH),
                dstOffset = IntOffset(ox, top),
                dstSize = IntSize(dw, top),
                filterQuality = FilterQuality.High,
            )
        }
    }
    return true
}

/**
 * The lower panel's solid backdrop for one [LowerGeo]: the style's art, or a procedural version in the
 * skin palette when the art is missing, plus the soft shadow under the seam. Brushes and paths are built
 * once (per size) here; [drawBackdrop] allocates nothing.
 */
class LowerBackdropPaint(private val geo: LowerGeo, pal: Palette, dp: Float, private val soft: Boolean = false) {
    private val w = geo.w
    private val h = geo.h
    private val base = pal.background.shade(0.75f)
    private val seamH = 10f * dp
    private val seam = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), 0f, seamH)
    private val fallback: DrawScope.() -> Unit = buildFallback(geo, pal, dp)

    fun DrawScope.drawBackdrop(art: ImageBitmap?) {
        drawRect(base)
        if (art == null || !drawLowerArt(art, geo.fit)) fallback(this)
        // v2.4.0: a soft join has no hard seam shadow (the room fades into the panel instead).
        if (!soft) drawRect(seam, Offset.Zero, Size(w, seamH))
    }

    private fun buildFallback(geo: LowerGeo, pal: Palette, dp: Float): DrawScope.() -> Unit {
        val bg = pal.background
        when (geo.style) {
            "gallery" -> {
                val wall = Brush.verticalGradient(listOf(bg.shade(1.5f), bg.shade(1.05f), bg.shade(0.7f)), 0f, h)
                val wash = Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.07f), Color.Transparent), Offset(w / 2f, 0f), w * 0.45f)
                val rail = geo.lineY
                val t = max(2.5f * dp, h * 0.012f)
                val rod = Brush.verticalGradient(listOf(pal.accentBright, pal.accent, pal.accent.shade(0.45f)), rail - t / 2f, rail + t / 2f)
                val rodShadow = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.4f), Color.Transparent), rail + t / 2f, rail + t / 2f + 5f * dp)
                val x0 = w * 0.012f
                val x1 = w - x0
                val cap = CornerRadius(t * 0.4f)
                return {
                    drawRect(wall)
                    drawRect(wash, Offset.Zero, Size(w, h * 0.6f))
                    drawRect(rodShadow, Offset(x0, rail + t / 2f), Size(x1 - x0, 5f * dp))
                    drawRect(rod, Offset(x0, rail - t / 2f), Size(x1 - x0, t))
                    drawRoundRect(rod, Offset(x0 - t * 0.6f, rail - t * 1.3f), Size(t * 1.4f, t * 2.6f), cap)
                    drawRoundRect(rod, Offset(x1 - t * 0.8f, rail - t * 1.3f), Size(t * 1.4f, t * 2.6f), cap)
                }
            }
            "drawer" -> {
                val ft = geo.floorTop
                val fb = geo.floorBottom
                val fy = geo.frontY
                val frame = Brush.verticalGradient(listOf(bg.shade(0.5f), bg.shade(1.2f), bg.shade(0.55f)), 0f, ft)
                val velvetC = bg.shade(2.1f)
                val velvet = Brush.verticalGradient(listOf(velvetC.shade(0.45f), velvetC, velvetC.shade(0.8f)), ft, fb)
                val backShadow = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), ft, ft + (fb - ft) * 0.3f)
                val trimH = max(2f * dp, h * 0.012f)
                val trim = Brush.horizontalGradient(
                    listOf(pal.accent.shade(0.55f), pal.accentBright, pal.accent.shade(0.7f), pal.accentBright, pal.accent.shade(0.55f)),
                    0f, w,
                )
                val lipC = velvetC.shade(0.5f)
                val front = Brush.verticalGradient(listOf(bg.shade(1.25f), bg.shade(0.75f), bg.shade(0.45f)), fy, h)
                val sheen = Brush.horizontalGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.05f), Color.Transparent, Color.White.copy(alpha = 0.04f), Color.Transparent),
                    0f, w,
                )
                return {
                    drawRect(frame, Offset.Zero, Size(w, ft))
                    drawRect(trim, Offset(0f, ft - trimH * 0.6f), Size(w, trimH * 0.6f))
                    drawRect(velvet, Offset(0f, ft), Size(w, fb - ft))
                    drawRect(backShadow, Offset(0f, ft), Size(w, (fb - ft) * 0.3f))
                    if (fy > fb) drawRect(lipC, Offset(0f, fb), Size(w, fy - fb))
                    drawRect(trim, Offset(0f, fy - trimH), Size(w, trimH))
                    drawRect(front, Offset(0f, fy), Size(w, h - fy))
                    drawRect(sheen, Offset(0f, fy), Size(w, h - fy))
                }
            }
            "carousel" -> {
                val baseY = geo.lineY
                val backdrop = Brush.verticalGradient(listOf(bg.shade(0.45f), bg.shade(1.15f), bg.shade(0.8f)), 0f, baseY)
                val floor = Brush.verticalGradient(listOf(bg.shade(0.6f), bg.shade(0.28f)), baseY - geo.arcRise * geo.fit.dh, h)
                val arc = Path()
                val floorPath = Path()
                val n = 48
                for (i in 0..n) {
                    val x = w * i / n
                    val y = geo.arcY(x)
                    if (i == 0) {
                        arc.moveTo(x, y)
                        floorPath.moveTo(x, y)
                    } else {
                        arc.lineTo(x, y)
                        floorPath.lineTo(x, y)
                    }
                }
                floorPath.lineTo(w, h)
                floorPath.lineTo(0f, h)
                floorPath.close()
                val arcStroke = Stroke(width = max(1.6f * dp, h * 0.008f))
                val glowStroke = Stroke(width = 6f * dp)
                val streak = Brush.verticalGradient(listOf(pal.glow.copy(alpha = 0.10f), Color.Transparent), baseY, h)
                val glowC = pal.accent.copy(alpha = 0.25f)
                return {
                    drawRect(backdrop)
                    drawPath(floorPath, floor)
                    for (k in 0 until 6) {
                        val x = w * (0.1f + 0.16f * k)
                        val y = geo.arcY(x)
                        drawRect(streak, Offset(x - w * 0.015f, y), Size(w * 0.03f, h - y))
                    }
                    drawPath(arc, glowC, style = glowStroke)
                    drawPath(arc, pal.accentBright, style = arcStroke)
                }
            }
            "glass" -> {
                val smoke = Brush.verticalGradient(listOf(Color(0xFF15171C), Color(0xFF0B0C10), Color(0xFF050608)), 0f, h)
                val tint = Brush.verticalGradient(listOf(bg.copy(alpha = 0.35f), Color.Transparent), 0f, h)
                val rim = pal.accent.copy(alpha = 0.75f)
                val glare = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.06f), Color.Transparent))
                return {
                    drawRect(smoke)
                    drawRect(tint)
                    drawLine(rim, Offset(0f, h * 0.04f), Offset(w, h * 0.04f), 1.4f)
                    drawLine(glare, Offset(w * 0.1f, h), Offset(w * 0.55f, 0f), w * 0.08f)
                }
            }
            else -> {
                // Shelf: a plank whose top surface is the base line, a front edge and a calm area for the buttons.
                val baseY = geo.lineY
                val upper = Brush.verticalGradient(listOf(bg.shade(1.2f), bg.shade(0.7f)), 0f, baseY)
                val plank = pal.accent.shade(0.34f)
                val topH = h * 0.045f
                val top = Brush.verticalGradient(listOf(plank.shade(0.8f), plank.shade(1.25f)), baseY - topH, baseY)
                val edge = h * 0.07f
                val front = Brush.verticalGradient(listOf(plank.shade(0.9f), plank.shade(0.45f)), baseY, baseY + edge)
                val lineC = pal.accentBright.copy(alpha = 0.3f)
                val lower = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), bg.shade(0.35f)), baseY + edge, h)
                return {
                    drawRect(upper, Offset.Zero, Size(w, baseY))
                    drawRect(top, Offset(0f, baseY - topH), Size(w, topH))
                    drawRect(front, Offset(0f, baseY), Size(w, edge))
                    drawLine(lineC, Offset(0f, baseY), Offset(w, baseY), 1.2f)
                    drawRect(lower, Offset(0f, baseY + edge), Size(w, max(0f, h - baseY - edge)))
                }
            }
        }
    }
}

/**
 * The lower 30% of the unfolded screen (or the lower half in tabletop): the chosen style's art as a
 * solid background, the title line, the sleeve row and the transport. The seek line sits on the seam
 * above (see RoomScreen); this panel's content starts below its touch target.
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
    lyricsDim: () -> Float = { 0f },
    // v2.4.0: the soft join (px): the caller draws its room this far past the seam; 0 = the classic hard seam.
    blendPx: Float = 0f,
    // v2.4.0: true on the cover screen (the room's cover version of the style's art, when it has one).
    cover: Boolean = false,
) {
    val motion = state.motion
    val ui = state.ui
    BoxWithConstraints(modifier.clipToBounds()) {
        val dens = LocalDensity.current
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val ctx = state.playContext
        val tag = ctx != null
        val insetPx = with(dens) { bottomInset.toPx() }
        val aw = art?.width?.toFloat() ?: LOWER_ART_W
        val ah = art?.height?.toFloat() ?: LOWER_ART_H
        val geo = remember(spec.lower, style, w, h, aw, ah, dens.density, dens.fontScale, tag, insetPx, cover) {
            lowerGeo(spec, style, w, h, aw, ah, dens.density, dens.fontScale, tag, insetPx, cover)
        }
        val pal = spec.palette
        // v1.0.9 Signature rooms: the panel lights up with the room (its lit-night art) instead of the Suite grade.
        val signature = spec.evening != null
        val nightArt = if (signature) LocalLowerNightArt.current else null
        val nightArtState = rememberUpdatedState(nightArt)
        val duskArt = if (signature) LocalLowerDusk.current.first else null
        val duskArtState = rememberUpdatedState(duskArt)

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
                // v1.0.8 Suite: the panel's art is graded like a gallery after hours (less colour, deeper darks, the
                // brass highlights kept and warmed), and only the spotlight's spread from the playing record lights
                // the walls.
                .graphicsLayer {
                    val d = if (signature) 0f else motion.dim
                    renderEffect = if (d > 0.01f) suiteGrade(d) else null
                    compositingStrategy = if (blendPx > 0.5f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .drawWithCache {
                    val backdrop = LowerBackdropPaint(geo, pal, density, soft = blendPx > 0.5f)
                    // An eased ramp (smoothstep), so the join has no visible start or end line.
                    val fadeIn = softJoinMask(blendPx)
                    val sc = Offset(w / 2f, if (geo.showRow) geo.rowTop + geo.sleeveY + geo.sleeve * 0.5f else geo.titleTop + 40f)
                    val spotR = max(geo.sleeve * 2.4f, w * 0.3f)
                    val falloff = Brush.radialGradient(
                        0f to Color.Black.copy(alpha = 0f),
                        0.35f to Color.Black.copy(alpha = 0.08f),
                        1f to Color.Black.copy(alpha = 0.55f),
                        center = sc,
                        radius = spotR,
                    )
                    onDrawBehind {
                        with(backdrop) { drawBackdrop(art) }
                        if (signature) {
                            // 2.0.3: the panel follows the room: the clock's night as well as the lamp's evening.
                            // v2.2.0: with its own dusk art the panel follows the room's plate exactly (same dusk and night ramps).
                            val du = duskArtState.value?.takeIf { it.isAlive() }
                            val na = if (du != null) max(Evening.nightAlpha(motion.night), DayLight.nightMix) else max(Evening.panelAlpha(motion.night), DayLight.nightMix)
                            if (du != null && na < 0.998f) {
                                val da = max(Evening.duskAlpha(motion.night), DayLight.duskMix)
                                if (da > 0.002f) {
                                    drawIntoCanvas { c -> c.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = da }) }
                                    drawLowerArt(du, geo.fit)
                                    drawIntoCanvas { c -> c.restore() }
                                }
                            }
                            val ni = nightArtState.value
                            if (ni != null && na > 0.002f) {
                                if (na >= 0.998f) {
                                    drawLowerArt(ni, geo.fit)
                                } else {
                                    drawIntoCanvas { c -> c.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = na }) }
                                    drawLowerArt(ni, geo.fit)
                                    drawIntoCanvas { c -> c.restore() }
                                }
                            }
                        } else {
                            val d = motion.dim
                            if (d > 0.002f) {
                                drawRect(falloff, alpha = d)
                            }
                        }
                        if (blendPx > 0.5f) drawRect(fadeIn, Offset.Zero, Size(size.width, blendPx), blendMode = BlendMode.DstIn)
                    }
                },
        )

        val tDp = with(dens) { geo.transportSize.toDp() }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }) {
            if (geo.showRow) {
                SleeveRow(
                    state, geo,
                    modifier = Modifier
                        .offset { IntOffset(0, geo.rowTop.roundToInt()) }
                        .fillMaxWidth()
                        .height(with(dens) { geo.rowH.toDp() }),
                ) { ui.openCrate() }
            }

            if (ctx != null) {
                // v2.2.0 polish: an end margin too, so a long tag never runs into the screen edge
                PlayingFromTag(ctx.name, Modifier.offset { IntOffset(0, geo.tagTop.roundToInt()) }.padding(start = 22.dp, end = 22.dp)) { state.clearContext() }
            }

            NowPlayingStrip(
                state, status, lyricLine,
                Modifier
                    .offset { IntOffset(0, geo.titleTop.roundToInt()) }
                    .fillMaxWidth()
                    // 2.14.0: a side cutout / rounded corner never eats the title's first letters on the rotated inner screen.
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .padding(start = 18.dp, end = if (geo.inlineTransport) 18.dp + tDp * 3.7f else 18.dp),
                titleSize = 22.sp,
                artistSize = 17.sp,
                showHairline = false,
                backing = false,
                scrubbable = false,
                contentPadding = 6.dp,
            ) { ui.outputOpen = true }
        }
        // v0.7 (B): Room follows the clock, a very light version on the panel.
        // v2.4.0: with the soft join, the panel's own overlays fade in with it (the room has its own over the join).
        DayLightLayer(motion, synth = false, reduceMotion = motion.reduceMotion, light = true, fadeTop = blendPx)
        // v1.0.8 Suite: the neighbouring sleeves catch only a little of the spotlight; a warm glow spills round
        // the playing one. The title stays fully bright (drawn above this); the lyrics' dim is unchanged.
        Spacer(
            // (Its draws are SrcOver and Screen, safe on their own layer; the DayLight grade above is not, so it ramps itself.)
            Modifier.fillMaxSize().softJoin(blendPx).drawWithCache {
                val sc = Offset(w / 2f, if (geo.showRow) geo.rowTop + geo.sleeveY + geo.sleeve * 0.5f else geo.titleTop + 40f)
                val s = max(geo.sleeve, 1f)
                val neighbours = Brush.radialGradient(
                    0f to Color.Black.copy(alpha = 0f),
                    0.45f to Color.Black.copy(alpha = 0f),
                    1f to Color.Black.copy(alpha = 0.62f),
                    center = sc,
                    radius = s * 2.2f,
                )
                val rowTop = if (geo.showRow) geo.rowTop else 0f
                val rowH = if (geo.showRow) geo.rowH else 0f
                onDrawBehind {
                    val d = motion.dim
                    if (d > 0.002f && rowH > 0f) {
                        if (!signature) drawRect(neighbours, Offset(0f, rowTop), Size(w, rowH), alpha = d)
                        val warm = motion.warmth
                        drawCircle(
                            Brush.radialGradient(listOf(warm.copy(alpha = 0.16f), warm.copy(alpha = 0.05f), Color.Transparent), sc, s * 1.6f),
                            s * 1.6f, sc, alpha = d, blendMode = BlendMode.Screen,
                        )
                    }
                    val ly = 0.75f * lyricsDim().coerceIn(0f, 1f)
                    if (ly > 0.002f) drawRect(Color.Black.copy(alpha = ly))
                }
            },
        )
        Box(
            Modifier
                .offset { IntOffset(0, geo.transportTop.roundToInt()) }
                .fillMaxWidth()
                .height(tDp)
                .graphicsLayer {
                    // v1.0.8: in Suite the buttons glow softly (the title stays fully bright).
                    val suite = if (signature) 0f else max(motion.panelDim, 0.42f * motion.dim)
                    val d = max(0.5f * lyricsDim().coerceIn(0f, 1f), suite)
                    alpha = (1f - d - motion.eggAlpha * 0.9f).coerceIn(0f, 1f)
                }
                .padding(end = if (geo.inlineTransport) 14.dp else 0.dp),
            contentAlignment = if (geo.inlineTransport) Alignment.CenterEnd else Alignment.Center,
        ) {
            TransportRow(spec.buttons, state.now.showPause, big = true, onPrev = { state.previous() }, onPlayPause = { state.togglePlay() }, onNext = { state.next() }, mainSize = tDp, night = { state.motion.night })
        }
    }
}

/**
 * A still preview of one lower style with the current skin, for onboarding: the same layout as the live
 * panel (scaled as if the panel were 230 dp tall) with colour-swatch sleeves.
 */
@Composable
fun LowerStylePreview(spec: SkinSpec, style: String, art: ImageBitmap?, modifier: Modifier = Modifier, cover: Boolean = false) {
    val pal = spec.palette
    Spacer(
        modifier
            .clipToBounds()
            .drawWithCache {
                val pw = size.width.coerceAtLeast(1f)
                val ph = size.height.coerceAtLeast(1f)
                val unit = ph / 230f
                val geo = lowerGeo(
                    spec, style, pw, ph,
                    art?.width?.toFloat() ?: LOWER_ART_W, art?.height?.toFloat() ?: LOWER_ART_H,
                    unit, 1f, false, 0f, cover,
                )
                val backdrop = LowerBackdropPaint(geo, pal, unit)
                val row = PreviewRow(geo, pal, unit)
                onDrawBehind {
                    with(backdrop) { drawBackdrop(art) }
                    with(row) { drawPreview() }
                }
            },
    )
}

/** The preview's sleeves, picture lights, slots, arc and buttons; everything is built once per size. */
private class PreviewRow(private val geo: LowerGeo, private val pal: Palette, unit: Float) {
    private val colors = listOf(pal.accent.shade(0.8f), Color(0xFF6B1E2E), pal.background.shade(3f), Color(0xFF8C5A1F), Color(0xFF1F4E5F))
    private val s = geo.sleeve
    private val cx = geo.w / 2f
    private val pitch = geo.pitch
    private val sheen = Color.White.copy(alpha = 0.10f)
    private val shadow = Color.Black
    private val contact = Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent), Offset.Zero, max(1f, s * 0.62f))
    private val pool = Brush.radialGradient(listOf(pal.glow.copy(alpha = 0.26f), pal.glow.copy(alpha = 0.08f), Color.Transparent), Offset.Zero, max(1f, s * 0.8f))
    private val band = Brush.horizontalGradient(
        0f to Color.Transparent, 0.3f to Color.Black.copy(alpha = 0.5f), 0.7f to Color.Black.copy(alpha = 0.6f),
        0.85f to Color.White.copy(alpha = 0.10f), 1f to Color.Transparent,
        startX = 0f, endX = max(geo.spacing * 0.55f, 3f * unit),
    )
    private val bandW = max(geo.spacing * 0.55f, 3f * unit)
    private val carouselPaths: List<Path> = if (geo.style == "carousel") List(5) { carouselQuad(it - 2) } else emptyList()
    private val coins: List<Brush> = List(3) { i ->
        val r = coinR(i)
        val c = coinC(i)
        Brush.radialGradient(listOf(pal.accentBright, pal.accent, pal.accent.shade(0.5f)), c - Offset(r * 0.3f, r * 0.4f), r * 1.6f)
    }
    private val titleY = geo.titleTop + 22f * unit
    private val titleC = pal.text.copy(alpha = 0.55f)
    private val artistC = pal.accent.copy(alpha = 0.55f)

    private fun coinR(i: Int): Float {
        val r = geo.transportSize / 2f * 0.78f
        return if (i == 1) geo.transportSize / 2f else r
    }

    private fun coinC(i: Int): Offset {
        val main = geo.transportSize
        val step = main * 0.5f + main * 0.39f + main * 0.35f
        val x = if (geo.inlineTransport) geo.w - 14f - main * 1.9f + (i - 1) * step else geo.w / 2f + (i - 1) * step
        return Offset(x, geo.transportTop + main / 2f)
    }

    /** One carousel sleeve as a quad: smaller and turned away the further it is from the centre. */
    private fun carouselQuad(i: Int): Path {
        val o = i.toFloat()
        val a = min(abs(o), 2.2f)
        val sc = 1f - 0.12f * a
        val x = cx + o * pitch
        var base = geo.arcY(x)
        val topY = base - s * sc
        if (topY < geo.minTop) base += geo.minTop - topY
        val hw = s * sc / 2f * (1f - 0.1f * a)
        val near = 1f + 0.05f * a
        val far = 1f - 0.05f * a
        val hIn = s * sc * if (o > 0f) near else far
        val hOut = s * sc * if (o > 0f) far else near
        val left = x - hw
        val right = x + hw
        val p = Path()
        p.moveTo(left, base - hIn)
        p.lineTo(right, base - hOut)
        p.lineTo(right, base)
        p.lineTo(left, base)
        p.close()
        return p
    }

    fun DrawScope.drawPreview() {
        when (geo.style) {
            "gallery" -> drawGallery()
            "drawer" -> drawDrawer()
            "carousel" -> drawCarousel()
            else -> drawStanding()
        }
        for (i in 0 until 3) {
            val r = coinR(i)
            val c = coinC(i)
            drawCircle(shadow.copy(alpha = 0.5f), r, c + Offset(0f, r * 0.15f))
            drawCircle(coins[i], r, c)
        }
        drawLine(titleC, Offset(geo.w * 0.08f, titleY), Offset(geo.w * 0.30f, titleY), 2f)
        drawLine(artistC, Offset(geo.w * 0.32f, titleY), Offset(geo.w * 0.44f, titleY), 2f)
    }

    private fun DrawScope.drawGallery() {
        val rail = geo.lineY
        for (i in -2..2) {
            val big = if (i == 0) 1.12f else 1f
            val x = cx + i * pitch
            val wire = (geo.sleeveY + geo.rowTop - rail) * big
            val ss = s * big
            val top = rail + wire
            val col = colors[(i + 2) % colors.size]
            translate(x, top + ss * 0.08f) {
                withTransform({ scale(1f, 0.6f, Offset.Zero) }) { drawCircle(pool, s * 0.8f, Offset.Zero, alpha = if (i == 0) 1f else 0.6f) }
            }
            drawRect(shadow, Offset(x - ss / 2f + ss * 0.03f, top + ss * 0.05f), Size(ss, ss), alpha = if (i == 0) 0.35f else 0.18f)
            drawLine(pal.accent, Offset(x - s * 0.36f, rail), Offset(x - ss / 2f, top), 1f)
            drawLine(pal.accent, Offset(x + s * 0.36f, rail), Offset(x + ss / 2f, top), 1f)
            drawRect(col, Offset(x - ss / 2f, top), Size(ss, ss))
            drawRect(sheen, Offset(x - ss / 2f, top), Size(ss, ss * 0.45f))
            drawRect(pal.accentBright, Offset(x - s * 0.09f, rail + s * 0.02f), Size(s * 0.18f, s * 0.04f))
        }
    }

    private fun DrawScope.drawDrawer() {
        val ft = geo.floorTop
        val fb = geo.floorBottom
        var gx = cx - s / 2f - geo.spacing / 2f - 3 * pitch
        while (gx < geo.w + pitch) {
            translate(gx - bandW / 2f, ft) { drawRect(band, size = Size(bandW, fb - ft)) }
            gx += pitch
        }
        val sb = geo.lineY
        for (i in -2..2) {
            val big = if (i == 0) 1.1f else 1f
            val ss = s * big
            val x = cx + i * pitch
            val bottom = sb - if (i == 0) s * 0.035f else 0f
            val col = colors[(i + 2) % colors.size]
            drawRect(shadow, Offset(x - ss / 2f, sb - 1f), Size(ss, s * 0.06f), alpha = if (i == 0) 0.55f else 0.4f)
            if (i == 0) {
                val r = ss * 0.47f
                val rc = Offset(x + ss * 0.25f, bottom - ss / 2f)
                drawCircle(Color(0xFF0B0B0D), r, rc)
                drawCircle(col.shade(0.6f), r * 0.34f, rc)
            }
            drawRect(col, Offset(x - ss / 2f, bottom - ss), Size(ss, ss))
            drawRect(sheen, Offset(x - ss / 2f, bottom - ss), Size(ss, ss * 0.45f))
        }
    }

    private fun DrawScope.drawCarousel() {
        for (k in carouselPaths.indices) {
            val i = k - 2
            val col = colors[(i + 2) % colors.size]
            val p = carouselPaths[k]
            val dim = 1f - 0.18f * min(abs(i.toFloat()), 1.5f)
            drawPath(p, col.shade(dim))
            // A faint mirror image below the base.
            withTransform({
                val x = cx + i * pitch
                val b = geo.arcY(x)
                scale(1f, -0.3f, Offset(x, b))
            }) { drawPath(p, col.shade(dim), alpha = 0.22f) }
        }
    }

    private fun DrawScope.drawStanding() {
        val base = geo.lineY
        for (i in -2..2) {
            val d = abs(i).toFloat().coerceAtMost(1f)
            val ss = s * (1f - 0.3f * d)
            val x = cx + i * pitch
            val col = colors[(i + 2) % colors.size]
            translate(x, base) {
                withTransform({ scale(1f, 0.12f, Offset.Zero) }) { drawCircle(contact, s * 0.62f, Offset.Zero) }
            }
            if (i == 0) {
                val r = ss * 0.47f
                val rc = Offset(x + ss * 0.34f, base - ss / 2f)
                drawCircle(Color(0xFF0B0B0D), r, rc)
                drawCircle(col.shade(0.6f), r * 0.34f, rc)
            }
            drawRect(col, Offset(x - ss / 2f, base - ss), Size(ss, ss))
            drawRect(sheen, Offset(x - ss / 2f, base - ss), Size(ss, ss * 0.45f))
            if (geo.style == "glass") drawRect(col, Offset(x - ss / 2f, base), Size(ss, ss * 0.22f), alpha = 0.18f)
        }
    }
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
            // v2.2.0 polish: weight(fill = false) so a long name ellipsizes instead of pushing the × off a narrow screen
            modifier = Modifier.weight(1f, fill = false).widthIn(max = 420.dp),
        )
        androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 8.dp))
        androidx.compose.material3.Text("×", color = pal.sheetAccent.copy(alpha = 0.9f), fontSize = 13.sp, fontFamily = skin.display)
    }
}

/**
 * v1.0.8: Suite's grade for the panel art at strength [d] 0..1: saturation down to 45%, contrast up 60% about a low
 * mid-grey (darks sink, highlights hold), a warm cast on the brass.
 */
private fun suiteGrade(d: Float): androidx.compose.ui.graphics.RenderEffect {
    val m = android.graphics.ColorMatrix()
    m.setSaturation(1f - 0.55f * d)
    val c = 1f + 0.6f * d
    val t = (1f - c) * 0.42f * 255f
    m.postConcat(android.graphics.ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    m.postConcat(android.graphics.ColorMatrix(floatArrayOf(1f + 0.06f * d, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f - 0.14f * d, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
    return android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(m)).asComposeRenderEffect()
}

/** v2.4.0: the soft join's eased ramp (smoothstep) over the top [blendPx]: transparent at the seam, opaque below. */
internal fun softJoinMask(blendPx: Float): Brush = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0f),
    0.2f to Color.Black.copy(alpha = 0.104f),
    0.4f to Color.Black.copy(alpha = 0.352f),
    0.6f to Color.Black.copy(alpha = 0.648f),
    0.8f to Color.Black.copy(alpha = 0.896f),
    1f to Color.Black,
    startY = 0f,
    endY = max(1f, blendPx),
)

/** v2.4.0: fades whatever this layer draws in over the top [blendPx] (nothing changes when it is 0). */
internal fun Modifier.softJoin(blendPx: Float): Modifier =
    if (blendPx <= 0.5f) {
        this
    } else {
        this
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(softJoinMask(blendPx), Offset.Zero, Size(size.width, blendPx), blendMode = BlendMode.DstIn)
            }
    }
