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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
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
import androidx.compose.ui.text.style.TextOverflow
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
import com.ondelune.player.skin.NightPool
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.SkinSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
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

/**
 * The pilot light's qualities of light (v0.6.1), never traffic-light colours: a cool moonlight for pure
 * Direct, a warm lamplight for Android, and a warm light with a slow pearly shimmer for Android + Samsung sound.
 */
// v1.0.14: the crescent's three lights: sparkling platinum (pure Direct), aqua (Android), emerald (Android +
// Samsung sound). The names are kept for the output panel.
// v1.0.18: molten gold with its sparkling star for bit-perfect Pure Direct; a clear white light for every other path
// (the phone's speaker, Android, Android + Samsung effects).
val PilotMoonlight = Color(0xFFF5C451)
val PilotLamplight = Color(0xFFF4F6FA)
// v1.0.17: two lights only. Samsung sound is no longer told apart: it shares Android's aqua.
val PilotShimmer = PilotLamplight

/** The whisper line beside the pilot light, built only from what AudioBus, DirectEngine and StudioInfo already know. */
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

// ---------------------------------------------------------------- Pilot light

/** The whisper beside the pilot light: its text and a fade; a tap shows it for three seconds. */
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
 * The pilot light's object for a skin: its skin.json "pilot" (a style or a skin id) or its id. Unknown skins
 * get the modern pinhole in their own metal and palette.
 */
fun pilotStyle(spec: SkinSpec): String = "crescent" // v1.0.14: every room's pilot light is the crescent cut beside the engraving

/** The pre-1.0.14 per-room pilot objects (kept for reference; no longer used). */
@Suppress("unused")
fun legacyPilotStyle(spec: SkinSpec): String = when (spec.pilot ?: spec.id) {
    "midnight", "moon" -> "moon"
    "studio", "recording" -> "recording"
    "gramophone", "caged" -> "caged"
    "salon", "shanghai", "crystal" -> "crystal"
    "kissa", "valve" -> "valve"
    "study", "bakelite" -> "bakelite"
    "noir", "slit" -> "slit"
    else -> "pinhole"
}

/** The visible size of a pilot light on a plate: it scales with the plate, kept between 12 and 16 dp. */
fun pilotSizePx(rFraction: Float, plateW: Float, density: Float): Float =
    (rFraction * plateW * 3.4f).coerceIn(12f * density, 16f * density)

/**
 * A small, theme-native pilot light drawn entirely with gradients, centred in a 44 dp touch target:
 * a moon-phase window in brass (midnight), a pinhole behind frosted acrylic (modern and unknown skins), a
 * brass recording lamp with a visible filament (studio), a caged brass lamp (gramophone), a cut-crystal
 * octagon in a stepped Deco bezel (salon), a glowing valve lying on the plinth (kissa), a green enamel lamp
 * in bakelite (study) or a hairline slit cut into steel (noir). The sound path shows in the light's quality:
 * crisp moonlight with a fine glint (pure Direct), soft lamplight (Android), lamplight with a slow ±7%
 * shimmer over about 5 s and a pearly edge (Android + Samsung sound); about 35% when paused. Materials with
 * their own colour (the moon, the green glass, the orange filament) keep it and take on the light inside.
 * At night the object is tinted with the room. Tap for the whisper, hold for the output panel.
 */
@Composable
fun PilotLight(state: AppState, visible: Dp, whisper: Whisper, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val spec = skin.spec
    val style = remember(spec.id, spec.pilot) { pilotStyle(spec) }
    val status by AudioBus.status.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // v0.9.5 T4: an unplug ("Switching to Android audio") shows as this whisper, never as an error.
    val gentle by DirectEngine.gentleNote.collectAsState()
    LaunchedEffect(gentle?.id) {
        val g = gentle
        if (g != null && android.os.SystemClock.elapsedRealtime() - g.at < 4000L) {
            runCatching { whisper.show(scope, g.text) }
        }
    }
    val direct = status.path == OutputPath.DIRECT
    val target = when {
        direct -> PilotMoonlight
        samsung -> PilotShimmer
        else -> PilotLamplight
    }
    val col by animateColorAsState(target, tween(700), label = "pilot")
    val lit by animateFloatAsState(if (state.now.isPlaying) 1f else 0.35f, tween(900), label = "pilotLit")
    val crisp by animateFloatAsState(if (direct) 1f else 0f, tween(700), label = "pilotCrisp")
    val pearl by animateFloatAsState(0f, tween(700), label = "pilotPearl") // v1.0.17: no separate Samsung shimmer
    val ui = state.ui
    val motion = state.motion
    val layer = remember { Paint() }
    Spacer(
        modifier
            .size(44.dp)
            // The easter egg darkens the room; the pilot light fades with it.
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
            }
            .drawWithCache {
                val look = PilotLook(style, Offset(size.width / 2f, size.height / 2f), visible.toPx(), col, metalFor(spec.arm.style), spec.palette, density)
                onDrawBehind {
                    val sh = pearl
                    val shimmer = if (sh > 0.01f) 1f + 0.07f * sh * sin(motion.time * (2f * PI.toFloat() / 5f)) else 1f
                    val glow = (lit * shimmer).coerceIn(0f, 1.1f)
                    look.halo(this, glow)
                    val d = motion.dim
                    val tinted = d > 0.002f
                    if (tinted) drawIntoCanvas { it.saveLayer(look.bounds, layer) }
                    // The crescent's platinum sparkles: its glint breathes over about 2.6 s.
                    val tw = if (style == "crescent") 0.6f + 0.4f * sin(motion.time * (2f * PI.toFloat() / 2.6f)) else 1f
                    look.body(this, glow, lit, crisp * tw, sh, molten = crisp, t = motion.time)
                    if (tinted) {
                        drawRect(lerp(Color.White, NIGHT_TINT, d), blendMode = BlendMode.Modulate)
                        drawIntoCanvas { it.restore() }
                    }
                }
            },
    )
}

