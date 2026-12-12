package com.ondelune.player.ui

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.library.ArtCache
import com.ondelune.player.library.rememberAlbumArt
import com.ondelune.player.library.rememberLargeAlbumArt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * v0.9 B: "The Ondelune Year", a recap of your listening in seven quiet scenes, any time of the year. Tap the
 * right side for the next scene, the left side for the one before; Back closes. Near-black velvet, brass and
 * ivory, the room's serif and its handwriting; slow gold dust drifts in a lamp's beam. Remove animations shows
 * every scene at once, still. Real history plays the scenes' songs softly (RecapPlayer); the demo never plays.
 */

/** Whether The Ondelune Year is open (Settings › Library, or Settings › Care). */
object RecapUi {
    var open by mutableStateOf(false)

    /** v1.0.0: the print scene asks for the tilt sensor (its velvet light follows the phone). */
    var wantsTilt by mutableStateOf(false)
}

private val GOLD = Color(0xFFD9B26A)
private val GOLD_BRIGHT = Color(0xFFF0D59A)
private val IVORY = Color(0xFFF2E8D5)
private val IVORY_DIM = Color(0xB3F2E8D5)
private val VELVET_TOP = Color(0xFF17110E)
private val VELVET_BOTTOM = Color(0xFF060407)
private val LABEL_INK = Color(0xFF3A2412)

private const val SCENES = 7
private const val SCENE_HOURS = 4

/** v0.9.5 T6: The Gold Pressing has six scenes (intro, run-out, Side A, when, artist, print). */
private const val PRESS_SCENES = 6

private fun seg(p: Float, a: Float, b: Float): Float = ((p - a) / (b - a)).coerceIn(0f, 1f)

private fun ease(x: Float): Float = FastOutSlowInEasing.transform(x.coerceIn(0f, 1f))

/** The light of the hour most music was played: moonlit blue at night, pale at dawn, warm by day, amber at dusk. */
private fun hourTint(h: Int): Color = when (Math.floorMod(h, 24)) {
    in 0..4 -> Color(0xFF2A3E6E)
    in 5..9 -> Color(0xFF6E6248)
    in 10..16 -> Color(0xFF8A6024)
    in 17..20 -> Color(0xFF9A5418)
    else -> Color(0xFF6A3422)
}

@Composable
fun RecapOverlay(state: AppState) {
    val open = RecapUi.open
    val reduce = rememberReduceMotion()
    val fade = remember { Animatable(0f) }
    val opened = remember { booleanArrayOf(false) }
    LaunchedEffect(open) {
        if (open) {
            opened[0] = true
        } else if (opened[0]) {
            // Fades out the Year's song and gives the listener's own queue back, paused.
            RecapPlayer.close(state)
        }
        if (reduce) fade.snapTo(if (open) 1f else 0f) else fade.animateTo(if (open) 1f else 0f, tween(if (open) 480 else 360))
    }
    // v0.9.1: if the activity goes away while the Year is open, its song stops and the queue comes back.
    DisposableEffect(Unit) { onDispose { if (RecapUi.open) { RecapUi.open = false; RecapPlayer.abandon(state) } } }
    val shown by remember { derivedStateOf { fade.value > 0.001f } }
    if (!open && !shown) return
    BackHandler(enabled = open) { RecapUi.open = false }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .semantics { contentDescription = "The Ondelune Year" },
    ) {
        RecapContent(state, reduce)
    }
}

