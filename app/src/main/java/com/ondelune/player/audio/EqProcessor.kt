package com.ondelune.player.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * The graphic and parametric EQ in floating point (double inside), shared by the Studio sink and the
 * Classic 16-bit chain. The model is [EqSettings] / [EqMath]. A pre-gain of the user's pre-amp plus
 * [EqMath.autoPreGainDb] (minus the curve's largest boost) runs first, so the curve never exceeds 0 dB.
 * When the EQ is flat, [begin] returns false and the caller leaves the samples untouched.
 * Never used in Ondelune Direct.
 */
class EqCore {
    private var rate = 0
    private var channels = 1
    private var appliedVersion = -1
    private var appliedRate = -1
    private var coeffs: Array<DoubleArray> = emptyArray()
    // Per filter, per channel: x1, x2, y1, y2
    private var state: Array<DoubleArray> = emptyArray()
    private var preGain = 1.0

    /** Total pre-gain in dB (pre-amp plus automatic headroom) of the active curve. */
    @Volatile
    var preGainDb: Double = 0.0
        private set

    /** True while the last [begin] found a non-flat EQ. */
    @Volatile
    var active: Boolean = false
        private set

    fun configure(sampleRate: Int, channelCount: Int) {
        rate = sampleRate
        channels = channelCount.coerceAtLeast(1)
        appliedVersion = -1
        state = emptyArray()
    }

    /** Call once per block. False = flat: do not call [sample]. */
    fun begin(): Boolean {
        val snap = EqEngine.snapshot
        if (snap.settings.isFlat() || rate <= 0) {
            active = false
            return false
        }
        if (snap.version != appliedVersion || rate != appliedRate) rebuild(snap)
        active = true
        return true
    }

    /** One sample of channel [c] through the pre-gain and every filter. Never returns NaN or infinity. */
    fun sample(x: Double, c: Int): Double {
        var y = x * preGain
        val o = c * 4
        for (f in coeffs.indices) {
            val k = coeffs[f]
            val s = state[f]
            val xn = y
            y = k[0] * xn + k[1] * s[o] + k[2] * s[o + 1] - k[3] * s[o + 2] - k[4] * s[o + 3]
            s[o + 1] = s[o]
            s[o] = xn
            s[o + 3] = s[o + 2]
            s[o + 2] = y
        }
        if (y.isNaN() || y.isInfinite()) {
            // A runaway filter is reset and this sample becomes silence.
            for (st in state) st.fill(0.0)
            return 0.0
        }
        return y
    }

    private fun rebuild(snap: EqEngine.Snapshot) {
        val newCoeffs = EqMath.filters(snap.settings, rate).toTypedArray()
        if (newCoeffs.size != coeffs.size || state.size != newCoeffs.size || state.any { it.size != 4 * channels }) {
            state = Array(newCoeffs.size) { DoubleArray(4 * channels) }
        }
        coeffs = newCoeffs
        val db = EqMath.preampDb(snap.settings).toDouble() + EqMath.autoPreGainDb(snap.settings, rate)
        preGainDb = db
        preGain = 10.0.pow(db / 20.0)
        appliedVersion = snap.version
        appliedRate = rate
    }

    fun reset() {
        for (s in state) s.fill(0.0)
    }
}

/**
 * Fade and sleep gain as a smooth per-frame ramp toward [StudioControl.targetGain]: each new target is
 * reached by a straight line over 100 ms of audio (the service's tick), so its 100 ms steps join into one
 * continuous, unstepped curve. At unity nothing is multiplied.
 */
class GainRamp {
    private var current = 1f
    private var aimed = 1f
    private var step = 0f
    private var glideFrames = 4800f

    fun configure(sampleRate: Int) {
        glideFrames = (0.1f * sampleRate.coerceAtLeast(1)).coerceAtLeast(1f)
    }

    fun isUnity(target: Float): Boolean = current == 1f && target == 1f

    fun next(target: Float): Float {
        val c = current
        if (target != aimed) {
            aimed = target
            step = abs(target - c) / glideFrames
        }
        if (c == target) return c
        val d = target - c
        current = if (abs(d) <= step) target else c + (if (d > 0f) step else -step)
        return current
    }

    fun snapTo(target: Float) {
        current = target
        aimed = target
        step = 0f
    }
}

/**
 * A safety limiter that only acts on a frame with a sample above 0 dBFS (which the automatic pre-gain
 * should prevent): the frame is scaled to just below full scale and the gain recovers over about 80 ms.
 * Below 0 dBFS, with the gain at 1, samples are never touched.
 */
class SafetyLimiter {
    private var gain = 1f
    private var release = 0.0003f

    @Volatile
    var hits: Long = 0L
        private set

    fun configure(sampleRate: Int) {
        release = 1f - exp(-1f / (0.08f * sampleRate.coerceAtLeast(1)))
    }

    /** Limits [ch] samples of [frame] in place; true when it changed them. */
    fun apply(frame: FloatArray, ch: Int): Boolean {
        var g = gain
        var peak = 0f
        for (c in 0 until ch) {
            val a = abs(frame[c])
            if (a > peak) peak = a
        }
        if (peak * g > 1f) {
            g = 0.999999f / peak
            hits++
        }
        var changed = false
        if (g < 1f) {
            for (c in 0 until ch) frame[c] *= g
            changed = true
            g += (1f - g) * release
            if (g > 0.999999f) g = 1f
        }
        gain = g
        return changed
    }

    fun reset() {
        gain = 1f
    }
}

/**
 * Classic 16-bit (compatibility): the v0.4.1 integer chain's processor. With a flat EQ and no fade every
 * byte is copied unchanged; otherwise 16-bit samples go through [EqCore], the fade ramp and the safety
 * limiter in floating point and are rounded back to 16 bits. It is never used in Ondelune Direct.
 */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {

    private val core = EqCore()
    private val ramp = GainRamp()
    private val limiter = SafetyLimiter()
    private var channels = 1
    private var frame = FloatArray(8)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        if (frame.size < channels) frame = FloatArray(channels)
        core.configure(inputAudioFormat.sampleRate, channels)
        ramp.configure(inputAudioFormat.sampleRate)
        limiter.configure(inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val eqOn = core.begin()
        val target = StudioControl.targetGain.coerceIn(0f, 1f)
        val gainOn = !ramp.isUnity(target)
        if (!eqOn && !gainOn) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val ch = channels
        val start = inputBuffer.position()
        val end = inputBuffer.limit()
        val frameBytes = 2 * ch
        val fr = frame
        var i = start
        while (i + frameBytes <= end) {
            for (c in 0 until ch) {
                val x = inputBuffer.getShort(i + 2 * c) / 32768.0
                fr[c] = (if (eqOn) core.sample(x, c) else x).toFloat()
            }
            if (gainOn) {
                val g = ramp.next(target)
                if (g != 1f) for (c in 0 until ch) fr[c] *= g
            }
            limiter.apply(fr, ch)
            for (c in 0 until ch) out.putShort(toPcm16(fr[c]))
            i += frameBytes
        }
        // Copy any trailing partial frame unchanged.
        while (i < end) {
            out.put(inputBuffer.get(i))
            i++
        }
        inputBuffer.position(end)
        out.flip()
    }

    private fun toPcm16(x: Float): Short = (x * 32768.0).roundToLong().coerceIn(-32768L, 32767L).toInt().toShort()

    override fun onFlush() {
        core.reset()
    }

    override fun onReset() {
        core.configure(0, 1)
        limiter.reset()
        ramp.snapTo(1f)
    }
}
