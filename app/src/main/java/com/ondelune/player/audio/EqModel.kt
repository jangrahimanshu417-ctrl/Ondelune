package com.ondelune.player.audio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class FilterType(val code: String, val label: String) {
    PK("PK", "Peak"),
    LSC("LSC", "Low shelf"),
    HSC("HSC", "High shelf"),
    LP("LP", "Low-pass"),
    HP("HP", "High-pass"),
    ;

    val hasGain: Boolean get() = this == PK || this == LSC || this == HSC

    companion object {
        fun of(code: String?): FilterType = entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: PK
    }
}

data class EqBand(
    val type: FilterType = FilterType.PK,
    val freq: Float = 1000f,
    val gain: Float = 0f,
    val q: Float = 0.7f,
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", type.code).put("freq", freq.toDouble()).put("gain", gain.toDouble())
        .put("q", q.toDouble()).put("on", enabled)

    companion object {
        fun fromJson(o: JSONObject) = EqBand(
            type = FilterType.of(o.optString("type")),
            freq = o.optDouble("freq", 1000.0).toFloat(),
            gain = o.optDouble("gain", 0.0).toFloat(),
            q = o.optDouble("q", 0.7).toFloat(),
            enabled = o.optBoolean("on", true),
        )
    }
}

data class EqSettings(
    val graphicOn: Boolean = false,
    val graphic: List<Float> = List(10) { 0f },
    val paramOn: Boolean = false,
    val bands: List<EqBand> = emptyList(),
    val preamp: Float = 0f,
    val profileName: String? = null,
) {
    /** True when the processor would not change a single sample. */
    fun isFlat(): Boolean {
        val graphicFlat = !graphicOn || graphic.all { abs(it) < 0.01f }
        val paramFlat = !paramOn || (abs(preamp) < 0.01f && bands.none { it.enabled && (!it.type.hasGain || abs(it.gain) >= 0.01f) })
        return graphicFlat && paramFlat
    }

    fun toJson(): JSONObject {
        val g = JSONArray()
        graphic.forEach { g.put(it.toDouble()) }
        val b = JSONArray()
        bands.forEach { b.put(it.toJson()) }
        return JSONObject()
            .put("graphicOn", graphicOn).put("graphic", g)
            .put("paramOn", paramOn).put("bands", b)
            .put("preamp", preamp.toDouble())
            .put("profile", profileName ?: "")
    }

    companion object {
        fun fromJson(o: JSONObject?): EqSettings {
            if (o == null) return EqSettings()
            val g = o.optJSONArray("graphic")
            val graphic = List(10) { i -> (g?.optDouble(i, 0.0) ?: 0.0).toFloat().coerceIn(-12f, 12f) }
            val b = o.optJSONArray("bands")
            val bands = ArrayList<EqBand>()
            if (b != null) for (i in 0 until b.length()) b.optJSONObject(i)?.let { bands += EqBand.fromJson(it) }
            return EqSettings(
                graphicOn = o.optBoolean("graphicOn", false),
                graphic = graphic,
                paramOn = o.optBoolean("paramOn", false),
                bands = bands.take(10),
                preamp = o.optDouble("preamp", 0.0).toFloat(),
                profileName = o.optString("profile").takeIf { it.isNotBlank() },
            )
        }
    }
}

object EqMath {
    val GRAPHIC_FREQS = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    val GRAPHIC_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    const val GRAPHIC_Q = 1.41f

