package com.ondelune.player.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * The signal certificate's capture (v0.7): on request, a copy of the PACKED bytes exactly as Ondelune Direct
 * hands them to the native USB ring, for about 8 s.
 *
 * Hearing and audio safety: the buffer is allocated by [arm] on the interface thread, never on the playback
 * thread. [tap] only copies bytes that were already written (after [DirectEngine.write]), takes no lock, never
 * allocates and never waits; when the buffer is full it simply stops. Nothing here can change or delay a sample.
 */
object CertificateCapture {
    const val ARMED = 1
    const val CAPTURING = 2
    const val DONE = 3
    const val ABORTED = 4

    const val WHY_FORMAT = 1
    const val WHY_SEEK = 2
    const val WHY_TRACK = 3
    const val WHY_STOPPED = 4

    /** The longest window (8 s) and the largest buffer it may take. */
    const val WINDOW_SEC = 8
    private const val MAX_BYTES = 32 * 1024 * 1024

    /** One capture. Every field the playback thread writes belongs to this session alone. */
    class Session(val rate: Int, val frameBytes: Int, val frames: Int, val uri: Uri) {
        val buffer = ByteArray(frames * frameBytes)

        @Volatile var state: Int = ARMED
        @Volatile var filled: Int = 0
        @Volatile var abortWhy: Int = 0

        // Written once by the first tap (playback thread), read after DONE.
        var altNumber = 0
        var altBits = 0
        var altSubslot = 0
        var altChannels = 0
        var srcBits = 0
        var inputKind = 0

        /** Frames queued in the ring ahead of the first captured frame (how far it runs ahead of the DAC). */
        var leadFrames = 0L
        var firstTapAt = 0L
        val armedAt: Long = SystemClock.elapsedRealtime()

        val progress: Float get() = if (buffer.isEmpty()) 0f else filled.toFloat() / buffer.size
    }

    @Volatile private var session: Session? = null

    /** True while a capture waits for or receives bytes; a single volatile read for the playback thread. */
    val active: Boolean get() = session != null

    /** Interface thread: allocates the window for the stream's current format. */
    fun arm(rate: Int, frameBytes: Int, uri: Uri): Session? {
        if (rate <= 0 || frameBytes <= 0) return null
        val frames = minOf(rate.toLong() * WINDOW_SEC, (MAX_BYTES / frameBytes).toLong()).toInt()
        val s = runCatching { Session(rate, frameBytes, frames, uri) }.getOrNull() ?: return null
        session = s
        return s
    }

    /** Interface thread: forgets the session (the playback thread stops touching it at its next check). */
    fun disarm(s: Session?) {
        if (s == null || session === s) session = null
    }

    /**
     * Playback thread, right after [DirectEngine.write] accepted [len] bytes from [packed] (index 0 on).
     * [freeFramesBefore] is the ring's free space read just before that write. Copies only; never blocks.
     */
    fun tap(packed: ByteBuffer, len: Int, f: DirectFormat, srcBits: Int, kind: Int, freeFramesBefore: Long) {
        val s = session ?: return
        var st = s.state
        if (st == ARMED) {
            if (f.rate != s.rate || f.alt.frameBytes != s.frameBytes) {
                s.abortWhy = WHY_FORMAT
                s.state = ABORTED
                session = null
                return
            }
            s.altNumber = f.alt.alt
            s.altBits = f.alt.bits
            s.altSubslot = f.alt.subslot
            s.altChannels = f.alt.channels
            s.srcBits = srcBits
            s.inputKind = kind
            s.leadFrames = (DirectEngine.ringFrames(f.rate) - freeFramesBefore).coerceAtLeast(0L)
            s.firstTapAt = SystemClock.elapsedRealtime()
            s.state = CAPTURING
            st = CAPTURING
        }
        if (st != CAPTURING) return
        val room = s.buffer.size - s.filled
        val n = minOf(len - len % s.frameBytes, room)
        if (n > 0) {
            packed.position(0)
            packed.get(s.buffer, s.filled, n)
            packed.position(0)
            s.filled += n
        }
        if (s.filled >= s.buffer.size) {
            s.state = DONE
            session = null
        }
    }

    /** Playback thread: the stream changed under the capture (seek, new track or format, stop). */
    fun abort(why: Int) {
        val s = session ?: return
        if (s.state == ARMED || s.state == CAPTURING) {
            s.abortWhy = why
            s.state = ABORTED
        }
        session = null
    }

    fun abortText(why: Int): String = when (why) {
        WHY_FORMAT -> "The stream format changed during the capture."
        WHY_SEEK -> "The music was moved (a seek) during the capture."
        WHY_TRACK -> "The track changed during the capture."
        else -> "The stream stopped during the capture."
    }
}

