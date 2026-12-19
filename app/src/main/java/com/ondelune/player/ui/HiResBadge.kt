package com.ondelune.player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.LibraryAudit
import com.ondelune.player.library.Track
import com.ondelune.player.library.TrackQuality

/** How loud a badge is allowed to be. */
private enum class BadgeTier { HIRES, LOSSLESS, LOSSY }

/**
 * A tiny engraved plaque with the track's quality (v0.7): the skin's accent metal with an embossed "HR" for
 * hi-res, a quieter silver/ivory plate for 16-bit lossless, and only a hairline outline for lossy files.
 * Draws nothing when the quality is unknown. [small] is the label alone, at about 9 sp.
 */
@Composable
fun HiResBadge(track: Track, modifier: Modifier = Modifier, small: Boolean = false) {
    val label = track.qualityLabel() ?: return
    val skin = LocalSkin.current
    val tier = when {
        track.isHiRes() -> BadgeTier.HIRES
        TrackQuality.isLossless(track) -> BadgeTier.LOSSLESS
        else -> BadgeTier.LOSSY
    }
    val shape = RoundedCornerShape(if (small) 3.dp else 4.dp)
    val metal = remember(skin.accent, skin.accentBright, tier) { badgeMetal(skin.accent, skin.accentBright, tier) }
    val fontSize = if (small) 9.sp else 10.sp
    val ink = when (tier) {
        BadgeTier.HIRES -> Color(0xFF221707)
        BadgeTier.LOSSLESS -> Color(0xFF2B2A27)
        BadgeTier.LOSSY -> skin.textDim.copy(alpha = 0.85f)
    }
    val base = Modifier
        .clip(shape)
        .then(if (metal != null) Modifier.background(metal) else Modifier)
        .border(
            0.75.dp,
            when (tier) {
                BadgeTier.HIRES -> skin.accentBright.copy(alpha = 0.85f)
                BadgeTier.LOSSLESS -> Color(0xFFF4F0E6).copy(alpha = 0.55f)
                BadgeTier.LOSSY -> skin.textDim.copy(alpha = 0.45f)
            },
            shape,
        )
        .padding(horizontal = if (small) 4.dp else 5.dp, vertical = if (small) 0.5.dp else 1.5.dp)
    Box(modifier.then(base), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tier == BadgeTier.HIRES && !small) {
                HrMark(skin.accentBright)
                Spacer(Modifier.width(3.dp))
            }
            EngravedLabel(label, ink, fontSize, light = tier != BadgeTier.LOSSY)
            // v0.9.5 T11: a faint "not a true master" mark when the library audit found a counterfeit master.
            if (LibraryAudit.version.intValue >= 0 && LibraryAudit.notTrueMaster(track.uri.toString())) {
                Spacer(Modifier.width(3.dp))
                NotTrueMasterMark(ink)
            }
        }
    }
}

/** Text cut into the plate: a faint light edge under the dark ink. */
@Composable
private fun EngravedLabel(text: String, ink: Color, size: androidx.compose.ui.unit.TextUnit, light: Boolean) {
    val skin = LocalSkin.current
    val style = TextStyle(fontFamily = skin.body, fontSize = size, letterSpacing = 0.6.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    Box {
        if (light) Text(text, color = Color.White.copy(alpha = 0.35f), style = style, maxLines = 1, modifier = Modifier.padding(top = 0.6.dp))
        Text(text, color = ink, style = style, maxLines = 1)
    }
}

/** The embossed "HR" mark: a tiny raised lozenge with the letters stamped into it. */
@Composable
private fun HrMark(bright: Color) {
    val skin = LocalSkin.current
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 15.dp, height = 10.dp)) {
            val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            drawRoundRect(Color(0xFF2A1C08).copy(alpha = 0.55f), topLeft = Offset(0f, 0.8f), cornerRadius = r)
            drawRoundRect(
                Brush.verticalGradient(listOf(lerp(bright, Color.White, 0.35f), bright, lerp(bright, Color.Black, 0.25f))),
                size = androidx.compose.ui.geometry.Size(size.width, size.height - 0.8f),
                cornerRadius = r,
            )
            drawRoundRect(Color.White.copy(alpha = 0.5f), size = androidx.compose.ui.geometry.Size(size.width, size.height - 0.8f), cornerRadius = r, style = Stroke(0.6f))
        }
        Text(
            "HR",
            color = Color(0xFF241806),
            // v2.2.0 polish: stamped into a fixed 15x10 dp lozenge, so it does not grow with font scale (it spilled out at 1.3).
            style = TextStyle(fontFamily = skin.body, fontSize = with(LocalDensity.current) { 6.5.dp.toSp() }, letterSpacing = 0.4.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

/** A tiny hollow ring with a hairline through it, at low alpha: noted, never alarming. */
@Composable
private fun NotTrueMasterMark(ink: Color) {
    Canvas(Modifier.size(7.dp)) {
        val r = size.minDimension / 2f - 0.6f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(ink.copy(alpha = 0.45f), r, c, style = Stroke(0.8f))
        drawLine(ink.copy(alpha = 0.45f), Offset(c.x - r * 0.7f, c.y + r * 0.7f), Offset(c.x + r * 0.7f, c.y - r * 0.7f), 0.8f)
    }
}

private fun badgeMetal(accent: Color, bright: Color, tier: BadgeTier): Brush? = when (tier) {
    BadgeTier.HIRES -> Brush.verticalGradient(
        listOf(lerp(bright, Color.White, 0.30f), bright, accent, lerp(accent, Color.Black, 0.22f)),
    )
    BadgeTier.LOSSLESS -> Brush.verticalGradient(
        listOf(Color(0xFFF3EFE6), Color(0xFFD9D5CC), Color(0xFFB9B6AF)),
    )
    BadgeTier.LOSSY -> null
}
