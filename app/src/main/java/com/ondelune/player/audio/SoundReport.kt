package com.ondelune.player.audio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ondelune.player.Prefs
import java.util.Locale

/** A plain-text report of the whole signal path, for the clipboard or sharing. */
object SoundReport {

    fun build(context: Context): String {
        val sb = StringBuilder()
        fun line(s: String = "") = sb.append(s).append('\n')
        val version = runCatching {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            "${pi.versionName} (${pi.longVersionCode})"
        }.getOrDefault("?")
        val u = DirectEngine.ui.value
        val st = AudioBus.status.value
        val c = DirectEngine.counters()

        line("Ondelune Sound report")
        line("App: Ondelune $version")
        line("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        line("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("Packing self-check: ${DirectEngine.selfCheckError ?: "passed"}")
        line("Native engine: ${if (UsbNative.loaded) "loaded" else "NOT loaded"}")
        line()
        line("Path in use: ${if (st.path == OutputPath.DIRECT) "Ondelune Direct" else "Android"}")
        line("Signal: ${st.signalLine}")
        line("Decoder: ${AudioBus.decoder.value ?: "not started yet"}")
        line()
        line("Android path:")
        val engine = if (AudioBus.engineInUse.value == AndroidEngine.CLASSIC) "Classic 16-bit (compatibility)" else "Studio (float, Ondelune HQ resampler)"
        line("  engine: $engine" + if (AudioBus.engine.value == AndroidEngine.CLASSIC) " (chosen in the output panel)" else "")
        val fallback = AudioBus.studioFallback.value
        if (fallback != null) line("  automatic fallback to Classic: $fallback")
        val si = StudioControl.info.value
        if (si == null) {
            line("  no Android-path track configured yet")
        } else {
            line("  input: ${si.inEncoding}, ${khz(si.inRate)}, ${si.channels} ch")
            if (si.engine == "Studio") {
                line("  output: 32-bit float, ${khz(si.outRate)} (${si.rateSource})")
                line("  resampling: " + if (si.resampling) "on, Ondelune HQ ${si.ratio}, ${si.tapsPerPhase} taps per phase" else "off (rates match)")
            } else {
                line("  output: 16-bit, ${khz(si.outRate)} (Android's mixer converts the rate if needed)")
            }
            val lvDb = AudioBus.levelDb.value // 2.15.0 RG: levelling also changes the samples, so "untouched" only when it is not applied
            line("  EQ: " + if (si.eqOn) "on, pre-gain ${String.format(Locale.US, "%.1f", si.preGainDb)} dB (automatic headroom included)" else if (lvDb != null) "off" else "off (samples untouched)")
            // 2.15.0 RG: volume levelling (ReplayGain).
            val lvMode = runCatching { Prefs.levelling }.getOrDefault("off")
            line(
                "  volume levelling: " + when {
                    lvMode == "off" -> "off"
                    lvDb != null -> "$lvMode, ${String.format(Locale.US, "%+.1f", lvDb)} dB on this track"
                    else -> "$lvMode, no ReplayGain tag on this track (untouched)"
                },
            )
            line("  route: ${si.routeName} (${si.routeKind.name.lowercase()})")
            line("  Android mixer rate (reported): ${si.mixerRate?.let { khz(it) } ?: "unknown"}")
            line("  fade lead: ${StudioControl.leadMs} ms")
        }
        line("  route now: ${st.deviceName}")
        line(
            "  Samsung sound: " + if (AudioBus.samsungEffects.value) {
                "chosen (Samsung's Dolby Atmos or Adapt Sound may act on this path; an app cannot read whether they are on)"
            } else {
                "not chosen"
            },
        )
        line()
        line("DAC: ${u.deviceName ?: "none open"}")
        if (u.deviceName != null) {
            line("VID:PID: ${u.vidPid}")
            line("USB speed: ${u.speed}")
            line("UAC version: ${u.uac}")
            line("Alt settings:")
            u.altLines.forEach { line("  $it") }
            line("Supported rates: ${u.supportedRates.joinToString(", ") { khz(it) }}")
            val ranges = DirectEngine.rateRanges()
            if (ranges.isNotBlank()) line("Rate ranges: $ranges")
            line("Volume: " + if (u.hasVolume) "range ${u.volumeRange}; now ${u.volumeDb?.let { String.format(Locale.US, "%.1f dB", it) } ?: "?"} (${(u.volume * 100).toInt()}%)" else "no feature-unit volume (use the DAC's own buttons)")
            val f = u.format
            if (f != null) {
                line("Chosen alt: ${f.alt.describe()}")
                line("Source bits used for packing: ${f.srcBits}")
            } else {
                line("Chosen alt: none yet")
            }
            line("Verified rate: ${u.verifiedRate?.let { khz(it) } ?: "none"}" + if (u.verifiedRate != null && !u.rateVerified) " (DAC has no read-back; set only)" else "")
            line("Streaming: ${u.streaming}")
        }
        line()
        val t = st.track
        if (t != null) {
            line("Current file: ${t.codecName}, ${t.bitsPerSample?.let { "$it-bit" } ?: "bit depth unknown"}, ${t.sampleRate?.let { khz(it) } ?: "rate unknown"}, ${t.channels ?: "?"} ch")
        } else {
            line("Current file: none")
        }
        line()
        line("Counters (this stream):")
        line("  underruns: ${c[0]}")
        line("  URB errors: ${c[1]}")
        line("  packet errors: ${c[2]}")
        line("  feedback min/max/last: ${fb(c[3])} / ${fb(c[4])} / ${fb(c[5])} frames per (micro)frame (nominal ${fb(c[11])})")
        line("  feedback accepted/rejected: ${c[6]} / ${c[7]}, shift ${c[12]}")
        line("  frames sent: ${c[10]}")
        line("  last stream error: ${if (c[8] == 0L) "none" else DirectEngine.errnoName(c[8].toInt())}")
        line()
        line("Last errors:")
        val errs = synchronized(DirectEngine.lastErrors) { DirectEngine.lastErrors.toList() }
        if (errs.isEmpty()) line("  none") else errs.forEach { line("  $it") }
        line()
        line("Android getSupportedMixerAttributes (read-only, never set):")
        AndroidOutput.mixerReport().forEach { line("  $it") }
        return sb.toString()
    }

    private fun fb(q16: Long): String = if (q16 <= 0L) "-" else String.format(Locale.US, "%.4f", q16 / 65536.0)

    /** Copies the report and opens the share sheet. */
    fun copyAndShare(context: Context) {
        val text = build(context)
        val cm = context.getSystemService(ClipboardManager::class.java)
        runCatching { cm?.setPrimaryClip(ClipData.newPlainText("Ondelune Sound report", text)) }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Ondelune Sound report")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "Share the Sound report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(chooser) }
    }
}
