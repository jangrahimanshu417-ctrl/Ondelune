package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.SoundReport
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.khz
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * The output panel: the path (Direct or Android) and, on Android, the engine (Studio or Classic 16-bit),
 * one truthful signal-path line, the device and the Sound report. v0.7: its pieces are also used by the
 * Sound section of the settings cards (the path, the engine, the ceiling and the collapsible details).
 */
@Composable
fun OutputPanel(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    val context = LocalContext.current
    val status by AudioBus.status.collectAsState()
    GlassSheet(visible = ui.outputOpen, onDismiss = { ui.outputOpen = false }, maxWidth = 680.dp) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutputHeadline()
            Spacer(Modifier.height(16.dp))
            SmallCaps("Path", skin.textDim)
            Spacer(Modifier.height(6.dp))
            PathChoice(state)
            Spacer(Modifier.height(6.dp))
            PathNote(state)
            if (status.path == OutputPath.ANDROID) {
                Spacer(Modifier.height(12.dp))
                SmallCaps("Android engine", skin.textDim)
                Spacer(Modifier.height(6.dp))
                EngineChoice()
                Spacer(Modifier.height(6.dp))
                EngineNote()
            }
            Spacer(Modifier.height(16.dp))
            OutputFacts(showCeiling = true)
            Spacer(Modifier.height(16.dp))
            // v2.2.0 final: at font scale 1.3 the two pills outgrow the cover sheet and "Signal path" clipped; scrolls like PathChoice.
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("Sound report") {
                    SoundReport.copyAndShare(context)
                    state.toast("Sound report copied")
                }
                // v0.9.5 T10: the format badge opens this panel; the Signal Path card is one tap further.
                GoldButton("Signal path") { SignalPathUi.open = true }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "The pilot light on the deck shows the path by its light: cool moonlight for pure Direct, warm lamplight for Android, a slow pearly shimmer for Android + Samsung sound. A clean Direct session shows 0 underruns and 0 errors.",
                color = skin.textDim.copy(alpha = 0.8f), fontSize = 12.sp, fontFamily = skin.body,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** The pilot dot, the headline, the truthful signal line, and any reason or error. */
@Composable
fun OutputHeadline() {
    val skin = LocalSkin.current
    val status by AudioBus.status.collectAsState()
    val direct by DirectEngine.ui.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(16.dp)) {
                val c = when {
                    status.path == OutputPath.DIRECT -> if (status.directActive) PilotMoonlight else PilotMoonlight.copy(alpha = 0.55f)
                    samsung -> PilotShimmer
                    else -> PilotLamplight
                }
                drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.6f), Color.Transparent)), size.minDimension)
                drawCircle(c, size.minDimension / 3)
            }
            Spacer(Modifier.width(12.dp))
            Text(status.headline, color = skin.text, fontFamily = skin.display, fontSize = 26.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(status.signalLine, color = skin.text.copy(alpha = 0.9f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
        if (status.reason.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(status.reason, color = skin.textDim, fontSize = 13.sp, fontFamily = skin.body)
        }
        val err = direct.error
        if (err != null) {
            Spacer(Modifier.height(6.dp))
            Text(err, color = skin.accent, fontSize = 13.sp, fontFamily = skin.body)
        }
    }
}

/** Pure Direct, Android, or Android + Samsung sound, as gold pills. */
@Composable
fun PathChoice(state: AppState) {
    val status by AudioBus.status.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    val pathIdx = if (status.path == OutputPath.DIRECT) 0 else if (samsung) 2 else 1
    RegisterChoice(listOf("Pure Direct", "Android", "Android + Samsung sound"), pathIdx) { i ->
        SoundPath.choose(state, listOf(SoundPath.DIRECT, SoundPath.ANDROID, SoundPath.SAMSUNG)[i], null)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Chip("Pure Direct", status.path == OutputPath.DIRECT) { SoundPath.choose(state, SoundPath.DIRECT, null) }
        Chip("Android", status.path == OutputPath.ANDROID && !samsung) { SoundPath.choose(state, SoundPath.ANDROID, null) }
        Chip("Android + Samsung sound", status.path == OutputPath.ANDROID && samsung) { SoundPath.choose(state, SoundPath.SAMSUNG, null) }
    }
}

/** What the chosen path means, with Samsung's settings button on Android + Samsung sound. */
@Composable
fun PathNote(state: AppState) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    val status by AudioBus.status.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    Column {
        Text(
            when {
                status.path == OutputPath.DIRECT ->
                    "Our own USB driver, like an exclusive mode: no Android mixer, no resampling, no app EQ or fades. Volume is the DAC's own."
                samsung ->
                    "The Android path, with Samsung's own effects welcome. Turn on Dolby Atmos or Adapt Sound in Samsung's Sound quality and effects; they apply to the Android path only. Ondelune cannot tell whether they are on."
                else ->
                    "Android's mixer is always in the way here (and on Bluetooth the codec), so nothing can be bit-perfect. Ondelune gives it the best it can take; volume stays with the phone."
            },
            color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body,
        )
        if (status.path == OutputPath.ANDROID && samsung) {
            Spacer(Modifier.height(8.dp))
            GoldButton("Open sound settings") {
                if (!SoundPath.openSoundSettings(context)) state.toast("Sound settings could not be opened")
            }
        }
    }
}

