package com.ondelune.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the music goes: our own USB driver (Direct) or Android's audio mixer. */
enum class OutputPath { ANDROID, DIRECT }

/**
 * How the Android path is built: Studio (float, Ondelune's HQ resampler to Android's mixer rate) or
 * Classic 16-bit (v0.4.1's integer chain, for compatibility).
 */
enum class AndroidEngine { STUDIO, CLASSIC }

/** The kind of output Android is routing media to. */
enum class RouteKind { SPEAKER, WIRED, BLUETOOTH, USB, OTHER }

/** What we know about the file that is playing. */
data class TrackFormat(
    val mime: String?,
    val sampleRate: Int?,
    val bitsPerSample: Int?,
    val channels: Int?,
    val bitrate: Int?,
) {
    val codecName: String
        get() {
            val m = mime?.lowercase() ?: return "Unknown"
            return when {
                "flac" in m -> "FLAC"
                "alac" in m -> "ALAC"
                "dsd" in m || "dsf" in m || "dff" in m -> "DSD"
                "wav" in m || "raw" in m -> "WAV"
                "aiff" in m -> "AIFF"
                "opus" in m -> "Opus"
                "vorbis" in m || "ogg" in m -> "OGG Vorbis"
                "mpeg" in m || "mp3" in m -> "MP3"
                "mp4a" in m || "aac" in m -> "AAC"
                else -> m.substringAfter('/').uppercase()
            }
        }

    val isLossless: Boolean
        get() = codecName in setOf("FLAC", "ALAC", "WAV", "AIFF", "DSD")

    fun shortLabel(): String {
        val parts = mutableListOf<String>()
        sampleRate?.let { parts += khz(it) }
        if (isLossless) bitsPerSample?.let { parts += "$it-bit" } else parts += codecName
        return parts.joinToString(" · ")
    }

    /** For the signal-path line: "FLAC 24-bit · 96 kHz", or "Opus · 48 kHz" for lossy files. */
    fun pathLabel(): String {
        val rest = listOfNotNull(bitsPerSample?.takeIf { isLossless }?.let { "$it-bit" }, sampleRate?.let { khz(it) })
        return if (rest.isEmpty()) codecName else codecName + (if (isLossless && bitsPerSample != null) " " else " · ") + rest.joinToString(" · ")
    }

    /** Compact readout such as "24/96" or "16/44.1". */
    fun readout(): String {
        val rate = sampleRate ?: return codecName
        val k = if (rate % 1000 == 0) "${rate / 1000}" else String.format(java.util.Locale.US, "%.1f", rate / 1000.0)
        val bits = bitsPerSample ?: if (isLossless) null else 16
        return if (bits != null) "$bits/$k" else k
    }
}

fun khz(rate: Int): String {
    val k = rate / 1000.0
    return if (rate % 1000 == 0) "${rate / 1000} kHz" else String.format(java.util.Locale.US, "%.1f kHz", k)
}

data class OutputStatus(
    val path: OutputPath = OutputPath.ANDROID,
    val deviceName: String = "Phone speaker",
    val deviceIsUsb: Boolean = false,
    /** True only while Direct streams and the DAC confirmed the file's own rate and a lossless slot. */
    val directActive: Boolean = false,
    val headline: String = "Android path",
    val reason: String = "Nothing is playing yet.",
    /** One truthful line, e.g. "FLAC 24-bit · 96 kHz  →  Dawn Pro 2 · 24-bit · 96 kHz · untouched". */
    val signalLine: String = "Android mixer · may resample",
    val track: TrackFormat? = null,
    val dacFormats: List<String> = emptyList(),
    /** Android path only: the route Android plays to. */
    val routeKind: RouteKind = RouteKind.SPEAKER,
)

/** A running sleep timer. [endElapsed] is in SystemClock.elapsedRealtime() time; 0 for "end of album". */
data class SleepTimer(
    val endElapsed: Long,
    val totalMs: Long,
    val endOfAlbum: Boolean,
)

/**
 * Shared, in-process state between the playback service and the interface.
 * Both run in the same process, so a simple singleton is enough.
 */
object AudioBus {
    private val _status = MutableStateFlow(OutputStatus())
    val status: StateFlow<OutputStatus> = _status.asStateFlow()

    /** The path the playback service builds its player for. Set by [DirectEngine] and the output panel. */
    val path = MutableStateFlow(OutputPath.ANDROID)

    /** The format of the file that is playing, from [FormatProbe]. Set by the service. */
    val track = MutableStateFlow<TrackFormat?>(null)

    /** Set before a forced switch to Android (a detached DAC): the rebuilt player must start paused. */
    @Volatile
    var pauseOnNextRebuild: Boolean = false

    /** The Android-path engine chosen in the output panel (saved in Prefs); Studio by default. */
    val engine = MutableStateFlow(AndroidEngine.STUDIO)

    /**
     * "Android + Samsung sound": the Android path with Samsung's own effects (Dolby Atmos, Adapt Sound) welcome.
     * Nothing in the audio changes; Ondelune cannot read or set those effects, so it never claims they are on.
     */
    val samsungEffects = MutableStateFlow(false)

    /**
     * True while Android Auto is connected (its browser, or the phone in car mode). The car always plays through
     * the Android path (Studio); the lamp-dim mood is off. Set by the playback service.
     */
    val carConnected = MutableStateFlow(false)

    /** Set when Studio failed to start; the service then builds Classic for the rest of the session. */
    val studioFallback = MutableStateFlow<String?>(null)

    /** The engine the Android-path player is actually built with (set by the service). */
    val engineInUse = MutableStateFlow(AndroidEngine.STUDIO)

    /** The name of the audio decoder in use, from Media3's analytics (Android path and Direct). */
    val decoder = MutableStateFlow<String?>(null)

    /** Seconds of fade between tracks (Android path only). */
    val fadeSec = MutableStateFlow(0)

    /**
     * 2.15.0 RG: the volume-levelling gain (linear, from the playing track's ReplayGain tags) the Android-path EQ
     * core glides to; exactly 1 = untouched (levelling off, or no tag). Set by the service; Direct never uses it.
     */
    @Volatile
    var levelGain: Float = 1f

    /** 2.15.0 RG: the levelling applied to the playing track in dB, for the Sound row; null when off or untagged. */
    val levelDb = MutableStateFlow<Float?>(null)

    /** Requested sleep timer; the service watches it. */
    val sleep = MutableStateFlow<SleepTimer?>(null)

    /** Incremented by the service every time a sleep timer ends playback. */
    val sleepFired = MutableStateFlow(0)

    fun edit(transform: (OutputStatus) -> OutputStatus) {
        _status.value = transform(_status.value)
    }
}
