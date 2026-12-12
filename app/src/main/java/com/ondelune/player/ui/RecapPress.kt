package com.ondelune.player.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.ondelune.player.skin.SkinStore
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * v0.9.5 T6: "The Gold Pressing", the Ondelune Year redesigned. Navy velvet, a black lacquer record, gold and
 * brass under one warm lamp with drifting gold dust. Every scene is a measured Column (title, a centred body that
 * scrolls if it ever has to, a footer), so nothing overlaps at any text length or screen size. The final print
 * ([GoldPressingPrint]) is drawn entirely in code and lays its label text out by measuring it into the circle.
 */

internal val PRESS_GOLD = Color(0xFFD9B26A)
internal val PRESS_GOLD_BRIGHT = Color(0xFFF3DCA2)
internal val PRESS_IVORY = Color(0xFFF2E8D5)
internal val PRESS_IVORY_DIM = Color(0xB3F2E8D5)
private val NAVY_TOP = Color(0xFF101A3A)
private val NAVY_MID = Color(0xFF0A1230)
private val NAVY_DEEP = Color(0xFF040817)
private val LABEL_INK_DARK = Color(0xFF2E1D0C)
private val LACQUER = Color(0xFF08080A)

// ---------------------------------------------------------------- Words

/** "1 play", "2 plays"; "1 new record", "3 new records". */
internal fun plural(n: Int, one: String, many: String = one + "s"): String =
    String.format(Locale.getDefault(), "%,d", n) + " " + (if (n == 1) one else many)

/** "142 hours", "1 hour", "45 minutes", "1 minute" (rounded to the nearest whole unit). */
internal fun pressHours(ms: Long): String {
    if (ms >= 3_600_000L) {
        val h = ((ms + 1_800_000L) / 3_600_000L).toInt().coerceAtLeast(1)
        return plural(h, "hour")
    }
    val m = ((ms + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
    return plural(m, "minute")
}

private val EXT = Regex("\\.(flac|mp3|m4a|aac|alac|wav|wave|aif|aiff|ogg|oga|opus|wma|ape|dsf|dff|wv|mka|mp4)$", RegexOption.IGNORE_CASE)
private val LEAD_NUM_SEP = Regex("^\\s*(\\d{1,2}[-.])?\\d{1,3}\\s*[-–—._]\\s*")
private val LEAD_NUM_SPACE = Regex("^\\s*(\\d{1,2}[-.])?\\d{1,3}\\s+")
private val LEAD_NUM_DASH = Regex("^\\s*\\d{1,3}\\s+[-–—]\\s+")
private val EDGE_NOISE = Regex("^[\\s\\-–—_.·]+|[\\s\\-–—_.·]+$")
private val SPACES = Regex("\\s{2,}")

/**
 * A clean song title: the tag as it is, but when it fell back to a file name ("03 - Clair de Lune.flac") the
 * extension, the leading track number and the " - " / " — " noise go.
 */
internal fun cleanTitle(raw: String): String {
    var t = raw.trim()
    if (t.isEmpty()) return "Untitled"
    val isFile = EXT.containsMatchIn(t)
    if (isFile) {
        t = t.replace(EXT, "").replace('_', ' ')
        t = t.replace(LEAD_NUM_SEP, "")
        t = t.replace(LEAD_NUM_SPACE, "")
    } else {
        t = t.replace(LEAD_NUM_DASH, "")
    }
    t = t.replace(EDGE_NOISE, "").replace(SPACES, " ").trim()
    return if (t.isEmpty()) raw.trim() else t
}

/** "THE ONDELUNE YEAR · 2026", "THE ONDELUNE MONTH · DECEMBER 2026", "THE ONDELUNE YEARS · SINCE 2025". */
internal fun pressTitle(d: RecapData): String {
    val head = when (d.period) {
        RecapPeriod.YEAR -> "THE ONDELUNE YEAR"
        RecapPeriod.MONTH -> "THE ONDELUNE MONTH"
        RecapPeriod.ALL -> "THE ONDELUNE YEARS"
    }
    return head + " · " + d.stamp.uppercase(Locale.getDefault())
}

/** "A 7 p.m. listener · 3 new records". */
internal fun listenerSummary(d: RecapData): String {
    val n = d.discoveryCount
    return listenerLine(d.peakHour) + " · " + if (n > 0) plural(n, "new record") else "old favourites"
}

// ---------------------------------------------------------------- Fonts (the app's bundled serif and sans)

internal class PressType(val serif: Typeface, val italic: Typeface, val sans: Typeface) {
    val serifFamily: FontFamily = FontFamily(serif)
    val italicFamily: FontFamily = FontFamily(italic)
    val sansFamily: FontFamily = FontFamily(sans)
}

@Composable
internal fun rememberPressType(): PressType {
    val context = LocalContext.current
    return remember {
        PressType(
            SkinStore.font(context, "CormorantGaramond.ttf", 500) ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL),
            SkinStore.font(context, "CormorantGaramond-Italic.ttf", 500) ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC),
            SkinStore.font(context, "Jost.ttf", 400) ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )
    }
}

private fun seg01(p: Float, a: Float, b: Float): Float = ((p - a) / (b - a)).coerceIn(0f, 1f)

private fun ease01(x: Float): Float = FastOutSlowInEasing.transform(x.coerceIn(0f, 1f))

