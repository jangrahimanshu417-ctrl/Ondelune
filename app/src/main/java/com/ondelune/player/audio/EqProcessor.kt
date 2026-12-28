package com.ondelune.player.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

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
    // v2.2.0 final: the pre-gain glides (~10 ms) to a new curve's value instead of stepping (no zipper click on a slider drag).
    private var preGainTarget = 1.0
    private var preGlide = 1.0

    // 2.15.0 RG: volume levelling (ReplayGain) glides (~100 ms) toward AudioBus.levelGain; at exactly 1 nothing is multiplied.
    private var level = 1.0
    private var levelTarget = 1.0
    private var levelGlide = 1.0
    private var levelOn = false
    private var filtersOn = false // 2.15.0 RG: the EQ itself (pre-gain and filters) runs in this block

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
        preGlide = if (sampleRate > 0) 1.0 - exp(-1.0 / (0.01 * sampleRate)) else 1.0
        // 2.15.0 RG: a fresh stream starts at the levelling gain already chosen (no glide from unity).
        levelGlide = if (sampleRate > 0) 1.0 - exp(-1.0 / (0.1 * sampleRate)) else 1.0
        levelTarget = levelTargetNow()
        level = levelTarget
        appliedVersion = -1
        state = emptyArray()
    }

    /**
     * 2.15.0: jumps straight to the levelling gain now set (no glide). Called when a new track's audio starts
     * arriving, so its first moments are not played at the previous song's level.
     */
    fun snapLevel() {
        levelTarget = levelTargetNow()
        level = levelTarget
    }

    /** Call once per block. False = flat (and no volume levelling): do not call [sample]. */
    fun begin(): Boolean {
        val snap = EqEngine.snapshot
        // 2.15.0 RG: levelling runs while its gain is (or is still gliding) away from exactly 1.
        levelTarget = levelTargetNow()
        levelOn = rate > 0 && (levelTarget != 1.0 || level != 1.0)
        if (snap.settings.isFlat() || rate <= 0) {
            // v2.2.0: clear the filter memory so turning the EQ back on starts clean (no stale transient).
            if (active) reset()
            active = false
            filtersOn = false // 2.15.0 RG
            return levelOn // 2.15.0 RG: levelling alone still runs; with it off the samples stay untouched, as before
        }
        if (snap.version != appliedVersion || rate != appliedRate) rebuild(snap)
        active = true
        filtersOn = true // 2.15.0 RG
        return true
    }

    // 2.15.0 RG: the levelling gain the service set (1 = off or no tag); bounded, never NaN.
    private fun levelTargetNow(): Double {
        val g = AudioBus.levelGain
        return if (g.isFinite() && g > 0f) g.toDouble().coerceIn(0.03, 2.0) else 1.0
    }

    /** One sample of channel [c] through the pre-gain and every filter. Never returns NaN or infinity. */
    fun sample(x: Double, c: Int): Double {
        var y = x
        if (levelOn) {
            // 2.15.0 RG: volume levelling, gliding per frame toward its target.
            if (c == 0 && level != levelTarget) {
                val d = levelTarget - level
                level = if (abs(d) < 1e-6) levelTarget else level + d * levelGlide
            }
            y *= level
        }
        if (!filtersOn) return y // 2.15.0 RG: levelling only, the EQ is flat
        if (c == 0 && preGain != preGainTarget) {
            val d = preGainTarget - preGain
            preGain = if (abs(d) < 1e-7) preGainTarget else preGain + d * preGlide
        }
        y *= preGain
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
        preGainTarget = 10.0.pow(db / 20.0)
        // A fresh start (after configure or a flat EQ) begins at the target; only a live curve change glides.
        // v2.2.0 final: glide only when headroom is given back; a lower target snaps at once so a bigger boost never plays at the old, higher pre-gain.
        if (appliedVersion == -1 || !active || preGainTarget < preGain) preGain = preGainTarget
        appliedVersion = snap.version
        appliedRate = rate
    }

    fun reset() {
        for (s in state) s.fill(0.0)
    }
}

/**
 * Fade and sleep gain as a smooth per-frame ramp toward [StudioControl.targetGain]: each new target is
 * reached over 100 ms of audio (the service's tick), so its 100 ms steps join into one continuous,
 * unstepped curve. At unity nothing is multiplied.
 * v2.3.0 R6: each ramp is equal-power shaped (a quarter sine rising, a quarter cosine falling) over the same
 * 100 ms; a new target mid-ramp restarts the curve from the gain reached so far.
 */
class GainRamp {
    private var current = 1f
    private var aimed = 1f
    private var from = 1f // v2.3.0 R6: the gain this ramp started from
    private var pos = 0 // v2.3.0 R6: frames into this ramp
    private var glideFrames = 4800f

