package com.ondelune.player.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.khz
import com.ondelune.player.lyrics.Lyrics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------------------------------------------------------------- Shared

/** True when the system's "Remove animations" is on (animator duration scale 0): moods stay static. */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}

// ---------------------------------------------------------------- Sound path: Direct, Android, Android + Samsung sound

/** The three ways to play: the DAC connect card, the output panel and the jewel all use these. */
object SoundPath {
    const val DIRECT = "direct"
    const val ANDROID = "android"
    const val SAMSUNG = "samsung"

    /** "VID:PID" of a DAC, the key its last connect-card choice is remembered under. */
    fun dacKey(d: UsbDevice?): String = if (d == null) "" else String.format(Locale.US, "%04x:%04x", d.vendorId, d.productId)

    /** The connect card's preselected choice for [d]: the last one made for it, else Direct. */
    fun lastChoice(d: UsbDevice?): String {
        val c = Prefs.dacChoice(dacKey(d))
        return if (c == ANDROID || c == SAMSUNG || c == DIRECT) c else DIRECT
    }

    /**
     * Applies a choice. "samsung" is the Android path (Studio or Classic, as chosen) plus the samsungEffects
     * flag; nothing in the audio changes. The choice is remembered for the connected DAC, if there is one.
     */
    fun choose(state: AppState, choice: String, device: UsbDevice?) {
        if (choice == DIRECT && AudioBus.carConnected.value) {
            // Android Auto plays through Android; Direct comes back after the car disconnects.
            state.toast("Direct is paused while Android Auto is connected")
            DirectEngine.dismissCard()
            return
        }
        val dev = device ?: runCatching { DirectEngine.findAudioDevice() }.getOrNull()
        if (choice == DIRECT && dev == null) {
            // No DAC: Direct says so and nothing else changes.
            DirectEngine.chooseDirect(null)
            return
        }
        val key = dacKey(dev)
        if (key.isNotEmpty()) Prefs.setDacChoice(key, choice)
        val samsung = choice == SAMSUNG
        if (Prefs.samsungEffects != samsung) Prefs.samsungEffects = samsung
        AudioBus.samsungEffects.value = samsung
        if (choice == DIRECT) {
            DirectEngine.chooseDirect(device)
        } else {
            DirectEngine.chooseAndroid()
            if (samsung && !Prefs.samsungCardSeen) state.ui.samsungCard = true
        }
    }

