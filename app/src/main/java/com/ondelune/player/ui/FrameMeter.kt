package com.ondelune.player.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.view.Choreographer
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import kotlinx.coroutines.delay

/**
 * v0.9.5 T1: the frame meter. v1.0.1: a full workshop report. When the meter is on, the window's FrameMetrics
 * are read for every frame the app actually draws (idle time is not counted), with the time split into the main
 * thread's wait, touch, animation/recomposition, layout, draw, bitmap upload and GPU. Each screen is kept apart by
 * posture (cover or unfolded) and room; stalls are grouped into hitches tagged with what was happening. Nothing
 * runs while the meter is off.
 */
object FrameMeter {
    /** The screen in front: "deck", "wall", "crate", "cards", "settings" or "recap". */
    @Volatile
    var screen: String = "deck"

    /** The browse screen's current style ("cards", "crate" or "wall"), set by the browse screen. */
    @Volatile
    var browse: String = "cards"

    /** v1.0.1: "cover" or "unfolded", and the room in front; set by [FrameMeterLayer]. */
    @Volatile
    var posture: String = "cover"

    @Volatile
    var room: String = ""

    @Volatile
    private var tag: String = ""

    @Volatile
    private var tagUntil = 0L

    @Volatile
    private var lastInputAt = 0L

    /** Names what is happening for the next [holdMs] (shown beside any stall in the report). */
    fun mark(what: String, holdMs: Long = 1500L) {
        tag = what
        tagUntil = SystemClock.uptimeMillis() + holdMs
    }

    private val BUCKETS = floatArrayOf(8.4f, 16.7f, 25f, 33.4f, 50f, 100f, 200f, 700f)
    private val BUCKET_NAMES = arrayOf("<8", "8-17", "17-25", "25-33", "33-50", "50-100", "100-200", "200-700", ">700")
    private val CAUSES = arrayOf("main thread busy", "touch", "animation/recompose", "layout", "draw", "bitmap upload", "GPU")

    private const val RING = 4000
    private const val MAX_EVENTS = 2000
    private const val MAX_HITCHES = 600

    private class Stats {
        val ring = FloatArray(RING)
        var filled = 0
        var pos = 0
        var frames = 0L
        var slow = 0L
        var janky = 0L
        var frozen = 0L
        var dropped = 0L
        var worstMs = 0f
        val hist = LongArray(BUCKETS.size + 1)
        val causeMs = DoubleArray(CAUSES.size)
        val causeCount = LongArray(CAUSES.size)

        fun add(ms: Float, deadlineMs: Float, drop: Long) {
            ring[pos] = ms
            pos = (pos + 1) % RING
            if (filled < RING) filled++
            frames++
            if (ms > deadlineMs) slow++
            if (drop > 0) janky++
            if (ms > 700f) frozen++
            dropped += drop
            if (ms > worstMs) worstMs = ms
            var b = BUCKETS.size
            for (i in BUCKETS.indices) {
                if (ms < BUCKETS[i]) {
                    b = i
                    break
                }
            }
            hist[b]++
        }

        fun pct(p: Float): Float {
            if (filled == 0) return 0f
            val copy = ring.copyOf(filled)
            copy.sort()
            val i = ((filled - 1) * p).toInt().coerceIn(0, filled - 1)
            return copy[i]
        }
    }

    private class Ev(
        val wall: Long,
        val up: Long,
        val key: String,
        val room: String,
        val ctx: String,
        val total: Float,
        val parts: FloatArray, // CAUSES order
        val hz: Int,
        val gc: Long,
        val heapMb: Int,
        val first: Boolean,
        val cause: Int,
    )

    private class Hitch(val wall: Long, var endUp: Long, val key: String, val room: String, val ctx: String) {
        var frames = 0
        var stallMs = 0f
        var worstMs = 0f
        val causeMs = DoubleArray(CAUSES.size)
    }

    private val lock = Any()
    private val stats = LinkedHashMap<String, Stats>()
    private val events = ArrayDeque<Ev>()
    private val hitches = ArrayDeque<Hitch>()
    private val hzCount = java.util.TreeMap<Int, Long>()
    private var unreported = 0L
    private var lastGc = -1L
    private var onSinceMs = 0L
    private var onTotalMs = 0L
    private var header = ""

