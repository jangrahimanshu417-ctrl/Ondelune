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
import androidx.compose.ui.platform.LocalConfiguration
import com.ondelune.player.Prefs
import kotlinx.coroutines.delay
import kotlin.math.abs

/*
 * v0.9 A — the room holds still behind the browse screen and the settings.
 *
 * While either is open (v0.9.9: or the wall) the room is softly blurred (settingsBackdrop, a RenderEffect over the whole window). The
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

    // 2.16.0: the window size the still was taken at (0: none), so a fold while covered takes a fresh one.
    var sizeKey = 0
}

/** Put right after Modifier.settingsBackdrop on the box that holds the room. */
fun Modifier.roomFreeze(state: AppState): Modifier = composed {
    val ui = state.ui
    // v0.9.9: + the listening room's wall (opaque over the room: the room behind was still animating under it).
    // v2.2.0 final2: Hall of Records, The Monday Selection and the Nightstand are opaque too; the room kept animating every frame under them.
    val covered = (ui.crateOpen || ui.rearOpen || ui.wallOpen || ui.nightstandOpen || HallUi.open || MondayUi.open) && !ui.lookOpen
    val prefsVersion by Prefs.version.collectAsState()
    val holder = remember { FrozenRoom() }
    val layer = rememberGraphicsLayer()
    // 2.16.0: keyed on the window too: after a fold the old still no longer fits, the live room showed under the blur
    // while the paused deck kept the record still; now a still of the new screen is taken.
    val cfg = LocalConfiguration.current
    val sizeKey = cfg.screenWidthDp * 10000 + cfg.screenHeightDp
    LaunchedEffect(covered, prefsVersion, state.now.mediaId, ui.lampStep, ui.eggOpen, sizeKey) {
        holder.capture = false
        if (!covered) {
            holder.sizeKey = 0
            // v0.9.9: closing: the still stays while the blur fades out (about 0.34 s), so the return to the room
            // does not blur a live, animating room on every frame; then the room moves again.
            if (holder.frozen != null) delay(380)
            holder.frozen = null
            return@LaunchedEffect
        }
        val refold = holder.sizeKey != 0 && holder.sizeKey != sizeKey
        holder.frozen = null
        // 2.16.0: folded or unfolded while covered: the room moves again (frozen is cleared) and the still waits
        // out the 600 ms fold crossfade, so it is not taken half-faded.
        if (refold) delay(650)
        // v0.9.9: captured at once (it used to wait 0.7 s, past the grow): the room under the blur is still from
        // the first frames of the browse screen's grow, the wall's fade and the settings' rise.
        withFrameNanos { }
        holder.capture = true
        // Two frames recorded through the layer, then the still is read from it.
        withFrameNanos { }
        withFrameNanos { }
        val still = runCatching { layer.toImageBitmap() }.getOrNull()
        holder.capture = false
        if (still != null && still.width > 1 && still.height > 1) {
            holder.frozen = still
            holder.sizeKey = sizeKey
        }
    }
    // v1.0.5: while the still is up, the deck's physics pause (see DeckMotion.roomStill).
    val still0 = holder.frozen
    androidx.compose.runtime.SideEffect { state.motion.roomStill = still0 != null }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { state.motion.roomStill = false } }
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
