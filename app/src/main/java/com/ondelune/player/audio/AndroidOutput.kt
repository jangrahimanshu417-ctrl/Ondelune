package com.ondelune.player.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The Android path and the output status line.
 *
 * Hearing safety: Ondelune never asks Android for a preferred mixer format any more. Any preference a
 * previous version left behind is cleared at service start and whenever a USB device appears, and the
 * media volume is capped to 30% whenever a USB DAC connects. getSupportedMixerAttributes is only read,
 * for the Sound report.
 */
@SuppressLint("StaticFieldLeak")
object AndroidOutput {
    private lateinit var app: Context
    private var am: AudioManager? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val attributeSets: List<AudioAttributes> = listOf(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
    )

    private fun isUsb(d: AudioDeviceInfo): Boolean =
        d.type == AudioDeviceInfo.TYPE_USB_HEADSET || d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val usb = addedDevices?.any { it.isSink && isUsb(it) } == true
            if (usb) {
                clearAllMixerPreferences()
                capMediaVolume()
                // Routing may switch a moment after the device appears; cap again once it has.
                main.postDelayed({ capMediaVolume() }, 500)
                main.postDelayed({ capMediaVolume() }, 1500)
            }
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }
    }

    fun init(context: Context) {
        app = context.applicationContext
        am = app.getSystemService(AudioManager::class.java)
        runCatching { am?.registerAudioDeviceCallback(callback, main) }
        scope.launch {
            combine(AudioBus.path, DirectEngine.ui, AudioBus.track) { _, _, _ -> Unit }.collect { refresh() }
        }
    }

    /** Clears any preferred mixer attributes on every USB output (a stale v0.3 preference must not linger). */
    fun clearAllMixerPreferences() {
        val m = am ?: return
        val outs = runCatching { m.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return
        for (d in outs) {
            if (!isUsb(d)) continue
            for (a in attributeSets) runCatching { m.clearPreferredMixerAttributes(a, d) }
        }
    }

    /** Android path: STREAM_MUSIC is capped to 30% of its range if it is higher. */
    fun capMediaVolume() {
        val m = am ?: return
        if (AudioBus.path.value == OutputPath.DIRECT && DirectEngine.isOpen) return
        runCatching {
            val max = m.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val cap = (max * 0.30f).toInt().coerceAtLeast(1)
            if (m.getStreamVolume(AudioManager.STREAM_MUSIC) > cap) m.setStreamVolume(AudioManager.STREAM_MUSIC, cap, 0)
        }
    }

    private fun usbOutput(): AudioDeviceInfo? =
        runCatching { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()?.firstOrNull { isUsb(it) }

    private fun activeOutput(): AudioDeviceInfo? {
        val outs = runCatching { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        outs.firstOrNull { isUsb(it) }?.let { return it }
        val priority = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        for (type in priority) outs.firstOrNull { it.type == type }?.let { return it }
        return outs.firstOrNull()
    }

    private fun label(device: AudioDeviceInfo?): String = when (device?.type) {
        null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "the phone speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired earphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> "${device?.productName} (Bluetooth)"
        else -> device?.productName?.toString() ?: "a USB device"
    }

    /** The Android mixer's offered formats for the USB output, read-only, for the Sound report. */
    fun mixerReport(): List<String> {
        val m = am ?: return emptyList()
        val usb = usbOutput() ?: return listOf("No USB output visible to Android (Direct owns the DAC, or none is connected).")
        val list = runCatching { m.getSupportedMixerAttributes(usb) }.getOrDefault(emptyList())
        if (list.isEmpty()) return listOf("${usb.productName}: none reported")
        return list.map {
            val behaviour = if (it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) "bit-perfect" else "default"
            "${encodingName(it.format.encoding)} · ${khz(it.format.sampleRate)} · ${it.format.channelCount} ch · $behaviour"
        }.distinct()
    }

    private fun encodingName(e: Int): String = when (e) {
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
        AudioFormat.ENCODING_PCM_8BIT -> "8-bit"
        else -> "encoding $e"
    }

    /** Rebuilds [AudioBus.status] from the path, the DAC and the file. */
    fun refresh() {
        val track = AudioBus.track.value
        val d = DirectEngine.ui.value
        val path = AudioBus.path.value
        if (path == OutputPath.DIRECT && d.open) {
            val f = d.format
            val active = d.streaming && f != null && d.verifiedRate != null &&
                (track?.sampleRate == null || track.sampleRate == d.verifiedRate) && f.alt.bits >= f.srcBits
            AudioBus.edit {
                it.copy(
                    path = OutputPath.DIRECT,
                    deviceName = d.deviceName ?: "USB DAC",
                    deviceIsUsb = true,
                    directActive = active,
                    headline = "Ondelune Direct",
                    reason = d.error ?: d.note ?: if (active) "Our own USB driver: the DAC receives the file's samples untouched." else "Ready. Play a track and the DAC locks to its exact rate.",
                    signalLine = DirectEngine.signalLine(track),
                    track = track,
                    dacFormats = d.altLines,
                )
            }
            return
        }
        val out = activeOutput()
        val usb = out != null && isUsb(out)
        val name = label(out)
        val left = track?.pathLabel()
        AudioBus.edit {
            it.copy(
                path = OutputPath.ANDROID,
                deviceName = name,
                deviceIsUsb = usb,
                directActive = false,
                headline = "Android path",
                reason = d.note ?: if (usb) "Android's mixer drives ${name}. Choose Direct for the purest sound." else "Playing through ${name}.",
                signalLine = (if (left != null) "$left  →  " else "") + "Android mixer · may resample",
                track = track,
                dacFormats = emptyList(),
            )
        }
    }
}
