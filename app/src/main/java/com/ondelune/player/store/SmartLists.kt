package com.ondelune.player.store

import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.library.normalize
import com.ondelune.player.mood.Mood
import com.ondelune.player.mood.MoodEngine
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

enum class FieldKind { TEXT, NUMBER, BOOL, DAYS, CHOICE }

enum class RuleField(val label: String, val kind: FieldKind) {
    FORMAT("Format", FieldKind.CHOICE),
    BIT_DEPTH("Bit depth", FieldKind.NUMBER),
    SAMPLE_RATE("Sample rate (kHz)", FieldKind.NUMBER),
    PLAY_COUNT("Play count", FieldKind.NUMBER),
    LAST_PLAYED("Last played", FieldKind.DAYS),
    SKIP_COUNT("Skip count", FieldKind.NUMBER),
    FAVOURITE("Favourite", FieldKind.BOOL),
    NEVER_PLAYED("Never played", FieldKind.BOOL),
    ARTIST("Artist", FieldKind.TEXT),
    ALBUM("Album", FieldKind.TEXT),
    GENRE("Genre", FieldKind.TEXT),
    YEAR("Year", FieldKind.NUMBER),
    DECADE("Decade", FieldKind.NUMBER),
    COMPOSER("Composer", FieldKind.TEXT),
    FOLDER("Folder", FieldKind.TEXT),
    DATE_ADDED("Date added", FieldKind.DAYS),
    DURATION("Duration (min)", FieldKind.NUMBER),
    MOOD("Mood", FieldKind.CHOICE),
    ;

    val choices: List<String>
        get() = when (this) {
            FORMAT -> listOf("FLAC", "ALAC", "WAV", "AIFF", "DSD", "MP3", "AAC", "OGG", "Opus", "Hi-Res", "Lossless", "Lossy")
            MOOD -> Mood.entries.map { it.label }
            else -> emptyList()
        }

    val operators: List<RuleOp>
        get() = when (kind) {
            FieldKind.TEXT -> listOf(RuleOp.CONTAINS, RuleOp.IS, RuleOp.STARTS_WITH, RuleOp.NOT_CONTAINS)
            FieldKind.NUMBER -> listOf(RuleOp.GE, RuleOp.LE, RuleOp.EQ, RuleOp.NE, RuleOp.GT, RuleOp.LT)
            FieldKind.BOOL -> listOf(RuleOp.TRUE, RuleOp.FALSE)
            FieldKind.DAYS -> listOf(RuleOp.WITHIN, RuleOp.NOT_WITHIN)
            FieldKind.CHOICE -> listOf(RuleOp.IS, RuleOp.IS_NOT)
        }

    companion object {
        fun of(name: String?): RuleField = entries.firstOrNull { it.name == name } ?: ARTIST
    }
}

enum class RuleOp(val label: String) {
    CONTAINS("contains"),
    IS("is"),
    IS_NOT("is not"),
    STARTS_WITH("starts with"),
    NOT_CONTAINS("does not contain"),
    EQ("="),
    NE("≠"),
    GT(">"),
    LT("<"),
    GE("≥"),
    LE("≤"),
    TRUE("yes"),
    FALSE("no"),
    WITHIN("in the last (days)"),
    NOT_WITHIN("not in the last (days)"),
    ;

    companion object {
        fun of(name: String?): RuleOp = entries.firstOrNull { it.name == name } ?: IS
    }
}

data class Rule(val field: RuleField, val op: RuleOp, val value: String) {
    fun toJson(): JSONObject = JSONObject().put("f", field.name).put("o", op.name).put("v", value)

    companion object {
        fun fromJson(o: JSONObject) = Rule(RuleField.of(o.optString("f")), RuleOp.of(o.optString("o")), o.optString("v"))
    }
}

enum class SmartSort(val label: String) {
    MOOD_FIT("Best fit"),
    RANDOM("Shuffle"),
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    MOST_PLAYED("Most played"),
    LEAST_PLAYED("Least played"),
    RECENTLY_PLAYED("Recently played"),
    RECENTLY_ADDED("Recently added"),
    YEAR("Year"),
    ;

    companion object {
        fun of(name: String?): SmartSort = entries.firstOrNull { it.name == name } ?: TITLE
    }
}

