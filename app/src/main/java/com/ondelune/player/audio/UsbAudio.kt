package com.ondelune.player.audio

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The native USB streaming engine (app/src/main/cpp/ondelune_usb.cpp). */
object UsbNative {
    val loaded: Boolean = runCatching { System.loadLibrary("ondelune_usb") }.isSuccess

    @JvmStatic external fun nativeCreate(
        fd: Int, ep: Int, maxPacket: Int, fbEp: Int, fbMaxPacket: Int, highSpeed: Boolean,
        dataIntervalLog: Int, rate: Int, frameBytes: Int, ringMs: Int, primeMs: Int,
    ): Long

    @JvmStatic external fun nativeRun(h: Long): Int
    @JvmStatic external fun nativeStop(h: Long)
    @JvmStatic external fun nativeDestroy(h: Long)
    @JvmStatic external fun nativeWrite(h: Long, buffer: ByteBuffer, len: Int): Int
    @JvmStatic external fun nativeFreeFrames(h: Long): Long
    @JvmStatic external fun nativePendingFrames(h: Long): Long
    @JvmStatic external fun nativePlayedFrames(h: Long): Long
    @JvmStatic external fun nativeSetPaused(h: Long, paused: Boolean)
    @JvmStatic external fun nativeSetEndOfStream(h: Long, eos: Boolean)
    @JvmStatic external fun nativeFlush(h: Long)
    @JvmStatic external fun nativeStats(h: Long, out: LongArray)
    @JvmStatic external fun nativeGetSpeed(fd: Int): Int
    @JvmStatic external fun nativeReattach(fd: Int, iface: Int): Int
}

// ---------------------------------------------------------------- Descriptors

/** One streaming alternate setting with a PCM Type I format. */
data class UsbAlt(
    val iface: Int,
    val alt: Int,
    val channels: Int,
    val subslot: Int,
    val bits: Int,
    val ep: Int,
    val maxPacket: Int,
    val interval: Int,
    val syncType: Int,
    val fbEp: Int,
    val fbMaxPacket: Int,
    val terminalLink: Int,
    /** UAC1 only: discrete rates, or (min, max) when [continuous]. */
    val rates: List<Int>,
    val continuous: Boolean,
) {
    val frameBytes: Int get() = channels * subslot
    val syncName: String
        get() = when (syncType) {
            1 -> "async"
            2 -> "adaptive"
            3 -> "sync"
            else -> "none"
        }

    fun describe(): String =
        "alt $alt · $channels ch · $bits-bit in $subslot-byte slot · max packet $maxPacket B · $syncName" +
            (if (fbEp != 0) " · feedback 0x%02x".format(fbEp) else "") + " · ep 0x%02x".format(ep)
}

data class UsbFeature(val unitId: Int, val sourceId: Int, val volumeChannels: List<Int>, val muteChannels: List<Int>)

