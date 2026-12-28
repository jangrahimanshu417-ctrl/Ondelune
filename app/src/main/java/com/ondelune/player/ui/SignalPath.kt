package com.ondelune.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.khz
import java.util.Locale

/**
 * v0.9.5 T10 — Signal Path, concept G: a walnut frame around navy velvet with five brass stations, top to bottom
 * (file → decoder → engine → link → device), joined by a gold line with small ticks. A station where the sound is
 * shaped (Studio, EQ, resampling, Classic 16-bit, Samsung sound) turns amber. A wax seal closes the plaque.
 * Read-only: everything comes from the state the output panel and the Sound report already show.
 * Opened from the Sound settings card, the certificate, and the output panel (the format badge's tap target).
 */
object SignalPathUi {
    var open by mutableStateOf(false)
}

private class Station(val title: String, val lines: List<String>, val shaped: Boolean, val note: String? = null)

private val Walnut = listOf(Color(0xFF4A2E1C), Color(0xFF2E1B10), Color(0xFF3B2416))
private val Velvet = listOf(Color(0xFF141C33), Color(0xFF0C1224), Color(0xFF0A0F1E))
private val Brass = Color(0xFFC9A45C)
private val BrassBright = Color(0xFFE8CB8A)
private val Amber = Color(0xFFE08A1E)
private val Ivory = Color(0xFFEDE3CC)

@Composable
fun SignalPathOverlay(state: AppState) {
    SignalPathOverlayInner(state)
}