    private var intervalNs = 16_666_667L
    private var lastNs = 0L
    private var running = false
    private var metricsOn = false
    private var window: Window? = null
    private var thread: HandlerThread? = null

    // Live readout for the overlay, refreshed about twice a second.
    var live by mutableStateOf("")
        private set
    private var windowStartNs = 0L
    private var windowFrames = 0
    private var windowDropped = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            try {
                record(frameTimeNanos)
            } catch (ignored: Throwable) {
            }
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val metricsListener = Window.OnFrameMetricsAvailableListener { _, m, dropCount ->
        try {
            onMetrics(m, dropCount)
        } catch (ignored: Throwable) {
        }
    }

    private fun key() = screen + "·" + posture

    private fun momentAt(nowUp: Long): String {
        val t = tag
        if (t.isNotEmpty() && nowUp <= tagUntil) return t
        val since = nowUp - lastInputAt
        return when {
            since <= 250L -> "touch/scroll"
            since <= 1500L -> "after touch (fling/settle)"
            else -> "no touch (ambient animation)"
        }
    }

    private fun gcCount(): Long = runCatching { Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L }.getOrDefault(-1L)

    private fun onMetrics(m: FrameMetrics, dropCount: Int) {
        val nowUp = SystemClock.uptimeMillis()
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        if (total <= 0L) return
        var deadline = m.getMetric(FrameMetrics.DEADLINE)
        if (deadline <= 0L || deadline > 100_000_000L) deadline = intervalNs
        val input = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION)
        if (input > 50_000L) lastInputAt = nowUp
        val ms = total / 1_000_000f
        val dMs = deadline / 1_000_000f
        val drop = if (total > deadline * 3 / 2) ((total - 1) / deadline).coerceAtLeast(1L) else 0L
        val hz = (1_000_000_000.0 / deadline).roundToInt()
        val gcNow = gcCount()
        val gcDelta = if (lastGc >= 0 && gcNow >= lastGc) gcNow - lastGc else 0L
        if (gcNow >= 0) lastGc = gcNow
        val k = key()
        synchronized(lock) {
            unreported += dropCount.coerceAtLeast(0)
            hzCount[hz] = (hzCount[hz] ?: 0L) + 1L
            val s = stats.getOrPut(k) { Stats() }
            s.add(ms, dMs, drop)
            if (drop <= 0L) return
            val parts = floatArrayOf(
                m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) / 1_000_000f,
                input / 1_000_000f,
                m.getMetric(FrameMetrics.ANIMATION_DURATION) / 1_000_000f,
                m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000f,
                m.getMetric(FrameMetrics.DRAW_DURATION) / 1_000_000f,
                m.getMetric(FrameMetrics.SYNC_DURATION) / 1_000_000f,
                max(
                    (m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)) / 1_000_000f,
                    m.getMetric(FrameMetrics.GPU_DURATION) / 1_000_000f,
                ),
            )
            var cause = 0
            for (i in parts.indices) if (parts[i] > parts[cause]) cause = i
            for (i in parts.indices) s.causeMs[i] += parts[i].toDouble()
            s.causeCount[cause]++
            val rt = Runtime.getRuntime()
            val heap = ((rt.totalMemory() - rt.freeMemory()) / 1_048_576L).toInt()
            val ctx = momentAt(nowUp)
            val ev = Ev(
                System.currentTimeMillis(), nowUp, k, room, ctx, ms, parts, hz, gcDelta, heap,
                m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L, cause,
            )
            events.addLast(ev)
            while (events.size > MAX_EVENTS) events.removeFirst()
            val h = hitches.lastOrNull()?.takeIf { it.key == k && nowUp - it.endUp <= 150L }
                ?: Hitch(ev.wall, nowUp, k, room, ctx).also {
                    hitches.addLast(it)
                    while (hitches.size > MAX_HITCHES) hitches.removeFirst()
                }
            h.endUp = nowUp
            h.frames++
            h.stallMs += (ms - dMs).coerceAtLeast(0f)
            if (ms > h.worstMs) h.worstMs = ms
            for (i in parts.indices) h.causeMs[i] += parts[i].toDouble()
        }
    }

    private fun record(now: Long) {
        val last = lastNs
        lastNs = now
        if (last == 0L) {
            windowStartNs = now
            return
        }
        val dt = now - last
        if (dt <= 0L || dt > 1_000_000_000L) {
            // Paused or backgrounded: not a frame worth counting.
            windowStartNs = now
            windowFrames = 0
            windowDropped = 0L
            return
        }
        val jank = dt > intervalNs * 3 / 2
        val drop = if (jank) ((dt + intervalNs / 2) / intervalNs - 1).coerceAtLeast(1L) else 0L
        if (!metricsOn) {
            // Fallback when the window's frame metrics are not available: vsync gaps only.
            synchronized(lock) { stats.getOrPut(key()) { Stats() }.add(dt / 1_000_000f, intervalNs / 1_000_000f, drop) }
        }
        windowFrames++
        windowDropped += drop
        val span = now - windowStartNs
        if (span >= 500_000_000L) {
            val fps = windowFrames * 1_000_000_000f / span
            live = String.format(Locale.US, "%.0f fps · %d dropped · %s", fps, windowDropped, key())
            windowStartNs = now
            windowFrames = 0
            windowDropped = 0L
        }
    }

    /** Main thread only. [view] gives the window for frame metrics and the display for the header. */
    fun start(view: View) {
        if (running) return
        val display = runCatching { view.display }.getOrNull()
        val rr = display?.refreshRate ?: 60f
        val hz = if (rr in 20f..500f) rr else 60f
        intervalNs = (1_000_000_000.0 / hz).toLong()
        lastNs = 0L
        windowFrames = 0
        windowDropped = 0L
        lastGc = -1L
        running = true
        onSinceMs = SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(callback)
        val w = view.context.findActivity()?.window
        metricsOn = false
        if (w != null) {
            try {
                val t = thread ?: HandlerThread("ondelune-frames").also {
                    it.start()
                    thread = it
                }
                w.addOnFrameMetricsAvailableListener(metricsListener, Handler(t.looper))
                window = w
                metricsOn = true
            } catch (ignored: Throwable) {
                metricsOn = false
            }
        }
        header = runCatching { buildHeader(view, w) }.getOrDefault("")
    }

    private fun buildHeader(view: View, w: Window?): String {
        val ctx = view.context
        val sb = StringBuilder()
        val ver = runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${pi.versionName} (${pi.longVersionCode})"
        }.getOrDefault("?")
        sb.append("App ").append(ver).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        val d = runCatching { view.display }.getOrNull()
        if (d != null) {
            val modes = runCatching { d.supportedModes.map { it.refreshRate.roundToInt() }.distinct().sorted().joinToString("/") }.getOrDefault("?")
            sb.append("Display when the meter started: ").append(d.refreshRate.roundToInt()).append(" Hz · panel supports ")
                .append(modes).append(" Hz")
            val pref = w?.attributes
            if (pref != null) {
                val asks = when {
                    pref.preferredRefreshRate > 0f -> pref.preferredRefreshRate.roundToInt().toString() + " Hz"
                    pref.preferredDisplayModeId != 0 -> "mode " + pref.preferredDisplayModeId
                    else -> "system default"
                }
                sb.append(" · app asks for ").append(asks)
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Main thread only. */
    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        val w = window
        if (w != null && metricsOn) runCatching { w.removeOnFrameMetricsAvailableListener(metricsListener) }
        window = null
        metricsOn = false
        onTotalMs += SystemClock.uptimeMillis() - onSinceMs
        lastNs = 0L
        live = ""
    }

    fun reset() {
        synchronized(lock) {
            stats.clear()
            events.clear()
            hitches.clear()
            hzCount.clear()
            unreported = 0L
            onTotalMs = 0L
            onSinceMs = SystemClock.uptimeMillis()
        }
    }

    private fun f1(v: Float) = String.format(Locale.US, "%.1f", v)

    private fun mainCause(ms: DoubleArray): String {
        var c = 0
        for (i in ms.indices) if (ms[i] > ms[c]) c = i
        return CAUSES[c]
    }

    /** The short version for the Care card and the clipboard: header and one line per screen. */
    fun report(): String = build(full = false)

    /** Everything: summary, causes, histogram, hitches by moment, the worst hitches and every janky frame kept. */
    fun fullReport(context: Context? = null): String = build(full = true, context = context)

    private fun build(full: Boolean, context: Context? = null): String {
        val sb = StringBuilder()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val onMs = onTotalMs + if (running) SystemClock.uptimeMillis() - onSinceMs else 0L
        sb.append("ONDELUNE FRAME REPORT · ").append(stamp).append('\n')
        sb.append(header)
        if (context != null) {
            runCatching {
                val pm = context.getSystemService(PowerManager::class.java)
                val th = when (pm?.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE -> "cool"
                    PowerManager.THERMAL_STATUS_LIGHT -> "light"
                    PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                    PowerManager.THERMAL_STATUS_SEVERE -> "severe (throttling)"
                    PowerManager.THERMAL_STATUS_CRITICAL, PowerManager.THERMAL_STATUS_EMERGENCY, PowerManager.THERMAL_STATUS_SHUTDOWN -> "critical (throttling)"
                    else -> "unknown"
                }
                sb.append("Phone heat: ").append(th).append(" · Battery saver: ").append(if (pm?.isPowerSaveMode == true) "ON" else "off").append('\n')
            }
        }
        sb.append("Meter on for ").append(onMs / 60_000L).append(" min ").append(onMs / 1000L % 60L).append(" s · ")
            .append(if (metricsOn || !running) "drawn frames only (idle time not counted)" else "vsync gaps (frame metrics unavailable)").append('\n')
        synchronized(lock) {
            if (hzCount.isNotEmpty()) {
                val all = hzCount.values.sum().coerceAtLeast(1L)
                sb.append("Frames drawn at: ")
                sb.append(hzCount.entries.joinToString(" · ") { "${it.key} Hz ${it.value * 100L / all}%" }).append('\n')
            }
            if (unreported > 0) sb.append("Frames the system skipped reporting: ").append(unreported).append('\n')
            sb.append("Janky = a frame over 1.5× the frame time (it missed a refresh). Stall = time beyond the frame time.\n")
            if (stats.isEmpty()) {
                sb.append("\nNo frames recorded yet. Turn the frame meter on and use the app.")
                return sb.toString()
            }
            sb.append("\n== SUMMARY BY SCREEN (cover = folded, unfolded = inner screen) ==\n")
            sb.append(String.format(Locale.US, "%-20s %7s %6s %6s %7s %6s %6s %6s %6s %7s %5s\n",
                "screen", "frames", "janky", "%", "dropped", "p50", "p90", "p95", "p99", "worst", "froze"))
            for ((name, s) in stats) {
                val pct = if (s.frames > 0) s.janky * 100.0 / s.frames else 0.0
                sb.append(String.format(Locale.US, "%-20s %7d %6d %5.1f%% %7d %6s %6s %6s %6s %7s %5d\n",
                    name, s.frames, s.janky, pct, s.dropped, f1(s.pct(0.5f)), f1(s.pct(0.9f)), f1(s.pct(0.95f)), f1(s.pct(0.99f)), f1(s.worstMs), s.frozen))
            }
            if (!full) {
                val worst = hitches.sortedByDescending { it.stallMs }.take(5)
                if (worst.isNotEmpty()) {
                    sb.append("\nWorst stalls: ")
                    sb.append(worst.joinToString(" · ") { "${it.key} ${it.ctx} ${f1(it.stallMs)} ms" })
                    sb.append("\nSave or Share the full report for every stall and its cause.")
                }
                return sb.toString().trimEnd()
            }
            sb.append("\n== WHAT SLOWED THE JANKY FRAMES (share of their time · frames led by it) ==\n")
            for ((name, s) in stats) {
                if (s.janky == 0L) continue
                val tot = s.causeMs.sum().coerceAtLeast(0.001)
                sb.append(String.format(Locale.US, "%-20s ", name))
                sb.append(CAUSES.indices.filter { s.causeMs[it] > 0.0 }.joinToString(" · ") {
                    String.format(Locale.US, "%s %.0f%% (%d)", CAUSES[it], s.causeMs[it] * 100.0 / tot, s.causeCount[it])
                })
                sb.append('\n')
            }
            sb.append("\n== FRAME TIME HISTOGRAM (ms: frames) ==\n")
            for ((name, s) in stats) {
                sb.append(String.format(Locale.US, "%-20s ", name))
                sb.append(BUCKET_NAMES.indices.joinToString("  ") { "${BUCKET_NAMES[it]}:${s.hist[it]}" }).append('\n')
            }
            val dfmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            if (hitches.isNotEmpty()) {
                sb.append("\n== STALLS BY MOMENT (what was happening) ==\n")
                val groups = hitches.groupBy { it.key + " · " + it.ctx }
                    .entries.sortedByDescending { e -> e.value.sumOf { it.stallMs.toDouble() } }
                for ((g, list) in groups) {
                    val ms = DoubleArray(CAUSES.size)
                    list.forEach { h -> for (i in ms.indices) ms[i] += h.causeMs[i] }
                    sb.append(String.format(Locale.US, "%-58s %4d stalls  %8.0f ms lost  worst frame %6.1f ms  mostly %s\n",
                        g, list.size, list.sumOf { it.stallMs.toDouble() }, list.maxOf { it.worstMs }, mainCause(ms)))
                }
                sb.append("\n== WORST 60 STALLS ==\n")
                for (h in hitches.sortedByDescending { it.stallMs }.take(60)) {
                    sb.append(String.format(Locale.US, "%s  %-18s %-12s %-30s %3d fr  %7.1f ms lost  worst %6.1f  %s\n",
                        dfmt.format(Date(h.wall)), h.key, h.room, h.ctx, h.frames, h.stallMs, h.worstMs, mainCause(h.causeMs)))
                }
            }
            if (events.isNotEmpty()) {
                sb.append("\n== EVERY JANKY FRAME (latest ").append(events.size).append(", times in ms) ==\n")
                sb.append("time          screen             room         moment                         total  busy touch anim layout draw upload  gpu  Hz gc heapMB\n")
                for (e in events) {
                    val p = e.parts
                    sb.append(String.format(Locale.US, "%s  %-18s %-12s %-30s %6.1f %5.1f %5.1f %5.1f %6.1f %5.1f %6.1f %5.1f %3d %2d %5d%s\n",
                        dfmt.format(Date(e.wall)), e.key, e.room, e.ctx, e.total, p[0], p[1], p[2], p[3], p[4], p[5], p[6],
                        e.hz, e.gc, e.heapMb, if (e.first) " first-frame" else ""))
                }
            }
        }
        return sb.toString()
    }
}

