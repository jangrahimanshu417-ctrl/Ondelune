package com.ondelune.player.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import com.ondelune.player.Prefs
import com.ondelune.player.skin.AmbientFx
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** v2.0: true when the rooms' gentle movements should play (the setting, and the system's reduce-motion). */
fun ambientOn(reduceMotion: Boolean): Boolean = Prefs.ambientMotion && !reduceMotion

/**
 * v2.0: a room's gentle movements, drawn over its picture: city lights that twinkle like stars, light dancing on
 * water, fog drifting, flames breathing, a pierced lantern's stars. Everything is screen-blended light (nothing
 * darkens the picture), built once per size and driven by the deck's frame clock ([DeckMotion.time]), so it costs
 * a few draws a frame and never touches the audio. [night] 0..1 is how dark the room is: lights and flames grow
 * with the night, sunlit water fades. Off when the setting is off or the system asks for less motion.
 */
@Composable
fun AmbientLayer(fx: List<AmbientFx>, fit: PlateFit, motion: DeckMotion, night: () -> Float, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    // The setting applies at once (Prefs.version changes with every preference).
    val prefsVersion by Prefs.version.collectAsState()
    val on = remember(prefsVersion, reduceMotion) { ambientOn(reduceMotion) }
    if (fx.isEmpty() || !on) return
    Spacer(
        modifier.fillMaxSize().drawWithCache {
            // "water" ripples the picture itself and is drawn on the deck (WaterCache); the rest is light drawn here.
            // 2.6.0 G2: so is "breeze" (a curtain swaying).
            val parts = fx.filter { it.type != "water" && it.type != "breeze" }.map { AmbientPart.of(it, fit) }
            onDrawBehind {
                val t = motion.time
                val n = night().coerceIn(0f, 1f)
                val vis = (1f - motion.eggAlpha * 0.9f).coerceIn(0f, 1f)
                if (vis <= 0.01f) return@onDrawBehind
                for (p in parts) p.draw(this, t, n, vis)
            }
        },
    )
}

/** One effect, laid out on screen once per size; [draw] allocates nothing. */
private sealed class AmbientPart {
    abstract fun draw(s: DrawScope, t: Float, night: Float, vis: Float)

    companion object {
        fun of(f: AmbientFx, fit: PlateFit): AmbientPart {
            val col = Color(f.color.toInt())
            return when (f.type) {
                "twinkle" -> Twinkle(f, fit, col)
                "shimmer" -> Shimmer(f, fit, col)
                "drift" -> Drift(f, fit, col)
                "flicker" -> Flicker(f, fit, col)
                else -> Stars(f, fit, col)
            }
        }

        /** A fixed pseudo-random 0..1 per index (the same lights every time the room opens). */
        fun hash(i: Int, salt: Int): Float {
            var x = i * 374761393 + salt * 668265263
            x = (x xor (x ushr 13)) * 1274126177
            return ((x xor (x ushr 16)) and 0xFFFF) / 65535f
        }
    }

    /** Points spread evenly along a polyline; each breathes with its own period and phase, now and then flaring. */
    class Twinkle(f: AmbientFx, fit: PlateFit, col: Color) : AmbientPart() {
        private val pts: Array<Offset>
        private val period = FloatArray(f.count)
        private val phase = FloatArray(f.count)
        private val size = FloatArray(f.count)
        private val amount = f.amount
        private val glow: Brush
        private val core = col
        private val r0 = max(1.2f, f.r * fit.dstW)

