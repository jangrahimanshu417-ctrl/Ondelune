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
 * v1.0.5: now staged in the listener's own room (see the body); the drawn sleeve, record and arm are retired.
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
            delay(5400)
            val quiet = !state.now.isPlaying
            if (quiet) CeremonySound.needleDrop(context.applicationContext)
        }
        t.animateTo(1f, tween(9000, easing = LinearEasing))
        delay(4000)
        close()
    }
    // v1.0.5: the ceremony happens in the listener's own room (the live room is underneath, on the cover screen or
    // unfolded): darkness, then the lamp's light opens out from the lamp until the whole room is lit, the record
    // already turning on its platter; the needle-drop crackle; then an engraved title on a soft dark band.
    val lamp = state.lampAnchor
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = out.value }
            .pointerInput(Unit) { detectTapGestures { close() } },
    ) {
        val wDp = maxWidth
        val hDp = maxHeight
        val recordDp = (if (wDp < hDp) wDp else hDp) * 0.58f
        Canvas(Modifier.fillMaxSize()) {
            val p = t.value
            val w = size.width
            val h = size.height
            val far = kotlin.math.hypot(w, h)
            // The light starts at the lamp and drifts toward the middle of the room as it opens.
            val start = lamp ?: Offset(w * 0.5f, h * 0.3f)
            val open = ease(phase(p, 0.06f, 0.62f))
            val cx = start.x + (w * 0.5f - start.x) * open * 0.6f
            val cy = start.y + (h * 0.42f - start.y) * open * 0.6f
            val radius = (far * 0.04f + far * 1.15f * open).coerceAtLeast(1f)
            val warm = phase(p, 0.04f, 0.16f) * (1f - phase(p, 0.55f, 0.80f))
            // The room outside the light stays dark; the light's edge is soft and warm.
            drawRect(
                Brush.radialGradient(
                    0f to Color.Transparent,
                    0.55f to Color(0x33050407),
                    0.85f to Color(0xD9050407),
                    1f to Color(0xFF050407),
                    center = Offset(cx, cy),
                    radius = radius,
                ),
            )
            if (open < 0.999f) {
                // Beyond the light's reach, the rest of the room is still black.
                val ring = androidx.compose.ui.graphics.Path().apply {
                    fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, w, h))
                    addOval(androidx.compose.ui.geometry.Rect(Offset(cx, cy), radius))
                }
                drawPath(ring, Color(0xFF050407))
            }
            if (warm > 0.001f) {
                drawCircle(
                    Brush.radialGradient(listOf(EGG_GOLD_BRIGHT.copy(alpha = 0.22f * warm), Color.Transparent), Offset(cx, cy), radius * 0.9f),
                    radius * 0.9f,
                    Offset(cx, cy),
                )
            }
            // The title's band: a soft dark band across the lower middle, under the engraved text.
            val ta = phase(p, 0.62f, 0.78f)
            if (ta > 0f) {
                val top = h * 0.60f
                val bottom = h * 0.80f
                drawRect(
                    Brush.verticalGradient(
                        0f to Color(0x00050407), 0.3f to Color(0xC7050407), 0.7f to Color(0xC7050407), 1f to Color(0x00050407),
                        startY = top, endY = bottom,
                    ),
                    Offset(0f, top),
                    Size(w, bottom - top),
                    alpha = ta,
                )
                val ruleW = kotlin.math.min(w * 0.5f, 260.dp.toPx())
                val ry1 = h * 0.645f
                val ry2 = h * 0.758f
                val rule = Brush.horizontalGradient(
                    listOf(Color.Transparent, EGG_GOLD.copy(alpha = 0.85f), Color.Transparent),
                    w / 2f - ruleW / 2f,
                    w / 2f + ruleW / 2f,
                )
                drawLine(rule, Offset(w / 2f - ruleW / 2f * ta, ry1), Offset(w / 2f + ruleW / 2f * ta, ry1), 1.dp.toPx(), alpha = ta)
                drawLine(rule, Offset(w / 2f - ruleW / 2f * ta, ry2), Offset(w / 2f + ruleW / 2f * ta, ry2), 1.dp.toPx(), alpha = ta)
            }
        }
        // Titles, engraved: wide-spaced capitals and an italic line, with a shadow so they read on any room.
        val shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 2f), 8f)
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = hDp * 0.665f, start = 24.dp, end = 24.dp)
                .graphicsLayer {
                    val a = phase(t.value, 0.64f, 0.80f)
                    alpha = a
                    translationY = (1f - a) * 10.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "FIRST PRESSING",
                color = EGG_GOLD_BRIGHT,
                fontFamily = skin.display,
                fontSize = if (wDp < 420.dp) 22.sp else 30.sp,
                letterSpacing = if (wDp < 420.dp) 5.sp else 7.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                style = androidx.compose.ui.text.TextStyle(shadow = shadow),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "No. 1 of 1 · pressed for " + (runCatching { Prefs.listenerName }.getOrNull()?.ifBlank { null } ?: "you"),
                color = EGG_GOLD,
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = if (wDp < 420.dp) 15.sp else 18.sp,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                style = androidx.compose.ui.text.TextStyle(shadow = shadow),
            )
        }
        Text(
            "tap anywhere to skip",
            color = Color.White.copy(alpha = 0.32f),
            fontFamily = skin.body,
            fontSize = 10.sp,
            letterSpacing = 2.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp)
                .graphicsLayer { alpha = 1f - phase(t.value, 0.62f, 0.70f) },
        )
        // The tiny maker's mark (tap it five times), kept where the ceremony record used to lie.
        val slideDone = phase(t.value, 0.40f, 0.41f)
        if (slideDone > 0f) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = wDp / 2f - recordDp / 2f, y = hDp * 0.40f - recordDp / 2f)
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