private fun Modifier.pressRise(enter: () -> Float, from: Float, to: Float): Modifier = this.graphicsLayer {
    val p = ease01(seg01(enter(), from, to))
    alpha = p
    translationY = (1f - p) * 12.dp.toPx()
}

// ---------------------------------------------------------------- The room: navy velvet, lamp beam, gold dust

@Composable
internal fun PressBackdrop(clock: () -> Float, glow: () -> Float) {
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val base = Brush.verticalGradient(listOf(NAVY_TOP, NAVY_MID, NAVY_DEEP))
                // Soft velvet folds: a few diagonal bands of light and shade.
                val folds = Brush.linearGradient(
                    0f to Color.Transparent,
                    0.18f to Color(0x14A0B4FF),
                    0.26f to Color(0x22000000),
                    0.44f to Color(0x10A0B4FF),
                    0.55f to Color(0x26000000),
                    0.72f to Color(0x12A0B4FF),
                    0.84f to Color(0x20000000),
                    1f to Color.Transparent,
                    start = Offset(0f, 0f),
                    end = Offset(w, h),
                )
                val lampC = Offset(w * 0.5f, -h * 0.02f)
                val beam = Brush.radialGradient(
                    listOf(Color(0x38F0C878), Color(0x14F0C878), Color.Transparent),
                    lampC,
                    h * 0.85f,
                )
                val pool = Brush.radialGradient(
                    listOf(Color(0x26F0C878), Color.Transparent),
                    Offset(w * 0.5f, h * 0.55f),
                    max(w, h) * 0.5f,
                )
                val vignette = Brush.radialGradient(
                    0.45f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.7f),
                    center = Offset(w / 2f, h * 0.48f),
                    radius = max(w, h) * 0.8f,
                )
                val n = 60
                val mx = FloatArray(n)
                val my = FloatArray(n)
                val ms = FloatArray(n)
                val mr = FloatArray(n)
                val mp = FloatArray(n)
                val rnd = java.util.Random(2026L)
                for (i in 0 until n) {
                    mx[i] = rnd.nextFloat()
                    my[i] = rnd.nextFloat()
                    ms[i] = 0.005f + 0.016f * rnd.nextFloat()
                    mr[i] = (0.6f + 1.5f * rnd.nextFloat()) * density
                    mp[i] = 6.2832f * rnd.nextFloat()
                }
                onDrawBehind {
                    drawRect(base)
                    drawRect(folds)
                    drawRect(beam)
                    val g = glow()
                    if (g > 0.005f) drawRect(pool, alpha = g.coerceIn(0f, 1f))
                    val t = clock()
                    for (i in 0 until n) {
                        var y = (my[i] - t * ms[i]) % 1f
                        if (y < 0f) y += 1f
                        val x = mx[i] + 0.012f * sin(t * 0.33f + mp[i])
                        val px = x * w
                        val py = y * h
                        // Only inside the lamp's cone, which widens as it falls.
                        val half = (py - lampC.y) * 0.42f + 1f
                        val across = abs(px - lampC.x)
                        val inBeam = (1f - across / half).coerceIn(0f, 1f)
                        if (inBeam <= 0f) continue
                        val twinkle = 0.55f + 0.45f * sin(t * 0.9f + mp[i] * 3f)
                        val a = inBeam * twinkle * (1f - (py / (h * 1.1f)).coerceIn(0f, 1f)) * 0.8f
                        drawCircle(PRESS_GOLD_BRIGHT.copy(alpha = a.coerceIn(0f, 1f)), mr[i], Offset(px, py))
                    }
                    drawRect(vignette)
                }
            },
    )
}

// ---------------------------------------------------------------- A measured scene frame

/**
 * Caps title at the top, a body centred in the remaining space (it scrolls rather than overlaps if a screen is
 * ever too short), and an optional footer that always sits below the body.
 */
@Composable
internal fun PressSceneFrame(
    title: String,
    enter: () -> Float,
    footer: String? = "Tap to continue",
    body: @Composable ColumnScope.() -> Unit,
) {
    val type = rememberPressType()
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(top = 44.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (title.isNotEmpty()) {
            Text(
                title.uppercase(Locale.getDefault()),
                color = PRESS_GOLD,
                fontFamily = type.serifFamily,
                fontSize = 15.sp,
                letterSpacing = 0.28.em,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().pressRise(enter, 0f, 0.2f),
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val minH = maxHeight
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = minH)
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
                content = body,
            )
        }
        if (footer != null) {
            Text(
                footer,
                color = PRESS_GOLD,
                fontFamily = type.italicFamily,
                fontSize = 17.sp,
                maxLines = 1,
                modifier = Modifier.pressRise(enter, 0.6f, 0.9f),
            )
        }
    }
}

// ---------------------------------------------------------------- 1. Intro: the brass press comes down

