package com.ondelune.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.AnalysisService
import com.ondelune.player.audio.AuditProgress
import com.ondelune.player.audio.AuditResult
import com.ondelune.player.audio.AuditSeal
import com.ondelune.player.audio.AuditSummary
import com.ondelune.player.audio.LibraryAudit
import com.ondelune.player.library.Track
import com.ondelune.player.library.TrackQuality
import com.ondelune.player.mood.Mood
import com.ondelune.player.mood.MoodProgress
import com.ondelune.player.mood.MoodRunner
import com.ondelune.player.mood.MoodScheduler
import com.ondelune.player.mood.MoodStats
import com.ondelune.player.mood.MoodSummary
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/*
 * 2.16.0 REPORT: the two analysis reports, "The Library Audit" and "The Listening Report", printed like a gold-foil
 * booklet on dark velvet in the room's own type and accents (live text, no art plates). Opened from the Library
 * settings card (state.ui.report = "audit" / "mood"); Back and the close mark put them away. Read-only, except the
 * footer button that starts or stops the run (AnalysisService). Also the shared counts the settings rows use.
 */

private fun fmt(n: Int): String = "%,d".format(n)

private fun pct(n: Int, of: Int): Int = if (of <= 0) 0 else (n * 100f / of).roundToInt()

// ---------------------------------------------------------------- Shared counts (also used by RearPanel / LibraryAuditUi)

/** Mood engine counts over the library: [attempted] includes the tracks that could not be read ([failed]). */
internal data class MoodCounts(val total: Int, val attempted: Int, val failed: Int) {
    val listened: Int get() = attempted - failed
    val toListen: Int get() = (total - attempted).coerceAtLeast(0)
}

internal fun moodCountsOf(tracks: List<Track>?): MoodCounts {
    if (tracks == null) return MoodCounts(0, 0, 0)
    var attempted = 0
    var failed = 0
    for (t in tracks) {
        val m = Store.mood(t.id) ?: continue
        attempted++
        if (m.failed) failed++
    }
    return MoodCounts(tracks.size, attempted, failed)
}

/** Live: re-read every 2 s while a run goes on (Store does not bump its version for each mood it saves). */
@Composable
internal fun rememberMoodCounts(state: AppState, running: Boolean): MoodCounts {
    val lib = state.library
    val storeVersion by Store.version.collectAsState()
    val mood by MoodScheduler.progress.collectAsState()
    val initial = remember(lib) { moodCountsOf(lib?.tracks) }
    // 2.16.0: the cover screen's preview of the Library rows does not poll (LocalSettingsPreview).
    val poll = running && !LocalSettingsPreview.current
    val counts by produceState(initial, lib, storeVersion, mood, poll) {
        while (true) {
            value = withContext(Dispatchers.Default) { moodCountsOf(lib?.tracks) }
            if (!poll) break
            delay(2_000)
        }
    }
    return counts
}

internal class AuditIssue(val result: AuditResult, val kind: String, val line: String)

/** LibraryAudit.summary() for the report, each issue named (a damaged file that ends early is "Truncated"). */
internal class AuditFacts(
    val summary: AuditSummary,
    val truncated: Int,
    val damaged: Int,
    val counterfeit: Int,
    val healthy: Int,
    val issues: List<AuditIssue>,
)

internal fun auditFactsOf(sum: AuditSummary, tracks: List<Track>?): AuditFacts {
    // A file no longer in the library is left out of the list (LibraryAudit forgets deleted ones; a rescan may lag).
    val uris = tracks?.mapTo(HashSet()) { it.uri.toString() }
    val issues = ArrayList<AuditIssue>()
    var truncated = 0
    for (r in sum.issues) {
        if (uris != null && r.uri !in uris) continue
        issues += when (r.seal) {
            AuditSeal.DAMAGED -> if (r.note.contains("shorter")) {
                truncated++
                AuditIssue(r, "Truncated", "Shorter than its header says")
            } else {
                AuditIssue(r, "Damaged", r.sealLine())
            }
            AuditSeal.NOT_CHECKED -> AuditIssue(r, "Unreadable", r.sealLine())
            else -> AuditIssue(r, "Not a true master", r.masterLine() ?: "")
        }
    }
    return AuditFacts(
        summary = sum,
        truncated = truncated,
        damaged = (sum.damaged - truncated).coerceAtLeast(0),
        counterfeit = sum.from16Bit + sum.fromLowerRate,
        healthy = (sum.checked - sum.issues.size).coerceAtLeast(0),
        issues = issues,
    )
}

