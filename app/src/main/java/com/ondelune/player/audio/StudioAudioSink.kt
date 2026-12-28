package com.ondelune.player.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs

/** JNI for the HQ resampler in libondelune_usb (ondelune_resampler.cpp). Interleaved float, direct buffers. */
object StudioNative {
    /** The library is the one Direct uses; reading this loads it. */
    val loaded: Boolean get() = UsbNative.loaded

    @JvmStatic external fun nativeRsCreate(inRate: Int, outRate: Int, channels: Int, maxIn: Int): Long
    @JvmStatic external fun nativeRsDestroy(h: Long)
    @JvmStatic external fun nativeRsReset(h: Long)
    @JvmStatic external fun nativeRsProcess(h: Long, input: ByteBuffer, inFrames: Int, output: ByteBuffer, outCap: Int): Int
    @JvmStatic external fun nativeRsDrain(h: Long, output: ByteBuffer, outCap: Int): Int

    /** Fills [out] with L, M, taps per phase, delay in output frames, channels. */
    @JvmStatic external fun nativeRsInfo(h: Long, out: IntArray)
}

/** What the Android-path sink is doing right now, for the output panel, the signal line and the Sound report. */
data class StudioInfo(
    /** "Studio" or "Classic". */
    val engine: String,
    /** "16-bit", "24-bit", "32-bit" or "float" as it arrives from the decoder. */
    val inEncoding: String,
    val inRate: Int,
    val outRate: Int,
    val channels: Int,
    val resampling: Boolean,
    /** L/M, e.g. "160/147". */
    val ratio: String = "",
    val tapsPerPhase: Int = 0,
    val eqOn: Boolean = false,
    val preGainDb: Double = 0.0,
    val routeKind: RouteKind = RouteKind.SPEAKER,
    val routeName: String = "",
    /** Where the target rate came from. */
    val rateSource: String = "",
    /** AudioTrack.getNativeOutputSampleRate(STREAM_MUSIC) when the track was configured. */
    val mixerRate: Int? = null,
)

/** Shared, thread-safe state between the playback service and the Android-path sinks. */
object StudioControl {
    /** Fade and sleep gain (0..1) the sinks ramp toward. Direct ignores it. */
    @Volatile
    var targetGain: Float = 1f

    /** How far the written audio runs ahead of what is heard, in ms, so fades land on the music itself. */
    @Volatile
    var leadMs: Long = 0L

    val info = MutableStateFlow<StudioInfo?>(null)

    /** Studio could not start: the service rebuilds the player as Classic for this session. */
    fun fail(reason: String) {
        if (AudioBus.studioFallback.value == null) AudioBus.studioFallback.value = reason
    }
}

private fun encodingLabel(encoding: Int): String = when (encoding) {
    C.ENCODING_PCM_16BIT -> "16-bit"
    C.ENCODING_PCM_24BIT -> "24-bit"
    C.ENCODING_PCM_32BIT -> "32-bit"
    C.ENCODING_PCM_FLOAT -> "float"
    else -> "encoding $encoding"
}

/**
 * The Studio path for every Android output (phone speaker, Bluetooth, wired, a USB DAC when not Direct):
 * decoded PCM becomes float exactly (16-bit / 32768, 24-bit / 2^23, 32-bit / 2^31, float as it is),
 * is resampled once by Ondelune's HQ resampler to Android's mixer rate (nothing at all when the rates
 * already match), then the EQ (only when on, with automatic headroom), the fade or sleep gain (only while
 * one runs) and a safety limiter that only acts above 0 dBFS. The result goes to Android as 32-bit float
 * through the wrapped [DefaultAudioSink], so the mixer never resamples or truncates it.
 *
 * DefaultAudioSink skips custom AudioProcessors when it outputs float, so all processing happens here.
 * Encoder delay and padding (gapless MP3/AAC) are trimmed here as well, as Media3's own trimming does on
 * its integer path. Formats this class does not handle are passed straight through to the inner sink.
 */
@OptIn(UnstableApi::class)
class StudioAudioSink private constructor(inner: AudioSink) : ForwardingAudioSink(inner) {

    constructor(context: Context) : this(DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build())