/** Brushes and paths of one pilot light for one size and light colour, built once (never per frame). */
private class PilotLook(
    private val style: String,
    private val c: Offset,
    s: Float,
    private val col: Color,
    skinMetal: Metal,
    pal: Palette,
    density: Float,
) {
    private val r = s / 2f
    private val hair = max(0.6f, 0.5f * density)
    val bounds = Rect(c, s * 1.2f)
    private val metal: Metal = when (style) {
        "recording", "caged" -> metalFor("brass")
        "crystal" -> metalFor("gold")
        "slit" -> metalFor("steel")
        else -> skinMetal
    }
    private val bright = lerp(col, Color.White, 0.6f)
    private val haloBrush = Brush.radialGradient(
        0f to col.copy(alpha = 0.30f), 0.4f to col.copy(alpha = 0.09f), 1f to Color.Transparent,
        center = c, radius = r * 2.6f,
    )
    private val bezel = Brush.sweepGradient(listOf(metal.mid, metal.light, metal.dark, metal.mid, metal.spec, metal.mid), c)
    private val pearlRing = Brush.sweepGradient(
        listOf(Color(0xFFFFE6EE), Color(0xFFE6F0FF), Color(0xFFFFF4DC), Color(0xFFE4F6EE), Color(0xFFFFE6EE)), c,
    )
    private val ringStroke = Stroke(max(hair, r * 0.07f))
    private val hairStroke = Stroke(hair)
    private val thinStroke = Stroke(max(hair, r * 0.05f), cap = StrokeCap.Round)
    private val cageStroke = Stroke(max(hair, r * 0.06f))
    private val cageStrokeThin = Stroke(max(hair, r * 0.05f))

    // midnight: the moon in its window
    private val moonR = r * 0.5f
    private val moonCream = Color(0xFFF3ECD9)
    private val window = Brush.radialGradient(listOf(Color(0xFF1C2C58), Color(0xFF070B1A)), c - Offset(r * 0.2f, r * 0.2f), r * 0.9f)
    private val moonFill = run {
        val m = lerp(moonCream, col, 0.35f)
        Brush.radialGradient(
            0f to lerp(m, Color.White, 0.35f), 0.65f to m, 1f to m.shade(0.74f),
            center = c - Offset(moonR * 0.2f, moonR * 0.25f), radius = moonR * 1.15f,
        )
    }
    private val moonPath = Path().apply { addOval(Rect(c, moonR)) }

    // v1.0.14 crescent: a disc less an offset disc, its horns to the right.
    private val cresR = r * 0.8f
    private val crescent = Path().apply {
        op(
            Path().apply { addOval(Rect(c, cresR)) },
            Path().apply { addOval(Rect(c + Offset(cresR * 0.42f, -cresR * 0.18f), cresR * 0.86f)) },
            PathOperation.Difference,
        )
    }
    private val crescentFill = Brush.radialGradient(
        0f to lerp(col, Color.White, 0.55f), 0.6f to col, 1f to col.shade(0.7f),
        center = c - Offset(cresR * 0.5f, 0f), radius = cresR * 1.4f,
    )
    private val slotStroke = Stroke(max(hair, cresR * 0.16f))
    // v1.0.19: molten gold, lit from the top left: a white-hot edge, rich gold, deep amber in the hollow.
    private val goldCast = Brush.linearGradient(
        0f to Color(0xFFFFF7D6), 0.16f to Color(0xFFFFDC6E), 0.42f to Color(0xFFF0B32E),
        0.68f to Color(0xFFB8731A), 1f to Color(0xFF5C3307),
        start = c - Offset(cresR, cresR), end = c + Offset(cresR * 0.7f, cresR),
    )
    // The bevel's two bands: the crescent less itself nudged down-right (its lit top-left lip) and less itself
    // nudged up-left (the amber shadow on its lower-right inner edge), each softened.
    private val lipBand = Path().apply {
        op(crescent, Path().apply { addPath(crescent, Offset(cresR * 0.10f, cresR * 0.12f)) }, PathOperation.Difference)
    }.asAndroidPath()
    private val shadeBand = Path().apply {
        op(crescent, Path().apply { addPath(crescent, Offset(-cresR * 0.16f, -cresR * 0.18f)) }, PathOperation.Difference)
    }.asAndroidPath()
    private val lipPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFF3C8.toInt()
        maskFilter = android.graphics.BlurMaskFilter(max(0.6f, cresR * 0.05f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val shadePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3A1D04.toInt()
        maskFilter = android.graphics.BlurMaskFilter(max(0.6f, cresR * 0.08f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val hotR = cresR * 0.55f
    private val hotGlint = Brush.radialGradient(
        0f to Color.White.copy(alpha = 0.9f), 0.35f to Color(0xFFFFE9A8).copy(alpha = 0.45f), 1f to Color.Transparent,
        center = Offset.Zero, radius = hotR,
    )
    // v1.0.16: the glow follows the crescent's own shape (never a round bulb): a tight bloom and a soft spill.
    private val cresNative = crescent.asAndroidPath()
    private val bloomPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = col.toArgb()
        maskFilter = android.graphics.BlurMaskFilter(max(1f, cresR * 0.35f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val spillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = col.toArgb()
        maskFilter = android.graphics.BlurMaskFilter(max(1.5f, cresR * 0.9f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    // The logo's four-point star beside the horns: pure Direct's platinum sparkle.
    private val starAt = c + Offset(cresR * 0.95f, -cresR * 0.95f)
    private val starR = max(hair * 2.2f, cresR * 0.42f)
    private val star = Path().apply {
        val w = starR * 0.22f
        moveTo(starAt.x, starAt.y - starR)
        lineTo(starAt.x + w, starAt.y - w); lineTo(starAt.x + starR, starAt.y); lineTo(starAt.x + w, starAt.y + w)
        lineTo(starAt.x, starAt.y + starR); lineTo(starAt.x - w, starAt.y + w); lineTo(starAt.x - starR, starAt.y)
        lineTo(starAt.x - w, starAt.y - w); close()
    }

    // modern (and unknown skins): frosted acrylic and a diffused pinhole
    private val frost = Brush.radialGradient(
        listOf(lerp(Color(0xFFF0F3F7), pal.accent, 0.15f), lerp(Color(0xFFB9C0C8), pal.background, 0.2f), Color(0xFF7D858E)),
        c - Offset(r * 0.15f, r * 0.2f), r * 0.95f,
    )
    private val pinDot = Brush.radialGradient(
        0f to col, 0.22f to col.copy(alpha = 0.8f), 0.55f to col.copy(alpha = 0.2f), 1f to Color.Transparent,
        center = c, radius = r * 0.8f,
    )

    // studio: a domed lens with a fine filament
    private val lens = Brush.radialGradient(
        0f to lerp(col, Color.White, 0.45f), 0.55f to col.shade(0.86f), 1f to col.shade(0.32f),
        center = c - Offset(r * 0.2f, r * 0.22f), radius = r * 0.9f,
    )
    private val filament = Path().apply {
        val y = c.y + r * 0.05f
        moveTo(c.x - r * 0.36f, y)
        for (i in 1..6) {
            val x = c.x - r * 0.36f + r * 0.72f * i / 6f
            lineTo(x, y + (if (i % 2 == 1) -r * 0.12f else r * 0.12f) * (if (i == 6) 0f else 1f))
        }
    }

    // gramophone: a bulb in a brass cage
    private val bulbRect = Rect(c.x - r * 0.5f, c.y - r * 0.74f, c.x + r * 0.5f, c.y + r * 0.42f)
    private val bulb = Brush.radialGradient(
        0f to lerp(col, Color.White, 0.55f), 0.6f to col, 1f to col.shade(0.5f),
        center = c - Offset(0f, r * 0.2f), radius = r * 0.75f,
    )
    private val cap = Brush.verticalGradient(listOf(metal.light, metal.mid, metal.dark), c.y + r * 0.36f, c.y + r * 0.74f)

    // salon: a cut-crystal octagon in a stepped Deco bezel
    private val octOuter = octagon(c, r)
    private val octStep = octagon(c, r * 0.86f)
    private val octFrame = octagon(c, r * 0.74f)
    private val octGem = octagon(c, r * 0.62f)
    private val octTable = octagon(c, r * 0.3f)
    private val facets = Path().apply {
        for (k in 0 until 8 step 2) {
            val a0 = (PI / 8 + k * PI / 4).toFloat()
            val a1 = (PI / 8 + (k + 1) * PI / 4).toFloat()
            moveTo(c.x, c.y)
            lineTo(c.x + r * 0.62f * cos(a0), c.y + r * 0.62f * sin(a0))
            lineTo(c.x + r * 0.62f * cos(a1), c.y + r * 0.62f * sin(a1))
            close()
        }
    }
    private val gold = Brush.linearGradient(listOf(metal.spec, metal.light, metal.mid, metal.dark), c - Offset(r, r), c + Offset(r, r))
    private val gem = Brush.radialGradient(
        0f to lerp(col, Color.White, 0.6f), 0.5f to col, 1f to col.shade(0.45f),
        center = c - Offset(r * 0.12f, r * 0.15f), radius = r * 0.7f,
    )

    // kissa: a valve lying on its side, with an orange filament
    private val tubeW = s * 1.2f
    private val tubeH = s * 0.56f
    private val tube = Rect(c.x - tubeW / 2f + tubeW * 0.16f, c.y - tubeH / 2f, c.x + tubeW / 2f, c.y + tubeH / 2f)
    private val tubeBase = Rect(c.x - tubeW / 2f, c.y - tubeH * 0.36f, c.x - tubeW / 2f + tubeW * 0.2f, c.y + tubeH * 0.36f)
    private val fil = lerp(Color(0xFFFF7A1E), col, 0.3f)
    private val tubeGlow = Brush.radialGradient(
        0f to lerp(fil, Color.White, 0.35f), 0.3f to fil.copy(alpha = 0.85f), 1f to Color.Transparent,
        center = tube.center, radius = tube.width * 0.5f,
    )
    private val glass = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.16f), 0.45f to Color.White.copy(alpha = 0.03f), 1f to Color.White.copy(alpha = 0.08f),
        startY = tube.top, endY = tube.bottom,
    )
    private val tubeCorner = CornerRadius(tubeH / 2f)
    private val getter = Brush.linearGradient(listOf(Color(0xFFE6E8EC), Color(0xFF6E7278)), Offset(tube.right - tubeW * 0.2f, tube.top), Offset(tube.right, tube.top + tubeH * 0.3f))
    private val bakeliteCap = Brush.verticalGradient(listOf(Color(0xFF3A2A1E), Color(0xFF0D0806)), tubeBase.top, tubeBase.bottom)

    // study: domed green glass in a black bakelite ring
    private val green = Color(0xFF2E9A5A)
    private val bakelite = Brush.radialGradient(listOf(Color(0xFF3A322C), Color(0xFF15100D), Color(0xFF050403)), c - Offset(r * 0.25f, r * 0.3f), r * 1.15f)
    private val greenLit = run {
        val g = lerp(green, col, 0.28f)
        Brush.radialGradient(
            0f to lerp(g, Color.White, 0.4f), 0.6f to g, 1f to green.shade(0.32f),
            center = c - Offset(r * 0.18f, r * 0.2f), radius = r * 0.78f,
        )
    }
    private val greenWhite = Brush.radialGradient(
        listOf(lerp(green, PilotMoonlight, 0.75f), Color.Transparent),
        c - Offset(r * 0.1f, r * 0.12f), r * 0.5f,
    )

    // noir: a hairline slit cut into steel
    private val slitL = s * 0.72f
    private val slitH = max(hair * 1.6f, s * 0.085f)
    private val slit = Rect(c.x - slitL / 2f, c.y - slitH / 2f, c.x + slitL / 2f, c.y + slitH / 2f)
    private val slitLight = Brush.horizontalGradient(
        0f to Color.Transparent, 0.12f to lerp(col, Color.White, 0.35f), 0.88f to lerp(col, Color.White, 0.35f), 1f to Color.Transparent,
        startX = slit.left, endX = slit.right,
    )
    private val spill = Brush.radialGradient(
        0f to col.copy(alpha = 0.42f), 0.35f to col.copy(alpha = 0.14f), 1f to Color.Transparent,
        center = c, radius = slitL * 0.85f,
    )

    fun halo(scope: DrawScope, glow: Float) {
        with(scope) {
            if (style == "slit") {
                withTransform({ scale(1f, 0.3f, c) }) { drawCircle(spill, slitL * 0.85f, c, alpha = glow.coerceIn(0f, 1f)) }
            } else if (style == "crescent") {
                val a = glow.coerceIn(0f, 1f)
                drawIntoCanvas {
                    spillPaint.alpha = (255f * 0.45f * a).toInt().coerceIn(0, 255)
                    it.nativeCanvas.drawPath(cresNative, spillPaint)
                    bloomPaint.alpha = (255f * 0.8f * a).toInt().coerceIn(0, 255)
                    it.nativeCanvas.drawPath(cresNative, bloomPaint)
                }
            } else {
                drawCircle(haloBrush, r * 2.6f, c, alpha = (0.85f * glow).coerceIn(0f, 1f))
            }
            Unit
        }
    }

    fun body(scope: DrawScope, glow: Float, lit: Float, crisp: Float, pearl: Float, molten: Float = 0f, t: Float = 0f) {
        with(scope) {
            moltenAmt = molten.coerceIn(0f, 1f)
            flowT = t
            drawBody(glow.coerceIn(0f, 1f), lit, crisp, pearl)
        }
    }

    // v1.0.19: Pure Direct's crescent is cast in molten gold (how much of it shows, and the slow flow's clock).
    private var moltenAmt = 0f
    private var flowT = 0f

    private fun DrawScope.drawBody(g: Float, lit: Float, crisp: Float, pearl: Float) {
        when (style) {
            "crescent" -> {
                // A crescent slot laser-cut into the plinth, lit from behind: a dark cut edge, the light inside it.
                drawPath(crescent, Color.Black.copy(alpha = 0.5f), style = slotStroke)
                drawPath(crescent, crescentFill, alpha = (0.3f + 0.7f * g).coerceIn(0f, 1f))
                val mg = moltenAmt * (0.45f + 0.55f * g).coerceIn(0f, 1f)
                if (mg > 0.01f) {
                    // v1.0.19 Pure Direct: cast molten gold with depth. A bevel (bright top-left lip, amber shadow
                    // bottom-right inside the cut) and a white-hot glint that drifts slowly along the outer curve.
                    drawPath(crescent, goldCast, alpha = mg)
                    clipPath(crescent) {
                        drawIntoCanvas {
                            shadePaint.alpha = (255f * 0.55f * mg).toInt().coerceIn(0, 255)
                            it.nativeCanvas.drawPath(shadeBand, shadePaint)
                            lipPaint.alpha = (255f * 0.8f * mg).toInt().coerceIn(0, 255)
                            it.nativeCanvas.drawPath(lipBand, lipPaint)
                        }
                        val a = (PI.toFloat() * (1.08f + 0.22f * sin(flowT * (2f * PI.toFloat() / 4.5f))))
                        val hp = c + Offset(cos(a) * cresR * 0.72f, sin(a) * cresR * 0.72f)
                        translate(hp.x, hp.y) { drawCircle(hotGlint, hotR, Offset.Zero, alpha = mg, blendMode = BlendMode.Screen) }
                    }
                }
                drawPath(crescent, bright.copy(alpha = (0.25f * g * (1f - 0.6f * moltenAmt)).coerceIn(0f, 1f)), style = hairStroke)
                // Pure Direct: the logo's star sparkles beside the horns (crisp carries the 2.6 s twinkle).
                val sa = (crisp * lit).coerceIn(0f, 1f)
                if (sa > 0.01f) {
                    drawCircle(bright.copy(alpha = 0.35f * sa), starR * 0.55f, starAt)
                    // v1.0.18: a warm gold-white star with a hairline shadow, so it still reads on white marble.
                    drawPath(star, Color.Black.copy(alpha = 0.35f * sa), style = hairStroke)
                    drawPath(star, Color(0xFFFFF3C4).copy(alpha = 0.95f * sa))
                }
                return
            }
            "moon" -> {
                drawCircle(Color.Black.copy(alpha = 0.45f), r * 1.02f, c + Offset(r * 0.08f, r * 0.18f))
                drawCircle(bezel, r, c)
                drawCircle(metal.dark, r * 0.8f, c)
                drawCircle(window, r * 0.76f, c)
                drawCircle(moonFill, moonR, c, alpha = 0.25f + 0.75f * g)
                drawCircle(moonCream.shade(0.7f).copy(alpha = 0.35f * g), moonR * 0.17f, c + Offset(-moonR * 0.28f, -moonR * 0.08f))
                drawCircle(moonCream.shade(0.7f).copy(alpha = 0.3f * g), moonR * 0.11f, c + Offset(-moonR * 0.02f, moonR * 0.34f))
                drawCircle(moonCream.shade(0.7f).copy(alpha = 0.25f * g), moonR * 0.08f, c + Offset(-moonR * 0.4f, moonR * 0.3f))
                // The crescent's shadow: the night sky slides over the moon's right side.
                clipPath(moonPath) { drawCircle(Color(0xFF0A1226).copy(alpha = 0.8f), moonR * 0.9f, c + Offset(moonR * 0.52f, -moonR * 0.12f)) }
                drawOval(Color.White.copy(alpha = 0.28f), Offset(c.x - r * 0.56f, c.y - r * 0.64f), Size(r * 0.6f, r * 0.34f))
                drawCircle(Color.White.copy(alpha = 0.14f), r * 0.76f, c, style = hairStroke)
                glint(c + Offset(-moonR * 0.32f, -moonR * 0.36f), r * 0.5f, crisp * lit)
            }
            "recording" -> {
                drawCircle(Color.Black.copy(alpha = 0.45f), r * 1.02f, c + Offset(r * 0.08f, r * 0.18f))
                drawCircle(bezel, r, c)
                drawCircle(metal.dark, r * 0.78f, c)
                drawCircle(Color(0xFF1A120A), r * 0.72f, c)
                drawCircle(lens, r * 0.72f, c, alpha = 0.3f + 0.7f * g)
                drawPath(filament, bright.copy(alpha = (0.35f + 0.65f * g).coerceIn(0f, 1f)), style = thinStroke)
                drawLine(Color(0xFF6B5A45).copy(alpha = 0.8f), Offset(c.x - r * 0.36f, c.y + r * 0.05f), Offset(c.x - r * 0.3f, c.y + r * 0.6f), hair)
                drawLine(Color(0xFF6B5A45).copy(alpha = 0.8f), Offset(c.x + r * 0.36f, c.y + r * 0.05f), Offset(c.x + r * 0.3f, c.y + r * 0.6f), hair)
                drawOval(Color.White.copy(alpha = 0.42f), Offset(c.x - r * 0.48f, c.y - r * 0.56f), Size(r * 0.5f, r * 0.28f))
                drawCircle(Color.White.copy(alpha = 0.16f), r * 0.72f, c, style = hairStroke)
                glint(c + Offset(-r * 0.1f, -r * 0.05f), r * 0.45f, crisp * lit)
            }
            "caged" -> {
                drawOval(Color(0xFF1A1006), bulbRect.topLeft, bulbRect.size)
                drawOval(bulb, bulbRect.topLeft, bulbRect.size, alpha = 0.3f + 0.7f * g)
                drawLine(bright.copy(alpha = g), Offset(c.x - r * 0.14f, c.y - r * 0.12f), Offset(c.x + r * 0.14f, c.y - r * 0.12f), max(hair, r * 0.06f), StrokeCap.Round)
                drawRoundRect(cap, Offset(c.x - r * 0.42f, c.y + r * 0.36f), Size(r * 0.84f, r * 0.38f), CornerRadius(r * 0.08f))
                // Three thin brass bars: the middle one and the two halves of a meridian.
                drawLine(metal.light, Offset(c.x, c.y - r * 0.84f), Offset(c.x, c.y + r * 0.38f), max(hair, r * 0.06f))
                drawOval(metal.mid, Offset(c.x - r * 0.4f, c.y - r * 0.84f), Size(r * 0.8f, r * 1.22f), style = cageStroke)
                drawOval(metal.mid, Offset(c.x - r * 0.58f, c.y - r * 0.84f), Size(r * 1.16f, r * 1.22f), style = cageStrokeThin)
                drawCircle(metal.light, max(hair, r * 0.1f), Offset(c.x, c.y - r * 0.88f))
                glint(c + Offset(-r * 0.18f, -r * 0.34f), r * 0.4f, crisp * lit)
            }
            "crystal" -> {
                drawPath(octOuter, Color.Black.copy(alpha = 0.4f))
                drawPath(octOuter, gold)
                drawPath(octStep, metal.dark)
                drawPath(octFrame, bezel)
                drawPath(octGem, Color(0xFF1A1410))
                drawPath(octGem, gem, alpha = 0.3f + 0.7f * g)
                drawPath(facets, Color.Black.copy(alpha = 0.14f))
                drawPath(octTable, Color.White.copy(alpha = 0.10f * g + 0.06f))
                drawPath(octTable, Color.White.copy(alpha = 0.45f), style = hairStroke)
                drawPath(octGem, Color.White.copy(alpha = 0.3f), style = hairStroke)
                glint(c + Offset(-r * 0.2f, -r * 0.24f), r * 0.45f, crisp * lit)
            }
            "valve" -> {
                drawRoundRect(Color.Black.copy(alpha = 0.4f), tube.topLeft + Offset(0f, tubeH * 0.18f), tube.size, tubeCorner)
                drawRoundRect(bakeliteCap, tubeBase.topLeft, tubeBase.size, CornerRadius(tubeH * 0.12f))
                drawLine(Color(0xFFB9BDC2), Offset(tubeBase.left, c.y - tubeH * 0.14f), Offset(tubeBase.left - tubeW * 0.06f, c.y - tubeH * 0.14f), hair)
                drawLine(Color(0xFFB9BDC2), Offset(tubeBase.left, c.y + tubeH * 0.14f), Offset(tubeBase.left - tubeW * 0.06f, c.y + tubeH * 0.14f), hair)
                drawRoundRect(Color(0xFF140C08).copy(alpha = 0.8f), tube.topLeft, tube.size, tubeCorner)
                withTransform({ scale(1f, 0.62f, tube.center) }) {
                    drawCircle(tubeGlow, tube.width * 0.5f, tube.center, alpha = g)
                }
                drawLine(Color(0xFF7A7A80).copy(alpha = 0.7f), Offset(tube.left + tube.width * 0.2f, c.y - tubeH * 0.24f), Offset(tube.right - tube.width * 0.22f, c.y - tubeH * 0.24f), hair)
                drawLine(Color(0xFF7A7A80).copy(alpha = 0.7f), Offset(tube.left + tube.width * 0.2f, c.y + tubeH * 0.24f), Offset(tube.right - tube.width * 0.22f, c.y + tubeH * 0.24f), hair)
                drawLine(lerp(fil, Color.White, 0.5f).copy(alpha = (0.3f + 0.7f * g).coerceIn(0f, 1f)), Offset(tube.left + tube.width * 0.22f, c.y), Offset(tube.right - tube.width * 0.24f, c.y), max(hair, tubeH * 0.08f), StrokeCap.Round)
                drawOval(getter, Offset(tube.right - tube.width * 0.2f, tube.top + tubeH * 0.1f), Size(tube.width * 0.14f, tubeH * 0.3f), alpha = 0.8f)
                drawRoundRect(glass, tube.topLeft, tube.size, tubeCorner)
                drawLine(Color.White.copy(alpha = 0.38f), Offset(tube.left + tubeH * 0.4f, tube.top + tubeH * 0.16f), Offset(tube.right - tubeH * 0.5f, tube.top + tubeH * 0.16f), hair, StrokeCap.Round)
                drawRoundRect(Color.White.copy(alpha = 0.18f), tube.topLeft, tube.size, tubeCorner, style = hairStroke)
                glint(Offset(c.x, c.y), tubeH * 0.6f, crisp * lit)
            }
            "bakelite" -> {
                drawCircle(Color.Black.copy(alpha = 0.45f), r * 1.02f, c + Offset(r * 0.08f, r * 0.18f))
                drawCircle(bakelite, r, c)
                drawArc(Color.White.copy(alpha = 0.18f), 200f, 70f, false, Offset(c.x - r * 0.86f, c.y - r * 0.86f), Size(r * 1.72f, r * 1.72f), style = thinStroke)
                drawCircle(Color(0xFF0E2A1A), r * 0.64f, c)
                drawCircle(greenLit, r * 0.64f, c, alpha = 0.3f + 0.7f * g)
                drawCircle(greenWhite, r * 0.5f, c - Offset(r * 0.1f, r * 0.12f), alpha = 0.55f * crisp * g)
                drawOval(Color.White.copy(alpha = 0.4f), Offset(c.x - r * 0.42f, c.y - r * 0.5f), Size(r * 0.44f, r * 0.24f))
                drawCircle(Color.White.copy(alpha = 0.12f), r * 0.64f, c, style = hairStroke)
            }
            "slit" -> {
                drawRoundRect(Color.Black.copy(alpha = 0.6f), Offset(slit.left - slitH, slit.top - slitH * 0.6f), Size(slit.width + slitH * 2f, slit.height + slitH * 1.2f), CornerRadius(slitH))
                drawRoundRect(slitLight, slit.topLeft, slit.size, CornerRadius(slitH / 2f), alpha = (0.25f + 0.75f * g).coerceIn(0f, 1f))
                drawLine(Color.White.copy(alpha = 0.2f), Offset(slit.left - slitH * 0.6f, slit.bottom + slitH * 0.75f), Offset(slit.right + slitH * 0.6f, slit.bottom + slitH * 0.75f), hair)
                if (crisp > 0.01f) drawLine(Color.White.copy(alpha = 0.75f * crisp * lit), Offset(c.x - slitL * 0.12f, c.y), Offset(c.x + slitL * 0.12f, c.y), max(hair, slitH * 0.5f), StrokeCap.Round)
                if (pearl > 0.01f) {
                    drawRoundRect(pearlRing, Offset(slit.left - slitH, slit.top - slitH * 0.6f), Size(slit.width + slitH * 2f, slit.height + slitH * 1.2f), CornerRadius(slitH), alpha = 0.35f * pearl * lit, style = hairStroke)
                }
                return
            }
            else -> {
                drawCircle(Color.Black.copy(alpha = 0.4f), r * 1.02f, c + Offset(r * 0.08f, r * 0.16f))
                drawCircle(bezel, r, c)
                drawCircle(frost, r * 0.8f, c)
                drawCircle(pinDot, r * 0.8f, c, alpha = g)
                drawCircle(bright, r * (0.1f + 0.06f * (1f - crisp)), c, alpha = (g * (0.75f + 0.25f * crisp)).coerceIn(0f, 1f))
                drawCircle(Color.Black.copy(alpha = 0.22f), r * 0.8f, c, style = ringStroke)
                glint(c + Offset(-r * 0.05f, -r * 0.05f), r * 0.55f, crisp * lit)
            }
        }
        if (pearl > 0.01f) {
            if (style == "valve") {
                drawRoundRect(pearlRing, tube.topLeft, tube.size, tubeCorner, alpha = 0.4f * pearl * lit, style = ringStroke)
            } else {
                drawCircle(pearlRing, r * 1.02f, c, alpha = 0.38f * pearl * lit, style = ringStroke)
            }
        }
    }

    /** A fine four-point specular glint: the crispness of pure Direct's moonlight. */
    private fun DrawScope.glint(at: Offset, len: Float, a: Float) {
        if (a <= 0.01f) return
        val gc = Color.White.copy(alpha = (0.85f * a).coerceIn(0f, 1f))
        drawLine(gc, Offset(at.x - len * 0.5f, at.y), Offset(at.x + len * 0.5f, at.y), hair, StrokeCap.Round)
        drawLine(gc, Offset(at.x, at.y - len * 0.5f), Offset(at.x, at.y + len * 0.5f), hair, StrokeCap.Round)
        drawCircle(gc, hair * 1.2f, at)
    }

    private companion object {
        fun octagon(c: Offset, rr: Float): Path = Path().apply {
            for (k in 0 until 8) {
                val a = (PI / 8 + k * PI / 4).toFloat()
                val x = c.x + rr * cos(a)
                val y = c.y + rr * sin(a)
                if (k == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
    }
}

/** The whisper text near a pilot light, in the skin's quiet italic. */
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
        overflow = TextOverflow.Ellipsis, // v2.2.0 polish: a long DAC name no longer cuts the whisper mid-word
        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 1f), 6f)),
        modifier = modifier.graphicsLayer { alpha = whisper.alpha.value },
    )
}

/**
 * A pilot light at [center] (screen pixels of the enclosing full-size box), [sizePx] visible, with its
 * whisper above it (below it when there is no room), kept inside the box's width.
 */
@Composable
fun PilotAt(state: AppState, center: Offset, sizePx: Float, boxW: Float, topLimit: Float) {
    val dens = LocalDensity.current
    val whisper = remember { Whisper() }
    val half = with(dens) { 22.dp.toPx() }
    val visible = with(dens) { sizePx.toDp() }
    Box(Modifier.fillMaxSize()) {
        PilotLight(
            state, visible, whisper,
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

// ---------------------------------------------------------------- Lamp: the hotel night

/** The app-drawn parts at night (record, arm, sleeve, volume sprite, pilot light): about 0.62 with a slight 2700 K bias. */
val NIGHT_TINT = Color(0.62f, 0.575f, 0.52f)

/** The skin's night shadow: its palette shadow (or background, when the shadow is black), kept dark and never pure black. */
fun nightShade(p: Palette): Color {
    val base = if (max(p.shadow.red, max(p.shadow.green, p.shadow.blue)) > 0.02f) p.shadow else p.background
    val m = max(base.red, max(base.green, base.blue))
    return when {
        m < 0.03f -> Color(0.035f, 0.04f, 0.06f)
        m > 0.16f -> Color(base.red * 0.16f / m, base.green * 0.16f / m, base.blue * 0.16f / m)
        else -> base.copy(alpha = 1f)
    }
}

/** The synthesised night's colour-matrix multiply: brightness ×0.55 with a cool tint from the skin's shadow. */
fun nightRelight(p: Palette): Color {
    val s = nightShade(p)
    val m = max(s.red, max(s.green, s.blue)).coerceAtLeast(0.001f)
    val cool = lerp(Color(0.78f, 0.86f, 1f), Color(s.red / m, s.green / m, s.blue / m), 0.4f)
    return Color(cool.red * 0.55f, cool.green * 0.55f, cool.blue * 0.55f)
}

/**
 * Where the night's light is, in the layer's pixels. [pool] and [poolR] are the night plate's measured lamp
 * pool (or, for a night synthesised in code, the lamp with a 0.45-width pool); they give only the candle's
 * amber bias and the motes' cone. The Candlelit vignette is centred at [candle], 35% of the way from the
 * platter toward the pool, with a radius [candleR] of at least the pool and 0.6 of the platter, and never
 * under 0.28 of the plate width, so the record, the arm and the tabletop stay lit.
 */
data class NightScene(
    val pool: Offset,
    val poolR: Float,
    val lamp: Offset?,
    val lampR: Float,
    val record: Offset,
    val recRx: Float,
    val recRy: Float,
    val candle: Offset,
    val candleR: Float,
    val plateW: Float,
    /** No night plate: the room is relit in code. */
    val synth: Boolean,
    /** The minimal views: a gentle global dim only (the egg alone gathers the light around the record). */
    val minimal: Boolean = false,
) {
    companion object {
        fun room(geo: RoomGeo, pool: NightPool?, nightPlate: Boolean): NightScene {
            val w = geo.fit.dstW
            val lamp = geo.lamp
            val atLamp = lamp ?: Offset(geo.center.x - geo.platRx * 0.55f, geo.center.y - geo.platRy * 1.6f)
            val p = if (nightPlate && pool != null) geo.fit.pt(pool.x, pool.y) else atLamp
            val pr = when {
                !nightPlate -> 0.45f * w
                pool != null -> pool.r * w
                else -> max(geo.lampR * 1.2f, 0.12f * w)
            }
            val candle = Offset(geo.center.x + (p.x - geo.center.x) * 0.35f, geo.center.y + (p.y - geo.center.y) * 0.35f)
            val candleR = max(max(pr, 0.6f * geo.platRx), 0.28f * w)
            return NightScene(p, pr, lamp, geo.lampR, geo.center, geo.recRx, geo.recRy, candle, candleR, w, synth = !nightPlate)
        }

        fun minimal(record: Offset, r: Float): NightScene = NightScene(
            pool = Offset(record.x, record.y - r * 0.6f), poolR = r, lamp = null, lampR = 0f,
            record = record, recRx = r, recRy = r, candle = record, candleR = r * 1.05f, plateW = r * 2.4f,
            synth = true, minimal = true,
        )
    }
}

/** Eight pre-seeded dust motes; their drift is a slow, smooth function of time, so drawing allocates nothing. */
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
            u[i] = 0.25f + 0.7f * rnd.nextFloat()
            v[i] = -0.8f + 1.6f * rnd.nextFloat()
            for (k in 0 until 4) {
                p[i * 4 + k] = rnd.nextFloat() * 6.283f
                f[i * 4 + k] = 0.03f + 0.07f * rnd.nextFloat()
            }
            r[i] = 0.45f + 0.35f * rnd.nextFloat()
            a[i] = 0.10f + 0.10f * rnd.nextFloat()
        }
    }
}

/** A warm, gaussian-like radial light of many stops, [peak] alpha at its centre. */
private fun gaussianLight(color: Color, peak: Float, center: Offset, radius: Float): Brush {
    val stops = Array(10) { i ->
        val x = i / 9f
        val a = if (i == 9) 0f else peak * kotlin.math.exp(-3.4f * x * x) * (1f - x * x * x * x)
        x to color.copy(alpha = a.coerceIn(0f, 1f))
    }
    return Brush.radialGradient(*stops, center = center, radius = radius.coerceAtLeast(1f))
}

/**
 * The lamp's night, drawn over the deck (the record, the arm and the volume control are below it):
 * - Suite ([DeckMotion.dim]): with a night plate, only a faint pool of the chosen light colour, the bulb's glow,
 *   the existing travelling groove glints and eight very faint, slow dust motes inside the pool; the plate
 *   cross-fade and the tint of the app-drawn parts happen in [RoomDeck]. Without a night plate, a classy night
 *   in code: a smooth relight (×0.55 with a cool shadow tint, a multiply) and a soft warm additive pool at the
 *   lamp, 0.45 of the width, with a gaussian-like falloff.
 * - Candlelit ([DeckMotion.deep]): a radial vignette in the skin's shadow colour (clear to 0.8 of the candle
 *   radius, rising to about 0.55 at the edges, never pure black), a warmer amber multiply inside the pool, and
 *   the bulb breathes like a candle (about ±4% over 7 s, with a tiny irregularity).
 * - The minimal views: a gentle global dim only (a little deeper at Candlelit).
 * - The egg: the vignette gathers around the record's run-out as the camera moves in.
 * With [reduceMotion] the same states are drawn still: no motes, glints or breathing. Brushes are built once
 * per size, scene and light colour; a frame allocates nothing.
 */
@Composable
fun NightLayer(motion: DeckMotion, scene: NightScene, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val pal = skin.spec.palette
    val motes = remember { Motes(8) }
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                // The chosen light colour tints only the pool and the candle step.
                val warm = motion.warmth
                val shade = nightShade(pal)
                val relight = nightRelight(pal)
                val pool = scene.pool
                val poolTintR = max(scene.poolR * 1.4f, scene.plateW * 0.1f)
                val poolTint = gaussianLight(warm, 0.10f, pool, poolTintR)
                val synthPool = gaussianLight(lerp(pal.glow, warm, 0.6f), 0.22f, pool, scene.poolR)
                val amber = lerp(Color.White, lerp(Color(0xFFFFB35C), warm, 0.6f), 0.36f)
                val amberR = max(scene.poolR * 1.6f, scene.plateW * 0.16f)
                val amberBrush = Brush.radialGradient(
                    0f to amber, 0.45f to amber.copy(alpha = 0.75f), 0.75f to amber.copy(alpha = 0.3f), 1f to amber.copy(alpha = 0f),
                    center = pool, radius = amberR,
                )
                val cc = scene.candle
                val far = max(max(hypot(cc.x, cc.y), hypot(w - cc.x, cc.y)), max(hypot(cc.x, h - cc.y), hypot(w - cc.x, h - cc.y)))
                    .coerceAtLeast(scene.candleR * 1.25f)
                val inner = (0.8f * scene.candleR / far).coerceIn(0.01f, 0.9f)
                val vStops = Array(8) { i ->
                    if (i == 0) {
                        0f to shade.copy(alpha = 0f)
                    } else {
                        val t = (i - 1) / 6f
                        (inner + (1f - inner) * t) to shade.copy(alpha = 0.55f * t * t * (3f - 2f * t))
                    }
                }
                val vignette = Brush.radialGradient(*vStops, center = cc, radius = far)
                val lamp = scene.lamp
                val bulbR = max(scene.lampR * 1.3f, 26.dp.toPx())
                val bulb = lamp?.let {
                    Brush.radialGradient(0f to warm.copy(alpha = 0.7f), 0.25f to warm.copy(alpha = 0.3f), 1f to Color.Transparent, center = it, radius = bulbR)
                }
                // The motes' cone: from the lamp (or just above the pool) down into the pool, never outside it.
                val moteR = min(scene.poolR, scene.plateW * 0.18f)
                val apex = if (lamp != null && hypot(lamp.x - pool.x, lamp.y - pool.y) > moteR * 0.6f) lamp else Offset(pool.x, pool.y - moteR * 1.6f)
                val axX = pool.x - apex.x
                val axY = pool.y - apex.y
                val axL = hypot(axX, axY).coerceAtLeast(1f)
                val nX = -axY / axL
                val nY = axX / axL
                val moteBase = 0.55f.dp.toPx()
                val glintCol = pal.glow
                val glint = Stroke(max(1f, 1.2f.dp.toPx()), cap = StrokeCap.Round)
                val recSquash = (scene.recRy / scene.recRx.coerceAtLeast(1f)).coerceIn(0.1f, 1f)
                val glintR = floatArrayOf(0.56f, 0.73f, 0.88f)
                val glintA = floatArrayOf(18f, 148f, 262f)
                // The egg: where the vignette gathers (the record, or the centred etching with Remove animations).
                val eggScale = eggScaleFor(w, h, scene.recRx)
                val focus = if (reduceMotion) Offset(w / 2f, h / 2f) else scene.record
                val focusR = if (reduceMotion) scene.recRx * eggScale else scene.recRx
                val focusScale = (DEAD_WAX_OUTER + 0.06f) * focusR / (0.8f * scene.candleR).coerceAtLeast(1f)
                val poolDrift = 2f * density
                onDrawBehind {
                    val d = motion.dim
                    val k = motion.deep
                    if (d <= 0.002f && k <= 0.002f) return@onDrawBehind
                    val e = motion.eggAlpha.coerceIn(0f, 1f)
                    val t = if (reduceMotion) 0f else motion.time
                    // v0.7 tilt: the pool's soft highlight on the tabletop drifts a few pixels.
                    val pdx = motion.tiltX * poolDrift
                    val pdy = motion.tiltY * poolDrift * 0.6f
                    when {
                        scene.minimal -> drawRect(shade, alpha = (0.30f * d + 0.12f * k).coerceIn(0f, 1f))
                        scene.synth -> {
                            drawRect(lerp(Color.White, relight, d), blendMode = BlendMode.Multiply)
                            translate(pdx, pdy) { drawCircle(synthPool, scene.poolR, pool, alpha = d, blendMode = BlendMode.Screen) }
                        }
                        else -> translate(pdx, pdy) { drawCircle(poolTint, poolTintR, pool, alpha = d, blendMode = BlendMode.Screen) }
                    }
                    if (bulb != null && lamp != null) {
                        val breath = if (reduceMotion) {
                            1f
                        } else {
                            1f + k * (0.03f * sin(t * (2f * PI.toFloat() / 7f)) + 0.008f * sin(t * (2f * PI.toFloat() / 2.9f) + 1.3f) + 0.004f * sin(t * (2f * PI.toFloat() / 1.1f) + 0.4f))
                        }
                        val ba = d * (if (scene.synth) 0.6f else 0.3f) * breath
                        drawCircle(bulb, bulbR, lamp, alpha = ba.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    }
                    if (!reduceMotion && !scene.minimal) {
                        val quiet = (1f - e) * (1f - motion.eggZoom)
                        // Glints riding the grooves; they turn with the record.
                        val spin = motion.velocity / 200f
                        if (spin > 0.05f && quiet > 0.01f) {
                            val rec = scene.record
                            withTransform({ scale(1f, recSquash, rec) }) {
                                for (i in 0 until 3) {
                                    val rr = scene.recRx * glintR[i]
                                    drawArc(
                                        glintCol.copy(alpha = 0.5f), motion.rotation + glintA[i] + motion.tiltX * 12f, 7f, false,
                                        Offset(rec.x - rr, rec.y - rr), Size(rr * 2f, rr * 2f),
                                        alpha = (d * quiet * spin.coerceAtMost(1f) * 0.7f).coerceIn(0f, 1f),
                                        style = glint,
                                        blendMode = BlendMode.Screen,
                                    )
                                }
                            }
                        }
                        // Very faint dust, slowly drifting in the lamp's cone, only inside the pool.
                        for (i in motes.u.indices) {
                            val q = i * 4
                            val uu = (motes.u[i] + 0.06f * sin(t * motes.f[q] + motes.p[q]) + 0.03f * sin(t * motes.f[q + 1] * 2.3f + motes.p[q + 1])).coerceIn(0.1f, 1f)
                            val vv = (motes.v[i] + 0.14f * sin(t * motes.f[q + 2] + motes.p[q + 2]) + 0.06f * sin(t * motes.f[q + 3] * 2.7f + motes.p[q + 3])).coerceIn(-1f, 1f)
                            val half = moteR * uu * 0.9f
                            val x = apex.x + axX * uu + nX * vv * half
                            val y = apex.y + axY * uu + nY * vv * half
                            val edge = (1f - vv * vv) * sin(PI.toFloat() * uu.coerceAtMost(0.98f))
                            val a = motes.a[i] * edge * d * quiet
                            if (a > 0.005f) drawCircle(warm, moteBase * (1f + motes.r[i]), Offset(x, y), alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                        }
                    }
                    if (k > 0.002f && (!scene.minimal || e > 0.002f)) {
                        if (!scene.minimal) translate(pdx, pdy) { drawCircle(amberBrush, amberR, pool, alpha = k.coerceIn(0f, 1f), blendMode = BlendMode.Multiply) }
                        if (e > 0.002f) {
                            // The egg: the candle's light gathers around the run-out.
                            val sv = 1f + (focusScale - 1f) * e
                            val dx = (focus.x - cc.x) * e
                            val dy = (focus.y - cc.y) * e
                            val l = cc.x + (0f - dx - cc.x) / sv
                            val tp = cc.y + (0f - dy - cc.y) / sv
                            val rr = cc.x + (w - dx - cc.x) / sv
                            val bb = cc.y + (h - dy - cc.y) / sv
                            withTransform({
                                translate(dx, dy)
                                scale(sv, sv, cc)
                            }) {
                                drawRect(vignette, Offset(l, tp), Size(rr - l, bb - tp), alpha = k.coerceIn(0f, 1f))
                            }
                        } else {
                            drawRect(vignette, alpha = k.coerceIn(0f, 1f))
                        }
                    }
                }
            },
    )
}

/**
 * The easter egg's camera on a deck layer: it zooms and moves so the record's run-out fills about 85% of the
 * smaller side, centred, around the record at [center] (radius [recR]); [DeckMotion.eggZoom] eases it in over
 * about 1.6 s and back over 1.2 s. Remove animations keeps it still.
 */
fun Modifier.eggCamera(motion: DeckMotion, center: Offset, recR: Float): Modifier = this.graphicsLayer {
    val z = motion.eggZoom
    if (z > 0.0005f && size.width > 1f && size.height > 1f) {
        val s = 1f + (eggScaleFor(size.width, size.height, recR) - 1f) * z
        transformOrigin = TransformOrigin(center.x / size.width, center.y / size.height)
        scaleX = s
        scaleY = s
        translationX = (size.width / 2f - center.x) * z
        translationY = (size.height / 2f - center.y) * z
    } else if (motion.needleZoom > 0.0005f && size.width > 1f && size.height > 1f) {
        // v0.9 B: the needle drop's camera glides in toward the record (about 1.5×); see NeedleDrop.kt.
        val n = motion.needleZoom
        val s = 1f + NEEDLE_ZOOM_EXTRA * n
        transformOrigin = TransformOrigin(center.x / size.width, center.y / size.height)
        scaleX = s
        scaleY = s
        translationX = (size.width / 2f - center.x) * NEEDLE_CENTRE_PULL * n
        translationY = (size.height / 2f - center.y) * NEEDLE_CENTRE_PULL * n
    } else {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
    }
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