@Composable
private fun RecapContent(state: AppState, reduce: Boolean) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val view = LocalView.current
    val lib = state.library
    var period by remember { mutableStateOf(RecapPeriod.YEAR) }
    var demo by remember { mutableStateOf(false) }
    var scene by remember { mutableIntStateOf(0) }
    val name = remember { Prefs.listenerName }
    val data by produceState<RecapData?>(null, period, demo, lib) {
        com.ondelune.player.history.ListenHistory.init(context)
        value = if (demo) demoRecap(period, name) else runCatching { loadRecap(period, lib, name) }.getOrNull()
    }
    val d = data
    val count = if (d == null || d.empty) 1 else PRESS_SCENES
    val sc = scene.coerceIn(0, count - 1)
    val countState = rememberUpdatedState(count)
    val sceneNow = rememberUpdatedState(sc)

    val enter = remember { Animatable(0f) }
    LaunchedEffect(sc, d) {
        if (reduce) {
            enter.snapTo(1f)
        } else {
            enter.snapTo(0f)
            enter.animateTo(1f, tween(2600, easing = LinearEasing))
        }
    }
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(reduce) {
        if (reduce) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                clock.floatValue = clock.floatValue + dt
            }
        }
    }
    val clockFn: () -> Float = remember { { clock.floatValue } }

    // The scenes' songs: real history only, never the demo.
    LaunchedEffect(sc, d) {
        if (d == null || d.demo || d.empty) return@LaunchedEffect
        val id = when (sc) {
            2 -> d.topAlbum?.topTrackId ?: d.songs.firstOrNull()?.trackId
            4 -> d.artist?.topTrackId ?: d.songs.firstOrNull()?.trackId
            else -> null
        }
        val t = lib.trackOrNull(id)
        if (t != null) {
            delay(350L)
            RecapPlayer.cue(state, t)
        }
    }
    LaunchedEffect(demo) {
        if (demo) RecapPlayer.close(state)
    }


    fun go(dir: Int) {
        val n = countState.value
        val cur = scene.coerceIn(0, n - 1)
        val next = (cur + dir).coerceIn(0, n - 1)
        if (next != cur) {
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            scene = next
        }
    }
    val goFn = rememberUpdatedState<(Int) -> Unit>({ dir -> go(dir) })

    // v0.9.6 RC1: the concept's art plates, when installed (RecapPlates.kt); otherwise the v0.9.5 scenes below.
    if (RecapPlates.present(context) && (d == null || !d.empty)) {
        PlateRecapFlow(
            state, d, period, demo, reduce, clockFn,
            onPeriod = { period = it },
            onDemo = { demo = !demo },
        )
        return
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { p -> goFn.value(if (p.x < size.width * 0.3f) -1 else 1) })
            },
    ) {
        // v0.9.5 T6: The Gold Pressing (navy velvet, lamp beam and gold dust; the scenes in RecapPress.kt).
        PressBackdrop(clockFn) {
            when (sceneNow.value) {
                0, PRESS_SCENES - 1 -> ease(seg(enter.value, 0.3f, 0.7f))
                else -> 0.35f
            }
        }
        Crossfade(targetState = sc, animationSpec = tween(if (reduce) 0 else 420), label = "recap") { s ->
            val enterFn: () -> Float = { if (s == sceneNow.value) enter.value else 1f }
            val dd = d
            when {
                dd == null -> Box(Modifier.fillMaxSize())
                dd.empty || s == 0 -> PressIntroScene(
                    dd, period, demo,
                    onPeriod = { period = it },
                    onDemo = { demo = !demo },
                    onTitleTap = { go(1) },
                    enter = enterFn,
                    clock = clockFn,
                )
                s == 1 -> PressHoursScene(dd, enterFn, clockFn)
                s == 2 -> PressAlbumScene(dd, enterFn)
                s == 3 -> PressWhenScene(dd, enterFn, clockFn)
                s == 4 -> PressArtistScene(dd, enterFn)
                else -> PressFinalScene(state, dd, enterFn)
            }
        }
        // The progress ticks and the close mark.
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 18.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (i in 0 until count) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(2.dp)
                            .background(
                                when {
                                    i == sc -> GOLD_BRIGHT
                                    i < sc -> GOLD.copy(alpha = 0.55f)
                                    else -> IVORY.copy(alpha = 0.16f)
                                },
                            ),
                    )
                }
            }
            GlyphIcon(Glyph.CLOSE, IVORY_DIM, 18.dp) { RecapUi.open = false }
        }
        if (d != null && d.demo) {
            Text(
                "SAMPLE DATA",
                color = GOLD.copy(alpha = 0.6f),
                fontFamily = skin.body,
                fontSize = 9.sp,
                letterSpacing = 3.sp,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 40.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- The room around every scene

/**
 * Velvet (the room's or the bundled velvet_dark.webp, else a gradient), a lamp's beam from the top left with
 * slow gold dust drifting in it, a vignette, and the hour's light ([tint], [tintAmount]) for "Your hours".
 */
@Composable
private fun RecapBackdrop(velvet: ImageBitmap?, clock: () -> Float, tint: Color, tintAmount: () -> Float) {
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val img = velvet?.takeIf { it.isAlive() }
                val fit = img?.let { CoverFit.of(w, h, it.width.toFloat(), it.height.toFloat()) }
                val base = Brush.verticalGradient(listOf(VELVET_TOP, VELVET_BOTTOM))
                val lampC = Offset(w * 0.2f, -h * 0.04f)
                val beam = Brush.radialGradient(
                    listOf(Color(0x30F0C878), Color(0x12F0C878), Color.Transparent),
                    lampC,
                    h * 0.95f,
                )
                val vignette = Brush.radialGradient(
                    0.5f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.65f),
                    center = Offset(w / 2f, h * 0.48f),
                    radius = maxOf(w, h) * 0.78f,
                )
                val hourGlow = Brush.radialGradient(
                    listOf(tint.copy(alpha = 0.55f), tint.copy(alpha = 0.18f), Color.Transparent),
                    Offset(w * 0.5f, h * 0.42f),
                    maxOf(w, h) * 0.75f,
                )
                // 54 motes: a fixed seed, so nothing is allocated while they drift.
                val n = 54
                val mx = FloatArray(n)
                val my = FloatArray(n)
                val ms = FloatArray(n)
                val mr = FloatArray(n)
                val mp = FloatArray(n)
                val rnd = java.util.Random(1987L)
                for (i in 0 until n) {
                    mx[i] = rnd.nextFloat()
                    my[i] = rnd.nextFloat()
                    ms[i] = 0.006f + 0.018f * rnd.nextFloat()
                    mr[i] = (0.6f + 1.6f * rnd.nextFloat()) * density
                    mp[i] = 6.2832f * rnd.nextFloat()
                }
                val beamDirX = 0.55f
                val beamDirY = 0.83f
                onDrawBehind {
                    drawRect(base)
                    if (img != null && fit != null) drawCovered(img, fit)
                    val ta = tintAmount()
                    if (ta > 0.005f) drawRect(hourGlow, alpha = ta, blendMode = BlendMode.Screen)
                    drawRect(beam)
                    val t = clock()
                    for (i in 0 until n) {
                        var y = (my[i] - t * ms[i]) % 1f
                        if (y < 0f) y += 1f
                        val x = mx[i] + 0.012f * sin(t * 0.35f + mp[i])
                        val px = x * w
                        val py = y * h
                        // Only inside the beam: distance from its axis, fading with depth.
                        val dx = px - lampC.x
                        val dy = py - lampC.y
                        val along = dx * beamDirX + dy * beamDirY
                        val across = kotlin.math.abs(dx * beamDirY - dy * beamDirX)
                        if (along <= 0f) continue
                        val width = along * 0.42f + 1f
                        val inBeam = (1f - across / width).coerceIn(0f, 1f)
                        if (inBeam <= 0f) continue
                        val twinkle = 0.55f + 0.45f * sin(t * 0.9f + mp[i] * 3f)
                        val a = inBeam * twinkle * (1f - (along / (h * 1.2f)).coerceIn(0f, 1f)) * 0.75f
                        drawCircle(GOLD_BRIGHT.copy(alpha = a.coerceIn(0f, 1f)), mr[i], Offset(px, py))
                    }
                    drawRect(vignette)
                }
            },
    )
}

