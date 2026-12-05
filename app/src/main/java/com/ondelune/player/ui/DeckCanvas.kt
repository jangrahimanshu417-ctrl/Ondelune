package com.ondelune.player.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

const val INSCRIPTION = "pressed by hand  ·  Himanshu Jangra  ·  aka Ansh"
const val INSCRIPTION_DELAY = 1.2f
const val INSCRIPTION_CHAR_SECONDS = 0.085f

/** Callbacks for touches on the deck and its record. */
class DeckActions(
    val onTapRecord: () -> Unit,
    val onLongPressRecord: () -> Unit,
    val onScrubStart: () -> Unit,
    val onScrub: (Float) -> Unit,
    val onScrubEnd: (Boolean) -> Unit,
    val onSwipe: (Int) -> Unit,
    val onPullDown: () -> Unit,
    val onPullUp: () -> Unit,
    val onBackspin: () -> Unit,
    val isPlaying: () -> Boolean,
)

/** Canvas-only resources reused across frames. */
class DeckPaints {
    val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val etch = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val circle = android.graphics.Path()
    val arm = ArmPaths()
}

/**
 * Taps, long-presses, scrubbing by dragging the record, flicks for next/previous,
 * pulls for search and the crate, and the paused backward spin.
 */
fun Modifier.deckGestures(plane: State<(Offset) -> Offset>, actions: State<DeckActions>): Modifier = this
    .pointerInput(Unit) {
        detectTapGestures(
            onTap = { p -> if (plane.value(p).getDistance() <= 1.05f) actions.value.onTapRecord() },
            onLongPress = { p -> if (plane.value(p).getDistance() <= 1.05f) actions.value.onLongPressRecord() },
        )
    }
    .pointerInput(Unit) {
        var start = Offset.Zero
        var last = Offset.Zero
        var t0 = 0L
        var onRecord = false
        var cumulative = 0f
        var eggFired = false
        detectDragGestures(
            onDragStart = { p ->
                start = p
                last = p
                t0 = SystemClock.uptimeMillis()
                onRecord = plane.value(p).getDistance() <= 1.08f
                cumulative = 0f
                eggFired = false
                if (onRecord) actions.value.onScrubStart()
            },
            onDrag = { change, _ ->
                val p = change.position
                if (onRecord && !eggFired) {
                    val q0 = plane.value(last)
                    val q1 = plane.value(p)
                    var d = Math.toDegrees((atan2(q1.y, q1.x) - atan2(q0.y, q0.x)).toDouble()).toFloat()
                    if (d > 180f) d -= 360f
                    if (d < -180f) d += 360f
                    cumulative += d
                    actions.value.onScrub(d)
                    if (!actions.value.isPlaying() && cumulative <= -540f) {
                        eggFired = true
                        actions.value.onBackspin()
                    }
                }
                last = p
                change.consume()
            },
            onDragEnd = {
                val a = actions.value
                val dx = last.x - start.x
                val dy = last.y - start.y
                val dt = SystemClock.uptimeMillis() - t0
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                when {
                    eggFired -> a.onScrubEnd(false)
                    dt < 400 && abs(dx) > w * 0.16f && abs(dx) > 1.8f * abs(dy) -> {
                        if (onRecord) a.onScrubEnd(false)
                        a.onSwipe(if (dx < 0) 1 else -1)
                    }
                    dy > h * 0.10f && dy > 1.8f * abs(dx) && (dt < 650 || !onRecord) -> {
                        if (onRecord) a.onScrubEnd(false)
                        a.onPullDown()
                    }
                    -dy > h * 0.10f && -dy > 1.8f * abs(dx) && (dt < 650 || !onRecord) -> {
                        if (onRecord) a.onScrubEnd(false)
                        a.onPullUp()
                    }
                    onRecord -> a.onScrubEnd(a.isPlaying() || cumulative > 0f)
                }
            },
            onDragCancel = { if (onRecord) actions.value.onScrubEnd(false) },
        )
    }