    /** RBJ cookbook biquad, normalised: [b0, b1, b2, a1, a2]. Returns null when the band cannot run at [fs]. */
    fun coefficients(type: FilterType, freq: Float, gainDb: Float, q: Float, fs: Int): DoubleArray? {
        if (fs <= 0) return null
        val f = freq.toDouble()
        if (f <= 1.0 || f >= fs * 0.49) return null
        val qq = q.toDouble().coerceIn(0.1, 20.0)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f / fs
        val cw = cos(w0)
        val sw = sin(w0)
        val alpha = sw / (2.0 * qq)
        val sa = 2.0 * sqrt(a) * alpha
        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double
        when (type) {
            FilterType.PK -> {
                b0 = 1 + alpha * a; b1 = -2 * cw; b2 = 1 - alpha * a
                a0 = 1 + alpha / a; a1 = -2 * cw; a2 = 1 - alpha / a
            }
            FilterType.LSC -> {
                b0 = a * ((a + 1) - (a - 1) * cw + sa)
                b1 = 2 * a * ((a - 1) - (a + 1) * cw)
                b2 = a * ((a + 1) - (a - 1) * cw - sa)
                a0 = (a + 1) + (a - 1) * cw + sa
                a1 = -2 * ((a - 1) + (a + 1) * cw)
                a2 = (a + 1) + (a - 1) * cw - sa
            }
            FilterType.HSC -> {
                b0 = a * ((a + 1) + (a - 1) * cw + sa)
                b1 = -2 * a * ((a - 1) + (a + 1) * cw)
                b2 = a * ((a + 1) + (a - 1) * cw - sa)
                a0 = (a + 1) - (a - 1) * cw + sa
                a1 = 2 * ((a - 1) - (a + 1) * cw)
                a2 = (a + 1) - (a - 1) * cw - sa
            }
            FilterType.LP -> {
                b0 = (1 - cw) / 2; b1 = 1 - cw; b2 = (1 - cw) / 2
                a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha
            }
            FilterType.HP -> {
                b0 = (1 + cw) / 2; b1 = -(1 + cw); b2 = (1 + cw) / 2
                a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha
            }
        }
        return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    fun magnitudeDb(c: DoubleArray, freq: Double, fs: Int): Double {
        val w = 2.0 * PI * freq / fs
        val c1 = cos(w)
        val s1 = sin(w)
        val c2 = cos(2 * w)
        val s2 = sin(2 * w)
        val nr = c[0] + c[1] * c1 + c[2] * c2
        val ni = c[1] * s1 + c[2] * s2
        val dr = 1.0 + c[3] * c1 + c[4] * c2
        val di = c[3] * s1 + c[4] * s2
        val num = nr * nr + ni * ni
        val den = (dr * dr + di * di).coerceAtLeast(1e-18)
        return 10.0 * log10((num / den).coerceAtLeast(1e-18))
    }

    /** All active filters of [s] at [fs], in processing order. */
    fun filters(s: EqSettings, fs: Int): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        if (s.graphicOn) {
            for (i in GRAPHIC_FREQS.indices) {
                val g = s.graphic.getOrElse(i) { 0f }
                // v2.2.0: a 0 dB band stays in (it passes sound unchanged) so the filter count, and every
                // other band's filter memory, survive a slider dragged through 0 (no click).
                coefficients(FilterType.PK, GRAPHIC_FREQS[i], g, GRAPHIC_Q, fs)?.let { out += it }
            }
        }
        if (s.paramOn) {
            for (b in s.bands) {
                if (!b.enabled) continue
                coefficients(b.type, b.freq, b.gain, b.q, fs)?.let { out += it }
            }
        }
        return out
    }

    fun preampDb(s: EqSettings): Float = if (s.paramOn) s.preamp else 0f

    fun responseDb(filters: List<DoubleArray>, preamp: Float, freq: Double, fs: Int): Double {
        var sum = preamp.toDouble()
        for (c in filters) sum += magnitudeDb(c, freq, fs)
        return sum
    }

    /**
     * The highest point of the combined curve (filters plus the user's pre-amp) in dB, from 10 Hz to just
     * below Nyquist: a dense log sweep, every band's own centre, and a fine search around the sweep's peak.
     */
    fun peakDb(s: EqSettings, fs: Int): Double {
        if (fs <= 0) return 0.0
        val list = filters(s, fs)
        val pre = preampDb(s)
        val top = fs * 0.4995
        val bottom = 10.0
        val steps = 720
        var best = Double.NEGATIVE_INFINITY
        var bestF = bottom
        for (i in 0..steps) {
            val f = bottom * (top / bottom).pow(i / steps.toDouble())
            val r = responseDb(list, pre, f, fs)
            if (r > best) {
                best = r
                bestF = f
            }
        }
        val ratio = (top / bottom).pow(1.0 / steps)
        val lo = bestF / ratio
        val hi = (bestF * ratio).coerceAtMost(top)
        for (i in 0..48) {
            val f = lo + (hi - lo) * i / 48.0
            best = maxOf(best, responseDb(list, pre, f, fs))
        }
        val centres = ArrayList<Double>()
        if (s.graphicOn) GRAPHIC_FREQS.forEach { centres += it.toDouble() }
        if (s.paramOn) s.bands.forEach { if (it.enabled) centres += it.freq.toDouble() }
        for (f in centres) if (f > 1.0 && f < top) best = maxOf(best, responseDb(list, pre, f, fs))
        return best
    }