// ---------------------------------------------------------------- Shared pieces

@Composable
private fun Caps(text: String, color: Color = GOLD, size: TextUnit = 11.sp, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    Text(
        text.uppercase(),
        color = color,
        fontFamily = skin.body,
        fontSize = size,
        letterSpacing = 3.2.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier,
    )
}

/** Reveals its content left to right, like ink being written, with a small bright nib at the edge. */
private fun Modifier.inkReveal(progress: () -> Float): Modifier = this.drawWithContent {
    val p = progress().coerceIn(0f, 1f)
    if (p > 0.001f) {
        if (p >= 0.999f) {
            drawContent()
        } else {
            clipRect(right = size.width * p) { this@drawWithContent.drawContent() }
            drawCircle(GOLD_BRIGHT.copy(alpha = 0.35f), 7.dp.toPx(), Offset(size.width * p, size.height * 0.58f))
            drawCircle(GOLD_BRIGHT, 1.6.dp.toPx(), Offset(size.width * p, size.height * 0.58f))
        }
    }
}

/** Fades and lifts its content in over [from]..[to] of the scene's entrance. */
private fun Modifier.rise(enter: () -> Float, from: Float, to: Float): Modifier = this.graphicsLayer {
    val p = ease(seg(enter(), from, to))
    alpha = p
    translationY = (1f - p) * 14.dp.toPx()
}

/** The plain cream sleeve (the bundled art, else drawn), with a record sliding out of it to the right. */
@Composable
private fun RecordFromSleeve(
    modifier: Modifier,
    name: String,
    stamp: String,
    out: Float,
    enter: () -> Float,
    sleeve: ImageBitmap?,
) {
    val skin = LocalSkin.current
    val top = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val mid = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val low = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Spacer(
        modifier.drawWithCache {
            val side = min(size.width * 0.6f, size.height * 0.9f).coerceAtLeast(1f)
            val sx = size.width / 2f - side * (0.5f + 0.24f * out)
            val sy = (size.height - side) / 2f
            val c = Offset(sx + side / 2f, sy + side / 2f)
            val rr = side * 0.47f
            val rec = RecordCache(c, rr, GOLD, GOLD_BRIGHT)
            val label = Brush.radialGradient(listOf(Color(0xFFF7EFDF), Color(0xFFE3D2B0)), c, rr * 0.336f)
            val paper = Brush.linearGradient(listOf(Color(0xFFF1E6CF), Color(0xFFDCCBA8)), Offset(sx, sy), Offset(sx + side, sy + side))
            val paperShade = Brush.horizontalGradient(listOf(Color.Transparent, Color(0x26000000)), sx + side * 0.8f, sx + side)
            val img = sleeve?.takeIf { it.isAlive() }
            top.typeface = skin.canvasBody
            top.textSize = rr * 0.05f
            top.letterSpacing = 0.32f
            top.textAlign = android.graphics.Paint.Align.CENTER
            top.color = LABEL_INK.copy(alpha = 0.75f).toArgb()
            mid.typeface = skin.canvasDisplayItalic
            mid.textAlign = android.graphics.Paint.Align.CENTER
            mid.color = LABEL_INK.toArgb()
            mid.textSize = rr * 0.12f
            val maxW = rr * 0.56f
            val nw = mid.measureText(name)
            if (nw > maxW) mid.textSize = rr * 0.12f * maxW / nw
            low.typeface = skin.canvasBody
            low.textSize = rr * 0.045f
            low.letterSpacing = 0.22f
            low.textAlign = android.graphics.Paint.Align.CENTER
            low.color = LABEL_INK.copy(alpha = 0.7f).toArgb()
            val stampText = "· $stamp ·"
            val labelRing = Stroke(1.dp.toPx())
            val edge = Stroke(1f)
            val wear = Stroke(side * 0.012f)
            onDrawBehind {
                val p = ease(seg(enter(), 0.1f, 0.68f)) * out
                val dx = p * side * 0.6f
                val rot = (1f - p) * -46f
                drawRecord(rec, rot, null, null, null, Color(0xFF3A2412), 1f, 28f, 200f, 0f, offset = Offset(dx, 0f))
                translate(dx, 0f) {
                    rotate(rot, c) {
                        drawCircle(label, rr * 0.336f, c)
                        drawCircle(GOLD.copy(alpha = 0.6f), rr * 0.3f, c, style = labelRing)
                        drawIntoCanvas { cv ->
                            val nc = cv.nativeCanvas
                            nc.drawText("PRESSED FOR", c.x, c.y - rr * 0.1f, top)
                            nc.drawText(name, c.x, c.y + rr * 0.035f, mid)
                            nc.drawText(stampText, c.x, c.y + rr * 0.13f, low)
                        }
                        drawCircle(Color(0xFF1A120A), rr * 0.022f, c)
                    }
                }
                // The sleeve, over the record's hidden part.
                drawRect(Color.Black.copy(alpha = 0.4f), Offset(sx + side * 0.02f, sy + side * 0.03f), Size(side, side))
                if (img != null) {
                    drawImage(
                        img,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(img.width, img.height),
                        dstOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
                        dstSize = IntSize(side.roundToInt(), side.roundToInt()),
                        filterQuality = FilterQuality.High,
                    )
                } else {
                    drawRect(paper, Offset(sx, sy), Size(side, side))
                    drawRect(paperShade, Offset(sx, sy), Size(side, side))
                    drawCircle(Color.White.copy(alpha = 0.10f), side * 0.43f, c, style = wear)
                    drawRect(Color(0x33000000), Offset(sx, sy), Size(side, side), style = edge)
                }
            }
        },
    )
}

