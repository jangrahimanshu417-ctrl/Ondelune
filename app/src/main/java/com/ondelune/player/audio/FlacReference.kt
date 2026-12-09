package com.ondelune.player.audio

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/*
 * v0.9.1: the signal certificate's own FLAC decoder (RFC 9639), pure Kotlin and integer-exact. It exists only to
 * re-decode a stretch of the file for the comparison, on a background thread; it never touches playback.
 * Every frame's time comes from the sample number in its own header, never from a byte estimate.
 */

/** The FLAC data is damaged or uses something this decoder does not read. */
internal class FlacError(message: String) : IOException(message)

/** STREAMINFO (+ SEEKTABLE) and where the first frame starts. */
internal class FlacInfo(
    val minBlock: Int,
    val maxBlock: Int,
    val maxFrame: Int,
    val rate: Int,
    val channels: Int,
    val bits: Int,
    /** 0 when unknown. */
    val totalSamples: Long,
    val audioStart: Long,
    /** -1 when unknown. */
    val fileLength: Long,
    val seekSamples: LongArray,
    val seekOffsets: LongArray,
)

internal object FlacCrc {
    val CRC8 = IntArray(256)
    val CRC16 = IntArray(256)

    init {
        for (i in 0 until 256) {
            var c = i
            for (b in 0 until 8) c = if ((c and 0x80) != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF
            CRC8[i] = c
            var d = i shl 8
            for (b in 0 until 8) d = if ((d and 0x8000) != 0) ((d shl 1) xor 0x8005) and 0xFFFF else (d shl 1) and 0xFFFF
            CRC16[i] = d
        }
    }
}

/**
 * MSB-first bit reader over a stream. [offset] is the file offset of the next byte to fetch; [crc16] runs over
 * every byte fetched (a frame resets it at its sync code).
 */
internal class FlacBitReader(private val input: InputStream, startOffset: Long) {
    private val buf = ByteArray(1 shl 16)
    private var len = 0
    private var pos = 0

    /** The current byte; its lowest [left] bits are not read yet. */
    private var cur = 0
    private var left = 0

    var offset: Long = startOffset
        private set
    var crc16 = 0

    private fun fill(): Boolean {
        if (pos < len) return true
        val n = input.read(buf, 0, buf.size)
        if (n <= 0) {
            len = 0
            pos = 0
            return false
        }
        len = n
        pos = 0
        return true
    }

    private fun nextByte() {
        if (pos >= len && !fill()) throw EOFException("the file ends inside a FLAC frame")
        val b = buf[pos++].toInt() and 0xFF
        crc16 = FlacCrc.CRC16[((crc16 ushr 8) xor b) and 0xFF] xor ((crc16 shl 8) and 0xFFFF)
        offset++
        cur = b
        left = 8
    }

    /** True at a byte boundary with nothing more to read. */
    fun atEnd(): Boolean = left == 0 && !fill()

    fun alignToByte() {
        left = 0
    }

    /** [n] (0..32) bits as an unsigned value (for n = 32, the raw 32-bit pattern). */
    fun readBits(n: Int): Int {
        var need = n
        var r = 0
        while (need > 0) {
            if (left == 0) nextByte()
            val take = if (need < left) need else left
            val shift = left - take
            val bits = (cur ushr shift) and ((1 shl take) - 1)
            r = (r shl take) or bits
            left -= take
            need -= take
        }
        return r
    }

    /** [n] (0..64) bits as an unsigned value (for n = 64, the raw pattern). */
    fun readBitsLong(n: Int): Long {
        if (n <= 32) return readBits(n).toLong() and 0xFFFFFFFFL
        val hi = readBits(n - 32).toLong() and 0xFFFFFFFFL
        val lo = readBits(32).toLong() and 0xFFFFFFFFL
        return (hi shl 32) or lo
    }

    /** [n] (0..32) bits, two's complement, sign-extended. */
    fun readSigned(n: Int): Int {
        if (n <= 0) return 0
        val v = readBits(n)
        return (v shl (32 - n)) shr (32 - n)
    }

