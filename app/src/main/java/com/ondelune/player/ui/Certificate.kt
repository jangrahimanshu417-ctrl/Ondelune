package com.ondelune.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.CertificateCapture
import com.ondelune.player.audio.CertificateVerifier
import com.ondelune.player.audio.Comparison
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.StudioControl
import com.ondelune.player.audio.khz
import com.ondelune.player.library.Track
import com.ondelune.player.library.TrackQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What a certificate says, line by line (built once per result; rendered to a bitmap). */
class CertificateContent(
    val subtitle: String,
    val rows: List<Pair<String, String>>,
    val result: String,
    val passed: Boolean,
    val sealWord: String,
    val stamped: Long,
)

/** The certificate overlay's state (v0.7). One per process; the interface thread owns it. */
object CertificateUi {
    enum class Phase { IDLE, LISTENING, COMPARING, DONE, NOTICE }

    var open by mutableStateOf(false)
    var phase by mutableStateOf(Phase.IDLE)
    var progress by mutableFloatStateOf(0f)
    var content by mutableStateOf<CertificateContent?>(null)
    var notice by mutableStateOf<String?>(null)
    var runId by mutableIntStateOf(0)

    @Volatile var verifyProgress: Float = 0f

    fun close() {
        open = false
        phase = Phase.IDLE
    }

    /** Opens the right sheet for the path in use: a verification in Direct, the honest report elsewhere. */
    fun openFor(state: AppState) {
        val status = AudioBus.status.value
        val d = DirectEngine.ui.value
        val track = state.current
        content = null
        notice = null
        progress = 0f
        open = true
        if (status.path != OutputPath.DIRECT || !d.open) {
            content = androidReport(track)
            phase = Phase.DONE
            return
        }
        val why = directBlocker(state, track)
        if (why != null) {
            notice = why
            phase = Phase.NOTICE
            return
        }
        phase = Phase.LISTENING
        runId++
    }

    /** Why a Direct verification cannot run right now; null when it can. */
    private fun directBlocker(state: AppState, track: Track?): String? {
        val d = DirectEngine.ui.value
        if (track == null) return "Play a track in Ondelune Direct, then press a certificate."
        if (!TrackQuality.isLossless(track)) {
            return "Bit-perfect verification needs a lossless file (FLAC, ALAC, WAV or AIFF). Two lossy decoders may round differently, so a comparison would prove nothing."
        }
        if (track.codec == "DSD") return "DSD is converted to PCM before the DAC, so it cannot be bit-perfect."
        if (!state.now.isPlaying || !d.streaming || d.format == null) return "Play the track first: the certificate listens to what the DAC receives."
        val left = state.now.durationMs - state.positionMs()
        if (state.now.durationMs > 0L && left < (CertificateCapture.WINDOW_SEC + 3) * 1000L) {
            return "Too close to the end of the track. Try again earlier in a song."
        }
        return null
    }
}

private val INK = Color(0xFF2A2116)
private val INK_DIM = Color(0xFF6E5D45)
private val OXBLOOD = Color(0xFF7A2E22)

/** A small engraved brass plaque with a seal: opens the signal certificate (v0.7). Dimmed outside Direct, but it still opens the honest sheet. */
@Composable
fun SignalCertificateButton(state: AppState, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val status by AudioBus.status.collectAsState()
    val direct = status.path == OutputPath.DIRECT
    val shape = RoundedCornerShape(7.dp)
    RegisterPress(true) { CertificateUi.openFor(state) }
    val brass = if (direct) {
        Brush.verticalGradient(listOf(lerp(skin.accentBright, Color.White, 0.22f), skin.accentBright, skin.accent, lerp(skin.accent, Color.Black, 0.28f)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFF8E8A80), Color(0xFF6F6B63), Color(0xFF55524C)))
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .shadow(4.dp, shape)
                .clip(shape)
                .background(brass)
                .border(1.dp, Color.White.copy(alpha = if (direct) 0.45f else 0.2f), shape)
                .tap {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    CertificateUi.openFor(state)
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension * 0.46f
                drawCircle(Color.Black.copy(alpha = 0.35f), r, c + Offset(0.8f, 1.2f))
                drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), c - Offset(r * 0.4f, r * 0.4f), r * 1.4f), r, c)
                drawCircle(INK.copy(alpha = 0.75f), r, c, style = Stroke(1.2f))
                drawCircle(INK.copy(alpha = 0.55f), r * 0.72f, c, style = Stroke(0.8f))
                for (i in 0 until 16) {
                    val a = i * (2.0 * PI / 16)
                    drawCircle(INK.copy(alpha = 0.6f), r * 0.07f, c + Offset((cos(a) * r * 0.86f).toFloat(), (sin(a) * r * 0.86f).toFloat()))
                }
                drawCircle(INK.copy(alpha = 0.85f), r * 0.38f, c + Offset(-r * 0.06f, 0f))
                drawCircle(if (direct) skin.accentBright else Color(0xFF77736B), r * 0.34f, c + Offset(r * 0.12f, -r * 0.06f))
            }
            Spacer(Modifier.width(9.dp))
            Box {
                Text("Signal certificate", color = Color.White.copy(alpha = 0.35f), fontFamily = skin.display, fontSize = 16.sp, modifier = Modifier.padding(top = 1.dp), maxLines = 1)
                Text("Signal certificate", color = INK, fontFamily = skin.display, fontSize = 16.sp, maxLines = 1)
            }
        }
        if (!direct) {
            Text(
                "Bit-perfect proof needs Ondelune Direct. Tap to see why this path is not.",
                color = skin.textDim,
                fontFamily = skin.body,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp).widthIn(max = 300.dp),
            )
        }
    }
}