// ---------------------------------------------------------------- 1. Intro (and "Your year is just beginning")

@Composable
private fun IntroScene(
    d: RecapData,
    period: RecapPeriod,
    demo: Boolean,
    onPeriod: (RecapPeriod) -> Unit,
    onDemo: () -> Unit,
    onNext: () -> Unit,
    enter: () -> Float,
    sleeve: ImageBitmap?,
) {
    val skin = LocalSkin.current
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(top = 56.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Caps("Ondelune presents", GOLD.copy(alpha = 0.75f), 10.sp, Modifier.rise(enter, 0f, 0.25f))
        Spacer(Modifier.height(10.dp))
        Text(
            "The Ondelune Year",
            color = GOLD_BRIGHT,
            fontFamily = skin.display,
            fontSize = 36.sp,
            textAlign = TextAlign.Center,
            style = TextStyle(shadow = Shadow(GOLD.copy(alpha = 0.35f), Offset.Zero, 22f)),
            modifier = Modifier
                .rise(enter, 0.02f, 0.3f)
                .pointerInput(Unit) { detectTapGestures(onLongPress = { onDemo() }, onTap = { onNext() }) },
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.rise(enter, 0.1f, 0.4f)) {
            for (p in RecapPeriod.entries) Chip(p.label, p == period) { onPeriod(p) }
        }
        RecordFromSleeve(
            Modifier.fillMaxWidth().weight(1f),
            d.name,
            d.stamp,
            if (d.empty) 0.24f else 1f,
            enter,
            sleeve,
        )
        if (d.empty) {
            Text(
                "Your year is just beginning",
                color = IVORY,
                fontFamily = skin.display,
                fontSize = 26.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.rise(enter, 0.3f, 0.6f),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Play a few records and come back. The Ondelune Year fills in quietly as you listen.",
                color = IVORY_DIM,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.rise(enter, 0.4f, 0.7f),
            )
        } else {
            Text(
                if (demo) "A sample year, for a look around" else "${d.plays} plays, pressed into a few quiet scenes",
                color = IVORY_DIM,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.rise(enter, 0.5f, 0.8f),
            )
        }
        Spacer(Modifier.height(14.dp))
        if (demo) {
            DemoLink("Back to your own year", enter, onDemo)
        } else if (d.thin) {
            DemoLink("Preview with sample data", enter, onDemo)
        }
        if (!d.empty) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Tap to begin  ›",
                color = GOLD,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 15.sp,
                modifier = Modifier.rise(enter, 0.7f, 1f),
            )
        }
    }
}

