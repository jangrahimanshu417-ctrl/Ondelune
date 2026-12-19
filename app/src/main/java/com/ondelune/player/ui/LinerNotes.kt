package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.eggs.EggAward
import com.ondelune.player.eggs.Eggs
import com.ondelune.player.history.ListenHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.random.Random

/*
 * v0.9.5 T8 — the easter eggs layer (watchers, rain, awards) and the secret "Liner notes" page.
 * Entry: hold the Settings coin (the wordmark's long-press already opens the settings).
 */

internal val EGG_GOLD = Color(0xFFD9B66A)
internal val EGG_GOLD_BRIGHT = Color(0xFFF3DDA0)
internal val EGG_GOLD_DEEP = Color(0xFF8A6A2E)
private val EGG_INK = Color(0xFF0B0B0E)

/** Watches the music for eggs and draws their quiet overlays; never blocks touches. */
@Composable
fun EggsLayer(state: AppState) {
    val ui = state.ui
    val now = state.now
    // The dead-wax etching (already in the app) counts as an egg once it has been seen.
    LaunchedEffect(ui.eggOpen) {
        if (ui.eggOpen) Eggs.markFound(Eggs.DEADWAX)
    }
    val title = state.current?.title ?: now.title
    val rain = now.isPlaying && Eggs.isRainTitle(title)
    LaunchedEffect(rain, now.mediaId) {
        if (rain) Eggs.markFound(Eggs.RAIN)
    }
    // Gold disc: the song's 100th play (a play is written after 30 s, so look a little later).
    LaunchedEffect(now.mediaId, now.isPlaying) {
        val id = now.mediaId ?: return@LaunchedEffect
        if (!now.isPlaying) return@LaunchedEffect
        delay(40_000)
        try {
            if (id !in Prefs.eggGoldIds) {
                val n = ListenHistory.playCountOfMedia(id)
                if (n >= Eggs.GOLD_PLAYS) {
                    Prefs.eggGoldIds = Prefs.eggGoldIds + id
                    Eggs.markFound(Eggs.GOLD)
                    val t = state.current?.title ?: now.title
                    Eggs.show(Eggs.GOLD, "${Eggs.GOLD_PLAYS} plays · $t")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }
    // 33⅓ hours medallion and the midnight session, checked quietly while music plays.
    LaunchedEffect(now.isPlaying) {
        if (!now.isPlaying) return@LaunchedEffect
        var sinceHours = Long.MAX_VALUE / 2
        while (true) {
            try {
                if (!Eggs.isFound(Eggs.HOURS) && sinceHours >= 300_000L) {
                    sinceHours = 0L
                    val total = ListenHistory.totalListenedMs(0L, Long.MAX_VALUE)
                    if (total >= Eggs.HOURS_MS && Eggs.markFound(Eggs.HOURS)) Eggs.show(Eggs.HOURS, "33⅓")
                }
                val nowMs = System.currentTimeMillis()
                val cal = Calendar.getInstance()
                if (cal.get(Calendar.HOUR_OF_DAY) == 0) {
                    val day = Eggs.dayKey(nowMs)
                    if (day.isNotEmpty() && Prefs.eggMidnightDay != day) {
                        Prefs.eggMidnightDay = day
                        Eggs.markFound(Eggs.MIDNIGHT)
                        Eggs.show(Eggs.MIDNIGHT, "Midnight session")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (ignored: Exception) {
            }
            delay(20_000)
            sinceHours += 20_000L
        }
    }

    val covered = ui.rearOpen || ui.crateOpen || ui.eggOpen || ui.lookOpen || ui.wallOpen || Eggs.linerOpen || HallUi.open || MondayUi.open
    RainOverlay(rain && !covered)
    if (Eggs.linerOpen) LinerNotesPage()
    // Drawn over the Liner notes page, so the maker's mark found there is seen (it never takes touches).
    val award = Eggs.award
    if (award != null) AwardOverlay(award)
}

// ---------------------------------------------------------------- Rain

private class Streak(val x: Float, val phase: Float, val speed: Float, val len: Float, val a: Float)

@Composable
private fun RainOverlay(on: Boolean) {
    val reduce = rememberReduceMotion()
    val shown by animateFloatAsState(if (on && !reduce) 1f else 0f, tween(1800), label = "rain")
    if (shown < 0.01f) return
    val streaks = remember {
        val r = Random(33)
        List(70) { Streak(r.nextFloat(), r.nextFloat(), 0.7f + r.nextFloat() * 0.6f, 0.04f + r.nextFloat() * 0.06f, 0.4f + r.nextFloat() * 0.6f) }
    }
    val clock = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            clock.snapTo(0f)
            clock.animateTo(1f, tween(1600, easing = LinearEasing))
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = clock.value
        val w = size.width
        val h = size.height
        val slant = w * 0.035f
        val stroke = 1.dp.toPx()
        for (s in streaks) {
            val p = (s.phase + t * s.speed) % 1f
            val y = p * h * 1.2f - h * 0.1f
            val x = s.x * (w + slant) - slant * p
            val l = s.len * h
            drawLine(
                Color(0xFFCFD8E6).copy(alpha = 0.10f * s.a * shown),
                Offset(x, y),
                Offset(x - slant * s.len, y + l),
                stroke,
            )
        }
    }
}

// ---------------------------------------------------------------- Awards

@Composable
internal fun AwardOverlay(award: EggAward) {
    val skin = LocalSkin.current
    // 2.0.6: the midnight moon is a photographed crescent (assets/egg_moon.webp, its disc 0.894 of the picture's
    // half-width), not a drawn disc with a dark disc over it.
    val ctx = LocalContext.current
    // v2.2.0 final2: decoded off the main thread, and only for the moon (it was decoded on the UI thread for every award).
    val moonPic: ImageBitmap? by produceState<ImageBitmap?>(null, award.kind) {
        if (award.kind == Eggs.MIDNIGHT) {
            value = withContext(Dispatchers.IO) {
                runCatching { ctx.assets.open("egg_moon.webp").use { android.graphics.BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
            }
        }
    }
    val fade = remember(award) { Animatable(0f) }
    val rise = remember(award) { Animatable(0f) }
    LaunchedEffect(award) {
        val hold = if (award.kind == Eggs.MIDNIGHT) 7000L else 4500L
        try {
            fade.animateTo(1f, tween(1200))
            if (award.kind == Eggs.MIDNIGHT) rise.animateTo(1f, tween(4000)) else delay(0)
            delay(hold)
            fade.animateTo(0f, tween(1500))
        } finally {
            if (Eggs.award === award) Eggs.award = null
        }
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }, contentAlignment = Alignment.Center) {
        when (award.kind) {
            Eggs.MIDNIGHT -> {
                // The lamp dims, a moon rises, a small stamp.
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Color.Black.copy(alpha = 0.38f))
                    val r = size.minDimension * 0.06f
                    val c = Offset(size.width * 0.78f, size.height * (0.32f - 0.14f * rise.value))
                    drawCircle(
                        Brush.radialGradient(listOf(EGG_GOLD_BRIGHT.copy(alpha = if (moonPic != null) 0.12f else 0.22f), Color.Transparent), c, r * 2.6f),
                        r * 2.6f,
                        c,
                    )
                    val pic = moonPic
                    if (pic != null) {
                        val half = r * 1.15f / 0.894f
                        drawImage(
                            pic,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(pic.width, pic.height),
                            dstOffset = IntOffset((c.x - half).toInt(), (c.y - half).toInt()),
                            dstSize = IntSize((half * 2f).toInt(), (half * 2f).toInt()),
                            filterQuality = FilterQuality.High,
                        )
                    } else {
                        drawCircle(Color(0xFFF1E6C8), r, c)
                        drawCircle(Color(0xFF0E0F14), r * 0.92f, c + Offset(r * 0.45f, -r * 0.18f))
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 150.dp)
                        .graphicsLayer { rotationZ = -4f }
                        .border(1.dp, EGG_GOLD.copy(alpha = 0.8f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        "Midnight session".uppercase(),
                        color = EGG_GOLD,
                        fontFamily = skin.display,
                        fontSize = 13.sp,
                        letterSpacing = 3.sp,
                    )
                }
            }
            Eggs.HOURS -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val c = center
                        val r = size.minDimension / 2f
                        drawCircle(Color.Black.copy(alpha = 0.5f), r, c + Offset(0f, 4.dp.toPx()))
                        drawCircle(
                            Brush.sweepGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD, EGG_GOLD_DEEP, EGG_GOLD, EGG_GOLD_BRIGHT, EGG_GOLD_DEEP, EGG_GOLD_BRIGHT), c),
                            r,
                            c,
                        )
                        drawCircle(EGG_GOLD_DEEP, r * 0.86f, c, style = Stroke(1.2.dp.toPx()))
                        drawCircle(
                            Brush.radialGradient(listOf(Color(0xFFC9A257), Color(0xFF9C7838)), c - Offset(r * 0.3f, r * 0.3f), r),
                            r * 0.8f,
                            c,
                        )
                        for (k in 0 until 60) {
                            val a = Math.toRadians(k * 6.0)
                            val dx = kotlin.math.cos(a).toFloat()
                            val dy = kotlin.math.sin(a).toFloat()
                            drawLine(EGG_GOLD_DEEP.copy(alpha = 0.7f), c + Offset(dx * r * 0.88f, dy * r * 0.88f), c + Offset(dx * r * 0.95f, dy * r * 0.95f), 1f)
                        }
                    }
                    Embossed("33⅓", 40, skin.display)
                }
                Spacer(Modifier.height(10.dp))
                Text("hours by moonlight", color = EGG_GOLD, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
            }
            Eggs.MAKER -> Box(
                Modifier
                    .background(Color(0xE6101014), RoundedCornerShape(6.dp))
                    .border(1.dp, EGG_GOLD_DEEP, RoundedCornerShape(6.dp))
                    .padding(horizontal = 22.dp, vertical = 16.dp),
            ) {
                Embossed(award.text, 17, skin.displayItalic)
            }
            else -> if (isHallAward(award.kind)) HallAwardPlaque(award.kind, award.text) else GoldDiscPlaque(award.text)
        }
    }
}

@Composable
private fun Embossed(text: String, sizeSp: Int, family: androidx.compose.ui.text.font.FontFamily) {
    Box {
        Text(text, color = Color.Black.copy(alpha = 0.55f), fontFamily = family, fontSize = sizeSp.sp, modifier = Modifier.offset(1.dp, 1.dp), textAlign = TextAlign.Center)
        Text(text, color = Color.White.copy(alpha = 0.35f), fontFamily = family, fontSize = sizeSp.sp, modifier = Modifier.offset((-0.6).dp, (-0.6).dp), textAlign = TextAlign.Center)
        Text(text, color = EGG_GOLD, fontFamily = family, fontSize = sizeSp.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GoldDiscPlaque(text: String) {
    val skin = LocalSkin.current
    Column(
        Modifier
            .width(240.dp)
            .background(Brush.verticalGradient(listOf(Color(0xFF1A1714), Color(0xFF0D0C0B))), RoundedCornerShape(4.dp))
            .border(2.dp, Brush.linearGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD_DEEP, EGG_GOLD)), RoundedCornerShape(4.dp))
            .padding(10.dp)
            .background(Color(0xFF12161F), RoundedCornerShape(2.dp))
            .padding(vertical = 18.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(150.dp)) { drawDisc(gold = true, alpha = 1f) }
        Spacer(Modifier.height(14.dp))
        Text(
            text,
            color = EGG_GOLD,
            fontFamily = skin.display,
            fontSize = 15.sp,
            letterSpacing = 0.8.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A record drawn in code: gold (the award) or black with a gold label. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDisc(gold: Boolean, alpha: Float, labelText: Boolean = false) {
    val c = center
    val r = size.minDimension / 2f
    val base = if (gold) listOf(Color(0xFFE9CD86), Color(0xFFB08A45), Color(0xFF7D5E2A)) else listOf(Color(0xFF1B1B1F), Color(0xFF09090B))
    drawCircle(Brush.radialGradient(base, c, r), r, c, alpha = alpha)
    val groove = if (gold) Color(0xFF6E5122) else Color(0xFF2A2A30)
    var rr = r * 0.97f
    while (rr > r * 0.40f) {
        drawCircle(groove.copy(alpha = 0.35f * alpha), rr, c, style = Stroke(0.6f))
        rr -= r * 0.035f
    }
    drawArc(
        Color.White.copy(alpha = (if (gold) 0.22f else 0.08f) * alpha),
        startAngle = 200f, sweepAngle = 40f, useCenter = true,
        topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2f, r * 2f),
    )
    drawArc(
        Color.White.copy(alpha = (if (gold) 0.16f else 0.06f) * alpha),
        startAngle = 20f, sweepAngle = 40f, useCenter = true,
        topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2f, r * 2f),
    )
    val lr = r * 0.34f
    drawCircle(Brush.radialGradient(listOf(EGG_GOLD_BRIGHT, EGG_GOLD, EGG_GOLD_DEEP), c - Offset(lr * 0.3f, lr * 0.3f), lr * 1.4f), lr, c, alpha = alpha)
    drawCircle(EGG_GOLD_DEEP.copy(alpha = 0.6f * alpha), lr * 0.92f, c, style = Stroke(0.8f))
    drawCircle(Color(0xFF0A0A0C).copy(alpha = alpha), r * 0.025f + 1f, c)
    if (labelText) {
        // The tiny maker's mark: a small diamond under the spindle.
        val m = c + Offset(0f, lr * 0.55f)
        val d = lr * 0.09f
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(m.x, m.y - d)
            lineTo(m.x + d, m.y)
            lineTo(m.x, m.y + d)
            lineTo(m.x - d, m.y)
            close()
        }
        drawPath(path, EGG_GOLD_DEEP.copy(alpha = alpha))
    }
}

/**
 * A record whose label carries the tiny maker's mark: five taps on the mark within a few seconds reveal
 * "Made by hand · Himanshu Jangra (Ansh)" (the maker's mark egg). Used by the ceremony and the Liner notes.
 */
@Composable
fun MakersMarkRecord(size: Dp, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val taps = remember { mutableIntStateOf(0) }
    val first = remember { mutableLongStateOf(0L) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { drawDisc(gold = false, alpha = 1f, labelText = true) }
        Box(
            Modifier
                .offset(y = size * 0.5f * 0.34f * 0.55f)
                .size(36.dp)
                .pointerTapAll {
                    val t = System.currentTimeMillis()
                    if (t - first.longValue > 4000L) {
                        first.longValue = t
                        taps.intValue = 0
                    }
                    taps.intValue += 1
                    if (taps.intValue >= 5) {
                        taps.intValue = 0
                        first.longValue = 0L
                        runCatching { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
                        Eggs.markFound(Eggs.MAKER)
                        Eggs.show(Eggs.MAKER, "Made by hand · Himanshu Jangra (Ansh)")
                    }
                },
        )
    }
}

private fun Modifier.pointerTapAll(onTap: () -> Unit): Modifier =
    this.pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }

// ---------------------------------------------------------------- Liner notes

@Composable
private fun LinerNotesPage() {
    val skin = LocalSkin.current
    val prefsVersion by Prefs.version.collectAsState()
    val found = remember(prefsVersion) { Eggs.foundMap() }
    BackHandler { Eggs.linerOpen = false }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xF20B0B0E), Color(0xFA060607))))
            .pointerTapAll { },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("LINER NOTES", color = EGG_GOLD, fontFamily = skin.display, fontSize = 26.sp, letterSpacing = 5.sp)
            Spacer(Modifier.height(6.dp))
            Text("found in the grooves", color = EGG_GOLD.copy(alpha = 0.7f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            Text("—  ◆  —", color = EGG_GOLD_DEEP, fontSize = 11.sp)
            Spacer(Modifier.height(22.dp))
            for (egg in Eggs.ALL) {
                val at = found[egg.id]
                EggRow(egg.title, egg.line, at)
                Spacer(Modifier.height(14.dp))
            }
            Spacer(Modifier.height(18.dp))
            MakersMarkRecord(120.dp)
            Spacer(Modifier.height(10.dp))
            Text(
                "${found.size} of ${Eggs.ALL.size} found",
                color = EGG_GOLD.copy(alpha = 0.6f),
                fontFamily = skin.body,
                fontSize = 11.sp,
                letterSpacing = 2.sp,
            )
            Spacer(Modifier.height(26.dp))
            Text(
                "Close",
                color = EGG_GOLD,
                fontFamily = skin.display,
                fontSize = 16.sp,
                letterSpacing = 2.sp,
                modifier = Modifier.pointerTapAll { Eggs.linerOpen = false }.padding(12.dp),
            )
        }
    }
}