internal fun auditStateLine(running: Boolean, progress: AuditProgress, sum: AuditSummary): String = when {
    running -> if (progress.running && progress.total > 0) "Running · ${fmt(progress.done)} of ${fmt(progress.total)}" else "Running · starting"
    progress.stopped -> "Stopped · ${fmt(progress.done)} of ${fmt(progress.total)}" // 2.16.0 pass3-extras #8: stopped is not complete
    sum.checked == 0 && sum.lastRunAt == 0L -> "Not yet run"
    else -> "Complete"
}

/** The mood row's and the report's live state (MoodScheduler.progress: running / resting / user / lowBattery). */
internal fun moodStateLine(p: MoodProgress, userRun: Boolean, counts: MoodCounts): String {
    val heard = if (p.running) maxOf(p.done, counts.attempted) else counts.attempted
    return when {
        userRun || p.running -> "Running · ${fmt(heard)} of ${fmt(counts.total)}" + if (p.running && p.resting) " · on the charger" else ""
        counts.total == 0 -> "Waiting for your library"
        counts.attempted >= counts.total -> "Complete"
        counts.attempted == 0 && !p.lowBattery -> "Not yet started"
        p.lowBattery -> "Stopped · ${fmt(counts.attempted)} of ${fmt(counts.total)} · battery low"
        else -> "Stopped · ${fmt(counts.attempted)} of ${fmt(counts.total)}"
    }
}

/** "Listen now" through AnalysisService; with a low battery it says it will listen on the charger (MoodRunner queues that). */
internal fun startListening(context: android.content.Context, state: AppState) {
    val low = runCatching { MoodRunner.batteryLow(context) }.getOrDefault(false)
    AnalysisService.start(context, AnalysisService.MOOD)
    state.toast(if (low) "The battery is low — the mood engine will listen once it charges" else "The mood engine is listening")
}

// ---------------------------------------------------------------- The host

@Composable
fun AnalysisReportHost(state: AppState) {
    val kind = state.ui.report
    var lastKind by remember { mutableStateOf<String?>(null) }
    if (kind != null && kind != lastKind) SideEffect { lastKind = kind }
    BackHandler(enabled = kind != null) { state.ui.report = null }
    AnimatedVisibility(kind != null, enter = fadeIn(tween(340)), exit = fadeOut(tween(260))) {
        PanelTheme {
            when (kind ?: lastKind) {
                "audit" -> AuditReport(state)
                "mood" -> ListeningReport(state)
                else -> Box(Modifier.fillMaxSize())
            }
        }
    }
}

// ---------------------------------------------------------------- The booklet