@Composable
internal fun PressIntroScene(
    d: RecapData,
    period: RecapPeriod,
    demo: Boolean,
    onPeriod: (RecapPeriod) -> Unit,
    onDemo: () -> Unit,
    onTitleTap: () -> Unit,
    enter: () -> Float,
    clock: () -> Float,
) {
    val type = rememberPressType()
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 52.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            pressTitle(d).substringBefore(" · "),
            color = PRESS_GOLD_BRIGHT,
            fontFamily = type.serifFamily,
            fontSize = 24.sp,
            letterSpacing = 0.22.em,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier
                .fillMaxWidth()
                .pressRise(enter, 0f, 0.2f)
                .tapAndHold(onTap = onTitleTap, onLongPress = onDemo),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.pressRise(enter, 0.05f, 0.3f)) {
            for (p in RecapPeriod.entries) Chip(p.label, p == period) { onPeriod(p) }
        }
        RecordPress(Modifier.fillMaxWidth().weight(1f), enter, clock, pressed = !d.empty)
        if (d.empty) {
            Text(
                "Your pressing begins tonight",
                color = PRESS_IVORY,
                fontFamily = type.serifFamily,
                fontSize = 26.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.pressRise(enter, 0.4f, 0.65f),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Play a few records and come back; the press waits for your music.",
                color = PRESS_IVORY_DIM,
                fontFamily = type.italicFamily,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.pressRise(enter, 0.5f, 0.75f),
            )
        } else {
            Text(
                if (demo) "A sample pressing, for a look around" else plural(d.plays, "play") + ", pressed into one record",
                color = PRESS_IVORY_DIM,
                fontFamily = type.italicFamily,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.pressRise(enter, 0.55f, 0.8f),
            )
        }
        if (demo || d.thin) {
            Text(
                if (demo) "Back to your own pressing" else "Preview with sample data",
                color = PRESS_GOLD_BRIGHT,
                fontFamily = type.sansFamily,
                fontSize = 13.sp,
                letterSpacing = 0.05.em,
                modifier = Modifier
                    .pressRise(enter, 0.6f, 0.85f)
                    .tap(onDemo)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }
        if (!d.empty) {
            Text(
                "Tap to continue",
                color = PRESS_GOLD,
                fontFamily = type.italicFamily,
                fontSize = 17.sp,
                modifier = Modifier.pressRise(enter, 0.7f, 1f),
            )
        }
    }
}

/** A brass record press: columns, a crossbar, and a ram whose platen comes down and presses the record. */
@Composable
private fun RecordPress(modifier: Modifier, enter: () -> Float, clock: () -> Float, pressed: Boolean) {
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val unit = min(w * 0.9f, h * 0.95f)
            val cx = w / 2f
            val baseY = h * 0.86f
            val discRx = unit * 0.40f
            val discRy = discRx * 0.24f
            val colX = discRx * 1.12f
            val topY = h * 0.08f
            val platenW = discRx * 1.9f
            val platenH = unit * 0.07f
            val contactY = baseY - discRy - platenH
            val upY = topY + unit * 0.12f
            val brassH = Brush.horizontalGradient(
                listOf(Color(0xFF5A3F18), Color(0xFFE9C780), Color(0xFFFFF0C4), Color(0xFFB8893F), Color(0xFF4A3212)),
                startX = cx - colX - unit * 0.05f,
                endX = cx + colX + unit * 0.05f,
            )
            val brassCol = Brush.horizontalGradient(
                listOf(Color(0xFF4A3212), Color(0xFFE2BE76), Color(0xFF6B4B1E)),
                startX = 0f,
                endX = unit * 0.05f,
            )
            val lacquer = Brush.verticalGradient(
                listOf(Color(0xFF2A2A30), LACQUER, Color(0xFF16161A)),
                startY = baseY - discRy,
                endY = baseY + discRy,
            )
            val label = Brush.radialGradient(
                listOf(Color(0xFFF6DFA0), Color(0xFFC99A4A), Color(0xFF8A6526)),
                Offset(cx, baseY),
                discRx * 0.4f,
            )
            val flash = Brush.radialGradient(
                listOf(Color(0x99FFE6A8), Color(0x33F0C878), Color.Transparent),
                Offset(cx, baseY - discRy),
                discRx * 1.6f,
            )
            val colW = unit * 0.05f
            onDrawBehind {
                val p = enter()
                val down = if (pressed) ease01(seg01(p, 0.12f, 0.42f)) else ease01(seg01(p, 0.12f, 0.42f)) * 0.55f
                val up = if (pressed) ease01(seg01(p, 0.6f, 0.95f)) * 0.55f else 0f
                val k = (down - up).coerceIn(0f, 1f)
                val platenY = upY + (contactY - upY) * k
                // Plinth.
                drawRect(Color(0xFF15120E), Offset(cx - colX - colW * 2f, baseY + discRy * 0.6f), Size((colX + colW * 2f) * 2f, unit * 0.08f))
                drawRect(brassH, Offset(cx - colX - colW * 2f, baseY + discRy * 0.6f), Size((colX + colW * 2f) * 2f, unit * 0.012f))
                // The record on the bed.
                drawOval(Color(0xFF000000), Offset(cx - discRx, baseY - discRy + discRy * 0.12f), Size(discRx * 2f, discRy * 2f))
                drawOval(lacquer, Offset(cx - discRx, baseY - discRy), Size(discRx * 2f, discRy * 2f))
                for (i in 1..6) {
                    val f = 0.45f + i * 0.085f
                    drawOval(
                        Color.White.copy(alpha = 0.05f),
                        Offset(cx - discRx * f, baseY - discRy * f),
                        Size(discRx * 2f * f, discRy * 2f * f),
                        style = Stroke(1f),
                    )
                }
                drawOval(label, Offset(cx - discRx * 0.36f, baseY - discRy * 0.36f), Size(discRx * 0.72f, discRy * 0.72f))
                // Columns.
                translate(cx - colX - colW / 2f, 0f) { drawRect(brassCol, Offset(0f, topY), Size(colW, baseY + discRy * 0.6f - topY)) }
                translate(cx + colX - colW / 2f, 0f) { drawRect(brassCol, Offset(0f, topY), Size(colW, baseY + discRy * 0.6f - topY)) }
                // Crossbar and the ram.
                drawRect(brassH, Offset(cx - colX - colW, topY - unit * 0.05f), Size((colX + colW) * 2f, unit * 0.07f))
                drawRect(brassH, Offset(cx - unit * 0.05f, topY), Size(unit * 0.1f, platenY - topY))
                // Platen.
                drawRect(brassH, Offset(cx - platenW / 2f, platenY), Size(platenW, platenH))
                drawRect(Color(0x66000000), Offset(cx - platenW / 2f, platenY + platenH * 0.82f), Size(platenW, platenH * 0.18f))
                // The press meets the record: a warm flash and a little steam of gold dust.
                val f = if (pressed) seg01(p, 0.38f, 0.48f) * (1f - seg01(p, 0.5f, 0.85f)) else 0f
                if (f > 0.005f) drawRect(flash, alpha = f)
                val glint = 0.5f + 0.5f * sin(clock() * 1.3f)
                drawCircle(PRESS_GOLD_BRIGHT.copy(alpha = 0.18f + 0.12f * glint), unit * 0.012f, Offset(cx - platenW * 0.3f, platenY + platenH * 0.3f))
            }
        },
    )
}