@Composable
private fun EggRow(title: String, line: String, foundAt: Long?) {
    val skin = LocalSkin.current
    val isFound = foundAt != null
    Row(
        Modifier
            .fillMaxWidth()
            .border(0.6.dp, (if (isFound) EGG_GOLD else Color.White).copy(alpha = if (isFound) 0.35f else 0.06f), RoundedCornerShape(4.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                if (isFound) {
                    drawDisc(gold = true, alpha = 1f)
                } else {
                    drawCircle(Color.White.copy(alpha = 0.05f), size.minDimension / 2f)
                    drawCircle(Color.White.copy(alpha = 0.08f), size.minDimension / 2f, style = Stroke(1f))
                }
            }
            if (!isFound) Text("?", color = Color.White.copy(alpha = 0.25f), fontFamily = skin.display, fontSize = 18.sp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (isFound) title else "? ? ?",
                color = if (isFound) EGG_GOLD else Color.White.copy(alpha = 0.18f),
                fontFamily = skin.display,
                fontSize = 17.sp,
                letterSpacing = 0.6.sp,
            )
            Text(
                if (isFound) line else "Not yet found",
                color = if (isFound) EGG_GOLD.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.12f),
                fontFamily = skin.displayItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 13.sp,
            )
            if (isFound && foundAt != null && foundAt > 0L) {
                Text(
                    "Found ${Eggs.dateLabel(foundAt)}",
                    color = EGG_GOLD.copy(alpha = 0.5f),
                    fontFamily = skin.body,
                    fontSize = 10.sp,
                    letterSpacing = 1.2.sp,
                )
            }
        }
    }
}