@Composable
private fun DemoLink(text: String, enter: () -> Float, onClick: () -> Unit) {
    val skin = LocalSkin.current
    Text(
        text,
        color = GOLD_BRIGHT,
        fontFamily = skin.body,
        fontSize = 13.sp,
        letterSpacing = 1.sp,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier
            .rise(enter, 0.55f, 0.85f)
            .tap(onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

// ---------------------------------------------------------------- 2. Hours listened

@Composable
private fun HoursScene(d: RecapData, enter: () -> Float, clock: () -> Float) {
    val skin = LocalSkin.current
    val (num, unit) = remember(d) { hoursText(d.totalMs) }
    val albums = (d.totalMs / (42L * 60_000L)).toInt()
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.8f))
        Caps("You listened for", modifier = Modifier.rise(enter, 0f, 0.2f))
        Spacer(Modifier.height(4.dp))
        Text(
            num,
            color = GOLD_BRIGHT,
            fontFamily = skin.hand,
            fontSize = 120.sp,
            maxLines = 1,
            style = TextStyle(shadow = Shadow(GOLD.copy(alpha = 0.45f), Offset.Zero, 26f)),
            modifier = Modifier.inkReveal { ease(seg(enter(), 0.08f, 0.66f)) },
        )
        Text(
            unit,
            color = IVORY_DIM,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 20.sp,
            modifier = Modifier.rise(enter, 0.55f, 0.8f),
        )
        Spacer(Modifier.height(22.dp))
        GrooveTrace(Modifier.size(170.dp), { ease(seg(enter(), 0.25f, 1f)) }, clock)
        Spacer(Modifier.height(22.dp))
        Text(
            if (albums >= 2) "About $albums albums, start to finish." else "Every minute of it chosen by you.",
            color = IVORY,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.rise(enter, 0.7f, 0.95f),
        )
        Spacer(Modifier.height(6.dp))
        Caps("${d.plays} plays", IVORY_DIM, 10.sp, Modifier.rise(enter, 0.75f, 1f))
        Spacer(Modifier.weight(1f))
    }
}

/** Three grooves traced in gold, the innermost with a needle riding at its end. */
@Composable
private fun GrooveTrace(modifier: Modifier, progress: () -> Float, clock: () -> Float) {
    Spacer(
        modifier.drawWithCache {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = min(size.width, size.height) / 2f
            val stroke = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round)
            val faint = Stroke(0.7.dp.toPx())
            onDrawBehind {
                val p = progress()
                val spin = clock() * 8f
                for (k in 0 until 3) {
                    val rr = r * (0.52f + 0.22f * k)
                    drawCircle(GOLD.copy(alpha = 0.08f), rr, c, style = faint)
                    val sweep = 360f * seg(p, k * 0.12f, 0.6f + k * 0.13f)
                    if (sweep > 0.5f) {
                        drawArc(
                            GOLD.copy(alpha = 0.75f - 0.15f * k), -90f + spin, sweep, false,
                            Offset(c.x - rr, c.y - rr), Size(rr * 2f, rr * 2f), style = stroke,
                        )
                    }
                    if (k == 0 && sweep > 0.5f && sweep < 359.5f) {
                        val a = Math.toRadians((-90f + spin + sweep).toDouble())
                        drawCircle(GOLD_BRIGHT, 2.5.dp.toPx(), Offset(c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat()))
                    }
                }
                drawCircle(GOLD.copy(alpha = 0.6f), r * 0.2f, c, style = faint)
                drawCircle(GOLD_BRIGHT.copy(alpha = 0.8f), 2.dp.toPx(), c)
            }
        },
    )
}

// ---------------------------------------------------------------- 3. The record of the period

@Composable
private fun AlbumScene(state: AppState, d: RecapData, enter: () -> Float, clock: () -> Float) {
    val skin = LocalSkin.current
    val album = d.topAlbum
    val track = state.library.trackOrNull(album?.topTrackId)
    val art = rememberLargeAlbumArt(album?.albumId, track)
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(56.dp))
        Caps("Your record " + d.period.ofWhat, modifier = Modifier.rise(enter, 0f, 0.2f))
        AlbumShelf(Modifier.fillMaxWidth().weight(1f), art, album?.title ?: "", enter, clock)
        Text(
            album?.title ?: "—",
            color = IVORY,
            fontFamily = skin.display,
            fontSize = 28.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.rise(enter, 0.45f, 0.7f),
        )
        Text(
            album?.artist ?: "",
            color = GOLD,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 18.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.rise(enter, 0.5f, 0.75f),
        )
        Spacer(Modifier.height(10.dp))
        Caps(
            album?.let { if (it.plays == 1) "Played once" else "Played ${it.plays} times" } ?: "",
            IVORY_DIM,
            10.sp,
            Modifier.rise(enter, 0.6f, 0.85f),
        )
        Spacer(Modifier.height(48.dp))
    }
}