// ---------------------------------------------------------------- 2. Hours, etched into the run-out groove

@Composable
internal fun PressHoursScene(d: RecapData, enter: () -> Float, clock: () -> Float) {
    val type = rememberPressType()
    val hours = remember(d) { pressHours(d.totalMs) }
    PressSceneFrame("Etched in the run-out", enter) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(320.dp)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val r = min(w * 0.62f, h * 0.95f)
                    val cx = w / 2f
                    val cy = h * 0.5f + r * 0.55f
                    val lacquer = Brush.radialGradient(
                        listOf(Color(0xFF1C1C22), LACQUER, Color(0xFF020203)),
                        Offset(cx, cy),
                        r,
                    )
                    val sheen = Brush.sweepGradient(
                        0f to Color.Transparent,
                        0.08f to Color(0x55F0C878),
                        0.16f to Color.Transparent,
                        0.5f to Color.Transparent,
                        0.58f to Color(0x33F0C878),
                        0.66f to Color.Transparent,
                        1f to Color.Transparent,
                        center = Offset(cx, cy),
                    )
                    val labelR = r * 0.34f
                    val labelBrush = Brush.radialGradient(
                        listOf(Color(0xFFF6DFA0), Color(0xFFC99A4A), Color(0xFF7E5A20)),
                        Offset(cx, cy - labelR * 0.3f),
                        labelR * 1.2f,
                    )
                    val etchR = r * 0.46f
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = type.italic
                        textAlign = Paint.Align.CENTER
                        color = PRESS_GOLD_BRIGHT.toArgb()
                        letterSpacing = 0.04f
                        textSize = r * 0.16f
                    }
                    val arcLen = (etchR * Math.toRadians(120.0)).toFloat()
                    val tw = paint.measureText(hours)
                    if (tw > arcLen) paint.textSize = paint.textSize * arcLen / tw
                    val path = Path().apply {
                        addArc(RectF(cx - etchR, cy - etchR, cx + etchR, cy + etchR), 200f, 140f)
                    }
                    val shadowPaint = Paint(paint).apply { color = Color(0xAA000000).toArgb() }
                    onDrawBehind {
                        val p = enter()
                        val t = clock()
                        drawCircle(lacquer, r, Offset(cx, cy))
                        for (i in 0 until 28) {
                            val rr = labelR + (r - labelR) * (0.2f + i * 0.028f)
                            drawCircle(Color.White.copy(alpha = if (i % 3 == 0) 0.07f else 0.035f), rr, Offset(cx, cy), style = Stroke(1f))
                        }
                        rotate(t * 6f, Offset(cx, cy)) { drawCircle(sheen, r, Offset(cx, cy)) }
                        drawCircle(labelBrush, labelR, Offset(cx, cy))
                        // The etching: written in as the stylus passes.
                        val a = ease01(seg01(p, 0.15f, 0.7f))
                        if (a > 0.005f) {
                            paint.alpha = (255 * a).toInt()
                            shadowPaint.alpha = (170 * a).toInt()
                            drawIntoCanvas { c ->
                                c.nativeCanvas.drawTextOnPath(hours, path, 0f, 2f, shadowPaint)
                                c.nativeCanvas.drawTextOnPath(hours, path, 0f, 0f, paint)
                            }
                        }
                        val gx = cx + etchR * cos(Math.toRadians(200.0 + 140.0 * a).toFloat())
                        val gy = cy + etchR * sin(Math.toRadians(200.0 + 140.0 * a).toFloat())
                        if (a in 0.01f..0.99f) {
                            drawCircle(PRESS_GOLD_BRIGHT.copy(alpha = 0.35f), r * 0.04f, Offset(gx, gy))
                            drawCircle(PRESS_GOLD_BRIGHT, r * 0.01f, Offset(gx, gy))
                        }
                    }
                },
        )
        Spacer(Modifier.height(18.dp))
        Text(
            hours,
            color = PRESS_GOLD_BRIGHT,
            fontFamily = type.serifFamily,
            fontSize = 40.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.pressRise(enter, 0.5f, 0.75f),
        )
        Text(
            plural(d.plays, "play") + " " + d.period.ofWhat,
            color = PRESS_IVORY_DIM,
            fontFamily = type.italicFamily,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.pressRise(enter, 0.6f, 0.85f),
        )
    }
}

