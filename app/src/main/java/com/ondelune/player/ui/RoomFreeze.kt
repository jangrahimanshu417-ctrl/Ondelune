package com.ondelune.player.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import com.ondelune.player.Prefs
import kotlinx.coroutines.delay
import kotlin.math.abs

/*
 * v0.9 A — the room holds still behind the browse screen and the settings.
 *
 * While either is open the room is softly blurred (settingsBackdrop, a RenderEffect over the whole window). The
 * room keeps animating underneath (the turning record, the lamp's breath, dust, tilt), so the whole-window blur was
 * recomputed on every frame of every scroll and swipe. Once the screen has settled open, the room is captured
 * once into a bitmap (through a GraphicsLayer) and that still is drawn in its place: the blur's input no longer
 * changes, so the RenderThread reuses the blurred layer and scrolling pays nothing for the room behind. Under a
 * 16 dp blur and the browse screen's dark veil the still looks the same. A new track, a settings change, the lamp
 * or closing the screen lets the room move again (and captures it afresh if it is still covered).
 */

private class FrozenRoom {
    var frozen by mutableStateOf<ImageBitmap?>(null)
    var capture by mutableStateOf(false)
}

/** Put right after Modifier.settingsBackdrop on the box that holds the room. */
fun Modifier.roomFreeze(state: AppState): Modifier = composed {
    val ui = state.ui
    val covered = (ui.crateOpen || ui.rearOpen) && !ui.lookOpen
    val prefsVersion by Prefs.version.collectAsState()
    val holder = remember { FrozenRoom() }
    val layer = rememberGraphicsLayer()
    LaunchedEffect(covered, prefsVersion, state.now.mediaId, ui.lampStep, ui.eggOpen) {
        holder.capture = false
        holder.frozen = null
        if (!covered) return@LaunchedEffect
        // Past the browse screen's grow (about 0.35 s) and the blur's own fade (0.42 s).
        delay(700)
        holder.capture = true
        // Two frames recorded through the layer, then the still is read from it.
        withFrameNanos { }
        withFrameNanos { }
        val still = runCatching { layer.toImageBitmap() }.getOrNull()
        holder.capture = false
        if (still != null && still.width > 1 && still.height > 1) holder.frozen = still
    }
    this.drawWithContent {
        val still = holder.frozen
        // A still of another size (the phone was folded or unfolded meanwhile) is never drawn.
        val fits = still != null && abs(still.width - size.width) < 2f && abs(still.height - size.height) < 2f
        if (still != null && fits && still.isAlive()) {
            drawImage(still)
        } else if (holder.capture) {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        } else {
            drawContent()
        }
    }
}