/** The certificate itself, over the dimmed room (v0.7). Root composes it next to the other overlays. */
@Composable
fun CertificateOverlay(state: AppState) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val ui = CertificateUi
    val reduce = rememberReduceMotion() || state.motion.reduceMotion
    val scope = rememberCoroutineScope()
    BackHandler(enabled = ui.open) { ui.close() }

    // The verification run: capture in Direct, then the independent decode and the comparison.
    LaunchedEffect(ui.runId) {
        if (ui.runId == 0 || ui.phase != CertificateUi.Phase.LISTENING) return@LaunchedEffect
        val track = state.current
        val d = DirectEngine.ui.value
        val f = d.format
        if (track == null || f == null) {
            ui.notice = "The stream stopped before the certificate could listen."
            ui.phase = CertificateUi.Phase.NOTICE
            return@LaunchedEffect
        }
        val s = CertificateCapture.arm(f.rate, f.alt.frameBytes, track.uri)
        if (s == null) {
            ui.notice = "Not enough memory for the capture window."
            ui.phase = CertificateUi.Phase.NOTICE
            return@LaunchedEffect
        }
        val posAtArm = state.positionMs()
        val before = DirectEngine.counters()
        try {
            while (true) {
                delay(80)
                ui.progress = s.progress
                if (s.state == CertificateCapture.DONE) break
                if (s.state == CertificateCapture.ABORTED) {
                    ui.notice = CertificateCapture.abortText(s.abortWhy) + " Try again."
                    ui.phase = CertificateUi.Phase.NOTICE
                    return@LaunchedEffect
                }
                if (!ui.open) return@LaunchedEffect
                if (android.os.SystemClock.elapsedRealtime() - s.armedAt > 25_000L) {
                    ui.notice = "The music did not reach the DAC (paused?). Nothing was certified."
                    ui.phase = CertificateUi.Phase.NOTICE
                    return@LaunchedEffect
                }
            }
        } finally {
            CertificateCapture.disarm(s)
        }
        val after = DirectEngine.counters()
        val hintUs = (posAtArm + (s.firstTapAt - s.armedAt).coerceAtLeast(0L)) * 1000L + s.leadFrames * 1_000_000L / s.rate
        ui.phase = CertificateUi.Phase.COMPARING
        ui.progress = 0f
        CertificateUi.verifyProgress = 0f
        val ticker = scope.launch {
            while (isActive) {
                ui.progress = CertificateUi.verifyProgress
                delay(100)
            }
        }
        val app = context.applicationContext
        val outcome: Result<Comparison> = try {
            withContext(Dispatchers.Default) {
                val job = this
                runCatching {
                    CertificateVerifier.verify(app, s, hintUs, { p -> CertificateUi.verifyProgress = p }, { !job.isActive || !CertificateUi.open })
                }
            }
        } finally {
            ticker.cancel()
        }
        if (!ui.open) return@LaunchedEffect
        val cmp = outcome.getOrNull()
        if (cmp == null) {
            val e = outcome.exceptionOrNull()
            ui.notice = "The comparison failed: ${e?.message ?: e?.javaClass?.simpleName ?: "unknown error"}"
            ui.phase = CertificateUi.Phase.NOTICE
            return@LaunchedEffect
        }
        ui.content = directCertificate(track, s, cmp, before, after)
        ui.phase = CertificateUi.Phase.DONE
    }

    val shown = ui.open
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            shown,
            enter = if (reduce) fadeIn(tween(0)) else fadeIn(tween(320)),
            exit = if (reduce) fadeOut(tween(0)) else fadeOut(tween(260)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .pointerInput(Unit) { detectTapGestures { if (ui.phase == CertificateUi.Phase.DONE || ui.phase == CertificateUi.Phase.NOTICE) ui.close() } }
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                contentAlignment = Alignment.Center,
            ) {
                when (ui.phase) {
                    CertificateUi.Phase.LISTENING, CertificateUi.Phase.COMPARING -> VerifyingRing(ui.phase == CertificateUi.Phase.LISTENING, ui.progress)
                    CertificateUi.Phase.NOTICE -> NoticeCard(ui.notice ?: "")
                    CertificateUi.Phase.DONE -> ui.content?.let { CertificateCard(it) }
                    CertificateUi.Phase.IDLE -> Unit
                }
            }
        }
    }
}