data class SmartList(
    val id: String,
    val name: String,
    val matchAll: Boolean = true,
    val rules: List<Rule> = emptyList(),
    val limit: Int = 0,
    val sort: SmartSort = SmartSort.TITLE,
    val preset: Boolean = false,
) {
    fun toJson(): JSONObject {
        val r = JSONArray()
        rules.forEach { r.put(it.toJson()) }
        return JSONObject()
            .put("id", id).put("name", name).put("all", matchAll).put("rules", r)
            .put("limit", limit).put("sort", sort.name)
    }

    companion object {
        fun fromJson(o: JSONObject): SmartList {
            val arr = o.optJSONArray("rules") ?: JSONArray()
            val rules = ArrayList<Rule>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { rules += Rule.fromJson(it) }
            return SmartList(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = o.optString("name", "Smart list"),
                matchAll = o.optBoolean("all", true),
                rules = rules,
                limit = o.optInt("limit", 0),
                sort = SmartSort.of(o.optString("sort")),
            )
        }

        fun blank() = SmartList(
            id = UUID.randomUUID().toString(),
            name = "",
            rules = listOf(Rule(RuleField.ARTIST, RuleOp.CONTAINS, "")),
        )
    }
}

object SmartEngine {
    private const val DAY = 86_400_000L

    val presets: List<SmartList> = listOf(
        SmartList("preset_hires", "Hi-Res Only", true, listOf(Rule(RuleField.FORMAT, RuleOp.IS, "Hi-Res")), 0, SmartSort.ALBUM, true),
        SmartList(
            "preset_forgotten", "Forgotten Gems", true,
            listOf(Rule(RuleField.PLAY_COUNT, RuleOp.GE, "1"), Rule(RuleField.LAST_PLAYED, RuleOp.NOT_WITHIN, "90")),
            100, SmartSort.MOST_PLAYED, true,
        ),
        SmartList("preset_never", "Never Played", true, listOf(Rule(RuleField.NEVER_PLAYED, RuleOp.TRUE, "")), 200, SmartSort.RANDOM, true),
        SmartList(
            "preset_loved", "Most Loved", false,
            listOf(Rule(RuleField.FAVOURITE, RuleOp.TRUE, ""), Rule(RuleField.PLAY_COUNT, RuleOp.GE, "3")),
            100, SmartSort.MOST_PLAYED, true,
        ),
        SmartList("preset_fresh", "Fresh Arrivals", true, listOf(Rule(RuleField.DATE_ADDED, RuleOp.WITHIN, "30")), 0, SmartSort.RECENTLY_ADDED, true),
        SmartList("preset_late", "Late Night", true, listOf(Rule(RuleField.MOOD, RuleOp.IS, Mood.LATE_NIGHT.label)), 60, SmartSort.MOOD_FIT, true),
    )

    val moodLists: List<SmartList> = Mood.entries.map { m ->
        SmartList("mood_${m.name}", m.label, true, listOf(Rule(RuleField.MOOD, RuleOp.IS, m.label)), 80, SmartSort.MOOD_FIT, true)
    }

    private fun moodOf(label: String): Mood? = Mood.entries.firstOrNull { it.label.equals(label, ignoreCase = true) || it.name == label }

