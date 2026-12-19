package com.ondelune.player.ui

import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.ondelune.player.skin.AmbientFx
import kotlin.math.max
import kotlin.math.min

/**
 * v2.0.1: real water. Inside a water area of the room's own picture (a polygon in the plate's fractions), the
 * picture itself ripples: its reflection wavers with waves that lengthen toward the viewer, and the brightest
 * parts of the water catch small moving glints. Drawn with a GPU shader over each plate (day, dusk, night) at
 * that plate's alpha, before the record, so the record and arm stay on top. It never touches the audio.
 */
private const val WATER_AGSL = """
uniform shader image;
uniform float t;
uniform float top;
uniform float bot;
uniform float unit;
uniform float amp;
uniform float glint;
half4 main(float2 p) {
    float d = clamp((p.y - top) / max(bot - top, 1.0), 0.0, 1.0);
    float2 u = p / unit;
    float A = amp * unit * (0.35 + 0.65 * d);
    float k = 6.2831 / (6.0 + 18.0 * d);
    float dx = A * (0.7 * sin(k * u.y + t * 2.2) + 0.3 * sin(k * 0.55 * u.y - t * 1.4 + u.x * 0.02));
    float dy = A * 0.25 * sin(k * 0.8 * u.y + u.x * 0.05 + t * 1.7);
    half4 c = image.eval(p + float2(dx, dy));
    float L = (c.r + c.g + c.b) / 3.0;
    float hi = clamp((L - 0.42) / 0.40, 0.0, 1.0);
    // Glints: a scattered few cells of the water flash briefly, each on its own clock (never a regular pattern).
    float2 cs = float2(7.0, 3.0) * (0.6 + 0.8 * d);
    float2 cell = floor(u / cs);
    float rnd = fract(sin(dot(cell, float2(12.9898, 78.233))) * 43758.5453);
    float rnd2 = fract(sin(dot(cell, float2(39.346, 11.135))) * 24634.6345);
    float2 f = fract(u / cs) - float2(0.25 + 0.5 * rnd2, 0.5);
    float dot1 = clamp(1.0 - length(f * float2(1.0, 2.2)) * 3.2, 0.0, 1.0);
    float flash = clamp((sin(t * (1.3 + 1.7 * rnd) + rnd * 40.0) - 0.86) / 0.14, 0.0, 1.0);
    float g = (rnd > 0.55 ? 1.0 : 0.0) * dot1 * flash * hi * glint;
    c.rgb = c.rgb + (half3(1.0) - c.rgb) * half(g * 0.8);
    return c;
}
"""

/** Per deck: one shader per plate picture, and the water areas laid out for the current fit. */
class WaterCache {
    private class Entry(val shader: RuntimeShader, val bmpShader: BitmapShader, val paint: Paint) {
        var fit: PlateFit? = null
        var bw = 0
        var bh = 0
    }
    private val entries = HashMap<android.graphics.Bitmap, Entry>()
    private val m = Matrix()
    private var fitKey: PlateFit? = null
    private var fxKey: List<AmbientFx>? = null
    private val paths = ArrayList<android.graphics.Path>()
    private val tops = ArrayList<Float>()
    private val bots = ArrayList<Float>()
    private var waters: List<AmbientFx> = emptyList()
    private var broken = false // a shader that fails to compile or draw disables water instead of crashing the deck

    private fun layout(fx: List<AmbientFx>, fit: PlateFit) {
        if (fit === fitKey && fx === fxKey) return
        fitKey = fit
        fxKey = fx
        waters = fx.filter { it.type == "water" && it.path.size >= 6 }
        paths.clear()
        tops.clear()
        bots.clear()
        for (w in waters) {
            val p = android.graphics.Path()
            var t = Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            var i = 0
            while (i + 1 < w.path.size) {
                val x = fit.x(w.path[i])
                val y = fit.y(w.path[i + 1])
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                t = min(t, y)
                b = max(b, y)
                i += 2
            }
            p.close()
            paths += p
            tops += t
            bots += b
        }
    }

    fun draw(scope: DrawScope, img: ImageBitmap, fit: PlateFit, alpha: Float, fx: List<AmbientFx>, time: Float) {
        if (broken || alpha <= 0.002f || fx.isEmpty()) return
        runCatching { drawInner(scope, img, fit, alpha, fx, time) }.onFailure { broken = true; entries.clear() }
    }

    private fun drawInner(scope: DrawScope, img: ImageBitmap, fit: PlateFit, alpha: Float, fx: List<AmbientFx>, time: Float) {
        layout(fx, fit)
        if (waters.isEmpty()) return
        val bmp = img.asAndroidBitmap()
        if (bmp.isRecycled) return
        val e = entries.getOrPut(bmp) {
            // v2.2.0 final: at most the 3 plates drawn together (day, dusk, night); 7 pinned old plates' bitmaps (fold/room changes).
            if (entries.size >= 3) entries.clear()
            val bs = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val rs = RuntimeShader(WATER_AGSL)
            rs.setInputShader("image", bs)
            Entry(rs, bs, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = rs })
        }
        // The picture's pixels onto the screen, as drawPlate places it.
        m.reset()
        m.setScale(fit.dstW / bmp.width, fit.dstH / bmp.height)
        m.postTranslate(fit.ox, fit.oy)
        e.bmpShader.setLocalMatrix(m)
        // v2.0.1 fix: RuntimeShader keeps the child shader as it was when it was set, so a new local matrix only
        // takes effect once the child is set again. Without this the water sampled the picture at raw screen
        // pixels (pieces of the deck, crate and rug showing up in the pool and windows on the unfolded screen).
        if (e.fit !== fit || e.bw != bmp.width || e.bh != bmp.height) {
            e.shader.setInputShader("image", e.bmpShader)
            e.fit = fit
            e.bw = bmp.width
            e.bh = bmp.height
        }
        val unit = fit.dstW / 1080f
        e.shader.setFloatUniform("t", time)
        e.shader.setFloatUniform("unit", max(unit, 0.05f))
        e.paint.alpha = (255f * alpha).toInt().coerceIn(0, 255)
        scope.drawIntoCanvas { c ->
            for (i in waters.indices) {
                val w = waters[i]
                e.shader.setFloatUniform("top", tops[i])
                e.shader.setFloatUniform("bot", bots[i])
                e.shader.setFloatUniform("amp", w.amp)
                e.shader.setFloatUniform("glint", w.amount)
                c.nativeCanvas.drawPath(paths[i], e.paint)
            }
        }
    }
}