@Composable
private fun VerifyingRing(listening: Boolean, progress: Float) {
    val skin = LocalSkin.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.pointerInput(Unit) { detectTapGestures { } }) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(132.dp)) {
                drawProgressRing(progress, skin.accentBright, skin.accent.copy(alpha = 0.18f), 3.dp.toPx())
            }
            Text(if (listening) "Listening…" else "Comparing…", color = skin.text, fontFamily = skin.display, fontSize = 20.sp)
        }
        Spacer(Modifier.padding(top = 14.dp))
        Text(
            if (listening) "Capturing 8 seconds of exactly what the DAC receives" else "Decoding the file again, independently, and comparing every byte",
            color = skin.textDim,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 300.dp),
        )
        Spacer(Modifier.padding(top = 18.dp))
        GoldButton("Cancel") { CertificateUi.close() }
    }
}

@Composable
private fun NoticeCard(text: String) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(6.dp)
    Column(
        Modifier
            .padding(28.dp)
            .widthIn(max = 420.dp)
            .shadow(18.dp, shape)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFFF5EEDD), Color(0xFFE9DEC6))))
            .border(1.dp, skin.accent.copy(alpha = 0.8f), shape)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Signal certificate", color = INK, fontFamily = skin.display, fontSize = 24.sp)
        Spacer(Modifier.padding(top = 8.dp))
        Text(text, color = INK_DIM, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.padding(top = 16.dp))
        GoldButton("Close") { CertificateUi.close() }
    }
}

@Composable
private fun CertificateCard(content: CertificateContent) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val bitmap by produceState<Bitmap?>(null, content, skin) {
        value = withContext(Dispatchers.Default) {
            runCatching { CertificateArt.render(content, 1200, skin.canvasDisplay, skin.canvasDisplayItalic, skin.canvasBody, skin.accent.toArgb(), skin.accentBright.toArgb()) }.getOrNull()
        }
    }
    Column(
        Modifier.pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(),
                contentDescription = "Certificate of Pressing: ${content.result}",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .weight(1f, fill = false) // v2.2.0 final2: the card yields height to the buttons (landscape cover/unfolded pushed Close off screen)
                    .widthIn(max = 560.dp)
                    .heightIn(max = (config.screenHeightDp * 0.78f).dp)
                    .shadow(22.dp, RoundedCornerShape(3.dp)),
            )
        } else {
            Canvas(Modifier.size(64.dp)) { drawProgressRing(0.25f, skin.accentBright, skin.accent.copy(alpha = 0.18f), 2.dp.toPx()) }
        }
        Spacer(Modifier.padding(top = 14.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) { // v2.2.0 final2: at font 1.3 the cover screen squeezed Close
            GoldButton("Share", enabled = bmp != null) {
                val b = bitmap ?: return@GoldButton
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { shareCertificate(context, b) }.isSuccess }
                    if (!ok) DirectEngine.notice.value = "The certificate could not be shared."
                }
            }
            GoldButton("Signal path") { SignalPathUi.open = true } // v0.9.5 T10
            GoldButton("Close", filled = true) { CertificateUi.close() }
        }
    }
}

/** Writes the PNG to the cache and offers it to the share sheet through Ondelune's FileProvider. */
private fun shareCertificate(context: Context, bmp: Bitmap) {
    val dir = File(context.cacheDir, "certificates").apply { mkdirs() }
    val file = File(dir, "ondelune-certificate.png")
    FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(send, "Share the certificate").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}

