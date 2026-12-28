package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.AutoEq
import com.ondelune.player.audio.EqBand
import com.ondelune.player.audio.EqMath
import com.ondelune.player.audio.EqPresets
import com.ondelune.player.audio.EqSettings
import com.ondelune.player.audio.FilterType
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
private fun EqFrame(title: String, subtitle: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    val skin = LocalSkin.current
    val path by AudioBus.path.collectAsState()
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFA0B0D12), Color(0xFF040506))))
            .tap { }
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = skin.text, fontFamily = skin.display, fontSize = 26.sp)
                    Text(subtitle, color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp)
                }
                GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp, onClick = onClose)
            }
            if (path == OutputPath.DIRECT) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Ondelune Direct is on: the app EQ is bypassed and the DAC receives the file untouched. Use your DAC's own EQ, or switch to the Android path to hear these settings.",
                    color = LampGreen.copy(alpha = 0.85f), fontSize = 13.sp, fontFamily = skin.body,
                )
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

/** The 10-band graphic EQ as a vintage rack faceplate with metal slider caps. */
@Composable
fun GraphicEqScreen(state: AppState) {
    val ui = state.ui
    AnimatedVisibility(ui.eqScreen == EqScreen.GRAPHIC, enter = fadeIn(tween(260)), exit = fadeOut(tween(260))) {
        val skin = LocalSkin.current
        val view = LocalView.current
        val storeVersion by Store.version.collectAsState()
        val eq = remember(storeVersion) { Store.eq() }
        val userPresets = remember(storeVersion) { Store.eqPresets() }
        var presetName by remember { mutableStateOf("") }
        // v2.2.0 final: the gain readout stood still while a fader moved (it showed only the saved value); it follows the cap now.
        var live by remember { mutableStateOf<Pair<Int, Float>?>(null) }
        EqFrame("Graphic EQ", "Ten bands, ±12 dB", { ui.eqScreen = null }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallCaps("Power", skin.textDim)
                Spacer(Modifier.width(8.dp))
                MetalToggle(eq.graphicOn) { Store.setEq(eq.copy(graphicOn = it)) }
            }
            Spacer(Modifier.height(12.dp))
            // Faceplate
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF3A3D44), Color(0xFF1C1E23))))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    var y = 0f
                    while (y < size.height) {
                        drawLine(Color.White.copy(alpha = 0.025f), Offset(0f, y), Offset(size.width, y), 1f)
                        y += 3f
                    }
                    for (p in listOf(Offset(14f, 14f), Offset(size.width - 14f, 14f), Offset(14f, size.height - 14f), Offset(size.width - 14f, size.height - 14f))) {
                        drawCircle(Color(0xFF8C9098), 6f, p)
                        drawCircle(Color.Black.copy(alpha = 0.5f), 6f, p, style = Stroke(1f))
                    }
                }
                Row(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (i in 0 until 10) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            // v2.2.0 polish: "+12.0" in a ~29 dp column wrapped at font scale 1.3 on the cover screen; one line, held to 9 dp.
                            val shown = live?.takeIf { it.first == i }?.second ?: eq.graphic.getOrElse(i) { 0f }
                            Text("${shown.let { if (it > 0) "+" else "" }}${"%.1f".format(shown)}", color = skin.accentBright, fontSize = with(LocalDensity.current) { 9.dp.toSp() }, fontFamily = skin.body, maxLines = 1, softWrap = false)
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                SliderFader(eq.graphic.getOrElse(i) { 0f }, enabled = eq.graphicOn, onLive = { lv -> live = if (lv == null) null else i to lv }) { v ->
                                    val g = eq.graphic.toMutableList()
                                    while (g.size < 10) g += 0f
                                    g[i] = v
                                    Store.setEq(eq.copy(graphic = g))
                                }
                            }
                            Engraved(EqMath.GRAPHIC_LABELS[i], size = 9.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            SmallCaps("Presets", skin.textDim)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((n, gains) in EqPresets.graphic) {
                    Chip(n, eq.graphic == gains) {
                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        Store.setEq(eq.copy(graphic = gains, graphicOn = true))
                    }
                }
                for ((n, gains) in userPresets) {
                    Chip(n, eq.graphic == gains) { Store.setEq(eq.copy(graphic = gains, graphicOn = true)) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FieldText(presetName, { presetName = it }, "Name this curve…", Modifier.weight(1f), fontSize = 17.sp)
                GoldButton("Save preset", enabled = presetName.isNotBlank()) {
                    Store.saveEqPreset(presetName.trim(), eq.graphic)
                    state.toast("Preset “${presetName.trim()}” saved")
                    presetName = ""
                }
            }
            if (userPresets.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in userPresets.keys) Chip("Remove $n", false) { Store.deleteEqPreset(n) }
                }
            }
        }
    }
}

