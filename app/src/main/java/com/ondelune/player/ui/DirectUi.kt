package com.ondelune.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.RouteKind
import com.ondelune.player.audio.SafePhase
import com.ondelune.player.audio.SoundReport

/**
 * Ondelune's small cards, in the active theme: the DAC connect card, the safe-start chime check, the
 * Sound report offer after a failure, and the one-time Bluetooth and phone speaker tips. Notices become toasts.
 */
@Composable
fun BoxScope.DirectOverlays(state: AppState) {
    val context = LocalContext.current
    val card by DirectEngine.card.collectAsState()
    val safe by DirectEngine.safeStart.collectAsState()
    val notice by DirectEngine.notice.collectAsState()
    val offer by DirectEngine.reportOffer.collectAsState()
    val status by AudioBus.status.collectAsState()
    val prefsVersion by Prefs.version.collectAsState()

    LaunchedEffect(notice) {
        val n = notice
        if (n != null) {
            state.toast(n)
            DirectEngine.notice.value = null
        }
    }

    val s = safe
    val c = card
    ClassyCard(visible = s != null, onOutside = { }) {
        if (s != null) {
            CardTitle(
                when (s.phase) {
                    SafePhase.ASK -> "A soft first note"
                    SafePhase.PLAYING -> "Listening…"
                    SafePhase.QUESTION -> "Did you hear a soft, clean chime?"
                },
            )
            Spacer(Modifier.height(8.dp))
            CardText(
                when (s.phase) {
                    SafePhase.ASK -> "Before Ondelune plays ${s.label} through ${s.deviceName} for the first time, " +
                        "hold your earphones a few centimetres from your ears. A quiet chime will play at 30% DAC volume."
                    SafePhase.PLAYING -> "A gentle 880 Hz chime is playing through ${s.deviceName}. If you hear anything harsh, tap Noise."
                    SafePhase.QUESTION -> "Only a soft bell-like tone means the stream is right. Crackle or hiss means it is not. Heard nothing? Bring the earphones closer and play it again."
                },
            )
            Spacer(Modifier.height(18.dp))
            // v2.2.0 final: in a Row the card's 273 dp on the cover squeezed "Noise" to nothing; stacked like the DAC card.
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (s.phase) {
                    SafePhase.ASK -> {
                        GoldButton("Play the chime", filled = true) { DirectEngine.playChime() }
                        GoldButton("Use Android") { DirectEngine.cancelSafeStart() }
                    }
                    else -> {
                        GoldButton("Clean chime", filled = true, enabled = s.phase == SafePhase.QUESTION) { DirectEngine.answerSafeStart(true) }
                        GoldButton("Play again", enabled = s.phase == SafePhase.QUESTION) { DirectEngine.playChime() }
                        GoldButton("Noise") { DirectEngine.answerSafeStart(false) }
                    }
                }
            }
        }
    }

    ClassyCard(visible = c != null && s == null, onOutside = { DirectEngine.dismissCard() }) {
        if (c != null) {
            // Asked every time; the last choice for this DAC is preselected (Direct when Android opened Ondelune for it).
            val last = if (c.preselectDirect) SoundPath.DIRECT else SoundPath.lastChoice(c.device)
            CardTitle("${c.name} connected")
            Spacer(Modifier.height(8.dp))
            CardText(
                "Play direct sends every sample untouched through Ondelune's own USB driver. Android keeps the usual path; " +
                    "with Samsung sound, Samsung's own effects may shape it.",
            )
            Spacer(Modifier.height(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("Play direct · purest", filled = last == SoundPath.DIRECT) { SoundPath.choose(state, SoundPath.DIRECT, c.device) }
                GoldButton("Use Android", filled = last == SoundPath.ANDROID) { SoundPath.choose(state, SoundPath.ANDROID, c.device) }
                GoldButton("Android + Samsung sound", filled = last == SoundPath.SAMSUNG) { SoundPath.choose(state, SoundPath.SAMSUNG, c.device) }
            }
            if (c.preselectDirect) {
                Spacer(Modifier.height(8.dp))
                Text("Suggested, since you opened Ondelune for this DAC.", color = LocalSkin.current.textDim, fontSize = 12.sp, fontFamily = LocalSkin.current.body)
            }
        }
    }

    // "Android + Samsung sound": once, a word on where Samsung's effects live. Ondelune never claims they are on.
    ClassyCard(visible = state.ui.samsungCard && c == null && s == null, onOutside = { closeSamsungCard(state) }) {
        CardTitle("Samsung sound")
        Spacer(Modifier.height(8.dp))
        CardText("Turn on Dolby Atmos or Adapt Sound in Samsung's Sound quality and effects. They apply to the Android path only.")
        Spacer(Modifier.height(18.dp))
        // v2.2.0 final: "Open sound settings" + "Not now" (≈300 dp) clipped "Not now" in the cover's 273 dp card; stacked.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GoldButton("Open sound settings", filled = true) {
                if (!SoundPath.openSoundSettings(context)) state.toast("Sound settings could not be opened")
                closeSamsungCard(state)
            }
            GoldButton("Not now") { closeSamsungCard(state) }
        }
    }

    ClassyCard(visible = offer && c == null && s == null, onOutside = { DirectEngine.reportOffer.value = false }) {
        CardTitle("Something was not right")
        Spacer(Modifier.height(8.dp))
        CardText("Ondelune stopped the stream to protect your ears. A Sound report describes the DAC and what happened; share it to get help.")
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GoldButton("Sound report", filled = true) {
                SoundReport.copyAndShare(context)
                DirectEngine.reportOffer.value = false
                state.toast("Sound report copied")
            }
            GoldButton("Close") { DirectEngine.reportOffer.value = false }
        }
    }

    // One-time tips for the Android path, once something is playing and no other card is up.
    val quiet = c == null && s == null && !offer && status.path == OutputPath.ANDROID && status.track != null
    val btTip = quiet && status.routeKind == RouteKind.BLUETOOTH && prefsVersion >= 0 && Prefs.onboardingDone && !Prefs.btTipSeen
    val speakerTip = quiet && !btTip && status.routeKind == RouteKind.SPEAKER && prefsVersion >= 0 && Prefs.onboardingDone && !Prefs.speakerTipSeen
    ClassyCard(visible = btTip, onOutside = { Prefs.btTipSeen = true }) {
        CardTitle("Bluetooth, at its best")
        Spacer(Modifier.height(8.dp))
        CardText(
            "For the best Bluetooth sound, open Developer options → Bluetooth audio codec and choose LDAC (if your " +
                "headphones support it), and set LDAC playback quality to 'Optimized for audio quality (990 kbps)'.",
        )
        Spacer(Modifier.height(18.dp))
        GoldButton("Got it", filled = true) { Prefs.btTipSeen = true }
    }
    ClassyCard(visible = speakerTip, onOutside = { Prefs.speakerTipSeen = true }) {
        CardTitle("The phone speaker")
        Spacer(Modifier.height(8.dp))
        CardText("Samsung's Dolby Atmos and Adapt Sound change the sound of every app; turn them off for a fair comparison.")
        Spacer(Modifier.height(18.dp))
        GoldButton("Got it", filled = true) { Prefs.speakerTipSeen = true }
    }
}