@Composable
private fun SignalPathOverlayInner(@Suppress("UNUSED_PARAMETER") state: AppState) {
    val status by AudioBus.status.collectAsState()
    val direct by DirectEngine.ui.collectAsState()
    val studio by StudioControl.info.collectAsState()
    val decoder by AudioBus.decoder.collectAsState()
    val engineInUse by AudioBus.engineInUse.collectAsState()
    val samsung by AudioBus.samsungEffects.collectAsState()
    val level by AudioBus.levelDb.collectAsState() // 2.15.0: volume levelling shapes the Studio path too
    val skin = LocalSkin.current
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    val visible = SignalPathUi.open
    // v2.2.0 final: Back closed the panel underneath (or left the app) and left the plaque floating; it closes the plaque now.
    BackHandler(enabled = visible) { SignalPathUi.open = false }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(tween(260)), exit = fadeOut(tween(260))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .pointerInput(Unit) { detectTapGestures { SignalPathUi.open = false } },
            )
        }
        AnimatedVisibility(
            visible,
            enter = fadeIn(tween(320)) + scaleIn(tween(360), initialScale = 0.96f),
            exit = fadeOut(tween(240)) + scaleOut(tween(240), targetScale = 0.97f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val isDirect = status.path == OutputPath.DIRECT
            val t = status.track
            val stations = ArrayList<Station>(5)

            // 1 · The file
            val fileLine = t?.let { f ->
                listOfNotNull(
                    f.codecName,
                    f.bitsPerSample?.takeIf { f.isLossless }?.let { "$it-bit" },
                    f.sampleRate?.let { khz(it) },
                ).joinToString(" · ")
            } ?: "Nothing playing"
            stations += Station("The file", listOf(fileLine), shaped = false)

            // 2 · Decoder
            // 2.15.0: engineInUse changes first when the player is rebuilt; until the new sink reports, StudioControl.info
            // still describes the old engine, so info from the other engine is treated as not started yet.
            val classic = engineInUse == AndroidEngine.CLASSIC
            val si = studio?.takeIf { (it.engine == "Studio") != classic }
            val dec = decoder ?: if (isDirect) "FFmpeg · exact integer" else "Not started yet"
            stations += Station("Decoder", listOf(dec), shaped = false)

            // 3 · Engine
            val engineShaped: Boolean
            if (isDirect) {
                engineShaped = false
                stations += Station(
                    "Ondelune Direct",
                    listOf(if (status.directActive) "Direct · untouched" else "Direct", "Bit-perfect · no EQ · no resampler · no software volume"),
                    shaped = false,
                )
            } else if (classic) {
                engineShaped = true
                stations += Station(
                    "Classic 16-bit",
                    listOf("16-bit integer · Android's mixer converts the rate"),
                    shaped = true,
                    note = "The sound is reduced here",
                )
            } else {
                val parts = ArrayList<String>()
                if (si != null) {
                    parts += if (si.eqOn) "EQ on · pre-gain " + String.format(Locale.US, "%.1f dB", si.preGainDb) else "EQ off"
                    parts += if (si.resampling) "HQ resampler · ${khz(si.inRate)} → ${khz(si.outRate)}" else "No resampling"
                    parts += "32-bit float"
                    level?.let { parts += "Levelling " + String.format(Locale.US, "%+.1f dB", it) }
                } else {
                    parts += "Studio · waiting for the first track"
                }
                engineShaped = si != null && (si.eqOn || si.resampling || level != null)
                stations += Station("Studio", listOf(parts.joinToString(" · ")), shaped = engineShaped, note = if (engineShaped) "The sound is shaped here" else null)
            }

            // 4 · The link
            if (isDirect) {
                val f = direct.format
                val parts = ArrayList<String>()
                parts += "USB isochronous"
                if (f != null) parts += "${f.alt.bits}-bit in ${f.alt.subslot}-byte slot"
                val vr = direct.verifiedRate
                if (vr != null) parts += khz(vr) + if (direct.rateVerified) " read back" else " set"
                stations += Station("USB link", listOf(parts.joinToString(" · ")), shaped = false)
            } else {
                val mixer = si?.mixerRate
                val parts = ArrayList<String>()
                parts += if (samsung) "Android mixer · Samsung sound welcome" else "Android mixer"
                if (mixer != null) parts += khz(mixer)
                if (status.deviceIsUsb) parts += "USB (Android driver)"
                stations += Station("Android link", listOf(parts.joinToString(" · ")), shaped = true, note = if (samsung) "Samsung's effects may act here" else null)
            }

            // 5 · Device
            val deviceName = (if (isDirect) direct.deviceName else null) ?: status.deviceName
            stations += Station(if (isDirect) "Your DAC" else "Your ears", listOf(deviceName.replaceFirstChar { it.uppercase() }), shaped = false)

            val untouched = isDirect && status.directActive && !engineShaped
            val seal = when {
                untouched -> "Untouched from file to ear"
                isDirect -> "Direct · awaiting the DAC"
                classic -> "Shaped by Android · Classic"
                si == null -> "Studio · waiting for the first track"
                engineShaped -> "Shaped by you · Studio"
                else -> "Through Android's mixer · Studio"
            }

            Box(
                Modifier
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .widthIn(max = 460.dp)
                    .heightIn(max = maxH)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Brush.linearGradient(Walnut))
                    .border(1.dp, Color(0xFF1A0E06), RoundedCornerShape(26.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(12.dp),
            ) {
                Column(
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.verticalGradient(Velvet))
                        .border(1.5.dp, Brush.verticalGradient(listOf(BrassBright, Brass, Color(0xFF8A6A30))), RoundedCornerShape(20.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                ) {
                    Text(
                        "Signal Path",
                        color = BrassBright, fontFamily = skin.display, fontSize = 34.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(18.dp))
                    stations.forEachIndexed { i, s ->
                        StationRow(s, first = i == 0, last = i == stations.lastIndex)
                    }
                    Spacer(Modifier.height(18.dp))
                    WaxSeal(seal, shaped = !untouched)
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        GoldButton("Close", filled = true) { SignalPathUi.open = false }
                    }
                }
            }
        }
    }
}