    /** [n] (0..64) bits, two's complement, sign-extended. */
    fun readSignedLong(n: Int): Long {
        if (n <= 0) return 0L
        val v = readBitsLong(n)
        return (v shl (64 - n)) shr (64 - n)
    }

    /** Counts 0 bits up to and including the next 1 bit; returns the number of 0 bits. */
    fun readUnary(): Int {
        var count = 0
        if (left == 0) nextByte()
        var bits = cur and ((1 shl left) - 1)
        while (bits == 0) {
            count += left
            if (count > (1 shl 28)) throw FlacError("a runaway unary code")
            nextByte()
            bits = cur
        }
        // The highest set bit among the unread ones is the terminating 1; the bits above it were 0s.
        val hb = 31 - Integer.numberOfLeadingZeros(bits)
        count += left - 1 - hb
        left = hb
        return count
    }

    /** Skips [count] whole bytes (at a byte boundary; not added to [crc16]). */
    fun skipBytes(count: Long) {
        left = 0
        var rest = count
        while (rest > 0L) {
            if (pos >= len) {
                val k = input.skip(rest)
                if (k > 0L) {
                    rest -= k
                    offset += k
                    continue
                }
                if (!fill()) throw EOFException("the file ends inside its metadata")
            }
            val take = minOf(rest, (len - pos).toLong()).toInt()
            pos += take
            offset += take
            rest -= take
        }
    }
}

/** One frame's header. */
internal class FlacFrameHeader {
    var blockSize = 0
    var rate = 0
    var channelAssignment = 0
    var channels = 0
    var bits = 0
    var variable = false
    var firstSample = 0L
}

/** Decodes whole frames into per-channel sample arrays at the file's bit depth. */
internal class FlacFrameDecoder(private val info: FlacInfo) {
    val header = FlacFrameHeader()
    private var samples: Array<LongArray> = Array(info.channels) { LongArray(maxOf(info.maxBlock, 4608)) }
    private val coef = LongArray(32)

    /** The samples of [ch] for the last decoded frame (indices 0 until [FlacFrameHeader.blockSize]). */
    fun channel(ch: Int): LongArray = samples[ch]