    /**
     * Opens Samsung's "Sound quality and effects" when it can be found, else Android's sound settings.
     * Every attempt is checked with resolveActivity first and wrapped, so nothing here can crash.
     */
    fun openSoundSettings(context: Context): Boolean {
        val pm = context.packageManager
        val candidates = listOf(
            Intent("com.samsung.android.soundalive.SOUNDALIVE"),
            Intent().setComponent(ComponentName("com.sec.android.app.soundalive", "com.sec.android.app.soundalive.SoundAliveActivity")),
            Intent("com.sec.android.app.soundalive.SoundAliveActivity"),
            Intent(Settings.ACTION_SOUND_SETTINGS),
        )
        for (intent in candidates) {
            val ok = runCatching {
                if (intent.resolveActivity(pm) != null) {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return runCatching {
            context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}

/** Classic hi-fi pilot colours: green for pure Direct, amber for Android, soft blue for Android + Samsung sound. */
val JewelGreen = Color(0xFF7BE495)
val JewelAmber = Color(0xFFFFB65C)
val JewelBlue = Color(0xFF7FB6FF)

/** The whisper line under the jewel, built only from what AudioBus, DirectEngine and StudioInfo already know. */
fun soundPathWhisper(): String {
    val st = AudioBus.status.value
    if (st.path == OutputPath.DIRECT) {
        val u = DirectEngine.ui.value
        val name = u.deviceName ?: "the DAC"
        val f = u.format
        val rate = u.verifiedRate
        if (!u.open) return "Pure Direct → $name · connecting"
        if (f == null || rate == null) return "Pure Direct → $name · waiting for a track"
        val tf = st.track
        val fileBits = if (tf != null && tf.isLossless) tf.bitsPerSample ?: 0 else 0
        val bits = if (fileBits > 0) fileBits else f.srcBits
        return "Pure Direct · $bits-bit · ${khz(rate)} → $name"
    }
    val samsung = AudioBus.samsungEffects.value
    val head = if (samsung) "Android + Samsung sound" else "Android"
    val info = StudioControl.info.value
    val classic = AudioBus.engineInUse.value == AndroidEngine.CLASSIC
    val middle = when {
        classic || info?.engine == "Classic" -> " · Classic 16-bit"
        info == null -> ""
        info.resampling -> " · HQ resampler → ${khz(info.outRate)}"
        else -> " · no resampling · ${khz(info.outRate)}"
    }
    val tail = if (samsung) " → Samsung effects (if on) → " else " → "
    return head + middle + tail + st.deviceName
}

// ---------------------------------------------------------------- Jewel pilot light

/** The whisper beside the jewel: its text and a fade; a tap shows it for three seconds. */
class Whisper {
    var text by mutableStateOf("")
    val alpha = Animatable(0f)
    private var job: Job? = null

    fun show(scope: kotlinx.coroutines.CoroutineScope, line: String) {
        text = line
        job?.cancel()
        job = scope.launch {
            alpha.animateTo(1f, tween(320))
            delay(3000)
            alpha.animateTo(0f, tween(600))
        }
    }
}

/**
 * A tiny jewel pilot light, centred in a 44 dp touch target: a metal bezel, a domed glass cabochon with a
 * specular highlight and the sound path's colour glowing through it, with a soft halo on the surface.
 * Playing: a gentle steady glow; paused: the same colour at about 35%. Tap for the whisper, hold for the
 * output panel.
 */
@Composable
fun JewelLight(state: AppState, metal: Metal, radius: Dp, whisper: Whisper, modifier: Modifier = Modifier) {
    val status by AudioBus.status.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val target = when {
        status.path == OutputPath.DIRECT -> JewelGreen
        samsung -> JewelBlue
        else -> JewelAmber
    }
    val col by animateColorAsState(target, tween(700), label = "jewel")
    val lit by animateFloatAsState(if (state.now.isPlaying) 1f else 0.35f, tween(900), label = "jewelLit")
    val ui = state.ui
    val motion = state.motion
    Canvas(
        modifier
            .size(44.dp)
            // The run-out inscription (the easter egg) darkens the room; the jewel fades with it.
            .graphicsLayer { alpha = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        whisper.show(scope, soundPathWhisper())
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        ui.outputOpen = true
                    },
                )
            },
    ) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = max(radius.toPx(), 2.6.dp.toPx())
        // The light on the surface around it.
        drawCircle(Brush.radialGradient(listOf(col.copy(alpha = 0.30f * lit), col.copy(alpha = 0.08f * lit), Color.Transparent), c, r * 5f), r * 5f, c)
        // Bezel ring in the skin's metal.
        drawCircle(Color.Black.copy(alpha = 0.45f), r * 1.5f, c + Offset(r * 0.1f, r * 0.22f))
        drawCircle(Brush.sweepGradient(listOf(metal.mid, metal.light, metal.dark, metal.mid, metal.spec, metal.mid), c), r * 1.42f, c)
        drawCircle(metal.dark, r * 1.1f, c)
        // The domed cabochon: the colour glows through it, darker towards its rim.
        val glass = lerp(col.shade(0.32f), col, 0.25f + 0.75f * lit)
        drawCircle(
            Brush.radialGradient(
                0f to lerp(glass, Color.White, 0.45f * lit),
                0.45f to glass,
                1f to glass.shade(0.45f),
                center = c - Offset(r * 0.22f, r * 0.25f),
                radius = r * 1.15f,
            ),
            r,
            c,
        )
        // Specular highlight on the dome.
        drawOval(Color.White.copy(alpha = 0.78f), Offset(c.x - r * 0.62f, c.y - r * 0.7f), Size(r * 0.62f, r * 0.42f))
        drawCircle(Color.White.copy(alpha = 0.18f), r * 0.98f, c, style = Stroke(max(0.8f, r * 0.08f)))
    }
}

/** The whisper text near a jewel, in the skin's quiet italic. */
@Composable
fun WhisperText(whisper: Whisper, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    if (whisper.text.isEmpty()) return
    Text(
        whisper.text,
        color = pal.sheetText.copy(alpha = 0.92f),
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = 13.sp,
        letterSpacing = 0.4.sp,
        textAlign = align,
        maxLines = 2,
        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 1f), 6f)),
        modifier = modifier.graphicsLayer { alpha = whisper.alpha.value },
    )
}

/**
 * A jewel at [center] (screen pixels of the enclosing full-size box) with its whisper above it (below it
 * when there is no room), kept inside the box's width.
 */
