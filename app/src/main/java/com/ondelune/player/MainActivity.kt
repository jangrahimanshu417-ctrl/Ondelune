package com.ondelune.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.ondelune.player.ui.OndeluneApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val tabletop = mutableStateOf(false)

    /** Fraction of the window height where the horizontal hinge sits, when half-opened. */
    private val hingeFraction = mutableStateOf(0.5f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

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
}