@Composable
private fun Booklet(
    state: AppState,
    kicker: String,
    title: String,
    subtitle: String,
    stateLine: String,
    running: Boolean,
    footer: @Composable () -> Unit,
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit,
) {
    val skin = LocalSkin.current
    val velvetTop = lerp(skin.background, Color(0xFF0A0910), 0.74f)
    val glow = skin.accent
    Box(
        Modifier
            .fillMaxSize()
            // Takes every touch, like the Hall: nothing reaches the settings rows underneath.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .background(Brush.verticalGradient(listOf(velvetTop, Color(0xFF07070A), Color(0xFF040406))))
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(glow.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(size.width / 2f, 0f),
                        radius = size.maxDimension * 0.7f,
                    ),
                )
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 640.dp
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = if (wide) 36.dp else 14.dp, vertical = 52.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val frame = RoundedCornerShape(3.dp)
                Column(
                    Modifier
                        .widthIn(max = if (wide) 1120.dp else 640.dp)
                        .fillMaxWidth()
                        .border(1.dp, skin.accent.copy(alpha = 0.55f), frame)
                        .padding(4.dp)
                        .border(0.6.dp, skin.accent.copy(alpha = 0.22f), frame)
                        .background(Color.Black.copy(alpha = 0.18f), frame)
                        .padding(horizontal = if (wide) 40.dp else 20.dp, vertical = if (wide) 36.dp else 26.dp),
                ) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        SmallCaps(kicker, skin.accent, size = 10.sp, spacing = 3.4.sp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            title,
                            style = TextStyle(brush = Brush.linearGradient(listOf(skin.accentBright, skin.accent, skin.accentBright, skin.accent))),
                            fontFamily = skin.display,
                            fontSize = if (wide) 44.sp else 32.sp,
                            lineHeight = if (wide) 50.sp else 38.sp,
                            letterSpacing = 0.6.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            subtitle,
                            color = skin.textDim,
                            fontFamily = skin.displayItalic,
                            fontStyle = FontStyle.Italic,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                        Ornament(Modifier.width(if (wide) 360.dp else 240.dp))
                        Spacer(Modifier.height(14.dp))
                        StateLine(stateLine, running)
                    }
                    Spacer(Modifier.height(if (wide) 30.dp else 22.dp))
                    if (wide) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(44.dp)) {
                            Column(Modifier.weight(1f)) { left() }
                            Column(Modifier.weight(1f)) { right() }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth()) {
                            left()
                            right()
                        }
                    }
                    Spacer(Modifier.height(28.dp))
                    Ornament(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(18.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() }
                    Spacer(Modifier.height(16.dp))
                    SmallCaps(
                        "Ondelune · printed ${DateFormat.getDateInstance(DateFormat.LONG).format(Date())}",
                        skin.textDim.copy(alpha = 0.7f),
                        Modifier.align(Alignment.CenterHorizontally),
                        size = 8.sp,
                        spacing = 2.6.sp,
                    )
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.BACK, skin.accentBright, 18.dp) { state.ui.report = null }
            Spacer(Modifier.weight(1f))
            GlyphIcon(Glyph.CLOSE, skin.accentBright, 16.dp) { state.ui.report = null }
        }
    }
}

/** A hairline gold rule with a small lozenge at its centre. */
@Composable
private fun Ornament(modifier: Modifier) {
    val skin = LocalSkin.current
    val c = skin.accent
    val bright = skin.accentBright
    Canvas(modifier.height(9.dp)) {
        val y = size.height / 2f
        val gap = 9.dp.toPx()
        val mid = size.width / 2f
        drawLine(Brush.horizontalGradient(listOf(Color.Transparent, c.copy(alpha = 0.8f)), 0f, mid - gap), Offset(0f, y), Offset(mid - gap, y), 1f)
        drawLine(Brush.horizontalGradient(listOf(c.copy(alpha = 0.8f), Color.Transparent), mid + gap, size.width), Offset(mid + gap, y), Offset(size.width, y), 1f)
        val r = 3.5.dp.toPx()
        val p = Path().apply {
            moveTo(mid, y - r); lineTo(mid + r, y); lineTo(mid, y + r); lineTo(mid - r, y); close()
        }
        drawPath(p, bright)
        drawCircle(c.copy(alpha = 0.8f), 1.2.dp.toPx(), Offset(mid - gap * 0.62f, y))
        drawCircle(c.copy(alpha = 0.8f), 1.2.dp.toPx(), Offset(mid + gap * 0.62f, y))
    }
}

