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
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.SafePhase
import com.ondelune.player.audio.SoundReport

/**
 * Ondelune Direct's small cards, in the active theme: the DAC connect card, the safe-start chime
 * check and the Sound report offer after a failure. Notices become toasts.
 */
@Composable
fun BoxScope.DirectOverlays(state: AppState) {
    val context = LocalContext.current
    val card by DirectEngine.card.collectAsState()
    val safe by DirectEngine.safeStart.collectAsState()
    val notice by DirectEngine.notice.collectAsState()
    val offer by DirectEngine.reportOffer.collectAsState()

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
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
            CardTitle("${c.name} connected")
            Spacer(Modifier.height(8.dp))
            CardText("Play direct sends every sample untouched through Ondelune's own USB driver. Android keeps the usual path.")
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("Play direct · purest", filled = true) { DirectEngine.chooseDirect(c.device) }
                GoldButton("Use Android", filled = false) { DirectEngine.chooseAndroid() }
            }
            if (c.preselectDirect) {
                Spacer(Modifier.height(8.dp))
                Text("Suggested, since you opened Ondelune for this DAC.", color = LocalSkin.current.textDim, fontSize = 12.sp, fontFamily = LocalSkin.current.body)
            }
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
