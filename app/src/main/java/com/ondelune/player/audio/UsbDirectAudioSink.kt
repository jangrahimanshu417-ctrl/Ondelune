package com.ondelune.player.audio

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * The Media3 sink for Ondelune Direct. Decoded PCM (16-, 24-, 32-bit integer or float) is packed
 * exactly into the DAC's alt-setting format and handed to [DirectEngine]; nothing else touches it:
 * no resampling, gain, dither, EQ, fades or limiter. [setVolume] is ignored; the DAC's own Feature
 * Unit is the only volume.
 *
 * The wrapped [DefaultAudioSink] is never configured. It only answers the sink settings this class
 * does not need (audio attributes, session id, offload queries), so those calls stay harmless.
 */
@OptIn(UnstableApi::class)
class UsbDirectAudioSink(inner: AudioSink) : ForwardingAudioSink(inner) {

    private class Req(
        val kind: Int,
        val srcBits: Int,
        val channels: Int,
        val rate: Int,
        val direct: DirectFormat?,
        val trimStartFrames: Int,
        val declineReason: String?,
        // 2.15.0: encoder padding (MP3/AAC/Opus) is held back and dropped at the end of the track.
        val trimEndFrames: Int = 0,
    )

    private val engine = DirectEngine
    private var listener: AudioSink.Listener? = null
    private var active: Req? = null
    private var pending: Req? = null
    private var preconfigured = false
    private var playing = false
    private var declined = false
    private var eosHandled = false
    private var padUntil = 0L

    // Playback clock: the media time of the first frame written since the anchor, and the engine's
    // count of transmitted frames at that moment.
    private var anchorUs = C.TIME_UNSET
    private var playedBase = 0L
    private var writtenSinceAnchor = 0L
    private var needsSync = false
    private var trimLeft = 0
    private var lastBuffer: ByteBuffer? = null

    // 2.15.0: the last trimEndFrames input frames of the active track, not yet written. Released when more
    // of the same track arrives, dropped at the track end (configure / playToEndOfStream) and on flush.
    private var tail: ByteBuffer? = null