@Composable
fun JewelAt(state: AppState, center: Offset, radiusPx: Float, metal: Metal, boxW: Float, topLimit: Float) {
    val dens = LocalDensity.current
    val whisper = remember { Whisper() }
    val half = with(dens) { 22.dp.toPx() }
    val rDp = with(dens) { radiusPx.toDp() }
    Box(Modifier.fillMaxSize()) {
        JewelLight(
            state, metal, rDp, whisper,
            Modifier.offset { IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt()) },
        )
        val gap = with(dens) { 30.dp.toPx() }
        val above = center.y - gap - with(dens) { 16.dp.toPx() } > topLimit
        val y = if (above) center.y - gap - with(dens) { 10.dp.toPx() } else center.y + half
        val left = center.x < boxW * 0.6f
        val edge = with(dens) { 14.dp.toPx() }
        Box(Modifier.fillMaxWidth().offset { IntOffset(0, y.roundToInt()) }) {
            if (left) {
                val start = with(dens) { max(edge, min(center.x - half * 0.6f, boxW * 0.5f)).toDp() }
                WhisperText(whisper, Modifier.align(Alignment.TopStart).padding(start = start, end = 14.dp))
            } else {
                val end = with(dens) { max(edge, min(boxW - center.x - half * 0.6f, boxW * 0.5f)).toDp() }
                WhisperText(whisper, Modifier.align(Alignment.TopEnd).padding(start = 14.dp, end = end), TextAlign.End)
            }
        }
    }
}

// ---------------------------------------------------------------- Lamp: the dimmed room

/** Where the lamp, its record and its light pool are, in the layer's pixels. */
data class DimScene(
    val lamp: Offset?,
    val lampR: Float,
    val record: Offset,
    val recRx: Float,
    val recRy: Float,
    val topDown: Boolean = false,
) {
    companion object {
        fun of(geo: RoomGeo, topDown: Boolean = false): DimScene = DimScene(geo.lamp, geo.lampR, geo.center, geo.recRx, geo.recRy, topDown)
    }
}

/** Pre-seeded dust motes; their drift is a smooth function of time, so drawing allocates nothing. */
private class Motes(n: Int) {
    val u = FloatArray(n)
    val v = FloatArray(n)
    val p = FloatArray(n * 4)
    val f = FloatArray(n * 4)
    val r = FloatArray(n)
    val a = FloatArray(n)

    init {
        val rnd = java.util.Random(0x0DE1L)
        for (i in 0 until n) {
            u[i] = 0.12f + 0.8f * rnd.nextFloat()
            v[i] = -0.85f + 1.7f * rnd.nextFloat()
            for (k in 0 until 4) {
                p[i * 4 + k] = rnd.nextFloat() * 6.283f
                f[i * 4 + k] = 0.05f + 0.16f * rnd.nextFloat()
            }
            r[i] = 0.5f + 0.5f * rnd.nextFloat()
            a[i] = 0.22f + 0.22f * rnd.nextFloat()
        }
    }
}

/**
 * "Lights down", drawn over a scene: the room darkens to about 18% in its far corners while a soft,
 * slightly warm elliptical pool of light below the lamp keeps the deck and the tabletop lit; the bulb gets
 * a slowly breathing halo (±6% over about 6 s); a few dust motes drift inside the light cone and small
 * glints travel along the record's grooves as it turns. Everything follows [DeckMotion.dim] (900 ms in,
 * 600 ms out). With [reduceMotion] the dim is static and nothing moves. Brushes, paths and motes are built
 * once per size and light colour; a frame allocates nothing.
 */