        init {
            val p = f.path
            val segs = p.size / 2 - 1
            val lens = FloatArray(max(segs, 0))
            var total = 0f
            for (k in 0 until segs) {
                lens[k] = hypot((p[2 * k + 2] - p[2 * k]) * fit.dstW, (p[2 * k + 3] - p[2 * k + 1]) * fit.dstH)
                total += lens[k]
            }
            pts = Array(f.count) { i ->
                var d = total * (i + 0.5f) / f.count + (hash(i, 7) - 0.5f) * total / f.count * 0.6f
                var k = 0
                while (k < segs - 1 && d > lens[k]) {
                    d -= lens[k]
                    k++
                }
                val u = if (segs > 0 && lens[k] > 0f) (d / lens[k]).coerceIn(0f, 1f) else 0f
                if (segs <= 0) Offset(fit.x(p.getOrElse(0) { 0f }), fit.y(p.getOrElse(1) { 0f })) else
                    Offset(
                        fit.x(p[2 * k] + (p[2 * k + 2] - p[2 * k]) * u),
                        fit.y(p[2 * k + 1] + (p[2 * k + 3] - p[2 * k + 1]) * u),
                    )
            }
            for (i in 0 until f.count) {
                period[i] = 1.6f + 2.8f * hash(i, 11)
                phase[i] = 2f * PI.toFloat() * hash(i, 13)
                size[i] = 0.7f + 0.6f * hash(i, 17)
            }
            glow = Brush.radialGradient(
                0f to col.copy(alpha = 0.95f), 0.25f to col.copy(alpha = 0.45f), 1f to Color.Transparent,
                center = Offset.Zero, radius = r0 * 3f,
            )
        }

        override fun draw(s: DrawScope, t: Float, night: Float, vis: Float) {
            val k = amount * vis * (0.55f + 0.45f * night)
            for (i in pts.indices) {
                val w = sin(t * 2f * PI.toFloat() / period[i] + phase[i])
                // Mostly a soft breath; the top of each cycle flares like a star.
                val a = (0.18f + 0.32f * (w * 0.5f + 0.5f) + 0.5f * max(0f, w - 0.82f) / 0.18f).coerceIn(0f, 1f) * k
                if (a < 0.02f) continue
                val p = pts[i]
                val sc = size[i] * (0.85f + 0.3f * max(0f, w))
                s.translate(p.x, p.y) {
                    drawCircle(glow, r0 * 3f * sc, Offset.Zero, alpha = a, blendMode = BlendMode.Screen)
                    drawCircle(core, r0 * 0.45f * sc, Offset.Zero, alpha = a, blendMode = BlendMode.Screen)
                }
            }
        }
    }

    /** Light dancing on water: thin bright ripples sliding sideways at different speeds, inside a box. */
    class Shimmer(f: AmbientFx, fit: PlateFit, col: Color) : AmbientPart() {
        private val left = fit.x(f.x)
        private val top = fit.y(f.y)
        private val w = f.w * fit.dstW
        private val h = f.h * fit.dstH
        private val n = f.count.coerceIn(4, 60)
        private val amount = f.amount
        private val rowY = FloatArray(n) { top + h * (it + hash(it, 3)) / n }
        private val rowLen = FloatArray(n) { w * (0.08f + 0.16f * hash(it, 5)) }
        private val rowSpeed = FloatArray(n) { (if (hash(it, 9) > 0.5f) 1f else -1f) * w * (0.015f + 0.03f * hash(it, 19)) }
        private val rowPhase = FloatArray(n) { hash(it, 23) }
        private val thick = max(1.5f, h / n * 0.6f) // v2.0.1: real glints, not hairlines
        // One brush per row, spanning exactly that row's streak (gradient extents are in pixels).
        private val streaks = Array(n) {
            Brush.horizontalGradient(
                0f to Color.Transparent, 0.5f to col.copy(alpha = 0.95f), 1f to Color.Transparent, startX = 0f, endX = max(1f, rowLen[it]),
            )
        }

        override fun draw(s: DrawScope, t: Float, night: Float, vis: Float) {
            if (w <= 1f || h <= 1f) return
            val k = amount * vis * (1f - 0.55f * night)
            if (k < 0.02f) return
            s.clipRect(left, top, left + w, top + h) {
                for (i in 0 until n) {
                    val len = rowLen[i]
                    val span = w + len
                    var x = (rowPhase[i] * span + rowSpeed[i] * t) % span
                    if (x < 0f) x += span
                    val y = rowY[i]
                    // Rows nearer the viewer (lower) are a touch longer and brighter.
                    val depth = 0.6f + 0.4f * (y - top) / h
                    val a = (0.55f + 0.45f * sin(t * 1.7f + i * 1.3f)) * k * depth
                    if (a < 0.02f) continue
                    translate(left + x - len, y) {
                        drawRect(streaks[i], Offset.Zero, Size(len, thick), alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    }
                }
            }
        }
    }