// ------------------------------------------------------------------ Content

private fun grouped(n: Long): String = String.format(Locale.US, "%,d", n)

/** v0.9.1: a file time as "1:23.4". */
private fun clockText(us: Long): String {
    val ms = us.coerceAtLeast(0L) / 1000L
    return String.format(Locale.US, "%d:%02d.%d", ms / 60_000L, (ms / 1000L) % 60L, (ms % 1000L) / 100L)
}

/** v0.9.1: [prefix] + "N LSB", or nothing when no size is known. */
private fun lsbText(lsb: Long, prefix: String): String = if (lsb <= 0L) "" else "$prefix${grouped(lsb)} LSB"

private fun recording(track: Track?): String = if (track == null) "Unknown" else "${track.title} · ${track.artist}"

private fun directCertificate(track: Track, s: CertificateCapture.Session, cmp: Comparison, before: LongArray, after: LongArray): CertificateContent {
    val d = DirectEngine.ui.value
    val probe = AudioBus.track.value
    val srcRate = cmp.sourceRate ?: s.rate
    val srcBits = probe?.bitsPerSample?.takeIf { probe.isLossless } ?: s.srcBits
    val verified = d.verifiedRate
    val slot = s.altSubslot * 8
    val deliveredFmt = "${s.altBits}-bit" + (if (slot != s.altBits) " in $slot-bit slot" else "") + " · " +
        (verified?.let { khz(it) } ?: khz(s.rate)) + if (d.rateVerified) ", read back" else " (rate not read back)"
    val urb = (after[1] - before[1]).coerceAtLeast(0L)
    val under = (after[0] - before[0]).coerceAtLeast(0L)
    val packet = (after[2] - before[2]).coerceAtLeast(0L)
    val clean = urb == 0L && under == 0L && packet == 0L
    val seconds = s.frames.toDouble() / s.rate
    val rows = ArrayList<Pair<String, String>>()
    rows += "Recording" to recording(track)
    rows += "Source" to "${track.codec} $srcBits-bit · ${khz(srcRate)}"
    rows += "Delivered" to deliveredFmt
    rows += "Window" to String.format(Locale.US, "%.1f s · %s frames", seconds, grouped(s.frames.toLong()))
    cmp.startUs?.let { us ->
        val ms = us / 1000L
        rows += "From" to String.format(Locale.US, "%d:%02d.%03d into the track", ms / 60_000L, (ms / 1000L) % 60L, ms % 1000L)
    }
    rows += "Checksum · source" to (cmp.shaSource?.take(16) ?: "—")
    rows += "Checksum · delivered" to cmp.shaDelivered.take(16)
    rows += "Path" to "Ondelune Direct (USB, exclusive)"
    rows += "Clock" to (verified?.let { "${khz(it)} read back from the DAC" + if (d.rateVerified) "" else " (not confirmed)" } ?: "not read back")
    rows += "Volume" to if (d.hasVolume) "DAC hardware volume · no software gain" else "the DAC's own control · no software gain"
    rows += "Processing" to ("No EQ · " + if (srcRate == (verified ?: s.rate)) "no resampler" else "rate mismatch")
    rows += "Alt setting" to "${s.altNumber} · ${s.altBits}-bit in ${s.altSubslot}-byte slot"
    rows += "Stream" to "$urb URB errors · $under underruns · $packet packet errors"
    cmp.decoderName?.let { rows += "Cross-check" to "$it, ${cmp.referenceEncoding ?: "integer"}" }
    // v0.9.1: what the comparison found when it was not identical.
    val near = cmp.nearUs
    val start = cmp.startUs
    if (cmp.unavailable == null && !cmp.identical) {
        rows += "Diagnosis" to when {
            start != null -> "first at frame ${grouped(cmp.firstDiffFrame)}" + lsbText(cmp.maxDiffLsb, " · up to ")
            near != null -> "top 16 bits match at ${clockText(near)}"
            else -> "not found within ±${cmp.searchUs / 1_000_000L} s" + (cmp.hintUs?.let { " of ${clockText(it)}" } ?: "")
        }
    }
    val (result, passed) = when {
        cmp.unavailable != null -> (cmp.unavailable ?: "") to false
        cmp.identical && clean && d.rateVerified -> "Bit-perfect ✓" to true
        cmp.identical && !clean -> "Samples identical, but the stream reported errors" to false
        cmp.identical -> "Samples identical; the DAC rate was not read back" to false
        start == null && near == null -> "Not bit-identical: the captured stretch could not be located in the file" to false
        else -> ("Not bit-identical: aligned at ${clockText(start ?: near ?: 0L)}, ${grouped(cmp.diffFrames)} of ${grouped(s.frames.toLong())} frames differ" +
            lsbText(cmp.maxDiffLsb, " by up to ")) to false
    }
    return CertificateContent(
        subtitle = "Ondelune Direct · bit-perfect verification",
        rows = rows,
        result = result,
        passed = passed,
        sealWord = if (passed) "BIT-PERFECT" else "UNVERIFIED",
        stamped = System.currentTimeMillis(),
    )
}