// ---------------------------------------------------------------- 3. Record of the year and Side A

@Composable
internal fun PressAlbumScene(d: RecapData, enter: () -> Float) {
    val type = rememberPressType()
    PressSceneFrame("Record " + d.period.ofWhat, enter) {
        val album = d.topAlbum
        if (album != null) {
            Text(
                album.title.ifBlank { "Untitled" },
                color = PRESS_GOLD_BRIGHT,
                fontFamily = type.serifFamily,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().pressRise(enter, 0.05f, 0.3f),
            )
            Text(
                listOf(album.artist, plural(album.plays, "play")).filter { it.isNotBlank() }.joinToString(" · "),
                color = PRESS_IVORY_DIM,
                fontFamily = type.italicFamily,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().pressRise(enter, 0.12f, 0.36f),
            )
            Spacer(Modifier.height(26.dp))
        }
        if (d.songs.isNotEmpty()) {
            Text(
                if (d.songs.size == 1) "SIDE A — YOUR ONE" else "SIDE A — YOUR " + numberWord(d.songs.size).uppercase(Locale.getDefault()),
                color = PRESS_GOLD,
                fontFamily = type.serifFamily,
                fontSize = 14.sp,
                letterSpacing = 0.2.em,
                maxLines = 1,
                modifier = Modifier.pressRise(enter, 0.2f, 0.42f),
            )
            Spacer(Modifier.height(12.dp))
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                d.songs.forEachIndexed { i, s ->
                    SongLine(i + 1, s, type, Modifier.pressRise(enter, 0.28f + i * 0.08f, 0.5f + i * 0.08f))
                }
            }
        }
    }
}

private fun numberWord(n: Int): String = when (n) {
    1 -> "one"
    2 -> "two"
    3 -> "three"
    4 -> "four"
    5 -> "five"
    else -> n.toString()
}

