package com.ondelune.player.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * A pass-through processor: it copies every byte unchanged and only measures the level
 * for the VU meters, so it never alters the audio, even in bit-perfect mode.
 */
@OptIn(UnstableApi::class)
class LevelMeterProcessor : BaseAudioProcessor() {

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        measure(inputBuffer)
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    private fun measure(buffer: ByteBuffer) {
        val format = inputAudioFormat
        val channels = format.channelCount.coerceAtLeast(1)
        val start = buffer.position()
        val end = buffer.limit()
        var sumL = 0.0
        var sumR = 0.0
        var frames = 0
        if (format.encoding == C.ENCODING_PCM_16BIT) {
            val frameBytes = 2 * channels
            val step = frameBytes * 4
            var i = start
            while (i + frameBytes <= end) {
                val l = buffer.getShort(i).toFloat() / 32768f
                val r = if (channels > 1) buffer.getShort(i + 2).toFloat() / 32768f else l
                sumL += (l * l).toDouble()
                sumR += (r * r).toDouble()
                frames++
                i += step
            }
        } else {
            val frameBytes = 4 * channels
            val step = frameBytes * 4
            var i = start
            while (i + frameBytes <= end) {
                val l = buffer.getFloat(i)
                val r = if (channels > 1) buffer.getFloat(i + 4) else l
                sumL += (l * l).toDouble()
                sumR += (r * r).toDouble()
                frames++
                i += step
            }
        }
        if (frames > 0) {
            AudioBus.levelLeft = sqrt(sumL / frames).toFloat()
            AudioBus.levelRight = sqrt(sumR / frames).toFloat()
        }
    }

    override fun onReset() {
        AudioBus.levelLeft = 0f
        AudioBus.levelRight = 0f
    }
}