/** The Android path's engine: Studio (HQ, float) or Classic 16-bit. */
@Composable
fun EngineChoice() {
    val engine by AudioBus.engine.collectAsState()
    val fallback by AudioBus.studioFallback.collectAsState()
    val useStudio = {
        Prefs.androidEngine = "studio"
        AudioBus.engine.value = AndroidEngine.STUDIO
        // After an automatic fallback, choosing Studio again tries it once more.
        AudioBus.studioFallback.value = null
    }
    val useClassic = {
        Prefs.androidEngine = "classic"
        AudioBus.engine.value = AndroidEngine.CLASSIC
    }
    RegisterChoice(listOf("Studio · HQ", "Classic 16-bit"), if (engine == AndroidEngine.STUDIO && fallback == null) 0 else 1) { i ->
        if (i == 0) useStudio() else useClassic()
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Chip("Studio · HQ", engine == AndroidEngine.STUDIO && fallback == null) { useStudio() }
        Chip("Classic 16-bit (compatibility)", engine == AndroidEngine.CLASSIC || fallback != null) { useClassic() }
    }
}

@Composable
fun EngineNote() {
    val skin = LocalSkin.current
    val engine by AudioBus.engine.collectAsState()
    val engineInUse by AudioBus.engineInUse.collectAsState()
    val fallback by AudioBus.studioFallback.collectAsState()
    Text(
        when {
            fallback != null && engine == AndroidEngine.STUDIO -> "${fallback} Ondelune switched to Classic 16-bit by itself; tap Studio to try again."
            engineInUse == AndroidEngine.CLASSIC -> "v0.4.1's 16-bit integer chain: hi-res files are reduced to 16 bits and Android's mixer converts the rate."
            else -> "Decoded in full resolution, resampled once by Ondelune's HQ resampler to Android's mixer rate, handed to Android as 32-bit float. An EQ boost gets automatic headroom, so it never clips."
        },
        color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body,
    )
}

/** The DAC volume ceiling (hearing safety, Pure Direct): DirectEngine clamps every level to it. */
@Composable
fun CeilingChoice() {
    val prefsVersion by Prefs.version.collectAsState()
    val ceil = remember(prefsVersion) { DirectEngine.ceiling }
    val cs = listOf(0.5f, 0.6f, 0.75f, 0.9f, 1f)
    // 2.16.0: a stored ceiling between the options (0.3..1 is allowed) starts the dial on the nearest one, so a hold
    // without turning never drops the ceiling to 50 %; and it sets nothing unless the dial was turned off it.
    val near = cs.indices.minBy { kotlin.math.abs(cs[it] - ceil) }
    RegisterChoice(cs.map { "${(it * 100).toInt()}%" }, near) { i ->
        if (i != near || kotlin.math.abs(ceil - cs[i]) < 0.01f) DirectEngine.setCeiling(cs[i])
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (c in listOf(0.5f, 0.6f, 0.75f, 0.9f, 1f)) {
            Chip("${(c * 100).toInt()}%", kotlin.math.abs(ceil - c) < 0.01f) { DirectEngine.setCeiling(c) }
        }
    }
}

