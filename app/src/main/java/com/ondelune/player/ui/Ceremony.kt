package com.ondelune.player.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AudioBus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/*
 * v0.9.5 T9 — the First Pressing ceremony: runs once (Prefs.ceremony095Seen), after the intro and onboarding.
 * A dark room and a sealed sleeve; the record slides out; the tonearm swings over and lowers; needle drop with a
 * soft crackle (Android path only, nothing playing, -30 dBFS); "First Pressing · Ondelune 0.9.5". Tap skips.
 * The ceremony record's label carries the tiny maker's mark (five taps: the maker's mark egg).
 */

@Composable
fun CeremonyOverlay(state: AppState, blocked: Boolean) {
    // Not keyed on Prefs.version: marking it seen must not cut the ceremony short.
    var active by remember { mutableStateOf(runCatching { !Prefs.ceremony095Seen }.getOrDefault(false)) }
    if (!active || blocked) return
    val context = LocalContext.current
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()
    val t = remember { Animatable(0f) }
    val out = remember { Animatable(1f) }
    val spin = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    fun close() {
        if (closing) return
        closing = true
        scope.launch {
            out.animateTo(0f, tween(700))
            active = false
        }
    }
    BackHandler { close() }
    LaunchedEffect(Unit) {
        // Marked at the start, so a failure can never bring it back on every launch.
        runCatching { Prefs.ceremony095Seen = true }
        launch {
            delay(5600)
            spin.animateTo(360f * 40f, tween(80_000, easing = LinearEasing))
        }
        launch {
            delay(5400)
            val quiet = !state.now.isPlaying
            if (quiet) CeremonySound.needleDrop(context.applicationContext)
        }
        t.animateTo(1f, tween(9000, easing = LinearEasing))
        delay(4000)
        close()
    }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = out.value }
            .background(Color(0xFF07080B))
            .pointerInput(Unit) { detectTapGestures { close() } },
    ) {
        val wDp = maxWidth
        val hDp = maxHeight
        val recordDp = (if (wDp < hDp) wDp else hDp) * 0.58f
        Canvas(Modifier.fillMaxSize()) {
            val p = t.value
            val w = size.width
            val h = size.height
            val r = recordDp.toPx() / 2f
            val c = Offset(w / 2f, h * 0.56f)
            // The light falling from above, like the concept's first frame.
            drawRect(
                Brush.radialGradient(
                    listOf(EGG_GOLD.copy(alpha = 0.16f * phase(p, 0f, 0.15f)), Color.Transparent),
                    Offset(w / 2f, 0f),
                    h * 0.9f,
                ),
            )
            // Sleeve (sealed), the record slides out to the right then the sleeve fades.
            val slide = ease(phase(p, 0.16f, 0.40f))
            val sleeveAlpha = phase(p, 0f, 0.12f) * (1f - phase(p, 0.40f, 0.52f))
            val recordX = c.x - r * 1.15f + slide * r * 1.15f
            val sleeveC = Offset(c.x - r * 1.15f - slide * r * 0.25f, c.y)
            drawRecordAt(c.copy(x = recordX), r, phase(p, 0.10f, 0.20f), spin.value)
            if (sleeveAlpha > 0.001f) {
                val s = r * 2.18f
                val tl = Offset(sleeveC.x - s / 2f, sleeveC.y - s / 2f)
                drawRect(Color.Black.copy(alpha = 0.5f * sleeveAlpha), tl + Offset(6f, 10f), Size(s, s))
                drawRect(
                    Brush.linearGradient(listOf(Color(0xFF1C1B1F), Color(0xFF0E0E11)), tl, tl + Offset(s, s)),
                    tl,
                    Size(s, s),
                    alpha = sleeveAlpha,
                )
                drawRect(EGG_GOLD.copy(alpha = 0.55f * sleeveAlpha), tl + Offset(10f, 10f), Size(s - 20f, s - 20f), style = Stroke(1.2f))
                drawCircle(EGG_GOLD.copy(alpha = 0.35f * sleeveAlpha), s * 0.18f, sleeveC, style = Stroke(0.8f))
                // The wax seal on the open edge: it breaks (fades) as the record starts to slide.
                val sealA = sleeveAlpha * (1f - phase(p, 0.14f, 0.20f))
                drawCircle(Color(0xFF7A1E1A).copy(alpha = sealA), s * 0.07f, Offset(tl.x + s, sleeveC.y))
                drawCircle(EGG_GOLD.copy(alpha = 0.5f * sealA), s * 0.05f, Offset(tl.x + s, sleeveC.y), style = Stroke(1f))
            }
            // Tonearm: swings in, then lowers (its shadow closes up), needle drop with a spark.
            val armIn = phase(p, 0.38f, 0.55f)
            val pivot = Offset(c.x + r * 1.25f, c.y - r * 1.05f)
            val arm = r * 1.55f
            val angle = 95f + 13f * ease(armIn)
            val lift = (1f - ease(phase(p, 0.55f, 0.62f))) * r * 0.07f + 2f
            val armA = phase(p, 0.30f, 0.40f)
            if (armA > 0f) {
                rotate(angle, pivot) {
                    drawArm(pivot + Offset(lift * 0.6f, lift), arm, r, Color.Black.copy(alpha = 0.45f * armA), null)
                    drawArm(pivot, arm, r, null, armA)
                }
                drawCircle(
                    Brush.sweepGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD_DEEP, EGG_GOLD, EGG_GOLD_BRIGHT), pivot),
                    r * 0.13f,
                    pivot,
                    alpha = armA,
                )
                drawCircle(Color(0xFF15151A).copy(alpha = armA), r * 0.06f, pivot)
                val spark = phase(p, 0.61f, 0.63f) * (1f - phase(p, 0.63f, 0.72f))
                if (spark > 0f) {
                    val rad = Math.toRadians(angle.toDouble())
                    val tip = pivot + Offset((cos(rad) * arm).toFloat(), (sin(rad) * arm).toFloat())
                    drawCircle(
                        Brush.radialGradient(listOf(EGG_GOLD_BRIGHT.copy(alpha = 0.9f * spark), Color.Transparent), tip, r * 0.12f),
                        r * 0.12f,
                        tip,
                    )
                }
            }
        }
        // Titles.
        val titleA = phase(t.value, 0.66f, 0.80f)
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = hDp * 0.09f, start = 24.dp, end = 24.dp)
                .graphicsLayer { alpha = phase(t.value, 0.66f, 0.80f) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "First Pressing · Ondelune 0.9.5",
                color = EGG_GOLD,
                fontFamily = skin.display,
                fontSize = 24.sp,
                letterSpacing = 1.5.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text("—  ◆  —", color = EGG_GOLD_DEEP, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "No. 1 of 1 · pressed for Ansh",
                color = EGG_GOLD.copy(alpha = 0.8f),
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 15.sp,
                letterSpacing = 0.8.sp,
            )
        }
        if (titleA >= 0f) {
            Text(
                "tap anywhere to skip",
                color = Color.White.copy(alpha = 0.28f),
                fontFamily = skin.body,
                fontSize = 10.sp,
                letterSpacing = 2.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
            )
        }
        // The tiny maker's mark on the ceremony record's label (tap it five times).
        val slideDone = phase(t.value, 0.40f, 0.41f)
        if (slideDone > 0f) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = wDp / 2f - recordDp / 2f, y = hDp * 0.56f - recordDp / 2f)
                    .graphicsLayer { alpha = 0.001f },
            ) {
                MakersMarkRecord(recordDp)
            }
        }
        val award = com.ondelune.player.eggs.Eggs.award
        if (award != null && award.kind == com.ondelune.player.eggs.Eggs.MAKER) AwardOverlay(award)
    }
}