@Composable
private fun SongLine(n: Int, s: RecapSong, type: PressType, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            n.toString(),
            color = PRESS_GOLD,
            fontFamily = type.serifFamily,
            fontSize = 20.sp,
            maxLines = 1,
            modifier = Modifier.width(26.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                cleanTitle(s.title),
                color = PRESS_IVORY,
                fontFamily = type.serifFamily,
                fontSize = 19.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (s.artist.isNotBlank()) {
                Text(
                    s.artist,
                    color = PRESS_IVORY_DIM,
                    fontFamily = type.italicFamily,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            plural(s.plays, "play"),
            color = PRESS_GOLD,
            fontFamily = type.sansFamily,
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}

// ---------------------------------------------------------------- 4. When you listen

@Composable
internal fun PressWhenScene(d: RecapData, enter: () -> Float, clock: () -> Float) {
    val type = rememberPressType()
    PressSceneFrame("When you listen", enter) {
        val hours = d.hours
        val peak = d.peakHour
        Canvas(Modifier.fillMaxWidth().height(260.dp)) {
            val r = min(size.width, size.height) * 0.42f
            val c = Offset(size.width / 2f, size.height / 2f)
            var mx = 1L
            for (h in 0 until 24) if (hours[h] > mx) mx = hours[h]
            val p = ease01(seg01(enter(), 0.1f, 0.7f))
            val t = clock()
            drawCircle(PRESS_GOLD.copy(alpha = 0.35f), r * 0.42f, c, style = Stroke(1.2f))
            drawCircle(PRESS_GOLD.copy(alpha = 0.18f), r * 1.02f, c, style = Stroke(1f))
            for (h in 0 until 24) {
                val ang = Math.toRadians((h * 15.0) - 90.0)
                val ca = cos(ang).toFloat()
                val sa = sin(ang).toFloat()
                val frac = (hours[h].toFloat() / mx.toFloat()).coerceIn(0f, 1f) * p
                val r0 = r * 0.48f
                val r1 = r0 + (r * 0.5f) * max(frac, 0.02f)
                val isPeak = h == peak
                val col = if (isPeak) PRESS_GOLD_BRIGHT else PRESS_GOLD.copy(alpha = 0.55f)
                drawLine(col, Offset(c.x + ca * r0, c.y + sa * r0), Offset(c.x + ca * r1, c.y + sa * r1), strokeWidth = if (isPeak) r * 0.05f else r * 0.032f, cap = StrokeCap.Round)
            }
            val pa = Math.toRadians((peak * 15.0) - 90.0)
            val glow = 0.6f + 0.4f * sin(t * 1.4f)
            drawCircle(PRESS_GOLD_BRIGHT.copy(alpha = 0.25f * p * glow), r * 0.09f, Offset(c.x + cos(pa).toFloat() * r * 1.06f, c.y + sin(pa).toFloat() * r * 1.06f))
            drawCircle(PRESS_GOLD_BRIGHT.copy(alpha = p), r * 0.025f, Offset(c.x + cos(pa).toFloat() * r * 1.06f, c.y + sin(pa).toFloat() * r * 1.06f))
        }
        Spacer(Modifier.height(16.dp))
        Text(
            listenerLine(peak),
            color = PRESS_GOLD_BRIGHT,
            fontFamily = type.serifFamily,
            fontSize = 32.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.pressRise(enter, 0.45f, 0.7f),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            hourMood(peak),
            color = PRESS_IVORY_DIM,
            fontFamily = type.italicFamily,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.pressRise(enter, 0.55f, 0.8f),
        )
    }
}

// ---------------------------------------------------------------- 5. Artist and new records

@Composable
internal fun PressArtistScene(d: RecapData, enter: () -> Float) {
    val type = rememberPressType()
    PressSceneFrame("Artist " + d.period.ofWhat, enter) {
        val a = d.artist
        if (a != null) {
            Text(
                a.name,
                color = PRESS_GOLD_BRIGHT,
                fontFamily = type.serifFamily,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().pressRise(enter, 0.05f, 0.3f),
            )
            Text(
                plural(a.plays, "play") + " · " + pressHours(a.listenedMs),
                color = PRESS_IVORY_DIM,
                fontFamily = type.italicFamily,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.pressRise(enter, 0.12f, 0.36f),
            )
            Spacer(Modifier.height(24.dp))
            Spacer(Modifier.width(80.dp).height(1.dp).graphicsLayer { alpha = 0.6f }.drawWithCache { onDrawBehind { drawRect(PRESS_GOLD) } })
            Spacer(Modifier.height(24.dp))
        }
        Text(
            "NEW RECORDS",
            color = PRESS_GOLD,
            fontFamily = type.serifFamily,
            fontSize = 14.sp,
            letterSpacing = 0.2.em,
            maxLines = 1,
            modifier = Modifier.pressRise(enter, 0.3f, 0.5f),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (d.discoveryCount > 0) plural(d.discoveryCount, "new record") + ", heard for the first time" else "Old favourites only, this time",
            color = PRESS_IVORY,
            fontFamily = type.italicFamily,
            fontSize = 19.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.pressRise(enter, 0.35f, 0.55f),
        )
        if (d.discoveries.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                d.discoveries.take(4).forEachIndexed { i, r ->
                    Text(
                        if (r.artist.isNotBlank()) r.title + " — " + r.artist else r.title,
                        color = PRESS_IVORY_DIM,
                        fontFamily = type.serifFamily,
                        fontSize = 17.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().pressRise(enter, 0.45f + i * 0.08f, 0.65f + i * 0.08f),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 6. The print

private const val K_TITLE = 0
private const val K_PRESSED = 1
private const val K_SIDE = 2
private const val K_SONG = 3
private const val K_HOURS = 4
private const val K_STAT = 5
private const val K_RULE = 6
private const val K_LISTENER = 7
private const val K_EMPTY = 8

private class PLine(val text: String, val kind: Int)

private class Placed(val layout: TextLayoutResult?, val x: Float, val y: Float, val w: Float)

/**
 * The final print: a black lacquer record on navy velvet with a gold label, its text measured into the label's
 * circle (the song list splits around the spindle hole to balance the two halves, and everything shrinks
 * together until it fits). Draws at any size, centred in the largest square that fits; also used for the
 * square share image (v0.9.5 T7).
 */
@Composable
fun GoldPressingPrint(data: RecapData, modifier: Modifier = Modifier) {
    // v0.9.6 RC1: with the print plate installed, the square crop of the plate plus the same label text.
    if (RecapPlates.has(LocalContext.current, RecapPlates.PRINT)) {
        PlatePrintSquare(data, modifier)
        return
    }
    SideEffect { PrintRing.reset() }
    val type = rememberPressType()
    val measurer = rememberTextMeasurer()
    val name = data.name.ifBlank { "Ansh" }
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val side = min(w, h)
            val cx = w / 2f
            val cy = h / 2f
            val recR = side * 0.47f
            val labR = recR * 0.64f
            val px1 = Density(density, 1f)
            val velvet = Brush.radialGradient(
                listOf(Color(0xFF1A2A5E), NAVY_MID, NAVY_DEEP),
                Offset(cx, cy - side * 0.1f),
                max(w, h) * 0.8f,
            )
            val folds = Brush.linearGradient(
                0f to Color.Transparent,
                0.2f to Color(0x18A0B4FF),
                0.3f to Color(0x26000000),
                0.5f to Color(0x14A0B4FF),
                0.62f to Color(0x2A000000),
                0.8f to Color(0x16A0B4FF),
                1f to Color.Transparent,
                start = Offset(0f, h),
                end = Offset(w, 0f),
            )
            val lacquer = Brush.radialGradient(
                listOf(Color(0xFF1E1E24), LACQUER, Color(0xFF020203)),
                Offset(cx, cy),
                recR,
            )
            val sheen = Brush.sweepGradient(
                0f to Color.Transparent,
                0.07f to Color(0x66F0C878),
                0.14f to Color.Transparent,
                0.5f to Color.Transparent,
                0.57f to Color(0x44F0C878),
                0.64f to Color.Transparent,
                1f to Color.Transparent,
                center = Offset(cx, cy),
            )
            val gold = Brush.radialGradient(
                listOf(Color(0xFFF8E3A8), Color(0xFFE0B964), Color(0xFFB98A3C), Color(0xFF8E6628)),
                Offset(cx - labR * 0.25f, cy - labR * 0.3f),
                labR * 1.5f,
            )
            val goldSheen = Brush.sweepGradient(
                0f to Color(0x00FFFFFF),
                0.15f to Color(0x30FFF4D0),
                0.3f to Color(0x00FFFFFF),
                0.65f to Color(0x22FFF4D0),
                0.8f to Color(0x00FFFFFF),
                1f to Color(0x00FFFFFF),
                center = Offset(cx, cy),
            )

            // Rim text along the top of the label.
            val rim = "ONDELUNE · MUSIC BY MOONLIGHT · NO. 1 OF 1"
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = type.serif
                color = LABEL_INK_DARK.toArgb()
                letterSpacing = 0.18f
                textSize = labR * 0.075f
            }
            val rimR = labR * 0.87f
            val maxArc = (rimR * Math.toRadians(250.0)).toFloat()
            var rimW = rimPaint.measureText(rim)
            if (rimW > maxArc) {
                rimPaint.textSize = rimPaint.textSize * maxArc / rimW
                rimW = rimPaint.measureText(rim)
            }
            val sweep = (rimW / rimR * 57.29578f).coerceAtMost(330f)
            val rimPath = Path().apply {
                addArc(RectF(cx - rimR, cy - rimR, cx + rimR, cy + rimR), 270f - sweep / 2f, sweep)
            }

            // The label's text, measured into the circle inside the rim text.
            val lines = buildLines(data, name)
            val inner = labR * 0.78f
            val hole = labR * 0.055f
            val placed = layoutLabel(measurer, type, px1, lines, cx, cy, inner, hole + labR * 0.07f)

            onDrawBehind {
                drawRect(velvet)
                drawRect(folds)
                // Shadow of the record on the velvet.
                drawCircle(Color(0x88000000), recR * 1.03f, Offset(cx + recR * 0.03f, cy + recR * 0.05f))
                drawCircle(lacquer, recR, Offset(cx, cy))
                for (i in 0 until 40) {
                    val rr = labR * 1.04f + (recR * 0.97f - labR * 1.04f) * (i / 39f)
                    drawCircle(Color.White.copy(alpha = if (i % 4 == 0) 0.07f else 0.03f), rr, Offset(cx, cy), style = Stroke(1f))
                }
                drawCircle(sheen, recR, Offset(cx, cy))
                drawCircle(Color.White.copy(alpha = 0.12f), recR, Offset(cx, cy), style = Stroke(1.5f))
                // The gold label.
                drawCircle(gold, labR, Offset(cx, cy))
                drawCircle(goldSheen, labR, Offset(cx, cy))
                drawCircle(LABEL_INK_DARK.copy(alpha = 0.35f), labR * 0.985f, Offset(cx, cy), style = Stroke(max(1f, labR * 0.008f)))
                drawCircle(LABEL_INK_DARK.copy(alpha = 0.25f), labR * 0.8f, Offset(cx, cy), style = Stroke(max(0.8f, labR * 0.004f)))
                drawIntoCanvas { c -> c.nativeCanvas.drawTextOnPath(rim, rimPath, 0f, 0f, rimPaint) }
                for (i in placed.indices) {
                    val pl = placed[i]
                    val lay = pl.layout
                    if (lay != null) {
                        drawText(lay, topLeft = Offset(pl.x, pl.y))
                    } else {
                        drawLine(LABEL_INK_DARK.copy(alpha = 0.6f), Offset(cx - pl.w / 2f, pl.y), Offset(cx + pl.w / 2f, pl.y), strokeWidth = max(1f, labR * 0.005f))
                    }
                }
                // The spindle hole.
                drawCircle(Color(0xFF050505), hole, Offset(cx, cy))
                drawCircle(Color(0x55FFF0C0), hole, Offset(cx, cy), style = Stroke(max(1f, hole * 0.12f)))
            }
        },
    )
}

private fun buildLines(d: RecapData, name: String): Pair<List<PLine>, List<PLine>> {
    val head = ArrayList<PLine>()
    head += PLine(pressTitle(d), K_TITLE)
    head += PLine("Pressed for $name", K_PRESSED)
    val tail = ArrayList<PLine>()
    if (d.empty) {
        tail += PLine("Your pressing begins tonight", K_EMPTY)
        return head to tail
    }
    if (d.songs.isNotEmpty()) {
        head += PLine(
            if (d.songs.size == 1) "SIDE A — YOUR ONE" else "SIDE A — YOUR " + numberWord(d.songs.size).uppercase(Locale.getDefault()),
            K_SIDE,
        )
        d.songs.forEachIndexed { i, s ->
            val t = cleanTitle(s.title)
            head += PLine(if (s.artist.isNotBlank()) "${i + 1}  $t — ${s.artist}" else "${i + 1}  $t", K_SONG)
        }
    }
    tail += PLine(pressHours(d.totalMs), K_HOURS)
    val ofWhat = d.period.ofWhat
    d.topAlbum?.let { tail += PLine("Record $ofWhat: ${it.title} (${plural(it.plays, "play")})", K_STAT) }
    d.artist?.let { tail += PLine("Artist: ${it.name} (${plural(it.plays, "play")})", K_STAT) }
    tail += PLine("", K_RULE)
    tail += PLine(listenerSummary(d), K_LISTENER)
    return head to tail
}

private fun styleFor(kind: Int, px: Float, type: PressType, dens: Float): TextStyle {
    fun s(f: Float): TextUnit = (px * f / dens).sp
    return when (kind) {
        K_TITLE -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.serifFamily, fontSize = s(0.105f), letterSpacing = 0.02.em, textAlign = TextAlign.Center)
        K_PRESSED -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.italicFamily, fontSize = s(0.12f), textAlign = TextAlign.Center)
        K_SIDE -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.serifFamily, fontSize = s(0.075f), letterSpacing = 0.12.em, textAlign = TextAlign.Center)
        K_SONG -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.serifFamily, fontSize = s(0.085f), textAlign = TextAlign.Center)
        K_HOURS -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.italicFamily, fontSize = s(0.12f), textAlign = TextAlign.Center)
        K_STAT -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.serifFamily, fontSize = s(0.078f), textAlign = TextAlign.Center)
        K_LISTENER -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.italicFamily, fontSize = s(0.08f), textAlign = TextAlign.Center)
        else -> TextStyle(color = LABEL_INK_DARK, fontFamily = type.italicFamily, fontSize = s(0.11f), textAlign = TextAlign.Center)
    }
}