/** Now playing, the output device, the DAC's details and live counters (polled while shown). */
@Composable
fun OutputFacts(showCeiling: Boolean) {
    val skin = LocalSkin.current
    val status by AudioBus.status.collectAsState()
    val direct by DirectEngine.ui.collectAsState()
    val studio by StudioControl.info.collectAsState()
    val engineInUse by AudioBus.engineInUse.collectAsState()
    val decoder by AudioBus.decoder.collectAsState()
    var counters by remember { mutableStateOf(LongArray(13)) }
    // 2.16.0: in the console's cover preview the counters are read once, not polled.
    val preview = LocalSettingsPreview.current
    LaunchedEffect(direct.open, preview) {
        while (direct.open) {
            counters = DirectEngine.counters()
            if (preview) break
            delay(1000)
        }
    }
    Column {
        SmallCaps("Now playing", skin.textDim)
        val t = status.track
        if (t == null) {
            InfoLine("Format", "Nothing playing")
        } else {
            InfoLine("Format", t.codecName + if (t.isLossless) " (lossless)" else " (lossy)")
            InfoLine("Sample rate", t.sampleRate?.let { khz(it) } ?: "Unknown")
            InfoLine("Bit depth", t.bitsPerSample?.let { "$it-bit" } ?: "Unknown")
            InfoLine("Channels", t.channels?.toString() ?: "Unknown")
            val br = t.bitrate
            if (br != null) InfoLine("Bitrate", "${br / 1000} kbps")
        }

        Spacer(Modifier.height(14.dp))
        SmallCaps("Output device", skin.textDim)
        InfoLine("Device", status.deviceName.replaceFirstChar { it.uppercase() })
        if (direct.open) {
            InfoLine("USB", "${direct.vidPid} · ${direct.uac} · ${direct.speed}")
            val f = direct.format
            if (f != null) {
                InfoLine("Alt setting", "${f.alt.alt}: ${f.alt.bits}-bit in ${f.alt.subslot}-byte slot · ${f.alt.syncName}")
            }
            val vr = direct.verifiedRate
            InfoLine("Clock", if (vr != null) khz(vr) + (if (direct.rateVerified) " (read back)" else " (set)") else "Not set yet")
            val db = direct.volumeDb
            InfoLine(
                "Volume",
                if (direct.hasVolume) {
                    "${(direct.volume * 100).toInt()}% · " + (if (db != null) String.format(Locale.US, "%.1f dB", db) else "") + " (DAC hardware)"
                } else {
                    "Use the DAC's own buttons"
                },
            )
            if (direct.hasVolume && showCeiling) {
                Spacer(Modifier.height(8.dp))
                SmallCaps("Volume ceiling (hearing safety)", skin.textDim)
                Spacer(Modifier.height(6.dp))
                CeilingChoice()
                Spacer(Modifier.height(4.dp))
                Text(
                    "Ondelune never sets the DAC louder than this, and the volume keys move one small step at a time from the DAC's real level.",
                    color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body,
                )
            }
            val fbText = if (counters[3] > 0L) String.format(Locale.US, " · feedback %.4f–%.4f", counters[3] / 65536.0, counters[4] / 65536.0) else ""
            InfoLine("Counters", "underruns ${counters[0]} · URB errors ${counters[1]} · packet errors ${counters[2]}$fbText")
            if (direct.supportedRates.isNotEmpty()) InfoLine("Rates", direct.supportedRates.joinToString(", ") { khz(it) })
        } else {
            InfoLine("Connection", if (status.deviceIsUsb) "USB (Android driver)" else "Built-in or wireless")
            // 2.15.0: right after an engine switch StudioControl.info still describes the old engine (as in SignalPath);
            // info from the other engine is treated as not started yet.
            val classic = engineInUse == AndroidEngine.CLASSIC
            val si = studio?.takeIf { (it.engine == "Studio") != classic }
            if (si == null) {
                InfoLine("Engine", if (classic) "Classic · 16-bit" else "Studio · waiting for the first track")
            } else {
                InfoLine("Engine", if (si.engine == "Studio") "Studio · 32-bit float" else "Classic · 16-bit")
                InfoLine("Decoder", decoder ?: "Not started yet")
                InfoLine("Input", "${si.inEncoding} · ${khz(si.inRate)} · ${si.channels} ch")
                if (si.engine == "Studio") {
                    InfoLine("Output rate", "${khz(si.outRate)} float")
                    InfoLine("Resampler", if (si.resampling) "Ondelune HQ · ${si.ratio} · ${si.tapsPerPhase} taps per phase" else "Off · the rates match")
                }
                InfoLine("EQ", if (si.eqOn) "On · pre-gain " + String.format(Locale.US, "%.1f dB", si.preGainDb) else "Off · samples untouched")
                val mixer = si.mixerRate
                if (mixer != null) InfoLine("Mixer rate", "${khz(mixer)} (as Android reports it)")
            }
        }
        if (status.dacFormats.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            SmallCaps("DAC alt settings", skin.textDim)
            status.dacFormats.forEach { Text(it, color = skin.text, fontSize = 13.sp, fontFamily = skin.body, modifier = Modifier.padding(vertical = 2.dp)) }
        }
    }
}