/** A vertical fader with a metal cap. */
@Composable
private fun SliderFader(value: Float, enabled: Boolean, onLive: (Float?) -> Unit = {}, onChange: (Float) -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    var local by remember { mutableStateOf<Float?>(null) }
    val latest by rememberUpdatedState(value)
    val commit by rememberUpdatedState(onChange)
    val live by rememberUpdatedState(onLive)
    val v = local ?: value
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { local = latest },
                    onDragEnd = {
                        local?.let { commit((it * 2).roundToInt() / 2f) }
                        local = null
                        live(null)
                    },
                    onDragCancel = {
                        local = null
                        live(null)
                    },
                ) { change, dy ->
                    change.consume()
                    if (size.height <= 0) return@detectVerticalDragGestures
                    val before = local ?: latest
                    val nv = (before - dy / size.height * 24f).coerceIn(-12f, 12f)
                    if ((nv * 2).roundToInt() != (before * 2).roundToInt()) view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    local = nv
                    live((nv * 2).roundToInt() / 2f)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onDoubleTap = { commit(0f) })
            },
    ) {
        val cx = size.width / 2
        val top = size.height * 0.05f
        val bottom = size.height * 0.95f
        drawRoundRect(Color.Black.copy(alpha = 0.7f), Offset(cx - 2.5f, top), Size(5f, bottom - top), CornerRadius(2.5f))
        for (k in 0..8) {
            val y = top + (bottom - top) * k / 8f
            drawLine(Color.White.copy(alpha = if (k == 4) 0.5f else 0.15f), Offset(cx - size.width * 0.32f, y), Offset(cx - size.width * 0.18f, y), 1f)
        }
        val y = top + (bottom - top) * (1f - (v + 12f) / 24f)
        val capW = size.width * 0.62f
        val capH = 22f * density
        drawRoundRect(Color.Black.copy(alpha = 0.5f), Offset(cx - capW / 2 + 2f, y - capH / 2 + 4f), Size(capW, capH), CornerRadius(3f))
        drawRoundRect(
            Brush.verticalGradient(listOf(Color(0xFFE8EAEE), Color(0xFF9A9EA6), Color(0xFFD5D8DD)), y - capH / 2, y + capH / 2),
            Offset(cx - capW / 2, y - capH / 2), Size(capW, capH), CornerRadius(3f),
        )
        drawLine(if (enabled) skin.accent else Color(0xFF555555), Offset(cx - capW / 2 + 3f, y), Offset(cx + capW / 2 - 3f, y), 2f)
    }
}

