package com.ondelune.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs

/*
 * v0.9 B: "The Ondelune Year", a recap of your listening, any time of the year. Since v2.3.0 it is always the plate
 * Recap (RecapPlates.kt): tap the right side for the next scene, the left side for the one before; Back closes.
 * 2.15.0: on the last scene (the print) a tap on its empty space closes too ("Tap to close").
 * Real history plays the year's song softly (RecapPlayer); the demo never plays.
 */

/** Whether The Ondelune Year is open (Settings › Library, or Settings › Care). */
object RecapUi {
    var open by mutableStateOf(false)

    /** v1.0.0: the print scene asks for the tilt sensor (its velvet light follows the phone). */
    var wantsTilt by mutableStateOf(false)
}

private val IVORY = Color(0xFFF2E8D5)
private val IVORY_DIM = Color(0xB3F2E8D5)

@Composable
fun RecapOverlay(state: AppState) {
    val open = RecapUi.open
    val reduce = rememberReduceMotion()
    val fade = remember { Animatable(0f) }
    val opened = remember { booleanArrayOf(false) }
    LaunchedEffect(open) {
        if (open) {
            RecapPlates.resetFailures()
            opened[0] = true
        } else if (opened[0]) {
            // Fades out the Year's song and gives the listener's own queue back, paused.
            RecapPlayer.close(state)
        }
        if (reduce) fade.snapTo(if (open) 1f else 0f) else fade.animateTo(if (open) 1f else 0f, tween(if (open) 480 else 360))
    }
    // v0.9.1: if the activity goes away while the Year is open, its song stops and the queue comes back.
    DisposableEffect(Unit) { onDispose { if (RecapUi.open) { RecapUi.open = false; RecapPlayer.abandon(state) } } }
    val shown by remember { derivedStateOf { fade.value > 0.001f } }
    if (!open && !shown) return
    BackHandler(enabled = open) { RecapUi.open = false }
    Box(
        Modifier
            .fillMaxSize()
            // v2.8.0 C1: Settings stays open underneath, so the overlay takes every touch (nothing reaches the rows below).
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .graphicsLayer { alpha = fade.value }
            .semantics { contentDescription = "The Ondelune Year" },
    ) {
        RecapContent(state, reduce)
    }
}

@Composable
private fun RecapContent(state: AppState, reduce: Boolean) {
    val context = LocalContext.current
    val lib = state.library
    var period by remember { mutableStateOf(RecapPeriod.YEAR) }
    // v2.3.0 R4: never empty: open on the first period with plays (chosen once, off the main thread).
    var chosen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        com.ondelune.player.history.ListenHistory.init(context)
        val first = runCatching { firstRecapPeriod() }.getOrNull()
        if (first != null) period = first
        chosen = true
    }
    val choices by produceState<List<RecapPeriod>>(emptyList()) {
        com.ondelune.player.history.ListenHistory.init(context)
        value = runCatching { recapChoices() }.getOrDefault(emptyList())
    }
    var demo by remember { mutableStateOf(false) }
    var autoDemo by remember { mutableStateOf(false) }
    val name = remember { Prefs.listenerName }
    val data by produceState<RecapData?>(null, period, demo, lib, chosen) {
        if (!chosen) {
            value = null
            return@produceState
        }
        com.ondelune.player.history.ListenHistory.init(context)
        value = if (demo) demoRecap(period, name) else runCatching { loadRecap(period, lib, name) }.getOrNull()
    }
    val d = data
    // v2.3.0 R6: never an empty page: real history with no plays switches to the sample data. Only from real data
    // (d.demo false), so even an empty demo could never flip it back and forth.
    LaunchedEffect(d) {
        if (d != null && d.empty && !d.demo && !demo) {
            demo = true
            autoDemo = true
        }
    }
    // v2.3.0 R6: the empty real data is never shown (dark for the moment the sample data takes to load).
    val shown = if (d != null && d.empty && !d.demo) null else d

    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(reduce) {
        if (reduce) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                clock.floatValue = clock.floatValue + dt
            }
        }
    }
    val clockFn: () -> Float = remember { { clock.floatValue } }

    LaunchedEffect(demo) {
        if (demo) RecapPlayer.close(state)
    }

    // v2.3.0 R6: the plates are the only Recap; missing or undecodable plates get a calm "unpacking" page instead
    // of the retired v0.9.5 scenes.
    if (!RecapPlates.present(context) || RecapPlates.broken) {
        RecapUnpacking()
        return
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalRecapChoices provides choices) {
        PlateRecapFlow(
            state, shown, period, demo, reduce, clockFn,
            onPeriod = {
                period = it
                // An automatic switch to the sample data gives way when another period is chosen.
                if (autoDemo && it in choices) {
                    demo = false
                    autoDemo = false
                }
            },
            onDemo = {
                demo = !demo
                autoDemo = false
            },
            choices = choices,
            // 2.15.0: a tap on the print's empty space closes the Year, the same path as Back.
            onClose = { RecapUi.open = false },
        )
    }
}

/** v2.3.0 R6: the plates are not there (or none decoded): one calm line on the dark room; a tap closes. */
@Composable
private fun RecapUnpacking() {
    val skin = LocalSkin.current
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF05070F))
            .pointerInput(Unit) { detectTapGestures(onTap = { RecapUi.open = false }) }
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "The Ondelune Year is still unpacking its pictures",
            color = IVORY,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 20.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            "Tap to close",
            color = IVORY_DIM,
            fontFamily = skin.body,
            fontSize = 12.sp,
            letterSpacing = 1.5.sp,
            textAlign = TextAlign.Center,
        )
    }
}

/** Opens The Ondelune Year. v2.8.0 C1: Settings stays open underneath, so Back returns to the Settings page it came from. */
@Suppress("UNUSED_PARAMETER")
fun openRecap(state: AppState) {
    RecapUi.open = true
}