/** What the reference decode and the comparison found. */
class Comparison(
    /** Null when the comparison ran; otherwise why it could not. */
    val unavailable: String?,
    val identical: Boolean,
    val frames: Int,
    val firstDiffFrame: Long,
    val diffFrames: Long,
    val shaSource: String?,
    val shaDelivered: String,
    /** The file's own time of the first captured frame, from the reference decoder (null when not found). */
    val startUs: Long?,
    val sourceMime: String?,
    val sourceRate: Int?,
    val sourceBits: Int,
    val decoderName: String?,
    val referenceEncoding: String?,
)

/**
 * The independent cross-check: MediaExtractor + MediaCodec decode the same file to INTEGER PCM (never float),
 * pack it with the same [PcmPacker] into the DAC's slots, find the captured stretch near its expected time, and
 * compare byte for byte with SHA-256 of both. Direct itself decodes with FFmpeg to float, so this is a genuine
 * second decoder. Runs on a background thread.
 */
object CertificateVerifier {
    /** How far around the expected time the captured stretch is looked for. */
    private const val SEARCH_US = 2_000_000L

    /** Frames that must match exactly to fix the alignment. */
    private const val ANCHOR = 64

    private const val CHUNK_FRAMES = 4096

    private class Refused(val why: String) : Exception(why)