/** Outside Direct: the honest "not bit-perfect by design" report, with what is actually in the path. */
private fun androidReport(track: Track?): CertificateContent {
    val st = AudioBus.status.value
    val si = StudioControl.info.value
    val classic = AudioBus.engineInUse.value == AndroidEngine.CLASSIC
    val probe = AudioBus.track.value
    val rows = ArrayList<Pair<String, String>>()
    rows += "Recording" to recording(track)
    rows += "Path" to st.headline
    rows += "Source" to (probe?.pathLabel() ?: "—")
    rows += "Decoder" to (AudioBus.decoder.value ?: "not started yet")
    if (si != null) {
        rows += "In" to "${si.inEncoding} · ${khz(si.inRate)}"
        rows += "Out" to if (si.engine == "Studio") "32-bit float · ${khz(si.outRate)} → Android mixer" else "16-bit · ${khz(si.outRate)} → Android mixer"
        if (si.engine == "Studio") rows += "Resampler" to if (si.resampling) "Ondelune HQ ${si.ratio}" else "idle (rates match)"
        rows += "EQ" to if (si.eqOn) "on" else "off"
        si.mixerRate?.let { rows += "Mixer rate" to khz(it) }
    }
    rows += "Route" to st.deviceName
    val why = when {
        classic -> "Not bit-perfect by design: Android's mixer is in the path, and Classic plays 16-bit"
        si != null && !si.resampling -> "Not bit-perfect by design: Android's mixer is in the path"
        else -> "Not bit-perfect by design: Android's mixer and Ondelune's HQ resampler are in the path"
    }
    return CertificateContent(
        subtitle = if (classic) "Android path · Classic · honest signal report" else "Android path · Studio · honest signal report",
        rows = rows,
        result = why,
        passed = false,
        sealWord = "UNVERIFIED",
        stamped = System.currentTimeMillis(),
    )
}

// ------------------------------------------------------------------ Drawing (android.graphics, once per result)

