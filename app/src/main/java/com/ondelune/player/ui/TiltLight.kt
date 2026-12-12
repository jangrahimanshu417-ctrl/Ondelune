package com.ondelune.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** The largest tilt that still moves the light; more is clamped (degrees). */
private const val TILT_RANGE_DEG = 25f

/** Low-pass time constant of the tilt (seconds): smooth, never jittery. */
private const val TILT_TAU = 0.12f

/** How slowly the resting pose follows the hand (seconds): a held angle drifts back to the centre. */
private const val REST_TAU = 4f

/** v0.9 B: the sensor is asked for at most 30 Hz; the light is eased at the display's own rate in between. */
private const val TILT_SAMPLE_US = 33_333

/** v0.9 B: the per-frame easing toward the latest reading (seconds). */
private const val FRAME_TAU = 0.07f

/**
 * Tilt-reactive light (v0.7): reads TYPE_GAME_ROTATION_VECTOR (else the accelerometer), low-pass filtered, and
 * writes [DeckMotion.tiltX]/[DeckMotion.tiltY] in -1..1 for ±25° away from how the phone is being held.
 * Registered only while the app is resumed, the room is not covered ([DeckMotion.roomHidden]), the Tilt effects
 * preference is on, "Remove animations" is off and Battery saver is off; otherwise the light settles back to the
 * centre (at once with Remove animations).
 *
 * v0.9 B: the sensor runs at 30 Hz (SENSOR_DELAY_GAME was about 50 Hz) and the light is eased toward the latest
 * reading on every frame, so the record's sheen glides at 120 Hz instead of stepping with the sensor.
 */
@Composable
fun TiltSensor(motion: DeckMotion, enabled: Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val reduce = rememberReduceMotion()
    // v0.9 B: RESUMED (a paused activity, e.g. another app focused in split screen, stops the sensor).
    var foreground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // v0.9 B: Battery saver turns the tilt off.
    var saver by remember { mutableStateOf(isPowerSave(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                saver = isPowerSave(context)
            }
        }
        val ok = runCatching {
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
        onDispose { if (ok) runCatching { context.unregisterReceiver(receiver) } }
    }
    val active = enabled && !reduce && foreground && !saver && !motion.roomHidden
    val listener = remember(motion) { TiltListener(motion) }
    DisposableEffect(active) {
        val sm = if (active) context.getSystemService(SensorManager::class.java) else null
        val rotation = sm?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val sensor = rotation ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        listener.reset(rotation != null)
        if (sm != null && sensor != null) sm.registerListener(listener, sensor, TILT_SAMPLE_US)
        onDispose { sm?.unregisterListener(listener) }
    }
    // v0.9 B: ease the light toward the newest reading on every frame while the sensor runs.
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                if (listener.ready) {
                    val k = dt / (FRAME_TAU + dt)
                    val tx = motion.tiltX + (listener.targetX - motion.tiltX) * k
                    val ty = motion.tiltY + (listener.targetY - motion.tiltY) * k
                    if (abs(tx - motion.tiltX) > 0.0004f) motion.tiltX = tx
                    if (abs(ty - motion.tiltY) > 0.0004f) motion.tiltY = ty
                }
            }
        }
    }
    // Off: the light glides back to the centre (about 0.6 s), or cuts there with Remove animations.
    LaunchedEffect(active, reduce) {
        if (active) return@LaunchedEffect
        val x0 = motion.tiltX
        val y0 = motion.tiltY
        if (abs(x0) < 0.001f && abs(y0) < 0.001f) return@LaunchedEffect
        if (reduce) {
            motion.tiltX = 0f
            motion.tiltY = 0f
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        var t = 0f
        while (t < 1f) {
            t = withFrameNanos { now -> ((now - start) / 600_000_000f).coerceIn(0f, 1f) }
            val k = 1f - easeInOut(t)
            motion.tiltX = x0 * k
            motion.tiltY = y0 * k
        }
    }
}

/** Marks the room covered (or not) for [TiltSensor]; called by the room and portrait screens. */
@Composable
fun TrackRoomCover(motion: DeckMotion, state: AppState) {
    val ui = state.ui
    val hidden = ui.rearOpen || ui.crateOpen || ui.searchOpen || ui.eqScreen != null || ui.mixtape != null ||
        ui.smartEdit != null || ui.galleryOpen || ui.wallOpen || CertificateUi.open || (RecapUi.open && !RecapUi.wantsTilt) // v0.9 B; v1.0.0 print tilt
    SideEffect { if (motion.roomHidden != hidden) motion.roomHidden = hidden }
}

private fun isPowerSave(context: Context): Boolean =
    runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true }.getOrDefault(false)

/**
 * No allocation per event: the rotation matrix and the filter state live here. v0.9 B: it only stores the
 * filtered target ([targetX], [targetY]); [TiltSensor]'s frame loop moves the light toward it.
 */
private class TiltListener(private val motion: DeckMotion) : SensorEventListener {
    @Volatile
    private var rotationVector = true

    @Volatile
    var targetX = 0f

    @Volatile
    var targetY = 0f

    @Volatile
    var ready = false

    fun reset(rotation: Boolean) {
        rotationVector = rotation
        lastNs = 0L
        primed = false
        ready = false
        targetX = motion.tiltX
        targetY = motion.tiltY
    }

    private val m = FloatArray(9)
    private var lastNs = 0L
    private var fastX = 0f
    private var fastY = 0f
    private var restX = 0f
    private var restY = 0f
    private var primed = false

    override fun onSensorChanged(event: SensorEvent) {
        val gx: Float
        val gy: Float
        val gz: Float
        if (rotationVector) {
            SensorManager.getRotationMatrixFromVector(m, event.values)
            // World "up" seen from the phone: the third row of the rotation matrix.
            gx = m[6]
            gy = m[7]
            gz = m[8]
        } else {
            gx = event.values[0]
            gy = event.values[1]
            gz = event.values[2]
        }
        val roll = Math.toDegrees(atan2(gx.toDouble(), sqrt((gy * gy + gz * gz).toDouble()))).toFloat()
        val pitch = Math.toDegrees(atan2(gy.toDouble(), gz.toDouble())).toFloat()
        val dt = if (lastNs == 0L) 0f else ((event.timestamp - lastNs) / 1_000_000_000f).coerceIn(0f, 0.2f)
        lastNs = event.timestamp
        if (!primed) {
            fastX = roll
            fastY = pitch
            restX = roll
            restY = pitch
            primed = true
            return
        }
        val a = dt / (TILT_TAU + dt)
        fastX += (roll - fastX) * a
        fastY += (pitch - fastY) * a
        val b = dt / (REST_TAU + dt)
        restX += (fastX - restX) * b
        restY += (fastY - restY) * b
        targetX = ((fastX - restX) / TILT_RANGE_DEG).coerceIn(-1f, 1f)
        targetY = ((fastY - restY) / TILT_RANGE_DEG).coerceIn(-1f, 1f)
        ready = true
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/** Where the specular highlights sit for a tilt: a few pixels against the tilt, like a lamp held still. */
fun tiltSpec(motion: DeckMotion, px: Float): Offset = Offset(-motion.tiltX * px, -motion.tiltY * px)