/**
 * Places the label's lines: a top block (ending just above the hole) and a bottom block (starting just below),
 * the songs split between them for balance. Every line must lie inside the circle of radius [inner] with room to
 * read; if not, every size shrinks together and the layout is tried again. Lines too long for their chord end in
 * an ellipsis.
 */
private fun layoutLabel(
    measurer: TextMeasurer,
    type: PressType,
    dens: Density,
    lines: Pair<List<PLine>, List<PLine>>,
    cx: Float,
    cy: Float,
    inner: Float,
    gap: Float,
): List<Placed> {
    if (inner <= 2f) return emptyList()
    val head = lines.first.filter { it.kind != K_SONG }
    val songs = lines.first.filter { it.kind == K_SONG }
    val tail = lines.second
    var scale = 1f
    var best: List<Placed> = emptyList()
    for (attempt in 0 until 12) {
        val px = inner * scale
        val lead = px * 0.022f
        fun heightOf(l: PLine): Float {
            if (l.kind == K_RULE) return px * 0.05f
            val r = measurer.measure(
                text = "Ag",
                style = styleFor(l.kind, px, type, dens.density),
                maxLines = 1,
                density = dens,
            )
            return r.size.height.toFloat()
        }
        val hHead = head.map { heightOf(it) }
        val hSong = songs.map { heightOf(it) }
        val hTail = tail.map { heightOf(it) }
        fun sum(a: List<Float>, from: Int, to: Int): Float {
            var s = 0f
            for (i in from until to) s += a[i] + lead
            return s
        }
        // Choose how many songs sit above the hole so the two halves are as even as possible.
        var split = songs.size
        var bestMax = Float.MAX_VALUE
        for (k in 0..songs.size) {
            val top = sum(hHead, 0, hHead.size) + sum(hSong, 0, k)
            val bot = sum(hSong, k, hSong.size) + sum(hTail, 0, hTail.size)
            val m = max(top, bot)
            if (m < bestMax - 0.5f) {
                bestMax = m
                split = k
            }
        }
        val topLines = head + songs.subList(0, split)
        val topH = hHead + hSong.subList(0, split)
        val botLines = songs.subList(split, songs.size) + tail
        val botH = hSong.subList(split, hSong.size) + hTail
        val out = ArrayList<Placed>()
        var ok = true
        // Top block, stacked upward from the hole.
        var y = cy - gap
        val tmpTop = ArrayList<Placed>()
        for (i in topLines.indices.reversed()) {
            val lh = topH[i]
            val top = y - lh
            val p = place(measurer, type, dens, topLines[i], px, cx, cy, inner, top, lh) ?: run { ok = false; null }
            if (!ok || p == null) break
            tmpTop += p
            y = top - lead
        }
        if (ok) {
            for (i in tmpTop.indices.reversed()) out += tmpTop[i]
            y = cy + gap
            for (i in botLines.indices) {
                val lh = botH[i]
                val p = place(measurer, type, dens, botLines[i], px, cx, cy, inner, y, lh)
                if (p == null) {
                    ok = false
                    break
                }
                out += p
                y += lh + lead
            }
        }
        if (ok) return out
        best = out
        scale *= 0.9f
    }
    return best
}

