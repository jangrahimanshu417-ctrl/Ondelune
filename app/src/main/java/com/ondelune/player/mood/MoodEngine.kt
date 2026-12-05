package com.ondelune.player.mood

import com.ondelune.player.library.Track
import com.ondelune.player.store.MoodFeatures
import com.ondelune.player.store.TrackStats
import kotlin.math.abs
import kotlin.math.ln

enum class Mood(val label: String, val blurb: String) {
    MIDNIGHT_CALM("Midnight Calm", "Soft, slow and hushed"),
    GOLDEN_HOUR("Golden Hour", "Warm, easy and glowing"),
    RAINY_WINDOW("Rainy Window", "Wistful, gentle, unhurried"),
    LATE_NIGHT("Late Night", "Low lights, steady pulse"),
    SPARK("Spark", "Bright, quick and alive"),
    DEEP_FOCUS("Deep Focus", "Even, calm, undemanding"),
    ;

    companion object {
        fun of(name: String?): Mood? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Scores how well a track fits a mood from measured features (when available), genre and year tags,
 * the hour of the day and learned behaviour. No musical key is detected or used.
 */
object MoodEngine {

    private val calmGenres = listOf("classical", "ambient", "piano", "acoustic", "folk", "new age", "chill", "lo-fi", "lofi", "soundtrack", "score", "instrumental", "singer")
    private val energeticGenres = listOf("rock", "metal", "dance", "edm", "electro", "house", "techno", "pop", "hip hop", "hip-hop", "rap", "punk", "drum", "trance", "disco", "funk")
    private val warmGenres = listOf("soul", "r&b", "rnb", "funk", "jazz", "bossa", "motown", "blues", "country", "reggae")
    private val focusGenres = listOf("ambient", "classical", "instrumental", "lo-fi", "lofi", "post-rock", "minimal", "piano", "soundtrack", "baroque")
    private val nightGenres = listOf("jazz", "trip hop", "trip-hop", "downtempo", "r&b", "soul", "chill", "lo-fi", "lofi", "blues", "neo")

    private fun has(genre: String?, words: List<String>): Boolean {
        val g = genre?.lowercase() ?: return false
        return words.any { it in g }
    }

    private fun clamp(x: Float) = x.coerceIn(0f, 1f)
    private fun near(x: Float, target: Float, width: Float) = clamp(1f - abs(x - target) / width)

    private fun hourWeight(mood: Mood, hour: Int): Float {
        fun inRange(a: Int, b: Int) = if (a <= b) hour in a..b else hour >= a || hour <= b
        return when (mood) {
            Mood.LATE_NIGHT -> if (inRange(22, 4)) 1.15f else 0.9f
            Mood.MIDNIGHT_CALM -> if (inRange(21, 3)) 1.12f else 0.92f
            Mood.GOLDEN_HOUR -> if (inRange(16, 20)) 1.15f else 0.93f
            Mood.SPARK -> if (inRange(7, 12) || inRange(17, 20)) 1.1f else 0.95f
            Mood.DEEP_FOCUS -> if (inRange(9, 17)) 1.1f else 0.95f
            Mood.RAINY_WINDOW -> if (inRange(14, 23)) 1.05f else 0.97f
        }
    }

    private fun behaviour(stats: TrackStats): Float {
        val up = 0.08f * ln(1f + stats.completed + stats.replays)
        val down = 0.12f * ln(1f + stats.skipCount)
        return (1f + up - down).coerceIn(0.6f, 1.3f)
    }

    /** Tag-only prior used until a track is analysed. */
    private fun tagScore(mood: Mood, t: Track): Float {
        val g = t.genre
        val old = t.year in 1900..1979
        return when (mood) {
            Mood.MIDNIGHT_CALM -> 0.45f + (if (has(g, calmGenres)) 0.3f else 0f) - (if (has(g, energeticGenres)) 0.25f else 0f)
            Mood.GOLDEN_HOUR -> 0.45f + (if (has(g, warmGenres)) 0.3f else 0f) + (if (old) 0.1f else 0f)
            Mood.RAINY_WINDOW -> 0.42f + (if (has(g, calmGenres) || has(g, listOf("indie", "folk", "singer"))) 0.25f else 0f) + (if (old) 0.05f else 0f)
            Mood.LATE_NIGHT -> 0.42f + (if (has(g, nightGenres)) 0.3f else 0f) - (if (has(g, listOf("metal", "punk"))) 0.2f else 0f)
            Mood.SPARK -> 0.4f + (if (has(g, energeticGenres)) 0.35f else 0f) - (if (has(g, calmGenres)) 0.2f else 0f)
            Mood.DEEP_FOCUS -> 0.4f + (if (has(g, focusGenres)) 0.35f else 0f) - (if (has(g, listOf("hip hop", "rap", "metal", "punk"))) 0.2f else 0f)
        }
    }

    fun score(mood: Mood, t: Track, f: MoodFeatures?, stats: TrackStats, hour: Int): Float {
        val tags = tagScore(mood, t)
        val base = if (f == null || f.failed) {
            tags
        } else {
            val energy = clamp((f.rmsDb + 30f) / 22f)
            val bright = clamp((f.centroidHz - 800f) / 2700f)
            val tempo = if (f.tempo > 0f) clamp((f.tempo - 60f) / 120f) else 0.5f
            val perc = clamp(f.percussive)
            val dyn = clamp(f.dynamics / 8f)
            val audio = when (mood) {
                Mood.MIDNIGHT_CALM -> ((1 - energy) + (1 - tempo) + (1 - bright) + (1 - perc)) / 4f
                Mood.GOLDEN_HOUR -> (near(energy, 0.55f, 0.5f) + near(bright, 0.45f, 0.5f) + near(tempo, 0.45f, 0.5f) + (1 - perc * 0.5f)) / 4f
                Mood.RAINY_WINDOW -> (near(energy, 0.35f, 0.45f) + (1 - bright) + (1 - tempo) * 0.8f + dyn * 0.8f) / 3.6f
                Mood.LATE_NIGHT -> (near(energy, 0.4f, 0.45f) + near(tempo, 0.4f, 0.45f) + (1 - bright) + near(perc, 0.35f, 0.5f)) / 4f
                Mood.SPARK -> (energy + tempo + perc + bright) / 4f
                Mood.DEEP_FOCUS -> ((1 - dyn) + (1 - perc) + near(energy, 0.4f, 0.5f) + near(tempo, 0.4f, 0.5f)) / 4f
            }
            audio * 0.72f + tags * 0.28f
        }
        return clamp(base * hourWeight(mood, hour) * behaviour(stats))
    }
}
