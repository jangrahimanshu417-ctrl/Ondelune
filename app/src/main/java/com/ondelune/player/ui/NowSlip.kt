package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.library.Track
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/*
 * v0.9 B: the now-playing slip. A small ivory paper note on the table reading "Next · <title>" with the artist
 * below, in the room's handwriting and serif. On a track change the old note slides away and the new one springs
 * in; a tap opens the queue. Hidden when nothing follows, in the lamp's night, while browsing, under the lyrics or
 * the easter egg, and when Look turns "Next-track slip" off. Each view gives it a free spot on its table
 * ([slipSpot]); when none is free it is simply not shown.
 */

/** The slip's size. */
val SLIP_W: Dp = 176.dp
val SLIP_H: Dp = 52.dp

/** The paper and its ink. */
private val PAPER_LIGHT = Color(0xFFF6EEDC)
private val PAPER_DARK = Color(0xFFE4D4B4)
private val INK = Color(0xFF3B2A18)
private val INK_SOFT = Color(0xFF6E5638)

/**
 * The first free spot for a [w] × [h] slip among [candidates] (top-left corners), inside [bounds] and clear of
 * every rectangle in [avoid] and of the circle ([circleC], [circleR]) when given; null when none is free.
 */
fun slipSpot(
    candidates: List<Offset>,
    w: Float,
    h: Float,
    bounds: Rect,
    avoid: List<Rect>,
    circleC: Offset? = null,
    circleR: Float = 0f,
): Offset? {
    for (p in candidates) {
        val r = Rect(p.x, p.y, p.x + w, p.y + h)
        if (r.left < bounds.left || r.top < bounds.top || r.right > bounds.right || r.bottom > bounds.bottom) continue
        if (avoid.any { it.width > 0f && it.height > 0f && it.overlaps(r) }) continue
        if (circleC != null && circleR > 0f) {
            val nx = circleC.x.coerceIn(r.left, r.right)
            val ny = circleC.y.coerceIn(r.top, r.bottom)
            if (hypot(nx - circleC.x, ny - circleC.y) < circleR) continue
        }
        return p
    }
    return null
}

/**
 * A free spot on a deck's table for the slip: the front corners of the table first, then beside the plinth.
 * [bottom] is where the table ends (the seam or the screen's foot, less the seek line), [top] the highest the
 * slip may go (under the wordmark), [extra] more parts to keep clear (the volume control, the pilot light).
 */
fun deckSlipSpot(geo: RoomGeo, boxW: Float, top: Float, bottom: Float, wPx: Float, hPx: Float, margin: Float, extra: List<Rect>): Offset? {
    val pad = margin * 0.6f
    val avoid = ArrayList<Rect>(8)
    // The record and the platter (with the arm's sweep over it).
    avoid += Rect(
        geo.center.x - geo.platRx * 1.08f, geo.center.y - geo.platRy * 1.08f - geo.armH,
        geo.center.x + geo.platRx * 1.08f, geo.center.y + geo.platRy * 1.08f,
    )
    // The arm's pillar and its rest.
    val base = geo.fit.pt(geo.spec.armBase.x, geo.spec.armBase.y)
    val top0 = geo.fit.pt(geo.spec.armTop.x, geo.spec.armTop.y)
    val pr = geo.platRx * 0.3f
    avoid += Rect(base.x - pr, minOf(top0.y, base.y) - pr, base.x + pr, maxOf(top0.y, base.y) + pr)
    avoid += geo.recordBox.inflate(pad)
    geo.lamp?.let { avoid += Rect(it, geo.lampR * 1.2f) }
    for (r in extra) avoid += r.inflate(pad)
    val left = margin
    val right = boxW - margin - wPx
    val low = bottom - hPx
    val besidePlinth = (geo.plinthFrontY + margin).coerceAtMost(low)
    val candidates = listOf(
        Offset(left, low),
        Offset(right, low),
        Offset(left, besidePlinth),
        Offset(right, besidePlinth),
        Offset(left, (low + top) / 2f),
    )
    return slipSpot(candidates, wPx, hPx, Rect(0f, top, boxW, bottom), avoid)
}

/** Where a deck's volume control sits on screen (for keeping it clear); null without one. */
fun volumeArea(geo: RoomGeo, v: com.ondelune.player.skin.VolumeSpec?): Rect? {
    if (v == null) return null
    val ext = maxOf(v.r, v.len, v.spriteW) * geo.fit.dstW
    return when (v.type) {
        "fader" -> {
            val a = geo.fit.pt(v.x1, v.y1)
            val b = geo.fit.pt(v.x2, v.y2)
            Rect(minOf(a.x, b.x) - ext, minOf(a.y, b.y) - ext, maxOf(a.x, b.x) + ext, maxOf(a.y, b.y) + ext)
        }
        else -> Rect(geo.fit.pt(v.cx, v.cy), ext * 1.3f)
    }
}

/** The track after the current one, in play order (shuffle included); null at the end of the queue. */
private fun nextTrack(state: AppState): Track? {
    val now = state.now
    val order = now.playOrder
    val ids = now.queueIds
    if (ids.isEmpty()) return null
    val p = order.indexOf(now.index)
    val nextIndex = if (p >= 0) order.getOrNull(p + 1) else (now.index + 1).takeIf { it < ids.size }
    if (nextIndex == null || nextIndex !in ids.indices) return null
    return state.track(ids[nextIndex])
}

/**
 * The slip itself at [spot] (its top-left in the parent's pixels; null hides it). [dimmed] reads the lyrics'
 * reveal (0..1) in the draw phase.
 */