/** Draws the cream, heavy-stock certificate into a bitmap: used on screen and for sharing. */
object CertificateArt {
    private val grain: Bitmap by lazy {
        val n = 96
        val px = IntArray(n * n)
        val rnd = java.util.Random(7L)
        for (i in px.indices) {
            val a = 10 + rnd.nextInt(26)
            val v = if (rnd.nextBoolean()) 0x5A4630 else 0xFFFFFF
            px[i] = (a shl 24) or v
        }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    fun render(c: CertificateContent, w: Int, display: Typeface, italic: Typeface, body: Typeface, accent: Int, accentBright: Int): Bitmap {
        val W = w.toFloat()
        val m = W * 0.085f
        val rowH = W * 0.058f
        val rowsTop = W * 0.36f
        val rowsEnd = rowsTop + rowH * c.rows.size
        val resultY = rowsEnd + W * 0.075f
        // The result, set larger (v0.9.1: on two lines when it is long).
        val res = TextPaint(Paint.ANTI_ALIAS_FLAG)
        res.typeface = display
        res.color = if (c.passed) INK.toArgb() else OXBLOOD.toArgb()
        res.textAlign = Paint.Align.CENTER
        res.textSize = W * (if (c.passed) 0.05f else 0.032f)
        val resLines = resultLines(c.result, res, W - 2 * m)
        val extra = res.textSize * 1.3f * (resLines.size - 1)
        val h = (resultY + extra + W * 0.36f).toInt()
        val H = h.toFloat()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val ink = INK.toArgb()
        val inkDim = INK_DIM.toArgb()

        // Card stock with a fine deckle, paper grain and a soft vignette.
        val edge = deckle(W, H, W * 0.004f)
        val paper = Paint(Paint.ANTI_ALIAS_FLAG)
        paper.shader = LinearGradient(0f, 0f, W * 0.3f, H, 0xFFF6EFDF.toInt(), 0xFFE8DCC2.toInt(), Shader.TileMode.CLAMP)
        cv.drawPath(edge, paper)
        val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        grainPaint.shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        cv.drawPath(edge, grainPaint)
        val vignette = Paint(Paint.ANTI_ALIAS_FLAG)
        vignette.shader = RadialGradient(W / 2, H / 2, maxOf(W, H) * 0.75f, intArrayOf(0x00000000, 0x00000000, 0x2A5A4020), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        cv.drawPath(edge, vignette)

        // A fine double gold border with tiny corner lozenges.
        val gold = Paint(Paint.ANTI_ALIAS_FLAG)
        gold.style = Paint.Style.STROKE
        gold.color = accent
        val b1 = W * 0.035f
        val b2 = W * 0.047f
        gold.strokeWidth = W * 0.0028f
        cv.drawRect(b1, b1, W - b1, H - b1, gold)
        gold.strokeWidth = W * 0.0012f
        cv.drawRect(b2, b2, W - b2, H - b2, gold)
        gold.style = Paint.Style.FILL
        for ((x, y) in listOf(b2 to b2, W - b2 to b2, b2 to H - b2, W - b2 to H - b2)) lozenge(cv, x, y, W * 0.009f, gold)

        // Title, sub-line and a hairline with a lozenge.
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG)
        title.typeface = display
        title.color = ink
        title.textAlign = Paint.Align.CENTER
        title.textSize = W * 0.072f
        crescent(cv, W / 2, W * 0.125f, W * 0.022f, accent, accentBright, 0xFFEDE3CC.toInt())
        cv.drawText("Certificate of Pressing", W / 2, W * 0.225f, title)
        val sub = TextPaint(Paint.ANTI_ALIAS_FLAG)
        sub.typeface = italic
        sub.color = inkDim
        sub.textAlign = Paint.Align.CENTER
        sub.textSize = W * 0.031f
        cv.drawText(c.subtitle, W / 2, W * 0.272f, sub)
        val rule = Paint(Paint.ANTI_ALIAS_FLAG)
        rule.color = accent
        rule.strokeWidth = W * 0.0015f
        cv.drawLine(W * 0.25f, W * 0.305f, W * 0.47f, W * 0.305f, rule)
        cv.drawLine(W * 0.53f, W * 0.305f, W * 0.75f, W * 0.305f, rule)
        lozenge(cv, W / 2, W * 0.305f, W * 0.008f, rule)

        // Fields in small caps with dotted leaders.
        val label = TextPaint(Paint.ANTI_ALIAS_FLAG)
        label.typeface = body
        label.color = inkDim
        label.textSize = W * 0.0185f
        label.letterSpacing = 0.16f
        val value = TextPaint(Paint.ANTI_ALIAS_FLAG)
        value.typeface = display
        value.color = ink
        value.textSize = W * 0.029f
        value.textAlign = Paint.Align.RIGHT
        val dots = Paint(Paint.ANTI_ALIAS_FLAG)
        dots.color = (inkDim and 0x00FFFFFF) or (0x88 shl 24)
        val left = m
        val right = W - m
        for ((i, row) in c.rows.withIndex()) {
            val y = rowsTop + rowH * i + rowH * 0.62f
            val lab = row.first.uppercase(Locale.ROOT)
            cv.drawText(lab, left, y, label)
            val labEnd = left + label.measureText(lab) + W * 0.015f
            val maxValue = (right - labEnd - W * 0.04f).coerceAtLeast(W * 0.1f)
            val shownValue = TextUtils.ellipsize(row.second, value, maxValue, TextUtils.TruncateAt.END).toString()
            val valStart = right - value.measureText(shownValue) - W * 0.015f
            var x = labEnd
            val step = W * 0.0125f
            while (x < valStart) {
                cv.drawCircle(x, y - W * 0.002f, W * 0.0016f, dots)
                x += step
            }
            cv.drawText(shownValue, right, y, value)
        }

        val resLabel = TextPaint(label)
        resLabel.textAlign = Paint.Align.CENTER
        cv.drawText("RESULT", W / 2, rowsEnd + W * 0.025f, resLabel)
        for ((li, line) in resLines.withIndex()) cv.drawText(line, W / 2, resultY + res.textSize * 1.3f * li, res)

        // Date, the maker's line and the seal.
        val sealR = W * 0.125f
        val sealX = W - m - sealR
        val sealY = resultY + extra + W * 0.06f + sealR
        val date = TextPaint(label)
        date.textSize = W * 0.018f
        val stamp = SimpleDateFormat("d MMMM yyyy · HH:mm", Locale.getDefault()).format(Date(c.stamped))
        cv.drawText(stamp.uppercase(Locale.getDefault()), left, sealY - W * 0.01f, date)
        val maker = TextPaint(Paint.ANTI_ALIAS_FLAG)
        maker.typeface = italic
        maker.color = ink
        maker.textSize = W * 0.03f
        cv.drawText("Verified by Ondelune, pressed by hand", left, sealY + W * 0.04f, maker)
        seal(cv, sealX, sealY, sealR, c.passed, c.sealWord, body, accent, accentBright)
        return bmp
    }

    /** v0.9.1: the result on one line, or on two (split at ": " or a space), the second ellipsized if needed. */
    private fun resultLines(text: String, paint: TextPaint, maxW: Float): List<String> {
        if (paint.measureText(text) <= maxW) return listOf(text)
        val colon = text.indexOf(": ")
        var cut = -1
        if (colon > 0 && paint.measureText(text, 0, colon + 1) <= maxW) {
            cut = colon + 1
        } else {
            var sp = text.lastIndexOf(' ')
            while (sp > 0 && paint.measureText(text, 0, sp) > maxW) sp = text.lastIndexOf(' ', sp - 1)
            if (sp > 0) cut = sp
        }
        if (cut <= 0) return listOf(TextUtils.ellipsize(text, paint, maxW, TextUtils.TruncateAt.END).toString())
        val first = text.substring(0, cut).trim()
        val second = TextUtils.ellipsize(text.substring(cut).trim(), paint, maxW, TextUtils.TruncateAt.END).toString()
        return listOf(first, second)
    }

    private fun deckle(w: Float, h: Float, amp: Float): Path {
        val p = Path()
        val rnd = java.util.Random(11L)
        val step = w / 120f
        val inset = amp * 2f
        p.moveTo(inset, inset)
        var x = inset
        while (x < w - inset) {
            p.lineTo(x, inset + (rnd.nextFloat() - 0.5f) * amp * 2f); x += step
        }
        var y = inset
        while (y < h - inset) {
            p.lineTo(w - inset + (rnd.nextFloat() - 0.5f) * amp * 2f, y); y += step
        }
        x = w - inset
        while (x > inset) {
            p.lineTo(x, h - inset + (rnd.nextFloat() - 0.5f) * amp * 2f); x -= step
        }
        y = h - inset
        while (y > inset) {
            p.lineTo(inset + (rnd.nextFloat() - 0.5f) * amp * 2f, y); y -= step
        }
        p.close()
        return p
    }

    private fun lozenge(cv: android.graphics.Canvas, x: Float, y: Float, r: Float, paint: Paint) {
        val p = Path()
        p.moveTo(x, y - r)
        p.lineTo(x + r * 0.7f, y)
        p.lineTo(x, y + r)
        p.lineTo(x - r * 0.7f, y)
        p.close()
        val old = paint.style
        paint.style = Paint.Style.FILL
        cv.drawPath(p, paint)
        paint.style = old
    }

    /** A crescent: a disc with an offset disc taken out. */
    private fun crescentPath(x: Float, y: Float, r: Float): Path {
        val a = Path()
        a.addCircle(x, y, r, Path.Direction.CW)
        val b = Path()
        b.addCircle(x + r * 0.42f, y - r * 0.18f, r * 0.84f, Path.Direction.CW)
        a.op(b, Path.Op.DIFFERENCE)
        return a
    }

    private fun crescent(cv: android.graphics.Canvas, x: Float, y: Float, r: Float, accent: Int, bright: Int, light: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = light
        cv.drawPath(crescentPath(x + r * 0.06f, y + r * 0.08f, r), p)
        p.shader = LinearGradient(x - r, y - r, x + r, y + r, bright, accent, Shader.TileMode.CLAMP)
        cv.drawPath(crescentPath(x, y, r), p)
    }

    /** The round embossed seal: accent metal with BIT-PERFECT on the rim and a crescent, or muted grey. */
    private fun seal(cv: android.graphics.Canvas, x: Float, y: Float, r: Float, passed: Boolean, word: String, body: Typeface, accent: Int, bright: Int) {
        val base = if (passed) accent else 0xFF9A968E.toInt()
        val hi = if (passed) bright else 0xFFCFCBC3.toInt()
        val lo = if (passed) darker(accent, 0.55f) else 0xFF6A665F.toInt()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Shadow pressed into the paper.
        p.color = 0x40000000
        cv.drawCircle(x + r * 0.03f, y + r * 0.05f, r * 1.02f, p)
        // Scalloped rim.
        p.color = lo
        val teeth = 40
        for (i in 0 until teeth) {
            val a = i * 2.0 * PI / teeth
            cv.drawCircle(x + (cos(a) * r * 0.97f).toFloat(), y + (sin(a) * r * 0.97f).toFloat(), r * 0.07f, p)
        }
        p.shader = RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.5f, intArrayOf(hi, base, lo), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(x, y, r * 0.97f, p)
        p.shader = null
        val ring = Paint(Paint.ANTI_ALIAS_FLAG)
        ring.style = Paint.Style.STROKE
        ring.strokeWidth = r * 0.025f
        ring.color = lo
        cv.drawCircle(x, y, r * 0.86f, ring)
        ring.color = (hi and 0x00FFFFFF) or (0xAA shl 24)
        cv.drawCircle(x, y + r * 0.012f, r * 0.84f, ring)
        ring.color = lo
        cv.drawCircle(x, y, r * 0.52f, ring)
        ring.color = (hi and 0x00FFFFFF) or (0xAA shl 24)
        cv.drawCircle(x, y + r * 0.012f, r * 0.50f, ring)

        // Lettering around the rim: the word over the top, ONDELUNE under the bottom (both read upright).
        val t = TextPaint(Paint.ANTI_ALIAS_FLAG)
        t.typeface = Typeface.create(body, Typeface.BOLD)
        t.textSize = r * 0.17f
        t.letterSpacing = 0.18f
        val topR = r * 0.62f
        val top = Path()
        top.addCircle(x, y, topR, Path.Direction.CW)
        val cTop = (2 * PI * topR).toFloat()
        val wTop = t.measureText(word)
        val bottomR = r * 0.62f + t.textSize * 0.72f
        val bottom = Path()
        bottom.addCircle(x, y, bottomR, Path.Direction.CCW)
        val cBottom = (2 * PI * bottomR).toFloat()
        val lower = "· ONDELUNE ·"
        val wBottom = t.measureText(lower)
        // Debossed: a light edge below the dark letters.
        t.color = (hi and 0x00FFFFFF) or (0x99 shl 24)
        cv.save()
        cv.translate(0f, r * 0.012f)
        cv.drawTextOnPath(word, top, cTop * 0.75f - wTop / 2, 0f, t)
        cv.drawTextOnPath(lower, bottom, cBottom * 0.75f - wBottom / 2, 0f, t)
        cv.restore()
        t.color = darker(lo, 0.7f)
        cv.drawTextOnPath(word, top, cTop * 0.75f - wTop / 2, 0f, t)
        cv.drawTextOnPath(lower, bottom, cBottom * 0.75f - wBottom / 2, 0f, t)

        // The centre: an embossed crescent when it passes, a plain struck line otherwise.
        if (passed) {
            val cr = r * 0.32f
            val e = Paint(Paint.ANTI_ALIAS_FLAG)
            e.color = darker(lo, 0.7f)
            cv.drawPath(crescentPath(x + r * 0.02f, y + r * 0.03f, cr), e)
            e.color = hi
            cv.drawPath(crescentPath(x - r * 0.012f, y - r * 0.015f, cr), e)
            e.shader = LinearGradient(x - cr, y - cr, x + cr, y + cr, hi, base, Shader.TileMode.CLAMP)
            cv.drawPath(crescentPath(x, y, cr), e)
        } else {
            val e = Paint(Paint.ANTI_ALIAS_FLAG)
            e.strokeWidth = r * 0.03f
            e.color = darker(lo, 0.7f)
            cv.drawLine(x - r * 0.22f, y, x + r * 0.22f, y, e)
            e.color = hi
            cv.drawLine(x - r * 0.22f, y + r * 0.03f, x + r * 0.22f, y + r * 0.03f, e)
        }
    }

    private fun darker(c: Int, f: Float): Int {
        val a = (c ushr 24) and 0xFF
        val r = (((c shr 16) and 0xFF) * f).toInt()
        val g = (((c shr 8) and 0xFF) * f).toInt()
        val b = ((c and 0xFF) * f).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
