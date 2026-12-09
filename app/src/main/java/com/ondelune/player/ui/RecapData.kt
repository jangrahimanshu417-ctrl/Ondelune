package com.ondelune.player.ui

import android.content.Context
import android.graphics.BitmapFactory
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

/** v0.9 B: the period The Ondelune Year looks back over. */
enum class RecapPeriod(val label: String, val ofWhat: String) {
    YEAR("This year", "of the year"),
    MONTH("This month", "of the month"),
    ALL("All time", "of all time"),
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
        hours >= 10.0 -> String.format(Locale.getDefault(), "%,d", hours.toLong()) to "hours of music"
        hours >= 1.0 -> String.format(Locale.getDefault(), "%.1f", hours) to "hours of music"
        else -> (ms / 60_000L).coerceAtLeast(1L).toString() to "minutes of music"
    }
}

private fun periodStart(period: RecapPeriod, now: Long): Long {
    if (period == RecapPeriod.ALL) return 0L
    val cal = Calendar.getInstance()
    cal.timeInMillis = now
    if (period == RecapPeriod.YEAR) cal.set(Calendar.DAY_OF_YEAR, 1) else cal.set(Calendar.DAY_OF_MONTH, 1)
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

private fun stampFor(period: RecapPeriod, now: Long, first: Long): String {
    val cal = Calendar.getInstance()
    cal.timeInMillis = now
    return when (period) {
        RecapPeriod.YEAR -> cal.get(Calendar.YEAR).toString()
        RecapPeriod.MONTH -> SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(java.util.Date(now))
        RecapPeriod.ALL -> {
            if (first > 0L) {
                cal.timeInMillis = first
                "since " + cal.get(Calendar.YEAR)
            } else {
                cal.get(Calendar.YEAR).toString()
            }
        }
    }
}

/** Reads the period from the listening history (IO). */
suspend fun loadRecap(period: RecapPeriod, library: Library?, name: String): RecapData {
    val now = System.currentTimeMillis()
    val from = periodStart(period, now)
    val to = now + 60_000L
    val total = ListenHistory.totalListenedMs(from, to)
    val plays = ListenHistory.playCount(from, to)
    val first = ListenHistory.firstPlay()
    if (plays == 0) {
        return RecapData(period, false, stampFor(period, now, first), name, 0L, 0, null, emptyList(), null, LongArray(24), emptyList(), 0)
    }
    val albums = ListenHistory.topAlbums(from, to, 1)
    val songs = ListenHistory.topSongs(from, to, 5)
    val artists = ListenHistory.topArtists(from, to, 1)
    val hours = ListenHistory.hourHistogram(from, to)
    val found = ListenHistory.discoveries(from, to, 400)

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
        stamp = stampFor(period, now, first),
        name = name,
        totalMs = total,
        plays = plays,
        topAlbum = topAlbum,
        songs = songs.map { RecapSong(it.title, it.artist, it.plays, idOf(it.key)) },
        artist = artist,
        hours = hours,
        discoveries = found.take(6).map { RecapAlbum(it.title, it.artist, it.plays, it.key.toLongOrNull(), null) },
        discoveryCount = found.size,
    )
}

/** Made-up numbers and names for the demo (no music plays in the demo). */
fun demoRecap(period: RecapPeriod, name: String): RecapData {
    val now = System.currentTimeMillis()
    val scale = when (period) {
        RecapPeriod.YEAR -> 1.0
        RecapPeriod.MONTH -> 0.09
        RecapPeriod.ALL -> 1.7
    }
    val hours = LongArray(24)
    val shape = intArrayOf(9, 14, 7, 3, 1, 0, 1, 2, 3, 3, 4, 5, 4, 4, 5, 6, 7, 9, 11, 12, 13, 15, 16, 12)
    for (h in 0 until 24) hours[h] = (shape[h] * 3_600_000L * scale).toLong()
    val p = { n: Int -> (n * scale).toInt().coerceAtLeast(1) }
    return RecapData(
        period = period,
        demo = true,
        stamp = stampFor(period, now, now - 400L * 86_400_000L),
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