    /** Automatic pre-gain: minus the largest positive boost of the combined curve, so the EQ cannot clip. */
    fun autoPreGainDb(s: EqSettings, fs: Int): Double = -maxOf(0.0, peakDb(s, fs))
}

object EqPresets {
    val graphic: List<Pair<String, List<Float>>> = listOf(
        "Flat" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Warm" to listOf(2.5f, 2.5f, 2f, 1f, 0f, -0.5f, -1f, -1.5f, -2f, -2.5f),
        "Vocal" to listOf(-2f, -1.5f, -1f, 0.5f, 2f, 3f, 2.5f, 1f, 0f, -1f),
        "Bass" to listOf(5f, 4.5f, 3.5f, 2f, 0.5f, 0f, 0f, 0f, 0f, 0f),
        "Clarity" to listOf(-1f, -1f, -0.5f, 0f, 0f, 0.5f, 1.5f, 2.5f, 3f, 2.5f),
        "Late Night" to listOf(-3f, -2f, -1f, 0f, 1f, 1.5f, 1f, 0f, -1.5f, -3f),
    )
}

/** Parses AutoEQ "ParametricEQ.txt" files. */
object AutoEq {
    private val preampRe = Regex("""Preamp:\s*(-?[0-9.]+)\s*dB""", RegexOption.IGNORE_CASE)
    private val filterRe = Regex(
        """Filter\s*\d*\s*:\s*(ON|OFF)\s+([A-Z]+)\s+Fc\s+([0-9.]+)\s*Hz(?:\s+Gain\s+(-?[0-9.]+)\s*dB)?(?:\s+Q\s+([0-9.]+))?""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(text: String, fileName: String?): EqSettings? {
        var preamp = 0f
        val bands = ArrayList<EqBand>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            preampRe.find(line)?.let { m -> m.groupValues[1].toFloatOrNull()?.let { preamp = it } }
            val f = filterRe.find(line) ?: continue
            val on = f.groupValues[1].equals("ON", ignoreCase = true)
            val typeCode = f.groupValues[2].uppercase()
            val type = when (typeCode) {
                "PK", "PEQ" -> FilterType.PK
                "LSC", "LS", "LSQ" -> FilterType.LSC
                "HSC", "HS", "HSQ" -> FilterType.HSC
                "LP", "LPQ" -> FilterType.LP
                "HP", "HPQ" -> FilterType.HP
                else -> continue
            }
            val fc = f.groupValues[3].toFloatOrNull() ?: continue
            val gain = f.groupValues[4].toFloatOrNull() ?: 0f
            val q = f.groupValues[5].toFloatOrNull() ?: 0.71f
            if (bands.size < 10) bands += EqBand(type, fc, gain.coerceIn(-24f, 24f), q, on)
        }
        if (bands.isEmpty()) return null
        val name = fileName
            ?.substringBeforeLast('.')
            ?.replace("ParametricEQ", "", ignoreCase = true)
            ?.trim(' ', '-', '_')
            ?.takeIf { it.isNotBlank() }
            ?: "AutoEQ profile"
        return EqSettings(paramOn = true, bands = bands, preamp = preamp.coerceIn(-24f, 12f), profileName = name)
    }
}

/** The live EQ snapshot read by the audio thread. Writes publish a new immutable object. */
object EqEngine {
    class Snapshot(val settings: EqSettings, val version: Int)

    @Volatile
    var snapshot: Snapshot = Snapshot(EqSettings(), 0)
        private set

    @Synchronized
    fun update(settings: EqSettings) {
        snapshot = Snapshot(settings, snapshot.version + 1)
    }
}
