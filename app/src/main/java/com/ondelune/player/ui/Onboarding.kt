package com.ondelune.player.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.library.Saf
import com.ondelune.player.store.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** First-launch cinematic: the smoked dust cover lifts away from the deck. Tap to skip. */
@Composable
fun IntroOverlay(onDone: () -> Unit) {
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

enum class OnboardStep { PERMISSION, SOURCE, GALLERY }

/** Permission, music source and the skin gallery, shown once. */
@Composable
fun Onboarding(state: AppState, granted: Boolean, onAskPermission: () -> Unit, onFinish: () -> Unit) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    var step by remember { mutableStateOf(if (granted) OnboardStep.SOURCE else OnboardStep.PERMISSION) }
    LaunchedEffect(granted) { if (granted && step == OnboardStep.PERMISSION) step = OnboardStep.SOURCE }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Prefs.treeUris = Prefs.treeUris + uri.toString()
            Saf.relativePathOf(uri)?.let { Prefs.chosenFolders = Prefs.chosenFolders + it }
            Prefs.sourceMode = "folders"
            state.libraryVersion++
        }
        step = OnboardStep.GALLERY
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(skin.background.shade(1.3f), Color(0xFF030408))))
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
                    GoldButton("Not now") { step = OnboardStep.SOURCE }
                }
                OnboardStep.SOURCE -> StepCard(
                    "Where does your music live?",
                    "Listen to everything on the phone, or only to the folders you choose. You can change this later on the rear panel.",
                ) {
                    GoldButton("Whole phone", filled = true) {
                        Prefs.sourceMode = "all"
                        state.libraryVersion++
                        step = OnboardStep.GALLERY
                    }
                    GoldButton("Choose folders") { treePicker.launch(null) }
                }
                OnboardStep.GALLERY -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    GalleryContent(state, onboarding = true) { onFinish() }
                }
            }
        }
    }
}

@Composable
private fun StepCard(title: String, body: String, buttons: @Composable () -> Unit) {
    val skin = LocalSkin.current
    Column(Modifier.widthIn(max = 520.dp).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(54.dp)) { drawPath(crescentPath(Offset(size.width / 2, size.height / 2), size.minDimension * 0.42f), skin.accentBright) }
        Spacer(Modifier.height(18.dp))
        Text(title, color = skin.text, fontFamily = skin.display, fontSize = 32.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(body, color = skin.text.copy(alpha = 0.8f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 18.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(26.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
    }
}

private data class Coach(val key: String, val text: String, val align: Alignment, val glyph: Glyph)

/** Faint, one-time gesture hints. Each is shown once, then never again. */
@Composable
fun BoxScope.CoachMarks(compact: Boolean, enabled: Boolean) {
    val skin = LocalSkin.current
    val marks = remember(compact) {
        listOf(
            Coach("crate", "Swipe up for your crate", Alignment.BottomCenter, Glyph.BACK),
            Coach("search", "Pull down to search", Alignment.TopCenter, Glyph.SEARCH),
            Coach("swipe", "Swipe the record for the next or previous song", Alignment.Center, Glyph.NEXT),
            Coach("queue", "Hold the record to see the queue", Alignment.Center, Glyph.QUEUE),
            Coach("lyrics", "Swipe in from the right edge for lyrics", Alignment.CenterEnd, Glyph.BACK),
            Coach("lamp", if (compact) "Tap the glow for lights down, hold it to sleep" else "Tap the lamp for lights down, hold it to sleep", if (compact) Alignment.TopEnd else Alignment.TopStart, Glyph.MOON),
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