/** Shared record-swap timeline: slide off toward the sleeves, then the new record slides back. */
private class SwapPose(var offset: Float = 0f, var zoom: Float = 1f, var old: Boolean = false) {
    fun update(t: Float) {
        offset = 0f
        zoom = 1f
        old = false
        if (t >= 1f) return
        when {
            t < 0.30f -> old = true
            t < 0.55f -> {
                val k = (t - 0.30f) / 0.25f
                val e = k * k
                offset = e
                zoom = 1f - 0.35f * e
                old = true
            }
            t < 0.80f -> {
                val k = (t - 0.55f) / 0.25f
                val e = 1f - (1f - k) * (1f - k)
                offset = 1f - e
                zoom = 0.65f + 0.35f * e
            }
        }
    }
}

/** The deck on the unfolded plate: plate, lamp glow, meters, record, arm, inscription and darkness. */
@Composable
fun RoomDeck(
    modifier: Modifier,
    geo: RoomGeo,
    plate: ImageBitmap?,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    motion: DeckMotion,
    skin: SkinUi,
    actions: DeckActions,
    showChromeText: Boolean = true,
) {
    val paints = remember { DeckPaints() }
    val pose = remember { SwapPose() }
    val planeFn: (Offset) -> Offset = { p -> geo.toRecordPlane(p) }
    val plane = rememberUpdatedState(planeFn)
    val acts = rememberUpdatedState(actions)
    Spacer(
        modifier
            .drawWithCache {
                val spec = skin.spec
                val metal = metalFor(spec.arm.style)
                val warm = motion.warmth
                val rec = RecordCache(geo.center, geo.recRx, skin.accent, warm)
                val lamp = geo.lamp
                val glow = lamp?.let {
                    Brush.radialGradient(
                        0f to warm.copy(alpha = 0.9f),
                        0.28f to warm.copy(alpha = 0.42f),
                        1f to Color.Transparent,
                        center = it,
                        radius = geo.lampR * 2.6f,
                    )
                }
                val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                val layerPaint = Paint()
                val recordPool = Brush.radialGradient(0f to Color.Black, 0.55f to Color.Black, 1f to Color.Transparent, center = geo.center, radius = geo.recRx * 1.5f)
                val lampPool = lamp?.let { Brush.radialGradient(0f to Color.Black, 0.45f to Color.Black.copy(alpha = 0.8f), 1f to Color.Transparent, center = it, radius = geo.lampR * 2.4f) }
                val ySquash = (geo.recRy / geo.recRx).coerceIn(0.1f, 1f)
                val lampAngle = if (lamp != null) {
                    Math.toDegrees(atan2(((lamp.y - geo.center.y) / geo.recRy).toDouble(), ((lamp.x - geo.center.x) / geo.recRx).toDouble())).toFloat() - 4f
                } else {
                    200f
                }
                val crateText = geo.fit.dstW * 0.012f
                val label = skin.accent.shade(0.35f)
                val slide = size.height * 0.42f
                onDrawBehind {
                    if (plate != null) drawPlate(plate, geo.fit) else drawProceduralRoom(geo, spec.palette, metal)
                    val dark = max(motion.lights, motion.eggAlpha * 0.92f)
                    val lampI = motion.lampOn * motion.sleepDim * (0.62f + 0.2f * motion.breath()) * (1f - motion.eggAlpha * 0.85f)
                    if (glow != null && lamp != null) drawLampGlow(lamp, geo.lampR * 2.6f, glow, lampI)
                    when (spec.meters) {
                        "vu" -> drawVuPair(geo.meters, motion.vuLeft, motion.vuRight, spec.palette, motion.velocity > 20f)
                        "led" -> drawLedPair(geo.meters, motion.vuLeft, motion.vuRight, spec.palette)
                    }
                    if (showChromeText) {
                        drawEngraved("CRATE", geo.crateTab, crateText.coerceAtLeast(18f), skin.accent.copy(alpha = 0.8f * (1f - dark)), paints.text, skin.canvasBody)
                    }
                    if (spec.strobe) drawStrobe(geo.center, geo.platRx * 0.985f, ySquash, motion.rotation, motion.velocity)
                    pose.update(motion.swapT)
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl,
                        art = if (pose.old) motion.swapOutArt else art,
                        tint = tint,
                        labelColor = label,
                        ySquash = ySquash,
                        sheenAngle = 32f + motion.tiltX * 14f,
                        lampAngle = lampAngle,
                        lampStrength = if (lamp != null) lampI * 0.9f else 0.25f,
                        offset = Offset(0f, pose.offset * slide),
                        zoom = pose.zoom,
                    )
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(geo.center, geo.recRx * 0.36f, ySquash, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    drawRoomArm(geo, motion.armPos, motion.armLift, metal, spec.arm.thickness, spec.arm.shape == "s", paints.arm, motion.tiltX * 2f)
                    drawDarkness(dark, geo.center, geo.recRx, geo.recRy, lamp, geo.lampR, layerPaint, recordPool, lampPool)
                }
            }
            .deckGestures(plane, acts),
    )
}