    /** Reads one frame header (the reader at a byte boundary). False at a clean end of the file. */
    fun readHeader(r: FlacBitReader, h: FlacFrameHeader): Boolean {
        if (r.atEnd()) return false
        r.crc16 = 0
        var crc8 = 0
        fun byte(): Int {
            val b = r.readBits(8)
            crc8 = FlacCrc.CRC8[(crc8 xor b) and 0xFF]
            return b
        }
        val b0 = byte()
        val b1 = byte()
        if (b0 != 0xFF || (b1 and 0xFE) != 0xF8) throw FlacError("no frame sync")
        h.variable = (b1 and 1) == 1
        val b2 = byte()
        val bsCode = b2 ushr 4
        val srCode = b2 and 0x0F
        val b3 = byte()
        val chCode = b3 ushr 4
        val ssCode = (b3 ushr 1) and 7
        if ((b3 and 1) != 0) throw FlacError("reserved header bit set")

        // The UTF-8-style coded frame or sample number.
        val lead = byte()
        val extra = when {
            (lead and 0x80) == 0 -> 0
            (lead and 0xE0) == 0xC0 -> 1
            (lead and 0xF0) == 0xE0 -> 2
            (lead and 0xF8) == 0xF0 -> 3
            (lead and 0xFC) == 0xF8 -> 4
            (lead and 0xFE) == 0xFC -> 5
            lead == 0xFE -> 6
            else -> throw FlacError("bad coded number")
        }
        // Value bits of the lead byte: 7 for a single byte, then 5, 4, 3, 2, 1, 0.
        var value = (lead and (if (extra == 0) 0x7F else (0x3F shr extra))).toLong()
        for (i in 0 until extra) {
            val c = byte()
            if ((c and 0xC0) != 0x80) throw FlacError("bad coded number")
            value = (value shl 6) or (c and 0x3F).toLong()
        }
        if (!h.variable && extra > 5) throw FlacError("frame number too long")

        h.blockSize = when (bsCode) {
            0 -> throw FlacError("reserved block size")
            1 -> 192
            2, 3, 4, 5 -> 576 shl (bsCode - 2)
            6 -> byte() + 1
            7 -> {
                val hi = byte()
                val lo = byte()
                ((hi shl 8) or lo) + 1
            }
            else -> 256 shl (bsCode - 8)
        }
        h.rate = when (srCode) {
            0 -> info.rate
            1 -> 88200
            2 -> 176400
            3 -> 192000
            4 -> 8000
            5 -> 16000
            6 -> 22050
            7 -> 24000
            8 -> 32000
            9 -> 44100
            10 -> 48000
            11 -> 96000
            12 -> byte() * 1000
            13 -> {
                val hi = byte()
                val lo = byte()
                (hi shl 8) or lo
            }
            14 -> {
                val hi = byte()
                val lo = byte()
                ((hi shl 8) or lo) * 10
            }
            else -> throw FlacError("invalid sample rate code")
        }
        h.channelAssignment = chCode
        h.channels = when (chCode) {
            in 0..7 -> chCode + 1
            8, 9, 10 -> 2
            else -> throw FlacError("reserved channel assignment")
        }
        h.bits = when (ssCode) {
            0 -> info.bits
            1 -> 8
            2 -> 12
            4 -> 16
            5 -> 20
            6 -> 24
            7 -> 32
            else -> throw FlacError("reserved sample size")
        }
        val stored = r.readBits(8)
        if (stored != crc8) throw FlacError("header CRC mismatch")
        if (h.channels != info.channels) throw FlacError("channel count differs from STREAMINFO")
        if (h.bits != info.bits) throw FlacError("bit depth differs from STREAMINFO")
        if (h.rate != info.rate) throw FlacError("sample rate differs from STREAMINFO")
        if (info.maxBlock > 0 && h.blockSize > info.maxBlock) throw FlacError("block larger than STREAMINFO allows")
        h.firstSample = if (h.variable) {
            value
        } else {
            // Fixed blocking: the frame number times the stream's block size (STREAMINFO's, as the last frame may be short).
            val bs = if (info.maxBlock > 0 && info.minBlock == info.maxBlock) info.maxBlock else h.blockSize
            value * bs.toLong()
        }
        return true
    }

    /** Decodes one whole frame (header, subframes, CRC-16). False at a clean end of the file. */
    fun decodeFrame(r: FlacBitReader): Boolean {
        val h = header
        if (!readHeader(r, h)) return false
        val n = h.blockSize
        if (samples[0].size < n) samples = Array(info.channels) { LongArray(n) }
        val bps = h.bits
        when (h.channelAssignment) {
            8 -> { // left/side: side = left - right
                readSubframe(r, n, bps, samples[0])
                readSubframe(r, n, bps + 1, samples[1])
                val l = samples[0]
                val s = samples[1]
                for (i in 0 until n) s[i] = l[i] - s[i]
            }
            9 -> { // side/right: left = side + right
                readSubframe(r, n, bps + 1, samples[0])
                readSubframe(r, n, bps, samples[1])
                val s = samples[0]
                val rr = samples[1]
                for (i in 0 until n) s[i] = s[i] + rr[i]
            }
            10 -> { // mid/side: mid = (left + right) >> 1, side = left - right
                readSubframe(r, n, bps, samples[0])
                readSubframe(r, n, bps + 1, samples[1])
                val m = samples[0]
                val s = samples[1]
                for (i in 0 until n) {
                    val side = s[i]
                    val mid = (m[i] shl 1) or (side and 1L)
                    m[i] = (mid + side) shr 1
                    s[i] = (mid - side) shr 1
                }
            }
            else -> for (c in 0 until h.channels) readSubframe(r, n, bps, samples[c])
        }
        r.alignToByte()
        val calc = r.crc16
        val stored = r.readBits(16)
        if (stored != calc) throw FlacError("frame CRC mismatch")
        return true
    }

