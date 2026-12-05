package com.ondelune.player.ui

import android.content.Context
import android.graphics.Typeface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import com.ondelune.player.skin.SkinSpec
import com.ondelune.player.skin.SkinStore

/** The active skin, resolved for drawing: palette, Compose font families and raw typefaces for canvas text. */
class SkinUi(
    val spec: SkinSpec,
    val displayTf: Typeface?,
    val displayItalicTf: Typeface?,
    val bodyTf: Typeface?,
    val handTf: Typeface?,
) {
    val display: FontFamily = displayTf?.let { FontFamily(it) } ?: FontFamily.Serif
    val displayItalic: FontFamily = displayItalicTf?.let { FontFamily(it) } ?: FontFamily.Serif
    val body: FontFamily = bodyTf?.let { FontFamily(it) } ?: FontFamily.SansSerif
    val hand: FontFamily = handTf?.let { FontFamily(it) } ?: FontFamily.Cursive

    val accent: Color get() = spec.palette.accent
    val accentBright: Color get() = spec.palette.accentBright
    val text: Color get() = spec.palette.text
    val textDim: Color get() = spec.palette.textDim
    val background: Color get() = spec.palette.background
    val glow: Color get() = spec.palette.glow

    val canvasDisplay: Typeface get() = displayTf ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    val canvasDisplayItalic: Typeface get() = displayItalicTf ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    val canvasBody: Typeface get() = bodyTf ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    val canvasHand: Typeface get() = handTf ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)

    companion object {
        val DEFAULT = SkinUi(SkinSpec.MIDNIGHT, null, null, null, null)

        fun load(context: Context, spec: SkinSpec): SkinUi = SkinUi(
            spec = spec,
            displayTf = SkinStore.font(context, spec.fonts.display, 400),
            displayItalicTf = SkinStore.font(context, spec.fonts.displayItalic, 400),
            bodyTf = SkinStore.font(context, spec.fonts.body, 400),
            handTf = SkinStore.font(context, "Caveat.ttf", 500),
        )
    }
}

val LocalSkin = staticCompositionLocalOf { SkinUi.DEFAULT }

@Composable
fun rememberSkinUi(spec: SkinSpec): SkinUi {
    val context = LocalContext.current
    return remember(spec) { SkinUi.load(context, spec) }
}

@Composable
fun OndeluneTheme(skin: SkinUi, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSkin provides skin) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = skin.accent,
                background = skin.background,
                surface = Color(0xFF10131C),
                onPrimary = Color(0xFF14100A),
                onBackground = skin.text,
                onSurface = skin.text,
            ),
            content = content,
        )
    }
}
