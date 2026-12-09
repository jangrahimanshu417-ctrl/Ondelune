package com.ondelune.player.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.io.IOException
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
    /** v0.9.1: the largest difference of a differing sample, in the source's least significant bits. */
    val maxDiffLsb: Long = 0L,
    /** v0.9.1: no exact alignment, but the stretch lines up on the top 16 bits of every sample here (file time). */
    val nearUs: Long? = null,
    /** v0.9.1: where the stretch was expected (file time) and how far either side it was looked for. */
    val hintUs: Long? = null,
    val searchUs: Long = 0L,
)

/**
 * The independent cross-check. FLAC files are decoded again by Ondelune's own integer FLAC decoder
 * ([FlacReference], exact times from the frame headers); everything else, and FLAC when that decoder cannot
 * read the file or finds no identical stretch, by MediaExtractor + MediaCodec to INTEGER PCM (never float).
 * The reference is packed with the same [PcmPacker] slot layout the DAC received, the captured stretch is
 * located near its expected time, and the window is compared byte for byte with SHA-256 of both. Direct itself
 * decodes with FFmpeg to float, so either reference is a genuine second decoder. Runs on a background thread.
 */
object CertificateVerifier {
    /** How far around the expected time the captured stretch is looked for. */
    private const val SEARCH_US = 6_000_000L

    /** Frames that must match exactly to fix the alignment. */
    private const val ANCHOR = 64

    /** Alignments followed at once (sample-exact loops can repeat an anchor within the window). */
    private const val MAX_CANDIDATES = 8

    private const val CHUNK_FRAMES = 4096

    private const val MIME_FLAC = "audio/flac"
    const val FLAC_DECODER_NAME = "Ondelune reference FLAC decoder"

    private class Refused(val why: String) : Exception(why)

