package com.ondelune.player

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Small persistent settings store. Every write bumps [version] so the interface can recompose. */
object Prefs {
    private lateinit var sp: SharedPreferences

    /** The lower-panel styles in menu order; Gallery Rail is the default. */
    val LOWER_STYLES = listOf("gallery", "drawer", "carousel", "shelf", "glass")
    val LOWER_LABELS = listOf("Gallery Rail", "Velvet Drawer", "Carousel", "Shelf", "Smoked glass")
    const val DEFAULT_LOWER = "gallery"

    /** Lower styles that were retired in v0.5 (Crate, Tabletop); a saved one becomes the Gallery Rail. */
    private val RETIRED_LOWER = setOf("crate", "tabletop")

    /** The portrait views (phones, the Fold's cover screen, split screen) in menu order; "close" is the default. */
    // v0.9 A: + "lounge" (the full-height room; shown only for rooms with its art, else it plays as "full").
    // v0.9.8: the Lounge is retired from every chooser; a saved "lounge" now plays as the full deck.
    val PORTRAIT_VIEWS = listOf("close", "full", "table", "minimal-record", "minimal-album")
    val PORTRAIT_LABELS = listOf("Close-up", "Full deck", "Table", "Minimal record", "Minimal album")
    const val DEFAULT_PORTRAIT = "close"