    /** Fog: a few very soft, wide banks drifting slowly across a box and back, breathing in density. */
    class Drift(f: AmbientFx, fit: PlateFit, col: Color) : AmbientPart() {
        private val left = fit.x(f.x)
        private val top = fit.y(f.y)
        private val w = f.w * fit.dstW
        private val h = f.h * fit.dstH
        private val n = f.count.coerceIn(2, 8)
        private val amount = f.amount
        private val bankR = max(w, h) * 0.45f
        private val bank = Brush.radialGradient(
            0f to col.copy(alpha = 0.55f), 0.5f to col.copy(alpha = 0.22f), 1f to Color.Transparent,
            center = Offset.Zero, radius = bankR,
        )
        private val y0 = FloatArray(n) { top + h * (0.25f + 0.5f * hash(it, 29)) }
        private val speed = FloatArray(n) { w * (0.006f + 0.008f * hash(it, 31)) }
        private val phase = FloatArray(n) { hash(it, 37) }

        override fun draw(s: DrawScope, t: Float, night: Float, vis: Float) {
            if (w <= 1f || h <= 1f) return
            val k = amount * vis * 0.55f
            s.clipRect(left, top, left + w, top + h) {
                for (i in 0 until n) {
                    val span = w + bankR * 2f
                    val x = left - bankR + ((phase[i] * span + speed[i] * t) % span)
                    val a = (0.5f + 0.5f * sin(t * 0.21f + i * 2.1f)) * k
                    translate(x, y0[i]) {
                        drawOval(bank, Offset(-bankR, -bankR * 0.35f), Size(bankR * 2f, bankR * 0.7f), alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    }
                }
            }
        }
    }

    /** A flame's glow: two slow, uneven breaths and a quick flutter, never a strobe. */
    class Flicker(f: AmbientFx, fit: PlateFit, col: Color) : AmbientPart() {
        private val c = fit.pt(f.x, f.y)
        private val r = max(2f, f.r * fit.dstW)
        private val amount = f.amount
        private val glow = Brush.radialGradient(
            0f to col.copy(alpha = 0.8f), 0.3f to col.copy(alpha = 0.3f), 1f to Color.Transparent,
            center = Offset.Zero, radius = r,
        )

        override fun draw(s: DrawScope, t: Float, night: Float, vis: Float) {
            val wob = 0.5f * sin(t * 2.3f) + 0.3f * sin(t * 5.1f + 1.7f) + 0.2f * sin(t * 13.7f)
            val a = ((0.35f + 0.45f * night) * (0.78f + 0.22f * wob)) * amount * vis
            val sc = 0.94f + 0.06f * wob
            s.translate(c.x, c.y - r * 0.04f * wob) {
                drawCircle(glow, r * sc, Offset.Zero, alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
            }
        }
    }

    /** A pierced lantern's light: tiny star specks thrown round it, each shimmering with the flame. */
    class Stars(f: AmbientFx, fit: PlateFit, col: Color) : AmbientPart() {
        private val n = f.count.coerceIn(4, 120)
        private val amount = f.amount
        private val r = max(2f, f.r * fit.dstW)
        private val pts = Array(n) { i ->
            val ang = 2f * PI.toFloat() * hash(i, 41)
            val d = r * (0.35f + 0.65f * kotlin.math.sqrt(hash(i, 43)))
            fit.pt(f.x, f.y) + Offset(kotlin.math.cos(ang) * d, sin(ang) * d * 0.8f)
        }
        private val dot = max(0.8f, r * 0.012f)
        private val col = col

        override fun draw(s: DrawScope, t: Float, night: Float, vis: Float) {
            val flame = 0.8f + 0.2f * sin(t * 2.3f) + 0.1f * sin(t * 7.9f)
            val k = amount * vis * (0.3f + 0.7f * night) * flame
            if (k < 0.02f) return
            for (i in pts.indices) {
                val w = sin(t * (1.1f + hash(i, 47)) + i * 0.9f)
                val a = (0.25f + 0.75f * abs(w)) * k
                val p = pts[i]
                s.drawCircle(col, dot * (0.8f + 0.5f * abs(w)), p, alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
            }
        }
    }
}