@Composable
fun LampDimLayer(motion: DeckMotion, scene: DimScene, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val motes = remember { Motes(14) }
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val warm = motion.warmth
                val rec = scene.record
                val lamp = scene.lamp ?: Offset(w * 0.16f, h * 0.18f)
                val lampR = if (scene.lamp != null) scene.lampR else 28.dp.toPx()
                val follow = if (scene.topDown) 0.7f else 0.5f
                val pc = Offset(lamp.x + (rec.x - lamp.x) * follow, lamp.y + (rec.y - lamp.y) * 0.95f)
                val prx = max(scene.recRx * 1.2f, w * 0.52f)
                val pry = prx * if (scene.topDown) 0.86f else 0.6f
                val squash = (pry / prx).coerceIn(0.2f, 1f)
                val bounds = Rect(Offset.Zero, size)
                val layer = Paint()
                val pool = Brush.radialGradient(
                    0f to Color.Black.copy(alpha = 0.93f),
                    0.3f to Color.Black.copy(alpha = 0.74f),
                    0.6f to Color.Black.copy(alpha = 0.40f),
                    0.85f to Color.Black.copy(alpha = 0.12f),
                    1f to Color.Transparent,
                    center = pc,
                    radius = prx,
                )
                val tint = Brush.radialGradient(
                    0f to warm.copy(alpha = 0.20f),
                    0.55f to warm.copy(alpha = 0.07f),
                    1f to Color.Transparent,
                    center = pc,
                    radius = prx,
                )
                val haloR = max(lampR * 1.5f, 26.dp.toPx())
                val halo = Brush.radialGradient(
                    0f to warm.copy(alpha = 0.75f),
                    0.25f to warm.copy(alpha = 0.32f),
                    1f to Color.Transparent,
                    center = lamp,
                    radius = haloR,
                )
                // The cone from the lamp to the pool, for the motes.
                val axX = pc.x - lamp.x
                val axY = pc.y - lamp.y
                val axL = hypot(axX, axY).coerceAtLeast(1f)
                val nX = -axY / axL
                val nY = axX / axL
                val coneEnd = prx * 0.75f
                val moteBase = 0.55f.dp.toPx()
                val glint = Stroke(max(1f, 1.3f.dp.toPx()), cap = StrokeCap.Round)
                val recSquash = (scene.recRy / scene.recRx.coerceAtLeast(1f)).coerceIn(0.1f, 1f)
                val glintR = floatArrayOf(0.56f, 0.73f, 0.88f)
                val glintA = floatArrayOf(18f, 148f, 262f)
                onDrawBehind {
                    val d = motion.dim
                    if (d <= 0.002f) return@onDrawBehind
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(bounds, layer)
                        drawRect(Color.Black.copy(alpha = 0.82f * d))
                        withTransform({ scale(1f, squash, pc) }) {
                            drawCircle(pool, prx, pc, alpha = d, blendMode = BlendMode.DstOut)
                        }
                        canvas.restore()
                    }
                    withTransform({ scale(1f, squash, pc) }) {
                        drawCircle(tint, prx, pc, alpha = d, blendMode = BlendMode.Screen)
                    }
                    val t = if (reduceMotion) 0f else motion.time
                    val breathe = if (reduceMotion) 1f else 1f + 0.06f * sin(t * (2f * PI.toFloat() / 6f))
                    drawCircle(halo, haloR, lamp, alpha = (d * 0.85f * breathe).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    if (reduceMotion) return@onDrawBehind
                    // Glints riding the grooves; they turn with the record.
                    val spin = motion.velocity / 200f
                    if (spin > 0.05f) {
                        withTransform({ scale(1f, recSquash, rec) }) {
                            for (k in 0 until 3) {
                                val rr = scene.recRx * glintR[k]
                                drawArc(
                                    warm.copy(alpha = 0.55f), motion.rotation + glintA[k], 7f, false,
                                    Offset(rec.x - rr, rec.y - rr), Size(rr * 2f, rr * 2f),
                                    alpha = (d * spin.coerceAtMost(1f) * 0.8f).coerceIn(0f, 1f),
                                    style = glint,
                                    blendMode = BlendMode.Screen,
                                )
                            }
                        }
                    }
                    // Dust motes drifting in the light cone, fading towards its edges.
                    for (i in motes.u.indices) {
                        val q = i * 4
                        val uu = (motes.u[i] + 0.07f * sin(t * motes.f[q] + motes.p[q]) + 0.035f * sin(t * motes.f[q + 1] * 2.3f + motes.p[q + 1])).coerceIn(0.05f, 0.98f)
                        val vv = (motes.v[i] + 0.16f * sin(t * motes.f[q + 2] + motes.p[q + 2]) + 0.07f * sin(t * motes.f[q + 3] * 2.7f + motes.p[q + 3])).coerceIn(-1f, 1f)
                        val half = (lampR * 0.35f + coneEnd * uu) * 0.5f
                        val x = lamp.x + axX * uu + nX * vv * half
                        val y = lamp.y + axY * uu + nY * vv * half
                        val edge = (1f - vv * vv) * sin(PI.toFloat() * uu)
                        val a = motes.a[i] * edge * d
                        if (a > 0.01f) drawCircle(warm, moteBase * (1f + motes.r[i]), Offset(x, y), alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    }
                }
            },
    )
}

// ---------------------------------------------------------------- Lyrics overlay

/** What the overlay shows: the lyrics (or none), whether they are still loading, and the online search. */
class LyricsFeed(val lyrics: Lyrics?, val loading: Boolean, val onSearch: (() -> Unit)?)

/** 0..1: the scene dims in about 450 ms (ease) when the lyrics open, and back in about 400 ms. */
@Composable
fun rememberLyricsReveal(open: Boolean): Animatable<Float, AnimationVector1D> {
    val a = remember { Animatable(if (open) 1f else 0f) }
    LaunchedEffect(open) {
        a.animateTo(if (open) 1f else 0f, tween(if (open) 450 else 400, easing = FastOutSlowInEasing))
    }
    return a
}