private fun phase(p: Float, a: Float, b: Float): Float = ((p - a) / (b - a)).coerceIn(0f, 1f)

private fun ease(x: Float): Float = x * x * (3f - 2f * x)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRecordAt(c: Offset, r: Float, alpha: Float, spinDeg: Float) {
    if (alpha <= 0f) return
    drawCircle(Brush.radialGradient(listOf(Color(0xFF1D1D22), Color(0xFF08080A)), c, r), r, c, alpha = alpha)
    var rr = r * 0.97f
    while (rr > r * 0.38f) {
        drawCircle(Color(0xFF2B2B31).copy(alpha = 0.4f * alpha), rr, c, style = Stroke(0.6f))
        rr -= r * 0.03f
    }
    // Light sheen stays put while the record turns under it.
    val tl = Offset(c.x - r, c.y - r)
    drawArc(EGG_GOLD.copy(alpha = 0.10f * alpha), 200f, 36f, true, tl, Size(r * 2f, r * 2f))
    drawArc(EGG_GOLD.copy(alpha = 0.07f * alpha), 20f, 36f, true, tl, Size(r * 2f, r * 2f))
    val lr = r * 0.34f
    drawCircle(
        Brush.radialGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD, EGG_GOLD_DEEP), c - Offset(lr * 0.3f, lr * 0.3f), lr * 1.4f),
        lr,
        c,
        alpha = alpha,
    )
    drawCircle(EGG_GOLD_DEEP.copy(alpha = 0.6f * alpha), lr * 0.92f, c, style = Stroke(0.8f))
    // The label turns (a fine printed rule); the maker's mark sits still under the spindle so it can be tapped.
    rotate(spinDeg % 360f, c) {
        drawLine(EGG_GOLD_DEEP.copy(alpha = 0.7f * alpha), c + Offset(-lr * 0.6f, -lr * 0.35f), c + Offset(lr * 0.6f, -lr * 0.35f), 1f)
    }
    run {
        val m = c + Offset(0f, lr * 0.55f)
        val d = lr * 0.09f
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(m.x, m.y - d)
            lineTo(m.x + d, m.y)
            lineTo(m.x, m.y + d)
            lineTo(m.x - d, m.y)
            close()
        }
        drawPath(path, EGG_GOLD_DEEP.copy(alpha = alpha))
    }
    drawCircle(Color(0xFF0A0A0C).copy(alpha = alpha), r * 0.02f + 1f, c)
}