@Composable
private fun StateLine(text: String, running: Boolean) {
    val skin = LocalSkin.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        val a = if (running) {
            val t = rememberInfiniteTransition(label = "reportLamp")
            val v by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "reportLampA")
            v
        } else {
            1f
        }
        val lit = running || text == "Complete"
        Canvas(Modifier.size(8.dp)) {
            val r = size.minDimension / 2f
            if (lit) {
                drawCircle((if (running) LampGreen else skin.accentBright).copy(alpha = a), r)
            } else {
                drawCircle(skin.textDim, r * 0.8f, style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f))
            }
        }
        Spacer(Modifier.width(10.dp))
        SmallCaps(text, if (running) skin.text else skin.accentBright, size = 11.sp, spacing = 2.8.sp)
    }
}

@Composable
private fun SectionTitle(title: String, note: String? = null) {
    val skin = LocalSkin.current
    Spacer(Modifier.height(22.dp))
    SmallCaps(title, skin.accent, size = 10.sp, spacing = 3.sp)
    Spacer(Modifier.height(6.dp))
    Hairline(skin.accent.copy(alpha = 0.45f))
    if (note != null) {
        Spacer(Modifier.height(8.dp))
        Text(note, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp)
    }
    Spacer(Modifier.height(8.dp))
}

/** Up to four big figures in a row, each over its small-caps caption. */
@Composable
private fun Figures(items: List<Pair<String, String>>) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        items.forEachIndexed { i, (value, label) ->
            if (i > 0) {
                Box(
                    Modifier
                        .padding(vertical = 6.dp)
                        .width(1.dp)
                        .height(44.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, skin.accent.copy(alpha = 0.45f), Color.Transparent))),
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, color = skin.accentBright, fontFamily = skin.display, fontSize = 28.sp, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                Text(
                    label.uppercase(),
                    color = skin.textDim,
                    fontFamily = skin.body,
                    fontSize = 8.sp,
                    letterSpacing = 1.8.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    lineHeight = 11.sp,
                )
            }
        }
    }
}

/** The bar's fill, pressed in from the left the first time it shows. */
@Composable
private fun rememberPrinted(frac: Float): Float {
    val reduce = rememberReduceMotion()
    val a = remember { Animatable(if (reduce) frac else 0f) }
    LaunchedEffect(frac) {
        if (reduce) a.snapTo(frac) else a.animateTo(frac, tween(820, easing = FastOutSlowInEasing))
    }
    return a.value
}

/** An elegant horizontal bar: the label in the serif, the count and share at the right, a gold rule below. */
@Composable
private fun BarLine(label: String, count: Int, of: Int, max: Int, note: String? = null) {
    val skin = LocalSkin.current
    val frac = if (max <= 0) 0f else (count.toFloat() / max).coerceIn(0f, 1f)
    val shown = rememberPrinted(frac)
    val accent = skin.accent
    val bright = skin.accentBright
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, color = skin.text, fontFamily = skin.display, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(fmt(count), color = bright, fontFamily = skin.body, fontSize = 12.sp, letterSpacing = 0.8.sp)
            Spacer(Modifier.width(8.dp))
            Text("${pct(count, of)}%", color = skin.textDim, fontFamily = skin.body, fontSize = 11.sp, modifier = Modifier.widthIn(min = 34.dp), textAlign = TextAlign.End)
        }
        if (note != null) {
            Text(note, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(7.dp)) {
            val y = size.height / 2f
            drawLine(accent.copy(alpha = 0.22f), Offset(0f, y), Offset(size.width, y), 1f)
            val w = size.width * shown
            if (w > 0.5f) {
                val h = 3.dp.toPx()
                drawRect(Brush.horizontalGradient(listOf(accent.copy(alpha = 0.75f), bright), 0f, w.coerceAtLeast(1f)), Offset(0f, y - h / 2f), Size(w, h))
                val r = 3.dp.toPx()
                val p = Path().apply {
                    moveTo(w, y - r); lineTo(w + r, y); lineTo(w, y + r); lineTo(w - r, y); close()
                }
                drawPath(p, bright)
            }
        }
    }
}

