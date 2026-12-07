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
