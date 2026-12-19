package com.ondelune.player.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap

/**
 * v1.0.9 Signature rooms: the lamp stages an evening. The lamp's night ramp ([DeckMotion.night], linear 0..1 over
 * the room's evening duration) first warms the afternoon into dusk, then lights the night:
 * dusk fades in over 0..0.45 and the lit night over 0.40..1, so the sky turns before the lamps come up.
 */
object Evening {
    /** Past halfway the room wears its night palette (light text on the dark night). */
    var nightPalette by mutableStateOf(false)

    fun duskAlpha(n: Float): Float = smooth(n / 0.45f)

    fun nightAlpha(n: Float): Float = smooth((n - 0.40f) / 0.60f)

    /** The panel's lit-night art follows the room's night. */
    fun panelAlpha(n: Float): Float = smooth((n - 0.30f) / 0.65f)

    private fun smooth(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** The current view's dusk plate in a Signature room (same size and registration as its night plate). */
val LocalDuskPlate = compositionLocalOf<ImageBitmap?> { null }

/** v1.0.10: the lower style's per-sleeve tile (day, lit night), e.g. the Taj's arch niches; both null for none. */
val LocalLowerTiles = compositionLocalOf<Pair<ImageBitmap?, ImageBitmap?>> { null to null }

/** The lower panel's lit-night art in a Signature room. */
val LocalLowerNightArt = compositionLocalOf<ImageBitmap?> { null }

/** v2.2.0: the lower panel's dusk art and dusk tile in a Signature room (null: the panel has no dusk of its own). */
val LocalLowerDusk = compositionLocalOf<Pair<ImageBitmap?, ImageBitmap?>> { null to null }

/**
 * v1.0.9: the lower styles a room offers, as (style, label) pairs: a Signature room's own three with its own
 * names, every other room the app's five.
 */
fun lowerChoices(spec: com.ondelune.player.skin.SkinSpec): List<Pair<String, String>> {
    val all = com.ondelune.player.Prefs.LOWER_STYLES.zip(com.ondelune.player.Prefs.LOWER_LABELS)
    val ev = spec.evening ?: return all
    val own = ev.styles.takeIf { it.isNotEmpty() } ?: return all
    return own.map { id -> id to ev.styleName(id, all.firstOrNull { it.first == id }?.second ?: id) }
}
