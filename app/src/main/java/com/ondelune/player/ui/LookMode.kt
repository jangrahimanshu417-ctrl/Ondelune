package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.skin.DownloadState
import com.ondelune.player.skin.SkinInfo
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** In Look mode the live screen shrinks to this share of the window, its top edge at [LOOK_TOP]. */
const val LOOK_SCALE = 0.74f
const val LOOK_TOP = 0.075f

/** Vertical shift of the shrunken card's centre, as a share of the window height. */
fun lookShiftY(): Float = LOOK_TOP + LOOK_SCALE / 2f - 0.5f

/**
 * Detects a two-finger pinch-in without disturbing the record's own gestures: it only watches events
 * (Initial pass) until the fingers have clearly closed, then consumes them so the record lets go.
 */
fun Modifier.pinchToLook(enabled: () -> Boolean, onPinch: () -> Unit): Modifier = composed {
    val isEnabled by rememberUpdatedState(enabled)
    val fire by rememberUpdatedState(onPinch)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var startDist = 0f
            var fired = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break
                if (fired) {
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (pressed.size >= 2 && isEnabled()) {
                    val d = (pressed[0].position - pressed[1].position).getDistance()
                    if (startDist <= 0f) {
                        startDist = d
                    } else if (d < startDist * 0.72f && startDist - d > 40f * density) {
                        fired = true
                        event.changes.forEach { it.consume() }
                        fire()
                    }
                } else {
                    startDist = 0f
                }
            }
        }
    }
}

/** The dark, softly blurred room behind the shrunken card. */
@Composable
fun LookBackdrop(skinId: String, progress: () -> Float) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val img by produceState<ImageBitmap?>(null, skinId) {
        value = withContext(Dispatchers.IO) { runCatching { SkinStore.preview(context, skinId) }.getOrNull() }
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = progress().coerceIn(0f, 1f) }) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(skin.background.shade(1.2f), Color(0xFF030406)))))
        val i = img
        if (i != null) {
            Image(
                i,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.15f; scaleY = 1.15f }.blur(40.dp),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.86f)))))
    }
}

/**
 * Look mode: swipe the shrunken live screen to try skins, tap a chip for the shelf or (portrait) the view,
 * tap the card to keep, tap outside (or Back) to return to what was there before.
 */
