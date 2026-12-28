package com.ondelune.player.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.ondelune.player.Prefs

/** Small mechanical sounds, played through SoundPool and never while Ondelune Direct is active. */
object SoundFx {
    enum class Kind(val file: String) {
        DROP("drop"),
        LIFT("lift"),
        CUE("cue"),
        CLICK("click"),
        LAMP("lamp"),
        SLIDE("slide"),
    }

    val SETS = listOf("glass", "studio", "wood", "club", "brass")

    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private var signatureId = 0

    @Volatile
    var set: String = "glass"

    @Volatile
    var skinVolume: Float = 0.25f

    @SuppressLint("DiscouragedApi")
    fun init(context: Context) {
        if (pool != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val p = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build()
        pool = p
        val res = context.resources
        val pkg = context.packageName
        for (s in SETS) {
            for (k in Kind.entries) {
                val name = "sfx_${s}_${k.file}"
                val resId = res.getIdentifier(name, "raw", pkg)
                if (resId != 0) ids[name] = p.load(context, resId, 1)
            }
        }
        val sig = res.getIdentifier("signature", "raw", pkg)
        if (sig != 0) signatureId = p.load(context, sig, 1)
    }

    /** [gain] (v2.9.0 C9) scales this one sound, e.g. the console dial's clicks; 1 = the usual level. */
    fun play(kind: Kind, rate: Float = 1f, gain: Float = 1f) {
        if (!Prefs.sounds) return
        if (directActive()) return
        val p = pool ?: return
        val id = ids["sfx_${set}_${kind.file}"] ?: ids["sfx_glass_${kind.file}"] ?: return
        val v = (Prefs.soundVolume * (skinVolume / 0.25f) * gain.coerceIn(0f, 2f)).coerceIn(0f, 1f)
        if (v <= 0f) return
        p.play(id, v, v, 1, 0, rate.coerceIn(0.5f, 2f))
    }

    // v1.0.0: the Recap press's thunk and steam hiss (res/raw recap_press_thunk / recap_steam_hiss).
    private var thunkId = 0
    private var hissId = 0

    @SuppressLint("DiscouragedApi")
    fun loadRecap(context: Context) {
        init(context)
        val p = pool ?: return
        val res = context.resources
        val pkg = context.packageName
        if (thunkId == 0) {
            val r = res.getIdentifier("recap_press_thunk", "raw", pkg)
            if (r != 0) thunkId = p.load(context, r, 1)
        }
        if (hissId == 0) {
            val r = res.getIdentifier("recap_steam_hiss", "raw", pkg)
            if (r != 0) hissId = p.load(context, r, 1)
        }
    }

    /** The press landing: a deep thunk and the steam's hiss, at the UI sound volume (never during Direct). */
    fun playPress() {
        if (!Prefs.sounds) return
        if (directActive()) return
        val p = pool ?: return
        val v = (Prefs.soundVolume * 2.2f).coerceIn(0.35f, 1f)
        if (thunkId != 0) p.play(thunkId, v, v, 2, 0, 1f)
        if (hissId != 0) p.play(hissId, v * 0.55f, v * 0.55f, 1, 0, 1f)
    }

    /** While Direct owns (or is about to own) the DAC, UI sounds never play anywhere. */
    private fun directActive(): Boolean = AudioBus.path.value == OutputPath.DIRECT || DirectEngine.isOpen

    /** The music-box signature (the easter egg). Silent while Direct is active, like every UI sound. */
    fun playSignature() {
        if (!Prefs.sounds) return // 2.15.0: "UI sounds off" silences the easter egg too
        if (directActive()) return
        val p = pool ?: return
        if (signatureId != 0) p.play(signatureId, 0.7f, 0.7f, 2, 0, 1f)
    }
}