    private fun readSubframe(r: FlacBitReader, n: Int, bps: Int, out: LongArray) {
        if (r.readBits(1) != 0) throw FlacError("subframe padding bit set")
        val type = r.readBits(6)
        var wasted = 0
        if (r.readBits(1) == 1) wasted = r.readUnary() + 1
        val bits = bps - wasted
        if (bits < 1) throw FlacError("too many wasted bits")
        when {
            type == 0 -> {
                val v = r.readSignedLong(bits)
                for (i in 0 until n) out[i] = v
            }
            type == 1 -> for (i in 0 until n) out[i] = r.readSignedLong(bits)
            type in 8..12 -> fixed(r, n, bits, type - 8, out)
            type >= 32 -> lpc(r, n, bits, type - 31, out)
            else -> throw FlacError("reserved subframe type $type")
        }
        if (wasted > 0) for (i in 0 until n) out[i] = out[i] shl wasted
    }

    private fun fixed(r: FlacBitReader, n: Int, bits: Int, order: Int, out: LongArray) {
        if (order > n) throw FlacError("predictor order above the block size")
        for (i in 0 until order) out[i] = r.readSignedLong(bits)
        residual(r, n, order, out)
        when (order) {
            1 -> for (i in 1 until n) out[i] += out[i - 1]
            2 -> for (i in 2 until n) out[i] += 2L * out[i - 1] - out[i - 2]
            3 -> for (i in 3 until n) out[i] += 3L * out[i - 1] - 3L * out[i - 2] + out[i - 3]
            4 -> for (i in 4 until n) out[i] += 4L * out[i - 1] - 6L * out[i - 2] + 4L * out[i - 3] - out[i - 4]
            else -> Unit
        }
    }

    private fun lpc(r: FlacBitReader, n: Int, bits: Int, order: Int, out: LongArray) {
        if (order > n) throw FlacError("predictor order above the block size")
        for (i in 0 until order) out[i] = r.readSignedLong(bits)
        val precision = r.readBits(4) + 1
        if (precision == 16) throw FlacError("invalid LPC precision")
        val shift = r.readSigned(5)
        if (shift < 0) throw FlacError("negative LPC shift")
        for (j in 0 until order) coef[j] = r.readSigned(precision).toLong()
        residual(r, n, order, out)
        for (i in order until n) {
            var sum = 0L
            for (j in 0 until order) sum += coef[j] * out[i - 1 - j]
            out[i] += sum shr shift
        }
    }

    /** Rice / Rice2 partitioned residual into out[order until n]. */
    private fun residual(r: FlacBitReader, n: Int, order: Int, out: LongArray) {
        val method = r.readBits(2)
        if (method > 1) throw FlacError("reserved residual coding")
        val paramBits = if (method == 0) 4 else 5
        val escape = if (method == 0) 15 else 31
        val partOrder = r.readBits(4)
        val parts = 1 shl partOrder
        if ((n and (parts - 1)) != 0) throw FlacError("block size not divisible into partitions")
        val perPart = n shr partOrder
        if (perPart < order) throw FlacError("partition smaller than the predictor order")
        var i = order
        for (p in 0 until parts) {
            val count = if (p == 0) perPart - order else perPart
            val k = r.readBits(paramBits)
            if (k == escape) {
                val eb = r.readBits(5)
                for (x in 0 until count) out[i + x] = if (eb == 0) 0L else r.readSignedLong(eb)
            } else {
                for (x in 0 until count) {
                    val q = r.readUnary().toLong()
                    val u = if (k > 0) (q shl k) or (r.readBits(k).toLong() and 0xFFFFFFFFL) else q
                    out[i + x] = (u ushr 1) xor -(u and 1L)
                }
            }
            i += count
        }
    }
}

/** Opens a FLAC file through the ContentResolver, reads its metadata, finds frames and positions a reader. */
internal class FlacReference(private val context: Context, private val uri: Uri) {
    private var stream: InputStream? = null
    lateinit var info: FlacInfo
        private set
    private lateinit var probe: FlacFrameDecoder