/** The arm drawn along +x from [pivot] (the caller rotates); [shadow] draws a flat shadow instead. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawArm(pivot: Offset, len: Float, r: Float, shadow: Color?, alpha: Float?) {
    val a = alpha ?: 1f
    val tube = r * 0.035f
    val end = pivot + Offset(len, 0f)
    if (shadow != null) {
        drawLine(shadow, pivot, end, tube, StrokeCap.Round)
        drawRect(shadow, Offset(end.x - r * 0.12f, end.y - r * 0.055f), Size(r * 0.17f, r * 0.11f))
        return
    }
    drawCircle(Color(0xFF2A2A30).copy(alpha = a), r * 0.08f, pivot + Offset(-r * 0.22f, 0f))
    drawLine(EGG_GOLD_DEEP.copy(alpha = a), pivot + Offset(-r * 0.2f, 0f), pivot, tube * 0.8f, StrokeCap.Round)
    drawLine(
        Brush.linearGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD, EGG_GOLD_DEEP), pivot, end),
        pivot,
        end,
        tube,
        StrokeCap.Round,
        alpha = a,
    )
    drawRoundRect(
        Brush.linearGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD_DEEP), Offset(end.x - r * 0.12f, end.y - r * 0.055f), Offset(end.x + r * 0.05f, end.y + r * 0.055f)),
        Offset(end.x - r * 0.12f, end.y - r * 0.055f),
        Size(r * 0.17f, r * 0.11f),
        CornerRadius(r * 0.015f, r * 0.015f),
        alpha = a,
    )
}

/** A short synthesized needle drop and crackle at about -30 dBFS, only on the plain Android path. */
object CeremonySound {
    fun needleDrop(context: Context) {
        try {
            if (AudioBus.status.value.directActive) return
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.isMusicActive) return
            val usb = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
            }
            if (usb) return
        } catch (e: Exception) {
            return
        }
        Thread {
            var track: AudioTrack? = null
            try {
                val rate = 44100
                val n = rate * 18 / 10
                val pcm = ShortArray(n)
                val peak = 0.0316f * 32767f // -30 dBFS
                val rnd = Random(95)
                var lp = 0f
                for (i in 0 until n) {
                    val s = i.toFloat() / rate
                    // The thump of the stylus meeting the groove.
                    var v = if (s < 0.12f) sin(2.0 * Math.PI * 55.0 * s).toFloat() * (1f - s / 0.12f) * 0.9f else 0f
                    // Soft hiss under it, and sparse pops.
                    val noise = rnd.nextFloat() * 2f - 1f
                    lp += (noise - lp) * 0.25f
                    v += lp * 0.08f
                    if (rnd.nextFloat() < 0.0009f) v += (rnd.nextFloat() * 2f - 1f) * 0.9f
                    val fadeOut = if (s > 1.4f) ((1.8f - s) / 0.4f).coerceIn(0f, 1f) else 1f
                    pcm[i] = (v.coerceIn(-1f, 1f) * peak * fadeOut).toInt().toShort()
                }
                val t = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(n * 2)
                    .build()
                track = t
                t.write(pcm, 0, n)
                t.play()
                Thread.sleep(2000)
            } catch (e: Exception) {
            } finally {
                try {
                    track?.stop()
                } catch (e: Exception) {
                }
                try {
                    track?.release()
                } catch (e: Exception) {
                }
            }
        }.start()
    }
}
