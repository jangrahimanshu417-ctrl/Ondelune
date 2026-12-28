package com.ondelune.player.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import com.ondelune.player.skin.AmbientFx
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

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
    val arm = ArmPaths()
    val egg = EggEtch()

    /** v2.0.1: the room's water, rippling in the picture itself. */
    val water = WaterCache()

    /** The layer the app-drawn parts are tinted in at night. */
    val night = Paint()

    /** The arm and the sleeve fade out of the egg's close-up through this layer. */
    val fade = Paint()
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
 * The deck on a plate (the unfolded room, or a portrait hero): plate, record box, lamp glow, record, arm and
 * the easter egg's smooth dead-wax ring. [procedural] replaces the unfolded room's drawn fallback when there is
 * no plate (it then draws its own record box); [overRecord] is drawn between the record and the arm (the
 * "table" view's sleeve).
 *
 * The lamp's night: [nightPlate] cross-fades over the day plate with [DeckMotion.dim] (same fit and crop, so
 * nothing moves), and the app-drawn parts (record box, record, sleeve, arm) are tinted toward the night in a
 * layer, about 0.62 brightness with a slight 2700 K bias, keeping the record's own groove sheen. Without a
 * night plate the room is relit in code by [NightLayer] instead, so nothing is tinted twice.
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
    nightPlate: ImageBitmap? = null,
) {
    val paints = remember { DeckPaints() }
    val planeFn: (Offset) -> Offset = { p -> geo.toRecordPlane(p) }
    val plane = rememberUpdatedState(planeFn)
    val acts = rememberUpdatedState(actions)
    val geoState = rememberUpdatedState(geo) // v0.9 B: the needle drop
    val view = LocalView.current
    // v1.0.9 Signature rooms: the dusk between the day plate and the night plate (only with a matching night plate).
    val duskPlate = LocalDuskPlate.current?.takeIf { d ->
        nightPlate != null && d.width == nightPlate.width && d.height == nightPlate.height
    }
    val duskState = rememberUpdatedState(duskPlate)
    Spacer(
        modifier
            .drawWithCache {
                val spec = skin.spec
                val metal = metalFor(spec.arm.style)
                // The day lamp keeps the skin's own light; the chosen light colour tints only the night's pool and candle.
                val warm = skin.glow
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
                val bounds = Rect(Offset.Zero, size)
                val ySquash = (geo.recRy / geo.recRx.coerceAtLeast(1f)).coerceIn(0.1f, 1f) // 2.15.0: no NaN on a 0-size geo
                val lampAngle = if (lamp != null) {
                    Math.toDegrees(atan2(((lamp.y - geo.center.y) / geo.recRy).toDouble(), ((lamp.x - geo.center.x) / geo.recRx).toDouble())).toFloat() - 4f
                } else {
                    200f
                }
                val label = skin.accent.shade(0.35f)
                // v0.7: the evening's warmer lamp, and the tilt's faint parallax (plate about 6 px, the drawn deck about 2 px).
                val eveningGlow = lamp?.let {
                    Brush.radialGradient(
                        0f to DAYLIGHT_AMBER.copy(alpha = 0.7f),
                        0.3f to DAYLIGHT_AMBER.copy(alpha = 0.3f),
                        1f to Color.Transparent,
                        center = it,
                        radius = geo.lampR * 2.6f,
                    )
                }
                // v1.0.5: the record, arm and sleeve move WITH the plate under tilt (the old 6 px vs 2 px parallax slid
                // the record off its platter); a small shared drift keeps the room alive.
                val plateShift = 1.2f * density
                val plateScale = 1f + 2f * plateShift / min(size.width, size.height).coerceAtLeast(1f)
                val mid = Offset(size.width / 2f, size.height / 2f)
                val needlePaints = NeedlePaints(density, skin.canvasDisplay, DAYLIGHT_AMBER) // v0.9 B
                // v2.0.1: the room's water ripples in the picture itself (Room movement setting, reduce-motion).
                val waterFx = geo.spec.ambient
                val hasWater = waterFx.any { it.type == "water" || it.type == "breeze" } // 2.6.0 G2: breeze too
                // 2.15.0: the code-drawn record box and room are built once per size/palette, not every frame.
                val boxCache by lazy(LazyThreadSafetyMode.NONE) { RecordBoxCache(geo.recordBox, spec.palette) }
                val roomCache by lazy(LazyThreadSafetyMode.NONE) { ProceduralRoomCache(geo, spec.palette, metal, size.height) }
                onDrawBehind {
                    val waterOn = hasWater && ambientOn(motion.reduceMotion)
                    val night = nightPlate?.takeIf { it.isAlive() }
                    // The lamp's night, or the clock's evening (Room follows the clock); the lamp always wins.
                    val dusk = if (night != null) duskState.value?.takeIf { it.isAlive() } else null
                    val d = if (dusk != null) max(Evening.nightAlpha(motion.night), DayLight.nightMix) else max(motion.dim, DayLight.nightMix)
                    val duskA = if (dusk != null) max(Evening.duskAlpha(motion.night), DayLight.duskMix) else 0f // v2.0: the clock's dusk too
                    val zoom = motion.eggZoom
                    val eggOn = motion.egg >= 0f
                    val tx = motion.tiltX
                    val ty = motion.tiltY
                    val tilted = tx != 0f || ty != 0f
                    if (tilted && plate != null) {
                        withTransform({
                            translate(tx * plateShift, ty * plateShift)
                            scale(plateScale, plateScale, mid)
                        }) {
                            drawPlate(plate, geo.fit)
                            if (waterOn) paints.water.draw(this, plate, geo.fit, 1f, waterFx, motion.time)
                            if (dusk != null && duskA > 0.002f && d < 0.998f) {
                                overlayPlate(dusk, duskA, waterOn, paints.water, geo.fit, waterFx, motion.time)
                            }
                            if (night != null && d > 0.002f) {
                                overlayPlate(night, d, waterOn, paints.water, geo.fit, waterFx, motion.time)
                            }
                        }
                    } else {
                        when {
                            plate != null -> {
                                drawPlate(plate, geo.fit)
                                if (waterOn) paints.water.draw(this, plate, geo.fit, 1f, waterFx, motion.time)
                                if (dusk != null && duskA > 0.002f && d < 0.998f) {
                                    overlayPlate(dusk, duskA, waterOn, paints.water, geo.fit, waterFx, motion.time)
                                }
                                if (night != null && d > 0.002f) {
                                    overlayPlate(night, d, waterOn, paints.water, geo.fit, waterFx, motion.time)
                                }
                            }
                            procedural != null -> procedural.invoke(this)
                            else -> drawProceduralRoom(geo, spec.palette, metal, roomCache)
                        }
                    }
                    val lampI = motion.lampOn * motion.sleepDim * (0.62f + 0.2f * motion.breath())
                    // The night plate has its own lit lamp; the drawn glow steps back under it.
                    if (glow != null && lamp != null) drawLampGlow(lamp, geo.lampR * 2.6f, glow, lampI * (1f - 0.6f * d))
                    val warmer = DayLight.lampWarm * (1f - motion.dim)
                    if (eveningGlow != null && lamp != null && warmer > 0.01f) drawLampGlow(lamp, geo.lampR * 2.6f, eveningGlow, lampI * warmer * 0.35f)
                    // The plate's own transform carried to the platter's centre: the same shift plus the scale's push.
                    val lx = if (tilted && plate != null) tx * plateShift + (geo.center.x - mid.x) * (plateScale - 1f) else 0f
                    val ly = if (tilted && plate != null) ty * plateShift + (geo.center.y - mid.y) * (plateScale - 1f) else 0f
                    val tinted = night != null && plate != null && d > 0.002f
                    if (tinted) drawIntoCanvas { it.saveLayer(bounds, paints.night) }
                    if ((plate == null && procedural == null) || (plate != null && !geo.hasRecordBox)) drawProceduralRecordBox(geo.recordBox, spec.palette, boxCache)
                    // The egg's camera looks down onto the record: its perspective relaxes as the camera moves in.
                    val sq = ySquash + (1f - ySquash) * zoom
                    if (spec.strobeDots) drawStrobe(geo.center, geo.platRx * 0.985f, sq, motion.rotation, motion.velocity)
                    // The quiet dissolve: the leaving label and the groove sheen cross-fade while the platter turns.
                    val change = motion.change
                    val fade = change.crossfade
                    // Tilt: the groove sheen, the lamp's glint and the rim highlight move like a record held to a lamp.
                    // v0.9 B: a wider swing and a soft glint that glides with the tilt.
                    val sheenAngle = 32f + tx * 26f
                    val tiltLampAngle = lampAngle + ty * 14f
                    val wear = motion.wear
                    val lampStrength = if (lamp != null) lampI * 0.9f else 0.25f
                    drawRecord(
                        cache = rec,
                        rotation = motion.rotation,
                        vinyl = vinyl,
                        art = art,
                        tint = tint,
                        labelColor = label,
                        ySquash = sq,
                        sheenAngle = sheenAngle,
                        lampAngle = tiltLampAngle,
                        lampStrength = lampStrength,
                        offset = Offset(lx, ly),
                        overArt = if (fade > 0f) change.outArt else null,
                        overAlpha = fade,
                        sheenAlpha = change.sheen,
                        rimShift = tx * 14f,
                        wear = wear,
                        wearArt = WearArt.recordFor(wear),
                        glintX = tx,
                        glintY = ty,
                        ring = LabelRings.forRoom(spec.id),
                    )
                    // The egg: the run-out becomes a smooth, glossy dead-wax ring (its etching is [EggEtchLayer]).
                    if (eggOn && !motion.reduceMotion) {
                        paints.egg.prepare(geo.center, geo.recRx, skin.canvasDisplayItalic, skin.canvasBody)
                        drawDeadWax(paints.egg, geo.center, sq, sheenAngle, motion.eggAlpha)
                    }
                    // The arm and the sleeve step out of the egg's close-up.
                    if (zoom < 0.995f) {
                        val fadeOut = zoom > 0.003f
                        if (fadeOut) {
                            paints.fade.alpha = (1f - zoom).coerceIn(0f, 1f)
                            drawIntoCanvas { it.saveLayer(bounds, paints.fade) }
                        }
                        overRecord?.invoke(this)
                        translate(lx, ly) {
                            drawRoomArm(
                                geo, motion.armPos, motion.armLift, metal, spec.arm.thickness, spec.arm.shape == "s", paints.arm,
                                swayX = 0f, specX = -tx * 0.14f, specY = -ty * 0.14f, photo = ArmSprites.forSpec(spec),
                            )
                        }
                        if (fadeOut) drawIntoCanvas { it.restore() }
                    }
                    if (tinted) {
                        drawRect(lerp(Color.White, NIGHT_TINT, d), blendMode = BlendMode.Modulate)
                        drawIntoCanvas { it.restore() }
                        // The record keeps its own shine under the night tint.
                        translate(lx, ly) { drawGrooveSheen(rec, sq, sheenAngle, tiltLampAngle, lampStrength, 0.45f * d) }
                    }
                    // v0.9 B: the needle drop's warm groove arc and brass time plate.
                    if (motion.needleVis > 0.01f) drawNeedleOverlay(geo, motion, needlePaints)
                }
            }
            .deckGestures(plane, acts)
            .needleGestures(geoState, motion, view), // v0.9 B: after the deck's gestures, so the arm is tried first
    )
}

