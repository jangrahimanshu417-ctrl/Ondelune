package com.ondelune.player.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.library.Saf
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** First-launch cinematic: the smoked dust cover lifts away from the deck. Tap to skip. */
@Composable
fun IntroOverlay(onDone: () -> Unit) {
    // v1.0.0: the Year's pressing room (press, steam, the glowing record) when its pictures are in the app.
    val ctx = LocalContext.current
    // 2.16.0: the asset check (and the press scene's config and fonts) is read off the main thread, so the very first
    // frame has no hitch; both caches are then warm for PressIntro. Until it answers, the stage stays black.
    val press by produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                pressIntroAvailable(ctx).also {
                    if (it) {
                        RecapPlates.config(ctx)
                        RecapPlates.fonts(ctx)
                    }
                }
            }.getOrDefault(false)
        }
    }
    if (press == null) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    if (press == true) {
        PressIntro(onDone)
        return
    }
    val skin = LocalSkin.current
    val lift = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    var skip by remember { mutableStateOf(false) }
    LaunchedEffect(skip) {
        if (skip) {
            fade.animateTo(0f, tween(300))
            onDone()
            return@LaunchedEffect
        }
        delay(700)
        lift.animateTo(1f, tween(1700, easing = FastOutSlowInEasing))
        fade.animateTo(0f, tween(500))
        onDone()
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(Color.Black.copy(alpha = 0.75f * (1f - lift.value)))
            .pointerInput(Unit) { detectTapGestures { skip = true } },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.88f)
                .fillMaxHeight(0.66f)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    rotationX = -78f * lift.value
                    translationY = -size.height * 0.15f * lift.value
                    cameraDistance = 18f * density
                    alpha = 1f - 0.7f * lift.value
                }
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(Color(0xCC2C3140), Color(0xB30E1018), Color(0xCC232836))))
                .border(1.5.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Ondelune", color = skin.accentBright, fontFamily = skin.display, fontSize = 46.sp, letterSpacing = 6.sp)
                Spacer(Modifier.height(6.dp))
                Text("music by moonlight", color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, letterSpacing = 4.sp)
            }
        }
    }
}

enum class OnboardStep { PERMISSION, SOURCE, GALLERY, SHELF, VIEW, FOLDERS, BACKUP } // 2.6.0 F1: FOLDERS (Ondelune's own chooser); v2.11.0 F4: BACKUP

/** Permission, music source, the skin gallery, the shelf and the portrait view, shown once. */
@Composable
fun Onboarding(state: AppState, granted: Boolean, onAskPermission: () -> Unit, onFinish: () -> Unit) {
    // v1.0.11: setup always sits on a dark, quiet stage with the room's panel (light) lettering, so a bright room
    // (Riviera, Taj Mahal, Modern) never washes its titles out.
    PanelTheme { OnboardingContent(state, granted, onAskPermission, onFinish) }
}

@Composable
private fun OnboardingContent(state: AppState, granted: Boolean, onAskPermission: () -> Unit, onFinish: () -> Unit) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    var step by remember {
        val saved = runCatching { OnboardStep.valueOf(Prefs.onboardStep) }.getOrNull()
        mutableStateOf(saved ?: if (granted) OnboardStep.BACKUP else OnboardStep.PERMISSION) // v2.11.0 F4: the backup question comes first
    }
    // Remember the step, so changing the room (which reloads the theme) or leaving the app never sends
    // the listener back to the start of setup.
    LaunchedEffect(step) { Prefs.onboardStep = step.name }
    LaunchedEffect(granted) { if (granted && step == OnboardStep.PERMISSION) step = OnboardStep.BACKUP }
    // v2.11.0 F4: after a backup was restored in setup, the room, shelf and view it brought back are kept (setup ends after the music source).
    // 2.16.0: Back goes to the previous step; on the first step it leaves the app as before.
    val prev = when (step) {
        OnboardStep.SOURCE -> OnboardStep.BACKUP
        OnboardStep.FOLDERS -> OnboardStep.SOURCE
        OnboardStep.GALLERY -> OnboardStep.SOURCE
        OnboardStep.SHELF -> OnboardStep.GALLERY
        OnboardStep.VIEW -> OnboardStep.SHELF
        OnboardStep.BACKUP -> if (granted) null else OnboardStep.PERMISSION
        OnboardStep.PERMISSION -> null
    }
    BackHandler(enabled = prev != null) { prev?.let { step = it } }
    val afterSource: () -> Unit = { if (consumeSetupRestored(context)) onFinish() else step = OnboardStep.GALLERY }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Prefs.treeUris = Prefs.treeUris + uri.toString()
            Saf.relativePathOf(uri)?.let { Prefs.chosenFolders = Prefs.chosenFolders + it }
            Prefs.sourceMode = "folders"
            state.libraryVersion++
            afterSource()
        } // A cancelled picker leaves the folders step on screen.
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        if (skin.background.luminance() > 0.3f) Color(0xFF1B1A20) else skin.background.shade(1.3f),
                        Color(0xFF030408),
                    ),
                ),
            )
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(step, transitionSpec = { fadeIn(tween(500)) togetherWith fadeOut(tween(300)) }, label = "onboard") { s ->
            when (s) {
                OnboardStep.PERMISSION -> StepCard(
                    "Your music, your records",
                    "Ondelune plays the music stored on this phone, an SD card or a USB drive. Allow access, and it will gather your records into a crate. Nothing leaves your phone.",
                ) {
                    GoldButton("Allow access", filled = true) { onAskPermission() }
                    GoldButton("Not now") { step = OnboardStep.BACKUP }
                }
                OnboardStep.SOURCE -> StepCard(
                    "Where does your music live?",
                    "Listen to everything on the phone, or only to the folders you choose. You can change this later in Settings.",
                ) {
                    GoldButton("Whole phone", filled = true) {
                        // 2.16.0: "all" is the default; bumping anyway started a second, redundant scan during setup.
                        if (Prefs.sourceMode != "all") {
                            Prefs.sourceMode = "all"
                            state.libraryVersion++
                        }
                        afterSource()
                    }
                    GoldButton("Choose folders") { step = OnboardStep.FOLDERS } // 2.6.0 F1: in-app list, no system picker
                }
                OnboardStep.FOLDERS -> FolderStep(
                    state,
                    granted,
                    onAskPermission,
                    onSystemPicker = { treePicker.launch(null) },
                    onBack = { step = OnboardStep.SOURCE },
                    onDone = { afterSource() },
                )
                OnboardStep.GALLERY -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    GalleryContent(state, onboarding = true) { step = OnboardStep.SHELF }
                }
                OnboardStep.SHELF -> ShelfStep { step = OnboardStep.VIEW }
                OnboardStep.VIEW -> ViewStep(onFinish)
                OnboardStep.BACKUP -> SetupBackupStep(
                    state,
                    card = { title, body, buttons -> StepCard(title, body, buttons) },
                    onDone = { step = OnboardStep.SOURCE },
                )
            }
        }
    }
}

