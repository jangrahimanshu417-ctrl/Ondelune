package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * v2.9.0 C7: the List style of Settings. Every section on one paper page that scrolls, with an index of the
 * sections at the top (tap one to glide to it). The rows are the same composables the Cards pages use.
 */

@Composable
internal fun SettingsListPage(state: AppState, prefsVersion: Int, look: SettingsLook, pageW: Dp) {
    val ui = state.ui
    val view = LocalView.current
    val skin = LocalSkin.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val sections = SettingsSection.entries
    // Where each section's title sits in the scrolling column (content coordinates, so independent of the scroll).
    val tops = remember(sections.size) { FloatArray(sections.size) } // 2.15.0: re-sized if the sections ever change
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .width(pageW)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(vertical = 8.dp)
                .paperPage(look)
                .clip(RoundedCornerShape(10.dp))
                .padding(top = 16.dp, bottom = 10.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { ui.rearOpen = false }
                Spacer(Modifier.weight(1f))
                Text("Settings", color = look.ink, fontFamily = skin.display, fontSize = 32.sp, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(18.dp)) // balances the back glyph so the title stays centred
            }
            Hairline(look.gold.copy(alpha = 0.8f), Modifier.padding(horizontal = 40.dp, vertical = 6.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (e in sections) {
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .tap {
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                scope.launch { scroll.animateScrollTo(tops[e.ordinal].roundToInt().coerceAtLeast(0)) }
                            }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        SmallCaps(e.title, look.inkDim, size = 9.sp, spacing = 1.4.sp)
                    }
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .padding(horizontal = 24.dp),
            ) {
                for (e in sections) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { tops[e.ordinal] = it.positionInParent().y }
                            .padding(top = if (e.ordinal == 0) 6.dp else 34.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CardIcon(e, look, Modifier.size(26.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(e.title, color = look.ink, fontFamily = skin.display, fontSize = 26.sp, maxLines = 1)
                    }
                    Hairline(look.gold.copy(alpha = 0.8f))
                    SettingsSectionContent(e, state, prefsVersion)
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

/** The settings paper: the card stock, a soft shadow and the two gold rules, as on the Cards pages. */
private fun Modifier.paperPage(look: SettingsLook): Modifier = this.drawWithCache {
    val s1 = Stroke(1.dp.toPx())
    val s2 = Stroke(0.6.dp.toPx())
    val i1 = 7.dp.toPx()
    val i2 = 10.dp.toPx()
    val rad = CornerRadius(10.dp.toPx())
    val hair = CornerRadius(2.dp.toPx())
    val bg = Brush.verticalGradient(listOf(look.stockHi, look.stock, look.stockLo))
    val shadow = Color.Black.copy(alpha = 0.12f)
    val rule1 = look.gold.copy(alpha = 0.85f)
    val rule2 = look.gold.copy(alpha = 0.5f)
    onDrawBehind {
        val w = size.width
        val h = size.height
        for (k in 1..3) {
            drawRoundRect(shadow, Offset(-k * 2f, k * 3f), Size(w + k * 4f, h + k * 2f), rad)
        }
        drawRoundRect(bg, cornerRadius = rad)
        drawRoundRect(rule1, Offset(i1, i1), Size(w - 2 * i1, h - 2 * i1), hair, style = s1)
        drawRect(rule2, Offset(i2, i2), Size(w - 2 * i2, h - 2 * i2), style = s2)
    }
}
