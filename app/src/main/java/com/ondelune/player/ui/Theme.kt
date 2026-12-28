package com.ondelune.player.ui

import android.content.Context
import android.graphics.Typeface
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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

    /**
     * The same skin for the app's dark glass surfaces (crate, menus, dialogs, sheets, rear panel, Look mode):
     * text, dim text and accents come from the optional panel colours, so light-palette skins stay readable.
     */
    val forPanels: SkinUi by lazy {
        val p = spec.palette
        val lightAccent = if (p.accentBright.luminance() >= p.accent.luminance()) p.accentBright else p.accent
        val sheetAccent = p.sheetAccent
        // Keep the skin's own accent where it already reads well on dark glass.
        val accent = if (p.panelAccent != null || p.accent.luminance() < 0.22f) sheetAccent else p.accent
        val bright = if (sheetAccent.luminance() >= lightAccent.luminance()) sheetAccent else lightAccent
        val panelPalette = p.copy(text = p.sheetText, textDim = p.sheetTextDim, accent = accent, accentBright = bright)
        if (panelPalette == p) this else SkinUi(spec.copy(palette = panelPalette), displayTf, displayItalicTf, bodyTf, handTf)
    }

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
    val fontsVersion by SkinStore.fontsVersion.collectAsState()
    return remember(spec, fontsVersion) { SkinUi.load(context, spec) }
}

/** Provides [SkinUi.forPanels] to everything drawn on dark glass inside [content]. */
@Composable
fun PanelTheme(content: @Composable () -> Unit) {
    val panel = LocalSkin.current.forPanels
    CompositionLocalProvider(LocalSkin provides panel, LocalContentColor provides panel.text, content = content)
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