    private class Cfg(
        val encoding: Int,
        val inBytes: Int,
        val channels: Int,
        val inRate: Int,
        val outRate: Int,
    )

    private var bypass = false
    private var cfg: Cfg? = null
    private var innerFormat: Format? = null
    private var innerPending: Format? = null

    private var rs = 0L
    private val rsInfo = IntArray(5)
    private var chunkIn = 1024

    private val eq = EqCore()
    private val ramp = GainRamp()
    private val limiter = SafetyLimiter()
    private val fadeIn = SeekFadeIn() // v2.3.0 R6: 10 ms fade-in after a flush (seek or manual track change)
    private var frame = FloatArray(8)

    private var inBuf: ByteBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
    private var inFloats: FloatBuffer = inBuf.asFloatBuffer()
    private var staging: ByteBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
    private var stagingFloats: FloatBuffer = staging.asFloatBuffer()
    private var stagingCapFrames = 0
    private var stagingPending = false
    private var stagingPts = 0L
    private var stagingEndUs = 0L

    // Encoder delay (skipped once after configure) and padding (held back and dropped at the item's end).
    private var trimStartLeft = 0
    private var freshConfig = false
    private var padFrames = 0
    private var fifoFill = 0
    // Held-back padding frames at the front, then the chunk being converted.
    private var work = FloatArray(0)

    // Timing: input and output frames since their anchors, in media time.
    private var inAnchorUs = C.TIME_UNSET
    private var outAnchorUs = C.TIME_UNSET
    private var inFrames = 0L
    private var outFrames = 0L
    private var needsSync = false
    private var lastInput: ByteBuffer? = null

    private var fedSinceDrain = false
    private var tailDone = false
    private var eosDone = false
    private var publishedEq = false
    private var publishedPre = 0.0

    // ---------------------------------------------------------------- Formats