/** The cover slides up out of the dark and settles on a brass shelf; its record slides out and turns slowly. */
@Composable
private fun AlbumShelf(modifier: Modifier, art: ImageBitmap?, seed: String, enter: () -> Float, clock: () -> Float) {
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val side = min(w * 0.58f, h * 0.66f).coerceAtLeast(1f)
            val shelfY = h * 0.84f
            val sx = w / 2f - side * 0.72f
            val sy = shelfY - side
            val c = Offset(sx + side / 2f, sy + side / 2f)
            val rr = side * 0.46f
            val rec = RecordCache(c, rr, GOLD, GOLD_BRIGHT)
            val shelf = Brush.verticalGradient(listOf(Color(0xFFF0D59A), Color(0xFFB48A44), Color(0xFF5A3C14)), shelfY, shelfY + 5.dp.toPx())
            val under = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), shelfY + 5.dp.toPx(), shelfY + 40.dp.toPx())
            val placeholder = placeholderBrush(seed)
            val sheet = Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.Black.copy(alpha = 0.2f)),
                Offset(sx, sy), Offset(sx + side, sy + side),
            )
            val img = art?.takeIf { it.isAlive() }
            val edge = Stroke(1f)
            val ledge = 5.dp.toPx()
            val shade = 36.dp.toPx()
            onDrawBehind {
                val e = enter()
                val p1 = ease(seg(e, 0.02f, 0.42f))
                val p2 = ease(seg(e, 0.38f, 0.82f))
                val t = clock()
                // The shelf.
                drawRect(under, Offset(0f, shelfY + ledge), Size(w, shade))
                drawRect(shelf, Offset(w * 0.06f, shelfY), Size(w * 0.88f, ledge))
                // The record (behind the sleeve), out to the right, turning, with a sheen that wanders.
                if (p2 > 0.001f) {
                    drawRecord(
                        rec, t * 22f, null, img, null, Color(0xFF3A2412), 1f,
                        24f + 38f * sin(t * 0.5f), 210f + 20f * sin(t * 0.3f), 0.55f,
                        offset = Offset(p2 * side * 0.52f, 0f),
                    )
                }
                // The sleeve, rising from below.
                val dy = (1f - p1) * h * 0.55f
                translate(0f, dy) {
                    drawRect(Color.Black.copy(alpha = 0.45f * p1), Offset(sx + side * 0.025f, sy + side * 0.02f), Size(side, side))
                    if (img != null) {
                        val s = min(img.width, img.height)
                        drawImage(
                            img,
                            srcOffset = IntOffset((img.width - s) / 2, (img.height - s) / 2),
                            srcSize = IntSize(s, s),
                            dstOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
                            dstSize = IntSize(side.roundToInt(), side.roundToInt()),
                            alpha = p1,
                            filterQuality = FilterQuality.High,
                        )
                    } else {
                        drawRect(placeholder, Offset(sx, sy), Size(side, side), alpha = p1)
                    }
                    drawRect(sheet, Offset(sx, sy), Size(side, side), alpha = p1)
                    drawRect(Color.White.copy(alpha = 0.12f * p1), Offset(sx, sy), Size(side, side), style = edge)
                }
            }
        },
    )
}

// ---------------------------------------------------------------- 4. The top five

@Composable
private fun FiveScene(d: RecapData, enter: () -> Float) {
    val skin = LocalSkin.current
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.6f))
        Caps("Your five", modifier = Modifier.rise(enter, 0f, 0.15f))
        Text(
            "Songs " + d.period.ofWhat,
            color = IVORY,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 26.sp,
            modifier = Modifier.rise(enter, 0.02f, 0.2f),
        )
        Spacer(Modifier.height(22.dp))
        d.songs.take(5).forEachIndexed { i, s ->
            val start = 0.1f + i * 0.14f
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 7.dp)
                    .inkReveal { ease(seg(enter(), start, start + 0.2f)) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${i + 1}",
                    color = GOLD,
                    fontFamily = skin.displayItalic,
                    fontStyle = FontStyle.Italic,
                    fontSize = 30.sp,
                    modifier = Modifier.width(38.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        s.title,
                        color = GOLD_BRIGHT,
                        fontFamily = skin.hand,
                        fontSize = 25.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        s.artist,
                        color = IVORY_DIM,
                        fontFamily = skin.displayItalic,
                        fontStyle = FontStyle.Italic,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "${s.plays}",
                    color = IVORY_DIM,
                    fontFamily = skin.body,
                    fontSize = 12.sp,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

// ---------------------------------------------------------------- 5. Your hours

@Composable
private fun YourHoursScene(d: RecapData, enter: () -> Float, clock: () -> Float) {
    val skin = LocalSkin.current
    val peak = d.peakHour
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(64.dp))
        Caps("Your hours", modifier = Modifier.rise(enter, 0f, 0.2f))
        Spacer(Modifier.height(8.dp))
        Text(
            listenerLine(peak),
            color = IVORY,
            fontFamily = skin.display,
            fontSize = 34.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.rise(enter, 0.05f, 0.3f),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            hourMood(peak),
            color = IVORY_DIM,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 16.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.rise(enter, 0.15f, 0.4f),
        )
        HourRing(Modifier.fillMaxWidth().weight(1f), d.hours, peak, enter, clock)
        Text(
            "Most of your music found you around ${hourPhrase(peak)}.",
            color = GOLD,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 16.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.rise(enter, 0.7f, 0.95f),
        )
        Spacer(Modifier.height(52.dp))
    }
}

