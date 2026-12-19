package com.ondelune.player.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.ondelune.player.history.ListenHistory
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** v2.3.0 R4: what kind of period The Ondelune Year looks back over. */
enum class RecapKind { THIS_YEAR, LAST_YEAR, THIS_MONTH, LAST_MONTH, ALL, YEAR_OF }

/** v0.9 B: the period The Ondelune Year looks back over ([year] only for [RecapKind.YEAR_OF]). */
data class RecapPeriod(val kind: RecapKind, val year: Int = 0) {
    val label: String
        get() = when (kind) {
            RecapKind.THIS_YEAR -> "This year"
            RecapKind.LAST_YEAR -> "Last year"
            RecapKind.THIS_MONTH -> "This month"
            RecapKind.LAST_MONTH -> "Last month"
            RecapKind.ALL -> "All time"
            RecapKind.YEAR_OF -> year.toString()
        }

    val isMonth: Boolean get() = kind == RecapKind.THIS_MONTH || kind == RecapKind.LAST_MONTH

    val isYear: Boolean get() = kind == RecapKind.THIS_YEAR || kind == RecapKind.LAST_YEAR || kind == RecapKind.YEAR_OF

    val ofWhat: String
        get() = when {
            isMonth -> "of the month"
            kind == RecapKind.ALL -> "of all time"
            else -> "of the year"
        }

    companion object {
        val YEAR = RecapPeriod(RecapKind.THIS_YEAR)
        val LAST_YEAR = RecapPeriod(RecapKind.LAST_YEAR)
        val MONTH = RecapPeriod(RecapKind.THIS_MONTH)
        val LAST_MONTH = RecapPeriod(RecapKind.LAST_MONTH)
        val ALL = RecapPeriod(RecapKind.ALL)
        val entries: List<RecapPeriod> = listOf(YEAR, LAST_YEAR, MONTH, LAST_MONTH, ALL)
        fun ofYear(y: Int) = RecapPeriod(RecapKind.YEAR_OF, y)
    }
}

/** v2.3.0 R4: the periods with plays (provided by RecapContent; the old flows' chips read it). */
val LocalRecapChoices = compositionLocalOf<List<RecapPeriod>> { RecapPeriod.entries }

/** v2.3.0 R4: the old flows' chips: the choices (the five before they load or with no plays), always with [period]. */
fun chipPeriods(choices: List<RecapPeriod>, period: RecapPeriod): List<RecapPeriod> {
    val base = choices.ifEmpty { RecapPeriod.entries }
    return if (period in base) base else listOf(period) + base
}

class RecapSong(val title: String, val artist: String, val plays: Int, val trackId: Long?)

class RecapAlbum(val title: String, val artist: String, val plays: Int, val albumId: Long?, val topTrackId: Long?)

class RecapArtist(val name: String, val plays: Int, val listenedMs: Long, val topTrackId: Long?)

/** Everything the scenes and the final print show; [demo] data is made up and never plays music. */
class RecapData(
    val period: RecapPeriod,
    val demo: Boolean,
    /** "2026", "December 2026" or "since 2025". */
    val stamp: String,
    val name: String,
    val totalMs: Long,
    val plays: Int,
    val topAlbum: RecapAlbum?,
    val songs: List<RecapSong>,
    val artist: RecapArtist?,
    val hours: LongArray,
    val discoveries: List<RecapAlbum>,
    val discoveryCount: Int,
    /** v2.3.0 R4: listened ms per local calendar month (0 = January) of the year around the period. */
    val months: LongArray = LongArray(12),
    /** v2.3.0 R4: the period's month (0-based) for the month kinds, else -1. */
    val monthFocus: Int = -1,
) {
    val empty: Boolean get() = plays == 0

    /** Fewer plays than make a story: scene 1 offers the sample data. */
    val thin: Boolean get() = plays < 5

    val peakHour: Int
        get() {
            var best = 0
            for (h in 1 until 24) if (hours[h] > hours[best]) best = h
            return best
        }
}

/** "1 a.m.", "noon", "midnight", "6 p.m.". */
fun hourPhrase(h: Int): String = when (val x = Math.floorMod(h, 24)) {
    0 -> "midnight"
    12 -> "noon"
    in 1..11 -> "$x a.m."
    else -> "${x - 12} p.m."
}

/** "A 1 a.m. listener", "An 8 a.m. listener", "A midnight listener". */
fun listenerLine(h: Int): String {
    val p = hourPhrase(h)
    val article = if (p.startsWith("8") || p.startsWith("11")) "An" else "A"
    return "$article $p listener"
}

/** One quiet sentence about the hour most of the music was played. */
fun hourMood(h: Int): String = when (Math.floorMod(h, 24)) {
    in 0..4 -> "When the house is asleep, the records come out."
    in 5..9 -> "Music with the first light, before the day begins."
    in 10..16 -> "The afternoons belong to the turntable."
    in 17..20 -> "Golden hour, and the needle goes down."
    else -> "Lamplight, and long evenings with the volume low."
}