/** The parametric EQ: bands with type, frequency, gain and Q, plus the gold response curve and AutoEQ import. */
@Composable
fun ParametricEqScreen(state: AppState) {
    val ui = state.ui
    // The last Settings "AutoEQ › Import" request already answered, so a recomposition never opens the picker again.
    var consumedImport by remember { mutableStateOf(ui.eqImportRequest) }
    AnimatedVisibility(ui.eqScreen == EqScreen.PARAMETRIC, enter = fadeIn(tween(260)), exit = fadeOut(tween(260))) {
        val skin = LocalSkin.current
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val storeVersion by Store.version.collectAsState()
        val eq = remember(storeVersion) { Store.eq() }
        val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val parsed = withContext(Dispatchers.IO) {
                        runCatching {
                            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                            var fileName: String? = null
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                if (c.moveToFirst()) fileName = c.getString(0)
                            }
                            AutoEq.parse(text, fileName)
                        }.getOrNull()
                    }
                    if (parsed == null) {
                        state.toast("That file has no AutoEQ filters")
                    } else {
                        // 2.16.0: applied onto the EQ as it is now, not the snapshot taken before the file was read.
                        Store.setEq(Store.eq().copy(paramOn = true, bands = parsed.bands, preamp = parsed.preamp, profileName = parsed.profileName))
                        state.toast("Loaded ${parsed.profileName}")
                    }
                }
            }
        }
        val importRequest = ui.eqImportRequest
        LaunchedEffect(importRequest) {
            if (importRequest != consumedImport) {
                consumedImport = importRequest
                importer.launch(arrayOf("text/plain", "*/*"))
            }
        }
        EqFrame("Parametric EQ", eq.profileName?.let { "Profile: $it" } ?: "Up to ten bands with a pre-amp", { ui.eqScreen = null }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallCaps("Power", skin.textDim)
                Spacer(Modifier.width(8.dp))
                MetalToggle(eq.paramOn) { Store.setEq(eq.copy(paramOn = it)) }
                Spacer(Modifier.weight(1f))
                GoldButton("Import AutoEQ") { importer.launch(arrayOf("text/plain", "*/*")) }
            }
            Text(
                "Get your IEM's file from the AutoEQ project, e.g. search 'LetShuoer S12 Pro ParametricEQ.txt'",
                color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body, modifier = Modifier.padding(vertical = 8.dp),
            )
            ResponseCurve(eq)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallCaps("Pre-amp", skin.textDim, Modifier.width(90.dp))
                Stepper("%.1f dB".format(eq.preamp), { Store.setEq(eq.copy(preamp = (eq.preamp - 0.5f).coerceIn(-24f, 12f))) }, { Store.setEq(eq.copy(preamp = (eq.preamp + 0.5f).coerceIn(-24f, 12f))) })
            }
            Spacer(Modifier.height(10.dp))
            eq.bands.forEachIndexed { i, b ->
                BandRow(i, b, onChange = { nb ->
                    val list = eq.bands.toMutableList()
                    list[i] = nb
                    Store.setEq(eq.copy(bands = list))
                }, onRemove = {
                    Store.setEq(eq.copy(bands = eq.bands.filterIndexed { k, _ -> k != i }))
                })
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("+ Add band", enabled = eq.bands.size < 10) { Store.setEq(eq.copy(bands = eq.bands + EqBand())) }
                GoldButton("Reset") { Store.setEq(eq.copy(bands = emptyList(), preamp = 0f, profileName = null)) }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    val skin = LocalSkin.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(Glyph.BACK, skin.accent, 14.dp, onClick = onMinus)
        // v2.2.0 polish: "20.00 kHz" wrapped in a fixed 78 dp at large font sizes; grow instead (the row scrolls).
        Text(label, color = skin.text, fontSize = 14.sp, fontFamily = skin.body, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.widthIn(min = 78.dp))
        Box(Modifier.padding(0.dp)) {
            GlyphIcon(Glyph.PLUS, skin.accent, 14.dp, onClick = onPlus)
        }
    }
}

