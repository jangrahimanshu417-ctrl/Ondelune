package com.ondelune.player.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ondelune.player.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * 2.0.2: timings below are now 1.0-2.6 s lowering, 3.1-5.5 s "Welcome to Ondelune", 5.0-6.6 s reveal.
 * 2.0 — The Opening: four seconds, once after the 2.0 install (and on request from Settings > Once more).
 *  0.0-1.1 s  an extreme close-up of the spindle in the dark; a slow push-in while warm light finds it.
 *  1.1-2.0 s  the record falls onto it on its own (no hands), the room's label ring around the album art.
 *  2.0-2.4 s  it lands: a soft thud and crackle, a sweep of light through the grooves, the smallest settle.
 *  2.4-4.0 s  the camera pulls back and the room is revealed behind it.
 * Everything is prepared before the first frame (the spindle plate, the vinyl, the ring), then driven by one
 * linear clock read every frame, so it runs at the display's own rate. Runs in battery saver too. Tap skips.
 */

/** The spindle plate (assets/opening_spindle.webp, 1024 x 1536): where the spindle stands, in its pixels. */
private const val PLATE_W = 1024f
private const val PLATE_H = 1536f
private const val SPINDLE_X = 512f
private const val SPINDLE_L = 440f
private const val SPINDLE_R = 584f
private const val SPINDLE_TOP = 592f
private const val SPINDLE_BASE = 1016f
/** The camera's eye level on the plate (the mat's far edge): a record above it is seen from below. */
private const val HORIZON = 840f

/** The spindle cut out of the plate (assets/opening_spindle_cut.webp), and where its top-left sits on the plate. */
private const val CUT_X0 = 420f
private const val CUT_Y0 = 570f

/** The record seen from mat level: its top face squashed to this fraction (the label then fills the frame). */
private const val MACRO_SQUASH = 0.16f

// 2.0.2: the record is lowered (eased, no sudden fall), a "Welcome to Ondelune" beat, then the room.
// v2.5.0: a cinematic ending instead of the dissolve: the scene and the title sink into full black (BLACK_IN..BLACK_FULL),
// a held beat of darkness, then the room comes up slowly out of it (UP_START..UP_END), the lamp's corner a beat first.
private const val OPENING_MS = 8600
private const val BLACK_IN = 4.9f
private const val BLACK_FULL = 5.8f
private const val UP_START = 6.4f
private const val UP_END = 8.6f
private const val LAND = 2.6f // the record reaches the mat
private const val REVEAL = 5.0f // the camera starts to pull back to the room

