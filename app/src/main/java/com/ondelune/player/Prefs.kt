package com.ondelune.player

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Small persistent settings store. Every write bumps [version] so the interface can recompose. */
object Prefs {
    private lateinit var sp: SharedPreferences

    val LOWER_STYLES = listOf("shelf", "crate", "tabletop", "glass")
    val COVER_STYLES = listOf("record", "sleeve", "tonearm", "liner")
    val RECORD_CHANGES = listOf("butler", "sleeve", "changer", "dissolve")

    /** Skins that no longer exist; a saved choice falls back to Midnight. */
    val RETIRED_SKINS = setOf("walnut")

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("ondelune", Context.MODE_PRIVATE)
    }

    private fun bump() {
        _version.value = _version.value + 1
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

    var skinId: String
        get() {
            val v = sp.getString("skin_id", "midnight") ?: "midnight"
            // v0.3: the DJ skin was replaced by Studio. v0.4: Walnut was retired; it falls back to Midnight.
            if (v == "dj") {
                sp.edit().putString("skin_id", "studio").apply()
                return "studio"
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
                value == "dj" -> "studio"
                value in RETIRED_SKINS -> "midnight"
                else -> value
            },
        )

    /** Lower panel on the unfolded screen: "shelf", "crate", "tabletop" or "glass". */
    var lowerStyle: String
        get() = (sp.getString("lower_style", "shelf") ?: "shelf").takeIf { it in LOWER_STYLES } ?: "shelf"
        set(value) = putString("lower_style", if (value in LOWER_STYLES) value else "shelf")

    /** Cover-screen layout: "record", "sleeve", "tonearm" or "liner". */
    var coverStyle: String
        get() = (sp.getString("cover_style", "sleeve") ?: "sleeve").takeIf { it in COVER_STYLES } ?: "sleeve"
        set(value) = putString("cover_style", if (value in COVER_STYLES) value else "sleeve")

    /** Look for .m3u/.m3u8/.pls/.xspf files in the music folders when the library syncs. */
    var findPlaylists: Boolean
        get() = sp.getBoolean("find_playlists", true)
        set(value) = putBoolean("find_playlists", value)

    /** How the record changes on the unfolded deck: "butler", "sleeve", "changer" or "dissolve". */
    var recordChange: String
        get() = (sp.getString("record_change", "butler") ?: "butler").takeIf { it in RECORD_CHANGES } ?: "butler"
        set(value) = putString("record_change", if (value in RECORD_CHANGES) value else "butler")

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
        return o
    }

    fun importJson(o: JSONObject) {
        val e = sp.edit()
        val keys = o.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val item = o.optJSONObject(key) ?: continue
            when (item.optString("t")) {
                "b" -> e.putBoolean(key, item.optBoolean("v"))
                "i" -> e.putInt(key, item.optInt("v"))
                "l" -> e.putLong(key, item.optLong("v"))
                "f" -> e.putFloat(key, item.optDouble("v").toFloat())
                "s" -> e.putString(key, item.optString("v"))
                "set" -> {
                    val arr = item.optJSONArray("v") ?: JSONArray()
                    val set = HashSet<String>()
                    for (i in 0 until arr.length()) set += arr.optString(i)
                    e.putStringSet(key, set)
                }
            }
        }
        e.apply()
        bump()
    }
}
