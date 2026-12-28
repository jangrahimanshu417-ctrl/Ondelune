package com.ondelune.player.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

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
    val buttons = mutableListOf<RowButton>()
    val chips = mutableListOf<RowChip>()

    /**
     * 2.14.0 I2: a row with two or more enabled labelled buttons offers them as a choice the dial can grab.
     * 2.15.0: the row's chips (in display order, starting on the chosen one) come first, so every chip of a chip
     * row that registers no choice of its own is reachable too.
     */
    fun buttonChoice(): RowChoice? {
        val c = orderedChips()
        val b = buttons.filter { it.enabled }
        if (c.size + b.size < 2) return null
        val sel = c.indexOfFirst { it.selected }.coerceAtLeast(0)
        return RowChoice(c.map { it.label } + b.map { it.label }, sel) { i ->
            if (i < c.size) c.getOrNull(i)?.onClick?.invoke() else b.getOrNull(i - c.size)?.onClick?.invoke()
        }
    }

    /**
     * 2.16.0: what grabbing the row offers: its own choice followed by its enabled labelled buttons (so a button
     * beside a choice, like Path's "Open sound settings", is reachable too), else [buttonChoice].
     */
    fun fullChoice(): RowChoice? {
        val c = choice ?: return buttonChoice()
        val b = buttons.filter { it.enabled }
        if (b.isEmpty()) return c
        return RowChoice(c.labels + b.map { it.label }, c.selected) { i ->
            if (i < c.count) c.onSelect(i) else b.getOrNull(i - c.count)?.onClick?.invoke()
        }
    }

    /** 2.15.0: a row's only chip, pressed by the dial when the row has nothing else. */
    fun loneChip(): (() -> Unit)? = chips.singleOrNull()?.let { c -> { c.onClick() } }

    /** 2.15.0: the chips top to bottom, left to right as laid out (registration order until all are placed). */
    fun orderedChips(): List<RowChip> {
        val c = chips.toList()
        val r = coords?.takeIf { it.isAttached } ?: return c
        if (c.any { it.coords?.isAttached != true }) return c
        val byY = compareBy<RowChip> { ch -> ch.coords?.let { r.localPositionOf(it, Offset.Zero).y.roundToInt() } ?: 0 }
        return c.sortedWith(byY.thenBy { ch -> ch.coords?.let { r.localPositionOf(it, Offset.Zero).x } ?: 0f })
    }

    /** Whether a press of the dial on this row would do anything. */
    fun actionable(): Boolean = toggle != null || choice != null || buttonChoice() != null || press != null || chips.isNotEmpty()
}

/** 2.15.0: one chip of a row and where it sits. */
internal class RowChip(var label: String, var selected: Boolean, var onClick: () -> Unit) {
    var coords: LayoutCoordinates? = null
}

/** One labelled button of a row. */
internal class RowButton(val token: Any, var label: String, var enabled: Boolean, var onClick: () -> Unit)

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
    /** 2.15.0: whether the dial is walking these rows now (inside this section); set by the console. */
    var active = false

    /** 2.15.0: a tap on a row moves the dial's place to it (and lets go of a grabbed choice). */
    fun touched(h: RowHandle) {
        if (!active) return
        grab = null
        val i = ordered().indexOf(h)
        if (i < 0) return
        focusIndex = i
        focused = h
    }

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
        // 2.15.0: a tap anywhere on the row (a chip, a switch, its words) moves the dial there, so turning continues
        // from where the finger was. It only watches (Initial pass, nothing consumed); a scroll is not a tap.
        .pointerInput(rows, handle) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var moved = false
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (!ch.pressed) break
                }
                if (!moved) rows.touched(handle)
            }
        }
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

/** A labelled button: as above, and also listed with its row's other buttons so each one is reachable. */
@Composable
internal fun RegisterPress(label: String, enabled: Boolean, onClick: () -> Unit) {
    RegisterPress(enabled, onClick)
    val h = LocalRowHandle.current ?: return
    val token = remember { Any() }
    SideEffect {
        val b = h.buttons.firstOrNull { it.token === token }
        if (b == null) {
            h.buttons.add(RowButton(token, label, enabled, onClick))
        } else {
            b.label = label
            b.enabled = enabled
            b.onClick = onClick
        }
    }
    DisposableEffect(h, token) {
        onDispose { h.buttons.removeAll { it.token === token } }
    }
}

/**
 * 2.15.0: a chip tells its row it is there (label, chosen or not, what a tap does) so the dial can reach every chip;
 * returns the modifier that records where the chip sits (a plain Modifier outside the console).
 */
@Composable
internal fun RegisterChip(label: String, selected: Boolean, onClick: () -> Unit): Modifier {
    val h = LocalRowHandle.current ?: return Modifier
    val chip = remember(h) { RowChip(label, selected, onClick) }
    SideEffect {
        chip.label = label
        chip.selected = selected
        chip.onClick = onClick
        if (h.chips.none { it === chip }) h.chips.add(chip)
    }
    DisposableEffect(h, chip) {
        onDispose { h.chips.removeAll { it === chip } }
    }
    return Modifier.onGloballyPositioned { chip.coords = it }
}

/** A choice (pills, a rotary selector) tells its row its options so the dial can turn through them. */
@Composable
internal fun RegisterChoice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val h = LocalRowHandle.current ?: return
    SideEffect { h.choice = if (options.size >= 2) RowChoice(options.toList(), selected.coerceIn(0, options.size - 1), onSelect) else null }
}
