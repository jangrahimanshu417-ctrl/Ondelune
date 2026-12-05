package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class Glyph { PLAY, PAUSE, PREV, NEXT }

@Composable
fun MetalButton(
    size: Dp,
    skin: Skin,
    glyph: Glyph,
    glow: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val view = LocalView.current
    Box(
        Modifier
            .size(size)
            .graphicsLayer {
                val s = if (pressed) 0.93f else 1f
                scaleX = s
                scaleY = s
            }
            .shadow(if (glow) 14.dp else 8.dp, CircleShape, ambientColor = skin.accent, spotColor = if (glow) skin.accent else Color.Black)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(skin.buttonTop, skin.buttonBottom)))
            .border(
                width = if (glow) 2.dp else 1.dp,
                brush = if (glow) {
                    Brush.verticalGradient(listOf(skin.accent, skin.accent.copy(alpha = 0.4f)))
                } else {
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.4f)))
                },
                shape = CircleShape,
            )
            .clickable(interactionSource = interaction, indication = null) {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.38f)) {
            val c = if (glow) skin.accent else skin.glyph
            val w = this.size.width
            val h = this.size.height
            when (glyph) {
                Glyph.PLAY -> {
                    val p = Path().apply {
                        moveTo(w * 0.22f, h * 0.08f)
                        lineTo(w * 0.95f, h * 0.5f)
                        lineTo(w * 0.22f, h * 0.92f)
                        close()
                    }
                    drawPath(p, c)
                }
                Glyph.PAUSE -> {
                    drawRoundRect(c, Offset(w * 0.18f, h * 0.08f), Size(w * 0.22f, h * 0.84f), CornerRadius(w * 0.05f))
                    drawRoundRect(c, Offset(w * 0.60f, h * 0.08f), Size(w * 0.22f, h * 0.84f), CornerRadius(w * 0.05f))
                }
                Glyph.PREV, Glyph.NEXT -> {
                    val flip = glyph == Glyph.NEXT
                    fun x(v: Float) = if (flip) w - v else v
                    drawLine(c, Offset(x(w * 0.12f), h * 0.15f), Offset(x(w * 0.12f), h * 0.85f), strokeWidth = w * 0.12f, cap = StrokeCap.Round)
                    val p = Path().apply {
                        moveTo(x(w * 0.90f), h * 0.12f)
                        lineTo(x(w * 0.25f), h * 0.5f)
                        lineTo(x(w * 0.90f), h * 0.88f)
                        close()
                    }
                    drawPath(p, c)
                }
            }
        }
    }
}

@Composable
fun TransportControls(
    skin: Skin,
    isPlaying: Boolean,
    big: Boolean,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    val small = if (big) 58.dp else 52.dp
    val main = if (big) 80.dp else 70.dp
    Row(verticalAlignment = Alignment.CenterVertically) {
        MetalButton(small, skin, Glyph.PREV, onClick = onPrev)
        Spacer(Modifier.width(22.dp))
        MetalButton(main, skin, if (isPlaying) Glyph.PAUSE else Glyph.PLAY, glow = isPlaying, onClick = onPlayPause)
        Spacer(Modifier.width(22.dp))
        MetalButton(small, skin, Glyph.NEXT, onClick = onNext)
    }
}

fun formatTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
fun NowPlayingText(
    skin: Skin,
    title: String,
    subtitle: String,
    center: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(
            title,
            color = skin.text,
            fontFamily = FontFamily.Serif,
            fontSize = 22.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
        )
        Text(
            subtitle,
            color = skin.textMuted,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
        )
    }
}

@Composable
fun ProgressLine(
    skin: Skin,
    motion: DeckMotion,
    durationMs: Long,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset -> onSeekFraction((offset.x / size.width).coerceIn(0f, 1f)) }
                },
        ) {
            val y = size.height / 2
            drawLine(skin.textMuted.copy(alpha = 0.25f), Offset(0f, y), Offset(size.width, y), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            val x = size.width * motion.progress
            drawLine(skin.accent, Offset(0f, y), Offset(x, y), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(skin.accent, 5.dp.toPx(), Offset(x, y))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val shown = if (motion.scrubbing) motion.positionMs + motion.scrubOffsetMs else motion.positionMs
            Text(formatTime(shown), color = if (motion.scrubbing) skin.accent else skin.textMuted, fontSize = 12.sp)
            Text(formatTime(durationMs), color = skin.textMuted, fontSize = 12.sp)
        }
    }
}

@Composable
fun Pill(
    text: String,
    skin: Skin,
    selected: Boolean = false,
    lamp: Color? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) skin.accent else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (selected) skin.accent else Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lamp != null) {
            Box(
                Modifier
                    .size(9.dp)
                    .shadow(6.dp, CircleShape, ambientColor = lamp, spotColor = lamp)
                    .clip(CircleShape)
                    .background(lamp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            color = if (selected) Color(0xFF1A120B) else skin.text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
