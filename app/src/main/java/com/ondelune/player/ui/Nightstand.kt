package com.ondelune.player.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.rememberLargeAlbumArt
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v2.2.0 Nightstand: a quiet full-screen record for the bedside. The album turns as a record (its cover the label)
 * at 33⅓ rpm while music plays, under a soft clock, with the song in the room's own serif. While it is open the app
 * may show over the lock screen, so locking the phone from here wakes back to the turning record; closing it hides
 * the app behind the lock screen again (and asks to unlock when the phone is locked). Everything drifts a few dp
 * each minute against burn-in. Tap the record to play or pause; back or "Close" leaves.
 */

/** The activity behind a Compose context (null when there is none). */
private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
fun NightstandOverlay(state: AppState) {
    val ui = state.ui
    if (!ui.nightstandOpen) return
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    fun close() {
        ui.nightstandOpen = false
        val a = activity ?: return
        val km = a.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km != null && km.isKeyguardLocked) runCatching { km.requestDismissKeyguard(a, null) }
    }

    DisposableEffect(activity) {
        activity?.setShowWhenLocked(true)
        onDispose { activity?.setShowWhenLocked(false) }
    }
    // v2.2.0 audit: the screen stays awake only while music plays (as the app's own Keep screen on does),
    // so a paused or finished Nightstand lets the phone sleep instead of burning in all night.
    val keepOn = state.now.isPlaying
    DisposableEffect(activity, keepOn) {
        val w = activity?.window
        if (keepOn) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // v2.3.0 R6: dim the screen while the Nightstand is open; restore the previous brightness exactly on exit.
    DisposableEffect(activity) {
        val w = activity?.window
        val previous = runCatching { w?.attributes?.screenBrightness }.getOrNull()
        if (w != null && previous != null) {
            runCatching { w.attributes = w.attributes.also { it.screenBrightness = 0.08f } }
        }
        onDispose {
            if (w != null && previous != null) {
                runCatching { w.attributes = w.attributes.also { it.screenBrightness = previous } }
            }
        }
    }
    BackHandler { close() }

    val skin = LocalSkin.current
    val track = state.current
    val art = rememberLargeAlbumArt(track?.albumId, track)
    val vinyl by produceState<ImageBitmap?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { SkinStore.vinyl(context, 1024) }.getOrNull() }
    }
    val playing by rememberUpdatedState(state.now.isPlaying)

    // 33⅓ rpm while playing (one turn in 1.8 s); the record coasts to a stop when paused.
    val angle = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var speed = 0f
        while (true) {
            // v2.2.0 audit: once the record has coasted to a stop, wait for play instead of asking for every frame.
            if (!playing && speed < 0.5f) {
                speed = 0f
                snapshotFlow { playing }.first { it }
            }
            var last = 0L
            while (playing || speed >= 0.5f) {
                androidx.compose.runtime.withFrameNanos { t ->
                    if (last != 0L) {
                        val dt = ((t - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
                        val target = if (playing) 200f else 0f // degrees per second
                        speed += (target - speed) * min(1f, dt * 2.5f)
                        angle.floatValue = (angle.floatValue + speed * dt) % 360f
                    }
                    last = t
                }
            }
        }
    }
    // The clock, and a small drift each minute against burn-in.
    var clock by remember { mutableStateOf("") }
    var drift by remember { mutableStateOf(IntOffset.Zero) }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm", Locale.getDefault())
        var minute = -1L
        while (true) {
            val now = System.currentTimeMillis()
            clock = fmt.format(Date(now))
            val m = now / 60_000L
            if (m != minute) {
                minute = m
                val k = (m % 9L).toInt()
                drift = IntOffset((k % 3 - 1) * 6, (k / 3 - 1) * 6)
            }
            delay(5_000)
        }
    }

    val dens = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(Color(0xFF15110C), Color(0xFF050404)), radius = 1600f))
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        // v2.2.0 final2: a phone held sideways (cover screen ~369 dp tall) clipped the title and Close; a smaller record and tighter gaps fit
        val short = maxHeight < 480.dp
        val side = min(maxWidth.value, maxHeight.value * (if (short) 0.45f else 0.62f)).dp * 0.82f
        val shift = with(dens) { IntOffset(drift.x.dp.roundToPx(), drift.y.dp.roundToPx()) }
        Column(
            Modifier.fillMaxSize().offset { shift }.padding(vertical = if (short) 10.dp else 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Text(clock, color = skin.accent.copy(alpha = 0.55f), fontFamily = skin.display, fontSize = 44.sp, letterSpacing = 2.sp)
            Canvas(
                Modifier
                    .size(side)
                    .pointerInput(Unit) { detectTapGestures { state.togglePlay() } },
            ) {
                val r = size.minDimension / 2f
                val c = Offset(size.width / 2f, size.height / 2f)
                // A soft warm pool under the record.
                drawCircle(Brush.radialGradient(listOf(Color(0x33FFC46B), Color.Transparent), c, r * 1.25f), r * 1.25f, c)
                val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }
                rotate(angle.floatValue, c) {
                    val v = vinyl
                    if (v != null) {
                        clipPath(disc) {
                            drawImage(v, IntOffset.Zero, IntSize(v.width, v.height), IntOffset((c.x - r).roundToInt(), (c.y - r).roundToInt()), IntSize((2 * r).roundToInt(), (2 * r).roundToInt()), filterQuality = FilterQuality.High)
                        }
                    } else {
                        drawCircle(Brush.radialGradient(listOf(Color(0xFF1C1C1F), Color(0xFF060607)), c, r), r, c)
                    }
                    val lr = r * 0.44f
                    val label = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, lr)) }
                    val a = art
                    clipPath(label) {
                        if (a != null) {
                            val s = min(a.width, a.height)
                            drawImage(
                                a,
                                IntOffset((a.width - s) / 2, (a.height - s) / 2), IntSize(s, s),
                                IntOffset((c.x - lr).roundToInt(), (c.y - lr).roundToInt()), IntSize((2 * lr).roundToInt(), (2 * lr).roundToInt()),
                                filterQuality = FilterQuality.High,
                            )
                        } else {
                            drawCircle(skin.accent, lr, c)
                        }
                    }
                }
                // The sheen stays still, so the record reads as turning.
                drawCircle(
                    Brush.sweepGradient(
                        0f to Color.Transparent, 0.04f to Color.White.copy(alpha = 0.16f), 0.09f to Color.Transparent,
                        0.5f to Color.Transparent, 0.54f to Color.White.copy(alpha = 0.12f), 0.59f to Color.Transparent, 1f to Color.Transparent,
                        center = c,
                    ),
                    r * 0.985f, c,
                )
                drawCircle(Color(0xFF0C0C0E), r * 0.025f, c)
                drawCircle(skin.accent.copy(alpha = 0.8f), r * 0.025f, c, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
                // 2.15.0: the title wraps (two lines when tall enough), then shrinks, then ends in a hand-placed ellipsis; never cut.
                FitRecordText(
                    track?.title ?: state.now.title.ifBlank { "Ondelune" },
                    color = Color(0xFFF3E7CF).copy(alpha = 0.85f), fontFamily = skin.display, fontSize = 24.sp,
                    maxLines = if (short) 1 else 2, wrapFirst = true, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                FitRecordText(
                    track?.artist ?: state.now.artist,
                    color = skin.accent.copy(alpha = 0.7f), fontFamily = skin.body, fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(if (short) 6.dp else 22.dp))
                Text(
                    "Close",
                    color = skin.accent.copy(alpha = 0.6f), fontFamily = skin.display, fontSize = 15.sp, letterSpacing = 2.sp,
                    modifier = Modifier.pointerInput(Unit) { detectTapGestures { close() } }.padding(12.dp),
                )
            }
        }
    }
}