/** "412", "7.5" or "45" with its unit ("hours" or "minutes"). */
fun hoursText(ms: Long): Pair<String, String> {
    val hours = ms / 3_600_000.0
    return when {
        // v2.2.0 polish: rounded as the print's pressHours() is (and 9.95+ is "10", not "10.0").
        hours >= 9.95 -> String.format(Locale.getDefault(), "%,d", Math.round(hours)) to "hours of music"
        hours >= 1.0 -> String.format(Locale.getDefault(), "%.1f", hours) to "hours of music"
        // v2.2.0 final2: "1 minute of music", not "1 minutes".
        else -> (ms / 60_000L).coerceAtLeast(1L).let { m -> m.toString() to (if (m == 1L) "minute of music" else "minutes of music") }
    }
}

/** Local midnight of the 1st of [month] (0-based, may run past either end of the year) in [year]. */
private fun monthStart(year: Int, month: Int): Long {
    val cal = Calendar.getInstance()
    cal.clear()
    cal.set(year, 0, 1, 0, 0, 0)
    cal.add(Calendar.MONTH, month)
    return cal.timeInMillis
}

/** v2.3.0 R4: the period's half-open [from, to) in epoch ms, in the local time zone. */
fun range(period: RecapPeriod, now: Long): Pair<Long, Long> {
    val end = now + 60_000L
    val cal = Calendar.getInstance()
    cal.timeInMillis = now
    val y = cal.get(Calendar.YEAR)
    val m = cal.get(Calendar.MONTH)
    return when (period.kind) {
        RecapKind.THIS_YEAR -> monthStart(y, 0) to end
        RecapKind.LAST_YEAR -> monthStart(y - 1, 0) to monthStart(y, 0)
        RecapKind.YEAR_OF -> monthStart(period.year, 0) to (if (period.year == y) end else monthStart(period.year + 1, 0))
        RecapKind.THIS_MONTH -> monthStart(y, m) to end
        RecapKind.LAST_MONTH -> monthStart(y, m - 1) to monthStart(y, m)
        RecapKind.ALL -> 0L to end
    }
}

private fun stampFor(period: RecapPeriod, now: Long, from: Long, first: Long): String {
    val cal = Calendar.getInstance()
    return when {
        period.kind == RecapKind.ALL -> {
            cal.timeInMillis = if (first > 0L) first else now
            if (first > 0L) "since " + cal.get(Calendar.YEAR) else cal.get(Calendar.YEAR).toString()
        }
        period.isMonth -> SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(java.util.Date(from))
        else -> {
            cal.timeInMillis = from
            cal.get(Calendar.YEAR).toString()
        }
    }
}

/** The local calendar month (0-based) of [t]. */
private fun monthOf(t: Long): Int {
    val cal = Calendar.getInstance()
    cal.timeInMillis = t
    return cal.get(Calendar.MONTH)
}

/** v2.3.0 R4: the first of [RecapPeriod.entries] with plays, or null when the history is empty (IO). */
suspend fun firstRecapPeriod(): RecapPeriod? {
    val now = System.currentTimeMillis()
    for (p in RecapPeriod.entries) {
        val (from, to) = range(p, now)
        if (ListenHistory.playCount(from, to) > 0) return p
    }
    return null
}

/** v2.3.0 R4: the periods the listener can choose, only those with plays, older calendar years last (IO). */
suspend fun recapChoices(): List<RecapPeriod> {
    val now = System.currentTimeMillis()
    val out = ArrayList<RecapPeriod>()
    for (p in RecapPeriod.entries) {
        val (from, to) = range(p, now)
        if (ListenHistory.playCount(from, to) > 0) out += p
    }
    val cal = Calendar.getInstance()
    cal.timeInMillis = now
    val y = cal.get(Calendar.YEAR)
    for (year in ListenHistory.yearsWithPlays()) {
        if (year != y && year != y - 1) out += RecapPeriod.ofYear(year)
    }
    return out
}

