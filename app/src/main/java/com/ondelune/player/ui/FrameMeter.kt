package com.ondelune.player.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.view.Choreographer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
 * v0.9.5 T1: a hidden frame meter. Choreographer frame callbacks are registered only while the meter is on,
 * so it costs nothing when off. Each screen keeps its own counts and a ring of recent frame times.
 */
object FrameMeter {
    /** The screen in front: "deck", "wall", "crate", "cards", "settings" or "recap". */
    @Volatile
    var screen: String = "deck"

    /** The browse screen's current style ("cards", "crate" or "wall"), set by the browse screen. */
    @Volatile
    var browse: String = "cards"

    private const val RING = 600

    private class Stats {
        val ring = FloatArray(RING)
        var filled = 0
        var pos = 0
        var frames = 0L
        var janky = 0L
        var dropped = 0L
        var worstMs = 0f

        fun add(ms: Float, jank: Boolean, drop: Long) {
            ring[pos] = ms
            pos = (pos + 1) % RING
            if (filled < RING) filled++
            frames++
            if (jank) janky++
            dropped += drop
            if (ms > worstMs) worstMs = ms
        }

        fun p95(): Float {
            if (filled == 0) return 0f
            val copy = ring.copyOf(filled)
            copy.sort()
            val i = ((filled - 1) * 0.95f).toInt().coerceIn(0, filled - 1)
            return copy[i]
        }
    }

    private val stats = LinkedHashMap<String, Stats>()
    private var intervalNs = 16_666_667L
    private var lastNs = 0L
    private var running = false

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
        synchronized(stats) {
            stats.getOrPut(screen) { Stats() }.add(dt / 1_000_000f, jank, drop)
        }
        windowFrames++
        windowDropped += drop
        val span = now - windowStartNs
        if (span >= 500_000_000L) {
            val fps = windowFrames * 1_000_000_000f / span
            live = "%.0f fps · %d dropped · %s".format(fps, windowDropped, screen)
            windowStartNs = now
            windowFrames = 0
            windowDropped = 0L
        }
    }

    /** Main thread only. */
    fun start(refreshRate: Float) {
        if (running) return
        val hz = if (refreshRate in 20f..500f) refreshRate else 60f
        intervalNs = (1_000_000_000.0 / hz).toLong()
        lastNs = 0L
        windowFrames = 0
        windowDropped = 0L
        running = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    /** Main thread only. */
    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        lastNs = 0L
        live = ""
    }

    fun reset() {
        synchronized(stats) { stats.clear() }
    }

    fun report(): String {
        val sb = StringBuilder()
        val hz = 1_000_000_000.0 / intervalNs
        sb.append("Ondelune frame report · display %.0f Hz · jank = frame over %.1f ms\n".format(hz, intervalNs * 1.5 / 1_000_000.0))
        synchronized(stats) {
            if (stats.isEmpty()) {
                sb.append("No frames recorded yet.")
            } else {
                for ((name, s) in stats) {
                    val pct = if (s.frames > 0) s.janky * 100.0 / s.frames else 0.0
                    sb.append(
                        "%-8s frames %d · janky %d (%.1f%%) · dropped %d · worst %.1f ms · p95 %.1f ms\n".format(
                            name, s.frames, s.janky, pct, s.dropped, s.worstMs, s.p95(),
                        ),
                    )
                }
            }
        }
        return sb.toString().trimEnd()
    }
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
    SideEffect { FrameMeter.screen = screen }

    val prefsVersion by Prefs.version.collectAsState()
    val on = remember(prefsVersion) { runCatching { Prefs.frameMeter }.getOrDefault(false) }
    if (!on) return
    val view = LocalView.current
    DisposableEffect(Unit) {
        try {
            FrameMeter.start(view.display?.refreshRate ?: 60f)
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
            modifier = Modifier.padding(top = 28.dp, end = 10.dp),
        )
    }
}

/** The Care card's hidden workshop: long-press the quiet strip to reveal the frame meter and its report. */
@Composable
fun FrameMeterCare(state: AppState) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val prefsVersion by Prefs.version.collectAsState()
    val unlocked = remember(prefsVersion) { runCatching { Prefs.frameMeterUnlocked || Prefs.frameMeter }.getOrDefault(false) }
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
    LaunchedEffect(on) {
        while (on) {
            delay(1000)
            tick++
        }
    }
    val report = remember(tick) { runCatching { FrameMeter.report() }.getOrDefault("") }
    SettingGroup("Workshop") {
        SettingRow(RowIcon.REPORT, "Frame meter", "A small corner readout of frames per second and dropped frames") {
            MetalToggle(on) { Prefs.frameMeter = it }
        }
        SettingRow(RowIcon.DETAILS, "Frame report", "Per screen: frames, janky frames, worst and 95th percentile") {
            Row {
                GoldButton("Copy") {
                    runCatching {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("Ondelune frame report", FrameMeter.report()))
                    }
                    state.toast("Frame report copied")
                }
                Spacer(Modifier.width(8.dp))
                GoldButton("Reset") {
                    FrameMeter.reset()
                    tick++
                    state.toast("Frame report cleared")
                }
            }
        }
        Column(Modifier.padding(start = 38.dp, top = 2.dp, bottom = 6.dp)) {
            Text(report, color = skin.textDim, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}