@Composable
fun OpeningOverlay(state: AppState, blocked: Boolean, art: ImageBitmap?) {
    val ui = state.ui
    // Not keyed on Prefs.version: marking it seen must not cut it short. A replay request starts it again.
    var active by remember { mutableStateOf(runCatching { !Prefs.opening20Seen }.getOrDefault(false)) }
    val request = ui.openingRequest
    var lastRequest by remember { mutableStateOf(request) }
    if (request != lastRequest) {
        lastRequest = request
        active = true
    }
    // 2.6.0 B4c: others (the first-run restore offer) wait until the Opening has gone.
    LaunchedEffect(active) { ui.openingShowing = active }
    if (!active || blocked) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clock = remember(request) { Animatable(0f) }
    val out = remember(request) { Animatable(1f) }
    var closing by remember(request) { mutableStateOf(false) }
    fun close(ms: Int) {
        if (closing) return
        closing = true
        scope.launch {
            out.animateTo(0f, tween(ms))
            active = false
        }
    }
    BackHandler { close(350) }
    // Everything is decoded before the first frame, so nothing is loaded while it moves.
    val plates by produceState<OpeningPlates?>(null, state.skinIdForOpening()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val spindle = context.assets.open("opening_spindle.webp").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
                val vinyl = runCatching {
                    context.assets.open("common/vinyl_topdown.png").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
                }.getOrNull()
                val cut = runCatching {
                    context.assets.open("opening_spindle_cut.webp").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
                }.getOrNull()
                if (spindle == null) null else OpeningPlates(spindle, cut, vinyl, LabelRings.forRoom(state.skinIdForOpening()))
            }.getOrNull()
        }
    }
    val p = plates
    LaunchedEffect(request) {
        // Marked at the start, so a failure can never bring it back on every launch.
        runCatching {
            Prefs.opening20Seen = true
            Prefs.ceremony095Seen = true // the 0.9.5 First Pressing is retired by the Opening
        }
    }
    LaunchedEffect(request, p != null) {
        if (p == null) {
            // The plate could not be read: give up quietly after a moment rather than hold a black screen.
            kotlinx.coroutines.delay(1500)
            if (plates == null) close(300)
            return@LaunchedEffect
        }
        launch {
            kotlinx.coroutines.delay((LAND * 1000f).toLong())
            if (!closing && !state.now.isPlaying) CeremonySound.needleDrop(context.applicationContext)
        }
        clock.animateTo(1f, tween(OPENING_MS, easing = LinearEasing))
        active = false
    }
    val skin = LocalSkin.current
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(request) { detectTapGestures { close(400) } },
    ) {
    Canvas(
        Modifier
            .fillMaxSize()
            // Offscreen, so the soft edge below (a DstIn mask) cuts this layer only, never the room under it.
            .graphicsLayer {
                // v2.5.0: the macro world stays whole until the black has covered it, then it is gone.
                alpha = out.value * (1f - seg(clock.value * OPENING_MS / 1000f, BLACK_FULL, BLACK_FULL + 0.1f))
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
            },
    ) {
        val w = size.width
        val h = size.height
        val pl = p
        if (pl == null) {
            drawRect(Color(0xFF050407))
            return@Canvas
        }
        val sec = clock.value * OPENING_MS / 1000f
        // Cover-fit the plate; the spindle's screen position.
        val fit = max(w / PLATE_W, h / PLATE_H)
        val ox = (w - PLATE_W * fit) / 2f
        val oy = (h - PLATE_H * fit) / 2f
        fun sx(x: Float) = ox + x * fit
        fun sy(y: Float) = oy + y * fit
        val pivot = Offset(sx(SPINDLE_X), sy(SPINDLE_BASE))
        // The camera: a slow push-in at first, then the pull-back toward the room's record.
        val push = 1.10f - 0.10f * smooth(seg(sec, 0f, 3.0f))
        // v2.5.0: no pull-back any more (the room comes up from black instead).
        val pull = 0f
        // Toward where the room's record sits on most views.
        val target = Offset(w * 0.5f, h * 0.42f)
        val k = push * (1f - pull) + 0.45f * pull
        val dx = (target.x - pivot.x) * pull
        val dy = (target.y - pivot.y) * pull
        // The reveal (the whole layer thinning away as the camera leaves) is the layer's alpha, set above.
        val world = 1f
        val fadeIn = smooth(seg(sec, 0f, 0.6f))
        // Behind everything until the reveal: the dark of the room.
        drawRect(Color(0xFF050407), alpha = world)
        withTransform({
            translate(dx, dy)
            scale(k, k, pivot)
        }) {
            // The spindle plate.
            drawImage(
                pl.spindle,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(pl.spindle.width, pl.spindle.height),
                dstOffset = IntOffset(ox.roundToInt(), oy.roundToInt()),
                dstSize = IntSize((PLATE_W * fit).roundToInt(), (PLATE_H * fit).roundToInt()),
                alpha = fadeIn * world,
                filterQuality = FilterQuality.High,
            )
            // Warm light finds the spindle: a soft glow that blooms and settles.
            val bloom = smooth(seg(sec, 0.25f, 1.1f)) * (1f - 0.5f * smooth(seg(sec, 1.4f, 2.2f)))
            if (bloom > 0.01f) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(Color(0x40FFD9A0), Color.Transparent),
                        center = Offset(sx(SPINDLE_X - 30f), sy(SPINDLE_TOP + 60f)),
                        radius = 260f * fit,
                    ),
                    radius = 260f * fit,
                    center = Offset(sx(SPINDLE_X - 30f), sy(SPINDLE_TOP + 60f)),
                    alpha = bloom * world,
                )
            }
            // The record: falls with gravity (1.1-2.0 s), settles (2.0-2.4 s).
            // 2.0.2: lowered onto the spindle, slowing as it nears the mat (ease-out), never a sudden drop.
            val fall = seg(sec, 1.0f, LAND)
            if (fall > 0f) {
                val inv = 1f - fall
                val g = 1f - inv * inv * inv
                val settle = seg(sec, LAND, LAND + 0.45f)
                val bounce = if (settle > 0f && settle < 1f) kotlin.math.sin(settle * Math.PI.toFloat()) * (1f - settle) * 3f * fit else 0f
                val startY = sy(SPINDLE_TOP) - 800f * fit
                val planeY = startY + (pivot.y - startY) * g - bounce
                val labelR = (SPINDLE_R - SPINDLE_L) * fit * 6.9f
                val recR = labelR / 0.34f
                val c = Offset(pivot.x, planeY)
                // One cache at the landing place; the fall is an offset, so nothing is rebuilt while it moves.
                val cache = pl.cache(pivot, recR)
                val drop = Offset(0f, planeY - pivot.y)
                val rot = (sec - 1.0f).coerceAtLeast(0f) * 12f
                // True to a camera at the mat: above eye level the record is seen from below (a dark sliver of its
                // underside), at eye level edge-on, and below it its face opens as it comes down onto the mat.
                val eye = sy(HORIZON)
                val face = planeY >= eye
                val sq = ((kotlin.math.abs(planeY - eye) / labelR) * (MACRO_SQUASH / ((SPINDLE_BASE - HORIZON) * fit / labelR)))
                    .coerceIn(0.012f, MACRO_SQUASH)
                val sweep = seg(sec, LAND, LAND + 0.8f)
                // A whisper of motion blur while it falls: two faint copies above.
                val v = 3f * inv * inv * (pivot.y - startY) * 0.012f
                if (fall < 1f && v > 2f) {
                    for (i in 1..2) {
                        drawRecord(
                            cache, rot, pl.vinyl, if (face) art else null, null, Color(0xFF1A1210), sq, 30f, 200f, 0f,
                            offset = drop + Offset(0f, -v * i), ring = if (face) pl.ring else null, sheenAlpha = 0.3f,
                        )
                    }
                }
                drawRecord(
                    cache = cache,
                    rotation = rot,
                    vinyl = pl.vinyl,
                    art = if (face) art else null,
                    tint = null,
                    labelColor = if (face) Color(0xFF3A2412) else Color(0xFF1A1210),
                    ySquash = sq,
                    sheenAngle = 30f + 300f * smooth(sweep),
                    lampAngle = 200f,
                    lampStrength = 0.35f * (1f - sweep),
                    offset = drop,
                    sheenAlpha = if (face) 1f else 0.25f,
                    ring = if (face) pl.ring else null,
                )
                // The spindle stands through the hole: its part above the record's face (cut out of the plate, with
                // its own soft edge) is drawn again on top.
                val cut = pl.cut
                val top = sy(SPINDLE_TOP) - 4f * fit
                // (While the record is still above eye level the whole spindle stands in front of its sliver.)
                if (cut != null && (planeY > top || !face)) {
                    clipRect(0f, top - 8f * fit, w, if (face) planeY else h) {
                        drawImage(
                            cut,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(cut.width, cut.height),
                            dstOffset = IntOffset(sx(CUT_X0).roundToInt(), sy(CUT_Y0).roundToInt()),
                            dstSize = IntSize((cut.width * fit).roundToInt(), (cut.height * fit).roundToInt()),
                            filterQuality = FilterQuality.High,
                        )
                    }
                }
                // The landing's light: a brief warm flare at the spindle's foot.
                val flare = seg(sec, LAND, LAND + 0.15f) * (1f - seg(sec, LAND + 0.15f, LAND + 0.8f))
                if (flare > 0.01f) {
                    drawCircle(
                        Brush.radialGradient(listOf(Color(0x66FFE2A8), Color.Transparent), center = c, radius = 180f * fit),
                        radius = 180f * fit, center = c, alpha = flare,
                    )
                }
            }
        }
        // As the camera pulls back, the macro world's edges melt away (a soft round mask on this layer only),
        // so the room comes up around it rather than behind a hard-edged picture.
        if (pull > 0f) {
            val cam = Offset(pivot.x + dx, pivot.y + dy)
            // Just inside the layer's own sides, and eased in, so no edge of the picture is ever seen.
            val reach = (0.52f * w * k).coerceAtLeast(1f)
            val edge = 1f - smooth(seg(sec, REVEAL, REVEAL + 0.7f))
            drawRect(
                Brush.radialGradient(
                    0f to Color.Black,
                    0.35f to Color.Black,
                    1f to Color.Black.copy(alpha = edge),
                    center = cam,
                    radius = reach,
                ),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
            // Beyond the mask's reach (the layer's top and bottom) it is clear too.
            val ring = androidx.compose.ui.graphics.Path().apply {
                fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                addRect(Rect(0f, 0f, w, h))
                addOval(Rect(cam, reach))
            }
            drawPath(ring, Color.Black.copy(alpha = 1f - edge), blendMode = androidx.compose.ui.graphics.BlendMode.DstOut)
        }
    }
    // 2.0.2: the welcome beat over the landed record, then the room comes up.
    // v2.2.0 final2: the clock is read in the layers (redraw only); composition reads just when the texts show
    val showTitle by remember(request) { derivedStateOf { openingTitleAlpha(clock.value, out.value) > 0.01f } }
    val showHint by remember(request) { derivedStateOf { openingHintAlpha(clock.value, out.value) > 0.01f } }
    if (showTitle) {
        Column(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 132.dp)
                .graphicsLayer {
                    alpha = openingTitleAlpha(clock.value, out.value)
                    translationY = (1f - smooth(seg(clock.value * OPENING_MS / 1000f, 3.1f, 4.1f))) * 14.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Welcome to",
                color = Color(0xFFE9DCC2).copy(alpha = 0.85f),
                fontFamily = skin.displayItalic,
                fontSize = 20.sp,
                letterSpacing = 1.5.sp,
                textAlign = TextAlign.Center,
            )
            Text(
                "ONDELUNE",
                color = Color(0xFFF1D79A),
                fontFamily = skin.display,
                fontSize = 34.sp,
                letterSpacing = 9.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
    // v2.5.0: the cinematic black: falls over everything (title included), holds, then lifts slowly off the room,
    // lifting a little sooner around the lamp, like house lights coming up. A skip lifts it with the skip fade.
    val lamp = state.lampAnchor
    Canvas(Modifier.fillMaxSize()) {
        val sec = clock.value * OPENING_MS / 1000f
        val down = seg(sec, BLACK_IN, BLACK_FULL)
        val up = seg(sec, UP_START, UP_END)
        // Ease-in into the dark, ease-out out of it (quick at first, settling gently).
        val veil = out.value * (down * down) * ((1f - up) * (1f - up))
        if (veil <= 0.002f) return@Canvas
        val early = smooth(seg(sec, UP_START - 0.2f, UP_START + 1.2f))
        if (lamp != null && early > 0f) {
            val r = max(size.width, size.height) * 0.45f
            drawRect(
                Brush.radialGradient(
                    0f to Color.Black.copy(alpha = veil * (1f - 0.55f * early)),
                    1f to Color.Black.copy(alpha = veil),
                    center = lamp,
                    radius = r,
                ),
            )
        } else {
            drawRect(Color.Black, alpha = veil)
        }
    }
    // A quiet hint that a tap skips it.
    if (showHint) {
        Text(
            "tap to skip",
            color = Color(0xFFE9DCC2),
            fontFamily = skin.displayItalic,
            fontSize = 14.sp,
            letterSpacing = 1.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 56.dp)
                .graphicsLayer { alpha = openingHintAlpha(clock.value, out.value) },
        )
    }
    }
}

