package com.ondelune.player.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.ondelune.player.audio.AudioBus
import kotlin.math.sin
import kotlin.random.Random

/*
 * v0.9.5 T9: the First Pressing ceremony's needle drop (the ceremony overlay itself was retired in v2.3.0; the
 * sound is still played by the opening, Opening.kt).
 */

/** A short synthesized needle drop and crackle at about -30 dBFS, only on the plain Android path. */
object CeremonySound {
    fun needleDrop(context: Context) {
        try {
            if (AudioBus.status.value.directActive) return
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.isMusicActive) return
            val usb = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
            }
            if (usb) return
        } catch (e: Exception) {
            return
        }
        Thread {
            var track: AudioTrack? = null
            try {
                val rate = 44100
                val n = rate * 18 / 10
                val pcm = ShortArray(n)
                val peak = 0.0316f * 32767f // -30 dBFS
                val rnd = Random(95)
                var lp = 0f
                for (i in 0 until n) {
                    val s = i.toFloat() / rate
                    // The thump of the stylus meeting the groove.
                    var v = if (s < 0.12f) sin(2.0 * Math.PI * 55.0 * s).toFloat() * (1f - s / 0.12f) * 0.9f else 0f
                    // Soft hiss under it, and sparse pops.
                    val noise = rnd.nextFloat() * 2f - 1f
                    lp += (noise - lp) * 0.25f
                    v += lp * 0.08f
                    if (rnd.nextFloat() < 0.0009f) v += (rnd.nextFloat() * 2f - 1f) * 0.9f
                    val fadeOut = if (s > 1.4f) ((1.8f - s) / 0.4f).coerceIn(0f, 1f) else 1f
                    pcm[i] = (v.coerceIn(-1f, 1f) * peak * fadeOut).toInt().toShort()
                }
                val t = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(n * 2)
                    .build()
                track = t
                t.write(pcm, 0, n)
                t.play()
                Thread.sleep(2000)
            } catch (e: Exception) {
            } finally {
                try {
                    track?.stop()
                } catch (e: Exception) {
                }
                try {
                    track?.release()
                } catch (e: Exception) {
                }
            }
        }.start()
    }
}