    /** Bytes per sample for the PCM this sink converts itself, or 0. */
    private fun bytesOf(format: Format): Int {
        if (MimeTypes.AUDIO_RAW != format.sampleMimeType) return 0
        if (format.channelCount !in 1..8 || format.sampleRate <= 0) return 0
        return when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }

    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        // Float is supported directly, so FFmpeg decodes to float (exact for 16- and 24-bit sources).
        if (bytesOf(format) > 0) return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        return super.getFormatSupport(format)
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        // 2.15.0: volume levelling for the new track is set here, where its audio starts arriving, from the tags the
        // stream carries. The service's own update (when the song is heard) only lands after ~0.5 s of it was
        // already processed. Without tags on the stream, the service's value is kept as before.
        runCatching {
            val mode = com.ondelune.player.Prefs.levelling
            if (mode != "off" && inputFormat.metadata != null) {
                AudioBus.levelGain = ReplayGain.level(inputFormat, mode)?.gain ?: 1f
                eq.snapLevel()
            }
        }
        val bytes = bytesOf(inputFormat)
        if (bytes == 0) {
            // Not ours: Android's own sink plays it unchanged.
            releaseResampler()
            cfg = null
            stagingPending = false
            innerFormat = null
            innerPending = null
            bypass = true
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
            return
        }
        try {
            configureStudio(inputFormat, bytes)
        } catch (e: AudioSink.ConfigurationException) {
            StudioControl.fail("Studio could not start (${e.message ?: "configuration"}).")
            throw e
        } catch (e: Throwable) {
            StudioControl.fail("Studio could not start (${e.message ?: e.javaClass.simpleName}).")
            throw AudioSink.ConfigurationException(e, inputFormat)
        }
    }

    private fun configureStudio(format: Format, bytes: Int) {
        val ch = format.channelCount
        val inRate = format.sampleRate
        val route = AndroidOutput.currentRoute()
        val target = AndroidOutput.studioTargetRate(inRate, route)
        val outRate = target.first
        val old = if (bypass) null else cfg
        bypass = false

        // The previous item's held-back encoder padding is dropped, as Media3's trimming does.
        fifoFill = 0
        val sameChain = old != null && rs != 0L && old.inRate == inRate && old.channels == ch && old.outRate == outRate
        if (old != null && rs != 0L && !sameChain) {
            // A new rate or layout: the old resampler's last samples are played first (zero-padded tail).
            if (stagingPending) StudioNative.nativeRsReset(rs) else drainTail(old)
            releaseResampler()
        }
        if (old != null) rebase(old)

        chunkIn = (4096L * inRate / outRate).toInt().coerceIn(64, 4096)
        if (inRate != outRate && rs == 0L) {
            check(StudioNative.loaded) { "the native resampler library did not load" }
            rs = StudioNative.nativeRsCreate(inRate, outRate, ch, chunkIn)
            check(rs != 0L) { "no HQ resampler for ${khz(inRate)} to ${khz(outRate)}" }
            StudioNative.nativeRsInfo(rs, rsInfo)
        } else if (inRate == outRate) {
            rsInfo.fill(0)
        }

        val maxOut = if (rs != 0L) {
            val outPerChunk = ((chunkIn.toLong() * rsInfo[0] + rsInfo[1] - 1) / rsInfo[1]).toInt() + 2
            maxOf(outPerChunk, rsInfo[3] + 2)
        } else {
            chunkIn
        }
        ensureStaging(maxOut, ch)
        if (rs != 0L) ensureInput(chunkIn, ch)

        padFrames = format.encoderPadding.coerceIn(0, 1 shl 16)
        if (work.size < (padFrames + chunkIn) * ch) work = FloatArray((padFrames + chunkIn) * ch)
        if (frame.size < ch) frame = FloatArray(ch)
        trimStartLeft = format.encoderDelay.coerceAtLeast(0)
        freshConfig = true

        if (old == null || old.outRate != outRate || old.channels != ch) {
            eq.configure(outRate, ch)
            limiter.configure(outRate)
            limiter.reset()
            ramp.configure(outRate)
            fadeIn.configure(outRate) // v2.3.0 R6
        }

        val outFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setChannelCount(ch)
            .setSampleRate(outRate)
            .build()
        val current = innerFormat
        if (current == null || current.sampleRate != outRate || current.channelCount != ch) {
            innerFormat = outFormat
            if (stagingPending) {
                // The old tail must reach the inner sink in its own format first; see handleBuffer().
                innerPending = outFormat
            } else {
                innerPending = null
                super.configure(outFormat, 0, null)
            }
        }
        cfg = Cfg(format.pcmEncoding, bytes, ch, inRate, outRate)

        val mixer = runCatching { android.media.AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC) }
            .getOrNull()?.takeIf { it > 0 }
        StudioControl.info.value = StudioInfo(
            engine = "Studio",
            inEncoding = encodingLabel(format.pcmEncoding),
            inRate = inRate,
            outRate = outRate,
            channels = ch,
            resampling = rs != 0L,
            ratio = if (rs != 0L) "${rsInfo[0]}/${rsInfo[1]}" else "",
            tapsPerPhase = if (rs != 0L) rsInfo[2] else 0,
            eqOn = eq.active,
            preGainDb = eq.preGainDb,
            routeKind = route.kind,
            routeName = route.name,
            rateSource = target.second,
            mixerRate = mixer,
        )
        publishedEq = eq.active
        publishedPre = eq.preGainDb
    }

    /** A late inner configure (after an old-format tail). Errors switch the session to Classic. */
    private fun configureInnerLate(f: Format) {
        try {
            super.configure(f, 0, null)
        } catch (e: Exception) {
            StudioControl.fail("Studio could not switch format (${e.message ?: e.javaClass.simpleName}).")
            throw IllegalStateException("Studio sink could not reconfigure", e)
        }
    }

    private fun ensureStaging(frames: Int, ch: Int) {
        val need = frames * ch * 4
        if (staging.capacity() >= need) {
            stagingCapFrames = staging.capacity() / (ch * 4)
            return
        }
        val fresh = ByteBuffer.allocateDirect(need).order(ByteOrder.LITTLE_ENDIAN)
        val floats = fresh.asFloatBuffer()
        if (stagingPending) {
            // Keep the queued tail (it may have another channel count; it is copied as bytes).
            val src = staging.duplicate()
            src.position(0)
            src.limit(staging.limit())
            fresh.put(src)
            fresh.limit(staging.limit())
            fresh.position(staging.position())
        }
        staging = fresh
        stagingFloats = floats
        stagingCapFrames = frames
    }

    private fun ensureInput(frames: Int, ch: Int) {
        val need = frames * ch * 4
        if (inBuf.capacity() >= need) return
        inBuf = ByteBuffer.allocateDirect(need).order(ByteOrder.LITTLE_ENDIAN)
        inFloats = inBuf.asFloatBuffer()
    }

    private fun releaseResampler() {
        val h = rs
        rs = 0L
        fedSinceDrain = false
        if (h != 0L) StudioNative.nativeRsDestroy(h)
    }

    /** Moves the anchors to the end of the previous item, at its own rates. */
    private fun rebase(old: Cfg) {
        if (inAnchorUs == C.TIME_UNSET) return
        inAnchorUs += inFrames * 1_000_000L / old.inRate
        inFrames = 0L
        outAnchorUs += outFrames * 1_000_000L / old.outRate
        outFrames = 0L
    }

    // ---------------------------------------------------------------- Processing

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (bypass) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val c = cfg ?: return false
        // Whatever is already converted goes first; the input stays untouched until it has.
        if (!pushStaging()) return false
        val pend = innerPending
        if (pend != null) {
            innerPending = null
            configureInnerLate(pend)
        }
        if (eosDone) {
            eosDone = false
            tailDone = false
        }
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        if (buffer !== lastInput) {
            lastInput = buffer
            syncInput(presentationTimeUs, c)
        }
        val inFrameBytes = c.inBytes * c.channels
        while (buffer.remaining() >= inFrameBytes) {
            val frames = minOf(buffer.remaining() / inFrameBytes, chunkIn)
            if (trimStartLeft > 0) {
                val skip = minOf(trimStartLeft, frames)
                buffer.position(buffer.position() + skip * inFrameBytes)
                trimStartLeft -= skip
                continue
            }
            freshConfig = false
            val n = produce(buffer, frames, c)
            inFrames += frames
            if (n > 0) {
                queueStaging(n, c)
                if (!pushStaging()) return false
            }
        }
        // A partial frame cannot be played.
        if (buffer.hasRemaining()) buffer.position(buffer.limit())
        lastInput = null
        if (eq.active != publishedEq || eq.preGainDb != publishedPre) {
            publishedEq = eq.active
            publishedPre = eq.preGainDb
            StudioControl.info.value = StudioControl.info.value?.copy(eqOn = publishedEq, preGainDb = publishedPre)
        }
        return true
    }

    /** Media3 sets this when the stream jumps; the next buffer re-anchors the timeline exactly. */
    override fun handleDiscontinuity() {
        needsSync = true
        super.handleDiscontinuity()
    }

    private fun syncInput(presentationTimeUs: Long, c: Cfg) {
        if (inAnchorUs == C.TIME_UNSET) {
            val a = maxOf(0L, presentationTimeUs)
            inAnchorUs = a
            outAnchorUs = a
            inFrames = 0L
            outFrames = 0L
            needsSync = false
            return
        }
        val expected = inAnchorUs + inFrames * 1_000_000L / c.inRate
        val delta = presentationTimeUs - expected
        if (needsSync || abs(delta) > 200_000L) {
            needsSync = false
            inAnchorUs += delta
            outAnchorUs += delta
        }
    }

    /**
     * Converts [frames] input frames to float, passes them through the padding hold-back, the resampler
     * (or straight into staging), then EQ, gain and limiter. Returns the output frames now in staging.
     */
    private fun produce(buffer: ByteBuffer, frames: Int, c: Cfg): Int {
        val ch = c.channels
        val base = fifoFill * ch
        convert(buffer, frames, c, work, base)
        val total = fifoFill + frames
        val release = maxOf(0, total - padFrames)
        val keep = total - release
        val dest = if (rs != 0L) inFloats else stagingFloats
        dest.clear()
        if (release > 0) dest.put(work, 0, release * ch)
        // The held-back frames move to the front, where the next chunk is appended.
        if (keep > 0 && release > 0) System.arraycopy(work, release * ch, work, 0, keep * ch)
        fifoFill = keep
        if (release == 0) return 0
        val n: Int
        if (rs != 0L) {
            n = StudioNative.nativeRsProcess(rs, inBuf, release, staging, stagingCapFrames)
            if (n < 0) {
                StudioControl.fail("The HQ resampler rejected a block.")
                throw IllegalStateException("HQ resampler rejected a block")
            }
            fedSinceDrain = true
        } else {
            n = release
        }
        finish(n, ch)
        return n
    }

    private fun convert(buffer: ByteBuffer, frames: Int, c: Cfg, out: FloatArray, offset: Int) {
        val samples = frames * c.channels
        var p = buffer.position()
        var o = offset
        when (c.encoding) {
            C.ENCODING_PCM_16BIT -> for (i in 0 until samples) {
                out[o++] = buffer.getShort(p) / 32768f
                p += 2
            }
            C.ENCODING_PCM_24BIT -> for (i in 0 until samples) {
                val v = (buffer.get(p).toInt() and 0xFF) or ((buffer.get(p + 1).toInt() and 0xFF) shl 8) or (buffer.get(p + 2).toInt() shl 16)
                out[o++] = v / 8388608f
                p += 3
            }
            C.ENCODING_PCM_32BIT -> for (i in 0 until samples) {
                out[o++] = (buffer.getInt(p).toDouble() / 2147483648.0).toFloat()
                p += 4
            }
            else -> for (i in 0 until samples) {
                val v = buffer.getFloat(p)
                // NaN, infinity or a broken decoder value becomes silence.
                out[o++] = if (v >= -8f && v <= 8f) v else 0f
                p += 4
            }
        }
        buffer.position(p)
    }

    /** EQ (only when on), fade/sleep gain (only while one runs) and the limiter, in place in staging. */
    private fun finish(n: Int, ch: Int) {
        val eqOn = eq.begin()
        val target = StudioControl.targetGain.coerceIn(0f, 1f)
        val gainOn = !ramp.isUnity(target)
        val fadeOn = fadeIn.active // v2.3.0 R6
        val fb = stagingFloats
        val fr = frame
        for (f in 0 until n) {
            val b = f * ch
            for (k in 0 until ch) fr[k] = fb.get(b + k)
            if (eqOn) for (k in 0 until ch) fr[k] = eq.sample(fr[k].toDouble(), k).toFloat()
            if (gainOn) {
                val g = ramp.next(target)
                if (g != 1f) for (k in 0 until ch) fr[k] *= g
            }
            if (fadeOn) {
                // v2.3.0 R6: the 10 ms seek fade-in; 1 once it has run.
                val s = fadeIn.next()
                if (s != 1f) for (k in 0 until ch) fr[k] *= s
            }
            val limited = limiter.apply(fr, ch)
            if (eqOn || gainOn || fadeOn || limited) for (k in 0 until ch) fb.put(b + k, fr[k])
        }
    }

    /** Queues [n] frames of staging for the inner sink with their media time. */
    private fun queueStaging(n: Int, c: Cfg) {
        staging.position(0)
        staging.limit(n * c.channels * 4)
        val anchor = if (outAnchorUs == C.TIME_UNSET) 0L else outAnchorUs
        stagingPts = anchor + outFrames * 1_000_000L / c.outRate
        outFrames += n
        stagingEndUs = anchor + outFrames * 1_000_000L / c.outRate
        stagingPending = true
    }

    /** True when nothing is waiting in staging. */
    private fun pushStaging(): Boolean {
        if (!stagingPending) return true
        val accepted = try {
            super.handleBuffer(staging, stagingPts, 1)
        } catch (e: AudioSink.InitializationException) {
            // Android could not open a float output at this rate (after its own retries): use Classic.
            StudioControl.fail("Android could not open a float output (${e.message ?: "AudioTrack"}).")
            throw e
        }
        if (!accepted) return false
        stagingPending = false
        val pos = super.getCurrentPositionUs(false)
        if (pos != AudioSink.CURRENT_POSITION_NOT_SET) StudioControl.leadMs = ((stagingEndUs - pos) / 1000L).coerceIn(0L, 3000L)
        return true
    }

    /** The resampler's zero-padded last samples into staging (which must be empty); resets the resampler. */
    private fun drainTail(c: Cfg) {
        val h = rs
        if (h == 0L) return
        if (!fedSinceDrain) {
            StudioNative.nativeRsReset(h)
            return
        }
        fedSinceDrain = false
        val n = StudioNative.nativeRsDrain(h, staging, stagingCapFrames)
        if (n <= 0) return
        finish(n, c.channels)
        queueStaging(n, c)
    }

    override fun playToEndOfStream() {
        if (bypass) {
            super.playToEndOfStream()
            return
        }
        if (!pushStaging()) return
        val c = cfg
        if (!tailDone) {
            tailDone = true
            fifoFill = 0
            if (c != null && rs != 0L) {
                drainTail(c)
                if (!pushStaging()) return
            }
        }
        val pend = innerPending
        if (pend != null) {
            innerPending = null
            configureInnerLate(pend)
        }
        super.playToEndOfStream()
        eosDone = true
    }

    override fun isEnded(): Boolean {
        if (bypass) return super.isEnded()
        return !stagingPending && !fedSinceDrain && super.isEnded()
    }

    override fun hasPendingData(): Boolean {
        if (bypass) return super.hasPendingData()
        return stagingPending || super.hasPendingData()
    }

    override fun flush() {
        stagingPending = false
        lastInput = null
        inAnchorUs = C.TIME_UNSET
        outAnchorUs = C.TIME_UNSET
        inFrames = 0L
        outFrames = 0L
        needsSync = false
        if (rs != 0L) StudioNative.nativeRsReset(rs)
        fedSinceDrain = false
        fifoFill = 0
        if (!freshConfig) trimStartLeft = 0
        eq.reset()
        limiter.reset()
        fadeIn.arm() // v2.3.0 R6
        tailDone = false
        eosDone = false
        StudioControl.leadMs = 0L
        super.flush()
    }

    override fun reset() {
        flush()
        releaseResampler()
        cfg = null
        bypass = false
        innerFormat = null
        innerPending = null
        ramp.snapTo(StudioControl.targetGain.coerceIn(0f, 1f))
        super.reset()
    }

    override fun release() {
        releaseResampler()
        super.release()
    }
}

