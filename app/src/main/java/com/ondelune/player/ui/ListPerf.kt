package com.ondelune.player.ui

import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp

/*
 * v0.9 A — small helpers that keep long browse lists and grids smooth (about 1,400 songs).
 */

/**
 * Where an item is on screen, worked out only when it is asked for (a tap), instead of onGloballyPositioned, which
 * computed every visible item's bounds on every scroll frame.
 */
internal class BoundsHolder {
    var coords: LayoutCoordinates? = null

    fun rect(): Rect {
        val c = coords ?: return Rect.Zero
        return if (c.isAttached) c.boundsInRoot() else Rect.Zero
    }
}

/** Remembers this node's coordinates in [holder] (cheap: a reference, no geometry per frame). */
internal fun Modifier.trackBounds(holder: BoundsHolder): Modifier = this.onPlaced { holder.coords = it }

/**
 * The dotted leader of the engraved directory and the liner notes: dots of [dot] radius every [step], at [dy]
 * below the centre, from [textEnd] + [gap] to [endInset] short of the right edge. The dots are worked out once
 * per size and title width and drawn in a single drawPoints call (it used to be one drawCircle per dot, redrawn
 * on every frame of a scroll).
 */
internal fun Modifier.dottedLeader(
    color: Color,
    alpha: Float,
    textEnd: State<Float>,
    dot: Dp,
    step: Dp,
    dy: Dp,
    gap: Dp,
    endInset: Dp,
): Modifier = this.drawWithCache {
    val stepPx = step.toPx().coerceAtLeast(1f)
    val r = dot.toPx()
    val y = size.height / 2f + dy.toPx()
    val end = size.width - endInset.toPx()
    val pts = ArrayList<Offset>()
    var x = textEnd.value + gap.toPx()
    while (x < end) {
        pts += Offset(x, y)
        x += stepPx
    }
    onDrawBehind {
        if (pts.isNotEmpty()) drawPoints(pts, PointMode.Points, color, strokeWidth = r * 2f, cap = StrokeCap.Round, alpha = alpha)
    }
}