    fun configure(sampleRate: Int) {
        glideFrames = (0.1f * sampleRate.coerceAtLeast(1)).coerceAtLeast(1f)
    }

    fun isUnity(target: Float): Boolean = current == 1f && target == 1f

    fun next(target: Float): Float {
        val c = current
        if (target != aimed) {
            aimed = target
            from = c
            pos = 0
        }
        if (c == target) return c
        pos++
        val p = pos / glideFrames.toDouble()
        // v2.3.0 R6: the frame count, not the step size, ends the ramp, so it always lands exactly on target
        // (this keeps the v2.2.0 final3 guarantee; a flat start of the cosine must not snap early).
        if (p >= 1.0) {
            current = target
            return target
        }
        val w = p * (PI / 2.0)
        val nc = if (target > from) {
            from + (target - from) * sin(w).toFloat()
        } else {
            target + (from - target) * cos(w).toFloat()
        }
        current = nc.coerceIn(minOf(from, target), maxOf(from, target))
        return current
    }

    fun snapTo(target: Float) {
        current = target
        aimed = target
        from = target // v2.3.0 R6
        pos = 0
    }
}

/**
 * v2.3.0 R6: a 10 ms fade-in from silence after a flush (a seek or a manual track change), for Studio and
 * Classic only. While it runs the caller takes its processing path; afterwards it returns 1 and goes idle.
 */
class SeekFadeIn {
    private var frames = 480
    private var pos = 480

    val active: Boolean
        get() = pos < frames

    fun configure(sampleRate: Int) {
        val wasActive = pos < frames
        frames = (sampleRate.coerceAtLeast(100) / 100).coerceAtLeast(1)
        pos = if (wasActive) 0 else frames
    }

    fun arm() {
        pos = 0
    }

