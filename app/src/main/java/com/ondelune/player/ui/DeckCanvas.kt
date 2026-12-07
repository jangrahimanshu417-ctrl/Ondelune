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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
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

/**
 * The deck on a plate (the unfolded room, or a portrait hero): plate, record box, lamp glow, record, arm,
 * inscription and the inscription's darkness (lights down is [LampDimLayer], drawn above). [procedural]
 * replaces the unfolded room's drawn fallback when there is no plate (it then draws its own record box);
 * [overRecord] is drawn between the record and the arm (the "table" view's sleeve).
 */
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
    procedural: (DrawScope.() -> Unit)? = null,
    overRecord: (DrawScope.() -> Unit)? = null,
) {
    val paints = remember { DeckPaints() }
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
                val label = skin.accent.shade(0.35f)
                onDrawBehind {
                    when {
                        plate != null -> drawPlate(plate, geo.fit)
                        procedural != null -> procedural.invoke(this)
                        else -> drawProceduralRoom(geo, spec.palette, metal)
                    }
                    if ((plate == null && procedural == null) || (plate != null && !geo.hasRecordBox)) drawProceduralRecordBox(geo.recordBox, spec.palette)
                    val dark = motion.eggAlpha * 0.92f
                    val lampI = motion.lampOn * motion.sleepDim * (0.62f + 0.2f * motion.breath()) * (1f - motion.eggAlpha * 0.85f)
                    if (glow != null && lamp != null) drawLampGlow(lamp, geo.lampR * 2.6f, glow, lampI)
                    if (spec.strobeDots) drawStrobe(geo.center, geo.platRx * 0.985f, ySquash, motion.rotation, motion.velocity)
                    // The quiet dissolve: the leaving label and the groove sheen cross-fade while the platter turns.
                    val change = motion.change
                    val fade = change.crossfade
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl,
                        art = art,
                        tint = tint,
                        labelColor = label,
                        ySquash = ySquash,
                        sheenAngle = 32f + motion.tiltX * 14f,
                        lampAngle = lampAngle,
                        lampStrength = if (lamp != null) lampI * 0.9f else 0.25f,
                        overArt = if (fade > 0f) change.outArt else null,
                        overAlpha = fade,
                        sheenAlpha = change.sheen,
                    )
                    if (motion.egg >= 0f) {
                        val chars = ((motion.egg - INSCRIPTION_DELAY) / INSCRIPTION_CHAR_SECONDS).toInt()
                        drawInscription(geo.center, geo.recRx * 0.36f, ySquash, motion.rotation, INSCRIPTION, chars, motion.eggAlpha, skin.accentBright, paints.etch, paints.circle, skin.canvasDisplayItalic)
                    }
                    overRecord?.invoke(this)
                    drawRoomArm(geo, motion.armPos, motion.armLift, metal, spec.arm.thickness, spec.arm.shape == "s", paints.arm, motion.tiltX * 2f)
                    drawDarkness(dark, geo.center, geo.recRx, geo.recRy, lamp, geo.lampR, layerPaint, recordPool, lampPool)
                }
            }
            .deckGestures(plane, acts),
    )
}