    private fun openAt(at: Long): InputStream {
        val s = context.contentResolver.openInputStream(uri) ?: throw FlacError("the file could not be opened")
        try {
            var rest = at
            while (rest > 0L) {
                val k = s.skip(rest)
                if (k > 0L) {
                    rest -= k
                    continue
                }
                if (s.read() < 0) throw EOFException("seek past the end of the file")
                rest--
            }
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    /** A reader at file offset [at] (closes the previous one). */
    fun reader(at: Long): FlacBitReader {
        close()
        val s = openAt(at)
        stream = s
        return FlacBitReader(s, at)
    }

    fun close() {
        stream?.let { runCatching { it.close() } }
        stream = null
    }

    /** Reads "fLaC" (after an optional ID3v2 tag), STREAMINFO and SEEKTABLE. */
    fun open(): FlacInfo {
        val length = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        val r = reader(0L)
        var magic = r.readBits(32)
        if (magic ushr 8 == 0x494433) { // "ID3"
            r.readBits(8) // minor version
            val flags = r.readBits(8)
            var size = 0L
            for (i in 0 until 4) size = (size shl 7) or (r.readBits(8) and 0x7F).toLong()
            if ((flags and 0x10) != 0) size += 10L
            r.skipBytes(size)
            magic = r.readBits(32)
        }
        if (magic != 0x664C6143) throw FlacError("not a FLAC stream") // "fLaC"
        var si: IntArray? = null
        var total = 0L
        var seekS = LongArray(0)
        var seekO = LongArray(0)
        var first = true
        while (true) {
            val last = r.readBits(1) == 1
            val type = r.readBits(7)
            val len = r.readBits(24)
            if (first && type != 0) throw FlacError("STREAMINFO missing")
            first = false
            when (type) {
                0 -> {
                    if (len < 34) throw FlacError("short STREAMINFO")
                    val minBlock = r.readBits(16)
                    val maxBlock = r.readBits(16)
                    r.readBits(24) // min frame size
                    val maxFrame = r.readBits(24)
                    val rate = r.readBits(20)
                    val ch = r.readBits(3) + 1
                    val bits = r.readBits(5) + 1
                    total = r.readBitsLong(36)
                    r.skipBytes(16L + (len - 34)) // MD5 and anything after it
                    si = intArrayOf(minBlock, maxBlock, maxFrame, rate, ch, bits)
                }
                3 -> {
                    val count = len / 18
                    seekS = LongArray(count)
                    seekO = LongArray(count)
                    for (i in 0 until count) {
                        seekS[i] = r.readBitsLong(64)
                        seekO[i] = r.readBitsLong(64)
                        r.readBits(16)
                    }
                    r.skipBytes((len - count * 18).toLong())
                }
                127 -> throw FlacError("invalid metadata block")
                else -> r.skipBytes(len.toLong())
            }
            if (last) break
        }
        val v = si ?: throw FlacError("STREAMINFO missing")
        if (v[3] <= 0) throw FlacError("no sample rate")
        if (v[5] < 4 || v[5] > 32) throw FlacError("unsupported bit depth ${v[5]}")
        val fi = FlacInfo(
            minBlock = v[0], maxBlock = v[1], maxFrame = v[2], rate = v[3], channels = v[4], bits = v[5],
            totalSamples = total, audioStart = r.offset, fileLength = length, seekSamples = seekS, seekOffsets = seekO,
        )
        info = fi
        probe = FlacFrameDecoder(fi)
        close()
        return fi
    }

    /**
     * The first frame at or after [from] (looking at most [scan] bytes ahead) whose header and whole-frame CRC-16
     * check out; returns its offset (and its header in [h]) or -1.
     */
    fun findFrame(from: Long, scan: Int, h: FlacFrameHeader): Long {
        val block = ByteArray(scan + 16)
        var got = 0
        val s = try {
            openAt(from)
        } catch (e: IOException) {
            return -1L
        }
        try {
            while (got < block.size) {
                val k = s.read(block, got, block.size - got)
                if (k <= 0) break
                got += k
            }
        } finally {
            runCatching { s.close() }
        }
        var i = 0
        while (i + 1 < got && i < scan) {
            if (block[i] == 0xFF.toByte() && (block[i + 1].toInt() and 0xFE) == 0xF8) {
                val ok = try {
                    probe.readHeader(FlacBitReader(ByteArrayInputStream(block, i, got - i), from + i), h)
                } catch (e: IOException) {
                    false
                }
                if (ok && (info.totalSamples <= 0L || h.firstSample < info.totalSamples)) {
                    // Confirm with the whole frame (CRC-16), read from the file.
                    val at = from + i
                    val whole = try {
                        val r = reader(at)
                        probe.decodeFrame(r)
                    } catch (e: IOException) {
                        false
                    } finally {
                        close()
                    }
                    if (whole) {
                        val ph = probe.header
                        h.blockSize = ph.blockSize
                        h.rate = ph.rate
                        h.channelAssignment = ph.channelAssignment
                        h.channels = ph.channels
                        h.bits = ph.bits
                        h.variable = ph.variable
                        h.firstSample = ph.firstSample
                        return at
                    }
                }
            }
            i++
        }
        return -1L
    }

    /**
     * The offset of a frame whose first sample is at or before [target] and as close to it as reasonably found:
     * SEEKTABLE first (checked against the frame really there), then an interpolation search on frame headers.
     * Times always come from frame headers; the byte arithmetic only chooses where to look.
     */
    fun locate(target: Long, cancelled: () -> Boolean): Long {
        val fi = info
        if (target <= 0L) return fi.audioStart
        val h = FlacFrameHeader()
        var lo = fi.audioStart
        var loSample = 0L
        var bestS = -1L
        var bestO = 0L
        for (i in fi.seekSamples.indices) {
            val smp = fi.seekSamples[i]
            if (smp in 0L..target && smp > bestS) {
                bestS = smp
                bestO = fi.seekOffsets[i]
            }
        }
        if (bestS > 0L && bestO > 0L) {
            val off = fi.audioStart + bestO
            if (findFrame(off, 64, h) == off && h.firstSample in 0L..target) {
                lo = off
                loSample = h.firstSample
            }
        }
        var hi = fi.fileLength
        var hiSample = fi.totalSamples
        if (hi <= lo || hiSample <= loSample) return lo
        val scan = maxOf(256 * 1024, if (fi.maxFrame > 0) fi.maxFrame * 3 else 1024 * 1024)
        val margin = if (fi.maxFrame > 0) fi.maxFrame.toLong() * 2 else 64L * 1024
        val near = fi.rate.toLong() * 2
        var tries = 0
        while (tries < 24 && target - loSample > near && hi > lo && hiSample > loSample && !cancelled()) {
            tries++
            val frac = (target - loSample).toDouble() / (hiSample - loSample).toDouble()
            var guess = lo + ((hi - lo).toDouble() * frac).toLong() - margin
            if (guess <= lo) guess = lo + 1
            if (guess >= hi) break
            val off = findFrame(guess, scan, h)
            if (off < 0L || off >= hi) {
                hi = guess
                continue
            }
            if (h.firstSample <= target) {
                if (off <= lo) break
                lo = off
                loSample = h.firstSample
            } else {
                hi = off
                hiSample = h.firstSample
            }
        }
        return lo
    }

    companion object {
        /** True when the file starts with "fLaC" (after an optional ID3v2 tag). */
        fun looksLikeFlac(context: Context, uri: Uri): Boolean = runCatching {
            val s = context.contentResolver.openInputStream(uri) ?: return@runCatching false
            s.use {
                val head = ByteArray(10)
                var got = 0
                while (got < head.size) {
                    val k = it.read(head, got, head.size - got)
                    if (k <= 0) break
                    got += k
                }
                if (got >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()) {
                    true
                } else if (got == 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                    var size = 0L
                    for (i in 6 until 10) size = (size shl 7) or (head[i].toLong() and 0x7F)
                    if ((head[5].toInt() and 0x10) != 0) size += 10L
                    var rest = size
                    while (rest > 0L) {
                        val k = it.skip(rest)
                        if (k <= 0L) break
                        rest -= k
                    }
                    val m = ByteArray(4)
                    var g = 0
                    while (g < 4) {
                        val k = it.read(m, g, 4 - g)
                        if (k <= 0) break
                        g += k
                    }
                    g == 4 && m[0] == 'f'.code.toByte() && m[1] == 'L'.code.toByte() && m[2] == 'a'.code.toByte() && m[3] == 'C'.code.toByte()
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }
}