    /** The gain for the next frame: 0 on the first, rising linearly to 1. */
    fun next(): Float {
        val p = pos
        if (p >= frames) return 1f
        pos = p + 1
        return p.toFloat() / frames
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
            // v2.2.0 final3: in float32 the release stalls at 0.99988556; snap to 1 once a step cannot move g.
            val ng = g + (1f - g) * release
            g = if (ng > 0.999999f || ng == g) 1f else ng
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
 * v2.3.0 R6: frames the EQ, a fade, the 10 ms seek fade-in or the limiter actually change get TPDF dither
 * (±1 LSB) before that rounding; untouched frames, and the flat-EQ copy path, stay bit-exact.
 */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {

    private val core = EqCore()
    private val ramp = GainRamp()
    private val limiter = SafetyLimiter()
    private val fadeIn = SeekFadeIn() // v2.3.0 R6
    private var drained = false // v2.3.0 R6: end of stream queued (a gapless hand-over), so the next flush is no seek
    private var seed = 0x2545F491 // v2.3.0 R6: xorshift32 state for the dither, never 0
    private var channels = 1
    private var frame = FloatArray(8)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        if (frame.size < channels) frame = FloatArray(channels)
        core.configure(inputAudioFormat.sampleRate, channels)
        ramp.configure(inputAudioFormat.sampleRate)
        limiter.configure(inputAudioFormat.sampleRate)
        fadeIn.configure(inputAudioFormat.sampleRate) // v2.3.0 R6
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        // 2.6.0 S2: audio after an end of stream means the hand-over is over; a later flush is a real seek again.
        drained = false
        val out = replaceOutputBuffer(remaining)
        val eqOn = core.begin()
        val target = StudioControl.targetGain.coerceIn(0f, 1f)
        val gainOn = !ramp.isUnity(target)
        val fadeOn = fadeIn.active // v2.3.0 R6
        if (!eqOn && !gainOn && !fadeOn) {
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
            var altered = eqOn // v2.3.0 R6: only frames that are really changed get dither
            if (gainOn) {
                val g = ramp.next(target)
                if (g != 1f) {
                    for (c in 0 until ch) fr[c] *= g
                    altered = true
                }
            }
            if (fadeOn) {
                // v2.3.0 R6: the 10 ms seek fade-in.
                val s = fadeIn.next()
                if (s != 1f) {
                    for (c in 0 until ch) fr[c] *= s
                    altered = true
                }
            }
            if (limiter.apply(fr, ch)) altered = true
            if (altered) {
                for (c in 0 until ch) out.putShort(toPcm16Dithered(fr[c]))
            } else {
                for (c in 0 until ch) out.putShort(toPcm16(fr[c]))
            }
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

    // v2.3.0 R6: TPDF dither, the sum of two independent uniforms of ±0.5 LSB, before rounding to 16 bits.
    private fun toPcm16Dithered(x: Float): Short {
        val d = uniform() + uniform() - 1.0
        return (x * 32768.0 + d).roundToLong().coerceIn(-32768L, 32767L).toInt().toShort()
    }

    // v2.3.0 R6: xorshift32, a uniform in [0, 1) from its top 24 bits; no allocation.
    private fun uniform(): Double {
        var s = seed
        s = s xor (s shl 13)
        s = s xor (s ushr 17)
        s = s xor (s shl 5)
        seed = s
        return (s ushr 8) * (1.0 / 16777216.0)
    }

    override fun onQueueEndOfStream() {
        drained = true // v2.3.0 R6
    }

    override fun onFlush() {
        core.reset()
        // v2.3.0 R6: a flush after a drained end of stream is a gapless hand-over; any other flush is a seek
        // or a manual track change and gets the 10 ms fade-in.
        if (!drained) fadeIn.arm()
        drained = false
    }

    override fun onReset() {
        core.configure(0, 1)
        limiter.reset()
        ramp.snapTo(1f)
        drained = false // v2.3.0 R6
        fadeIn.arm() // v2.3.0 R6
    }
}

/**
 * 2.15.0 RG: volume levelling from the ReplayGain tags in a track's [Format.metadata]: FLAC and Ogg Vorbis
 * comments, ID3 TXXX frames (MP3), MP4 iTunes freeform atoms ("----", read by Media3 as [InternalFrame]) and,
 * when no ReplayGain tag is there, Opus R128 gains. Android path only; Ondelune Direct never levels.
 */
@OptIn(UnstableApi::class)
object ReplayGain {
    /** Positive gain is limited to this, and to what the tagged peak allows (peak × gain ≤ 1). */
    const val MAX_BOOST_DB = 6.0

    /** The gain to apply: [gain] linear (1 = none) and the same in [db]. */
    class Level(val gain: Float, val db: Float)

    /** The levelling for [mode] ("track" or "album"; each falls back to the other), or null when the track has no usable tag. */
    fun level(format: Format?, mode: String): Level? {
        val md = format?.metadata ?: return null
        var tg: Double? = null
        var tp: Double? = null
        var ag: Double? = null
        var ap: Double? = null
        var rt: Double? = null
        var ra: Double? = null
        for (i in 0 until md.length()) {
            val e = md.get(i)
            val key: String?
            val value: String?
            when (e) {
                is VorbisComment -> {
                    key = e.key
                    value = e.value
                }
                is TextInformationFrame -> {
                    key = e.description
                    value = e.values.firstOrNull()
                }
                is InternalFrame -> {
                    key = e.description
                    value = e.text
                }
                else -> {
                    key = null
                    value = null
                }
            }
            if (key == null || value == null) continue
            when (key.trim().uppercase(Locale.ROOT)) {
                "REPLAYGAIN_TRACK_GAIN" -> if (tg == null) tg = parseNumber(value)
                "REPLAYGAIN_TRACK_PEAK" -> if (tp == null) tp = parseNumber(value)?.takeIf { it > 0.0 }
                "REPLAYGAIN_ALBUM_GAIN" -> if (ag == null) ag = parseNumber(value)
                "REPLAYGAIN_ALBUM_PEAK" -> if (ap == null) ap = parseNumber(value)?.takeIf { it > 0.0 }
                // Opus (RFC 7845): Q7.8 dB relative to -23 LUFS; ReplayGain's reference is 5 dB louder.
                "R128_TRACK_GAIN" -> if (rt == null) rt = value.trim().toIntOrNull()?.let { it / 256.0 + 5.0 }
                "R128_ALBUM_GAIN" -> if (ra == null) ra = value.trim().toIntOrNull()?.let { it / 256.0 + 5.0 }
            }
        }
        val track = tg ?: rt
        val album = ag ?: ra
        val db: Double
        val peak: Double?
        if (mode == "album") {
            db = album ?: track ?: return null
            peak = if (album != null) ap ?: tp else tp ?: ap
        } else {
            db = track ?: album ?: return null
            peak = if (track != null) tp ?: ap else ap ?: tp
        }
        var g = 10.0.pow(db.coerceIn(-30.0, MAX_BOOST_DB) / 20.0)
        if (g > 1.0 && peak != null) g = minOf(g, maxOf(1.0, 1.0 / peak))
        if (!g.isFinite() || g <= 0.0) return null
        return Level(g.toFloat(), (20.0 * log10(g)).toFloat())
    }

    /** "-6.54 dB", "+3.2 dB", "-6,54" or "0.988831": the number, or null. */
    private fun parseNumber(raw: String): Double? {
        var s = raw.trim().replace('\u2212', '-').replace(',', '.')
        if (s.endsWith("db", ignoreCase = true)) s = s.dropLast(2).trim()
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}
