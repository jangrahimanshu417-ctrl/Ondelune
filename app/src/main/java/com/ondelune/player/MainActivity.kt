package com.ondelune.player

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.ui.OndeluneApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val tabletop = mutableStateOf(false)

    /** Fraction of the window height where the horizontal hinge sits, when half-opened. */
    private val hingeFraction = mutableStateOf(0.5f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Opened by Android's "Open Ondelune to handle …?" dialog: OK has granted USB permission.
        if (savedInstanceState == null) DirectEngine.onAttachIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity)
                    .collect { info ->
                        val fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                        val isTabletop = fold != null &&
                            fold.state == FoldingFeature.State.HALF_OPENED &&
                            fold.orientation == FoldingFeature.Orientation.HORIZONTAL
                        tabletop.value = isTabletop
                        if (fold != null && isTabletop) {
                            val h = window.decorView.height
                            if (h > 0) hingeFraction.value = (fold.bounds.exactCenterY() / h).coerceIn(0.3f, 0.7f)
                        }
                    }
            }
        }

        setContent {
            OndeluneApp(tabletop = tabletop.value, hingeFraction = hingeFraction.value)
        }
        // v1.0.5: ask for the panel's fastest refresh rate (the frame report showed the system holding the app at
        // 30-40 Hz on a 120 Hz panel); handed back to the system while the phone is hot, to let it cool.
        runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            pm?.addThermalStatusListener(mainExecutor, thermalListener)
            applyRefreshRate(pm?.currentThermalStatus ?: android.os.PowerManager.THERMAL_STATUS_NONE)
        }
    }

    private val thermalListener = android.os.PowerManager.OnThermalStatusChangedListener { applyRefreshRate(it) }

    override fun onDestroy() {
        runCatching { getSystemService(android.os.PowerManager::class.java)?.removeThermalStatusListener(thermalListener) }
        super.onDestroy()
    }

    /** v1.0.5: the fastest mode at the current resolution while cool; the system's choice from "severe" heat. */
    private fun applyRefreshRate(thermal: Int) {
        runCatching {
            val d = display ?: return
            val cur = d.mode
            val lp = window.attributes
            val want = if (thermal >= android.os.PowerManager.THERMAL_STATUS_SEVERE) {
                0
            } else {
                d.supportedModes
                    .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                    .maxByOrNull { it.refreshRate }?.modeId ?: 0
            }
            if (lp.preferredDisplayModeId != want) {
                lp.preferredDisplayModeId = want
                window.attributes = lp
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DirectEngine.onAttachIntent(intent)
    }

    /** In Direct the volume keys move the DAC's own hardware volume, never the samples. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val vol = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (vol && AudioBus.path.value == OutputPath.DIRECT && DirectEngine.isOpen) {
            if (DirectEngine.hasVolume) {
                DirectEngine.stepVolume(if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
            } else {
                DirectEngine.notice.value = "Use the DAC's own buttons"
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
