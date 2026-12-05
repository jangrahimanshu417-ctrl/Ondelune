package com.ondelune.player.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Uses Android 14's USB bit-perfect mixer support.
 *
 * Default rule: the player hands Android 16-bit PCM, so a stream is only reported as
 * bit-perfect when the source itself is 16-bit (or lossy, decoded to 16-bit) and the DAC
 * accepts a matching bit-perfect format.
 *
 * Experimental float path: when the service runs a float-output player, the controller asks
 * for a bit-perfect 32-bit float mixer at the stream's rate and channel count instead, and only
 * reports success when Android confirms that exact format.
 */
class BitPerfectController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var trackFormat: TrackFormat? = null
    private var appliedDevice: AudioDeviceInfo? = null
    private var modeJob: Job? = null
    private var floatJob: Job? = null
    private var probeJob: Job? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }
    }

    fun start() {
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        modeJob = scope.launch {
            AudioBus.mode.collect { refresh() }
        }
        floatJob = scope.launch {
            AudioBus.floatEngine.collect { refresh() }
        }
    }

    fun stop() {
        modeJob?.cancel()
        floatJob?.cancel()
        probeJob?.cancel()
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        clearPreference()
    }

    fun onTrackChanged(uri: Uri?) {
        probeJob?.cancel()
        if (uri == null) {
            trackFormat = null
            refresh()
            return
        }
        probeJob = scope.launch {
            val format = withContext(Dispatchers.IO) { FormatProbe.probe(context, uri) }
            trackFormat = format
            refresh()
        }
    }

    fun refresh() {
        val mode = AudioBus.mode.value
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val usb = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
        val active = usb ?: pickActive(outputs)
        val deviceName = label(active)
        val dacFormats = usb?.let { describeSupported(it) } ?: emptyList()
        val format = trackFormat

        var bitPerfect = false
        val floatEngine = AudioBus.floatEngine.value
        val headline: String
        val reason: String

        val rate: Int? = format?.sampleRate
        val bits: Int = format?.bitsPerSample ?: 16

        if (usb == null) {
            clearPreference()
            headline = "Standard output"
            reason = if (mode == OutputMode.BIT_PERFECT) {
                "Bit-perfect is waiting for a USB DAC. Playing through $deviceName for now."
            } else {
                "Enhanced mode through $deviceName."
            }
        } else if (mode == OutputMode.ENHANCED) {
            clearPreference()
            headline = "Enhanced"
            reason = "Android's mixer is active, so the signal may be resampled or mixed with other sounds."
        } else if (rate == null) {
            headline = "Bit-perfect ready"
            reason = "Play a track and the DAC will be locked to its exact format."
        } else if (floatEngine) {
            val channels: Int = format?.channels ?: 2
            val match = findFloatMatch(usb, rate, channels)
            if (match == null) {
                clearPreference()
                headline = "Float path: not bit-perfect"
                reason = "The DAC does not offer a bit-perfect 32-bit float mode at ${khz(rate)}, " +
                    "so Android's mixer converts the stream. Turn the experimental float path off " +
                    "for the proven 16-bit route."
            } else {
                val accepted = runCatching {
                    audioManager.setPreferredMixerAttributes(mediaAttributes, usb, match)
                }.getOrDefault(false)
                val now: AudioMixerAttributes? = runCatching {
                    audioManager.getPreferredMixerAttributes(mediaAttributes, usb)
                }.getOrNull()
                bitPerfect = accepted && now != null &&
                    now.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    now.format.encoding == AudioFormat.ENCODING_PCM_FLOAT &&
                    now.format.sampleRate == rate &&
                    now.format.channelCount == channels
                if (accepted) appliedDevice = usb
                headline = if (bitPerfect) "Bit-perfect · float" else "Float path: not confirmed"
                reason = if (bitPerfect) {
                    "Your $bits-bit ${khz(rate)} file is decoded to 32-bit float, which holds 16- and 24-bit " +
                        "samples exactly, and Android hands it to ${usb.productName} without mixing or resampling."
                } else {
                    "Android did not confirm a bit-perfect float stream at ${khz(rate)}, so the mixer may touch the signal."
                }
            }
        } else if (bits > 16) {
            clearPreference()
            headline = "Hi-res: not bit-perfect yet"
            reason = "This $bits-bit file is reduced to 16-bit on the proven route. " +
                "Try the experimental hi-res float path on the rear panel to keep every bit."
        } else {
            val channels: Int = format?.channels ?: 2
            val match = findMatch(usb, rate, channels)
            if (match == null) {
                clearPreference()
                headline = "Not bit-perfect"
                reason = "The DAC does not offer a bit-perfect 16-bit ${khz(rate)} mode."
            } else {
                val accepted = runCatching {
                    audioManager.setPreferredMixerAttributes(mediaAttributes, usb, match)
                }.getOrDefault(false)
                val now: AudioMixerAttributes? = runCatching {
                    audioManager.getPreferredMixerAttributes(mediaAttributes, usb)
                }.getOrNull()
                bitPerfect = accepted && now != null &&
                    now.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    now.format.sampleRate == rate
                if (accepted) appliedDevice = usb
                headline = if (bitPerfect) "Bit-perfect" else "Not bit-perfect"
                reason = if (bitPerfect) {
                    "16-bit ${khz(rate)} is going to ${usb.productName} untouched. " +
                        "Other app sounds are muted while this plays."
                } else {
                    "Android declined the bit-perfect request for this format."
                }
            }
        }

        AudioBus.edit {
            it.copy(
                mode = mode,
                deviceName = deviceName,
                deviceIsUsb = usb != null,
                bitPerfectActive = bitPerfect,
                headline = headline,
                reason = reason,
                track = format,
                dacFormats = dacFormats,
                floatPath = floatEngine,
            )
        }
    }

    private fun findMatch(device: AudioDeviceInfo, rate: Int, channels: Int): AudioMixerAttributes? {
        val supported = runCatching { audioManager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
        return supported.firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                it.format.encoding == AudioFormat.ENCODING_PCM_16BIT &&
                it.format.sampleRate == rate &&
                it.format.channelCount == channels
        }
    }

    private fun findFloatMatch(device: AudioDeviceInfo, rate: Int, channels: Int): AudioMixerAttributes? {
        val supported = runCatching { audioManager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
        return supported.firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                it.format.encoding == AudioFormat.ENCODING_PCM_FLOAT &&
                it.format.sampleRate == rate &&
                it.format.channelCount == channels
        }
    }

    private fun describeSupported(device: AudioDeviceInfo): List<String> {
        val supported = runCatching { audioManager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
        return supported
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
            .sortedWith(compareBy({ bitsOf(it.format.encoding) }, { it.format.sampleRate }))
            .map { "${bitsLabel(it.format.encoding)} · ${khz(it.format.sampleRate)} · ${it.format.channelCount} ch" }
            .distinct()
    }

    private fun clearPreference() {
        val device = appliedDevice ?: return
        runCatching { audioManager.clearPreferredMixerAttributes(mediaAttributes, device) }
        appliedDevice = null
    }

    private fun pickActive(outputs: Array<AudioDeviceInfo>): AudioDeviceInfo? {
        val priority = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        for (type in priority) {
            outputs.firstOrNull { it.type == type }?.let { return it }
        }
        return outputs.firstOrNull()
    }

    private fun label(device: AudioDeviceInfo?): String = when (device?.type) {
        null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "the phone speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired earphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> "${device?.productName} (Bluetooth)"
        else -> device?.productName?.toString() ?: "the phone speaker"
    }

    private fun bitsOf(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 8
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT -> 32
        AudioFormat.ENCODING_PCM_FLOAT -> 33
        else -> 99
    }

    private fun bitsLabel(encoding: Int): String = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> "8-bit"
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
        else -> "format $encoding"
    }
}