/** Reads the period from the listening history (IO). */
suspend fun loadRecap(period: RecapPeriod, library: Library?, name: String): RecapData {
    val now = System.currentTimeMillis()
    val (from, to) = range(period, now)
    val total = ListenHistory.totalListenedMs(from, to)
    val plays = ListenHistory.playCount(from, to)
    val first = ListenHistory.firstPlay()
    if (plays == 0) {
        return RecapData(period, false, stampFor(period, now, from, first), name, 0L, 0, null, emptyList(), null, LongArray(24), emptyList(), 0)
    }
    val albums = ListenHistory.topAlbums(from, to, 1)
    val songs = ListenHistory.topSongs(from, to, 5)
    val artists = ListenHistory.topArtists(from, to, 1)
    val hours = ListenHistory.hourHistogram(from, to)
    val found = ListenHistory.discoveries(from, to, 400)
    // The Twelve Moons tray always shows a year: a month's own calendar year, or every year folded for All time.
    val months = when {
        period.isMonth -> {
            val c = Calendar.getInstance()
            c.timeInMillis = from
            ListenHistory.monthHistogram(monthStart(c.get(Calendar.YEAR), 0), monthStart(c.get(Calendar.YEAR) + 1, 0))
        }
        period.kind == RecapKind.ALL -> ListenHistory.monthHistogram(0L, to)
        else -> ListenHistory.monthHistogram(from, to)
    }

    fun idOf(key: String): Long? = key.toLongOrNull()?.takeIf { library == null || library.byId.containsKey(it) }

    val topAlbum = albums.firstOrNull()?.let { a ->
        val song = ListenHistory.topSongsOfAlbum(a.key, from, to, 1).firstOrNull()
        RecapAlbum(a.title, a.artist, a.plays, a.key.toLongOrNull(), song?.key?.let { idOf(it) })
    }
    val artist = artists.firstOrNull()?.let { a ->
        val song = ListenHistory.topSongsOfArtist(a.key, from, to, 1).firstOrNull()
        RecapArtist(a.key, a.plays, a.listenedMs, song?.key?.let { idOf(it) })
    }
    return RecapData(
        period = period,
        demo = false,
        stamp = stampFor(period, now, from, first),
        name = name,
        totalMs = total,
        plays = plays,
        topAlbum = topAlbum,
        songs = songs.map { RecapSong(it.title, it.artist, it.plays, idOf(it.key)) },
        artist = artist,
        hours = hours,
        discoveries = found.take(6).map { RecapAlbum(it.title, it.artist, it.plays, it.key.toLongOrNull(), null) },
        discoveryCount = found.size,
        months = months,
        monthFocus = if (period.isMonth) monthOf(from) else -1,
    )
}

/** Made-up numbers and names for the demo (no music plays in the demo). */
fun demoRecap(period: RecapPeriod, name: String): RecapData {
    val now = System.currentTimeMillis()
    val scale = when {
        period.isMonth -> 0.09
        period.kind == RecapKind.ALL -> 1.7
        else -> 1.0
    }
    val hours = LongArray(24)
    val shape = intArrayOf(9, 14, 7, 3, 1, 0, 1, 2, 3, 3, 4, 5, 4, 4, 5, 6, 7, 9, 11, 12, 13, 15, 16, 12)
    for (h in 0 until 24) hours[h] = (shape[h] * 3_600_000L * scale).toLong()
    // The year's moons (a month still shows its whole year), summing to the demo year's 412 hours.
    val months = LongArray(12)
    val moonShape = intArrayOf(3, 5, 8, 9, 14, 13, 7, 5, 4, 3, 6, 12)
    val moonScale = (if (period.isMonth) 1.0 else scale) * 412.0 / moonShape.sum()
    for (m in 0 until 12) months[m] = (moonShape[m] * 3_600_000L * moonScale).toLong()
    val p = { n: Int -> (n * scale).toInt().coerceAtLeast(1) }
    return RecapData(
        period = period,
        demo = true,
        stamp = stampFor(period, now, range(period, now).first, now - 400L * 86_400_000L),
        name = name,
        totalMs = (412L * 3_600_000L * scale).toLong(),
        plays = p(2380),
        topAlbum = RecapAlbum("Nocturnes", "Frédéric Chopin", p(61), null, null),
        songs = listOf(
            RecapSong("Clair de Lune", "Claude Debussy", p(48), null),
            RecapSong("Gymnopédie No. 1", "Erik Satie", p(41), null),
            RecapSong("Nocturne in E-flat, Op. 9 No. 2", "Frédéric Chopin", p(37), null),
            RecapSong("The Lark Ascending", "Ralph Vaughan Williams", p(29), null),
            RecapSong("Moonlight Sonata: Adagio sostenuto", "Ludwig van Beethoven", p(26), null),
        ),
        artist = RecapArtist("Claude Debussy", p(212), (61L * 3_600_000L * scale).toLong(), null),
        hours = hours,
        discoveries = listOf(
            RecapAlbum("Arabesques", "Claude Debussy", p(18), null, null),
            RecapAlbum("Gnossiennes", "Erik Satie", p(15), null, null),
            RecapAlbum("Pavane", "Gabriel Fauré", p(12), null, null),
            RecapAlbum("Préludes, Book I", "Claude Debussy", p(9), null, null),
            RecapAlbum("Songs Without Words", "Felix Mendelssohn", p(7), null, null),
        ),
        discoveryCount = p(23),
        months = months,
        monthFocus = if (period.isMonth) monthOf(range(period, now).first) else -1,
    )
}

/** The Year's optional art: the room's own, else the app's bundled assets/recap/, else null (drawn in code). */
suspend fun loadRecapArt(context: Context, skinId: String, name: String, maxPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val bytes = runCatching { File(SkinStore.dir(context, skinId), name).takeIf { it.isFile }?.readBytes() }.getOrNull()
        ?: runCatching { context.assets.open("skins/$skinId/$name").use { it.readBytes() } }.getOrNull()
        ?: runCatching { context.assets.open("recap/$name").use { it.readBytes() } }.getOrNull()
    if (bytes == null) {
        null
    } else {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            val target = maxPx.coerceAtLeast(64)
            while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        }.getOrNull()
    }
}

/** The library's track for an id, if it is still there. */
fun Library?.trackOrNull(id: Long?): Track? = if (this == null || id == null) null else byId[id]