/** The Moonrise cover record: huge, top-down, cropped by the top edge, with a progress arc on its lower rim. */
@Composable
fun CoverRecord(
    modifier: Modifier,
    geo: CoverGeo,
    vinyl: ImageBitmap?,
    art: ImageBitmap?,
    motion: DeckMotion,
    skin: SkinUi,
    actions: DeckActions,
) {
    val paints = remember { DeckPaints() }
    val pose = remember { SwapPose() }
    val planeFn: (Offset) -> Offset = { p -> geo.toRecordPlane(p) }
    val plane = rememberUpdatedState(planeFn)
    val acts = rememberUpdatedState(actions)
    Spacer(
        modifier
            .drawWithCache {
                val spec = skin.spec
                val metal = metalFor(if (spec.arm.style == "black") "chrome" else spec.arm.style)
                val rec = RecordCache(geo.center, geo.radius, skin.accent, motion.warmth)
                val tint = if (spec.recordTint != Color.Black) ColorFilter.lighting(Color.White, spec.recordTint) else null
                val arcR = geo.radius * 1.018f
                val arcTopLeft = Offset(geo.center.x - arcR, geo.center.y - arcR)
                val arcSize = Size(arcR * 2, arcR * 2)
                val trackStroke = Stroke(width = 1.2f * density)
                val progStroke = Stroke(width = 2f * density, cap = StrokeCap.Round)
                val layerPaint = Paint()
                val pool = Brush.radialGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent, center = geo.center, radius = geo.radius * 1.5f)
                val label = skin.accent.shade(0.35f)
                val slide = size.height * 0.55f
                onDrawBehind {
                    pose.update(motion.swapT)
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl,
                        art = if (pose.old) motion.swapOutArt else art,
                        tint = tint,
                        labelColor = label,
                        ySquash = 1f,
                        sheenAngle = 28f + motion.tiltX * 12f,
                        lampAngle = 160f + motion.tiltY * 8f,
                        lampStrength = 0.45f * motion.lampOn * motion.sleepDim,
                        offset = Offset(0f, pose.offset * slide),
                        zoom = pose.zoom,
                    )
                    drawArc(skin.accent.copy(alpha = 0.16f), geo.visibleStart, geo.visibleSweep, false, arcTopLeft, arcSize, style = trackStroke)
                    drawArc(skin.accentBright, geo.visibleStart, geo.visibleSweep * motion.progress, false, arcTopLeft, arcSize, style = progStroke)
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(geo.center, geo.radius * 0.36f, 1f, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    drawCoverArm(geo, motion.armPos, motion.armLift, metal, spec.arm.thickness, paints.arm)
                    val dark = max(motion.lights, motion.eggAlpha * 0.92f)
                    drawDarkness(dark, geo.center, geo.radius, geo.radius, null, 0f, layerPaint, pool, null)
                }
            }
            .deckGestures(plane, acts),
    )
}