@Composable
fun NowSlipLayer(state: AppState, spot: Offset?, dimmed: () -> Float = { 0f }) {
    val ui = state.ui
    val motion = state.motion
    val skin = LocalSkin.current
    val view = LocalView.current
    val dens = LocalDensity.current
    val reduce = rememberReduceMotion()
    val context = LocalContext.current
    // The optional paper (the room's or the bundled assets/recap/paper_slip.png); drawn in code without it.
    val paperArt by produceState<ImageBitmap?>(null, skin.spec.id) { value = loadRecapArt(context, skin.spec.id, "paper_slip.png", 512) }
    val prefsVersion by Prefs.version.collectAsState()
    val enabled = remember(prefsVersion) { Prefs.nowSlip }
    val next by remember(state) { derivedStateOf { nextTrack(state) } }
    val show = enabled && spot != null && next != null && !ui.lightsDown && !ui.crateOpen && !ui.eggOpen && !ui.lookOpen
    val vis by animateFloatAsState(if (show) 1f else 0f, if (reduce) tween<Float>(0) else tween<Float>(if (show) 420 else 260), label = "slip")
    var shown by remember { mutableStateOf(next) }
    // The last free spot, kept while the slip fades out after its spot went away.
    val lastSpot = remember { arrayOfNulls<Offset>(1) }
    if (spot != null) lastSpot[0] = spot
    val slide = remember { Animatable(0f) }
    val target = next
    LaunchedEffect(target?.id) {
        if (shown?.id == target?.id) return@LaunchedEffect
        if (shown != null && target != null && !reduce) {
            slide.animateTo(-1f, tween(240, easing = FastOutLinearInEasing))
            shown = target
            slide.snapTo(1f)
            slide.animateTo(0f, spring(dampingRatio = 0.74f, stiffness = 240f))
        } else {
            if (target != null) shown = target
            slide.snapTo(0f)
        }
    }
    val t = shown ?: return
    val at = lastSpot[0] ?: return
    if (vis <= 0.001f && !show) return
    val wPx = with(dens) { SLIP_W.toPx() }
    // v2.2.0 polish: the paper is a fixed 52 dp; at font scale 1.3 the artist line was cut off, so its text grows at most 10%.
    val fk = (1.1f / dens.fontScale).coerceAtMost(1f)
    Box(
        Modifier
            .offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }
            .size(SLIP_W, SLIP_H)
            .graphicsLayer {
                val s = slide.value
                translationX = s * wPx * 0.7f
                translationY = (1f - vis) * 10.dp.toPx()
                rotationZ = -2.2f + 3f * s
                alpha = (vis * (1f - 0.85f * abs(s)) * (1f - 0.8f * dimmed().coerceIn(0f, 1f)) * (1f - motion.panelDim)).coerceIn(0f, 1f)
            }
            .semantics { contentDescription = "Next: ${t.title} by ${t.artist}. Opens the queue." }
            .tap {
                if (show) {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    ui.queueOpen = true
                }
            }
            .drawWithCache {
                val paper = Brush.linearGradient(listOf(PAPER_LIGHT, PAPER_DARK), Offset.Zero, Offset(size.width, size.height))
                val corner = CornerRadius(2.dp.toPx())
                val shadowOff = Offset(2.dp.toPx(), 3.dp.toPx())
                val fold = Brush.linearGradient(
                    listOf(Color.Transparent, Color(0x22000000)),
                    Offset(size.width * 0.82f, 0f), Offset(size.width, size.height * 0.4f),
                )
                val pinC = Offset(14.dp.toPx(), 6.dp.toPx())
                val pinR = 3.dp.toPx()
                val pin = Brush.radialGradient(listOf(Color(0xFFF3D99A), Color(0xFFB08440), Color(0xFF5A3C14)), pinC - Offset(pinR * 0.3f, pinR * 0.3f), pinR * 1.4f)
                val rule = 0.7.dp.toPx()
                val art = paperArt?.takeIf { it.isAlive() }
                val dst = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
                onDrawBehind {
                    for (i in 1..3) {
                        drawRoundRect(Color.Black.copy(alpha = 0.10f), shadowOff * (i / 2f), Size(size.width, size.height), corner)
                    }
                    if (art != null) {
                        drawImage(
                            art,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(art.width, art.height),
                            dstOffset = IntOffset.Zero,
                            dstSize = dst,
                            filterQuality = FilterQuality.Medium,
                        )
                    } else {
                        drawRoundRect(paper, Offset.Zero, size, corner)
                        drawRect(fold, Offset.Zero, size)
                    }
                    // A faint ruled line under "Next".
                    drawLine(Color(0x2A6E5638), Offset(10.dp.toPx(), size.height * 0.56f), Offset(size.width - 10.dp.toPx(), size.height * 0.56f), rule)
                    drawCircle(pin, pinR, pinC)
                }
            }
            .padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 5.dp),
    ) {
        Column {
            Text(
                "Next · " + t.title,
                color = INK,
                fontFamily = skin.hand,
                fontSize = (16f * fk).sp,
                lineHeight = (18f * fk).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                t.artist,
                color = INK_SOFT,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = (12f * fk).sp,
                lineHeight = (14f * fk).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The pixel size of the slip, for the views' spot finding. */
@Composable
fun rememberSlipSizePx(): Size {
    val dens = LocalDensity.current
    return remember(dens) { with(dens) { Size(SLIP_W.toPx(), SLIP_H.toPx()) } }
}

/** A square of half-side [half] around [c] (for the pilot light and similar small parts). */
fun rectAround(c: Offset, half: Float): Rect = Rect(c.x - half, c.y - half, c.x + half, c.y + half)
