package com.ondelune.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.OutputMode
import com.ondelune.player.audio.OutputStatus
import com.ondelune.player.audio.khz
import com.ondelune.player.library.Album
import com.ondelune.player.library.rememberAlbumArt

val LampGreen = Color(0xFF6BE38A)

/** A smoked-glass panel that slides up from the bottom. */
@Composable
fun GlassSheet(
    visible: Boolean,
    skin: Skin,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (visible) BackHandler { onDismiss() }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            )
        }
        AnimatedVisibility(
            visible,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xF22A2420), Color(0xF7100D0B))))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 14.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 42.dp, height = 4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(skin.textMuted.copy(alpha = 0.5f)),
                )
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String, skin: Skin) {
    Text(text.uppercase(), color = skin.textMuted, fontSize = 11.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun InfoRow(label: String, value: String, skin: Skin) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = skin.textMuted, fontSize = 14.sp)
        Spacer(Modifier.width(16.dp))
        Text(value, color = skin.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun OutputPanelContent(
    status: OutputStatus,
    skin: Skin,
    onModeChange: (OutputMode) -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (status.bitPerfectActive) LampGreen else skin.accent),
            )
            Spacer(Modifier.width(12.dp))
            Text(status.headline, color = skin.text, fontFamily = FontFamily.Serif, fontSize = 24.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(status.reason, color = skin.textMuted, fontSize = 14.sp)
        Spacer(Modifier.height(18.dp))

        SectionLabel("Output mode", skin)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("Bit-perfect", skin, selected = status.mode == OutputMode.BIT_PERFECT) { onModeChange(OutputMode.BIT_PERFECT) }
            Pill("Enhanced", skin, selected = status.mode == OutputMode.ENHANCED) { onModeChange(OutputMode.ENHANCED) }
        }
        if (status.mode == OutputMode.BIT_PERFECT) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Turn your DAC's volume down before playing. In bit-perfect mode the phone may not scale the signal.",
                color = skin.accent,
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.height(18.dp))

        SectionLabel("Now playing", skin)
        val t = status.track
        if (t == null) {
            Text("Nothing playing", color = skin.text, fontSize = 14.sp)
        } else {
            InfoRow("Format", t.codecName + if (t.isLossless) " (lossless)" else " (lossy)", skin)
            InfoRow("Sample rate", t.sampleRate?.let { khz(it) } ?: "Unknown", skin)
            InfoRow("Bit depth", t.bitsPerSample?.let { "$it-bit" } ?: if (t.isLossless) "Unknown" else "Decoded to 16-bit", skin)
            InfoRow("Channels", t.channels?.toString() ?: "Unknown", skin)
            t.bitrate?.let { InfoRow("Bitrate", "${it / 1000} kbps", skin) }
        }
        Spacer(Modifier.height(18.dp))

        SectionLabel("Output device", skin)
        InfoRow("Device", status.deviceName.replaceFirstChar { it.uppercase() }, skin)
        InfoRow("Connection", if (status.deviceIsUsb) "USB" else "Built-in or wireless", skin)
        if (status.dacFormats.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            SectionLabel("DAC bit-perfect formats", skin)
            status.dacFormats.forEach { Text(it, color = skin.text, fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp)) }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "Preview build: bit-perfect covers 16-bit sources. Native 24-bit and 32-bit output, DAC volume control, EQ and crossfade arrive in the next milestones.",
            color = skin.textMuted.copy(alpha = 0.8f),
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
fun PeekPanelContent(
    album: Album,
    skin: Skin,
    onPlay: (Int) -> Unit,
) {
    val art = rememberAlbumArt(album.id, album.tracks.firstOrNull()?.uri)
    Row(verticalAlignment = Alignment.CenterVertically) {
        SleeveCover(album.title, art, Modifier.size(96.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(album.title, color = skin.text, fontFamily = FontFamily.Serif, fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(album.artist, color = skin.textMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Pill("Play album", skin, selected = true) { onPlay(0) }
        }
    }
    Spacer(Modifier.height(14.dp))
    LazyColumn(Modifier.fillMaxWidth()) {
        itemsIndexed(album.tracks, key = { _, t -> t.id }) { index, track ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onPlay(index) }
                    .padding(vertical = 10.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("%02d".format(index + 1), color = skin.accent, fontSize = 13.sp, modifier = Modifier.width(34.dp))
                Text(track.title, color = skin.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Text(formatTime(track.durationMs), color = skin.textMuted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun SkinPanelContent(
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val skin = Skins[selected]
    Text("Turntable", color = skin.text, fontFamily = FontFamily.Serif, fontSize = 24.sp)
    Spacer(Modifier.height(4.dp))
    Text("Choose the deck you want to listen on.", color = skin.textMuted, fontSize = 14.sp)
    Spacer(Modifier.height(16.dp))
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Skins.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { col, s ->
                    val index = row * 2 + col
                    SkinCard(s, index == selected, Modifier.weight(1f)) { onSelect(index) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SkinCard(skin: Skin, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(skin.bgTop, skin.bgBottom)))
            .border(if (selected) 2.dp else 1.dp, if (selected) skin.accent else Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.3f)) {
            val corner = CornerRadius(size.minDimension * 0.06f)
            drawRoundRect(Brush.verticalGradient(listOf(skin.plinthTop, skin.plinthBottom)), Offset.Zero, size, corner)
            val r = size.height * 0.36f
            val c = Offset(size.width * 0.44f, size.height * 0.52f)
            drawPlatter(c, r * 1.06f, 0f, skin)
            drawVinyl(c, r, 0f, null, skin.label, skin.accent, 30f, detailed = false)
            drawTonearm(c + Offset(r * ARM_PIVOT_X, r * ARM_PIVOT_Y), r, ARM_OUTER, 0f, skin)
            drawRoundRect(skin.plinthEdge, Offset.Zero, Size(size.width, size.height), corner, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
        }
        Spacer(Modifier.height(8.dp))
        Text(skin.name, color = skin.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(skin.tagline, color = skin.textMuted, fontSize = 12.sp, maxLines = 2)
    }
}