    // 2.16.0: an optional shuffle seed, so one open of a Random list keeps a single order for the visit.
    fun evaluate(list: SmartList, library: Library, favourites: Set<Long>, stats: Map<Long, TrackStats>, seed: Long? = null): List<Track> {
        val now = System.currentTimeMillis()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val moodRule = list.rules.firstOrNull { it.field == RuleField.MOOD && it.op == RuleOp.IS }
        val sortMood = moodRule?.let { moodOf(it.value) }
        val moodCache = HashMap<Long, Float>()

        fun moodScore(t: Track, m: Mood): Float {
            if (m == sortMood) {
                moodCache[t.id]?.let { return it }
            }
            val s = MoodEngine.score(m, t, Store.mood(t.id), stats[t.id] ?: TrackStats.NONE, hour)
            if (m == sortMood) moodCache[t.id] = s
            return s
        }

        fun test(r: Rule, t: Track): Boolean {
            val st = stats[t.id] ?: TrackStats.NONE
            return when (r.field.kind) {
                FieldKind.TEXT -> {
                    val v = normalize(r.value.trim())
                    val field = normalize(
                        when (r.field) {
                            RuleField.ARTIST -> t.artist + " " + (t.albumArtist ?: "")
                            RuleField.ALBUM -> t.album
                            RuleField.GENRE -> t.genre ?: ""
                            RuleField.COMPOSER -> t.composer ?: ""
                            RuleField.FOLDER -> t.folder
                            else -> ""
                        },
                    )
                    when (r.op) {
                        RuleOp.CONTAINS -> v.isEmpty() || field.contains(v)
                        RuleOp.IS -> if (r.field == RuleField.ARTIST) {
                            val a = normalize(t.artist).trim()
                            a == v || normalize(t.albumArtist ?: "").trim() == v || a.split(' ').contains(v)
                        } else {
                            field.trim() == v || field.split(' ').contains(v)
                        }
                        RuleOp.STARTS_WITH -> field.startsWith(v)
                        RuleOp.NOT_CONTAINS -> v.isEmpty() || !field.contains(v)
                        else -> true
                    }
                }
                FieldKind.NUMBER -> {
                    val v = r.value.trim().toDoubleOrNull() ?: return true
                    val x: Double = when (r.field) {
                        RuleField.BIT_DEPTH -> (t.bits ?: 0).toDouble()
                        RuleField.SAMPLE_RATE -> (t.sampleRate ?: 0) / 1000.0
                        RuleField.PLAY_COUNT -> st.playCount.toDouble()
                        RuleField.SKIP_COUNT -> st.skipCount.toDouble()
                        RuleField.YEAR -> t.year.toDouble()
                        RuleField.DECADE -> (t.year / 10 * 10).toDouble()
                        RuleField.DURATION -> t.durationMs / 60000.0
                        else -> 0.0
                    }
                    when (r.op) {
                        RuleOp.EQ -> x == v
                        RuleOp.NE -> x != v
                        RuleOp.GT -> x > v
                        RuleOp.LT -> x < v
                        RuleOp.GE -> x >= v
                        RuleOp.LE -> x <= v
                        else -> true
                    }
                }
                FieldKind.BOOL -> {
                    val b = when (r.field) {
                        RuleField.FAVOURITE -> t.id in favourites
                        RuleField.NEVER_PLAYED -> st.playCount == 0
                        else -> false
                    }
                    if (r.op == RuleOp.FALSE) !b else b
                }
                FieldKind.DAYS -> {
                    val days = r.value.trim().toLongOrNull() ?: 30L
                    val stamp = when (r.field) {
                        RuleField.LAST_PLAYED -> st.lastPlayed
                        RuleField.DATE_ADDED -> t.dateAdded * 1000L
                        else -> 0L
                    }
                    val within = stamp > 0 && now - stamp <= days * DAY
                    if (r.op == RuleOp.NOT_WITHIN) !within else within
                }
                FieldKind.CHOICE -> {
                    val hit = when (r.field) {
                        RuleField.FORMAT -> when (r.value.lowercase()) {
                            "hi-res" -> t.isHiRes()
                            "lossless" -> t.isLossless
                            "lossy" -> t.isLossy
                            else -> t.codec.equals(r.value, ignoreCase = true)
                        }
                        RuleField.MOOD -> {
                            val m = moodOf(r.value)
                            m != null && moodScore(t, m) >= 0.55f
                        }
                        else -> false
                    }
                    if (r.op == RuleOp.IS_NOT) !hit else hit
                }
            }
        }

        val rules = list.rules
        val matched = library.tracks.filter { t ->
            if (rules.isEmpty()) {
                true
            } else if (list.matchAll) {
                rules.all { test(it, t) }
            } else {
                rules.any { test(it, t) }
            }
        }
        // v2.2.0 final: normalise each sort key once per track, not twice per comparison (10k-track libraries)
        val sortKeys = HashMap<Long, String>()
        fun sortKey(t: Track, raw: String): String = sortKeys.getOrPut(t.id) { normalize(raw) }
        val sorted = when (list.sort) {
            SmartSort.MOOD_FIT -> if (sortMood != null) matched.sortedByDescending { moodScore(it, sortMood) } else matched
            SmartSort.RANDOM -> if (seed != null) matched.shuffled(kotlin.random.Random(seed)) else matched.shuffled()
            SmartSort.TITLE -> matched.sortedBy { sortKey(it, it.title) }
            SmartSort.ARTIST -> matched.sortedWith(compareBy({ sortKey(it, it.artist) }, { it.album }, { it.trackNo }))
            SmartSort.ALBUM -> matched.sortedWith(compareBy({ sortKey(it, it.album) }, { it.trackNo }))
            SmartSort.MOST_PLAYED -> matched.sortedByDescending { (stats[it.id]?.playCount ?: 0) * 10 + if (it.id in favourites) 5 else 0 }
            SmartSort.LEAST_PLAYED -> matched.sortedBy { stats[it.id]?.playCount ?: 0 }
            SmartSort.RECENTLY_PLAYED -> matched.sortedByDescending { stats[it.id]?.lastPlayed ?: 0L }
            SmartSort.RECENTLY_ADDED -> matched.sortedByDescending { it.dateAdded }
            SmartSort.YEAR -> matched.sortedByDescending { it.year }
        }
        return if (list.limit > 0) sorted.take(list.limit) else sorted
    }
}
