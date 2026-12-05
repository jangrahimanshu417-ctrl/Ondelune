package com.ondelune.player

import android.content.Context
import android.content.SharedPreferences
import com.ondelune.player.audio.OutputMode

/** Small persistent settings store. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = context.getSharedPreferences("ondelune", Context.MODE_PRIVATE)
    }

    var skinIndex: Int
        get() = sp.getInt("skin", 0)
        set(value) = sp.edit().putInt("skin", value).apply()

    var outputMode: OutputMode
        get() = if (sp.getString("mode", OutputMode.ENHANCED.name) == OutputMode.BIT_PERFECT.name) {
            OutputMode.BIT_PERFECT
        } else {
            OutputMode.ENHANCED
        }
        set(value) = sp.edit().putString("mode", value.name).apply()

    var introSeen: Boolean
        get() = sp.getBoolean("intro_seen", false)
        set(value) = sp.edit().putBoolean("intro_seen", value).apply()
}
