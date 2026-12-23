package com.ondelune.player.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

/*
 * v2.9.0 C12: lets the Signature console's dial walk the settings of a section and work their controls.
 *
 * A console page provides a [ConsoleRows]; every SettingRow and SettingStack inside it registers a [RowHandle]
 * (and gets a gold glow while the dial rests on it), and the controls in that row (MetalToggle, GoldButton,
 * RotaryDial, the Pills) register what a press of the dial should do: flip the toggle, press the button, or grab
 * the choice so the dial turns through its options. Outside the console nothing is provided and nothing changes.
 */

/** One choice control: how many options, which is chosen, and how to choose another. */
internal class RowChoice(val labels: List<String>, val selected: Int, val onSelect: (Int) -> Unit) {
    val count: Int get() = labels.size
}

/** One settings row as the dial sees it. */
internal class RowHandle(val label: String) {
    var coords: LayoutCoordinates? = null
    var toggle: (() -> Unit)? = null
    var press: (() -> Unit)? = null
    var pressOwner: Any? = null
    var choice: RowChoice? = null
}

/** The rows of one console page, the dial's place among them, and a grabbed choice. */
internal class ConsoleRows(val glow: Color) {
    val all = mutableStateListOf<RowHandle>()
    var focused by mutableStateOf<RowHandle?>(null)
    var focusIndex by mutableIntStateOf(0)
    var grab by mutableStateOf<RowHandle?>(null)
    var grabIndex by mutableIntStateOf(0)
    var grabFrom = 0
    var content: LayoutCoordinates? = null
    var scroll: ScrollState? = null

    fun remove(h: RowHandle) {
        all.remove(h)
        if (focused === h) focused = null
        if (grab === h) grab = null
    }

    /** The rows top to bottom as laid out (registration order until every row has been placed). */
    fun ordered(): List<RowHandle> {
        val c = content?.takeIf { it.isAttached } ?: return all.toList()
        if (all.any { it.coords?.isAttached != true }) return all.toList()
        return all.sortedBy { h -> h.coords?.let { c.localPositionOf(it, Offset.Zero).y } ?: 0f }
    }

    /** Where [h] sits in the scrolling page, or null before it is placed. */
    fun yOf(h: RowHandle): Float? {
        val c = content?.takeIf { it.isAttached } ?: return null
        val k = h.coords?.takeIf { it.isAttached } ?: return null
        return c.localPositionOf(k, Offset.Zero).y
    }
}

internal val LocalConsoleRows = compositionLocalOf<ConsoleRows?> { null }
internal val LocalRowHandle = compositionLocalOf<RowHandle?> { null }

/**
 * Wraps a settings row: inside a console page it registers the row and hands [content] a modifier that records
 * where the row is and draws the dial's glow; anywhere else [content] gets a plain Modifier.
 */
@Composable
internal fun ConsoleRowScope(label: String, content: @Composable (Modifier) -> Unit) {
    val rows = LocalConsoleRows.current
    if (rows == null) {
        content(Modifier)
        return
    }
    val handle = remember(rows, label) { RowHandle(label) }
    DisposableEffect(rows, handle) {
        rows.all.add(handle)
        onDispose { rows.remove(handle) }
    }
    val focused = rows.focused === handle
    val grabbed = rows.grab === handle
    val glow = rows.glow
    val mod = Modifier
        .onGloballyPositioned { handle.coords = it }
        .drawBehind {
            if (focused) {
                val pad = 6.dp.toPx()
                drawRoundRect(
                    glow.copy(alpha = if (grabbed) 0.22f else 0.10f),
                    Offset(-pad, 0f),
                    Size(size.width + pad * 2, size.height),
                    CornerRadius(8.dp.toPx()),
                )
                drawRect(glow, Offset(-pad, size.height * 0.18f), Size(2.5.dp.toPx(), size.height * 0.64f))
            }
        }
    CompositionLocalProvider(LocalRowHandle provides handle) { content(mod) }
}

/** A MetalToggle tells its row how to flip it. */
@Composable
internal fun RegisterToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val h = LocalRowHandle.current ?: return
    SideEffect { h.toggle = { onChange(!checked) } }
}

/** A button tells its row how to press it (the row's first button wins). */
@Composable
internal fun RegisterPress(enabled: Boolean, onClick: () -> Unit) {
    val h = LocalRowHandle.current ?: return
    val token = remember { Any() }
    SideEffect {
        if (h.pressOwner == null || h.pressOwner === token) {
            h.pressOwner = token
            h.press = if (enabled) onClick else null
        }
    }
    DisposableEffect(h, token) {
        onDispose {
            if (h.pressOwner === token) {
                h.pressOwner = null
                h.press = null
            }
        }
    }
}

/** A choice (pills, a rotary selector) tells its row its options so the dial can turn through them. */
@Composable
internal fun RegisterChoice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val h = LocalRowHandle.current ?: return
    SideEffect { h.choice = if (options.size >= 2) RowChoice(options.toList(), selected.coerceIn(0, options.size - 1), onSelect) else null }
}