/** The opening's pictures, read once; the record cache is kept per size, so frames allocate nothing new. */
private class OpeningPlates(val spindle: ImageBitmap, val cut: ImageBitmap?, val vinyl: ImageBitmap?, val ring: ImageBitmap?) {
    private var cacheR = -1f
    private var cached: RecordCache? = null

    fun cache(c: Offset, r: Float): RecordCache {
        val old = cached
        // Built once for the landing place and size (it only changes if the screen does).
        if (old != null && old.center == c && cacheR == r) return old
        val n = RecordCache(c, r, Color(0xFFD9B26A), Color(0xFFFFD9A0))
        cached = n
        cacheR = r
        return n
    }
}

private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

private fun smooth(x: Float): Float = x * x * (3f - 2f * x)

/** The welcome title's alpha at clock [c] (0..1 of the opening) under the skip fade [o]. */
private fun openingTitleAlpha(c: Float, o: Float): Float {
    val t = c * OPENING_MS / 1000f
    return o * smooth(seg(t, 3.1f, 3.9f)) * (1f - smooth(seg(t, BLACK_IN, BLACK_FULL)))
}

/** The "tap to skip" hint's alpha at clock [c] under the skip fade [o]. */
private fun openingHintAlpha(c: Float, o: Float): Float {
    val t = c * OPENING_MS / 1000f
    return o * 0.55f * smooth(seg(t, 0.8f, 1.4f)) * (1f - smooth(seg(t, 4.4f, 5.0f)))
}

/** The room the opening frames the record with. */
private fun AppState.skinIdForOpening(): String = runCatching { Prefs.skinId }.getOrDefault("midnight")
