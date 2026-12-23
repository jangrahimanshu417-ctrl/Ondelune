package com.ondelune.player.ui

import android.content.Context
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants

/**
 * Ondelune's own haptics (v0.6.1).
 *
 * View.performHapticFeedback() is mapped by each phone maker, and on One UI the subtle constants Ondelune uses
 * (CLOCK_TICK, CONTEXT_CLICK) often produce nothing at all. Ondelune therefore plays its ticks and clicks itself
 * through the vibrator, using the crisp composition primitives where the motor supports them and the system's
 * predefined tick and click effects otherwise. They follow the phone's touch-vibration strength
 * (Settings > Sounds and vibration > Vibration intensity > Touch interaction).
 */
object Haptics {
    @Volatile private var vibrator: Vibrator? = null
    @Volatile private var lastTickAt = 0L
    private val supported = HashMap<Int, Boolean>()

    private val touch: VibrationAttributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)

    private fun vib(context: Context): Vibrator? {
        vibrator?.let { return it }
        val v = runCatching {
            context.applicationContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        }.getOrNull()
        vibrator = v
        return v
    }

    private fun primitiveSupported(v: Vibrator, primitive: Int): Boolean = synchronized(supported) {
        supported.getOrPut(primitive) { runCatching { v.areAllPrimitivesSupported(primitive) }.getOrDefault(false) }
    }

    fun play(context: Context, kind: Int) {
        val v = vib(context) ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        val isTick = kind == HapticFeedbackConstants.CLOCK_TICK || kind == HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        val now = SystemClock.uptimeMillis()
        if (isTick) {
            // Detents during a fast drag would otherwise blur into a buzz.
            if (now - lastTickAt < 22L) return
            lastTickAt = now
        }
        val primitive: Int
        val scale: Float
        val fallback: Int
        when (kind) {
            HapticFeedbackConstants.CONFIRM -> {
                primitive = VibrationEffect.Composition.PRIMITIVE_CLICK; scale = 0.75f; fallback = VibrationEffect.EFFECT_CLICK
            }
            HapticFeedbackConstants.LONG_PRESS, HapticFeedbackConstants.GESTURE_START -> {
                primitive = VibrationEffect.Composition.PRIMITIVE_THUD; scale = 0.6f; fallback = VibrationEffect.EFFECT_HEAVY_CLICK
            }
            HapticFeedbackConstants.REJECT -> {
                primitive = VibrationEffect.Composition.PRIMITIVE_LOW_TICK; scale = 1f; fallback = VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            HapticFeedbackConstants.CONTEXT_CLICK, HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.KEYBOARD_TAP -> {
                primitive = VibrationEffect.Composition.PRIMITIVE_CLICK; scale = 0.5f; fallback = VibrationEffect.EFFECT_CLICK
            }
            else -> {
                primitive = VibrationEffect.Composition.PRIMITIVE_TICK; scale = 0.6f; fallback = VibrationEffect.EFFECT_TICK
            }
        }
        runCatching {
            val effect: VibrationEffect = if (primitiveSupported(v, primitive)) {
                VibrationEffect.startComposition().addPrimitive(primitive, scale).compose()
            } else {
                VibrationEffect.createPredefined(fallback)
            }
            v.vibrate(effect, touch)
        }
    }

    /** v2.9.0 C9: the feels of the console dial. */
    enum class DialFeel { KNURL, DETENT, CLUNK, BUMP }

    @Volatile private var lastKnurlAt = 0L

    /**
     * v2.9.0 C9: the console dial. KNURL: the faint grain of the knurled ring between sections (skipped where the
     * motor has no crisp primitive, so it never turns into a buzz). DETENT: the firm click of a section. CLUNK: the
     * knob bottoming out on a press-and-hold. BUMP: the end stop. [strength] 0-2 comes from the room's console block.
     */
    fun dial(context: Context, feel: DialFeel, strength: Float = 1f) {
        if (!com.ondelune.player.Prefs.haptics) return
        val v = vib(context) ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        val s = strength.coerceIn(0f, 2f)
        if (s <= 0f) return
        if (feel == DialFeel.KNURL) {
            val now = SystemClock.uptimeMillis()
            if (now - lastKnurlAt < 16L) return
            lastKnurlAt = now
        }
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        val low = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        runCatching {
            val effect: VibrationEffect? = when (feel) {
                DialFeel.KNURL ->
                    if (primitiveSupported(v, tick)) VibrationEffect.startComposition().addPrimitive(tick, (0.16f * s).coerceIn(0.02f, 1f)).compose() else null
                DialFeel.DETENT ->
                    if (primitiveSupported(v, click)) VibrationEffect.startComposition().addPrimitive(click, (0.5f * s).coerceIn(0.05f, 1f)).compose()
                    else VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                DialFeel.CLUNK ->
                    if (primitiveSupported(v, thud) && primitiveSupported(v, low)) {
                        VibrationEffect.startComposition()
                            .addPrimitive(thud, (0.85f * s).coerceIn(0.1f, 1f))
                            .addPrimitive(low, (0.5f * s).coerceIn(0.05f, 1f), 55)
                            .compose()
                    } else {
                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                    }
                DialFeel.BUMP ->
                    if (primitiveSupported(v, low)) VibrationEffect.startComposition().addPrimitive(low, (0.8f * s).coerceIn(0.05f, 1f)).compose()
                    else VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            }
            if (effect != null) v.vibrate(effect, touch)
        }
    }

    /** v1.0.0: the Recap press landing: a heavy thud, then a softer settle (a heavy click where primitives are missing). */
    fun pressThud(context: Context) {
        if (!com.ondelune.player.Prefs.haptics) return
        val v = vib(context) ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        runCatching {
            val thud = VibrationEffect.Composition.PRIMITIVE_THUD
            val low = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
            val effect: VibrationEffect = if (primitiveSupported(v, thud) && primitiveSupported(v, low)) {
                VibrationEffect.startComposition()
                    .addPrimitive(thud, 1f)
                    .addPrimitive(low, 0.7f, 70)
                    .addPrimitive(low, 0.35f, 90)
                    .compose()
            } else {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            }
            v.vibrate(effect, touch)
        }
    }
}
