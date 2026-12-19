package com.ondelune.player.ui

import java.util.Locale

/*
 * v0.9.5 T6: the words of "The Gold Pressing", the Ondelune Year: titles, hours and the listener's line, shared by
 * the plate Recap (RecapPlates.kt). The v0.9.5 scenes and the code-drawn print were retired in v2.3.0.
 */

// ---------------------------------------------------------------- Words

/** "1 play", "2 plays"; "1 new record", "3 new records". */
internal fun plural(n: Int, one: String, many: String = one + "s"): String =
    String.format(Locale.getDefault(), "%,d", n) + " " + (if (n == 1) one else many)

/** "142 hours", "1 hour", "45 minutes", "1 minute" (rounded to the nearest whole unit). */
internal fun pressHours(ms: Long): String {
    // v2.2.0 polish: 59.5+ minutes rounds to "1 hour", never "60 minutes".
    if (ms >= 3_570_000L) {
        val h = ((ms + 1_800_000L) / 3_600_000L).toInt().coerceAtLeast(1)
        return plural(h, "hour")
    }
    val m = ((ms + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
    return plural(m, "minute")
}

private val EXT = Regex("\\.(flac|mp3|m4a|aac|alac|wav|wave|aif|aiff|ogg|oga|opus|wma|ape|dsf|dff|wv|mka|mp4)$", RegexOption.IGNORE_CASE)
private val LEAD_NUM_SEP = Regex("^\\s*(\\d{1,2}[-.])?\\d{1,3}\\s*[-–—._]\\s*")
private val LEAD_NUM_SPACE = Regex("^\\s*(\\d{1,2}[-.])?\\d{1,3}\\s+")
private val LEAD_NUM_DASH = Regex("^\\s*\\d{1,3}\\s+[-–—]\\s+")
private val EDGE_NOISE = Regex("^[\\s\\-–—_.·]+|[\\s\\-–—_.·]+$")
private val SPACES = Regex("\\s{2,}")

/**
 * A clean song title: the tag as it is, but when it fell back to a file name ("03 - Clair de Lune.flac") the
 * extension, the leading track number and the " - " / " — " noise go.
 */
internal fun cleanTitle(raw: String): String {
    var t = raw.trim()
    if (t.isEmpty()) return "Untitled"
    val isFile = EXT.containsMatchIn(t)
    if (isFile) {
        t = t.replace(EXT, "").replace('_', ' ')
        t = t.replace(LEAD_NUM_SEP, "")
        t = t.replace(LEAD_NUM_SPACE, "")
    } else {
        t = t.replace(LEAD_NUM_DASH, "")
    }
    t = t.replace(EDGE_NOISE, "").replace(SPACES, " ").trim()
    return if (t.isEmpty()) raw.trim() else t
}

/** "THE ONDELUNE YEAR · 2026", "THE ONDELUNE MONTH · DECEMBER 2026", "THE ONDELUNE YEARS · SINCE 2025". */
internal fun pressTitle(d: RecapData): String {
    val head = when {
        d.period.isMonth -> "THE ONDELUNE MONTH"
        d.period.kind == RecapKind.ALL -> "THE ONDELUNE YEARS"
        else -> "THE ONDELUNE YEAR"
    }
    return head + " · " + d.stamp.uppercase(Locale.getDefault())
}

/** "A 7 p.m. listener · 3 new records". */
internal fun listenerSummary(d: RecapData): String {
    val n = d.discoveryCount
    return listenerLine(d.peakHour) + " · " + if (n > 0) plural(n, "new record") else "old favourites"
}