/** A 24-hour dial: a fine gold tick per hour, longer for the hours with more music; the busiest one glows. */
@Composable
private fun HourRing(modifier: Modifier, hours: LongArray, peak: Int, enter: () -> Float, clock: () -> Float) {
    val skin = LocalSkin.current
    val numerals = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Spacer(
        modifier.drawWithCache {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = min(size.width, size.height) * 0.3f
            var max = 1L
            for (v in hours) if (v > max) max = v
            val tick = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            val hair = Stroke(0.8.dp.toPx())
            numerals.typeface = skin.canvasBody
            numerals.textSize = 10.sp.toPx()
            numerals.letterSpacing = 0.2f
            numerals.textAlign = android.graphics.Paint.Align.CENTER
            numerals.color = IVORY.copy(alpha = 0.55f).toArgb()
            val glow = Brush.radialGradient(listOf(GOLD_BRIGHT.copy(alpha = 0.5f), Color.Transparent), Offset.Zero, 22.dp.toPx())
            onDrawBehind {
                val grow = ease(seg(enter(), 0.12f, 0.75f))
                val breathe = 0.8f + 0.2f * sin(clock() * 1.3f)
                drawCircle(GOLD.copy(alpha = 0.22f), r, c, style = hair)
                drawCircle(GOLD.copy(alpha = 0.10f), r * 0.62f, c, style = hair)
                for (h in 0 until 24) {
                    val a = Math.toRadians((-90.0 + h * 15.0))
                    val ca = cos(a).toFloat()
                    val sa = sin(a).toFloat()
                    val len = r * (0.06f + 0.5f * (hours[h].toFloat() / max)) * grow
                    val p0 = Offset(c.x + ca * r, c.y + sa * r)
                    val p1 = Offset(c.x + ca * (r + len), c.y + sa * (r + len))
                    val isPeak = h == peak
                    drawLine(if (isPeak) GOLD_BRIGHT else GOLD.copy(alpha = 0.55f), p0, p1, tick.width, StrokeCap.Round)
                    if (isPeak && grow > 0.05f) {
                        translate(p1.x, p1.y) { drawCircle(glow, 22.dp.toPx(), Offset.Zero, alpha = grow * breathe) }
                    }
                }
                // The hand points at the busiest hour.
                val pa = Math.toRadians((-90.0 + peak * 15.0))
                val hand = Offset(c.x + cos(pa).toFloat() * r * 0.78f * grow, c.y + sin(pa).toFloat() * r * 0.78f * grow)
                drawLine(GOLD_BRIGHT.copy(alpha = 0.85f), c, hand, 1.4.dp.toPx(), StrokeCap.Round)
                drawCircle(GOLD_BRIGHT, 3.dp.toPx(), c)
                drawIntoCanvas { cv ->
                    val nc = cv.nativeCanvas
                    val rn = r * 0.8f
                    val dy = numerals.textSize * 0.35f
                    nc.drawText("MIDNIGHT", c.x, c.y - rn + dy, numerals)
                    nc.drawText("6", c.x + rn, c.y + dy, numerals)
                    nc.drawText("NOON", c.x, c.y + rn + dy, numerals)
                    nc.drawText("18", c.x - rn, c.y + dy, numerals)
                }
            }
        },
    )
}

// ---------------------------------------------------------------- 6. The artist, and the new records

