package com.ondelune.player.mood

import android.content.Context
import com.ondelune.player.library.Track
import com.ondelune.player.store.MoodFeatures
import com.ondelune.player.store.Store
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

    /** 2.16.0: measured loudness on a 0..1 scale (-30 dB RMS → 0, -8 dB → 1). */
    fun energy(f: MoodFeatures): Float = clamp((f.rmsDb + 30f) / 22f)

    /** 2.16.0: spectral brightness on a 0..1 scale (centroid 800 Hz → 0, 3,500 Hz → 1). */
    fun brightness(f: MoodFeatures): Float = clamp((f.centroidHz - 800f) / 2700f)

    /** 2.16.0: tempo on a 0..1 scale (60 BPM → 0, 180 BPM → 1); 0.5 when no beat was found ([MoodFeatures.tempo] 0). */
    fun tempo(f: MoodFeatures): Float = if (f.tempo > 0f) clamp((f.tempo - 60f) / 120f) else 0.5f

    // 2.16.0: the hour- and habit-free part of [score] (unchanged maths), shared with [dominant].
    private fun base(mood: Mood, t: Track, f: MoodFeatures?): Float {
        val tags = tagScore(mood, t)
        return if (f == null || f.failed) {
            tags
        } else {
            val energy = this.energy(f)
            val bright = this.brightness(f)
            val tempo = this.tempo(f)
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
    }

    fun score(mood: Mood, t: Track, f: MoodFeatures?, stats: TrackStats, hour: Int): Float =
        clamp(base(mood, t, f) * hourWeight(mood, hour) * behaviour(stats))

    /** 2.16.0: the mood a track fits best from its sound and tags alone (no hour, no habits) — for the mood report. */
    fun dominant(t: Track, f: MoodFeatures?): Mood = Mood.entries.maxBy { base(it, t, f) }
}

/**
 * 2.16.0: read-only figures for the mood report. [analysed] tracks have a reading, [failed] could not be read,
 * [unheard] were never tried (analysed + failed + unheard == tracks); [pending] = unheard + failed ones due a retry
 * (what "Listen now" would do). [moods]: every [Mood] with the number of analysed tracks it fits best
 * ([MoodEngine.dominant]). Averages are on MoodEngine's 0..1 scales over analysed tracks ([tempo] and [bpm] only
 * over tracks with a detected beat; 0 when none). Histograms have [BINS] bins over 0..1 (bin i = [i/BINS, (i+1)/BINS)).
 */
data class MoodSummary(
    val tracks: Int,
    val analysed: Int,
    val failed: Int,
    val unheard: Int,
    val pending: Int,
    val moods: Map<Mood, Int>,
    val energy: Float,
    val brightness: Float,
    val tempo: Float,
    val bpm: Float,
    val energyHistogram: List<Int>,
    val brightnessHistogram: List<Int>,
    val tempoHistogram: List<Int>,
) {
    companion object {
        const val BINS = 10
    }
}

object MoodStats {
    /** 2.16.0: the whole report from the Store's moods for [tracks]. Reads the retry records: call off the main thread. */
    fun summary(context: Context, tracks: List<Track>): MoodSummary {
        val bins = MoodSummary.BINS
        val moods = LinkedHashMap<Mood, Int>().apply { Mood.entries.forEach { put(it, 0) } }
        val eh = IntArray(bins)
        val bh = IntArray(bins)
        val th = IntArray(bins)
        var analysed = 0
        var failed = 0
        var unheard = 0
        var eSum = 0.0
        var bSum = 0.0
        var tSum = 0.0
        var bpmSum = 0.0
        var beats = 0
        fun bin(x: Float) = (x * bins).toInt().coerceIn(0, bins - 1)
        for (t in tracks) {
            val f = Store.mood(t.id)
            when {
                f == null -> unheard++
                f.failed -> failed++
                else -> {
                    analysed++
                    val d = MoodEngine.dominant(t, f)
                    moods[d] = (moods[d] ?: 0) + 1
                    val e = MoodEngine.energy(f)
                    val b = MoodEngine.brightness(f)
                    eSum += e
                    bSum += b
                    eh[bin(e)]++
                    bh[bin(b)]++
                    if (f.tempo > 0f) {
                        val tp = MoodEngine.tempo(f)
                        tSum += tp
                        bpmSum += f.tempo
                        beats++
                        th[bin(tp)]++
                    }
                }
            }
        }
        val pending = runCatching { MoodRunner.pending(context, tracks) }.getOrDefault(unheard)
        return MoodSummary(
            tracks = tracks.size,
            analysed = analysed,
            failed = failed,
            unheard = unheard,
            pending = pending,
            moods = moods,
            energy = if (analysed > 0) (eSum / analysed).toFloat() else 0f,
            brightness = if (analysed > 0) (bSum / analysed).toFloat() else 0f,
            tempo = if (beats > 0) (tSum / beats).toFloat() else 0f,
            bpm = if (beats > 0) (bpmSum / beats).toFloat() else 0f,
            energyHistogram = eh.toList(),
            brightnessHistogram = bh.toList(),
            tempoHistogram = th.toList(),
        )
    }
}