@Composable
private fun StepCard(title: String, body: String, buttons: @Composable () -> Unit) {
    val skin = LocalSkin.current
    // v2.2.0 polish: scrolls when it cannot fit (cover screen in landscape, font scale 1.3) instead of clipping its buttons.
    Column(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(54.dp)) { drawPath(crescentPath(Offset(size.width / 2, size.height / 2), size.minDimension * 0.42f), skin.accentBright) }
        Spacer(Modifier.height(18.dp))
        Text(title, color = skin.text, fontFamily = skin.display, fontSize = 32.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(body, color = skin.text.copy(alpha = 0.8f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 18.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(26.dp))
        // v2.2.0 final2: "Whole phone" + "Choose folders" (≈350 dp at font 1.3) clipped the second pill on the 369 dp cover; stack when narrow for the font size.
        if (LocalConfiguration.current.screenWidthDp < 360f * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) { buttons() }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
        }
    }
}

private data class Coach(val key: String, val text: String, val align: Alignment, val glyph: Glyph)

/** Faint, one-time gesture hints. Each is shown once, then never again. */
@Composable
fun BoxScope.CoachMarks(compact: Boolean, enabled: Boolean) {
    val skin = LocalSkin.current
    val marks = remember(compact) {
        listOf(
            Coach("crate", "Tap the record box, or swipe up, for all your music", Alignment.BottomCenter, Glyph.BACK),
            Coach("search", "Pull down to search", Alignment.TopCenter, Glyph.SEARCH),
            Coach("swipe", "Swipe the record for the next or previous song", Alignment.Center, Glyph.NEXT),
            Coach("queue", "Hold the record to see the queue", Alignment.Center, Glyph.QUEUE),
            Coach("lyrics", "Tap Ondelune for the lyrics", Alignment.TopStart, Glyph.BACK),
            Coach("jewel", "The little pilot light shows the sound path (moonlight, lamplight or shimmer); tap it, or hold it for the output panel", Alignment.Center, Glyph.MOON),
            Coach("look", "Pinch the deck to try other looks", Alignment.Center, Glyph.MOON),
            Coach("lamp", "Tap the lamp for day, dusk and night; hold it to sleep", Alignment.TopStart, Glyph.MOON),
        )
    }
    var current by remember { mutableStateOf<Coach?>(null) }
    val fadeA = remember { Animatable(0f) }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        delay(2500)
        for (m in marks) {
            if (Store.coachSeen(m.key)) continue
            current = m
            Store.markCoach(m.key)
            fadeA.snapTo(0f)
            fadeA.animateTo(1f, tween(700))
            delay(3400)
            fadeA.animateTo(0f, tween(700))
            current = null
            delay(900)
        }
    }
    val m = current ?: return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Column(
        Modifier
            .align(m.align)
            .padding(horizontal = 28.dp, vertical = 110.dp)
            .graphicsLayer { alpha = alphaValue(fadeA.value) }
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xCC07090F))
            .border(1.dp, skin.accent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .pointerInput(m.key) { detectTapGestures { scope.launch { fadeA.animateTo(0f, tween(300)) } } }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val pulse = remember(m.key) { Animatable(0f) }
        LaunchedEffect(m.key) {
            while (true) {
                pulse.snapTo(0f)
                pulse.animateTo(1f, tween(1400))
            }
        }
        Canvas(Modifier.size(width = 60.dp, height = 26.dp)) {
            val y = size.height / 2
            val x = size.width * (0.2f + 0.6f * pulse.value)
            drawLine(skin.accent.copy(alpha = 0.3f), Offset(size.width * 0.15f, y), Offset(size.width * 0.85f, y), 1.2f * density, StrokeCap.Round)
            drawCircle(skin.accentBright.copy(alpha = 1f - pulse.value * 0.6f), 5f * density, Offset(x, y))
        }
        Text(m.text, color = skin.text, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

private fun alphaValue(v: Float): Float = v.coerceIn(0f, 1f) * 0.9f

/** "Choose your shelf": the five lower-panel styles as previews in the current skin; Gallery Rail is preselected. */
@Composable
private fun ShelfStep(onFinish: () -> Unit) {
    val skin = LocalSkin.current
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var chosen by remember { mutableStateOf(skin.spec.lowerStyleFor(Prefs.lowerStyle)) }
    // v1.0.9: a Signature room offers only its own styles, under its own names.
    val choices = remember(skin.spec.evening) { lowerChoices(skin.spec) }
    val labels = choices.map { it.second }
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(300.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(22.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.widthIn(max = 900.dp).fillMaxSize(),
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Column {
                Text("Choose your shelf", color = skin.text, fontFamily = skin.display, fontSize = 32.sp)
                Text(
                    "Where your records stand below the deck.",
                    color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "You can change it anytime by pinching the deck.",
                    color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                GoldButton("Continue", filled = true) { onFinish() } // v1.0.6: in reach without scrolling
            }
        }
        choices.map { it.first }.forEachIndexed { i, id ->
            item(key = id) {
                val art = rememberSkinImage(skin.spec.id, skin.spec.lower.forStyle(id).image, 1024, 300)
                val selected = chosen == id
                val pop by androidx.compose.animation.core.animateFloatAsState(
                    if (selected) 1.03f else 1f,
                    androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 420f),
                    label = "shelfPop",
                )
                Column(
                    Modifier
                        .graphicsLayer {
                            scaleX = pop
                            scaleY = pop
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.03f))
                        .border(if (selected) 2.dp else 1.dp, if (selected) skin.accent else skin.accent.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                        .tap {
                            view.haptic(android.view.HapticFeedbackConstants.CONFIRM)
                            chosen = id
                            Prefs.lowerStyle = id
                            // v1.0.6: choosing only selects; the listener moves on with Continue.
                        }
                        .padding(10.dp),
                ) {
                    LowerStylePreview(
                        skin.spec, id, art,
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(1536f / 416f * 0.78f)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(labels[i], color = if (selected) skin.accentBright else skin.text, fontFamily = skin.display, fontSize = 18.sp)
                }
            }
        }
    }
}

/**
 * "Choose your view": the portrait layouts (phones, the cover screen, split screen), each previewed small in
 * the current skin with the shelf just chosen. Close-up is preselected. Shown on every device.
 */
@Composable
private fun ViewStep(onFinish: () -> Unit) {
    val skin = LocalSkin.current
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var chosen by remember { mutableStateOf(effectivePortraitView(skin.spec, Prefs.portraitHero)) } // v2.2.0: a hidden view is never the pick
    val lower = remember(skin.spec.evening) { skin.spec.lowerStyleFor(Prefs.lowerStyle) } // v1.0.9: a Signature room's own style
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(150.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(22.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.widthIn(max = 900.dp).fillMaxSize(),
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Column {
                Text("Choose your view", color = skin.text, fontFamily = skin.display, fontSize = 32.sp)
                Text(
                    "How Ondelune looks on a phone and on the cover screen.",
                    color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "You can change it anytime by pinching the deck, or in Settings (hold the wordmark).",
                    color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                GoldButton("Continue", filled = true) { onFinish() } // v1.0.6: in reach without scrolling
            }
        }
        // v0.9 A: the Lounge is offered only in rooms with its art.
        portraitViewChoices(skin.spec).forEach { i ->
            val id = Prefs.PORTRAIT_VIEWS[i]
            item(key = id) {
                val selected = chosen == id
                val pop by androidx.compose.animation.core.animateFloatAsState(
                    if (selected) 1.03f else 1f,
                    androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 420f),
                    label = "viewPop",
                )
                Column(
                    Modifier
                        .graphicsLayer {
                            scaleX = pop
                            scaleY = pop
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.03f))
                        .border(if (selected) 2.dp else 1.dp, if (selected) skin.accent else skin.accent.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                        .tap {
                            view.haptic(android.view.HapticFeedbackConstants.CONFIRM)
                            chosen = id
                            Prefs.portraitHero = id
                            // v1.0.6: choosing only selects; the listener moves on with Continue.
                        }
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PortraitViewPreview(
                        skin.spec, id, lower,
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(9f / 18f)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(Prefs.PORTRAIT_LABELS[i], color = if (selected) skin.accentBright else skin.text, fontFamily = skin.display, fontSize = 17.sp)
                }
            }
        }
    }
}
