package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.OutputMode
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.audio.khz

fun setOutputMode(mode: OutputMode) {
    Prefs.outputMode = mode
    AudioBus.setMode(mode)
}

fun setHiResFloat(on: Boolean) {
    Prefs.hiResFloat = on
    AudioBus.hiResFloat.value = on
}

/** What reaches the DAC, and why, in plain words. */
fun signalPath(status: OutputStatus): String {
    val t = status.track
    val rate = t?.sampleRate
    return when {
        status.mode == OutputMode.ENHANCED ->
            "Enhanced: Android's mixer receives 16-bit audio, may resample it to its own rate and mixes in other sounds. " +
                "The EQ, pre-amp and fades work in this mode."
        !status.deviceIsUsb ->
            "Bit-perfect needs a USB DAC. Until one is connected, the signal goes through Android's mixer to ${status.deviceName}."
        status.bitPerfectActive && status.floatPath ->
            "Your DAC receives the decoded samples as 32-bit float at ${rate?.let { khz(it) } ?: "the file's rate"}, unmixed and unresampled. " +
                "Float holds every 16- and 24-bit sample exactly."
        status.bitPerfectActive ->
            "Your DAC receives 16-bit PCM at ${rate?.let { khz(it) } ?: "the file's rate"}, sample for sample as decoded. " +
                "Android's mixer, volume and effects are out of the path."
        else -> status.reason
    }
}

@Composable
fun OutputPanel(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    val status by AudioBus.status.collectAsState()
    val hiRes by AudioBus.hiResFloat.collectAsState()
    GlassSheet(visible = ui.outputOpen, onDismiss = { ui.outputOpen = false }, maxWidth = 680.dp) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(16.dp)) {
                    val c = if (status.bitPerfectActive) LampGreen else skin.accent
                    drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.6f), Color.Transparent)), size.minDimension)
                    drawCircle(c, size.minDimension / 3)
                }
                Spacer(Modifier.width(12.dp))
                Text(status.headline, color = skin.text, fontFamily = skin.display, fontSize = 26.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(signalPath(status), color = skin.text.copy(alpha = 0.85f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
            if (status.mode == OutputMode.BIT_PERFECT && status.reason.isNotBlank() && signalPath(status) != status.reason) {
                Spacer(Modifier.height(6.dp))
                Text(status.reason, color = skin.textDim, fontSize = 13.sp, fontFamily = skin.body)
            }
            Spacer(Modifier.height(16.dp))
            SmallCaps("Output mode", skin.textDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Chip("Bit-perfect", status.mode == OutputMode.BIT_PERFECT) { setOutputMode(OutputMode.BIT_PERFECT) }
                Chip("Enhanced", status.mode == OutputMode.ENHANCED) { setOutputMode(OutputMode.ENHANCED) }
            }
            if (status.mode == OutputMode.BIT_PERFECT) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Turn your DAC's volume down before playing. In bit-perfect mode the phone does not scale the signal.",
                    color = skin.accent, fontSize = 13.sp, fontFamily = skin.body,
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hi-res float path", color = skin.text, fontFamily = skin.display, fontSize = 17.sp)
                        Text("Experimental. Rebuilds the player; keeps the queue.", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
                    }
                    MetalToggle(hiRes) { setHiResFloat(it) }
                }
            }
            Spacer(Modifier.height(16.dp))
            SmallCaps("Now playing", skin.textDim)
            val t = status.track
            if (t == null) {
                InfoLine("Format", "Nothing playing")
            } else {
                InfoLine("Format", t.codecName + if (t.isLossless) " (lossless)" else " (lossy)")
                InfoLine("Sample rate", t.sampleRate?.let { khz(it) } ?: "Unknown")
                InfoLine("Bit depth", t.bitsPerSample?.let { "$it-bit" } ?: if (t.isLossless) "Unknown" else "Decoded to 16-bit")
                InfoLine("Channels", t.channels?.toString() ?: "Unknown")
                t.bitrate?.let { InfoLine("Bitrate", "${it / 1000} kbps") }
            }
            Spacer(Modifier.height(14.dp))
            SmallCaps("Output device", skin.textDim)
            InfoLine("Device", status.deviceName.replaceFirstChar { it.uppercase() })
            InfoLine("Connection", if (status.deviceIsUsb) "USB" else "Built-in or wireless")
            if (status.dacFormats.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                SmallCaps("DAC bit-perfect formats", skin.textDim)
                status.dacFormats.forEach { Text(it, color = skin.text, fontSize = 13.sp, fontFamily = skin.body, modifier = Modifier.padding(vertical = 2.dp)) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "The status lamp turns green only when Android confirms the exact bit-perfect format. Gapless playback is always on.",
                color = skin.textDim.copy(alpha = 0.8f), fontSize = 12.sp, fontFamily = skin.body,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}
