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
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.SoundReport
import com.ondelune.player.audio.khz
import kotlinx.coroutines.delay
import java.util.Locale

/** The output panel: the path (Direct or Android), one truthful signal-path line, the DAC and the Sound report. */
@Composable
fun OutputPanel(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    val context = LocalContext.current
    val status by AudioBus.status.collectAsState()
    val direct by DirectEngine.ui.collectAsState()
    var counters by remember { mutableStateOf(LongArray(13)) }
    LaunchedEffect(ui.outputOpen, direct.open) {
        while (ui.outputOpen && direct.open) {
            counters = DirectEngine.counters()
            delay(1000)
        }
    }
    GlassSheet(visible = ui.outputOpen, onDismiss = { ui.outputOpen = false }, maxWidth = 680.dp) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(16.dp)) {
                    val c = if (status.directActive) LampGreen else skin.accent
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
            Spacer(Modifier.height(16.dp))
            SmallCaps("Path", skin.textDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Chip("Direct · purest", status.path == OutputPath.DIRECT) { DirectEngine.chooseDirect(null) }
                Chip("Android", status.path == OutputPath.ANDROID) { DirectEngine.chooseAndroid() }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (status.path == OutputPath.DIRECT) {
                    "Our own USB driver, like an exclusive mode: no Android mixer, no resampling, no app EQ or fades. Volume is the DAC's own."
                } else {
                    "Android's mixer: other sounds can mix in and the rate may be converted. The app EQ and fades work here."
                },
                color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body,
            )

            Spacer(Modifier.height(16.dp))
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
                val fbText = if (counters[3] > 0L) String.format(Locale.US, " · feedback %.4f–%.4f", counters[3] / 65536.0, counters[4] / 65536.0) else ""
                InfoLine("Counters", "underruns ${counters[0]} · URB errors ${counters[1]} · packet errors ${counters[2]}$fbText")
                if (direct.supportedRates.isNotEmpty()) InfoLine("Rates", direct.supportedRates.joinToString(", ") { khz(it) })
            } else {
                InfoLine("Connection", if (status.deviceIsUsb) "USB (Android driver)" else "Built-in or wireless")
            }
            if (status.dacFormats.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                SmallCaps("DAC alt settings", skin.textDim)
                status.dacFormats.forEach { Text(it, color = skin.text, fontSize = 13.sp, fontFamily = skin.body, modifier = Modifier.padding(vertical = 2.dp)) }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("Sound report") {
                    SoundReport.copyAndShare(context)
                    state.toast("Sound report copied")
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "The lamp turns green only while Direct streams and the DAC has read back the file's own rate. A clean session shows 0 underruns and 0 errors.",
                color = skin.textDim.copy(alpha = 0.8f), fontSize = 12.sp, fontFamily = skin.body,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}