/** A character gauge: a gold rule between two words with a lozenge where the library sits. */
@Composable
private fun Gauge(label: String, low: String, high: String, value: Float) {
    val skin = LocalSkin.current
    val shown = rememberPrinted(value.coerceIn(0f, 1f))
    val accent = skin.accent
    val bright = skin.accentBright
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(label, color = skin.text, fontFamily = skin.display, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
            val y = size.height / 2f
            drawLine(Brush.horizontalGradient(listOf(accent.copy(alpha = 0.25f), accent.copy(alpha = 0.6f), accent.copy(alpha = 0.25f))), Offset(0f, y), Offset(size.width, y), 1f)
            for (k in 0..4) {
                val x = size.width * k / 4f
                drawLine(accent.copy(alpha = 0.45f), Offset(x, y - 3.dp.toPx()), Offset(x, y + 3.dp.toPx()), 1f)
            }
            val x = size.width * shown
            val r = 5.dp.toPx()
            val p = Path().apply {
                moveTo(x, y - r); lineTo(x + r * 0.8f, y); lineTo(x, y + r); lineTo(x - r * 0.8f, y); close()
            }
            drawPath(p, bright)
        }
        Spacer(Modifier.height(3.dp))
        Row {
            SmallCaps(low, skin.textDim, size = 8.sp, spacing = 1.8.sp)
            Spacer(Modifier.weight(1f))
            SmallCaps(high, skin.textDim, size = 8.sp, spacing = 1.8.sp)
        }
    }
}

@Composable
private fun Prose(text: String, size: Int = 17) {
    val skin = LocalSkin.current
    Text(
        text,
        color = skin.text.copy(alpha = 0.88f),
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = size.sp,
        lineHeight = (size + 6).sp,
        modifier = Modifier.padding(vertical = 3.dp),
    )
}

// ---------------------------------------------------------------- The Library Audit

/** What LibraryAudit's helpers leave out: hours, sample rates and bit depths (formats and tiers come from LibraryAudit). */
private class LibraryFacts(
    val total: Int,
    val hours: Double,
    val formats: List<Pair<String, Int>>,
    val quality: List<Pair<String, Int>>,
    val rates: List<Pair<String, Int>>,
    val bits: List<Pair<String, Int>>,
    val lossless: Int,
)

private fun libraryFactsOf(tracks: List<Track>): LibraryFacts {
    var ms = 0L
    val rates = HashMap<Int, Int>()
    val bits = HashMap<Int, Int>()
    var lossless = 0
    for (t in tracks) {
        ms += t.durationMs.coerceAtLeast(0L)
        val rate = t.sampleRate?.takeIf { it > 0 } ?: 0
        rates[rate] = (rates[rate] ?: 0) + 1
        if (t.isLossless) {
            lossless++
            val b = t.bits?.takeIf { it > 0 } ?: 0
            bits[b] = (bits[b] ?: 0) + 1
        }
    }
    return LibraryFacts(
        total = tracks.size,
        hours = ms / 3_600_000.0,
        formats = LibraryAudit.formatCounts(tracks),
        quality = LibraryAudit.qualityCounts(tracks),
        rates = rates.entries.sortedWith(compareBy({ it.key == 0 }, { it.key })).map { (if (it.key == 0) "Unknown" else "${TrackQuality.khz(it.key)} kHz") to it.value },
        bits = bits.entries.sortedWith(compareBy({ it.key == 0 }, { it.key })).map { (if (it.key == 0) "Unknown" else "${it.key}-bit") to it.value },
        lossless = lossless,
    )
}

private fun hoursLabel(h: Double): String = if (h < 10.0) String.format(java.util.Locale.US, "%.1f", h) else fmt(h.roundToInt())

private fun qualityNote(tier: String): String? = when (tier) {
    "Hi-res" -> "Lossless, beyond 16-bit or 48 kHz"
    "CD quality" -> "Lossless, up to 16-bit and 48 kHz"
    "Lossy" -> "MP3, AAC, Opus and their kin"
    else -> null
}

