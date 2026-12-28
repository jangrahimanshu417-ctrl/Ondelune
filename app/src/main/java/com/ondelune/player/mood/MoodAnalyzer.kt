package com.ondelune.player.mood

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import com.ondelune.player.store.MoodFeatures
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Small radix-2 FFT, in place, on separate real and imaginary arrays. */
class Fft(val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2.0 * PI * it / n).toFloat() }
    private val rev = IntArray(n)

    init {
        require(n > 1 && (n and (n - 1)) == 0) { "FFT size must be a power of two" }
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosT[k]
                    val wi = -sinT[k]
                    val l = j + half
                    val tr = wr * re[l] - wi * im[l]
                    val ti = wr * im[l] + wi * re[l]
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/** Decodes about 40 seconds of a track and measures loudness, dynamics, brightness, tempo and percussiveness. */
object MoodAnalyzer {
    private const val TARGET_RATE = 11025
    private const val SECONDS = 40

    // 2.15.0: [shouldStop] is polled in the decode loop so an unplug / job limit ends the track within milliseconds;
    // a stopped decode returns null (the caller checks it again and does not record a failure).
    fun analyze(context: Context, uri: Uri, durationMs: Long, shouldStop: () -> Boolean = { false }): MoodFeatures? {
        val pcm = decode(context, uri, durationMs, shouldStop) ?: return null
        if (shouldStop()) return null
        val (x, fs) = pcm
        if (x.size < fs * 5) return null
        // 2.16.0: a NaN/infinite reading (e.g. a float decoder emitting NaN) would make moods.json unwritable
        // (JSONObject rejects NaN), so every later mood would go unsaved; it counts as a failed read instead.
        return features(x, fs).takeIf { finite(it) }
    }

    private fun finite(f: MoodFeatures): Boolean =
        listOf(f.rmsDb, f.crestDb, f.dynamics, f.centroidHz, f.tempo, f.tempoConfidence, f.percussive).all { it.isFinite() }

    private fun decode(context: Context, uri: Uri, durationMs: Long, shouldStop: () -> Boolean): Pair<FloatArray, Int>? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var format: MediaFormat? = null
            var trackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    format = f
                    trackIndex = i
                    break
                }
            }
            if (format == null || trackIndex < 0) return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(trackIndex)
            val durUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else durationMs * 1000L
            val startUs = (durUs * 0.3).toLong()
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()

            var factor = max(1, (sampleRate / TARGET_RATE.toDouble()).roundToInt())
            val out = FloatArray(SECONDS * TARGET_RATE * 2)
            var count = 0
            var acc = 0f
            var accN = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            val deadline = SystemClock.elapsedRealtime() + 60_000
            var target = SECONDS * (sampleRate / factor)

            while (count < target && SystemClock.elapsedRealtime() < deadline) {
                if (shouldStop()) return null // 2.15.0: stopped, not failed
                if (!inputDone) {
                    val idx = c.dequeueInputBuffer(5_000)
                    if (idx >= 0) {
                        val buf = c.getInputBuffer(idx)
                        val n = if (buf != null) extractor.readSampleData(buf, 0) else -1
                        if (n < 0) {
                            c.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = c.dequeueOutputBuffer(info, 5_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = c.outputFormat
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) of.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    factor = max(1, (sampleRate / TARGET_RATE.toDouble()).roundToInt())
                    target = SECONDS * (sampleRate / factor)
                } else if (outIdx >= 0) {
                    val ob: ByteBuffer? = c.getOutputBuffer(outIdx)
                    if (ob != null && info.size > 0) {
                        ob.order(ByteOrder.nativeOrder())
                        val ch = channels.coerceAtLeast(1)
                        val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
                        val bytesPer = if (isFloat) 4 else 2
                        val frameBytes = bytesPer * ch
                        var p = info.offset
                        val end = info.offset + info.size
                        while (p + frameBytes <= end && count < out.size) {
                            var sum = 0f
                            for (k in 0 until ch) {
                                sum += if (isFloat) ob.getFloat(p + 4 * k) else ob.getShort(p + 2 * k) / 32768f
                            }
                            acc += sum / ch
                            accN++
                            if (accN >= factor) {
                                out[count++] = acc / accN
                                acc = 0f
                                accN = 0
                            }
                            p += frameBytes
                        }
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    c.releaseOutputBuffer(outIdx, false)
                    if (eos) break
                }
            }
            val fs = sampleRate / factor
            return out.copyOf(count) to fs
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun features(x: FloatArray, fs: Int): MoodFeatures {
        var sumSq = 0.0
        var peak = 0f
        for (v in x) {
            sumSq += (v * v).toDouble()
            val a = abs(v)
            if (a > peak) peak = a
        }
        val rms = sqrt(sumSq / x.size).toFloat().coerceAtLeast(1e-6f)
        val rmsDb = 20f * log10(rms)
        val crestDb = 20f * log10((peak.coerceAtLeast(1e-6f)) / rms)

        // Dynamics: spread of half-second loudness.
        val block = fs / 2
        val blockDb = ArrayList<Float>()
        var i = 0
        while (i + block <= x.size) {
            var s = 0.0
            for (j in i until i + block) s += (x[j] * x[j]).toDouble()
            val r = sqrt(s / block).toFloat().coerceAtLeast(1e-6f)
            blockDb += 20f * log10(r)
            i += block
        }
        val meanDb = if (blockDb.isEmpty()) rmsDb else blockDb.average().toFloat()
        val dynamics = if (blockDb.size < 2) 0f else sqrt(blockDb.map { (it - meanDb) * (it - meanDb) }.average()).toFloat()

        // Spectral brightness with a 2048-point FFT.
        val n = 2048
        val fft = Fft(n)
        val window = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / (n - 1))).toFloat() }
        val re = FloatArray(n)
        val im = FloatArray(n)
        var centroidSum = 0.0
        var weightSum = 0.0
        var start = 0
        while (start + n <= x.size) {
            for (k in 0 until n) {
                re[k] = x[start + k] * window[k]
                im[k] = 0f
            }
            fft.transform(re, im)
            var num = 0.0
            var den = 0.0
            for (k in 1 until n / 2) {
                val mag = sqrt((re[k] * re[k] + im[k] * im[k]).toDouble())
                num += mag * k * fs / n
                den += mag
            }
            if (den > 1e-9) {
                centroidSum += (num / den) * den
                weightSum += den
            }
            start += n * 2
        }
        val centroid = if (weightSum > 0) (centroidSum / weightSum).toFloat() else 1500f

        // Onset envelope from short-time energy (hop 256).
        val hop = 256
        val win = 512
        val frames = (x.size - win) / hop
        val onset = FloatArray(max(0, frames))
        var prevE = 0f
        for (f in 0 until frames) {
            var s = 0f
            val off = f * hop
            for (j in off until off + win) s += x[j] * x[j]
            val e = ln(1f + 1000f * s / win)
            onset[f] = max(0f, e - prevE)
            prevE = e
        }
        val frameRate = fs.toFloat() / hop
        var tempo = 0f
        var confidence = 0f
        var percussive = 0f
        if (onset.size > 64) {
            val mean = onset.average().toFloat()
            var varSum = 0.0
            for (v in onset) varSum += ((v - mean) * (v - mean)).toDouble()
            val std = sqrt(varSum / onset.size).toFloat()
            val strong = onset.count { it > mean + 2 * std }
            val density = strong.toFloat() / onset.size
            percussive = ((density - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.7f +
                ((crestDb - 10f) / 12f).coerceIn(0f, 1f) * 0.3f

            val centered = FloatArray(onset.size) { onset[it] - mean }
            var ac0 = 0.0
            for (v in centered) ac0 += (v * v).toDouble()
            val minLag = max(2, (60f * frameRate / 180f).roundToInt())
            val maxLag = (60f * frameRate / 60f).roundToInt().coerceAtMost(centered.size / 2)
            var bestLag = -1
            var bestScore = Double.NEGATIVE_INFINITY
            val ac = DoubleArray(maxLag + 2)
            for (lag in minLag..maxLag + 1) {
                if (lag >= centered.size) break
                var s = 0.0
                for (k in 0 until centered.size - lag) s += (centered[k] * centered[k + lag]).toDouble()
                ac[lag] = s
            }
            for (lag in minLag..maxLag) {
                val bpm = 60f * frameRate / lag
                val w = exp(-0.5 * (log2(bpm / 120.0) / 0.9) * (log2(bpm / 120.0) / 0.9))
                val score = ac[lag] * w
                if (score > bestScore) {
                    bestScore = score
                    bestLag = lag
                }
            }
            if (bestLag > 0 && ac0 > 0) {
                var lagF = bestLag.toDouble()
                if (bestLag > minLag && bestLag < maxLag) {
                    val a = ac[bestLag - 1]
                    val b = ac[bestLag]
                    val c = ac[bestLag + 1]
                    val d = a - 2 * b + c
                    if (abs(d) > 1e-12) lagF = bestLag + 0.5 * (a - c) / d
                }
                tempo = (60.0 * frameRate / lagF).toFloat().coerceIn(60f, 180f)
                confidence = (ac[bestLag] / ac0).toFloat().coerceIn(0f, 1f)
            }
        }
        return MoodFeatures(
            rmsDb = rmsDb,
            crestDb = crestDb,
            dynamics = dynamics,
            centroidHz = centroid,
            tempo = tempo,
            tempoConfidence = confidence,
            percussive = percussive,
        )
    }
}