@Composable
private fun ArtistScene(d: RecapData, enter: () -> Float) {
    val skin = LocalSkin.current
    val a = d.artist
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.7f))
        Caps("Your artist " + d.period.ofWhat, modifier = Modifier.rise(enter, 0f, 0.2f))
        Spacer(Modifier.height(8.dp))
        Text(
            a?.name ?: "—",
            color = GOLD_BRIGHT,
            fontFamily = skin.display,
            fontSize = 36.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = Shadow(GOLD.copy(alpha = 0.3f), Offset.Zero, 20f)),
            modifier = Modifier.rise(enter, 0.05f, 0.3f),
        )
        if (a != null) {
            val hrs = a.listenedMs / 3_600_000.0
            Text(
                "${a.plays} plays · " + (if (hrs >= 1.0) String.format(java.util.Locale.getDefault(), "%.1f hours", hrs) else "${a.listenedMs / 60_000L} minutes"),
                color = IVORY_DIM,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 16.sp,
                modifier = Modifier.rise(enter, 0.15f, 0.4f),
            )
        }
        Spacer(Modifier.weight(0.5f))
        if (d.discoveries.isNotEmpty()) {
            Caps(if (d.period == RecapPeriod.ALL) "On your shelf" else "New on your shelf", modifier = Modifier.rise(enter, 0.3f, 0.5f))
            Spacer(Modifier.height(14.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val n = if (maxWidth > 520.dp) 5 else 4
                val list = d.discoveries.take(n)
                val sleeveW: Dp = minOf(96.dp, (maxWidth - 12.dp * (n - 1)) / n)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                    list.forEachIndexed { i, al ->
                        val start = 0.4f + i * 0.08f
                        Column(
                            Modifier
                                .width(sleeveW)
                                .graphicsLayer {
                                    val p = ease(seg(enter(), start, start + 0.3f))
                                    translationX = (1f - p) * 220.dp.toPx()
                                    alpha = p
                                    rotationZ = (1f - p) * 5f
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            DiscoverySleeve(al, Modifier.size(sleeveW))
                            Spacer(Modifier.height(6.dp))
                            Text(
                                al.title,
                                color = IVORY_DIM,
                                fontFamily = skin.displayItalic,
                                fontStyle = FontStyle.Italic,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                if (d.discoveryCount == 1) "One new record" else "${d.discoveryCount} " + (if (d.period == RecapPeriod.ALL) "records, all yours" else "new records"),
                color = GOLD,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 15.sp,
                modifier = Modifier.rise(enter, 0.75f, 1f),
            )
        } else {
            Text(
                "Old friends only: no new records this time.",
                color = IVORY_DIM,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.rise(enter, 0.4f, 0.7f),
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun DiscoverySleeve(album: RecapAlbum, modifier: Modifier) {
    val art = rememberAlbumArt(album.albumId, null)
    val brush = remember(album.title) { placeholderBrush(album.title) }
    Box(modifier.background(brush)) {
        if (art != null) {
            Image(art, contentDescription = album.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val sheet = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.Black.copy(alpha = 0.2f)))
                    onDrawBehind {
                        drawRect(sheet)
                        drawRect(Color.White.copy(alpha = 0.14f), style = Stroke(1f))
                    }
                },
        )
    }
}

// ---------------------------------------------------------------- 7. The print

@Composable
private fun FinalScene(state: AppState, d: RecapData, enter: () -> Float) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()
    val print by produceState<Bitmap?>(null, d) {
        val albumId = d.topAlbum?.albumId
        val track = state.library.trackOrNull(d.topAlbum?.topTrackId)
        val cover: Bitmap? = if (albumId == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    // A software copy: the print is drawn on a software canvas, which cannot draw a HARDWARE bitmap.
                    (ArtCache.peekLarge(albumId) ?: ArtCache.loadLarge(context, albumId, track))?.asAndroidBitmap()
                        ?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
                }.getOrNull()
            }
        }
        val fonts = RecapPrint.Fonts(skin.canvasDisplay, skin.canvasDisplayItalic, skin.canvasBody, skin.canvasHand)
        value = withContext(Dispatchers.Default) { runCatching { RecapPrint.render(d, cover, fonts) }.getOrNull() }
    }
    val img = remember(print) { print?.asImageBitmap() }
    var busy by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(44.dp))
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (img != null) {
                Image(
                    img,
                    contentDescription = "Your Ondelune Year, a framed print",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = ease(seg(enter(), 0f, 0.5f))
                            alpha = p
                            translationY = (1f - p) * 30.dp.toPx()
                            val s = 0.96f + 0.04f * p
                            scaleX = s
                            scaleY = s
                        },
                )
            } else {
                Text(
                    "Pressing your print…",
                    color = IVORY_DIM,
                    fontFamily = skin.displayItalic,
                    fontStyle = FontStyle.Italic,
                    fontSize = 16.sp,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.rise(enter, 0.4f, 0.7f)) {
            GoldButton("Save image", enabled = print != null && !busy) {
                val bmp = print
                if (bmp != null) {
                    busy = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { RecapPrint.save(context, bmp, d.stamp) }
                        busy = false
                        state.toast(if (ok) "Saved to Pictures › Ondelune" else "The picture could not be saved")
                    }
                }
            }
            GoldButton("Share", filled = true, enabled = print != null && !busy) {
                val bmp = print
                if (bmp != null) {
                    busy = true
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) { RecapPrint.shareUri(context, bmp) }
                        busy = false
                        if (uri != null) RecapPrint.startShare(context, uri) else state.toast("The picture could not be shared")
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

/** v0.9.5 T6: the final print (GoldPressingPrint) with Save image and Share; the image is the square print. */
@Composable
internal fun PressFinalScene(state: AppState, d: RecapData, enter: () -> Float) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    var busy by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }

    suspend fun capture(): Bitmap? = runCatching {
        val b = layer.toImageBitmap().asAndroidBitmap()
        if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
    }.getOrNull()

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(40.dp))
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val side = if (maxWidth < maxHeight) maxWidth else maxHeight
            Box(
                Modifier
                    .size(side)
                    .graphicsLayer {
                        val p = ease(seg(enter(), 0f, 0.5f))
                        alpha = p
                        translationY = (1f - p) * 30.dp.toPx()
                        val sc = 0.95f + 0.05f * p
                        scaleX = sc
                        scaleY = sc
                    }
                    .drawWithContent {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    }
                    .semantics { contentDescription = "Your Ondelune pressing, a gold-label record" },
            ) {
                GoldPressingPrint(d, Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.rise(enter, 0.4f, 0.7f)) {
            GoldButton("Save image", enabled = !busy) {
                busy = true
                scope.launch {
                    val bmp = capture()
                    val ok = bmp != null && withContext(Dispatchers.IO) { RecapPrint.save(context, bmp, d.stamp) }
                    busy = false
                    state.toast(if (ok) "Saved to Pictures › Ondelune" else "The picture could not be saved")
                }
            }
            GoldButton("Share", filled = true, enabled = !busy) {
                // v0.9.5 T7: a small sheet offers the square image or the looping video.
                shareOpen = true
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    RecapShareSheet(
        open = shareOpen,
        onDismiss = { shareOpen = false },
        state = state,
        d = d,
        capture = { capture() },
    )
    }
}

/** Opens The Ondelune Year (the settings card is closed first, so Back returns to the room). */
fun openRecap(state: AppState) {
    state.ui.rearOpen = false
    RecapUi.open = true
}