@Composable
private fun AuditReport(state: AppState) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    val lib = state.library
    val progress by LibraryAudit.progress.collectAsState()
    val jobs by AnalysisService.running.collectAsState()
    val ver = LibraryAudit.version.intValue
    val running = progress.running || AnalysisService.AUDIT in jobs
    val facts by produceState<AuditFacts?>(null, lib, ver, progress.running) {
        value = withContext(Dispatchers.Default) { runCatching { auditFactsOf(LibraryAudit.summary(), lib?.tracks) }.getOrNull() }
    }
    val libFacts by produceState<LibraryFacts?>(null, lib) {
        value = lib?.let { l -> withContext(Dispatchers.Default) { libraryFactsOf(l.tracks) } }
    }
    val f = facts
    val sum = f?.summary
    val subtitle = when {
        sum != null && sum.lastRunAt > 0L -> "Last read ${DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date(sum.lastRunAt))}"
        else -> "Every FLAC read against its own signature"
    }
    Booklet(
        state,
        kicker = "Ondelune · the library",
        title = "The Library Audit",
        subtitle = subtitle,
        stateLine = if (sum == null) (if (running) "Running" else "Reading the results…") else auditStateLine(running, progress, sum),
        running = running,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (running) {
                    GoldButton("Stop the audit") {
                        AnalysisService.stop(context, AnalysisService.AUDIT)
                        LibraryAudit.cancel()
                    }
                } else {
                    GoldButton(if (progress.stopped) "Continue the audit" else "Audit again", filled = true) {
                        LibraryAudit.runNow(context, lib?.tracks)
                        state.toast("The audit has begun, quietly")
                    }
                }
                GoldButton("Close") { state.ui.report = null }
            }
        },
        left = {
            Figures(
                listOf(
                    fmt(sum?.checked ?: 0) to "Records checked",
                    fmt(f?.healthy ?: 0) to "Healthy",
                    fmt(f?.issues?.size ?: 0) to "With issues",
                    (libFacts?.let { hoursLabel(it.hours) } ?: "–") to "Hours of music",
                ),
            )
            if (f != null && sum != null) {
                SectionTitle(
                    "The verdict",
                    when {
                        sum.checked == 0 -> "The audit reads each FLAC with Ondelune's own decoder and checks it against the signature it was pressed with."
                        progress.stopped && !running -> "The audit stopped at ${fmt(progress.done)} of ${fmt(progress.total)}. Continue it and it picks up where it left off."
                        f.issues.isEmpty() -> "Every record read cleanly. Nothing to report."
                        else -> "${fmt(f.issues.size)} of ${fmt(sum.checked)} records asked for a second look."
                    },
                )
                val n = sum.checked
                BarLine("Intact", sum.intact, n, n, "The signature matches")
                BarLine("No signature", sum.noSignature, n, n, "Pressed without one; nothing to compare")
                if (f.damaged > 0) BarLine("Damaged", f.damaged, n, n, "Differs from its signature")
                if (f.truncated > 0) BarLine("Truncated", f.truncated, n, n, "Shorter than its header says")
                if (sum.notRead > 0) BarLine("Unreadable", sum.notRead, n, n, "Could not be opened or read")
                if (f.counterfeit > 0) BarLine("Not a true master", f.counterfeit, n, n, "Upscaled or upsampled from less")
                if (f.issues.isNotEmpty()) {
                    SectionTitle("Records to look at", "Tap one to break the record and delete the file.")
                    val byUri = remember(lib) { lib?.tracks?.associateBy { it.uri.toString() } ?: emptyMap() }
                    val shownIssues = f.issues.take(200)
                    shownIssues.forEachIndexed { i, issue ->
                        val tr = byUri[issue.result.uri]
                        if (i > 0) Hairline(skin.accent.copy(alpha = 0.18f))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .then(
                                    if (tr != null) {
                                        Modifier.tap {
                                            // The same as holding a finding in Settings: the "Break the record" card.
                                            state.ui.report = null
                                            state.ui.deleteTrack = tr
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(vertical = 9.dp),
                        ) {
                            SmallCaps(issue.kind, skin.accent, size = 9.sp, spacing = 2.2.sp)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${issue.result.title} · ${issue.result.artist}",
                                color = skin.text,
                                fontFamily = skin.display,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(issue.line, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp, maxLines = 2)
                        }
                    }
                    if (f.issues.size > shownIssues.size) {
                        Prose("…and ${fmt(f.issues.size - shownIssues.size)} more.", 14)
                    }
                }
            }
        },
        right = {
            val lf = libFacts
            if (lf == null) {
                SectionTitle("Your library", "The library is still being read.")
            } else {
                SectionTitle("Your library", "${fmt(lf.total)} records · ${hoursLabel(lf.hours)} hours of music")
                SectionTitle("Formats")
                val topFormat = lf.formats.maxOfOrNull { it.second } ?: 0
                lf.formats.forEach { (name, count) -> BarLine(name, count, lf.total, topFormat) }
                SectionTitle("Quality")
                val topTier = lf.quality.maxOfOrNull { it.second } ?: 0
                lf.quality.forEach { (name, count) -> BarLine(name, count, lf.total, topTier, qualityNote(name)) }
                SectionTitle("Sample rates")
                val topRate = lf.rates.maxOfOrNull { it.second } ?: 0
                lf.rates.forEach { (name, count) -> BarLine(name, count, lf.total, topRate) }
                if (lf.lossless > 0) {
                    SectionTitle("Bit depth", "Of the ${fmt(lf.lossless)} lossless records")
                    val topBits = lf.bits.maxOfOrNull { it.second } ?: 0
                    lf.bits.forEach { (name, count) -> BarLine(name, count, lf.lossless, topBits) }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- The Listening Report

private fun moodHeadline(m: MoodSummary): String {
    if (m.analysed == 0) return "The engine has not heard your records yet."
    val warmth = when {
        m.brightness < 0.38f -> "warm"
        m.brightness > 0.62f -> "bright"
        else -> "balanced"
    }
    val pace = when {
        m.bpm <= 0f -> "free of a fixed beat"
        m.tempo < 0.42f -> "unhurried"
        m.tempo > 0.62f -> "quick on its feet"
        else -> "easy-paced"
    }
    return "Your crate leans $warmth and $pace."
}

private fun rankedMoods(m: MoodSummary): List<Pair<Mood, Int>> =
    Mood.entries.map { it to (m.moods[it] ?: 0) }.sortedByDescending { it.second }

private fun moodLines(m: MoodSummary): List<String> {
    if (m.analysed == 0) return listOf("Tap Listen now and the mood engine listens to every record, one by one, even with the screen off.")
    val lines = ArrayList<String>(3)
    rankedMoods(m).firstOrNull { it.second > 0 }?.let { (mood, n) ->
        lines += "${pct(n, m.analysed)}% of what was heard belongs to ${mood.label}: ${mood.blurb.lowercase()}."
    }
    // Where most records sit on the energy scale, and how widely they spread.
    val eh = m.energyHistogram
    val spread = eh.count { it * 10 >= m.analysed } // bins holding at least a tenth of the records
    val level = when {
        m.energy < 0.35f -> "It is played softly"
        m.energy > 0.65f -> "It is played full-bodied"
        else -> "It is played at an even, easy level"
    }
    lines += level + if (spread >= 5) ", from the hushed to the loud: a wide-ranging crate." else ", most of it close to that one level."
    if (m.bpm > 0f) lines += "Its heart sits near ${m.bpm.roundToInt()} beats a minute."
    return lines
}

/** A small histogram under a gauge: how the records spread over the same 0..1 scale. */
@Composable
private fun Spread(bins: List<Int>) {
    val skin = LocalSkin.current
    val accent = skin.accent
    val top = bins.maxOrNull() ?: 0
    if (top <= 0) return
    Canvas(Modifier.fillMaxWidth().height(18.dp)) {
        val n = bins.size
        val w = size.width / n
        bins.forEachIndexed { i, v ->
            val h = size.height * v / top
            if (h > 0f) drawRect(accent.copy(alpha = 0.18f + 0.42f * v / top), Offset(i * w + w * 0.18f, size.height - h), Size(w * 0.64f, h))
        }
    }
}

@Composable
private fun ListeningReport(state: AppState) {
    val context = LocalContext.current
    val lib = state.library
    val jobs by AnalysisService.running.collectAsState()
    val progress by MoodScheduler.progress.collectAsState()
    val userRun = AnalysisService.MOOD in jobs || (progress.running && progress.user)
    val running = progress.running || userRun
    val counts = rememberMoodCounts(state, running)
    val app = context.applicationContext
    // MoodStats.summary reads the retry records: off the main thread, again whenever the counts move.
    val summary by produceState<MoodSummary?>(null, lib, counts) {
        value = lib?.let { l -> withContext(Dispatchers.IO) { runCatching { MoodStats.summary(app, l.tracks) }.getOrNull() } }
    }
    val m = summary
    Booklet(
        state,
        kicker = "Ondelune · the mood engine",
        title = "The Listening Report",
        subtitle = m?.let { moodHeadline(it) } ?: if (lib == null) "Waiting for your library" else "Listening to your library…",
        stateLine = moodStateLine(progress, userRun, counts),
        running = running,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (userRun) {
                    GoldButton("Stop listening") { AnalysisService.stop(context, AnalysisService.MOOD) }
                } else if ((m?.pending ?: counts.toListen) > 0) {
                    GoldButton("Listen now", filled = true) { startListening(context, state) }
                }
                GoldButton("Close") { state.ui.report = null }
            }
        },
        left = {
            Figures(
                listOf(
                    fmt(m?.analysed ?: counts.listened) to "Analysed",
                    fmt(m?.unheard ?: counts.toListen) to "Still to listen",
                    fmt(m?.failed ?: counts.failed) to "Could not be read",
                ),
            )
            SectionTitle("In a few words")
            if (m == null) {
                Prose("…")
            } else {
                moodLines(m).forEach { Prose(it) }
                if (m.failed > 0) {
                    Prose(
                        "${fmt(m.failed)} record${if (m.failed == 1) "" else "s"} could not be read: too short, or in a format the phone " +
                            "cannot open. They are tried again later.",
                        14,
                    )
                }
                if (m.analysed > 0) {
                    SectionTitle("The character of your crate")
                    Gauge("Energy", "Hushed", "Full", m.energy)
                    Spread(m.energyHistogram)
                    Gauge("Brightness", "Warm", "Bright", m.brightness)
                    Spread(m.brightnessHistogram)
                    if (m.bpm > 0f) {
                        Gauge("Tempo · about ${m.bpm.roundToInt()} BPM", "Unhurried", "Quick", m.tempo)
                        Spread(m.tempoHistogram)
                    }
                }
            }
        },
        right = {
            SectionTitle("Your moods", "Where each record's sound and tags fit best, without the hour or your habits")
            if (m == null || m.analysed == 0) {
                Mood.entries.forEach { BarLine(it.label, 0, 0, 0, it.blurb) }
            } else {
                val ranked = rankedMoods(m)
                val top = ranked.firstOrNull()?.second ?: 0
                ranked.forEachIndexed { i, (mood, n) ->
                    BarLine("${i + 1}.  ${mood.label}", n, m.analysed, top, mood.blurb)
                }
            }
            SectionTitle("How it listens")
            Prose(
                "Moods come from loudness, dynamics, brightness, tempo and pulse, with your tags, the hour and your habits. No musical key is detected.",
                14,
            )
        },
    )
}