/**
 * The lyrics, centred in the area this composable fills: elegant serif lines, the current one larger in
 * the theme's accentBright with a very soft glow, the others smaller and fading with their distance. Synced
 * lyrics keep the current line centred and a tap on a line seeks there; plain lyrics scroll by hand. With
 * none: one quiet italic line and, when online lyrics are allowed, a small "Search online".
 */
@Composable
fun LyricsOverlay(state: AppState, feed: LyricsFeed, reveal: Animatable<Float, AnimationVector1D>, modifier: Modifier = Modifier) {
    val ui = state.ui
    val shown by remember { derivedStateOf { reveal.value > 0.003f } }
    if (!ui.lyricsOpen && !shown) return
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    val motion = state.motion
    val lyrics = feed.lyrics
    // The lines arrive one after another over about 600 ms, the current line first.
    val appear = remember { Animatable(0f) }
    LaunchedEffect(ui.lyricsOpen, lyrics) {
        if (ui.lyricsOpen) {
            appear.snapTo(0f)
            appear.animateTo(1f, tween(600, easing = LinearOutSlowInEasing))
        }
    }
    if (lyrics == null || lyrics.lines.isEmpty()) {
        NoLyrics(state, feed, reveal, appear, modifier)
        return
    }
    BoxWithConstraints(modifier) {
        val boxH = maxHeight
        val listState = rememberLazyListState()
        val current by remember(lyrics) { derivedStateOf { lyrics.indexAt(motion.positionMs) } }
        val synced = lyrics.synced
        val lineH = 40.dp
        val padTop = ((boxH - lineH) / 2f).coerceAtLeast(0.dp)
        LaunchedEffect(lyrics, ui.lyricsOpen) {
            if (synced && ui.lyricsOpen && current >= 0) listState.scrollToItem(current)
        }
        LaunchedEffect(current) {
            if (synced && current >= 0 && !listState.isScrollInProgress) listState.animateScrollToItem(current)
        }
        val seek by rememberUpdatedState<(Long) -> Unit>({ ms -> state.seekTo(ms) })
        LazyColumn(
            Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value },
            state = listState,
            contentPadding = PaddingValues(top = if (synced) padTop else 8.dp, bottom = if (synced) boxH / 2f else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(lyrics.lines) { i, line ->
                val dist = if (synced && current >= 0) abs(i - current) else if (synced) i + 1 else 2
                val active = synced && i == current
                val k by animateFloatAsState(if (active) 1f else 0f, tween(380), label = "lyric")
                val baseA = if (synced) max(0.22f, 0.78f - 0.14f * dist) else 0.84f
                val delayFrac = min(dist, 4) * 0.1f
                val glow = skin.accentBright.copy(alpha = 0.5f * k)
                Text(
                    line.text.ifEmpty { "♪" },
                    color = lerp(pal.sheetText.copy(alpha = baseA), skin.accentBright, k),
                    fontFamily = skin.display,
                    fontSize = (19f + 6f * k).sp,
                    lineHeight = (26f + 6f * k).sp,
                    letterSpacing = 0.4.sp,
                    textAlign = TextAlign.Center,
                    style = TextStyle(shadow = Shadow(glow, Offset.Zero, 22f * k + 0.01f)),
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .graphicsLayer {
                            val p = ((appear.value - delayFrac) / 0.6f).coerceIn(0f, 1f)
                            alpha = p
                            translationY = (1f - p) * 10.dp.toPx()
                        }
                        .then(if (synced) Modifier.tap { seek(line.timeMs) } else Modifier)
                        .padding(horizontal = 26.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/** The quiet line shown when a song has no lyrics, with "Search online" when online lyrics are allowed. */
@Composable
private fun NoLyrics(
    state: AppState,
    feed: LyricsFeed,
    reveal: Animatable<Float, AnimationVector1D>,
    appear: Animatable<Float, AnimationVector1D>,
    modifier: Modifier,
) {
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    Column(
        modifier.graphicsLayer { alpha = reveal.value * appear.value },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            if (feed.loading) "Looking for the words…" else "No lyrics for this song",
            color = pal.sheetText.copy(alpha = 0.72f),
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
        val search = feed.onSearch
        if (!feed.loading && search != null && Prefs.lyricsOnline && state.current != null) {
            Spacer(Modifier.height(14.dp))
            Text(
                "Search online",
                color = pal.sheetAccent.copy(alpha = 0.9f),
                fontFamily = skin.body,
                fontSize = 12.sp,
                letterSpacing = 1.6.sp,
                modifier = Modifier.tap { search() }.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}