@Composable
private fun BandRow(i: Int, b: EqBand, onChange: (EqBand) -> Unit, onRemove: () -> Unit) {
    val skin = LocalSkin.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, skin.accent.copy(alpha = 0.15f), RoundedCornerShape(10.dp))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}", color = skin.accent, fontFamily = skin.display, fontSize = 18.sp, modifier = Modifier.width(24.dp))
            Chip(b.type.label, true) {
                val types = FilterType.entries
                onChange(b.copy(type = types[(b.type.ordinal + 1) % types.size]))
            }
            Spacer(Modifier.width(8.dp))
            Chip(if (b.enabled) "On" else "Off", b.enabled) { onChange(b.copy(enabled = !b.enabled)) }
            Spacer(Modifier.weight(1f))
            GlyphIcon(Glyph.CLOSE, skin.textDim, 14.dp, onClick = onRemove)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            SmallCaps("Freq", skin.textDim)
            Stepper(
                if (b.freq >= 1000) "%.2f kHz".format(b.freq / 1000f) else "%.0f Hz".format(b.freq),
                { onChange(b.copy(freq = (b.freq / 1.0595f).coerceIn(20f, 20000f))) },
                { onChange(b.copy(freq = (b.freq * 1.0595f).coerceIn(20f, 20000f))) },
            )
            if (b.type.hasGain) {
                SmallCaps("Gain", skin.textDim)
                Stepper("%.1f dB".format(b.gain), { onChange(b.copy(gain = (b.gain - 0.5f).coerceIn(-24f, 24f))) }, { onChange(b.copy(gain = (b.gain + 0.5f).coerceIn(-24f, 24f))) })
            }
            SmallCaps("Q", skin.textDim)
            Stepper("%.2f".format(b.q), { onChange(b.copy(q = (b.q / 1.12f).coerceIn(0.1f, 20f))) }, { onChange(b.copy(q = (b.q * 1.12f).coerceIn(0.1f, 20f))) })
        }
    }
}

/** The combined frequency response, 20 Hz to 20 kHz, drawn in gold. */
@Composable
fun ResponseCurve(eq: EqSettings) {
    val skin = LocalSkin.current
    val fs = 48000
    // What is heard: the DSP skips the bands and the pre-amp while the parametric power is off.
    val filters = remember(eq) { EqMath.filters(eq, fs) }
    val pre = EqMath.preampDb(eq)
    // A faint preview of the parametric correction while its power is off.
    val preview = remember(eq) { if (eq.paramOn) null else EqMath.filters(eq.copy(paramOn = true), fs) }
    val previewPre = if (eq.paramOn) 0f else eq.preamp
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(180.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF07080C))
            .border(1.dp, skin.accent.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
    ) {
        val w = size.width
        val h = size.height
        val range = 15f
        fun yOf(db: Double) = (h / 2 - (db.toFloat() / range) * (h / 2) * 0.9f).coerceIn(0f, h)
        for (db in listOf(-12, -6, 0, 6, 12)) {
            val y = yOf(db.toDouble())
            drawLine(Color.White.copy(alpha = if (db == 0) 0.2f else 0.07f), Offset(0f, y), Offset(w, y), 1f)
        }
        for (f in listOf(50, 100, 200, 500, 1000, 2000, 5000, 10000)) {
            val x = (log10(f / 20.0) / 3.0).toFloat() * w
            drawLine(Color.White.copy(alpha = 0.06f), Offset(x, 0f), Offset(x, h), 1f)
        }
        val steps = 160
        if (preview != null) {
            val ghost = Path()
            for (k in 0..steps) {
                val f = 20.0 * 10.0.pow(3.0 * k / steps)
                val x = w * k / steps
                val y = yOf(EqMath.responseDb(preview, previewPre, f, fs))
                if (k == 0) ghost.moveTo(x, y) else ghost.lineTo(x, y)
            }
            drawPath(ghost, skin.accentBright.copy(alpha = 0.25f), style = Stroke(1.5f, cap = StrokeCap.Round))
        }
        val path = Path()
        for (k in 0..steps) {
            val f = 20.0 * 10.0.pow(3.0 * k / steps)
            val db = EqMath.responseDb(filters, pre, f, fs)
            val x = w * k / steps
            val y = yOf(db)
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, skin.accent.copy(alpha = 0.25f), style = Stroke(6f, cap = StrokeCap.Round))
        drawPath(path, skin.accentBright, style = Stroke(2f, cap = StrokeCap.Round))
    }
}
