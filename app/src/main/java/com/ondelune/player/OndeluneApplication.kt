package com.ondelune.player

import android.app.Application
import com.ondelune.player.audio.AndroidEngine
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
        CrashLog.install(this) // v0.9.5 T5: local-only crash log, chains to the previous handler
        Prefs.init(this)
        // v0.4.1 changed the decoder and the DAC format for 16-bit files, so earlier chime answers are reset
        // once and the safe-start check runs again on the new format.
        if (!Prefs.directReset041) {
            Prefs.directBad = emptySet()
            Prefs.directTrusted = emptySet()
            Prefs.directReset041 = true
        }
        Store.init(this)
        runCatching { com.ondelune.player.history.ListenHistory.init(this) } // v0.9.5 T5: backup reads/merges it
        AudioBus.fadeSec.value = Prefs.fadeSec
        AudioBus.engine.value = if (Prefs.androidEngine == "classic") AndroidEngine.CLASSIC else AndroidEngine.STUDIO
        AudioBus.samsungEffects.value = Prefs.samsungEffects
        AndroidOutput.init(this)
        DirectEngine.init(this)
        runCatching { SkinStore.migrate(this) }
        SkinStore.refresh(this)
        runCatching { SkinStore.fetchFonts(this) } // v2.3.0: the rooms' and the Recap's open-licence typefaces, fetched once
        SoundFx.init(this)
        runCatching { com.ondelune.player.ui.ArmSprites.init(this) } // v2.0: the photographed tonearms
        runCatching { com.ondelune.player.ui.LabelRings.init(this) } // v2.0: the rooms' label rings
        runCatching { MoodScheduler.schedule(this) }
        runCatching { com.ondelune.player.ui.AutoBackup.schedule(this) } // v2.6.0 B3: the listener's backup schedule (off by default)
        runCatching { com.ondelune.player.audio.LibraryAudit.warm(this); com.ondelune.player.audio.LibraryAudit.schedule(this) } // v0.9.5 T11
    }
}