private fun closeSamsungCard(state: AppState) {
    state.ui.samsungCard = false
    Prefs.samsungCardSeen = true
}

@Composable
private fun CardTitle(text: String) {
    val skin = LocalSkin.current
    Text(text, color = skin.text, fontFamily = skin.display, fontSize = 24.sp, textAlign = TextAlign.Start)
}

@Composable
private fun CardText(text: String) {
    val skin = LocalSkin.current
    Text(text, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, lineHeight = 21.sp)
}

/** A small centred card on a soft scrim, with an engraved crescent and a hairline in the skin's accent. */
@Composable
private fun BoxScope.ClassyCard(visible: Boolean, onOutside: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val skin = LocalSkin.current
    AnimatedVisibility(visible, enter = fadeIn(tween(260)), exit = fadeOut(tween(220)), modifier = Modifier.matchParentSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .pointerInput(Unit) { detectTapGestures { onOutside() } },
        )
    }
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(300)) + scaleIn(tween(320), initialScale = 0.94f),
        exit = fadeOut(tween(220)) + scaleOut(tween(220), targetScale = 0.96f),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val shape = RoundedCornerShape(22.dp)
        Column(
            Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xF51A1E2A), Color(0xFC07090F))))
                .border(1.dp, skin.accent.copy(alpha = 0.35f), shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState()) // v2.2.0 final2: on the cover in landscape (and font 1.3) the DAC / chime cards were taller than the screen and their buttons were cut off
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            Canvas(Modifier.size(width = 120.dp, height = 14.dp)) {
                val y = size.height / 2f
                drawCircle(skin.accentBright.copy(alpha = 0.85f), 3.dp.toPx(), Offset(4.dp.toPx(), y), style = Stroke(1.dp.toPx()))
                drawLine(
                    Brush.horizontalGradient(listOf(skin.accent.copy(alpha = 0.7f), Color.Transparent)),
                    Offset(12.dp.toPx(), y), Offset(size.width, y), 1.dp.toPx(),
                )
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}
