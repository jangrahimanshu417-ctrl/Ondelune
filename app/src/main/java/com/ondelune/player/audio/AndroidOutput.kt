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
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** The output Android routes media to: its kind, a display name and the device (null when unknown). */
class AndroidRoute(val kind: RouteKind, val name: String, val device: AudioDeviceInfo?)

/**
 * The Android path: route and rate detection for the Studio sink, and the output status line.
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
            merge<Any?>(AudioBus.path, DirectEngine.ui, AudioBus.track, StudioControl.info, AudioBus.engineInUse, AudioBus.studioFallback, AudioBus.samsungEffects)
                .collect { refresh() }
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
        // 2.15.0: ask Android where media really goes (API 33+); the priority guess below is only the fallback.
        val routed = runCatching { am?.getAudioDevicesForAttributes(attributeSets[0]) }.getOrNull()
            ?.firstOrNull { it.isSink }
        if (routed != null) return outs.firstOrNull { it.id == routed.id } ?: routed
        outs.firstOrNull { isUsb(it) }?.let { return it }
        val priority = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        for (type in priority) outs.firstOrNull { it.type == type }?.let { return it }
        return outs.firstOrNull()
    }

    private fun kindOf(device: AudioDeviceInfo?): RouteKind = when (device?.type) {
        null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> RouteKind.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE -> RouteKind.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> RouteKind.BLUETOOTH
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> RouteKind.USB
        else -> RouteKind.OTHER
    }

    private fun nameOf(device: AudioDeviceInfo?, kind: RouteKind): String {
        val product = device?.productName?.toString()?.trim().orEmpty()
        return when (kind) {
            RouteKind.SPEAKER -> "Phone speaker"
            RouteKind.WIRED -> "Wired earphones"
            RouteKind.BLUETOOTH -> (product.ifEmpty { "Bluetooth audio" }) + " (Bluetooth)"
            RouteKind.USB -> (product.ifEmpty { "USB audio" }) + " (USB)"
            RouteKind.OTHER -> product.ifEmpty { "Android output" }
        }
    }

    /** The output media plays to now (Android's own media route; else USB, then wired, Bluetooth / LE Audio, then the speaker). */
    fun currentRoute(): AndroidRoute {
        val d = activeOutput()
        val kind = kindOf(d)
        return AndroidRoute(kind, nameOf(d, kind), d)
    }

    /**
     * The Studio sink's output rate: always the Android mixer's rate for the current route, so the mixer
     * never resamples a second time. First AudioTrack.getNativeOutputSampleRate(STREAM_MUSIC), then
     * Android's PROPERTY_OUTPUT_SAMPLE_RATE, then 48 kHz. The device's own rate list
     * (AudioDeviceInfo.getSampleRates) is deliberately not used: a rate the mixer does not run at would be
     * resampled twice. When [inRate] equals the result, nothing is resampled. Returns the rate and where it
     * came from, for the output panel and the Sound report.
     */
    @Suppress("UNUSED_PARAMETER")
    fun studioTargetRate(inRate: Int, route: AndroidRoute): Pair<Int, String> {
        val native = runCatching { android.media.AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) }
            .getOrNull()?.takeIf { it > 0 }
        if (native != null) return native to "Android mixer rate for ${route.name} (AudioTrack native output rate)"
        val prop = runCatching { am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) }.getOrNull()
            ?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        if (prop != null) return prop to "Android's output sample rate property (the mixer reported no native rate)"
        return 48000 to "assumed 48 kHz (Android reported no rate)"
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
        val route = currentRoute()
        val usb = route.kind == RouteKind.USB
        val classic = AudioBus.engineInUse.value == AndroidEngine.CLASSIC
        // 2.15.0: engineInUse changes first when the player is rebuilt; info from the other (old) engine is ignored
        // until the new sink reports, as in SignalPath.
        val info = StudioControl.info.value?.takeIf { (it.engine == "Studio") != classic }
        val left = track?.pathLabel() ?: info?.let { "${it.inEncoding} · ${khz(it.inRate)}" }
        val middle = when {
            info == null -> if (classic) "16-bit (Classic)  →  Android mixer · may resample" else "Ondelune Studio  →  float  →  Android mixer"
            info.engine == "Classic" -> "16-bit (Classic)  →  Android mixer · may resample"
            info.resampling -> "Ondelune HQ resampler  →  ${khz(info.outRate)} float  →  Android mixer"
            else -> "no resampling  →  float  →  Android mixer"
        }
        // Android + Samsung sound: Samsung's effects may act after the mixer; Ondelune cannot tell whether they are on.
        val samsung = if (AudioBus.samsungEffects.value) "Samsung effects (if on)  →  " else ""
        val line = (if (left != null) "$left  →  " else "") + middle + "  →  " + samsung + route.name
        val fallback = AudioBus.studioFallback.value
        AudioBus.edit {
            it.copy(
                path = OutputPath.ANDROID,
                deviceName = route.name,
                deviceIsUsb = usb,
                directActive = false,
                headline = (if (AudioBus.samsungEffects.value) "Android + Samsung sound" else "Android path") + if (classic) " · Classic" else " · Studio",
                reason = d.note ?: fallback?.let { f -> "$f Ondelune switched to Classic 16-bit by itself." }
                    ?: if (usb) "Android's mixer drives ${route.name}. Choose Direct for the purest sound." else "Playing through ${route.name}.",
                signalLine = line,
                track = track,
                dacFormats = emptyList(),
                routeKind = route.kind,
            )
        }
    }
}