@Composable
private fun StationRow(s: Station, first: Boolean, last: Boolean) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Canvas(Modifier.width(40.dp).fillMaxHeight()) {
            val cx = size.width / 2f
            val r = 13.dp.toPx()
            val cy = r + 2.dp.toPx()
            val lw = 1.4.dp.toPx()
            if (!first) drawLine(Brass.copy(alpha = 0.7f), Offset(cx, 0f), Offset(cx, cy - r), lw)
            if (!last) {
                drawLine(Brass.copy(alpha = 0.7f), Offset(cx, cy + r), Offset(cx, size.height), lw)
                // a small gold tick halfway to the next station
                val ty = (cy + r + size.height) / 2f
                drawCircle(Brush.radialGradient(listOf(BrassBright.copy(alpha = 0.8f), Color.Transparent), Offset(cx, ty), 6.dp.toPx()), 6.dp.toPx(), Offset(cx, ty))
                drawLine(BrassBright, Offset(cx - 3.dp.toPx(), ty), Offset(cx + 3.dp.toPx(), ty), 1.dp.toPx())
            }
            val c = if (s.shaped) Amber else Brass
            drawCircle(Color.Black.copy(alpha = 0.45f), r, Offset(cx, cy + 1.5.dp.toPx()))
            drawCircle(
                Brush.radialGradient(listOf(if (s.shaped) Color(0xFFFFC46B) else BrassBright, c, c.copy(red = c.red * 0.6f, green = c.green * 0.6f, blue = c.blue * 0.6f)), Offset(cx - r * 0.3f, cy - r * 0.3f), r * 1.4f),
                r, Offset(cx, cy),
            )
            drawCircle(Color.White.copy(alpha = 0.35f), r, Offset(cx, cy), style = Stroke(0.8f))
            val p = Path().apply {
                moveTo(cx - r * 0.42f, cy + r * 0.02f)
                lineTo(cx - r * 0.1f, cy + r * 0.34f)
                lineTo(cx + r * 0.45f, cy - r * 0.32f)
            }
            drawPath(p, Color(0xFF2A1A08), style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.padding(bottom = if (last) 0.dp else 18.dp)) {
            Text(s.title, color = Ivory, fontFamily = skin.display, fontSize = 22.sp, maxLines = 2)
            s.lines.forEach { Text(it, color = Brass, fontFamily = skin.body, fontSize = 13.sp) }
            val n = s.note
            if (n != null) Text(n, color = Amber, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp)
        }
    }
}

@Composable
private fun WaxSeal(text: String, shaped: Boolean) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.CenterStart) {
            Box(
                Modifier
                    .padding(start = 30.dp)
                    .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
                    .background(Brush.verticalGradient(listOf(BrassBright, Brass, Color(0xFF9A7738))))
                    .padding(start = 38.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
            ) {
                // v2.2.0 polish: on the cover screen (and at font scale 1.3) one line was cut off mid-word; allow two.
                Text(text, color = Color(0xFF2A1A08), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Canvas(Modifier.size(60.dp)) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = size.minDimension / 2f
                val wax = if (shaped) Color(0xFFC07A22) else Color(0xFFBF9446)
                // a slightly wavy wax rim
                val rim = Path()
                val n = 36
                for (k in 0..n) {
                    val a = (k.toFloat() / n) * 2f * Math.PI.toFloat()
                    val rr = r * (0.93f + 0.05f * kotlin.math.sin(a * 7f))
                    val x = cx + rr * kotlin.math.cos(a)
                    val y = cy + rr * kotlin.math.sin(a)
                    if (k == 0) rim.moveTo(x, y) else rim.lineTo(x, y)
                }
                rim.close()
                drawPath(rim, Brush.radialGradient(listOf(Color(0xFFF2D28E), wax, Color(0xFF6E4A16)), Offset(cx - r * 0.3f, cy - r * 0.3f), r * 1.5f))
                drawCircle(Color(0xFF5A3A10).copy(alpha = 0.6f), r * 0.66f, Offset(cx, cy), style = Stroke(1.2.dp.toPx()))
                // the crescent moon
                val moon = Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(Offset(cx, cy), r * 0.36f))
                }
                val bite = Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(Offset(cx + r * 0.16f, cy - r * 0.1f), r * 0.32f))
                }
                val crescent = Path().apply { op(moon, bite, androidx.compose.ui.graphics.PathOperation.Difference) }
                drawPath(crescent, Color(0xFF5A3A10).copy(alpha = 0.85f))
                drawCircle(Color(0xFF5A3A10).copy(alpha = 0.85f), 1.6.dp.toPx(), Offset(cx + r * 0.3f, cy - r * 0.3f))
            }
        }
    }
}