/**
 * The easter egg's etched inscription and raking light, drawn above the night (so the room's dim never dulls
 * them) inside the same camera layer as the record at [center] (radii [recRx], [recRy]; the perspective relaxes
 * as the camera moves in). With Remove animations there is no camera: the etched ring fades in at its full
 * size, centred over the dimmed deck. Draws nothing outside the egg.
 */
@Composable
fun EggEtchLayer(motion: DeckMotion, center: Offset, recRx: Float, recRy: Float, lamp: Offset?) {
    val skin = LocalSkin.current
    val etch = remember { EggEtch() }
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val ySquash = (recRy / recRx.coerceAtLeast(1f)).coerceIn(0.1f, 1f)
                val boxC = Offset(size.width / 2f, size.height / 2f)
                val eggScale = eggScaleFor(size.width, size.height, recRx)
                val lampDir = if (lamp != null) {
                    val dx = lamp.x - center.x
                    val dy = lamp.y - center.y
                    val l = hypot(dx, dy).coerceAtLeast(1f)
                    Offset(dx / l, dy / l)
                } else {
                    Offset(-0.7f, -0.7f)
                }
                onDrawBehind {
                    if (motion.egg < 0f) return@onDrawBehind
                    if (!motion.reduceMotion) {
                        val zoom = motion.eggZoom
                        etch.prepare(center, recRx, skin.canvasDisplayItalic, skin.canvasBody)
                        drawEtching(
                            etch, center, ySquash + (1f - ySquash) * zoom, motion.rotation, motion.egg, motion.eggAlpha,
                            1f + (eggScale - 1f) * zoom, size.width, sweep = true, lampDir = lampDir,
                        )
                    } else {
                        etch.prepare(boxC, recRx * eggScale, skin.canvasDisplayItalic, skin.canvasBody)
                        drawDeadWax(etch, boxC, 1f, 32f, motion.eggAlpha, medallion = true)
                        drawEtching(etch, boxC, 1f, 0f, motion.egg, motion.eggAlpha, 1f, size.width, sweep = false, lampDir = lampDir)
                    }
                }
            },
    )
}

/**
 * 2.15.0: a dusk or night picture laid over the day one, with its water. When it is only partly shown (the lamp's
 * evening in daylight, a fade), the picture and its rippling water are mixed in together as one layer. Before, the
 * water was laid on top of the already-mixed picture at the same strength, so the water areas came out darker than
 * the sea around them (the dark box over Riviera's sea at dusk).
 */
private fun DrawScope.overlayPlate(
    img: ImageBitmap,
    alpha: Float,
    waterOn: Boolean,
    water: WaterCache,
    fit: PlateFit,
    fx: List<AmbientFx>,
    time: Float,
) {
    if (!waterOn || alpha >= 0.998f) {
        drawPlate(img, fit, alpha)
        if (waterOn) water.draw(this, img, fit, alpha, fx, time)
        return
    }
    val bounds = Rect(-size.width, -size.height, size.width * 2f, size.height * 2f)
    drawIntoCanvas { it.saveLayer(bounds, Paint().apply { this.alpha = alpha }) }
    drawPlate(img, fit)
    water.draw(this, img, fit, 1f, fx, time)
    drawIntoCanvas { it.restore() }
}