    fun verify(
        context: Context,
        s: CertificateCapture.Session,
        hintUs: Long,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Comparison {
        val delivered = sha256(s.buffer, 0, s.buffer.size)
        val ex = MediaExtractor()
        try {
            try {
                ex.setDataSource(context, s.uri, null)
            } catch (e: Exception) {
                return unavailable("The file could not be opened for the reference decode.", s, delivered, null, null)
            }
            var ti = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    ti = i
                    fmt = f
                    break
                }
            }
            val format = fmt ?: return unavailable("The file has no audio track the reference decoder can read.", s, delivered, null, null)
            val mime = format.getString(MediaFormat.KEY_MIME)
            val rate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else null
            ex.selectTrack(ti)
            val wide = s.srcBits > 16
            val encodings = if (wide) {
                intArrayOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
            } else {
                intArrayOf(AudioFormat.ENCODING_PCM_16BIT)
            }
            var lastWhy = ""
            for (enc in encodings) {
                if (cancelled()) return unavailable("Cancelled.", s, delivered, mime, rate)
                try {
                    return attempt(ex, format, mime ?: "", rate, enc, s, hintUs, delivered, progress, cancelled)
                } catch (r: Refused) {
                    lastWhy = r.why
                }
            }
            val msg = if (wide) {
                "Reference decoder unavailable for ${s.srcBits}-bit on this phone."
            } else {
                "Reference decoder unavailable on this phone ($lastWhy)."
            }
            return unavailable(msg, s, delivered, mime, rate)
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun unavailable(why: String, s: CertificateCapture.Session, delivered: String, mime: String?, rate: Int?) = Comparison(
        unavailable = why, identical = false, frames = s.frames, firstDiffFrame = -1L, diffFrames = 0L,
        shaSource = null, shaDelivered = delivered, startUs = null, sourceMime = mime, sourceRate = rate,
        sourceBits = s.srcBits, decoderName = null, referenceEncoding = null,
    )

    private fun encodingName(e: Int): String = when (e) {
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit integer"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit integer"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit integer"
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        else -> "encoding $e"
    }

    private fun attempt(
        ex: MediaExtractor,
        source: MediaFormat,
        mime: String,
        fileRate: Int?,
        encoding: Int,
        s: CertificateCapture.Session,
        hintUs: Long,
        delivered: String,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Comparison {
        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw Refused("no decoder for $mime")
        }
        try {
            val f = MediaFormat(source)
            f.setInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
            try {
                codec.configure(f, null, null, 0)
                codec.start()
            } catch (e: Exception) {
                throw Refused("${encodingName(encoding)} refused")
            }
            val decoderName = runCatching { codec.name }.getOrNull()
            ex.seekTo((hintUs - SEARCH_US).coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val matcher = Matcher(s, hintUs)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var kind = -1
            var inChannels = 0
            var maskLowBits = 0
            val chunk = ByteBuffer.allocateDirect(CHUNK_FRAMES * s.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            val chunkArr = ByteArray(CHUNK_FRAMES * s.frameBytes)
            val deadline = SystemClock.elapsedRealtime() + 60_000L

            fun acceptFormat(of: MediaFormat) {
                val outEnc = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) of.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                val outRate = if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) of.getInteger(MediaFormat.KEY_SAMPLE_RATE) else (fileRate ?: 0)
                val ch = if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
                kind = when (outEnc) {
                    AudioFormat.ENCODING_PCM_16BIT -> PcmPacker.IN_PCM16
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmPacker.IN_PCM24
                    AudioFormat.ENCODING_PCM_32BIT -> PcmPacker.IN_PCM32
                    // Float would be a third conversion, not a cross-check: never used.
                    else -> throw Refused("the decoder only gives ${encodingName(outEnc)}")
                }
                val outBits = PcmPacker.valueBits(kind, 0)
                if (outBits < s.srcBits) throw Refused("the decoder gives ${encodingName(outEnc)} for a ${s.srcBits}-bit file")
                if (outRate != s.rate) throw Refused("the decoder gives ${khz(outRate)}, the DAC received ${khz(s.rate)}")
                if (ch != 1 && ch != s.altChannels) throw Refused("$ch channels")
                inChannels = ch
                // A 24-bit source decoded into 32 bits: compare its top 24 bits (the slot's lower bits are cleared).
                val keep = minOf(s.srcBits, s.altBits, s.altSubslot * 8)
                maskLowBits = if (kind == PcmPacker.IN_PCM32 && s.srcBits <= 24) (s.altSubslot * 8 - keep).coerceAtLeast(0) else 0
            }

            while (!matcher.finished) {
                if (cancelled()) return unavailable("Cancelled.", s, delivered, mime, fileRate)
                if (SystemClock.elapsedRealtime() > deadline) return unavailable("The reference decode took too long.", s, delivered, mime, fileRate)
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000L)
                    if (ii >= 0) {
                        val ib = codec.getInputBuffer(ii)
                        val n = if (ib == null) -1 else ex.readSampleData(ib, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000L)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    acceptFormat(codec.outputFormat)
                } else if (oi >= 0) {
                    if (kind < 0) acceptFormat(codec.outputFormat)
                    val ob = codec.getOutputBuffer(oi)
                    if (ob != null && info.size > 0) {
                        ob.order(ByteOrder.LITTLE_ENDIAN)
                        ob.limit(info.offset + info.size)
                        ob.position(info.offset)
                        val inFrameBytes = PcmPacker.inputBytes(kind) * inChannels
                        var timeUs = info.presentationTimeUs
                        while (ob.remaining() >= inFrameBytes && !matcher.finished) {
                            val frames = minOf(ob.remaining() / inFrameBytes, CHUNK_FRAMES)
                            val n = PcmPacker.pack(ob, frames, kind, PcmPacker.valueBits(kind, 0), inChannels, s.altChannels, s.altSubslot, chunk)
                            chunk.position(0)
                            chunk.get(chunkArr, 0, n)
                            chunk.position(0)
                            if (maskLowBits > 0) clearLowBits(chunkArr, n, s.altSubslot, maskLowBits)
                            matcher.feed(chunkArr, frames, timeUs)
                            timeUs += frames * 1_000_000L / s.rate
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (matcher.comparing) progress(matcher.compared.toFloat() / s.frames)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) matcher.endOfFile()
                }
            }
            return matcher.result(delivered, mime, fileRate, decoderName, encodingName(encoding))
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /** Clears the lowest [bits] of every [subslot]-byte little-endian slot. */
    private fun clearLowBits(b: ByteArray, len: Int, subslot: Int, bits: Int) {
        var p = 0
        while (p + subslot <= len) {
            var left = bits
            var k = 0
            while (left > 0 && k < subslot) {
                val m = if (left >= 8) 0 else (0xFF shl left) and 0xFF
                b[p + k] = (b[p + k].toInt() and m).toByte()
                left -= 8
                k++
            }
            p += subslot
        }
    }

    fun sha256(b: ByteArray, off: Int, len: Int): String {
        val d = MessageDigest.getInstance("SHA-256")
        d.update(b, off, len)
        return hex(d.digest())
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (x in bytes) sb.append(String.format("%02x", x.toInt() and 0xFF))
        return sb.toString()
    }

    /**
     * Finds the captured stretch in the decoded stream (by [ANCHOR] exactly matching frames, starting at the
     * capture's first non-silent frame, within ±2 s of the expected time), then compares every following frame.
     */
    private class Matcher(private val s: CertificateCapture.Session, private val hintUs: Long) {
        private val fb = s.frameBytes
        private val cap = s.buffer
        private val n = s.frames

        /** The first capture frame that is not digital silence (0 when all of it is). */
        private val anchorAt: Int
        private val k: Int
        private val ring: ByteArray
        private val ringZeroBefore: LongArray
        private var ringPos = 0
        private var ringCount = 0
        private var zeroRun = 0L

        var comparing = false
            private set
        var finished = false
            private set
        var compared = 0
            private set
        private var nextIndex = 0
        private var firstDiff = -1L
        private var diffs = 0L
        private var startUs: Long? = null
        private var notFound = false
        private var truncated = false
        private val digest = MessageDigest.getInstance("SHA-256")

        init {
            var a = 0
            while (a < n && isZero(cap, a * fb)) a++
            if (a >= n) a = 0
            val kk = minOf(ANCHOR, n - a).coerceAtLeast(1)
            anchorAt = a
            k = kk
            ring = ByteArray(kk * fb)
            ringZeroBefore = LongArray(kk)
        }

        private fun isZero(b: ByteArray, off: Int): Boolean {
            for (i in 0 until fb) if (b[off + i].toInt() != 0) return false
            return true
        }

        private fun same(a: ByteArray, ao: Int, b: ByteArray, bo: Int): Boolean {
            for (i in 0 until fb) if (a[ao + i] != b[bo + i]) return false
            return true
        }

        fun feed(chunk: ByteArray, frames: Int, chunkTimeUs: Long) {
            var j = 0
            while (j < frames && !finished) {
                val off = j * fb
                if (comparing) {
                    // Bulk: compare and hash a run of frames at once.
                    val run = minOf(frames - j, n - nextIndex)
                    for (r in 0 until run) {
                        if (!same(chunk, off + r * fb, cap, (nextIndex + r) * fb)) {
                            if (firstDiff < 0L) firstDiff = (nextIndex + r).toLong()
                            diffs++
                        }
                    }
                    digest.update(chunk, off, run * fb)
                    nextIndex += run
                    compared = nextIndex
                    j += run
                    if (nextIndex >= n) finished = true
                    continue
                }
                // Searching: keep the last k frames and the silence run that preceded each.
                val slot = ringPos
                System.arraycopy(chunk, off, ring, slot * fb, fb)
                ringZeroBefore[slot] = zeroRun
                zeroRun = if (isZero(chunk, off)) zeroRun + 1 else 0L
                ringPos = (ringPos + 1) % k
                if (ringCount < k) ringCount++
                val frameUs = chunkTimeUs + j * 1_000_000L / s.rate
                if (ringCount == k && same(chunk, off, cap, (anchorAt + k - 1) * fb)) {
                    val oldest = ringPos
                    var ok = true
                    for (i in 0 until k) {
                        if (!same(ring, ((oldest + i) % k) * fb, cap, (anchorAt + i) * fb)) {
                            ok = false
                            break
                        }
                    }
                    val startAt = frameUs - (anchorAt + k - 1).toLong() * 1_000_000L / s.rate
                    if (ok && ringZeroBefore[oldest] >= anchorAt && kotlin.math.abs(startAt - hintUs) <= SEARCH_US) {
                        startUs = startAt
                        comparing = true
                        // Frames before the anchor are silence in both; the anchor frames matched exactly.
                        val zeros = ByteArray(minOf(anchorAt, 4096) * fb)
                        var left = anchorAt
                        while (left > 0) {
                            val c = minOf(left, 4096)
                            digest.update(zeros, 0, c * fb)
                            left -= c
                        }
                        digest.update(cap, anchorAt * fb, k * fb)
                        nextIndex = anchorAt + k
                        compared = nextIndex
                        if (nextIndex >= n) finished = true
                    }
                }
                if (!comparing && frameUs > hintUs + SEARCH_US + (anchorAt + k).toLong() * 1_000_000L / s.rate + 200_000L) {
                    notFound = true
                    finished = true
                }
                j++
            }
        }

        fun endOfFile() {
            if (finished) return
            if (comparing) truncated = true else notFound = true
            finished = true
        }

        fun result(delivered: String, mime: String?, rate: Int?, decoder: String?, encoding: String): Comparison {
            if (notFound || !comparing) {
                return Comparison(
                    unavailable = null, identical = false, frames = n, firstDiffFrame = 0L, diffFrames = n.toLong(),
                    shaSource = null, shaDelivered = delivered, startUs = null, sourceMime = mime, sourceRate = rate,
                    sourceBits = s.srcBits, decoderName = decoder, referenceEncoding = encoding,
                )
            }
            var d = diffs
            var first = firstDiff
            if (truncated && nextIndex < n) {
                d += (n - nextIndex).toLong()
                if (first < 0L) first = nextIndex.toLong()
            }
            val src = hex(digest.digest())
            return Comparison(
                unavailable = null, identical = d == 0L && src == delivered, frames = n, firstDiffFrame = first, diffFrames = d,
                shaSource = src, shaDelivered = delivered, startUs = startUs, sourceMime = mime, sourceRate = rate,
                sourceBits = s.srcBits, decoderName = decoder, referenceEncoding = encoding,
            )
        }
    }
}
