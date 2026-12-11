package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick as semanticsClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs

/*
 * v0.9 A — the Settings coin: a small, quiet way into the settings from every main view (all portrait views and
 * the unfolded room). A coin-sized round button with a thin brass rim in the room's accent, dark inside, three
 * short faders with their knobs at different heights, and a tiny "Settings" caption beneath. Holding the
 * wordmark still opens the settings too.
 */

/** The coin itself (about 34 dp) with its 9 sp caption, inside a touch target of at least 48 dp. */
@Composable
fun SettingsCoin(accent: Color, onClick: () -> Unit, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val cb by rememberUpdatedState(onClick)
    val longCb by rememberUpdatedState(onLongPress)
    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 90 else 220), label = "coinPress")
    val bright = remember(accent) { lerp(accent, Color.White, 0.28f) }
    Column(
        modifier
            .widthIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "Settings"
                role = Role.Button
                semanticsClick(label = "Open settings") {
                    cb()
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        cb()
                    },
                    // v0.9.5 T8: holding the coin opens the secret Liner notes (when the caller asks for it).
                    onLongPress = {
                        val lp = longCb
                        if (lp != null) {
                            view.haptic(HapticFeedbackConstants.LONG_PRESS)
                            lp()
                        }
                    },
                )
            }
            .padding(horizontal = 7.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(
            Modifier
                .size(34.dp)
                .graphicsLayer {
                    val s = 1f - 0.06f * press
                    scaleX = s
                    scaleY = s
                }
                .drawWithCache {
                    val r = size.minDimension / 2f
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val rimW = 1.3.dp.toPx()
                    val rim = Stroke(rimW)
                    val fine = Stroke(0.6.dp.toPx())
                    val brass = Brush.sweepGradient(
                        listOf(bright, accent, accent.shade(0.5f), accent, bright, accent.shade(0.62f), bright),
                        c,
                    )
                    val well = Brush.radialGradient(
                        listOf(Color(0xFF1C1D23), Color(0xFF0C0D10), Color(0xFF050506)),
                        c + Offset(-r * 0.2f, -r * 0.25f),
                        r * 1.1f,
                    )
                    val sheen = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                        c + Offset(-r, -r),
                        c,
                    )
                    // Three short faders, their knobs at different heights.
                    val half = r * 0.40f
                    val xs = floatArrayOf(c.x - r * 0.33f, c.x, c.x + r * 0.33f)
                    val knobs = floatArrayOf(-0.14f, 0.20f, -0.30f)
                    val slot = max1(0.9.dp.toPx())
                    val knobR = 2.3.dp.toPx()
                    val knobRim = Stroke(0.6.dp.toPx())
                    val shadow = Color.Black.copy(alpha = 0.55f)
                    val line = accent.copy(alpha = 0.78f)
                    onDrawBehind {
                        drawCircle(shadow, r, c + Offset(0f, 1.2.dp.toPx()))
                        drawCircle(well, r - rimW * 0.5f, c)
                        drawCircle(sheen, r - rimW, c)
                        drawCircle(brass, r - rimW * 0.5f, c, style = rim)
                        drawCircle(accent.copy(alpha = 0.35f), r - rimW * 2.2f, c, style = fine)
                        for (k in 0 until 3) {
                            val x = xs[k]
                            drawLine(line, Offset(x, c.y - half), Offset(x, c.y + half), slot, StrokeCap.Round)
                            val ky = c.y + knobs[k] * r
                            drawCircle(shadow, knobR, Offset(x, ky + 0.8f))
                            drawCircle(bright, knobR, Offset(x, ky))
                            drawCircle(accent.shade(0.45f), knobR, Offset(x, ky), style = knobRim)
                        }
                    }
                },
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "Settings",
            color = accent.copy(alpha = 0.92f),
            fontFamily = skin.display,
            fontSize = 9.sp,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
    }
}

private fun max1(v: Float): Float = if (v < 1f) 1f else v

/**
 * The coin in the top-right corner of a main view: [top] below the status bar, clear of a display cutout at the
 * side. It hides while the browse screen, Look, the settings, the listening room, the dead-wax egg or the first
 * setup are showing, and in the lamp's night it dims with the room as the wordmark does.
 */
@Composable
fun BoxScope.SettingsCoinCorner(state: AppState, top: Dp, end: Dp = 6.dp) {
    val ui = state.ui
    val motion = state.motion
    val reduce = rememberReduceMotion()
    val prefsVersion by Prefs.version.collectAsState()
    val setupDone = remember(prefsVersion) { Prefs.onboardingDone && Prefs.introSeen }
    val hidden = !setupDone || ui.crateOpen || ui.lookOpen || ui.rearOpen || ui.eggOpen || ui.wallOpen
    val shown by animateFloatAsState(if (hidden) 0f else 1f, tween(if (reduce) 0 else 260), label = "coinShown")
    if (hidden && shown < 0.01f) return
    val dens = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val cutoutEnd = with(dens) { WindowInsets.displayCutout.getRight(this, dir).toDp() }
    SettingsCoin(
        LocalSkin.current.accent,
        onClick = { if (!ui.rearOpen && !ui.lookOpen) ui.rearOpen = true },
        onLongPress = { if (!ui.rearOpen && !ui.lookOpen) com.ondelune.player.eggs.Eggs.linerOpen = true },
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = top, end = end + cutoutEnd)
            .graphicsLayer { alpha = (shown * (1f - 0.3f * motion.dim - motion.eggAlpha * 0.9f)).coerceIn(0f, 1f) },
    )
}

/** How far a top-right glow dot moves left so the coin keeps its corner. */
val COIN_CLEARANCE = 56.dp