/**
 * Classic 16-bit (compatibility): v0.4.1's integer chain, a 16-bit [DefaultAudioSink] with [EqProcessor].
 * This wrapper only measures how far the written audio runs ahead (for fades) and reports the format.
 */
@OptIn(UnstableApi::class)
class ClassicAudioSink private constructor(inner: AudioSink) : ForwardingAudioSink(inner) {

    constructor(context: Context) : this(
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf<AudioProcessor>(EqProcessor()))
            .setEnableFloatOutput(false)
            .build(),
    )

    private var rate = 0
    private var frameBytes = 0
    private var last: ByteBuffer? = null
    private var lastPts = 0L
    private var lastBytes = 0

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
        val raw = MimeTypes.AUDIO_RAW == inputFormat.sampleMimeType
        val bytes = when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        rate = if (raw) inputFormat.sampleRate else 0
        frameBytes = if (raw) bytes * inputFormat.channelCount else 0
        val route = AndroidOutput.currentRoute()
        StudioControl.info.value = StudioInfo(
            engine = "Classic",
            inEncoding = encodingLabel(inputFormat.pcmEncoding),
            inRate = inputFormat.sampleRate,
            outRate = inputFormat.sampleRate,
            channels = inputFormat.channelCount,
            resampling = false,
            routeKind = route.kind,
            routeName = route.name,
            rateSource = "Android's mixer converts the rate if needed",
        )
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (buffer !== last) {
            last = buffer
            lastPts = presentationTimeUs
            lastBytes = buffer.remaining()
        }
        val done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (done) {
            last = null
            if (rate > 0 && frameBytes > 0) {
                val end = lastPts + (lastBytes / frameBytes).toLong() * 1_000_000L / rate
                val pos = super.getCurrentPositionUs(false)
                if (pos != AudioSink.CURRENT_POSITION_NOT_SET) StudioControl.leadMs = ((end - pos) / 1000L).coerceIn(0L, 3000L)
            }
        }
        return done
    }

    override fun flush() {
        last = null
        StudioControl.leadMs = 0L
        super.flush()
    }
}