    fun verify(
        context: Context,
        s: CertificateCapture.Session,
        hintUs: Long,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Comparison {
        val delivered = sha256(s.buffer, 0, s.buffer.size)
        var best: Comparison? = null
        var lastWhy = ""
        val ex = MediaExtractor()
        try {
            val opened = try {
                ex.setDataSource(context, s.uri, null)
                true
            } catch (e: Exception) {
                false
            }
            var ti = -1
            var fmt: MediaFormat? = null
            if (opened) {
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("audio/")) {
                        ti = i
                        fmt = f
                        break
                    }
                }
            }
            val mime = fmt?.getString(MediaFormat.KEY_MIME)
            val rate = fmt?.let { if (it.containsKey(MediaFormat.KEY_SAMPLE_RATE)) it.getInteger(MediaFormat.KEY_SAMPLE_RATE) else null }

            // 1. FLAC: Ondelune's own integer decoder first.
            if (mime == MIME_FLAC || FlacReference.looksLikeFlac(context, s.uri)) {
                if (cancelled()) return unavailable("Cancelled.", s, delivered, mime, rate)
                try {
                    val r = flacAttempt(context, s, hintUs, delivered, progress, cancelled)
                    if (cancelled() || r.identical) return r
                    val why = r.unavailable
                    if (why == null) {
                        best = r
                    } else {
                        lastWhy = why
                    }
                } catch (e: Refused) {
                    lastWhy = e.why
                } catch (e: Exception) {
                    lastWhy = "FLAC: " + (e.message ?: e.javaClass.simpleName)
                }
            }

            // 2. MediaCodec: every allowed integer encoding; each first near the hint, then once from the very start.
            val format = fmt
            if (format == null) {
                val why = if (opened) "The file has no audio track the reference decoder can read." else "The file could not be opened for the reference decode."
                return best ?: unavailable(why, s, delivered, null, null)
            }
            ex.selectTrack(ti)
            val wide = s.srcBits > 16
            val encodings = if (wide) {
                intArrayOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
            } else {
                intArrayOf(AudioFormat.ENCODING_PCM_16BIT)
            }
            for (enc in encodings) {
                for (fromStart in booleanArrayOf(false, true)) {
                    if (cancelled()) return unavailable("Cancelled.", s, delivered, mime, rate)
                    val r: Comparison? = try {
                        attempt(ex, format, mime ?: "", rate, enc, fromStart, s, hintUs, delivered, progress, cancelled)
                    } catch (x: Refused) {
                        lastWhy = x.why
                        null
                    }
                    if (r == null) break // this encoding is refused: the next one
                    if (cancelled() || r.identical) return r
                    val why = r.unavailable
                    if (why != null) {
                        lastWhy = why
                        continue
                    }
                    best = better(best, r)
                    // An exact alignment from the seek is what the start would find as well.
                    if (r.startUs != null) break
                }
            }
            best?.let { return it }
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

    /** Exact alignment beats a top-16-bit one, which beats none; then fewer differing frames. Earlier wins ties. */
    private fun rank(c: Comparison): Int = when {
        c.startUs != null -> 3
        c.nearUs != null -> 2
        else -> 1
    }

    private fun better(a: Comparison?, b: Comparison): Comparison {
        if (a == null) return b
        val ra = rank(a)
        val rb = rank(b)
        return if (rb > ra || (rb == ra && rb >= 2 && b.diffFrames < a.diffFrames)) b else a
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

    /**
     * Ondelune's own FLAC decode: positioned on a frame at or before (expected time − search window), every
     * frame's time taken from its header's sample number, each sample packed with [PcmPacker.writeSlot] at the
     * file's bit depth into the DAC's slots (left-justified, exactly as Direct packs it).
     */
    private fun flacAttempt(
        context: Context,
        s: CertificateCapture.Session,
        hintUs: Long,
        delivered: String,
        progress: (Float) -> Unit,
        cancelled: () -> Boolean,
    ): Comparison {
        val ref = FlacReference(context, s.uri)
        try {
            val info = try {
                ref.open()
            } catch (e: IOException) {
                throw Refused("FLAC: " + (e.message ?: "unreadable"))
            }
            if (info.rate != s.rate) throw Refused("the file is ${khz(info.rate)}, the DAC received ${khz(s.rate)}")
            val outCh = s.altChannels
            val sub = s.altSubslot
            if (info.channels != 1 && info.channels != outCh) throw Refused("${info.channels} channels")
            if (sub < 1 || outCh < 1 || outCh * sub != s.frameBytes) throw Refused("unexpected slot layout")
            val fromUs = (hintUs - SEARCH_US - 500_000L).coerceAtLeast(0L)
            val target = fromUs * info.rate.toLong() / 1_000_000L
            val at = ref.locate(target, cancelled)
            if (cancelled()) return unavailable("Cancelled.", s, delivered, MIME_FLAC, info.rate)
            val r = ref.reader(at)
            val dec = FlacFrameDecoder(info)
            val matcher = Matcher(s, hintUs, info.bits)
            val chunkArr = ByteArray(CHUNK_FRAMES * s.frameBytes)
            val out = ByteBuffer.wrap(chunkArr)
            val deadline = SystemClock.elapsedRealtime() + 90_000L
            var nextSample = -1L
            while (!matcher.finished) {
                if (cancelled()) return unavailable("Cancelled.", s, delivered, MIME_FLAC, info.rate)
                if (SystemClock.elapsedRealtime() > deadline) return unavailable("The reference decode took too long.", s, delivered, MIME_FLAC, info.rate)
                val more = try {
                    dec.decodeFrame(r)
                } catch (e: IOException) {
                    // Trailing tags or a cut after the last whole frame end the audio; damage before it is refused.
                    val atTail = nextSample >= 0L && (info.totalSamples <= 0L || nextSample >= info.totalSamples)
                    if (!atTail) throw Refused("FLAC: " + (e.message ?: "unreadable frame"))
                    false
                }
                if (!more) {
                    matcher.endOfFile()
                    break
                }
                val h = dec.header
                nextSample = h.firstSample + h.blockSize
                var done = 0
                while (done < h.blockSize && !matcher.finished) {
                    val frames = minOf(h.blockSize - done, CHUNK_FRAMES)
                    var p = 0
                    if (info.channels == 1) {
                        val mono = dec.channel(0)
                        for (i in done until done + frames) {
                            val v = mono[i]
                            for (c in 0 until outCh) {
                                PcmPacker.writeSlot(out, p, v, info.bits, sub)
                                p += sub
                            }
                        }
                    } else {
                        for (i in done until done + frames) {
                            for (c in 0 until outCh) {
                                PcmPacker.writeSlot(out, p, dec.channel(c)[i], info.bits, sub)
                                p += sub
                            }
                        }
                    }
                    matcher.feed(chunkArr, frames, (h.firstSample + done) * 1_000_000L / info.rate)
                    done += frames
                }
                if (matcher.comparing) progress(matcher.compared.toFloat() / s.frames)
            }
            return matcher.result(delivered, MIME_FLAC, info.rate, FLAC_DECODER_NAME, "integer")
        } finally {
            ref.close()
        }
    }

    private fun attempt(
        ex: MediaExtractor,
        source: MediaFormat,
        mime: String,
        fileRate: Int?,
        encoding: Int,
        fromStart: Boolean,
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
            // From the start, time is counted in decoded frames (exact); after a seek it is the extractor's.
            ex.seekTo(if (fromStart) 0L else (hintUs - SEARCH_US - 500_000L).coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val matcher = Matcher(s, hintUs, s.srcBits)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var kind = -1
            var inChannels = 0
            var maskLowBits = 0
            var decodedFrames = 0L
            val chunk = ByteBuffer.allocateDirect(CHUNK_FRAMES * s.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            val chunkArr = ByteArray(CHUNK_FRAMES * s.frameBytes)
            val deadline = SystemClock.elapsedRealtime() + if (fromStart) 120_000L else 60_000L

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
                // The decoder must give what was asked for, not something it converted to.
                if (outEnc != encoding) throw Refused("asked for ${encodingName(encoding)}, the decoder gives ${encodingName(outEnc)}")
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
                        val inFrameBytes = PcmPacker.inputBytes(kind) * inChannels
                        // The real framing must be whole frames of the announced encoding.
                        if (info.size % inFrameBytes != 0) {
                            throw Refused("the decoder's ${encodingName(encoding)} output is not whole ${inChannels}-channel frames")
                        }
                        ob.order(ByteOrder.LITTLE_ENDIAN)
                        ob.limit(info.offset + info.size)
                        ob.position(info.offset)
                        var timeUs = if (fromStart) decodedFrames * 1_000_000L / s.rate else info.presentationTimeUs
                        while (ob.remaining() >= inFrameBytes && !matcher.finished) {
                            val frames = minOf(ob.remaining() / inFrameBytes, CHUNK_FRAMES)
                            val n = PcmPacker.pack(ob, frames, kind, PcmPacker.valueBits(kind, 0), inChannels, s.altChannels, s.altSubslot, chunk)
                            chunk.position(0)
                            chunk.get(chunkArr, 0, n)
                            chunk.position(0)
                            if (maskLowBits > 0) clearLowBits(chunkArr, n, s.altSubslot, maskLowBits)
                            matcher.feed(chunkArr, frames, timeUs)
                            decodedFrames += frames
                            timeUs = if (fromStart) decodedFrames * 1_000_000L / s.rate else timeUs + frames * 1_000_000L / s.rate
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
     * Finds the captured stretch in the decoded stream and compares it. Anchors of [ANCHOR] exactly matching
     * frames are tried at the capture's first non-silent frame and about 1, 2 and 4 s in, within ±[SEARCH_US] of
     * the expected time; the reference's recent frames are kept, so whichever anchor matches first fixes the
     * alignment and the whole window (from the capture's frame 0) is compared and hashed. Up to
     * [MAX_CANDIDATES] alignments are followed (repeated loops); an identical one ends the search. With no exact
     * anchor, the same search on the top 16 bits of each sample gives the diagnosis.
     */
    private class Matcher(private val s: CertificateCapture.Session, private val hintUs: Long, srcBits: Int) {
        private val fb = s.frameBytes
        private val cap = s.buffer
        private val n = s.frames
        private val rate = s.rate
        private val sub = s.altSubslot
        private val slots = if (sub in 1..8 && fb % sub == 0) fb / sub else 0
        private val slotBits = (sub * 8).coerceAtLeast(1)
        /** One source LSB, as a shift in slot units. */
        private val lsbShift = (slotBits - minOf(maxOf(srcBits, 1), slotBits)).coerceIn(0, 62)
        /** With 2-byte slots the top 16 bits are the whole sample, so the coarse search adds nothing. */
        private val coarse = sub in 3..8 && slots > 0

        private val k: Int
        private val anchors: IntArray
        private val coarseAnchor: BooleanArray
        private val histFrames: Int
        private val hist: ByteArray
        private val windowEndUs: Long
        private var fed = 0L
        private var windowPassed = false

        private class Candidate(val startG: Long, val startUs: Long, val exact: Boolean) {
            var next = 0
            var diffs = 0L
            var firstDiff = -1L
            var maxLsb = 0L
            val digest: MessageDigest? = if (exact) MessageDigest.getInstance("SHA-256") else null
        }

        private val exact = ArrayList<Candidate>()
        private val near = ArrayList<Candidate>()

        var finished = false
            private set

        val comparing: Boolean get() = exact.isNotEmpty() || near.isNotEmpty()

        val compared: Int
            get() {
                var m = 0
                val list = if (exact.isNotEmpty()) exact else near
                for (c in list) if (c.next > m) m = c.next
                return m
            }

        init {
            var a0 = 0
            while (a0 < n && isZero(cap, a0 * fb)) a0++
            if (a0 >= n) a0 = 0
            val kk = minOf(ANCHOR, n - a0).coerceAtLeast(1)
            val list = ArrayList<Int>()
            list.add(a0)
            for (sec in intArrayOf(1, 2, 4)) {
                var a = maxOf(a0, sec * rate)
                while (a + kk <= n && isZero(cap, a * fb)) a++
                if (a + kk <= n && a > list[list.size - 1]) list.add(a)
            }
            k = kk
            anchors = list.toIntArray()
            coarseAnchor = BooleanArray(anchors.size) { i -> coarse && !flatTop(anchors[i], kk) }
            histFrames = anchors[anchors.size - 1] + kk
            hist = ByteArray(histFrames * fb)
            windowEndUs = hintUs + SEARCH_US + histFrames.toLong() * 1_000_000L / rate + 200_000L
        }

        private fun isZero(b: ByteArray, off: Int): Boolean {
            for (i in 0 until fb) if (b[off + i].toInt() != 0) return false
            return true
        }

        private fun same(a: ByteArray, ao: Int, b: ByteArray, bo: Int): Boolean {
            for (i in 0 until fb) if (a[ao + i] != b[bo + i]) return false
            return true
        }

        /** The top 16 bits (the two highest bytes of each little-endian slot) are equal. */
        private fun sameTop(a: ByteArray, ao: Int, b: ByteArray, bo: Int): Boolean {
            for (t in 0 until slots) {
                val p = t * sub + sub - 2
                if (a[ao + p] != b[bo + p] || a[ao + p + 1] != b[bo + p + 1]) return false
            }
            return true
        }

        /** True when every frame of the anchor has the same top 16 bits (too flat to align on). */
        private fun flatTop(a: Int, kk: Int): Boolean {
            for (i in 1 until kk) if (!sameTop(cap, (a + i) * fb, cap, a * fb)) return false
            return true
        }

        private fun slotValue(b: ByteArray, o: Int): Long {
            var w = 0L
            for (q in 0 until sub) w = w or ((b[o + q].toLong() and 0xFFL) shl (8 * q))
            return (w shl (64 - slotBits)) shr (64 - slotBits)
        }

        /** The largest |difference| of the frame's samples, rounded up to source LSBs. */
        private fun lsbDiff(a: ByteArray, ao: Int, b: ByteArray, bo: Int): Long {
            var m = 0L
            for (t in 0 until slots) {
                val d = kotlin.math.abs(slotValue(a, ao + t * sub) - slotValue(b, bo + t * sub))
                if (d > m) m = d
            }
            return (m + (1L shl lsbShift) - 1L) shr lsbShift
        }

        private fun hpos(g: Long): Int = (g % histFrames).toInt() * fb

        private fun compareInto(c: Candidate, src: ByteArray, so: Int) {
            val co = c.next * fb
            if (!same(src, so, cap, co)) {
                if (c.firstDiff < 0L) c.firstDiff = c.next.toLong()
                c.diffs++
                val d = lsbDiff(src, so, cap, co)
                if (d > c.maxLsb) c.maxLsb = d
            }
            c.digest?.update(src, so, fb)
            c.next++
        }

        private fun step(c: Candidate, chunk: ByteArray, off: Int, g: Long) {
            if (c.next >= n || g - c.startG != c.next.toLong()) return
            compareInto(c, chunk, off)
        }

        /**
         * Where a new alignment at [startAt] may go when [list] is full: a candidate that already differs (the
         * most differing), else the one farthest from the expected time if the new one is closer; -1 for none.
         */
        private fun victim(list: ArrayList<Candidate>, startAt: Long): Int {
            var worst = -1
            for (i in list.indices) if (list[i].diffs > 0L && (worst < 0 || list[i].diffs > list[worst].diffs)) worst = i
            if (worst >= 0) return worst
            var far = -1
            var farD = kotlin.math.abs(startAt - hintUs)
            for (i in list.indices) {
                val d = kotlin.math.abs(list[i].startUs - hintUs)
                if (d > farD) {
                    farD = d
                    far = i
                }
            }
            return far
        }

        private fun search(chunk: ByteArray, off: Int, g: Long, frameUs: Long, isExact: Boolean) {
            val list = if (isExact) exact else near
            for (ai in anchors.indices) {
                if (!isExact && !coarseAnchor[ai]) continue
                val a = anchors[ai]
                val endIdx = a + k - 1
                val startG = g - endIdx
                if (startG < 0L) continue
                val startAt = frameUs - endIdx.toLong() * 1_000_000L / rate
                if (kotlin.math.abs(startAt - hintUs) > SEARCH_US) continue
                val capEnd = endIdx * fb
                val endOk = if (isExact) same(chunk, off, cap, capEnd) else sameTop(chunk, off, cap, capEnd)
                if (!endOk) continue
                var ok = true
                for (i in 0 until k - 1) {
                    val hp = hpos(startG + a + i)
                    val cp = (a + i) * fb
                    val eq = if (isExact) same(hist, hp, cap, cp) else sameTop(hist, hp, cap, cp)
                    if (!eq) {
                        ok = false
                        break
                    }
                }
                if (!ok) continue
                var dup = false
                for (c in list) if (c.startG == startG) dup = true
                if (dup) continue
                val slot = if (list.size < MAX_CANDIDATES) list.size else victim(list, startAt)
                if (slot < 0) continue
                // Aligned: the capture's frames 0..endIdx are all still in the history.
                val c = Candidate(startG, startAt, isExact)
                for (ci in 0..endIdx) compareInto(c, hist, hpos(startG + ci))
                if (slot == list.size) {
                    list.add(c)
                } else {
                    list[slot] = c
                }
            }
        }

        fun feed(chunk: ByteArray, frames: Int, chunkTimeUs: Long) {
            var j = 0
            while (j < frames && !finished) {
                val off = j * fb
                val g = fed
                System.arraycopy(chunk, off, hist, hpos(g), fb)
                fed = g + 1
                for (c in exact) step(c, chunk, off, g)
                if (exact.isEmpty()) for (c in near) step(c, chunk, off, g)
                if (!windowPassed) {
                    val frameUs = chunkTimeUs + j.toLong() * 1_000_000L / rate
                    if (frameUs > windowEndUs) {
                        windowPassed = true
                    } else {
                        search(chunk, off, g, frameUs, true)
                        if (exact.isEmpty() && coarse) search(chunk, off, g, frameUs, false)
                    }
                }
                checkDone()
                j++
            }
        }

        private fun checkDone() {
            for (c in exact) {
                if (c.next >= n && c.diffs == 0L) {
                    finished = true
                    return
                }
            }
            if (!windowPassed) return
            val list = if (exact.isNotEmpty()) exact else near
            if (list.isEmpty()) {
                finished = true
                return
            }
            for (c in list) if (c.next < n) return
            finished = true
        }

        fun endOfFile() {
            finished = true
        }

        private fun bestOf(list: ArrayList<Candidate>): Candidate? {
            var b: Candidate? = null
            var bd = Long.MAX_VALUE
            for (c in list) {
                val d = c.diffs + (n - c.next).coerceAtLeast(0).toLong()
                if (d < bd) {
                    bd = d
                    b = c
                }
            }
            return b
        }

        fun result(delivered: String, mime: String?, rate: Int?, decoder: String?, encoding: String): Comparison {
            val pick = bestOf(exact) ?: bestOf(near)
            if (pick == null) {
                return Comparison(
                    unavailable = null, identical = false, frames = n, firstDiffFrame = 0L, diffFrames = n.toLong(),
                    shaSource = null, shaDelivered = delivered, startUs = null, sourceMime = mime, sourceRate = rate,
                    sourceBits = s.srcBits, decoderName = decoder, referenceEncoding = encoding,
                    hintUs = hintUs, searchUs = SEARCH_US,
                )
            }
            var d = pick.diffs
            var first = pick.firstDiff
            if (pick.next < n) {
                d += (n - pick.next).toLong()
                if (first < 0L) first = pick.next.toLong()
            }
            val src = pick.digest?.let { hex(it.digest()) }
            return Comparison(
                unavailable = null, identical = pick.exact && d == 0L && src == delivered, frames = n, firstDiffFrame = first,
                diffFrames = d, shaSource = src, shaDelivered = delivered, startUs = if (pick.exact) pick.startUs else null,
                sourceMime = mime, sourceRate = rate, sourceBits = s.srcBits, decoderName = decoder, referenceEncoding = encoding,
                maxDiffLsb = pick.maxLsb, nearUs = if (pick.exact) null else pick.startUs, hintUs = hintUs, searchUs = SEARCH_US,
            )
        }
    }
}