    private var scratch: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var scratchFrames = 0

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        if (MimeTypes.AUDIO_RAW == format.sampleMimeType && kindOf(format.pcmEncoding) >= 0 && format.channelCount in 1..2) {
            // Float is accepted directly, so FFmpeg decodes to exact float and 24-bit FLAC and ALAC keep
            // every bit. The MediaCodec fallback sees this sink through IntegerOnlySink (integer PCM only).
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        return AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    private fun kindOf(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT -> PcmPacker.IN_PCM16
        C.ENCODING_PCM_24BIT -> PcmPacker.IN_PCM24
        C.ENCODING_PCM_32BIT -> PcmPacker.IN_PCM32
        C.ENCODING_PCM_FLOAT -> PcmPacker.IN_FLOAT
        else -> -1
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val kind = kindOf(inputFormat.pcmEncoding)
        val ch = inputFormat.channelCount
        val rate = inputFormat.sampleRate
        val streamingNow = active != null && engine.handleIsLive() && engine.pendingFrames() > 0L
        val srcBits = when (kind) {
            PcmPacker.IN_PCM16 -> 16
            PcmPacker.IN_PCM24 -> 24
            PcmPacker.IN_PCM32 -> 32
            else -> ((if (streamingNow) engine.nextSourceBits else engine.currentSourceBits) ?: 24).let { if (it in 8..32) it else 24 }
        }
        var reason: String? = null
        var df: DirectFormat? = null
        if (MimeTypes.AUDIO_RAW != inputFormat.sampleMimeType || kind < 0 || ch !in 1..2) {
            reason = "Ondelune Direct plays stereo or mono PCM only."
        } else if (!engine.rateSupported(rate)) {
            reason = "${engine.deviceName} cannot play ${khz(rate)} directly, so this track plays through the Android path."
        } else {
            val alt = engine.chooseAlt(srcBits, rate, ch)
            if (alt == null) {
                reason = "${engine.deviceName} offers no format that holds $srcBits-bit at ${khz(rate)} untouched, so this track plays through Android."
            } else {
                df = DirectFormat(alt, rate, srcBits)
            }
        }
        val req = Req(kind, srcBits, ch, rate, df, inputFormat.encoderDelay.coerceAtLeast(0), reason,
            inputFormat.encoderPadding.coerceAtLeast(0))
        // 2.15.0: whatever is still held back is the previous track's encoder padding.
        tail?.clear()
        // The signal certificate never spans two tracks or formats.
        if (CertificateCapture.active) CertificateCapture.abort(CertificateCapture.WHY_TRACK)
        val cur = active
        val curDirect = cur?.direct
        if (cur != null && df != null && curDirect != null && curDirect.alt == df.alt && curDirect.rate == df.rate && !declined) {
            // Gapless: same DAC format, only the packing may change. Everything before this point has
            // already been handed over, so the switch lands exactly on the track boundary.
            active = req
            pending = null
            trimLeft = req.trimStartFrames
        } else {
            pending = req
            preconfigured = streamingNow
        }
    }

    private fun ensureScratch(frameBytes: Int) {
        val frames = 4096
        if (scratchFrames >= frames && scratch.capacity() >= frames * frameBytes) return
        scratch = ByteBuffer.allocateDirect(frames * frameBytes.coerceAtLeast(1)).order(ByteOrder.LITTLE_ENDIAN)
        scratchFrames = frames
    }

    private fun decline(reason: String) {
        if (declined) return
        declined = true
        engine.setEndOfStream(true)
        engine.declineTrack(reason, preconfigured)
    }

    /** Drains the old format, pads with silence, then switches clock and alt setting. False = try later. */
    private fun applyPending(): Boolean {
        val p = pending ?: return true
        if (active != null && engine.handleIsLive() && engine.streaming) {
            if (engine.pendingFrames() > 0L) {
                engine.setEndOfStream(true)
                return false
            }
            val now = SystemClock.elapsedRealtime()
            if (padUntil == 0L) {
                padUntil = now + 15L
                return false
            }
            if (now < padUntil) return false
            padUntil = 0L
        }
        val f = p.direct
        if (f == null) {
            decline(p.declineReason ?: "This track cannot play directly.")
            return false
        }
        if (!engine.isTrusted(f)) {
            engine.requestSafeStart(f)
            return false
        }
        val err = engine.prepare(f)
        if (err != null) {
            engine.addError(err)
            decline("$err This track plays through Android.")
            return false
        }
        if (CertificateCapture.active) CertificateCapture.abort(CertificateCapture.WHY_FORMAT)
        active = p
        pending = null
        preconfigured = false
        anchorUs = C.TIME_UNSET
        writtenSinceAnchor = 0L
        trimLeft = p.trimStartFrames
        ensureScratch(f.alt.frameBytes)
        return true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (declined) return false
        if (engine.gated) return false
        if (pending != null && !applyPending()) return false
        val req = active ?: return false
        val f = req.direct ?: return false
        if (!engine.handleIsLive()) {
            val err = engine.prepare(f)
            if (err != null) {
                decline("$err This track plays through Android.")
                return false
            }
            playedBase = engine.playedFrames()
            anchorUs = C.TIME_UNSET
        }
        if (!engine.streaming && playing) {
            engine.setPaused(false)
            engine.start()
        }
        engine.setEndOfStream(false)
        eosHandled = false
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        val inFrameBytes = PcmPacker.inputBytes(req.kind) * req.channels
        if (buffer !== lastBuffer) {
            lastBuffer = buffer
            syncClock(presentationTimeUs, f.rate)
        }
        // Encoder delay at the very start of a stream is skipped (the sink would otherwise play it).
        if (trimLeft > 0) {
            val skip = minOf(trimLeft, buffer.remaining() / inFrameBytes)
            buffer.position(buffer.position() + skip * inFrameBytes)
            trimLeft -= skip
        }
        val hold = req.trimEndFrames
        if (hold <= 0) {
            pump(buffer, Int.MAX_VALUE, req, f, inFrameBytes)
        } else {
            // 2.15.0: gapless trim of the encoder padding (DefaultAudioSink's TrimmingAudioProcessor does not run
            // here). Only frames beyond the last `hold` ones are written; the rest wait in the tail buffer.
            val holdBytes = hold * inFrameBytes
            val t = tail?.takeIf { it.capacity() >= holdBytes }
                ?: ByteBuffer.allocateDirect(holdBytes).order(ByteOrder.LITTLE_ENDIAN).also { fresh ->
                    tail?.let { prev -> prev.flip(); fresh.put(prev) }
                    tail = fresh
                }
            while (true) {
                val tFrames = t.position() / inFrameBytes
                val rFrames = buffer.remaining() / inFrameBytes
                if (rFrames <= 0) break
                val excess = tFrames + rFrames - hold
                if (excess <= 0) {
                    val lim = buffer.limit()
                    buffer.limit(buffer.position() + rFrames * inFrameBytes)
                    t.put(buffer)
                    buffer.limit(lim)
                    break
                }
                if (tFrames > 0) {
                    val k = minOf(tFrames, excess)
                    t.flip()
                    val w = pump(t, k, req, f, inFrameBytes)
                    t.compact()
                    if (w < k) break
                } else {
                    val w = pump(buffer, excess, req, f, inFrameBytes)
                    if (w < excess) break
                }
            }
        }
        if (buffer.remaining() in 1 until inFrameBytes) buffer.position(buffer.limit())
        val done = !buffer.hasRemaining()
        if (done) lastBuffer = null
        return done
    }

    /** Packs up to [maxFrames] whole frames of [src] into the ring; returns the frames written (fewer = ring full). */
    private fun pump(src: ByteBuffer, maxFrames: Int, req: Req, f: DirectFormat, inFrameBytes: Int): Int {
        var total = 0
        while (total < maxFrames && src.remaining() >= inFrameBytes) {
            val free = engine.freeFrames()
            if (free <= 0L) break
            val frames = minOf(src.remaining() / inFrameBytes, maxFrames - total, scratchFrames, free.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            if (frames <= 0) break
            val start = src.position()
            // Float carries a 24-bit mantissa, so scaling by 2^23 is exact for both 16- and 24-bit sources and
            // never depends on the bit-depth probe. Integer input keeps its own width.
            val convBits = if (req.kind == PcmPacker.IN_FLOAT && f.alt.bits >= 24) 24 else req.srcBits
            val n = PcmPacker.pack(src, frames, req.kind, convBits, req.channels, f.alt.channels, f.alt.subslot, scratch)
            val w = engine.write(scratch, n)
            // Signal certificate: copy what the ring accepted, after the write (no lock, no allocation, no wait).
            if (w > 0 && CertificateCapture.active) CertificateCapture.tap(scratch, w, f, req.srcBits, req.kind, free)
            if (w != n) {
                // Only the streaming thread frees space, so this cannot happen; never drop samples if it does.
                val keptFrames = w / f.alt.frameBytes
                src.position(start + keptFrames * inFrameBytes)
                writtenSinceAnchor += keptFrames
                total += keptFrames
                break
            }
            writtenSinceAnchor += frames
            total += frames
        }
        return total
    }

    /** Frames held back in [tail] (input frames of the active track, not yet written). */
    private fun heldFrames(): Long {
        val req = active ?: return 0L
        val fb = PcmPacker.inputBytes(req.kind) * req.channels
        val t = tail ?: return 0L
        return if (fb > 0) (t.position() / fb).toLong() else 0L
    }

    private fun syncClock(presentationTimeUs: Long, rate: Int) {
        // 2.15.0: held-back padding frames were submitted but not written; count them so trimming never
        // looks like a timestamp jump (DefaultAudioSink also counts submitted minus trimmed frames).
        val heldUs = if (rate > 0) heldFrames() * 1_000_000L / rate else 0L
        if (anchorUs == C.TIME_UNSET) {
            anchorUs = maxOf(0L, presentationTimeUs - heldUs)
            playedBase = engine.playedFrames()
            writtenSinceAnchor = 0L
            needsSync = false
            return
        }
        val expected = anchorUs + writtenSinceAnchor * 1_000_000L / rate + heldUs
        val delta = presentationTimeUs - expected
        if (needsSync || abs(delta) > 200_000L) {
            needsSync = false
            if (delta != 0L) {
                anchorUs += delta
                listener?.onPositionDiscontinuity()
            }
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val req = active ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val f = req.direct ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (anchorUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val played = (engine.playedFrames() - playedBase).coerceIn(0L, writtenSinceAnchor)
        return anchorUs + played * 1_000_000L / f.rate
    }

    override fun play() {
        playing = true
        engine.clearFault()
        engine.setPaused(false)
        if (active != null && !declined && !engine.gated && engine.handleIsLive() && !engine.streaming) engine.start()
    }

    override fun pause() {
        playing = false
        // Whole packets of zeros; the samples already queued wait in the ring.
        engine.setPaused(true)
    }

    override fun handleDiscontinuity() {
        needsSync = true
    }

    override fun playToEndOfStream() {
        // 2.15.0: the held-back tail is the last track's encoder padding; it is never played.
        tail?.clear()
        if (pending != null && !applyPending()) return
        engine.setEndOfStream(true)
        eosHandled = true
    }

    override fun isEnded(): Boolean {
        if (active == null) return pending == null
        return eosHandled && (!engine.handleIsLive() || engine.pendingFrames() == 0L)
    }

    override fun hasPendingData(): Boolean = active != null && engine.handleIsLive() && engine.pendingFrames() > 0L

    override fun setVolume(volume: Float) {
        // Ignored: Direct is sample-exact. The DAC's hardware volume is the only level control.
    }

    override fun flush() {
        if (CertificateCapture.active) CertificateCapture.abort(CertificateCapture.WHY_SEEK)
        engine.flush()
        anchorUs = C.TIME_UNSET
        writtenSinceAnchor = 0L
        needsSync = false
        eosHandled = false
        lastBuffer = null
        padUntil = 0L
        // 2.15.0: held-back frames belong to the old position (a seek refills the tail from new input).
        tail?.clear()
        engine.setEndOfStream(false)
        super.flush()
    }

    override fun reset() {
        if (CertificateCapture.active) CertificateCapture.abort(CertificateCapture.WHY_STOPPED)
        flush()
        engine.stop()
        playing = false
        super.reset()
    }

    override fun release() {
        engine.stop()
        super.release()
    }
}

/**
 * The phone's own decoders are only ever asked for integer PCM (Direct and Studio): float output from
 * them was distorted for 16-bit files on One UI. FFmpeg handles FLAC, ALAC, MP3, AAC, Opus and Vorbis with
 * exact float; this view of the same sink is used only by the MediaCodec fallback renderer (WAV and
 * anything FFmpeg cannot decode). Every other call goes straight to the shared sink.
 */
@OptIn(UnstableApi::class)
class IntegerOnlySink(private val direct: AudioSink) : ForwardingAudioSink(direct) {
    override fun getFormatSupport(format: Format): Int {
        if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) return AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
        return direct.getFormatSupport(format)
    }

    override fun supportsFormat(format: Format): Boolean = direct.supportsFormat(format)
}

