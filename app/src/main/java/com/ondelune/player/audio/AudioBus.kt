package com.ondelune.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

enum class OutputMode { BIT_PERFECT, ENHANCED }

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
    val mode: OutputMode = OutputMode.ENHANCED,
    val deviceName: String = "Phone speaker",
    val deviceIsUsb: Boolean = false,
    val bitPerfectActive: Boolean = false,
    val floatPath: Boolean = false,
    val headline: String = "Standard output",
    val reason: String = "Nothing is playing yet.",
    val track: TrackFormat? = null,
    val dacFormats: List<String> = emptyList(),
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

    private val _mode = MutableStateFlow(OutputMode.ENHANCED)
    val mode: StateFlow<OutputMode> = _mode.asStateFlow()

    /** User preference for the experimental float path. */
    val hiResFloat = MutableStateFlow(false)

    /** True when the running player was built with float output. Set by the service. */
    val floatEngine = MutableStateFlow(false)

    /** Seconds of fade between tracks (Enhanced only). */
    val fadeSec = MutableStateFlow(0)

    /** Requested sleep timer; the service watches it. */
    val sleep = MutableStateFlow<SleepTimer?>(null)

    /** Incremented by the service every time a sleep timer ends playback. */
    val sleepFired = MutableStateFlow(0)

    fun setMode(mode: OutputMode) {
        _mode.value = mode
    }

    fun edit(transform: (OutputStatus) -> OutputStatus) {
        _status.value = transform(_status.value)
    }

    /** Latest RMS levels (0..1) written by the audio thread, read by the lamp and meters. */
    @Volatile
    var levelLeft: Float = 0f

    @Volatile
    var levelRight: Float = 0f

    fun level(): Float = max(levelLeft, levelRight)
}