@Composable
fun LookOverlay(
    state: AppState,
    compact: Boolean,
    look: Animatable<Float, AnimationVector1D>,
    swipe: Animatable<Float, AnimationVector1D>,
    prefsVersion: Int,
) {
    val ui = state.ui
    val skin = LocalSkin.current
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed by SkinStore.installed.collectAsState()
    val downloads by SkinStore.downloads.collectAsState()
    val current = remember(prefsVersion) { Prefs.skinId }
    val lower = remember(prefsVersion) { Prefs.lowerStyle }
    val portraitView = remember(prefsVersion) { Prefs.portraitHero }
    val browse = remember(prefsVersion) { Prefs.browseStyle } // v0.9 A
    val nowSlip = remember(prefsVersion) { Prefs.nowSlip } // v0.9 A: B's next-track slip
    var pending by remember { mutableStateOf<String?>(null) }
    // 2.14.0: the room's download state when it was tapped, so an earlier failure is not reported again.
    var pendingFrom by remember { mutableStateOf<DownloadState?>(null) }

    LaunchedEffect(installed, pending) {
        val p = pending
        if (p != null && p in installed) {
            Prefs.skinId = p
            pending = null
            view.haptic(HapticFeedbackConstants.CONFIRM)
        }
    }

    LaunchedEffect(downloads, pending) {
        val p = pending ?: return@LaunchedEffect
        val d = downloads[p] ?: return@LaunchedEffect
        if (d !== pendingFrom && !d.running && d.error != null) {
            state.toast("Could not download the room. Check the connection")
            pending = null
            pendingFrom = null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { alpha = look.value.coerceIn(0f, 1f) }) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val cardL = wPx * (1f - LOOK_SCALE) / 2f
        val cardT = hPx * LOOK_TOP
        val cardR = wPx - cardL
        val cardB = cardT + hPx * LOOK_SCALE
        val statusTop = with(dens) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(dens) { WindowInsets.navigationBars.getBottom(this).toDp() }

        fun cycle(dir: Int) {
            // 2.16.0: a room chosen now wins over one still downloading from an earlier tap.
            pending = null
            pendingFrom = null
            // v2.2.0 polish: read the live set (the swipe gesture keeps the first composition's copy, so new downloads were skipped).
            val have = SkinStore.installed.value
            val list = SkinStore.catalog.map { it.id }.filter { it in have }
            if (list.size <= 1) {
                state.toast("Download more skins below")
                return
            }
            val i = list.indexOf(Prefs.skinId).coerceAtLeast(0)
            Prefs.skinId = list[Math.floorMod(i + dir, list.size)]
            view.haptic(HapticFeedbackConstants.CONFIRM)
        }

        // Card gestures: horizontal swipe cycles skins, tap keeps, tap outside reverts.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(wPx, hPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val start = down.position
                        val inCard = start.x in cardL..cardR && start.y in cardT..cardB
                        var dragging = false
                        var dx = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            dx = ch.position.x - start.x
                            if (!dragging && inCard && abs(dx) > viewConfiguration.touchSlop) dragging = true
                            if (dragging) {
                                ch.consume()
                                val follow = dx * 0.6f
                                scope.launch { swipe.snapTo(follow) }
                            }
                        }
                        if (dragging) {
                            if (abs(dx) > size.width * 0.14f) {
                                val dir = if (dx < 0) 1 else -1
                                val out = if (dx < 0) -size.width * 0.9f else size.width * 0.9f
                                scope.launch {
                                    swipe.animateTo(out, tween(150))
                                    cycle(dir)
                                    swipe.snapTo(-out)
                                    swipe.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 300f))
                                }
                            } else {
                                scope.launch { swipe.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 420f)) }
                            }
                        } else if (inCard) {
                            view.haptic(HapticFeedbackConstants.CONFIRM)
                            ui.keepLook()
                        } else {
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            ui.revertLook()
                        }
                    }
                },
        )

        Text(
            "swipe to try · tap to keep",
            color = skin.text.copy(alpha = 0.78f),
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 14.sp,
            letterSpacing = 1.sp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, ((cardT - with(dens) { 22.dp.toPx() }) / 2f).coerceAtLeast(with(dens) { statusTop.toPx() }).roundToInt()) },
        )

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = navBottom + 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 2.16.0: observed, so rooms that arrive with the online index join the row.
            val catVer by SkinStore.catalogVersion.collectAsState()
            val catalog = remember(catVer) { SkinStore.catalog }
            val name = catalog.firstOrNull { it.id == current }?.name ?: skin.spec.name
            SmallCaps(name, skin.accent, size = 10.sp, spacing = 3.sp)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                catalog.forEach { info ->
                    val has = info.id in installed
                    val d = downloads[info.id]
                    LookThumb(info, selected = info.id == current, installed = has, progress = if (d != null && d.running) d.progress else null) {
                        if (has) {
                            // 2.16.0: a finishing download no longer overrides this later choice.
                            pending = null
                            pendingFrom = null
                            if (Prefs.skinId != info.id) {
                                Prefs.skinId = info.id
                                view.haptic(HapticFeedbackConstants.CONFIRM)
                            }
                        } else {
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            pendingFrom = SkinStore.downloads.value[info.id]
                            pending = info.id
                            SkinStore.download(context, info.id)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (compact) {
                // "View": the portrait layout (phones and the cover screen).
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallCaps("View", skin.textDim, size = 9.sp, spacing = 2.sp)
                    // v0.9 A: the Lounge only in rooms with its art (the room's own choice falls back to the full deck).
                    portraitViewChoices(skin.spec).forEach { i ->
                        val id = Prefs.PORTRAIT_VIEWS[i]
                        Chip(Prefs.PORTRAIT_LABELS[i], id == effectivePortraitView(skin.spec, portraitView)) {
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            Prefs.portraitHero = id
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            } else if (sidewaysLook()) {
                // v2.0: held sideways: Full deck, Tabletop (when the room has its wide table) and Minimal.
                val lv = remember(prefsVersion) { Prefs.landscapeView }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallCaps("View", skin.textDim, size = 9.sp, spacing = 2.sp)
                    Prefs.LANDSCAPE_VIEWS.forEachIndexed { i, id ->
                        if (id == "table" && skin.spec.wideTable == null) return@forEachIndexed
                        Chip(Prefs.LANDSCAPE_LABELS[i], id == lv) {
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                            Prefs.landscapeView = id
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (compact) SmallCaps("Shelf", skin.textDim, size = 9.sp, spacing = 2.sp)
                // v1.0.9: a Signature room offers only its own styles, under its own names.
                val shownLower = skin.spec.lowerStyleFor(lower)
                lowerChoices(skin.spec).forEach { (id, label) ->
                    Chip(label, id == shownLower) {
                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        Prefs.lowerStyle = id
                    }
                }
            }
            // v0.9 A: "Browse style" lives here now (it left Settings › Room): what the record box opens.
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallCaps("Browse", skin.textDim, size = 9.sp, spacing = 2.sp)
                Prefs.BROWSE_STYLES.forEachIndexed { i, id ->
                    Chip(Prefs.BROWSE_LABELS[i], id == browse) {
                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        Prefs.browseStyle = id
                    }
                }
                // v0.9 A (for B's now-playing slip): the small "Next ·" paper note on the table.
                Spacer(Modifier.width(6.dp))
                Chip("Next-track slip", nowSlip) {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    Prefs.nowSlip = !nowSlip
                }
            }
        }
        if (ui.lookAsk) LookKeepCard(ui) // v2.8.0 C6
    }
}

/** v2.8.0 C6: shown when Back is pressed in Look mode after something changed. Tap outside (or Back) to keep looking. */
@Composable
private fun LookKeepCard(ui: UiState) {
    val skin = LocalSkin.current
    val view = LocalView.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) { detectTapGestures { ui.lookAsk = false } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(horizontal = 32.dp)
                .background(Color(0xF0141009), RoundedCornerShape(18.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 26.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Keep this look?", color = skin.text, fontFamily = skin.display, fontSize = 24.sp)
            Spacer(Modifier.height(6.dp))
            Text("Or go back to how it was before", color = skin.textDim, fontFamily = skin.body, fontSize = 13.sp)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GoldButton("Undo") {
                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                    ui.revertLook()
                }
                GoldButton("Keep", filled = true) {
                    view.haptic(HapticFeedbackConstants.CONFIRM)
                    ui.keepLook()
                }
            }
        }
    }
}

@Composable
private fun LookThumb(info: SkinInfo, selected: Boolean, installed: Boolean, progress: Float?, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    // 2.16.0: packVersion too, so an updated room shows its new preview.
    val pv by SkinStore.packVersion.collectAsState()
    val img by produceState<ImageBitmap?>(null, info.id, pv) {
        value = withContext(Dispatchers.IO) { runCatching { SkinStore.preview(context, info.id) }.getOrNull() }
    }
    val shape = RoundedCornerShape(12.dp)
    val scale by androidx.compose.animation.core.animateFloatAsState(if (selected) 1.08f else 1f, spring(dampingRatio = 0.6f, stiffness = 400f), label = "thumb")
    Box(
        Modifier
            .size(54.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(Brush.linearGradient(info.swatch))
            .border(if (selected) 2.dp else 1.dp, if (selected) skin.accentBright else skin.accent.copy(alpha = 0.25f), shape)
            .tap(onClick),
    ) {
        val i = img
        if (i != null) Image(i, contentDescription = info.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (!installed) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)))
            Canvas(Modifier.size(16.dp).align(Alignment.BottomEnd).offset(x = (-4).dp, y = (-4).dp)) {
                val w = size.width
                val h = size.height
                val stroke = 1.4f * density
                drawCircle(Color.Black.copy(alpha = 0.55f), w * 0.62f, Offset(w / 2f, h / 2f))
                drawLine(Color.White, Offset(w / 2f, h * 0.2f), Offset(w / 2f, h * 0.66f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.3f, h * 0.48f), Offset(w / 2f, h * 0.68f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.7f, h * 0.48f), Offset(w / 2f, h * 0.68f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.25f, h * 0.84f), Offset(w * 0.75f, h * 0.84f), stroke, StrokeCap.Round)
            }
        }
        if (progress != null) {
            Canvas(Modifier.size(30.dp).align(Alignment.Center)) {
                drawCircle(Color.Black.copy(alpha = 0.5f), size.minDimension / 2f)
                drawProgressRing(progress, skin.accentBright, skin.accent.copy(alpha = 0.2f), 2f * density)
            }
        }
    }
}

/** v2.0: a phone or tablet held sideways (the deck box wider than 2:1, not half-folded): the landscape views apply. */
@Composable
private fun sidewaysLook(): Boolean {
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    return cfg.screenWidthDp.toFloat() / (cfg.screenHeightDp * DECK_FRACTION).coerceAtLeast(1f) > LANDSCAPE_BAR_ASPECT
}
