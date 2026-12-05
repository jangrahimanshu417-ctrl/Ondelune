package com.ondelune.player.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Graphic and parametric EQ for 16-bit PCM with float biquads inside.
 * When the EQ is flat, bypassed or the output is bit-perfect, every byte is copied unchanged.
 */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {

    private var sampleRate = 0
    private var channels = 0
    private var appliedVersion = -1
    private var appliedRate = -1
    private var coeffs: Array<DoubleArray> = emptyArray()
    // Per filter, per channel: x1, x2, y1, y2
    private var state: Array<DoubleArray> = emptyArray()
    private var preGain = 1.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        appliedVersion = -1
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val snap = EqEngine.snapshot
        val out = replaceOutputBuffer(remaining)
        if (AudioBus.mode.value == OutputMode.BIT_PERFECT || snap.settings.isFlat()) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (snap.version != appliedVersion || sampleRate != appliedRate) rebuild(snap)

        val ch = channels
        val filterCount = coeffs.size
        val start = inputBuffer.position()
        val end = inputBuffer.limit()
        val frameBytes = 2 * ch
        var i = start
        while (i + frameBytes <= end) {
            for (c in 0 until ch) {
                var y = inputBuffer.getShort(i + 2 * c) / 32768.0 * preGain
                for (f in 0 until filterCount) {
                    val k = coeffs[f]
                    val s = state[f]
                    val o = c * 4
                    val x = y
                    y = k[0] * x + k[1] * s[o] + k[2] * s[o + 1] - k[3] * s[o + 2] - k[4] * s[o + 3]
                    s[o + 1] = s[o]
                    s[o] = x
                    s[o + 3] = s[o + 2]
                    s[o + 2] = y
                }
                if (y.isNaN() || y.isInfinite()) {
                    // A runaway filter must never reach roundToInt(); reset it and emit silence for this sample.
                    for (st in state) st.fill(0.0)
                    y = 0.0
                }
                out.putShort(toPcm16(softClip(y)))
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

    private fun rebuild(snap: EqEngine.Snapshot) {
        val list = EqMath.filters(snap.settings, sampleRate)
        val newCoeffs = list.toTypedArray()
        if (newCoeffs.size != coeffs.size || state.any { it.size != 4 * channels }) {
            state = Array(newCoeffs.size) { DoubleArray(4 * channels) }
        }
        coeffs = newCoeffs
        preGain = 10.0.pow(EqMath.preampDb(snap.settings) / 20.0)
        appliedVersion = snap.version
        appliedRate = sampleRate
    }

    private fun softClip(x: Double): Double {
        val a = abs(x)
        if (a <= 0.9) return x
        val shaped = 0.9 + 0.1 * tanh((a - 0.9) / 0.1)
        return if (x < 0) -shaped else shaped
    }

    private fun toPcm16(x: Double): Short = (x * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()

    override fun onFlush() {
        for (s in state) s.fill(0.0)
    }

    override fun onReset() {
        coeffs = emptyArray()
        state = emptyArray()
        appliedVersion = -1
        appliedRate = -1
    }
}
