package com.ondelune.player

import android.app.Application
import com.ondelune.player.audio.AndroidOutput
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.mood.MoodScheduler
import com.ondelune.player.skin.SkinStore
import com.ondelune.player.store.Store

class OndeluneApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Store.init(this)
        AudioBus.fadeSec.value = Prefs.fadeSec
        AndroidOutput.init(this)
        DirectEngine.init(this)
        runCatching { SkinStore.migrate(this) }
        SkinStore.refresh(this)
        SoundFx.init(this)
        runCatching { MoodScheduler.schedule(this) }
    }
}