/** v1.0.1: the full report as a text file, saved to Downloads/Ondelune or shared. */
object FrameReportFile {
    private fun name() = "ondelune-frame-report-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"

    /** Off the main thread. */
    fun save(context: Context, text: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name())
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ondelune")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        val ok = resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (!ok) resolver.delete(uri, null, null)
        ok
    }.getOrDefault(false)

    /** Off the main thread: writes cache/reports and returns a shareable uri. */
    fun shareUri(context: Context, text: String): Uri? = runCatching {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, name())
        file.writeText(text, Charsets.UTF_8)
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }.getOrNull()

    fun send(context: Context, uri: Uri) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Ondelune frame report")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri("", uri)
            context.startActivity(Intent.createChooser(send, "Share the frame report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Tracks the screen in front and, when the meter is on, runs it and shows a tiny corner readout. */
@Composable
fun FrameMeterLayer(state: AppState) {
    val ui = state.ui
    val screen = when {
        RecapUi.open -> "recap"
        ui.rearOpen -> "settings"
        ui.wallOpen -> "wall"
        ui.crateOpen -> FrameMeter.browse
        else -> "deck"
    }
    // v1.0.1: posture and room for the report, and automatic moment tags when they or the screen change.
    val posture = if (LocalConfiguration.current.screenWidthDp >= 600) "unfolded" else "cover"
    val roomId = LocalSkin.current.spec.id
    val prev = remember { arrayOf("", "", "") }
    SideEffect {
        FrameMeter.screen = screen
        FrameMeter.posture = posture
        FrameMeter.room = roomId
        if (prev[0].isNotEmpty() && prev[0] != screen) {
            FrameMeter.mark(if (screen == "deck") "closing " + prev[0] else "opening $screen")
        }
        if (prev[1].isNotEmpty() && prev[1] != posture) FrameMeter.mark("fold/unfold", 2500L)
        if (prev[2].isNotEmpty() && prev[2] != roomId) FrameMeter.mark("room change", 3000L)
        prev[0] = screen
        prev[1] = posture
        prev[2] = roomId
    }

    val prefsVersion by Prefs.version.collectAsState()
    val on = remember(prefsVersion) { runCatching { Prefs.frameMeter }.getOrDefault(false) }
    if (!on) return
    val view = LocalView.current
    DisposableEffect(Unit) {
        try {
            FrameMeter.start(view)
        } catch (ignored: Throwable) {
        }
        onDispose {
            try {
                FrameMeter.stop()
            } catch (ignored: Throwable) {
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
        Text(
            FrameMeter.live,
            color = Color.White.copy(alpha = 0.45f),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            // v2.2.0 polish: kept clear of the status bar and the cutout (sideways too) instead of a fixed 28 dp.
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 4.dp, end = 10.dp),
        )
    }
}

/** The Care card's hidden workshop: long-press the quiet strip to reveal the frame meter and its report. */
@Composable
fun FrameMeterCare(state: AppState) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val prefsVersion by Prefs.version.collectAsState()
    val unlocked = true // v0.9.8: the Workshop is always shown in Care (it was hidden behind a long-press)
    val on = remember(prefsVersion) { runCatching { Prefs.frameMeter }.getOrDefault(false) }
    if (!unlocked) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerInput(Unit) {
                    detectTapGestures(onLongPress = {
                        Prefs.frameMeterUnlocked = true
                        state.toast("The workshop is open")
                    })
                },
        )
        return
    }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(on) {
        while (on) {
            delay(2000)
            tick++
        }
    }
    val report = remember(tick) { runCatching { FrameMeter.report() }.getOrDefault("") }
    SettingGroup("Workshop") {
        SettingRow(RowIcon.REPORT, "Frame meter", "A small corner readout of frames per second and dropped frames") {
            MetalToggle(on) { Prefs.frameMeter = it }
        }
        SettingStack(RowIcon.DETAILS, "Frame report", "Every stall with its screen, room, moment and cause. Save puts a text file in Downloads/Ondelune") {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                GoldButton("Save") {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { FrameReportFile.save(context, FrameMeter.fullReport(context)) }.getOrDefault(false)
                        }
                        state.toast(if (ok) "Saved to Downloads/Ondelune" else "The report could not be saved")
                    }
                }
                Spacer(Modifier.width(8.dp))
                GoldButton("Share") {
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) {
                            runCatching { FrameReportFile.shareUri(context, FrameMeter.fullReport(context)) }.getOrNull()
                        }
                        if (uri != null) FrameReportFile.send(context, uri) else state.toast("The report could not be shared")
                    }
                }
                Spacer(Modifier.width(8.dp))
                GoldButton("Copy") {
                    runCatching {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("Ondelune frame report", FrameMeter.report()))
                    }
                    state.toast("Summary copied")
                }
                Spacer(Modifier.width(8.dp))
                GoldButton("Reset") {
                    FrameMeter.reset()
                    tick++
                    state.toast("Frame report cleared")
                }
            }
        }
        Column(Modifier.padding(start = 38.dp, top = 2.dp, bottom = 6.dp).horizontalScroll(rememberScrollState())) {
            Text(report, color = skin.textDim, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        }
    }
}
