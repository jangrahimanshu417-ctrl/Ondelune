package com.ondelune.player.store

import org.json.JSONArray
import org.json.JSONObject

data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<Long>,
    val coverPath: String?,
    val createdAt: Long,
) {
    fun toJson(): JSONObject {
        val ids = JSONArray()
        trackIds.forEach { ids.put(it) }
        return JSONObject()
            .put("id", id).put("name", name).put("tracks", ids)
            .put("cover", coverPath ?: JSONObject.NULL).put("createdAt", createdAt)
    }

    companion object {
        fun fromJson(o: JSONObject): Playlist {
            val arr = o.optJSONArray("tracks") ?: JSONArray()
            val ids = ArrayList<Long>(arr.length())
            for (i in 0 until arr.length()) ids += arr.optLong(i)
            val cover = if (o.isNull("cover")) null else o.optString("cover").takeIf { it.isNotBlank() }
            return Playlist(
                id = o.optString("id"),
                name = o.optString("name", "Playlist"),
                trackIds = ids,
                coverPath = cover,
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            )
        }
    }
}

data class TrackStats(
    val playCount: Int = 0,
    val lastPlayed: Long = 0L,
    val skipCount: Int = 0,
    val completed: Int = 0,
    val replays: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("p", playCount).put("l", lastPlayed).put("s", skipCount).put("c", completed).put("r", replays)

    companion object {
        val NONE = TrackStats()

        fun fromJson(o: JSONObject) = TrackStats(
            playCount = o.optInt("p"),
            lastPlayed = o.optLong("l"),
            skipCount = o.optInt("s"),
            completed = o.optInt("c"),
            replays = o.optInt("r"),
        )
    }
}

/** Audio features measured by the mood worker. */
data class MoodFeatures(
    val rmsDb: Float,
    val crestDb: Float,
    val dynamics: Float,
    val centroidHz: Float,
    val tempo: Float,
    val tempoConfidence: Float,
    val percussive: Float,
    val failed: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("rms", rmsDb.toDouble()).put("crest", crestDb.toDouble()).put("dyn", dynamics.toDouble())
        .put("cen", centroidHz.toDouble()).put("bpm", tempo.toDouble()).put("conf", tempoConfidence.toDouble())
        .put("perc", percussive.toDouble()).put("fail", failed)

    companion object {
        val FAILED = MoodFeatures(0f, 0f, 0f, 0f, 0f, 0f, 0f, failed = true)

        fun fromJson(o: JSONObject) = MoodFeatures(
            rmsDb = o.optDouble("rms", -20.0).toFloat(),
            crestDb = o.optDouble("crest", 12.0).toFloat(),
            dynamics = o.optDouble("dyn", 3.0).toFloat(),
            centroidHz = o.optDouble("cen", 1500.0).toFloat(),
            tempo = o.optDouble("bpm", 0.0).toFloat(),
            tempoConfidence = o.optDouble("conf", 0.0).toFloat(),
            percussive = o.optDouble("perc", 0.0).toFloat(),
            failed = o.optBoolean("fail", false),
        )
    }
}
