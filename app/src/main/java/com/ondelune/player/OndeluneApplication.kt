package com.ondelune.player

import android.app.Application
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.mood.MoodScheduler
import com.ondelune.player.skin.SkinStore
import com.ondelune.player.store.Store

class OndeluneApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Store.init(this)
        AudioBus.setMode(Prefs.outputMode)
        AudioBus.hiResFloat.value = Prefs.hiResFloat
        AudioBus.fadeSec.value = Prefs.fadeSec
        runCatching { SkinStore.migrate(this) }
        SkinStore.refresh(this)
        SoundFx.init(this)
        runCatching { MoodScheduler.schedule(this) }
    }
}