    /** Skins that no longer exist; a saved choice falls back to Midnight. */
    val RETIRED_SKINS = setOf("walnut", "shanghai") // 2.0.1: the Classic rooms are back; The Bund is withdrawn

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("ondelune", Context.MODE_PRIVATE)
    }

    private fun bump() {
        _version.update { it + 1 } // 2.16.0: atomic (writes come from several threads)
    }

    private fun putBoolean(key: String, value: Boolean) {
        sp.edit().putBoolean(key, value).apply()
        bump()
    }

    private fun putInt(key: String, value: Int) {
        sp.edit().putInt(key, value).apply()
        bump()
    }

    private fun putFloat(key: String, value: Float) {
        sp.edit().putFloat(key, value).apply()
        bump()
    }

    private fun putString(key: String, value: String) {
        sp.edit().putString(key, value).apply()
        bump()
    }

    private fun putSet(key: String, value: Set<String>) {
        sp.edit().putStringSet(key, HashSet(value)).apply()
        bump()
    }

    private fun getSet(key: String): Set<String> = HashSet(sp.getStringSet(key, emptySet()) ?: emptySet())

    // v0.9.5 T8/T9: hidden easter eggs ("Liner notes") and the First Pressing ceremony.
    /** Found eggs as "id=foundAtMillis" entries. */
    var eggsFound: Set<String>
        get() = getSet("eggs_found")
        set(value) = putSet("eggs_found", value)

    /** Media ids that already received the 100-plays gold disc. */
    var eggGoldIds: Set<String>
        get() = getSet("egg_gold_ids")
        set(value) = putSet("egg_gold_ids", value)

    /** The local date (yyyy-MM-dd) of the last midnight session stamp. */
    var eggMidnightDay: String
        get() = sp.getString("egg_midnight_day", "") ?: ""
        set(value) = putString("egg_midnight_day", value)

    /** The First Pressing ceremony (0.9.5) has run. */
    var ceremony095Seen: Boolean
        get() = sp.getBoolean("ceremony_095_seen", false)
        set(value) = putBoolean("ceremony_095_seen", value)

    /** 2.0: the view held sideways on a phone or tablet: "full", "table" (the room's wide table) or "minimal". */
    val LANDSCAPE_VIEWS = listOf("full", "table", "minimal")
    val LANDSCAPE_LABELS = listOf("Full deck", "Tabletop", "Minimal")
    var landscapeView: String
        get() = sp.getString("landscape_view", "full").takeIf { it in LANDSCAPE_VIEWS } ?: "full"
        set(value) = putString("landscape_view", if (value in LANDSCAPE_VIEWS) value else "full")

    /** 2.0: the Opening (spindle, the record falls, the room) has run once. */
    var opening20Seen: Boolean
        get() = sp.getBoolean("opening_20_seen", false)
        set(value) = putBoolean("opening_20_seen", value)

    var skinId: String
        get() {
            val v = sp.getString("skin_id", "midnight") ?: "midnight"
            // v0.3: the DJ skin was replaced by Studio. v0.4: Walnut was retired; it falls back to Midnight.
            if (v == "dj") {
                sp.edit().putString("skin_id", "midnight").apply()
                return "midnight"
            }
            if (v in RETIRED_SKINS) {
                sp.edit().putString("skin_id", "midnight").apply()
                return "midnight"
            }
            return v
        }
        set(value) = putString(
            "skin_id",
            when {
                value == "dj" -> "midnight"
                value in RETIRED_SKINS -> "midnight"
                else -> value
            },
        )

    /**
     * Lower panel on the unfolded screen: one of [LOWER_STYLES]. A retired "crate" or "tabletop" (or any
     * unknown value) reads as "gallery" and is rewritten once.
     */
    var lowerStyle: String
        get() {
            val raw = sp.getString("lower_style", null) ?: return DEFAULT_LOWER
            if (raw in LOWER_STYLES) return raw
            if (raw in RETIRED_LOWER) sp.edit().putString("lower_style", DEFAULT_LOWER).apply()
            return DEFAULT_LOWER
        }
        set(value) = putString("lower_style", if (value in LOWER_STYLES) value else DEFAULT_LOWER)

    /**
     * The portrait view: one of [PORTRAIT_VIEWS]. v0.6 retired the four cover-screen styles; a saved
     * "cover_style" is removed once and the view starts at "close".
     */
    var portraitHero: String
        get() {
            val raw = sp.getString("portrait_hero", null)
            if (raw == null) {
                if (sp.contains("cover_style")) sp.edit().remove("cover_style").putString("portrait_hero", DEFAULT_PORTRAIT).apply()
                return DEFAULT_PORTRAIT
            }
            if (raw == "lounge") return "full" // v0.9.8: the retired Lounge
            return raw.takeIf { it in PORTRAIT_VIEWS } ?: DEFAULT_PORTRAIT
        }
        set(value) = putString("portrait_hero", if (value in PORTRAIT_VIEWS) value else DEFAULT_PORTRAIT)

    /** "Android + Samsung sound": the Android path, with Samsung's own effects welcome (they cannot be read or set). */
    var samsungEffects: Boolean
        get() = sp.getBoolean("samsung_effects", false)
        set(value) = putBoolean("samsung_effects", value)

    /** The one-time "Android + Samsung sound" card was shown. */
    var samsungCardSeen: Boolean
        get() = sp.getBoolean("samsung_card_seen", false)
        set(value) = putBoolean("samsung_card_seen", value)

    /** The last connect-card choice for one DAC ("VID:PID"): "direct", "android" or "samsung"; "" when none. */
    fun dacChoice(key: String): String = sp.getString("dac_choice_$key", "") ?: ""

    fun setDacChoice(key: String, choice: String) {
        if (key.isBlank()) return
        putString("dac_choice_$key", choice)
    }

    /** v0.9.5 T1: the hidden frame meter (Care, Workshop) and whether the workshop has been found. */
    var frameMeter: Boolean
        get() = sp.getBoolean("frame_meter", false)
        set(value) = putBoolean("frame_meter", value)

    var frameMeterUnlocked: Boolean
        get() = sp.getBoolean("frame_meter_unlocked", false)
        set(value) = putBoolean("frame_meter_unlocked", value)

    /** Look for .m3u/.m3u8/.pls/.xspf files in the music folders when the library syncs. */
    var findPlaylists: Boolean
        get() = sp.getBoolean("find_playlists", true)
        set(value) = putBoolean("find_playlists", value)

    /** The Android path's engine: "studio" (float, HQ resampler; the default) or "classic" (16-bit). */
    var androidEngine: String
        get() = if (sp.getString("android_engine", "studio") == "classic") "classic" else "studio"
        set(value) = putString("android_engine", if (value == "classic") "classic" else "studio")

    /** The one-time Bluetooth codec tip was shown. */
    var btTipSeen: Boolean
        get() = sp.getBoolean("bt_tip_seen", false)
        set(value) = putBoolean("bt_tip_seen", value)

    /** The one-time phone speaker tip (Dolby Atmos, Adapt Sound) was shown. */
    var speakerTipSeen: Boolean
        get() = sp.getBoolean("speaker_tip_seen", false)
        set(value) = putBoolean("speaker_tip_seen", value)

    /** Highest DAC hardware volume Ondelune will set in Direct (fraction of its 60 dB scale). */
    var directCeiling: Float
        get() = sp.getFloat("direct_ceiling", 0.6f)
        set(value) = putFloat("direct_ceiling", value)

    /** v2.6.0 B3: save a backup by itself ~2 minutes after playlists, favourites or EQ change. */
    var autoBackup: Boolean
        get() = sp.getBoolean("auto_backup", true)
        set(value) = putBoolean("auto_backup", value)

    /** v2.6.0 B3: also save one on a schedule: 0 = off, 6, 24 or 168 hours. */
    // 2.16.0: the default follows the switch (daily while automatic backup is on), as the backup screen sets it.
    var backupEveryHours: Int
        get() = sp.getInt("backup_every_hours", if (autoBackup) 24 else 0)
        set(value) = putInt("backup_every_hours", value)

    /** v2.5.2: the shared backup folder the listener chose once (a document tree URI, e.g. /Backups); "" = none. */
    var backupTree: String
        get() = sp.getString("backup_tree", "") ?: ""
        set(value) = putString("backup_tree", value)

    /** The first-run setup step the listener reached (resumes there). */
    var onboardStep: String
        get() = sp.getString("onboard_step", "") ?: ""
        set(value) = putString("onboard_step", value)

    /** One-time reset of the chime answers for the v0.4.1 decoder change. */
    var directReset041: Boolean
        get() = sp.getBoolean("direct_reset_041", false)
        set(value) = putBoolean("direct_reset_041", value)

    /** DAC formats that passed the safe-start chime: "VID:PID:alt:bits/subslot". */
    var directTrusted: Set<String>
        get() = getSet("direct_trusted")
        set(value) = putSet("direct_trusted", value)

    /** DAC formats the user reported as noise or silence; never tried again. */
    var directBad: Set<String>
        get() = getSet("direct_bad")
        set(value) = putSet("direct_bad", value)

    /** The playlist, smart list or album the queue came from, as JSON; empty when playing from the library. */
    var playContext: String
        get() = sp.getString("play_context", "") ?: ""
        set(value) = putString("play_context", value)

    var introSeen: Boolean
        get() = sp.getBoolean("intro_seen", false)
        set(value) = putBoolean("intro_seen", value)

    var onboardingDone: Boolean
        get() = sp.getBoolean("onboarding_done", false)
        set(value) = putBoolean("onboarding_done", value)

    /** "all" for the whole phone, "folders" for chosen folders only. */
    var sourceMode: String
        get() = sp.getString("source_mode", "all") ?: "all"
        set(value) = putString("source_mode", value)

    var chosenFolders: Set<String>
        get() = getSet("chosen_folders")
        set(value) = putSet("chosen_folders", value)

    var excludedFolders: Set<String>
        get() = getSet("excluded_folders")
        set(value) = putSet("excluded_folders", value)

    /** Persisted SAF tree URIs, used to read sidecar lyrics and folder art. */
    var treeUris: Set<String>
        get() = getSet("tree_uris")
        set(value) = putSet("tree_uris", value)

    var minTrackSec: Int
        get() = sp.getInt("min_track_sec", 10)
        set(value) = putInt("min_track_sec", value)

    var fadeSec: Int
        get() = sp.getInt("fade_sec", 0)
        set(value) = putInt("fade_sec", value)

    /** 2.15.0 RG: volume levelling from ReplayGain tags (Android path only): "off" (the default), "track" or "album". */
    var levelling: String
        get() = when (sp.getString("levelling", "off")) {
            "track" -> "track"
            "album" -> "album"
            else -> "off"
        }
        set(value) = putString("levelling", if (value == "track" || value == "album") value else "off")

    var tilt: Boolean
        get() = sp.getBoolean("tilt", true)
        set(value) = putBoolean("tilt", value)

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(value) = putBoolean("haptics", value)

    var sounds: Boolean
        get() = sp.getBoolean("sounds", true)
        set(value) = putBoolean("sounds", value)

    var soundVolume: Float
        get() = sp.getFloat("sound_volume", 0.25f)
        set(value) = putFloat("sound_volume", value)

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_screen_on", false)
        set(value) = putBoolean("keep_screen_on", value)

    var coverTitleScale: Float
        get() = sp.getFloat("cover_title_scale", 1f)
        set(value) = putFloat("cover_title_scale", value)

    var lyricsOnline: Boolean
        get() = sp.getBoolean("lyrics_online", true)
        set(value) = putBoolean("lyrics_online", value)

    var preferLrc: Boolean
        get() = sp.getBoolean("prefer_lrc", true)
        set(value) = putBoolean("prefer_lrc", value)

    var lampWarmth: Int
        get() = sp.getInt("lamp_warmth", 0)
        set(value) = putInt("lamp_warmth", value)

    // ---------- v0.7 (Engineer B) ----------

    /** "Room follows the clock": the room's lighting follows the local time of day. */
    var dayLight: Boolean
        get() = sp.getBoolean("day_light", true)
        set(value) = putBoolean("day_light", value)

    /** Hidden test override for the time-of-day phase: -1 = follow the clock, 0..4 = morning, day, golden, evening, late. */
    var dayLightPreview: Int
        get() = sp.getInt("day_light_preview", -1).coerceIn(-1, 4)
        set(value) = putInt("day_light_preview", value.coerceIn(-1, 4))

    /** v2.0: the rooms' gentle movements (water, fog, city lights, flames); on by default, also in battery saver. */
    var ambientMotion: Boolean
        get() = sp.getBoolean("ambient_motion", true)
        set(value) = putBoolean("ambient_motion", value)

    /** v2.2.0: the lock screen and Now Bar show the album pressed as a record (its cover as the label); on by default. */
    /** v2.2.0 Hall of Records: the discs already announced ("albumId:TIER"), and whether the first count was taken. */
    var hallSeen: Set<String>
        get() = getSet("hall_seen")
        set(value) = putSet("hall_seen", value)

    var hallInit: Boolean
        get() = sp.getBoolean("hall_init", false)
        set(value) = putBoolean("hall_init", value)

    /** v2.2.0 The Monday Selection: the week it was chosen for (its Monday 06:00), its albums, last week's albums. */
    var mondayWeek: Long
        get() = sp.getLong("monday_week", 0L)
        set(value) = sp.edit().putLong("monday_week", value).apply()

    var mondayIds: String
        get() = sp.getString("monday_ids", "") ?: ""
        set(value) = sp.edit().putString("monday_ids", value).apply()

    var mondayPrev: String
        get() = sp.getString("monday_prev", "") ?: ""
        set(value) = sp.edit().putString("monday_prev", value).apply()

    /** The week whose selection was opened (the crate's crescent shows until then). */
    var mondayOpened: Long
        get() = sp.getLong("monday_opened", 0L)
        set(value) = sp.edit().putLong("monday_opened", value).apply()

    var lockRecord: Boolean
        get() = sp.getBoolean("lock_record", true)
        set(value) = putBoolean("lock_record", value)

    /** v2.0: a time of day held regardless of the clock: -1 = follow the clock, 1 = day, 2 = dusk, 4 = night. */
    var dayLightLock: Int
        get() {
            // 2.0.1: the 2.0 lamp held a time of day on every tap; give the room back to the clock once.
            if (!sp.getBoolean("lamp_201_reset", false)) {
                sp.edit().putBoolean("lamp_201_reset", true).putInt("day_light_lock", -1).apply()
                return -1
            }
            return sp.getInt("day_light_lock", -1).let { if (it == 1 || it == 2 || it == 4) it else -1 }
        }
        set(value) = putInt("day_light_lock", if (value == 1 || value == 2 || value == 4) value else -1)

    // ---------- end v0.7 (B) ----------

    // ---------- v0.7 (Engineer A) ----------

    /** Ids of playlists that came from a playlist file (an import or a file found in the music folders): the wall's "Imported" section. */
    var importedPlaylists: Set<String>
        get() = getSet("imported_playlists")
        set(value) = putSet("imported_playlists", value)

    // ---------- end v0.7 (A) ----------

    // ---------- v0.8 ----------

    /** How the music is browsed (the record box): "room" (each room's own), "cards", "crate" or "wall". */
    val BROWSE_STYLES = listOf("room", "cards", "crate", "wall")

    /** v2.9.0 C7: how Settings is shown: "cards" (the carousel), "list" (one page) or "console" (Signature rooms only). */
    val SETTINGS_STYLES = listOf("cards", "list", "console")
    var settingsStyle: String
        get() = (sp.getString("settings_style", "cards") ?: "cards").takeIf { it in SETTINGS_STYLES } ?: "cards"
        set(value) = putString("settings_style", if (value in SETTINGS_STYLES) value else "cards")
    val BROWSE_LABELS = listOf("Room's choice", "Music cards", "Record crate", "The wall")

    /** One of [BROWSE_STYLES]; saved in the backup with every other preference. */
    var browseStyle: String
        get() = (sp.getString("browse_style", "room") ?: "room").takeIf { it in BROWSE_STYLES } ?: "room"
        set(value) = putString("browse_style", if (value in BROWSE_STYLES) value else "room")

    // ---------- end v0.8 ----------

    /** 2.16.0: the crate tab the record box opens on ("home"); one of [CRATE_TABS], anything else reads as "ALBUMS". */
    val CRATE_TABS = listOf("RECENT", "ARTISTS", "ALBUMS", "PLAYLISTS", "SONGS", "GENRES", "FOLDERS", "SMART")
    var crateDefault: String
        get() = (sp.getString("crate_default", "ALBUMS") ?: "ALBUMS").takeIf { it in CRATE_TABS } ?: "ALBUMS"
        set(value) = putString("crate_default", if (value in CRATE_TABS) value else "ALBUMS")

    // ---------- v0.9 B: The Ondelune Year and the next-track slip ----------

    /** The name pressed on the Ondelune Year's label ("Pressed for <name> · 2026"); edited in Settings › Listening. v2.8.0: no default name (blank = "you"). */
    var listenerName: String
        get() = (sp.getString("listener_name", "") ?: "").trim()
        set(value) = putString("listener_name", value.trim().take(40))

    /** The small paper note on the table naming the next track ("Next · …"). */
    var nowSlip: Boolean
        get() = sp.getBoolean("now_slip", true)
        set(value) = putBoolean("now_slip", value)

    // ---------- end v0.9 B ----------

    /** Everything in the preferences file, for backups. */
    fun exportJson(): JSONObject {
        val o = JSONObject()
        for ((key, value) in sp.all) {
            when (value) {
                is Boolean -> o.put(key, JSONObject().put("t", "b").put("v", value))
                is Int -> o.put(key, JSONObject().put("t", "i").put("v", value))
                is Long -> o.put(key, JSONObject().put("t", "l").put("v", value))
                is Float -> o.put(key, JSONObject().put("t", "f").put("v", value.toDouble()))
                is String -> o.put(key, JSONObject().put("t", "s").put("v", value))
                is Set<*> -> {
                    val arr = JSONArray()
                    value.forEach { if (it is String) arr.put(it) }
                    o.put(key, JSONObject().put("t", "set").put("v", arr))
                }
            }
        }
        // v0.8: the browse style is always written, even while it is still the default.
        if (!o.has("browse_style")) o.put("browse_style", JSONObject().put("t", "s").put("v", browseStyle))
        return o
    }

    private val MERGED_SETS = setOf("hall_seen", "eggs_found", "egg_gold_ids", "imported_playlists", "direct_bad", "direct_trusted")

    fun importJson(o: JSONObject) {
        val e = sp.edit()
        val current = sp.all
        val keys = o.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            // v2.5.2: the backup folder belongs to this install (its permission); a restore never replaces it.
            if (key == "backup_tree") continue
            // v2.11.0 F4: setup's own state stays with this install, so a restore during first-time setup keeps setup
            // on screen (it then asks where the music lives on this phone).
            if (key == "onboarding_done" || key == "onboard_step") continue
            // 2.16.0: the queue's "playing from" belongs to the queue files, which a backup does not carry.
            if (key == "play_context") continue
            val item = o.optJSONObject(key) ?: continue
            // v2.2.0 final3: a value whose type differs from the stored one would make every typed getter throw
            // ClassCastException (crash on each launch); skip it, and skip NaN/Infinity floats.
            val existing = current[key]
            when (item.optString("t")) {
                "b" -> if (existing == null || existing is Boolean) e.putBoolean(key, item.optBoolean("v"))
                "i" -> if (existing == null || existing is Int) e.putInt(key, item.optInt("v"))
                "l" -> if (existing == null || existing is Long) e.putLong(key, item.optLong("v"))
                "f" -> {
                    val f = item.optDouble("v").toFloat()
                    if ((existing == null || existing is Float) && !f.isNaN() && !f.isInfinite()) e.putFloat(key, f)
                }
                "s" -> if (existing == null || existing is String) e.putString(key, item.optString("v"))
                "set" -> if (existing == null || existing is Set<*>) {
                    val arr = item.optJSONArray("v") ?: JSONArray()
                    val set = HashSet<String>()
                    for (i in 0 until arr.length()) set += arr.optString(i)
                    // 2.16.0: record-keeping sets are joined, never shrunk (awards not re-announced, eggs and imported
                    // playlists kept, a DAC format reported bad never tried again).
                    if (key in MERGED_SETS) (existing as? Set<*>)?.forEach { if (it is String) set += it }
                    if (key == "eggs_found") {
                        // "id=foundAt": one entry per egg, the first find kept.
                        val first = HashMap<String, String>()
                        for (v in set) {
                            val id = v.substringBefore('=')
                            val old = first[id]
                            if (old == null || (v.substringAfter('=').toLongOrNull() ?: Long.MAX_VALUE) < (old.substringAfter('=').toLongOrNull() ?: Long.MAX_VALUE)) first[id] = v
                        }
                        set.clear()
                        set += first.values
                    }
                    e.putStringSet(key, set)
                }
            }
        }
        e.apply()
        bump()
    }
}
