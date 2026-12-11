package com.ondelune.player.eggs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ondelune.player.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * v0.9.5 T8 — the hidden easter eggs. Found eggs persist in Prefs as "id=foundAtMillis" and are collected on the
 * secret "Liner notes" page (hold the Settings coin). Every call is guarded: a failure only hides an egg.
 */

class Egg(val id: String, val title: String, val line: String)

/** A short-lived award shown over the room (gold disc, medallion, midnight stamp, maker's mark). */
class EggAward(val kind: String, val text: String, val at: Long = System.currentTimeMillis())

object Eggs {
    const val GOLD = "gold_disc"
    const val RAIN = "rain"
    const val HOURS = "hours_33"
    const val MIDNIGHT = "midnight"
    const val MAKER = "maker"
    const val DEADWAX = "dead_wax"

    /** 33⅓ hours: 33 h 20 min of total listening. */
    const val HOURS_MS = (33L * 60L + 20L) * 60L * 1000L
    const val GOLD_PLAYS = 100

    val ALL = listOf(
        Egg(GOLD, "Gold disc", "A song reached one hundred plays"),
        Egg(RAIN, "Rain on the glass", "A song about rain brought the weather in"),
        Egg(HOURS, "33⅓ hours", "Thirty-three hours and a third of listening"),
        Egg(MIDNIGHT, "Midnight session", "A record playing at the stroke of midnight"),
        Egg(MAKER, "Maker's mark", "Made by hand · Himanshu Jangra (Ansh)"),
        Egg(DEADWAX, "Dead wax", "A signature etched where the grooves end"),
    )

    /** The secret Liner notes page. */
    var linerOpen by mutableStateOf(false)

    /** The award showing now (null when none). */
    var award by mutableStateOf<EggAward?>(null)

    fun foundMap(): Map<String, Long> = runCatching {
        val out = HashMap<String, Long>()
        for (e in Prefs.eggsFound) {
            val i = e.indexOf('=')
            if (i > 0) out[e.substring(0, i)] = e.substring(i + 1).toLongOrNull() ?: 0L
        }
        out
    }.getOrDefault(emptyMap())

    fun isFound(id: String): Boolean = foundMap().containsKey(id)

    /** Marks [id] found; true when it was new. */
    fun markFound(id: String): Boolean = runCatching {
        if (isFound(id)) return@runCatching false
        Prefs.eggsFound = Prefs.eggsFound + "$id=${System.currentTimeMillis()}"
        true
    }.getOrDefault(false)

    fun show(kind: String, text: String) {
        award = EggAward(kind, text)
    }

    fun dateLabel(ms: Long): String = runCatching {
        SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date(ms))
    }.getOrDefault("")

    fun dayKey(ms: Long): String = runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    }.getOrDefault("")

    private val RAIN_WORD = Regex("\\brain(s|y|ing|drops?)?\\b", RegexOption.IGNORE_CASE)

    fun isRainTitle(title: String?): Boolean = title != null && RAIN_WORD.containsMatchIn(title)
}