private fun place(
    measurer: TextMeasurer,
    type: PressType,
    dens: Density,
    l: PLine,
    px: Float,
    cx: Float,
    cy: Float,
    inner: Float,
    top: Float,
    lh: Float,
): Placed? {
    val far = max(abs(top - cy), abs(top + lh - cy))
    if (far >= inner) return null
    val chord = 2f * sqrt(inner * inner - far * far)
    val minChord = if (l.kind == K_SONG || l.kind == K_STAT) inner * 0.95f else inner * 0.6f
    if (chord < minChord) return null
    val avail = (chord * 0.94f).toInt().coerceAtLeast(1)
    if (l.kind == K_RULE) return Placed(null, cx, top + lh / 2f, min(avail.toFloat(), inner * 0.5f))
    val r = measurer.measure(
        text = l.text,
        style = styleFor(l.kind, px, type, dens.density),
        overflow = TextOverflow.Ellipsis,
        softWrap = true,
        maxLines = 1,
        constraints = Constraints(minWidth = 0, maxWidth = avail),
        density = dens,
    )
    return Placed(r, cx - r.size.width / 2f, top, r.size.width.toFloat())
}

/** The final scene's print area: the print, fitted and gently rising in. */
@Composable
internal fun PressPrintArea(d: RecapData, enter: () -> Float, modifier: Modifier) {
    GoldPressingPrint(
        d,
        modifier.graphicsLayer {
            val p = ease01(seg01(enter(), 0f, 0.5f))
            alpha = p
            translationY = (1f - p) * 30.dp.toPx()
            val s = 0.95f + 0.05f * p
            scaleX = s
            scaleY = s
        },
    )
}