/** Everything parsed from the raw descriptors that matters for playback. */
class UsbAudioInfo(
    val uac2: Boolean,
    val controlIface: Int,
    val alts: List<UsbAlt>,
    val clockSources: Map<Int, Int>,
    val clockSelectors: Map<Int, List<Int>>,
    val inputTerminalClock: Map<Int, Int>,
    val outputTerminals: Map<Int, Int>,
    val features: Map<Int, UsbFeature>,
    val unitSources: Map<Int, Int>,
) {
    val streamingIface: Int get() = alts.firstOrNull()?.iface ?: -1

    /** The feature unit on the path to a headphone or speaker output that can set volume. */
    fun volumeUnit(): UsbFeature? {
        for ((_, src) in outputTerminals) {
            var id = src
            var guard = 0
            while (guard++ < 16) {
                val fu = features[id]
                if (fu != null) {
                    if (fu.volumeChannels.isNotEmpty()) return fu
                    id = fu.sourceId
                    continue
                }
                id = unitSources[id] ?: break
            }
        }
        return features.values.firstOrNull { it.volumeChannels.isNotEmpty() }
    }

    companion object {
        private fun u8(b: ByteArray, i: Int): Int = if (i < b.size) b[i].toInt() and 0xFF else 0
        private fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
        private fun u24(b: ByteArray, i: Int): Int = u16(b, i) or (u8(b, i + 2) shl 16)
        private fun u32(b: ByteArray, i: Int): Long = (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

        fun parse(raw: ByteArray): UsbAudioInfo? {
            var i = 0
            var curIface = -1
            var curAlt = 0
            var curClass = 0
            var curSub = 0
            var curProto = 0
            var uac2 = false
            var controlIface = -1
            val clockSources = HashMap<Int, Int>()
            val clockSelectors = HashMap<Int, List<Int>>()
            val inputTerminalClock = HashMap<Int, Int>()
            val outputTerminals = HashMap<Int, Int>()
            val features = HashMap<Int, UsbFeature>()
            val unitSources = HashMap<Int, Int>()
            val alts = ArrayList<UsbAlt>()

            // Per alternate setting being read.
            var asChannels = 0
            var asSubslot = 0
            var asBits = 0
            var asPcm = false
            var asTerminal = 0
            var asRates: List<Int> = emptyList()
            var asContinuous = false
            var dataEp = 0
            var dataMax = 0
            var dataInterval = 1
            var dataSync = 0
            var fbEp = 0
            var fbMax = 0
            var uac1Synch = 0

            fun flushAlt() {
                if (curClass == UsbConstants.USB_CLASS_AUDIO && curSub == 2 && curAlt > 0 && asPcm && dataEp != 0 && asSubslot > 0) {
                    val fb = if (fbEp != 0) fbEp else uac1Synch
                    alts += UsbAlt(
                        curIface, curAlt, asChannels, asSubslot, asBits, dataEp, dataMax, dataInterval, dataSync,
                        fb, if (fb != 0) fbMax else 0, asTerminal, asRates, asContinuous,
                    )
                }
                asChannels = 0; asSubslot = 0; asBits = 0; asPcm = false; asTerminal = 0
                asRates = emptyList(); asContinuous = false
                dataEp = 0; dataMax = 0; dataInterval = 1; dataSync = 0; fbEp = 0; fbMax = 0; uac1Synch = 0
            }

            var configs = 0
            while (i + 1 < raw.size) {
                val len = u8(raw, i)
                if (len < 2 || i + len > raw.size) break
                val type = u8(raw, i + 1)
                // Only the first configuration; a second one (for example a UAC1 fallback) is ignored.
                if (type == 2 && ++configs > 1) break
                val d = raw.copyOfRange(i, i + len)
                when (type) {
                    4 -> { // INTERFACE
                        flushAlt()
                        curIface = u8(d, 2)
                        curAlt = u8(d, 3)
                        curClass = u8(d, 5)
                        curSub = u8(d, 6)
                        curProto = u8(d, 7)
                        if (curClass == UsbConstants.USB_CLASS_AUDIO && curSub == 1 && controlIface < 0) {
                            controlIface = curIface
                            uac2 = curProto == 0x20
                        }
                    }
                    0x24 -> if (curClass == UsbConstants.USB_CLASS_AUDIO) { // CS_INTERFACE
                        val sub = u8(d, 2)
                        if (curSub == 1) {
                            if (uac2) {
                                when (sub) {
                                    0x02 -> inputTerminalClock[u8(d, 3)] = u8(d, 7)
                                    0x03 -> {
                                        val tt = u16(d, 4)
                                        if (tt != 0x0101) outputTerminals[u8(d, 3)] = u8(d, 7)
                                    }
                                    0x06 -> {
                                        val id = u8(d, 3)
                                        val src = u8(d, 4)
                                        val n = (len - 6) / 4
                                        val vol = ArrayList<Int>()
                                        val mute = ArrayList<Int>()
                                        for (ch in 0 until n) {
                                            val c = u32(d, 5 + ch * 4)
                                            if ((c shr 2) and 3L == 3L) vol += ch
                                            if (c and 3L == 3L) mute += ch
                                        }
                                        features[id] = UsbFeature(id, src, vol, mute)
                                    }
                                    0x0A -> clockSources[u8(d, 3)] = u8(d, 5)
                                    0x0B -> {
                                        val n = u8(d, 4)
                                        clockSelectors[u8(d, 3)] = (0 until n).map { u8(d, 5 + it) }
                                    }
                                    0x04, 0x05 -> unitSources[u8(d, 3)] = u8(d, 5)
                                    // UAC2: effect unit (0x07) has bSourceID at 6; processing (0x08) and
                                    // extension (0x09) units have their first baSourceID at 7.
                                    0x07 -> unitSources[u8(d, 3)] = u8(d, 6)
                                    0x08, 0x09 -> unitSources[u8(d, 3)] = u8(d, 7)
                                }
                            } else {
                                when (sub) {
                                    0x03 -> {
                                        val tt = u16(d, 4)
                                        if (tt != 0x0101) outputTerminals[u8(d, 3)] = u8(d, 7)
                                    }
                                    0x06 -> {
                                        val id = u8(d, 3)
                                        val src = u8(d, 4)
                                        val cs = u8(d, 5).coerceAtLeast(1)
                                        val n = (len - 7) / cs
                                        val vol = ArrayList<Int>()
                                        val mute = ArrayList<Int>()
                                        for (ch in 0 until n) {
                                            val c = u8(d, 6 + ch * cs)
                                            if (c and 2 != 0) vol += ch
                                            if (c and 1 != 0) mute += ch
                                        }
                                        features[id] = UsbFeature(id, src, vol, mute)
                                    }
                                    0x04, 0x05 -> unitSources[u8(d, 3)] = u8(d, 5)
                                }
                            }
                        } else if (curSub == 2) {
                            if (uac2) {
                                when (sub) {
                                    0x01 -> {
                                        asTerminal = u8(d, 3)
                                        asPcm = u8(d, 5) == 1 && (u32(d, 6) and 1L) != 0L
                                        asChannels = u8(d, 10)
                                    }
                                    0x02 -> if (u8(d, 3) == 1) {
                                        asSubslot = u8(d, 4)
                                        asBits = u8(d, 5)
                                    }
                                }
                            } else {
                                when (sub) {
                                    0x01 -> {
                                        asTerminal = u8(d, 3)
                                        asPcm = u16(d, 5) == 1
                                    }
                                    0x02 -> if (u8(d, 3) == 1) {
                                        asChannels = u8(d, 4)
                                        asSubslot = u8(d, 5)
                                        asBits = u8(d, 6)
                                        val nRates = u8(d, 7)
                                        if (nRates == 0) {
                                            asContinuous = true
                                            asRates = listOf(u24(d, 8), u24(d, 11))
                                        } else {
                                            asRates = (0 until nRates).map { u24(d, 8 + it * 3) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    5 -> if (curClass == UsbConstants.USB_CLASS_AUDIO && curSub == 2 && curAlt > 0) { // ENDPOINT
                        val addr = u8(d, 2)
                        val attr = u8(d, 3)
                        val wMax = u16(d, 4)
                        val interval = u8(d, 6)
                        val isIso = attr and 3 == 1
                        val usage = (attr shr 4) and 3
                        if (isIso && addr and 0x80 == 0) {
                            dataEp = addr
                            dataMax = (wMax and 0x7FF) * (1 + ((wMax shr 11) and 3))
                            dataInterval = interval.coerceAtLeast(1)
                            dataSync = (attr shr 2) and 3
                            if (len >= 9) uac1Synch = u8(d, 8)
                        } else if (isIso && addr and 0x80 != 0 && (usage == 1 || (uac1Synch != 0 && addr == uac1Synch))) {
                            fbEp = addr
                            fbMax = (wMax and 0x7FF).coerceAtLeast(3)
                        }
                    }
                }
                i += len
            }
            flushAlt()
            if (controlIface < 0 || alts.isEmpty()) return null
            // Only the first streaming interface that plays out to the DAC.
            val outIface = alts.first().iface
            return UsbAudioInfo(
                uac2, controlIface, alts.filter { it.iface == outIface },
                clockSources, clockSelectors, inputTerminalClock, outputTerminals, features, unitSources,
            )
        }
    }
}

// ---------------------------------------------------------------- Class-specific requests

/** UAC1 and UAC2 control requests over endpoint zero. Every call returns null or false on failure. */
class UacControl(private val conn: UsbDeviceConnection, private val info: UsbAudioInfo) {
    private val timeout = 300

    private fun getIf(request: Int, cs: Int, cn: Int, entity: Int, len: Int): ByteArray? {
        val buf = ByteArray(len)
        val n = conn.controlTransfer(0xA1, request, (cs shl 8) or cn, (entity shl 8) or info.controlIface, buf, len, timeout)
        return if (n > 0) buf.copyOf(n) else null
    }

    private fun setIf(request: Int, cs: Int, cn: Int, entity: Int, data: ByteArray): Boolean =
        conn.controlTransfer(0x21, request, (cs shl 8) or cn, (entity shl 8) or info.controlIface, data, data.size, timeout) == data.size

    private fun le(v: Long, n: Int): ByteArray = ByteArray(n) { ((v shr (8 * it)) and 0xFF).toByte() }

    private fun s16(b: ByteArray, i: Int): Int = ((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)).toShort().toInt()

    private fun u32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)

    /** The clock source that feeds [alt]'s terminal (following one clock selector), UAC2 only. */
    fun clockFor(alt: UsbAlt): Int? {
        if (!info.uac2) return null
        var id = info.inputTerminalClock[alt.terminalLink] ?: info.clockSources.keys.firstOrNull() ?: return null
        var guard = 0
        while (guard++ < 4) {
            if (info.clockSources.containsKey(id)) return id
            val pins = info.clockSelectors[id] ?: return info.clockSources.keys.firstOrNull()
            val cur = getIf(0x01, 0x01, 0, id, 1)?.get(0)?.toInt()?.and(0xFF) ?: 1
            id = pins.getOrNull(cur - 1) ?: pins.firstOrNull() ?: return null
        }
        return info.clockSources.keys.firstOrNull()
    }

    /** Sub-ranges (min, max, res) of the clock's sample rate, UAC2 RANGE request. */
    fun rateRanges(clock: Int): List<LongArray> {
        val head = getIf(0x02, 0x01, 0, clock, 2) ?: return emptyList()
        if (head.size < 2) return emptyList()
        val n = ((head[0].toInt() and 0xFF) or ((head[1].toInt() and 0xFF) shl 8)).coerceIn(0, 64)
        if (n == 0) return emptyList()
        val all = getIf(0x02, 0x01, 0, clock, 2 + 12 * n) ?: return emptyList()
        val out = ArrayList<LongArray>()
        for (k in 0 until n) {
            val o = 2 + 12 * k
            if (o + 12 > all.size) break
            out += longArrayOf(u32(all, o), u32(all, o + 4), u32(all, o + 8))
        }
        return out
    }

    fun getClockRate(clock: Int): Int? = getIf(0x01, 0x01, 0, clock, 4)?.takeIf { it.size >= 4 }?.let { u32(it, 0).toInt() }

    fun setClockRate(clock: Int, rate: Int): Boolean = setIf(0x01, 0x01, 0, clock, le(rate.toLong(), 4))

    /** UAC1: sampling frequency on the data endpoint. */
    fun setEndpointRate(ep: Int, rate: Int): Boolean {
        val data = le(rate.toLong(), 3)
        return conn.controlTransfer(0x22, 0x01, 0x0100, ep, data, 3, timeout) == 3
    }

    fun getEndpointRate(ep: Int): Int? {
        val buf = ByteArray(3)
        val n = conn.controlTransfer(0xA2, 0x81, 0x0100, ep, buf, 3, timeout)
        return if (n == 3) (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8) or ((buf[2].toInt() and 0xFF) shl 16) else null
    }

    /** Volume range (min, max, res) in 1/256 dB for one channel. */
    fun volumeRange(unit: Int, ch: Int): IntArray? {
        if (info.uac2) {
            val b = getIf(0x02, 0x02, ch, unit, 8) ?: return null
            if (b.size < 8) return null
            return intArrayOf(s16(b, 2), s16(b, 4), s16(b, 6))
        }
        val mn = getIf(0x82, 0x02, ch, unit, 2) ?: return null
        val mx = getIf(0x83, 0x02, ch, unit, 2) ?: return null
        val rs = getIf(0x84, 0x02, ch, unit, 2)
        if (mn.size < 2 || mx.size < 2) return null
        return intArrayOf(s16(mn, 0), s16(mx, 0), if (rs != null && rs.size >= 2) s16(rs, 0) else 256)
    }

    fun getVolume(unit: Int, ch: Int): Int? {
        val b = getIf(if (info.uac2) 0x01 else 0x81, 0x02, ch, unit, 2) ?: return null
        return if (b.size >= 2) s16(b, 0) else null
    }

    fun setVolume(unit: Int, ch: Int, value: Int): Boolean = setIf(0x01, 0x02, ch, unit, le(value.toLong() and 0xFFFF, 2))
}

// ---------------------------------------------------------------- Exact packing

/**
 * Converts decoded PCM to the DAC's integer format. No gain, no dither: integer input is moved, and float
 * input from an N-bit source becomes round(f × 2^(N−1)), clamped. The N-bit value is left-justified into
 * the subslot and written little-endian. Mono is copied to both channels, sample for sample.
 */
object PcmPacker {
    const val IN_PCM16 = 16
    const val IN_PCM24 = 24
    const val IN_PCM32 = 32
    const val IN_FLOAT = 0

    fun inputBytes(kind: Int): Int = when (kind) {
        IN_PCM16 -> 2
        IN_PCM24 -> 3
        else -> 4
    }

    /** The N-bit value of one input sample at absolute [pos], or for float the rounded value at [srcBits]. */
    fun readSample(src: ByteBuffer, pos: Int, kind: Int, srcBits: Int): Long = when (kind) {
        IN_PCM16 -> src.getShort(pos).toLong()
        IN_PCM24 -> {
            val v = (src.get(pos).toInt() and 0xFF) or ((src.get(pos + 1).toInt() and 0xFF) shl 8) or (src.get(pos + 2).toInt() shl 16)
            v.toLong()
        }
        IN_PCM32 -> src.getInt(pos).toLong()
        else -> {
            val f = src.getFloat(pos).toDouble()
            val scale = (1L shl (srcBits - 1)).toDouble()
            val v = if (f.isNaN()) 0L else Math.round(f * scale)
            val hi = (1L shl (srcBits - 1)) - 1L
            val lo = -(1L shl (srcBits - 1))
            v.coerceIn(lo, hi)
        }
    }

    /** Bits carried by one sample of this input. */
    fun valueBits(kind: Int, srcBits: Int): Int = when (kind) {
        IN_PCM16 -> 16
        IN_PCM24 -> 24
        IN_PCM32 -> 32
        else -> srcBits
    }

    /** Writes [v] (a [bits]-bit signed value) left-justified into a [subslot]-byte little-endian slot. */
    fun writeSlot(dst: ByteBuffer, pos: Int, v: Long, bits: Int, subslot: Int) {
        val shift = subslot * 8 - bits
        val w = if (shift >= 0) v shl shift else v shr (-shift)
        for (k in 0 until subslot) dst.put(pos + k, ((w shr (8 * k)) and 0xFF).toByte())
    }

    /**
     * Packs [frames] frames from [src] (position advanced) into [dst] from index 0; returns bytes written.
     * [inChannels] is 1 or the DAC's channel count.
     */
    fun pack(src: ByteBuffer, frames: Int, kind: Int, srcBits: Int, inChannels: Int, outChannels: Int, subslot: Int, dst: ByteBuffer): Int {
        val inBytes = inputBytes(kind)
        val bits = valueBits(kind, srcBits)
        var sp = src.position()
        var dp = 0
        for (f in 0 until frames) {
            if (inChannels == 1) {
                val v = readSample(src, sp, kind, srcBits)
                for (c in 0 until outChannels) {
                    writeSlot(dst, dp, v, bits, subslot)
                    dp += subslot
                }
                sp += inBytes
            } else {
                for (c in 0 until outChannels) {
                    writeSlot(dst, dp, readSample(src, sp, kind, srcBits), bits, subslot)
                    dp += subslot
                    sp += inBytes
                }
            }
        }
        src.position(sp)
        return dp
    }

    /** Reads a slot back to the [bits]-bit value it carries (only for the self-check). */
    private fun readSlot(b: ByteBuffer, pos: Int, bits: Int, subslot: Int): Long {
        var w = 0L
        for (k in 0 until subslot) w = w or ((b.get(pos + k).toLong() and 0xFF) shl (8 * k))
        val total = subslot * 8
        w = (w shl (64 - total)) shr (64 - total)
        return w shr (total - bits)
    }

    /** Known 16- and 24-bit patterns go float → packed bytes → back and must match exactly. */
    fun selfCheck(): String? {
        val p16 = longArrayOf(-32768, -32767, -12345, -256, -1, 0, 1, 255, 256, 12345, 32766, 32767)
        val p24 = longArrayOf(-8388608, -8388607, -1234567, -65536, -1, 0, 1, 65535, 65536, 1234567, 8388606, 8388607)
        for ((bits, pattern) in listOf(16 to p16, 24 to p24)) {
            val src = ByteBuffer.allocateDirect(pattern.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in pattern) src.putFloat((v.toDouble() / (1L shl (bits - 1)).toDouble()).toFloat())
            for (subslot in listOf(2, 3, 4)) {
                if (subslot * 8 < bits) continue
                src.position(0)
                val dst = ByteBuffer.allocateDirect(pattern.size * subslot).order(ByteOrder.LITTLE_ENDIAN)
                val n = pack(src, pattern.size, IN_FLOAT, bits, 1, 1, subslot, dst)
                if (n != pattern.size * subslot) return "packed $n bytes, expected ${pattern.size * subslot}"
                for (k in pattern.indices) {
                    val back = readSlot(dst, k * subslot, bits, subslot)
                    if (back != pattern[k]) return "$bits-bit value ${pattern[k]} came back as $back in a $subslot-byte slot"
                    if (subslot * 8 > bits && (dst.get(k * subslot).toInt() and ((1 shl (subslot * 8 - bits).coerceAtMost(8)) - 1)) != 0) {
                        return "$bits-bit value ${pattern[k]} is not left-justified in a $subslot-byte slot"
                    }
                }
            }
            // Integer input must pass through unchanged as well.
            val ints = ByteBuffer.allocateDirect(pattern.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in pattern) ints.putInt((v shl (32 - bits)).toInt())
            ints.position(0)
            val dst = ByteBuffer.allocateDirect(pattern.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            pack(ints, pattern.size, IN_PCM32, 32, 1, 1, 4, dst)
            for (k in pattern.indices) {
                if (dst.getInt(k * 4).toLong() != (pattern[k] shl (32 - bits))) return "32-bit integer path changed a sample"
            }
        }
        return null
    }
}

/** v0.9.5 T4: whether a USB device is still attached, so an I/O error can be told apart from an unplug. */
object UsbPresence {
    fun isAttached(context: android.content.Context, deviceName: String): Boolean = runCatching {
        val um = context.getSystemService(android.hardware.usb.UsbManager::class.java) ?: return@runCatching true
        um.deviceList.values.any { it.deviceName == deviceName }
    }.getOrDefault(true)

    /** Native return codes that a vanished device produces: ENODEV, EIO, EPROTO, ESHUTDOWN, EPIPE. */
    fun isUnplugCode(rc: Int): Boolean = rc == -19 || rc == -5 || rc == -71 || rc == -108 || rc == -32
}
