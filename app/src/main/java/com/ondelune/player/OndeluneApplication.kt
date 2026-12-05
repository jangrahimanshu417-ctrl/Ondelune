package com.ondelune.player

import android.app.Application
import com.ondelune.player.audio.AudioBus

class OndeluneApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        AudioBus.setMode(Prefs.outputMode)
    }
}
