package com.ondelune.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * v0.9.6 RC1: Recap v2, exactly the Gold Pressing concept. Each scene is a photo-real, text-free art plate
 * (assets/recap/plate_<scene>.webp, 1080×2340) with only the live text drawn by the app. Every position and size
 * lives in assets/recap/plates.json, normalised to the plate (x, y in 0..1 of its width / height, sizes as a
 * fraction of its width), so the plates can be re-measured without code changes. A missing plate falls back to
 * the v0.9.5 code-drawn scene; when no plate exists at all, Recap.kt runs the old flow untouched.
 */

// ---------------------------------------------------------------- plates.json

private fun JSONObject?.num(k: String, def: Float): Float {
    if (this == null || !has(k)) return def
    val v = optDouble(k, Double.NaN)
    return if (v.isNaN() || v.isInfinite()) def else v.toFloat()
}

private fun JSONObject?.obj(k: String): JSONObject? = this?.optJSONObject(k)

private fun JSONObject?.flag(k: String, def: Boolean): Boolean = if (this == null || !has(k)) def else optBoolean(k, def)

private fun JSONObject?.text(k: String, def: String): String {
    if (this == null || !has(k) || isNull(k)) return def
    return optString(k, def)
}

private fun parseColor(s: String?, def: Color): Color {
    if (s.isNullOrBlank()) return def
    return runCatching { Color(android.graphics.Color.parseColor(s.trim())) }.getOrDefault(def)
}

internal class PDash(val y: Float, val x0: Float, val x1: Float, val gap: Float, val stroke: Float) {
    companion object {
        fun from(o: JSONObject?, d: PDash): PDash = PDash(
            o.num("y", d.y), o.num("x0", d.x0), o.num("x1", d.x1), o.num("gap", d.gap), o.num("stroke", d.stroke),
        )
    }
}

internal class PText(val x: Float, val y: Float, val width: Float, val size: Float, val tracking: Float, val fit: Boolean) {
    companion object {
        fun from(o: JSONObject?, d: PText): PText = PText(
            o.num("x", d.x), o.num("y", d.y), o.num("width", d.width), o.num("size", d.size),
            o.num("tracking", d.tracking), o.flag("fit", d.fit),
        )
    }
}

internal class PSlot(
    val text: String,
    val x: Float,
    val y: Float,
    val size: Float,
    val width: Float,
    val font: String,
    val color: Color,
    val tracking: Float,
)

internal class IntroCfg(
    val dashes: PDash,
    val title: PText,
    val whisper: PText,
    val tap: PText,
    val lampX: Float,
    val lampY: Float,
    val lampR: Float,
    val glow: Float,
    val beamTop: Float,
    val beamBottom: Float,
    val halfTop: Float,
    val halfBottom: Float,
    val dust: Int,
    val pushIn: Float,
    val press: PressCfg? = null, // v1.0.0
)

/** v1.0.0: the press scene's moving parts (plates.json "intro.press"); x as fractions of plate width, y of height. */
internal class PressCfg(
    val patchX: Float, val patchY: Float, val patchW: Float, val patchH: Float,
    val headX: Float, val headY: Float, val headW: Float, val headH: Float,
    val drop: Float,
    val glowCx: Float, val glowCy: Float, val glowRx: Float, val glowRy: Float,
    val steamY: Float, val steamXl: Float, val steamXr: Float,
    val start: Float, val fall: Float, val hold: Float, val lift: Float,
) {
    val impact: Float get() = start + fall
    val liftAt: Float get() = start + fall + hold

    /** How far the head has come down (0 = at rest, 1 = on the record) at [e] seconds into the scene. */
    fun down(e: Float): Float {
        if (e <= start) return 0f
        if (e < impact) {
            val p = (e - start) / fall
            return p * p * p // gathering weight
        }
        val q = e - impact
        if (q < 0.35f) return 1f - 0.05f * abs(sin(q * 26f)) * exp(-q * 11f) // a small bounce on the stops
        if (e < liftAt) return 1f
        val p = ((e - liftAt) / lift).coerceIn(0f, 1f)
        return 1f - p * p * (3f - 2f * p)
    }

    companion object {
        fun from(o: JSONObject?): PressCfg? {
            if (o == null) return null
            val pa = o.obj("patch")
            val he = o.obj("head")
            val gl = o.obj("glow")
            val st = o.obj("steam")
            val ti = o.obj("timing")
            if (pa == null || he == null) return null
            return PressCfg(
                pa.num("x", 0.013f), pa.num("y", 0.386f), pa.num("w", 0.966f), pa.num("h", 0.288f),
                he.num("x", 0.053f), he.num("y", 0.415f), he.num("w", 0.884f), he.num("h", 0.207f),
                o.num("drop", 0.045f).coerceIn(0f, 0.2f),
                gl.num("cx", 0.5f), gl.num("cy", 0.689f), gl.num("rx", 0.46f), gl.num("ry", 0.06f),
                st.num("y", 0.62f), st.num("xl", 0.075f), st.num("xr", 0.925f),
                ti.num("start", 0.9f).coerceIn(0f, 5f), ti.num("fall", 0.62f).coerceIn(0.1f, 3f),
                ti.num("hold", 1.15f).coerceIn(0f, 5f), ti.num("lift", 1.5f).coerceIn(0.2f, 5f),
            )
        }
    }
}

internal class HoursCfg(
    val dashes: PDash,
    val title: PText,
    val tap: PText,
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val angle: Float,
    val span: Float,
    val size: Float,
    val reveal: Float,
    // The etched words (0.9.7): a quadratic baseline on the record plane (x of width, y of height),
    // the letters' up vector (x of width, y of height), the reference text that sets letter size, max widening.
    val p0x: Float = 0.2237f,
    val p0y: Float = 0.6521f,
    val ctlX: Float = 0.4565f,
    val ctlY: Float = 0.6179f,
    val p2x: Float = 0.6894f,
    val p2y: Float = 0.5721f,
    val ux: Float = -0.0170f,
    val uy: Float = -0.0340f,
    val ref: String = "142 hours",
    val stretch: Float = 1.35f,
    val scale: Float = 0.8f,
    // v2.3.0: the height of the "h" ascender as a fraction of plate width, measured on the approved concept.
    val asc: Float = 0.0733f,
)

internal class SlotsCfg(val dashes: PDash, val tap: PText, val slots: List<PSlot>)

/** v2.3.0 R5: a page title or caption sized by its capital height and spanning the width measured on the concept. */
internal class CapText(val text: String, val x: Float, val base: Float, val cap: Float, val width: Float, val spaced: Boolean) {
    companion object {
        fun from(o: JSONObject?, d: CapText): CapText = CapText(
            o.text("text", d.text), o.num("x", d.x), o.num("base", d.base), o.num("cap", d.cap),
            o.num("width", d.width), o.flag("spaced", d.spaced),
        )
    }
}

/** v2.3.0 R5: one line of text lying on a flat face of the plate, in that face's own units (see [planeMatrix]). */
internal class PlaneLine(val u: Float, val v: Float, val cap: Float, val maxW: Float) {
    companion object {
        fun from(o: JSONObject?, d: PlaneLine): PlaneLine = PlaneLine(
            o.num("u", d.u), o.num("v", d.v), o.num("cap", d.cap).coerceAtLeast(1f), o.num("maxw", d.maxW).coerceIn(0.1f, 1f),
        )
    }
}

private fun JSONObject?.quad(k: String, def: FloatArray): FloatArray {
    val a = this?.optJSONArray(k) ?: return def
    if (a.length() != 8) return def
    val out = FloatArray(8)
    for (i in 0 until 8) {
        val v = a.optDouble(i, Double.NaN)
        if (v.isNaN() || v.isInfinite()) return def
        out[i] = v.toFloat()
    }
    return out
}

/**
 * v2.3.0 R5: "The song that stayed". The counter's three drums and the brass nameplate are flat faces seen in
 * perspective, so their text is laid out flat in each face's own units and mapped onto the four corners measured
 * on the approved concept (TL, TR, BR, BL as plate fractions). Every letter then sits in the plate itself: the
 * baseline runs with the plate's edges and the letters stand the way the plate stands, never a rotated block.
 */
internal class SongCfg(
    val dashes: PDash,
    val title: CapText,
    val tap: CapText,
    val titleColor: Color,
    val tapColor: Color,
    val gold: Color,
    val plateQuad: FloatArray,
    val plateW: Float,
    val plateH: Float,
    val line1: PlaneLine,
    val line2: PlaneLine,
    val ink: Color,
    val windowQuad: FloatArray,
    val windowW: Float,
    val windowH: Float,
    val wheels: FloatArray,
    val wheelV: Float,
    val digitCap: Float,
    val digitColor: Color,
) {
    companion object {
        fun from(o: JSONObject?): SongCfg {
            val np = o.obj("nameplate")
            val cw = o.obj("counter")
            val wa = cw?.optJSONArray("wheels")
            val wheels = if (wa != null && wa.length() == 3) {
                FloatArray(3) { i -> wa.optDouble(i, 0.5).toFloat().let { if (it.isNaN()) 0.5f else it.coerceIn(0f, 1f) } }
            } else {
                floatArrayOf(0.2175f, 0.5495f, 0.8817f)
            }
            return SongCfg(
                PDash.from(o.obj("dashes"), PDash(0.0406f, 0.2824f, 0.7157f, 0.0148f, 0.0028f)),
                CapText.from(o.obj("title"), CapText("THE SONG THAT STAYED", 0.5028f, 0.0932f, 0.0278f, 0.7685f, true)),
                CapText.from(o.obj("tap"), CapText("Tap to continue", 0.5f, 0.9419f, 0.0222f, 0.213f, false)),
                parseColor(o.text("titleColor", ""), Color(0xFFF9D07B)),
                parseColor(o.text("tapColor", ""), Color(0xFFEFC774)),
                parseColor(o.text("gold", ""), Color(0xFFEECE7C)),
                np.quad("quad", floatArrayOf(0.50157f, 0.59145f, 0.89898f, 0.60816f, 0.87213f, 0.67000f, 0.44620f, 0.64821f)),
                np.num("w", 440f).coerceAtLeast(10f),
                np.num("h", 140f).coerceAtLeast(10f),
                PlaneLine.from(np.obj("line1"), PlaneLine(0.5015f, 0.437f, 35f, 0.80f)),
                PlaneLine.from(np.obj("line2"), PlaneLine(0.5015f, 0.724f, 22.5f, 0.70f)),
                parseColor(np.text("ink", ""), Color(0xFF281B0F)),
                cw.quad("quad", floatArrayOf(0.56574f, 0.50256f, 0.81574f, 0.50897f, 0.80833f, 0.56538f, 0.56574f, 0.55812f)),
                cw.num("w", 270f).coerceAtLeast(10f),
                cw.num("h", 130f).coerceAtLeast(10f),
                wheels,
                cw.num("v", 0.487f).coerceIn(0f, 1f),
                cw.num("cap", 47f).coerceAtLeast(1f),
                parseColor(cw.text("color", ""), Color(0xFFECBA6E)),
            )
        }
    }
}

/** v2.3.0 R5: one line of lettering around the medallion's rim (coin units: the rim is radius 1). */
internal class ArcLine(val r: Float, val cap: Float, val a0: Float, val a1: Float) {
    companion object {
        fun from(o: JSONObject?, d: ArcLine): ArcLine = ArcLine(
            o.num("r", d.r).coerceIn(0.1f, 1.2f), o.num("cap", d.cap).coerceIn(0.01f, 0.4f), o.num("a0", d.a0), o.num("a1", d.a1),
        )
    }
}

/**
 * v2.3.0 R5: "The voice of your year". The singer's name runs over the top of the gold medallion and the hours
 * together under it, struck into the coin: the coin is a circle seen at an angle (an ellipse of half-axes a and b,
 * turned by rot degrees), measured on the approved concept.
 */
internal class VoiceCfg(
    val dashes: PDash,
    val title1: CapText,
    val title2: CapText,
    val tap: CapText,
    val titleColor: Color,
    val tapColor: Color,
    val gold: Color,
    val cx: Float,
    val cy: Float,
    val a: Float,
    val b: Float,
    val rot: Float,
    val top: ArcLine,
    val bottom: ArcLine,
    val ink: Color,
    val inkAlpha: Float,
    val lit: Color,
    val litAlpha: Float,
    val litOffset: Float,
    val maxSpacing: Float,
) {
    companion object {
        fun from(o: JSONObject?): VoiceCfg {
            val m = o.obj("medallion")
            return VoiceCfg(
                PDash.from(o.obj("dashes"), PDash(0.0406f, 0.2824f, 0.7157f, 0.0148f, 0.0028f)),
                CapText.from(o.obj("title1"), CapText("THE VOICE OF", 0.5f, 0.0910f, 0.0287f, 0.4287f, true)),
                CapText.from(o.obj("title2"), CapText("YOUR YEAR", 0.5f, 0.1145f, 0.0296f, 0.3380f, true)),
                CapText.from(o.obj("tap"), CapText("Tap to continue", 0.5f, 0.9466f, 0.0222f, 0.213f, false)),
                parseColor(o.text("titleColor", ""), Color(0xFFF9D07B)),
                parseColor(o.text("tapColor", ""), Color(0xFFEFC774)),
                parseColor(o.text("gold", ""), Color(0xFFEECE7C)),
                m.num("cx", 0.4935f),
                m.num("cy", 0.5150f),
                m.num("a", 0.3778f).coerceIn(0.05f, 1f),
                m.num("b", 0.2639f).coerceIn(0.05f, 1f),
                m.num("rot", 3.5f),
                ArcLine.from(m.obj("top"), ArcLine(0.765f, 0.135f, -152f, -14f)),
                ArcLine.from(m.obj("bottom"), ArcLine(0.925f, 0.098f, 139f, 26f)),
                parseColor(m.text("ink", ""), Color(0xFF40250F)),
                m.num("inkAlpha", 0.92f).coerceIn(0f, 1f),
                parseColor(m.text("lit", ""), Color(0xFFFFE296)),
                m.num("litAlpha", 0.55f).coerceIn(0f, 1f),
                m.num("litOffset", 0.000926f).coerceIn(0f, 0.01f),
                m.num("maxSpacing", 0.35f).coerceIn(0f, 1f),
            )
        }
    }
}

/**
 * v2.3.0 R5: "Twelve moons". The year's twelve months as twelve moon discs set in the velvet tray, each lit to
 * its share of the best month's listening (a new moon for a silent month, full for the best). The discs and the
 * month letters are the approved concept's own; the moons' faces are painted from the concept's full December
 * moon, so every phase is the same real moon.
 */
internal class MoonsCfg(
    val dashes: PDash,
    val title: CapText,
    val tap: CapText,
    val titleColor: Color,
    val tapColor: Color,
    val gold: Color,
    /** cx, cy (plate fractions), rx, ry (fractions of plate width) per month, January first. */
    val discs: FloatArray,
    val source: Int,
    val sample: Float,
    val faceX: Float,
    val faceY: Float,
    val nudge: Float,
    val soft: Float,
    val power: Float,
    val darkScale: Float,
    val darkAdd: Color,
    val minLit: Float,
) {
    companion object {
        private val DISCS = floatArrayOf(
            0.2926f, 0.3415f, 0.0833f, 0.0602f, 0.5208f, 0.3457f, 0.0829f, 0.0602f, 0.7731f, 0.3491f, 0.0796f, 0.0639f,
            0.2593f, 0.4329f, 0.0806f, 0.0620f, 0.4986f, 0.4355f, 0.0792f, 0.0602f, 0.7644f, 0.4400f, 0.0856f, 0.0671f,
            0.2398f, 0.5241f, 0.0852f, 0.0681f, 0.4903f, 0.5306f, 0.0856f, 0.0662f, 0.7579f, 0.5333f, 0.0829f, 0.0657f,
            0.2157f, 0.6246f, 0.0852f, 0.0681f, 0.4787f, 0.6295f, 0.0880f, 0.0694f, 0.7500f, 0.6333f, 0.0889f, 0.0713f,
        )

        fun from(o: JSONObject?): MoonsCfg {
            val f = o.obj("faces")
            val da = o?.optJSONArray("discs")
            val discs = if (da != null && da.length() == 48) {
                val out = FloatArray(48)
                var ok = true
                for (i in 0 until 48) {
                    val v = da.optDouble(i, Double.NaN)
                    if (v.isNaN() || v.isInfinite()) ok = false else out[i] = v.toFloat()
                }
                if (ok) out else DISCS
            } else {
                DISCS
            }
            return MoonsCfg(
                PDash.from(o.obj("dashes"), PDash(0.0406f, 0.2824f, 0.7157f, 0.0148f, 0.0028f)),
                CapText.from(o.obj("title"), CapText("TWELVE MOONS", 0.5f, 0.0897f, 0.0287f, 0.4963f, true)),
                CapText.from(o.obj("tap"), CapText("Tap to continue", 0.5f, 0.9479f, 0.0222f, 0.213f, false)),
                parseColor(o.text("titleColor", ""), Color(0xFFF9D07B)),
                parseColor(o.text("tapColor", ""), Color(0xFFEFC774)),
                parseColor(o.text("gold", ""), Color(0xFFEECE7C)),
                discs,
                f.num("source", 11f).toInt().coerceIn(0, 11),
                f.num("sample", 0.78f).coerceIn(0.3f, 1f),
                f.num("faceX", 0.865f).coerceIn(0.3f, 1.2f),
                f.num("faceY", 0.84f).coerceIn(0.3f, 1.2f),
                f.num("nudge", 0.00185f).coerceIn(-0.02f, 0.02f),
                f.num("soft", 0.42f).coerceIn(0.02f, 1f),
                f.num("power", 1.3f).coerceIn(0.3f, 4f),
                f.num("darkScale", 0.10f).coerceIn(0f, 1f),
                parseColor(f.text("darkAdd", ""), Color(0xFF050609)),
                f.num("minLit", 0.06f).coerceIn(0f, 0.5f),
            )
        }
    }
}

internal class PrintCfg(
    val dashes: PDash,
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val gapTop: Float,
    val gapBottom: Float,
    val innerTop: Float,
    val innerBottom: Float,
    val inkAlpha: Float,
    val record: Float,
    val rimRadius: Float,
    val rimFrom: Float,
    val rimTo: Float,
    val rimSize: Float,
    val rimTracking: Float,
    val sTitle: Float,
    val sPressed: Float,
    val sSide: Float,
    val sSong: Float,
    val sHours: Float,
    val sStat: Float,
    val sListener: Float,
    val lineHeight: Float,
    val tailLineHeight: Float,
    val rule: Float,
    val btnY: Float,
    val btnX1: Float,
    val btnX2: Float,
    val btnW: Float,
    val btnH: Float,
    val btnText: Float,
    val btnStroke: Float,
    val shareCx: Float,
    val shareCy: Float,
    val shareSize: Float,
    // 0.9.7: the pill's gold line as a fraction of plate width (the concept's ~3 px at 1080).
    val btnStrokeW: Float = 0.0028f,
    // v0.9.9: the brass plaques (plates.json "print.plaques"): centre y, centres x, body width (of plate width),
    // the body's share of the picture width (the rest is shadow padding) and the two picture paths.
    val plaqueY: Float = 0.9076f,
    val plaqueX1: Float = 0.29f,
    val plaqueX2: Float = 0.71f,
    val plaqueW: Float = 0.36f,
    val plaqueBody: Float = 0.9263f,
    val plaqueSave: String = "recap/plaque_save.webp",
    val plaqueShare: String = "recap/plaque_share.webp",
)

internal class PlateConfig(
    val plateW: Float,
    val plateH: Float,
    val title: Color,
    val tap: Color,
    val gold: Color,
    val dashOff: Color,
    val ink: Color,
    val cream: Color,
    val intro: IntroCfg,
    val hours: HoursCfg,
    val album: SlotsCfg,
    val clock: SlotsCfg,
    val print: PrintCfg,
    val song: SongCfg = SongCfg.from(null),
    val voice: VoiceCfg = VoiceCfg.from(null),
    val moons: MoonsCfg = MoonsCfg.from(null),
) {
    companion object {
        private val DASH = PDash(0.055f, 0.22f, 0.78f, 0.028f, 0.0035f)
        private val TAP = PText(0.5f, 0.922f, 0.8f, 0.046f, 0f, false)

        private fun slots(a: JSONArray?, def: List<PSlot>, color: Color): List<PSlot> {
            if (a == null) return def
            val out = ArrayList<PSlot>()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                out += PSlot(
                    o.text("text", ""),
                    o.num("x", 0.5f),
                    o.num("y", 0.5f),
                    o.num("size", 0.05f),
                    o.num("width", 0.86f),
                    o.text("font", "serif"),
                    parseColor(o.text("color", ""), color),
                    o.num("tracking", 0f),
                )
            }
            return out
        }

        fun parse(root: JSONObject?): PlateConfig {
            val colors = root.obj("colors")
            val titleC = parseColor(colors.text("title", ""), Color(0xFFE9D3A0))
            val tapC = parseColor(colors.text("tap", ""), Color(0xFFCDAE6E))
            val goldC = parseColor(colors.text("gold", ""), Color(0xFFD9B26A))
            val offC = parseColor(colors.text("dashOff", ""), Color(0xFF8C8C8C))
            val inkC = parseColor(colors.text("ink", ""), Color(0xFF101424))
            val creamC = parseColor(colors.text("cream", ""), Color(0xFFF2E6C8))
            val plate = root.obj("plate")

            val i = root.obj("intro")
            val lamp = i.obj("lamp")
            val beam = i.obj("beam")
            val intro = IntroCfg(
                PDash.from(i.obj("dashes"), PDash(0.052f, 0.24f, 0.755f, 0.028f, 0.0035f)),
                PText.from(i.obj("title"), PText(0.5f, 0.186f, 0.85f, 0.07f, 0.28f, true)),
                PText.from(i.obj("whisper"), PText(0.5f, 0.222f, 0.8f, 0.036f, 0f, false)),
                PText.from(i.obj("tap"), TAP),
                lamp.num("x", 0.5f), lamp.num("y", 0.238f), lamp.num("radius", 0.42f), lamp.num("glow", 0.22f),
                beam.num("top", 0.25f), beam.num("bottom", 0.46f), beam.num("halfTop", 0.18f), beam.num("halfBottom", 0.30f),
                beam.num("count", 46f).toInt().coerceIn(0, 200),
                i.num("pushIn", 0.025f),
                runCatching { PressCfg.from(i.obj("press")) }.getOrNull(),
            )

            val h = root.obj("hours")
            val g = h.obj("groove")
            val hours = HoursCfg(
                PDash.from(h.obj("dashes"), PDash(0.058f, 0.25f, 0.74f, 0.028f, 0.0035f)),
                PText.from(h.obj("title"), PText(0.5f, 0.131f, 0.80f, 0.06f, 0.28f, true)),
                PText.from(h.obj("tap"), PText(0.5f, 0.925f, 0.8f, 0.046f, 0f, false)),
                g.num("cx", 0.10f), g.num("cy", 0.2008f), g.num("radius", 0.93f), g.num("angle", 68f),
                g.num("span", 80f), g.num("size", 0.115f), g.num("reveal", 1.2f),
                p0x = h.obj("etch").num("x0", 0.2237f), p0y = h.obj("etch").num("y0", 0.6521f),
                ctlX = h.obj("etch").num("cx", 0.4565f), ctlY = h.obj("etch").num("cy", 0.6179f),
                p2x = h.obj("etch").num("x1", 0.6894f), p2y = h.obj("etch").num("y1", 0.5721f),
                ux = h.obj("etch").num("ux", -0.0170f), uy = h.obj("etch").num("uy", -0.0340f),
                ref = h.obj("etch").text("ref", "142 hours").ifBlank { "142 hours" },
                stretch = h.obj("etch").num("stretch", 1.35f).coerceIn(1f, 2.5f),
                scale = h.obj("etch").num("scale", 0.8f).coerceIn(0.3f, 2f),
                asc = h.obj("etch").num("asc", 0.0733f).coerceIn(0.02f, 0.2f),
            )

            val a = root.obj("album")
            val album = SlotsCfg(
                PDash.from(a.obj("dashes"), DASH),
                PText.from(a.obj("tap"), PText(0.5f, 0.925f, 0.8f, 0.046f, 0f, false)),
                slots(
                    a?.optJSONArray("slots"),
                    listOf(
                        PSlot("RECORD {ofWhat}", 0.5f, 0.131f, 0.05f, 0.8f, "caps", titleC, 0.28f),
                        PSlot("{album}", 0.5f, 0.80f, 0.075f, 0.86f, "serif", titleC, 0f),
                        PSlot("{albumArtist} · {albumPlays}", 0.5f, 0.84f, 0.045f, 0.86f, "italic", tapC, 0f),
                    ),
                    titleC,
                ),
            )
            val c = root.obj("clock")
            val clock = SlotsCfg(
                PDash.from(c.obj("dashes"), DASH),
                PText.from(c.obj("tap"), PText(0.5f, 0.925f, 0.8f, 0.046f, 0f, false)),
                slots(
                    c?.optJSONArray("slots"),
                    listOf(
                        PSlot("WHEN YOU LISTEN", 0.5f, 0.131f, 0.05f, 0.8f, "caps", titleC, 0.28f),
                        PSlot("{listener}", 0.5f, 0.80f, 0.07f, 0.86f, "italic", titleC, 0f),
                        PSlot("{mood}", 0.5f, 0.84f, 0.04f, 0.86f, "italic", tapC, 0f),
                    ),
                    titleC,
                ),
            )

            val p = root.obj("print")
            val lab = p.obj("label")
            val rim = p.obj("rim")
            val sz = p.obj("sizes")
            val btn = p.obj("buttons")
            val share = p.obj("share")
            val plq = p.obj("plaques") // v0.9.9
            val print = PrintCfg(
                PDash.from(p.obj("dashes"), PDash(0.061f, 0.19f, 0.80f, 0.031f, 0.0035f)),
                lab.num("cx", 0.5f), lab.num("cy", 0.513f), lab.num("radius", 0.415f),
                lab.num("gapTop", 0.09f), lab.num("gapBottom", 0.14f),
                lab.num("innerTop", 0.80f), lab.num("innerBottom", 0.93f),
                lab.num("inkAlpha", 0.88f).coerceIn(0f, 1f),
                lab.num("record", 0.70f),
                rim.num("radius", 0.87f), rim.num("from", 200f), rim.num("to", 340f),
                rim.num("size", 0.062f), rim.num("tracking", 0.25f),
                sz.num("title", 0.082f), sz.num("pressed", 0.098f), sz.num("side", 0.066f), sz.num("song", 0.07f),
                sz.num("hours", 0.088f), sz.num("stat", 0.066f), sz.num("listener", 0.06f),
                sz.num("lineHeight", 1.3f), sz.num("tailLineHeight", 1.45f), sz.num("rule", 0.10f),
                btn.num("y", 0.9076f), btn.num("x1", 0.3088f), btn.num("x2", 0.6889f), btn.num("w", 0.3235f),
                btn.num("h", 0.1019f), btn.num("text", 0.058f), btn.num("stroke", 1.5f),
                share.num("cx", 0.5f), share.num("cy", 0.513f), share.num("size", 1.0f).coerceIn(0.2f, 1.5f),
                btnStrokeW = btn.num("strokeW", 0.0028f).coerceIn(0.0005f, 0.02f),
                plaqueY = plq.num("y", 0.9076f),
                plaqueX1 = plq.num("x1", 0.29f),
                plaqueX2 = plq.num("x2", 0.71f),
                plaqueW = plq.num("w", 0.36f).coerceIn(0.1f, 0.5f),
                plaqueBody = plq.num("bodyFrac", 0.9263f).coerceIn(0.5f, 1f),
                plaqueSave = plq.text("save", "recap/plaque_save.webp"),
                plaqueShare = plq.text("share", "recap/plaque_share.webp"),
            )
            return PlateConfig(
                plate.num("w", 1080f).coerceAtLeast(1f),
                plate.num("h", 2340f).coerceAtLeast(1f),
                titleC, tapC, goldC, offC, inkC, creamC,
                intro, hours, album, clock, print,
                song = runCatching { SongCfg.from(root.obj("song")) }.getOrElse { SongCfg.from(null) },
                voice = runCatching { VoiceCfg.from(root.obj("voice")) }.getOrElse { VoiceCfg.from(null) },
                moons = runCatching { MoonsCfg.from(root.obj("moons")) }.getOrElse { MoonsCfg.from(null) },
            )
        }
    }
}

internal class PlateFonts(
    val serif: Typeface,
    val italic: Typeface,
    val bold: Typeface,
    val inkSerif: Typeface = serif,
    val inkItalic: Typeface = italic,
)

// ---------------------------------------------------------------- Plates on disk

internal object RecapPlates {
    const val INTRO = "intro"
    const val HOURS = "hours"
    const val ALBUM = "album"
    const val CLOCK = "clock"
    const val PRINT = "print"
    // v2.3.0 R5: the three new pages (plates cut from the approved concepts).
    const val MOONS = "moons"
    const val SONG = "song"
    const val VOICE = "voice"
    private val KEYS = arrayOf(INTRO, HOURS, ALBUM, CLOCK, MOONS, SONG, VOICE, PRINT)
    /** Pages shown only when their plate decodes. */
    val OPTIONAL = setOf(ALBUM, CLOCK, MOONS, SONG, VOICE)
    private val EXTS = arrayOf("webp", "png", "jpg")

    /** Set when every plate failed to decode: Recap.kt then runs the old flow. */
    var broken by mutableStateOf(false)

    @Volatile private var fileMap: Map<String, String>? = null
    @Volatile private var cfg: PlateConfig? = null
    @Volatile private var fontsCache: PlateFonts? = null
    private val bitmaps = HashMap<String, Bitmap>()
    private val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun files(context: Context): Map<String, String> {
        val known = fileMap
        if (known != null) return known
        val names = runCatching { context.assets.list("recap") }.getOrNull() ?: emptyArray()
        val set = names.toHashSet()
        val m = HashMap<String, String>()
        for (k in KEYS) {
            for (e in EXTS) {
                val n = "plate_$k.$e"
                if (set.contains(n)) {
                    m[k] = "recap/$n"
                    break
                }
            }
        }
        fileMap = m
        return m
    }

    fun present(context: Context): Boolean = !broken && files(context).isNotEmpty()

    fun has(context: Context, key: String): Boolean = !broken && !failed.contains(key) && files(context).containsKey(key)

    fun config(context: Context): PlateConfig {
        val known = cfg
        if (known != null) return known
        val txt = runCatching { context.assets.open("recap/plates.json").bufferedReader().use { it.readText() } }.getOrNull()
        val root = if (txt == null) null else runCatching { JSONObject(txt) }.getOrNull()
        val c = runCatching { PlateConfig.parse(root) }.getOrNull() ?: PlateConfig.parse(null)
        cfg = c
        return c
    }

    fun fonts(context: Context): PlateFonts {
        val known = fontsCache
        if (known != null) return known
        val serif = SkinStore.font(context, "CormorantGaramond.ttf", 400) ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val italic = SkinStore.font(context, "CormorantGaramond-Italic.ttf", 400) ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        // v0.9.9: the label's printed ink uses semibold cuts; the 400 cut read as feeble on gold.
        val inkSerif = SkinStore.font(context, "CormorantGaramond.ttf", 600) ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val inkItalic = SkinStore.font(context, "CormorantGaramond-Italic.ttf", 600) ?: Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        val bold = SkinStore.font(context, "PlayfairDisplay.ttf", 700)
            ?: SkinStore.font(context, "CormorantGaramond.ttf", 600)
            ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val f = PlateFonts(serif, italic, bold, inkSerif, inkItalic)
        // v2.3.0: keep the set only once the real Cormorant is in; until the font arrives, the next Recap asks again.
        if (SkinStore.font(context, "CormorantGaramond.ttf", 400) != null) fontsCache = f
        return f
    }

    fun targetHeight(context: Context): Int {
        val dm = context.resources.displayMetrics
        return max(dm.widthPixels, dm.heightPixels).coerceAtLeast(800)
    }

    fun cached(key: String): Bitmap? = synchronized(bitmaps) { bitmaps[key] }

    /** Decodes one plate at about screen size (call off the main thread); cached until [release]. */
    fun bitmap(context: Context, key: String, targetH: Int): Bitmap? {
        cached(key)?.let { return it }
        val path = files(context)[key] ?: return null
        val b = runCatching {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            context.assets.open(path).use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            if (o.outHeight > 0 && targetH > 0) {
                while (o.outHeight / (sample * 2) >= targetH) sample *= 2
            }
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888
            context.assets.open(path).use { BitmapFactory.decodeStream(it, null, o2) }
        }.getOrNull()
        if (b == null) failed.add(key)
        if (b != null) {
            b.prepareToDraw()
            synchronized(bitmaps) { bitmaps[key] = b }
        }
        return b
    }

    /** v0.9.9: the scene's wide picture (recap/plate_<key>_wide.*) for wide screens, decoded near screen height; null if absent. */
    fun wideBitmap(context: Context, key: String, targetH: Int): Bitmap? {
        val ck = key + "_wide"
        cached(ck)?.let { return it }
        val names = runCatching { context.assets.list("recap") }.getOrNull() ?: return null
        val name = EXTS.map { "plate_${key}_wide.$it" }.firstOrNull { names.contains(it) } ?: return null
        val b = runCatching {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            context.assets.open("recap/$name").use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            if (o.outHeight > 0 && targetH > 0) {
                while (o.outHeight / (sample * 2) >= targetH) sample *= 2
            }
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888
            context.assets.open("recap/$name").use { BitmapFactory.decodeStream(it, null, o2) }
        }.getOrNull() ?: return null
        b.prepareToDraw()
        synchronized(bitmaps) { bitmaps[ck] = b }
        return b
    }

    fun release() {
        synchronized(bitmaps) { bitmaps.clear() }
    }

    /** v2.14.0: a failed decode gets another chance each time the Year opens (not on release: that would loop). */
    fun resetFailures() {
        broken = false
        failed.clear()
    }

    /**
     * v1.0.2: the picture to save or share. From the wide print plate, so the whole record sits on the velvet:
     * the square takes 1800 of the plate's 2340 rows around the spindle. Without the wide plate, the tall plate is
     * used. Off the main thread. 2.15.0: the 9:16 story branch is gone with ShareShape.STORY.
     */
    fun renderPrint(context: Context, d: RecapData, shape: ShareShape): Bitmap? {
        val c = config(context)
        val pc = c.print
        val wide = cached(PRINT + "_wide") ?: decodeWideFull(context, PRINT)
        val src = wide ?: bitmap(context, PRINT, targetHeight(context)) ?: return null
        val sw = src.width.toFloat()
        val sh = src.height.toFloat()
        // The tall plate sits centred in the wide one at the same height.
        val tallW = sh * c.plateW / c.plateH
        val off = (sw - tallW) / 2f
        val hx = off + pc.cx * tallW
        val hy = pc.cy * sh
        val side = if (wide != null) sh * (1800f / 2340f) else tallW
        val cw = min(side, sw)
        val ch = min(side, sh)
        val x0 = (hx - cw / 2f).coerceIn(0f, (sw - cw).coerceAtLeast(0f))
        val y0 = (hy - ch / 2f).coerceIn(0f, (sh - ch).coerceAtLeast(0f))
        val out = Bitmap.createBitmap(shape.w, shape.h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF060812.toInt())
        val k = shape.w / cw
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            src,
            Rect(x0.roundToInt(), y0.roundToInt(), (x0 + cw).roundToInt(), (y0 + ch).roundToInt()),
            RectF(0f, 0f, shape.w.toFloat(), shape.h.toFloat()),
            p,
        )
        val r = pc.radius * tallW * k
        PrintLabel(d, c, fonts(context), r).draw(canvas, (hx - x0) * k, (hy - y0) * k)
        return out
    }

    /** The wide plate at full size for a one-off picture; not cached (it is large). */
    private fun decodeWideFull(context: Context, key: String): Bitmap? {
        val names = runCatching { context.assets.list("recap") }.getOrNull() ?: return null
        val name = EXTS.map { "plate_${key}_wide.$it" }.firstOrNull { names.contains(it) } ?: return null
        return runCatching {
            val o = BitmapFactory.Options()
            o.inPreferredConfig = Bitmap.Config.ARGB_8888
            context.assets.open("recap/$name").use { BitmapFactory.decodeStream(it, null, o) }
        }.getOrNull()
    }
}

/** Draws the square crop of the print plate around the record, and the label, into [side] at ([left], [top]). */
private fun drawPrintSquare(
    canvas: Canvas,
    src: Bitmap?,
    c: PlateConfig,
    f: PlateFonts,
    d: RecapData,
    left: Float,
    top: Float,
    side: Float,
    label: PrintLabel? = null,
) {
    val pc = c.print
    val iw = src?.width?.toFloat() ?: c.plateW
    val ih = src?.height?.toFloat() ?: c.plateH
    val s = pc.shareSize * iw
    if (src != null) {
        val sx = pc.shareCx * iw - s / 2f
        val sy = pc.shareCy * ih - s / 2f
        val sr = Rect(sx.roundToInt(), sy.roundToInt(), (sx + s).roundToInt(), (sy + s).roundToInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawColor(0xFF060812.toInt())
        canvas.drawBitmap(src, sr, RectF(left, top, left + side, top + side), p)
    }
    val k = side / s
    val lx = left + side / 2f + (pc.cx - pc.shareCx) * iw * k
    val ly = top + side / 2f + (pc.cy - pc.shareCy) * ih * k
    val r = pc.radius * iw * k
    val l = label ?: PrintLabel(d, c, f, r)
    l.draw(canvas, lx, ly)
}

// ---------------------------------------------------------------- The label of the print

private const val L_TITLE = 0
private const val L_PRESSED = 1
private const val L_SIDE = 2
private const val L_SONG = 3
private const val L_HOURS = 4
private const val L_STAT = 5
private const val L_RULE = 6
private const val L_LISTENER = 7

private class LLine(val kind: Int, val a: String, val b: String?)

/** v1.0.7: a song title for the label: no trailing uploader tag (" - EnVy"), no soundtrack/remaster brackets. */
private val TAG_SUFFIX = Regex("""\s+[-–]\s+([^-–()\[\]]{1,24})$""")
private val KEEP_SUFFIX = Regex("(?i)remix|live|version|edit|mix|acoustic|remaster|instrumental|unplugged|reprise|lofi|lo-fi|reverb|slowed|cover|demo|mono|stereo")
private val NOISE_BRACKET = Regex("""(?i)\s*[(\[](original motion picture soundtrack|original soundtrack|motion picture soundtrack|ost|from [^)\]]*|remaster(ed)?[^)\]]*|official[^)\]]*|audio[^)\]]*|lyrics?[^)\]]*|hd|hq)[)\]]""")

internal fun labelTitle(raw: String): String {
    var t = cleanTitle(raw)
    t = t.replace(NOISE_BRACKET, "").trim()
    val m = TAG_SUFFIX.find(t)
    if (m != null && !KEEP_SUFFIX.containsMatchIn(m.groupValues[1]) && m.range.first > 0) t = t.substring(0, m.range.first).trim()
    return t.ifEmpty { cleanTitle(raw) }
}

/** v1.0.7: up to two artists as tagged; three or more become the first one "& more". */
internal fun labelArtist(raw: String): String {
    val parts = raw.split(Regex("""\s*(,|&|;|/|\bfeat\.?|\bft\.?)\s*""", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size <= 2) return raw.trim()
    return parts[0] + " & more"
}

private val COUNT_WORDS = arrayOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")

/**
 * The label text measured into the label circle of radius [r]: rim text on the top arc, a top block ending above the
 * spindle hole and a bottom block starting below it (songs split for balance), all sizes shrinking together until
 * every line fits its chord; what still does not fit ends in an ellipsis. Built once per size; draw() allocates
 * nothing.
 */
private class PrintLabel(d: RecapData, c: PlateConfig, f: PlateFonts, val r: Float) {
    private val texts = ArrayList<String>()
    private val xs = ArrayList<Float>()
    private val ys = ArrayList<Float>()
    private val ps = ArrayList<Paint>()
    private var ruleY = Float.NaN
    private var ruleW = 0f
    private val rulePaint: Paint
    private val rimPaint: TextPaint
    private val rimPath = Path()
    private var rimText = ""
    private var rimOffset = 0f

    private fun ink(c: PlateConfig, tf: Typeface, size: Float, spacing: Float, smcp: Boolean): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = tf
            textSize = max(1f, size)
            color = c.ink.toArgb()
            alpha = (c.print.inkAlpha * 255f).roundToInt().coerceIn(0, 255)
            letterSpacing = spacing
            if (smcp) fontFeatureSettings = "'smcp'"
            // v0.9.9: solid printed ink as in the concept: a hairline stroke gives the press-ink weight (Cormorant
            // alone is too thin to read on gold), normal blending keeps the edges crisp.
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = max(0.6f, size * 0.016f)
            strokeJoin = Paint.Join.ROUND
        }

    init {
        val pc = c.print
        rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink.toArgb()
            alpha = (pc.inkAlpha * 0.8f * 255f).roundToInt().coerceIn(0, 255)
            strokeWidth = max(1.5f, r * 0.008f)
        }
        // Rim text along the top arc.
        rimText = "ONDELUNE · MUSIC BY MOONLIGHT · NO. 1 OF 1"
        rimPaint = ink(c, f.inkSerif, pc.rimSize * r, pc.rimTracking, false)
        val rr = pc.rimRadius * r
        val sweep = (pc.rimTo - pc.rimFrom).coerceIn(10f, 340f)
        val arc = (rr * Math.toRadians(sweep.toDouble())).toFloat()
        var rw = rimPaint.measureText(rimText)
        if (rw > arc * 0.98f && rw > 0f) {
            rimPaint.textSize = rimPaint.textSize * arc * 0.98f / rw
            rw = rimPaint.measureText(rimText)
        }
        rimOffset = max(0f, (arc - rw) / 2f)
        rimPath.addArc(RectF(-rr, -rr, rr, rr), pc.rimFrom, sweep)

        if (r > 4f) layout(d, c, f)
    }

    private fun lines(d: RecapData): Pair<List<LLine>, List<LLine>> {
        val head = ArrayList<LLine>()
        val tail = ArrayList<LLine>()
        head += LLine(L_TITLE, pressTitle(d), null)
        head += LLine(L_PRESSED, "Pressed for " + d.name.ifBlank { "you" }, null)
        val n = d.songs.size
        if (n > 0) {
            val word = if (n < COUNT_WORDS.size) COUNT_WORDS[n] else n.toString()
            head += LLine(L_SIDE, "Side A — Your $word", null)
            for (i in 0 until n) {
                val s = d.songs[i]
                val t = labelTitle(s.title)
                val ar = labelArtist(s.artist)
                head += LLine(L_SONG, if (ar.isNotBlank()) "${i + 1}  $t — $ar" else "${i + 1}  $t", null)
            }
        }
        tail += LLine(L_HOURS, pressHours(d.totalMs), null)
        val al = d.topAlbum
        if (al != null) tail += LLine(L_STAT, "Record ${d.period.ofWhat}: ", "${labelTitle(al.title)} (${plural(al.plays, "play")})")
        val ar = d.artist
        if (ar != null) tail += LLine(L_STAT, "Artist: ", "${labelArtist(ar.name)} (${plural(ar.plays, "play")})")
        tail += LLine(L_RULE, "", null)
        tail += LLine(L_LISTENER, listenerSummary(d), null)
        return head to tail
    }

    private fun layout(d: RecapData, c: PlateConfig, f: PlateFonts) {
        val pc = c.print
        val all = lines(d)
        val head = all.first.filter { it.kind != L_SONG }
        val songs = all.first.filter { it.kind == L_SONG }
        val tail = all.second
        var scale = 1f
        for (attempt in 0 until 14) {
            val strict = attempt < 9
            val paints = arrayOf(
                ink(c, f.bold, pc.sTitle * r * scale, 0.01f, false),
                ink(c, f.inkItalic, pc.sPressed * r * scale, 0f, false),
                ink(c, f.bold, pc.sSide * r * scale, 0.06f, true),
                ink(c, f.inkSerif, pc.sSong * r * scale, 0f, false),
                ink(c, f.inkItalic, pc.sHours * r * scale, 0f, false),
                ink(c, f.inkSerif, pc.sStat * r * scale, 0f, false),
                ink(c, f.inkSerif, pc.sStat * r * scale, 0f, false),
                ink(c, f.inkItalic, pc.sListener * r * scale, 0f, false),
            )
            val statItalic = ink(c, f.inkItalic, pc.sStat * r * scale, 0f, false)
            fun h(l: LLine, top: Boolean): Float {
                if (l.kind == L_RULE) return pc.rule * r * scale
                val lh = if (top || l.kind == L_SONG) pc.lineHeight else pc.tailLineHeight
                return paints[l.kind].textSize * lh
            }
            val hHead = head.map { h(it, true) }
            val hSong = songs.map { h(it, true) }
            val hTail = tail.map { h(it, false) }
            fun sum(a: List<Float>, from: Int, to: Int): Float {
                var s = 0f
                for (i in from until to) s += a[i]
                return s
            }
            // v1.0.7: as in the concept, the songs split around the hole: 3 above and 2 below for five
            // (half rounded up above); the old "balance the heights" split put four above and one below.
            val split = (songs.size + 1) / 2
            val topLines = head + songs.subList(0, split)
            val topH = hHead + hSong.subList(0, split)
            val botLines = songs.subList(split, songs.size) + tail
            val botH = hSong.subList(split, hSong.size) + hTail

            texts.clear(); xs.clear(); ys.clear(); ps.clear(); ruleY = Float.NaN
            var ok = true
            // Top block, stacked upward from the hole; then the bottom block downward.
            var y = -pc.gapTop * r
            for (i in topLines.indices.reversed()) {
                val lh = topH[i]
                if (!put(topLines[i], y - lh, lh, pc.innerTop * r, paints, statItalic, strict)) {
                    ok = false
                    break
                }
                y -= lh
            }
            if (ok) {
                y = pc.gapBottom * r
                for (i in botLines.indices) {
                    val lh = botH[i]
                    if (!put(botLines[i], y, lh, pc.innerBottom * r, paints, statItalic, strict)) {
                        ok = false
                        break
                    }
                    y += lh
                }
            }
            if (ok) return
            scale *= 0.93f
        }
    }

    /** Places one line in the slot [top]..[top]+[lh] (relative to the label centre); false if it does not fit. */
    private fun put(l: LLine, top: Float, lh: Float, inner: Float, paints: Array<TextPaint>, italic: TextPaint, strict: Boolean): Boolean {
        val far = max(abs(top + lh * 0.12f), abs(top + lh * 0.9f))
        if (far >= inner) return !strict && l.kind == L_RULE
        val chord = 2f * sqrt(inner * inner - far * far)
        val avail = chord * 0.88f // v1.0.7: a clear margin from the label's edge
        if (l.kind == L_RULE) {
            ruleY = top + lh / 2f
            ruleW = min(avail, r * 0.34f)
            return true
        }
        val p = paints[l.kind]
        val baseline = top + lh / 2f + p.textSize * 0.30f
        // v1.0.7: long songs and stats end in an ellipsis instead of shrinking every line of the label.
        val canCut = l.kind == L_SONG || l.kind == L_STAT || l.kind == L_LISTENER
        if (l.b == null) {
            val w = p.measureText(l.a)
            if (w > avail && strict && !canCut) return false
            val t = if (w > avail) TextUtils.ellipsize(l.a, p, avail, TextUtils.TruncateAt.END).toString() else l.a
            val tw = p.measureText(t)
            texts += t; xs += -tw / 2f; ys += baseline; ps += p
            return true
        }
        val wa = p.measureText(l.a)
        val wb = italic.measureText(l.b)
        if (wa + wb > avail && strict && !canCut) return false
        val b = if (wa + wb > avail) TextUtils.ellipsize(l.b, italic, max(0f, avail - wa), TextUtils.TruncateAt.END).toString() else l.b
        val wb2 = italic.measureText(b)
        val x0 = -(wa + wb2) / 2f
        texts += l.a; xs += x0; ys += baseline; ps += p
        texts += b; xs += x0 + wa; ys += baseline; ps += italic
        return true
    }

    /** [reveal] 0..1 (v1.0.0): the rim first, then the lines top to bottom, each fading in over its slot. */
    fun draw(canvas: Canvas, cx: Float, cy: Float, reveal: Float = 1f) {
        canvas.save()
        canvas.translate(cx, cy)
        if (reveal >= 1f) {
            canvas.drawTextOnPath(rimText, rimPath, rimOffset, 0f, rimPaint)
            for (i in texts.indices) canvas.drawText(texts[i], xs[i], ys[i], ps[i])
            if (!ruleY.isNaN()) canvas.drawLine(-ruleW / 2f, ruleY, ruleW / 2f, ruleY, rulePaint)
        } else {
            val n = texts.size + 2
            val pos = reveal * n
            fun a(i: Int): Float = (pos - i).coerceIn(0f, 1f)
            val rimA = rimPaint.alpha
            rimPaint.alpha = (rimA * a(0)).roundToInt()
            if (rimPaint.alpha > 0) canvas.drawTextOnPath(rimText, rimPath, rimOffset, 0f, rimPaint)
            rimPaint.alpha = rimA
            for (i in texts.indices) {
                val f = a(i + 1)
                if (f <= 0f) continue
                val p = ps[i]
                val base = p.alpha
                p.alpha = (base * f).roundToInt()
                canvas.drawText(texts[i], xs[i], ys[i] + (1f - f) * r * 0.02f, p)
                p.alpha = base
            }
            val fr = a(n - 1)
            if (!ruleY.isNaN() && fr > 0f) {
                val base = rulePaint.alpha
                rulePaint.alpha = (base * fr).roundToInt()
                canvas.drawLine(-ruleW / 2f * fr, ruleY, ruleW / 2f * fr, ruleY, rulePaint)
                rulePaint.alpha = base
            }
        }
        canvas.restore()
    }
}

// ---------------------------------------------------------------- Geometry and shared drawing

/** Where the plate sits on screen (px). Text positions follow it. */
internal class PlateRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    fun x(n: Float): Float = left + n * width
    fun y(n: Float): Float = top + n * height
    fun s(n: Float): Float = n * width
}

/** Fitted to the full height and centred; on tall narrow screens the sides crop a little (at most 8%). */
private fun fitPlate(sw: Float, sh: Float, pw: Float, ph: Float): PlateRect {
    if (sw <= 0f || sh <= 0f || pw <= 0f || ph <= 0f) return PlateRect(0f, 0f, max(1f, sw), max(1f, sh))
    val byH = sh / ph
    val byW = sw / pw
    val scale = if (sw / sh > pw / ph) byH else min(byH, byW * 1.08f)
    val w = pw * scale
    val h = ph * scale
    return PlateRect((sw - w) / 2f, (sh - h) / 2f, w, h)
}

private fun ease(x: Float): Float = FastOutSlowInEasing.transform(x.coerceIn(0f, 1f))

private fun DrawScope.drawDashes(r: PlateRect, d: PDash, n: Int, cur: Int, on: Color, off: Color) {
    if (n <= 0) return
    val x0 = r.x(d.x0)
    val x1 = r.x(d.x1)
    val gap = r.s(d.gap)
    val w = ((x1 - x0) - gap * (n - 1)) / n
    if (w <= 0f) return
    val y = r.y(d.y)
    val stroke = max(1f, r.s(d.stroke))
    for (i in 0 until n) {
        val a = x0 + i * (w + gap)
        if (i <= cur) {
            drawLine(on, Offset(a, y), Offset(a + w, y), strokeWidth = stroke)
        } else {
            drawLine(off.copy(alpha = 0.55f), Offset(a, y), Offset(a + w, y), strokeWidth = max(1f, stroke * 0.6f))
        }
    }
}

private fun textPaint(tf: Typeface, size: Float, color: Color, tracking: Float): TextPaint =
    TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = tf
        textSize = max(1f, size)
        this.color = color.toArgb()
        letterSpacing = tracking
    }

/** A centred one-line text, sized once: shrinks to [maxW] (or, with [fit], scales to exactly it). */
private class Label(val text: String, val paint: TextPaint, cx: Float, cy: Float, maxW: Float, fit: Boolean) {
    val x: Float
    val baseline: Float
    val top: Float
    val bottom: Float

    init {
        var w = paint.measureText(text)
        if (w > 0f && maxW > 0f && (w > maxW || fit)) {
            val k = if (fit) (maxW / w).coerceIn(0.3f, 1.8f) else maxW / w
            paint.textSize = paint.textSize * k
            w = paint.measureText(text)
        }
        // Letter spacing adds a trailing gap; centre on the inked part.
        val trail = paint.letterSpacing * paint.textSize
        x = cx - (w - trail) / 2f
        val b = Rect()
        paint.getTextBounds(if (text.isEmpty()) "A" else text, 0, if (text.isEmpty()) 1 else text.length, b)
        baseline = cy - b.exactCenterY()
        top = baseline + b.top
        bottom = baseline + b.bottom
    }

    fun draw(canvas: Canvas, alpha: Float = 1f) {
        if (alpha <= 0.003f) return
        val old = paint.alpha
        paint.alpha = (old * alpha.coerceIn(0f, 1f)).roundToInt()
        canvas.drawText(text, x, baseline, paint)
        paint.alpha = old
    }
}

/**
 * v0.9.9: the scene's wide picture on wide screens (the unfolded Fold): the tall plate sits pixel-exact in its centre
 * and the room continues to both edges, so every text position still maps through the tall plate's [PlateRect].
 */
internal val LocalWidePlate = androidx.compose.runtime.staticCompositionLocalOf<ImageBitmap?> { null }

/** The plate itself, plus (wide screens) its wide picture or else the blurred, darkened cover fill on the sides. */
@Composable
private fun PlateImage(img: ImageBitmap?, rect: PlateRect, sw: Float, sh: Float, zoom: () -> Float, pivot: Offset) {
    if (img == null) return
    val covers = rect.left <= 0.5f && rect.top <= 0.5f && rect.left + rect.width >= sw - 0.5f && rect.top + rect.height >= sh - 0.5f
    val wide = if (covers) null else LocalWidePlate.current
    if (wide != null) {
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val z = zoom()
                    scaleX = z
                    scaleY = z
                    transformOrigin = TransformOrigin(
                        if (sw > 0f) (pivot.x / sw).coerceIn(0f, 1f) else 0.5f,
                        if (sh > 0f) (pivot.y / sh).coerceIn(0f, 1f) else 0.5f,
                    )
                }
                .drawBehind {
                    // Same height as the tall plate, centred on it: the tall plate is the wide picture's centre.
                    val h = rect.height
                    val w = h * wide.width / wide.height.coerceAtLeast(1)
                    val left = rect.left + rect.width / 2f - w / 2f
                    drawImage(
                        wide,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(wide.width, wide.height),
                        dstOffset = IntOffset(left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                        filterQuality = FilterQuality.Medium,
                    )
                },
        )
        return
    }
    if (!covers) {
        val blur = with(LocalDensity.current) { 40.dp.toPx() }
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                    clip = true
                }
                .drawBehind {
                    val k = max(size.width / img.width, size.height / img.height)
                    val w = img.width * k
                    val h = img.height * k
                    drawImage(
                        img,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(img.width, img.height),
                        dstOffset = IntOffset(((size.width - w) / 2f).roundToInt(), ((size.height - h) / 2f).roundToInt()),
                        dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                },
        )
        Spacer(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
    }
    Spacer(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val z = zoom()
                scaleX = z
                scaleY = z
                transformOrigin = TransformOrigin(
                    if (sw > 0f) (pivot.x / sw).coerceIn(0f, 1f) else 0.5f,
                    if (sh > 0f) (pivot.y / sh).coerceIn(0f, 1f) else 0.5f,
                )
            }
            .drawBehind {
                drawImage(
                    img,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(img.width, img.height),
                    dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                    dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            },
    )
}

// ---------------------------------------------------------------- The flow

/**
 * The plate-based Year: intro, run-out, (record of the year), (when you listen), print. A core scene whose plate is
 * missing stays a plain dark page; optional ones are skipped. Called from RecapContent when the plates are present.
 */
@Composable
internal fun PlateRecapFlow(
    state: AppState,
    d: RecapData?,
    period: RecapPeriod,
    demo: Boolean,
    reduce: Boolean,
    clock: () -> Float,
    onPeriod: (RecapPeriod) -> Unit,
    onDemo: () -> Unit,
    choices: List<RecapPeriod>,
    onClose: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cfg = remember { RecapPlates.config(context) }
    val fonts = remember { RecapPlates.fonts(context) }
    val flow = remember {
        val l = ArrayList<String>()
        l += RecapPlates.INTRO
        l += RecapPlates.HOURS
        if (RecapPlates.has(context, RecapPlates.ALBUM)) l += RecapPlates.ALBUM
        if (RecapPlates.has(context, RecapPlates.CLOCK)) l += RecapPlates.CLOCK
        if (RecapPlates.has(context, RecapPlates.MOONS)) l += RecapPlates.MOONS
        if (RecapPlates.has(context, RecapPlates.SONG)) l += RecapPlates.SONG
        if (RecapPlates.has(context, RecapPlates.VOICE)) l += RecapPlates.VOICE
        l += RecapPlates.PRINT
        l.toList()
    }
    val images by produceState<Map<String, ImageBitmap>?>(null) {
        value = withContext(Dispatchers.IO) {
            val h = RecapPlates.targetHeight(context)
            val m = HashMap<String, ImageBitmap>()
            for (k in flow) {
                val b = RecapPlates.bitmap(context, k, h)
                if (b != null) m[k] = b.asImageBitmap()
            }
            m
        }
        if (value.isNullOrEmpty()) RecapPlates.broken = true
    }
    // v0.9.9: the wide pictures, decoded only for a wide window (the unfolded screen).
    val cfgScreen = androidx.compose.ui.platform.LocalConfiguration.current
    val wideScreen = cfgScreen.screenWidthDp > cfgScreen.screenHeightDp * 0.75f
    val wides by produceState<Map<String, ImageBitmap>>(emptyMap(), wideScreen) {
        value = if (!wideScreen) emptyMap() else withContext(Dispatchers.IO) {
            val h = RecapPlates.targetHeight(context)
            val m = HashMap<String, ImageBitmap>()
            for (k in flow) {
                val b = RecapPlates.wideBitmap(context, k, h)
                if (b != null) m[k] = b.asImageBitmap()
            }
            m
        }
    }
    DisposableEffect(Unit) { onDispose { RecapPlates.release() } }

    // Optional scenes only when their plate really decoded.
    val scenes = remember(images) {
        val im = images
        if (im == null) flow else flow.filter { it !in RecapPlates.OPTIONAL || im.containsKey(it) }
    }
    var idx by remember { mutableIntStateOf(0) }
    val n = scenes.size
    val cur = idx.coerceIn(0, n - 1)
    val key = scenes[cur]

    // Title period cycling: soft cross-fade and a 2 s whisper.
    val heads = remember(period) { periodHead(period) }
    var prevHead by remember { mutableStateOf(heads) }
    val titleFade = remember { Animatable(1f) }
    val whisper = remember { Animatable(0f) }
    var cycles by remember { mutableIntStateOf(0) }
    LaunchedEffect(cycles) {
        if (cycles == 0) return@LaunchedEffect
        launch {
            titleFade.snapTo(0f)
            titleFade.animateTo(1f, tween(if (reduce) 0 else 520))
        }
        whisper.snapTo(0f)
        whisper.animateTo(1f, tween(if (reduce) 0 else 300))
        delay(1400L)
        whisper.animateTo(0f, tween(if (reduce) 0 else 300))
    }

    // The scenes' songs: real history only, never the demo.
    LaunchedEffect(key, d) {
        if (d == null || d.demo || d.empty) return@LaunchedEffect
        // v0.9.9: the year's #1 song fades in from the first scene and plays under the whole Recap (cue() ignores
        // the same song, so later scenes keep it going).
        val id = d.songs.firstOrNull()?.trackId
        val t = state.library.trackOrNull(id)
        if (t != null) {
            delay(if (key == RecapPlates.INTRO) 900L else 350L)
            RecapPlayer.cue(state, t)
        }
    }

    fun go(dir: Int) {
        val c = idx.coerceIn(0, n - 1)
        val next = (c + dir).coerceIn(0, n - 1)
        if (dir > 0 && d == null) return
        if (next != c) {
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            idx = next
        }
    }

    fun cyclePeriod() {
        if (choices.isEmpty() && !demo) return
        // v2.3.0 R4: only the periods with plays (all five until they load, or if the current one is not among them).
        val all = if (choices.isNotEmpty() && period in choices) choices else RecapPeriod.entries
        prevHead = periodHead(period)
        onPeriod(all[(all.indexOf(period) + 1) % all.size])
        cycles += 1
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF05070F))
            .semantics { contentDescription = "The Ondelune Year" },
    ) {
        val sw = constraints.maxWidth.toFloat()
        val sh = constraints.maxHeight.toFloat()
        val rect = remember(sw, sh) { fitPlate(sw, sh, cfg.plateW, cfg.plateH) }
        val imgs = images
        val introPlate = imgs?.get(RecapPlates.INTRO) != null

        val onTap = rememberUpdatedState<(Offset) -> Unit>({ p ->
            val t = cfg.intro.title
            val inTitle = abs(p.y - rect.y(t.y)) < rect.s(t.size) * 1.2f && abs(p.x - rect.x(t.x)) < rect.s(t.width) / 2f
            if (key == RecapPlates.INTRO && introPlate && inTitle) {
                cyclePeriod()
            } else if (cur > 0 && p.x < sw * 0.3f) {
                go(-1)
            } else if (key == RecapPlates.PRINT) {
                // 2.15.0: the print is the last scene; a tap on its empty space closes the Year. The Save/Share
                // plaques (and pills) consume their own taps, so they never get here.
                onClose()
            } else {
                go(1)
            }
        })
        val onHold = rememberUpdatedState<(Offset) -> Unit>({ p ->
            val t = cfg.intro.title
            val inTitle = abs(p.y - rect.y(t.y)) < rect.s(t.size) * 1.2f
            if (key == RecapPlates.INTRO && inTitle) onDemo()
        })

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { p -> onTap.value(p) }, onLongPress = { p -> onHold.value(p) })
                },
        ) {
            Crossfade(targetState = key, animationSpec = tween(if (reduce) 0 else 600), label = "plates") { k ->
                // The scene's start, taken at its first frame (read in the draw phase, never in composition).
                val start = remember { floatArrayOf(-1f) }
                val elapsed: () -> Float = {
                    if (reduce) {
                        100f
                    } else {
                        val now = clock()
                        if (start[0] < 0f) start[0] = now
                        now - start[0]
                    }
                }
                val img = imgs?.get(k)
                val pos = scenes.indexOf(k).coerceAtLeast(0)
                androidx.compose.runtime.CompositionLocalProvider(LocalWidePlate provides wides[k]) {
                Box(Modifier.fillMaxSize()) {
                    if (imgs == null) {
                        // Plates still decoding: the room stays dark for a moment.
                        Spacer(Modifier.fillMaxSize())
                    } else if (img == null) {
                        // v2.3.0 R6: this plate did not decode: the "art loading" state, a plain dark page (no v0.9.5 scene).
                        Spacer(Modifier.fillMaxSize().background(Color(0xFF05070F)))
                    } else {
                        when (k) {
                            RecapPlates.INTRO -> IntroPlate(
                                img, rect, sw, sh, cfg, fonts, heads, prevHead, { titleFade.value },
                                period.label, { whisper.value }, demo, elapsed, clock, pos, n,
                            )
                            RecapPlates.HOURS -> HoursPlate(img, rect, sw, sh, cfg, fonts, d, elapsed, pos, n)
                            RecapPlates.PRINT -> PrintPlate(state, img, rect, sw, sh, cfg, fonts, d, pos, n, elapsed, active = k == key)
                            RecapPlates.MOONS -> MoonsPlate(img, rect, sw, sh, cfg, fonts, d, elapsed, pos, n)
                            RecapPlates.SONG -> SongPlate(img, rect, sw, sh, cfg, fonts, d, elapsed, pos, n)
                            RecapPlates.VOICE -> VoicePlate(img, rect, sw, sh, cfg, fonts, d, elapsed, pos, n)
                            else -> SlotsPlate(img, rect, sw, sh, cfg, fonts, k, d, pos, n)
                        }
                    }
                }
                } // CompositionLocalProvider
            }
        }
    }
}

private fun periodHead(p: RecapPeriod): String = when {
    p.isMonth -> "THE ONDELUNE MONTH"
    p.kind == RecapKind.ALL -> "THE ONDELUNE YEARS"
    else -> "THE ONDELUNE YEAR"
}

// ---------------------------------------------------------------- 1. Intro

@Composable
private fun IntroPlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    head: String,
    prevHead: String,
    titleFade: () -> Float,
    whisperText: String,
    whisper: () -> Float,
    demo: Boolean,
    elapsed: () -> Float,
    clock: () -> Float,
    pos: Int,
    n: Int,
) {
    val ic = cfg.intro
    val pc = ic.press
    val context = LocalContext.current
    val zoomF: () -> Float = { 1f + ic.pushIn * ease(elapsed() / 9f) }
    val pivotP = Offset(rect.x(0.5f), rect.y(0.58f))
    // v1.0.0: the press comes down: the room shakes a touch on the landing.
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val q = if (pc == null) -1f else elapsed() - pc.impact
                if (q in 0f..0.45f) {
                    val amp = rect.width * 0.006f * exp(-q * 9f)
                    translationX = amp * sin(q * 95f)
                    translationY = amp * 0.7f * sin(q * 120f + 1f)
                } else {
                    translationX = 0f
                    translationY = 0f
                }
            },
    ) {
        PlateImage(img, rect, sw, sh, zoom = zoomF, pivot = pivotP)
        if (pc != null) PressLayer(pc, rect, sw, sh, zoomF, pivotP, elapsed)
    }
    if (pc != null) {
        // The landing's thunk, hiss and thud, once, only when the scene really plays (not with reduced motion).
        LaunchedEffect(Unit) {
            runCatching { com.ondelune.player.audio.SoundFx.loadRecap(context) }
            while (elapsed() < pc.impact) withFrameNanos { }
            if (elapsed() < pc.impact + 0.3f) {
                Haptics.pressThud(context)
                com.ondelune.player.audio.SoundFx.playPress()
            }
        }
    }
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val lamp = Offset(rect.x(ic.lampX), rect.y(ic.lampY))
            val lampR = max(1f, rect.s(ic.lampR))
            val glow = Brush.radialGradient(
                listOf(Color(0xFFFFE2A6), Color(0x66F0C070), Color(0x00F0C070)),
                lamp,
                lampR,
            )
            // Dust in the lamp beam: pre-allocated, draw-only.
            val count = ic.dust
            val rnd = java.util.Random(2026L)
            val seed = FloatArray(count) { rnd.nextFloat() }
            val lane = FloatArray(count) { rnd.nextFloat() * 2f - 1f }
            val speed = FloatArray(count) { 0.025f + rnd.nextFloat() * 0.05f }
            val rad = FloatArray(count) { (0.7f + rnd.nextFloat() * 1.8f) * rect.width / 1080f }
            val ph = FloatArray(count) { rnd.nextFloat() * 6.283f }
            val bTop = rect.y(ic.beamTop)
            val bBot = rect.y(ic.beamBottom)
            val hTop = rect.s(ic.halfTop)
            val hBot = rect.s(ic.halfBottom)
            val bx = rect.x(ic.lampX)
            val dust = Color(0xFFF3D9A0)

            val ttl = textPaint(fonts.serif, rect.s(ic.title.size), cfg.title, ic.title.tracking)
            val title = Label(head, ttl, rect.x(ic.title.x), rect.y(ic.title.y), rect.s(ic.title.width), ic.title.fit)
            val prev = if (prevHead == head) null else Label(
                prevHead,
                textPaint(fonts.serif, rect.s(ic.title.size), cfg.title, ic.title.tracking),
                rect.x(ic.title.x), rect.y(ic.title.y), rect.s(ic.title.width), ic.title.fit,
            )
            val wsp = Label(
                whisperText,
                textPaint(fonts.italic, rect.s(ic.whisper.size), cfg.tap, 0.02f),
                rect.x(ic.whisper.x), rect.y(ic.whisper.y), rect.s(ic.whisper.width), false,
            )
            val tap = Label(
                "Tap to continue",
                textPaint(fonts.italic, rect.s(ic.tap.size), cfg.tap, 0.01f),
                rect.x(ic.tap.x), rect.y(ic.tap.y), rect.s(ic.tap.width), false,
            )
            val sample = if (!demo) null else Label(
                "SAMPLE DATA",
                textPaint(fonts.serif, rect.s(0.022f), cfg.tap.copy(alpha = 0.7f), 0.3f),
                rect.x(0.5f), rect.y(ic.dashes.y + 0.022f), rect.s(0.6f), false,
            )
            onDrawBehind {
                val t = clock()
                val breathe = 0.6f + 0.4f * sin(t * 2f * PI.toFloat() / 4.5f)
                drawCircle(glow, lampR, lamp, alpha = (ic.glow * breathe * lampFlicker(pc, elapsed())).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                val span = bBot - bTop
                for (i in 0 until count) {
                    var p = (seed[i] + t * speed[i]) % 1f
                    if (p < 0f) p += 1f
                    val y = bTop + p * span
                    val half = hTop + (hBot - hTop) * p
                    val x = bx + lane[i] * half * 0.9f + sin(t * 0.6f + ph[i]) * rect.width * 0.008f
                    val a = sin(PI.toFloat() * p) * (0.35f + 0.35f * sin(t * 1.7f + ph[i]))
                    if (a > 0.01f) drawCircle(dust.copy(alpha = a.coerceIn(0f, 1f)), rad[i], Offset(x, y))
                }
                drawDashes(rect, ic.dashes, n, pos, cfg.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    val f = titleFade().coerceIn(0f, 1f)
                    if (prev != null && f < 1f) prev.draw(cv, 1f - f)
                    title.draw(cv, if (prev != null) f else 1f)
                    wsp.draw(cv, whisper())
                    tap.draw(cv)
                    sample?.draw(cv)
                }
            }
        },
    )
}

/** v1.0.0: the lamp stutters when the press lands and now and then on its own (1 = steady). */
private fun lampFlicker(pc: PressCfg?, e: Float): Float {
    var f = 1f
    if (pc != null) {
        val q = e - pc.impact
        if (q > 0f && q < 0.8f) f -= 0.6f * abs(sin(q * 41f)) * exp(-q * 3.5f)
    }
    val k = e % 7.3f
    if (e > 4f && k < 0.28f) f -= 0.35f * sin(k / 0.28f * PI.toFloat()) * (if (sin(e * 53f) > 0f) 1f else 0.45f)
    return f.coerceIn(0.2f, 1f)
}

private const val STEAM_PUFFS = 40

/**
 * v1.0.0: the press head (a cut-out of the plate) over a patch of the plate without it, so it can come down onto the
 * record; steam bursts from both sides on the landing and drifts up through the lamp light; as the head lifts the
 * new record glows warm. Pictures and puffs are built once; the draw allocates nothing.
 */
@Composable
private fun PressLayer(pc: PressCfg, rect: PlateRect, sw: Float, sh: Float, zoom: () -> Float, pivot: Offset, elapsed: () -> Float) {
    val context = LocalContext.current
    val pics by produceState<Pair<ImageBitmap, ImageBitmap>?>(null) {
        value = withContext(Dispatchers.IO) {
            val patch = runCatching { context.assets.open("recap/press_patch.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()
            val head = runCatching { context.assets.open("recap/press_head.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()
            if (patch == null || head == null) null else patch.asImageBitmap() to head.asImageBitmap()
        }
    }
    val pp = pics ?: return
    val puff = remember {
        val n = 64
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                n / 2f, n / 2f, n / 2f,
                intArrayOf(0xCCF1E2C6L.toInt(), 0x66E9D3AEL.toInt(), 0x00E9D3AE),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        c.drawCircle(n / 2f, n / 2f, n / 2f, paint)
        b.asImageBitmap()
    }
    // Puffs: side (-1 left, 1 right, 0 under the head on the lift), delay, speed out, speed up, life, size.
    val rnd = remember { java.util.Random(1001L) }
    val side = remember { FloatArray(STEAM_PUFFS) { i -> if (i >= 30) 0f else if (i % 2 == 0) -1f else 1f } }
    val delayS = remember { FloatArray(STEAM_PUFFS) { rnd.nextFloat() * 0.25f } }
    val vOut = remember { FloatArray(STEAM_PUFFS) { 0.05f + rnd.nextFloat() * 0.16f } }
    val vUp = remember { FloatArray(STEAM_PUFFS) { 0.015f + rnd.nextFloat() * 0.06f } }
    val life = remember { FloatArray(STEAM_PUFFS) { 1.6f + rnd.nextFloat() * 1.5f } }
    val size0 = remember { FloatArray(STEAM_PUFFS) { 0.03f + rnd.nextFloat() * 0.04f } }
    val lane = remember { FloatArray(STEAM_PUFFS) { 0.2f + rnd.nextFloat() * 0.6f } }
    Spacer(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val z = zoom()
                scaleX = z
                scaleY = z
                transformOrigin = TransformOrigin(
                    if (sw > 0f) (pivot.x / sw).coerceIn(0f, 1f) else 0.5f,
                    if (sh > 0f) (pivot.y / sh).coerceIn(0f, 1f) else 0.5f,
                )
            }
            .drawWithCache {
                val (patch, head) = pp
                val patchOff = IntOffset(rect.x(pc.patchX).roundToInt(), rect.y(pc.patchY).roundToInt())
                val patchSize = IntSize((rect.width * pc.patchW).roundToInt().coerceAtLeast(1), (rect.height * pc.patchH).roundToInt().coerceAtLeast(1))
                val headSize = IntSize((rect.width * pc.headW).roundToInt().coerceAtLeast(1), (rect.height * pc.headH).roundToInt().coerceAtLeast(1))
                val headX = rect.x(pc.headX).roundToInt()
                val headY = rect.y(pc.headY)
                val dropPx = rect.height * pc.drop
                val gc = Offset(rect.x(pc.glowCx), rect.y(pc.glowCy))
                val grx = max(1f, rect.s(pc.glowRx))
                val gry = max(1f, rect.height * pc.glowRy)
                val warm = Brush.radialGradient(listOf(Color(0xFFFFD48A), Color(0x99F2B45A), Color(0x00F2B45A)), gc, grx)
                val hot = Brush.radialGradient(listOf(Color(0xFFFFF0C8), Color(0x00FFE0A0)), gc, grx * 0.45f)
                val steamY0 = rect.y(pc.steamY)
                val xl = rect.x(pc.steamXl)
                val xr = rect.x(pc.steamXr)
                val w = rect.width
                onDrawBehind {
                    val e = elapsed()
                    val down = pc.down(e)
                    drawImage(patch, dstOffset = patchOff, dstSize = patchSize, filterQuality = FilterQuality.Medium)
                    // The fresh record glows as the head lifts away, then breathes softly.
                    val g = ((e - pc.liftAt - 0.25f) / 1.3f).coerceIn(0f, 1f)
                    if (g > 0.005f) {
                        val glowA = g * g * (3f - 2f * g) * (0.82f + 0.18f * sin(e * 1.6f))
                        scale(1f, gry / grx, gc) {
                            drawCircle(warm, grx, gc, alpha = (0.55f * glowA).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                            drawCircle(hot, grx * 0.45f, gc, alpha = (0.45f * glowA).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                        }
                    }
                    drawImage(
                        head,
                        dstOffset = IntOffset(headX, (headY + dropPx * down).roundToInt()),
                        dstSize = headSize,
                        filterQuality = FilterQuality.Medium,
                    )
                    // Steam: a burst from both sides on the landing, a softer cloud from under the head on the lift.
                    for (i in 0 until STEAM_PUFFS) {
                        val s0 = side[i]
                        val born = if (s0 == 0f) pc.liftAt + delayS[i] * 2f else pc.impact + delayS[i]
                        val q = e - born
                        if (q <= 0f || q >= life[i]) continue
                        val k = 1.6f
                        val spread = (1f - exp(-q * k)) / k
                        val x: Float
                        val y: Float
                        if (s0 == 0f) {
                            x = rect.x(pc.headX + pc.headW * lane[i]) + sin(q * 1.3f + i) * w * 0.02f
                            y = steamY0 + dropPx * 0.6f - w * (0.02f + vUp[i] * 1.6f) * q
                        } else {
                            x = (if (s0 < 0f) xl else xr) + s0 * vOut[i] * w * spread
                            y = steamY0 + dropPx - vUp[i] * w * spread - w * 0.035f * q * q
                        }
                        val r = w * (size0[i] + 0.085f * q)
                        val fadeIn = (q / 0.08f).coerceAtMost(1f)
                        val fadeOut = 1f - q / life[i]
                        val a = (0.5f * fadeIn * fadeOut * fadeOut).coerceIn(0f, 1f)
                        if (a < 0.01f) continue
                        drawImage(
                            puff,
                            dstOffset = IntOffset((x - r).roundToInt(), (y - r).roundToInt()),
                            dstSize = IntSize((r * 2f).roundToInt().coerceAtLeast(1), (r * 2f).roundToInt().coerceAtLeast(1)),
                            alpha = a,
                            blendMode = BlendMode.Screen,
                        )
                    }
                }
            },
    )
}

// ---------------------------------------------------------------- 2. Etched in the run-out

@Composable
private fun HoursPlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    d: RecapData?,
    elapsed: () -> Float,
    pos: Int,
    n: Int,
) {
    val hc = cfg.hours
    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    val words = if (d == null) "" else pressHours(d.totalMs)
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val title = Label(
                "ETCHED IN THE RUN-OUT",
                textPaint(fonts.serif, rect.s(hc.title.size), cfg.title, hc.title.tracking),
                rect.x(hc.title.x), rect.y(hc.title.y), rect.s(hc.title.width), hc.title.fit,
            )
            val tap = Label(
                "Tap to continue",
                textPaint(fonts.italic, rect.s(hc.tap.size), cfg.tap, 0.01f),
                rect.x(hc.tap.x), rect.y(hc.tap.y), rect.s(hc.tap.width), false,
            )
            // The etched words: an engraved strip drawn once, bent onto the record plane along the groove.
            val etch = EtchedWords.build(words, fonts.serif, rect, hc)
            val reveal = max(0.05f, hc.reveal)
            onDrawBehind {
                drawDashes(rect, hc.dashes, n, pos, cfg.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    title.draw(cv)
                    tap.draw(cv)
                    if (etch != null) {
                        val p = ((elapsed() - 0.45f) / reveal).coerceIn(0f, 1f)
                        etch.draw(cv, p)
                    }
                }
            }
        },
    )
}

/**
 * v2.3.0: "142 hours" cut into the run-out exactly as in the approved concept. The words run along the groove's
 * curve (drawTextOnPath on the quadratic baseline measured on the concept, plates.json hours.etch), so every letter
 * turns with the record instead of leaning like italics. The reference text spans the measured baseline end to end
 * (letter spacing is solved for it in the real typeface); the "h" ascender is the concept's height. The cut is crisp:
 * a dark wall up-left, a lit rim down-right and an even gold face, drawn once into a bitmap. The stylus write-on
 * uncovers it along the groove and it then stays, solid.
 */
private class EtchedWords(
    private val bmp: Bitmap,
    private val left: Float,
    private val top: Float,
    private val path: Path,
    private val startLen: Float,
    private val textLen: Float,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val measure = PathMeasure(path, false)
    private val pos = FloatArray(2)
    private val tan = FloatArray(2)
    private val clip = Path()

    fun draw(cv: Canvas, p: Float) {
        if (p <= 0f) return
        if (p >= 1f) {
            cv.drawBitmap(bmp, left, top, paint)
            return
        }
        val d = startLen + textLen * p
        if (!measure.getPosTan(d, pos, tan)) {
            cv.drawBitmap(bmp, left, top, paint)
            return
        }
        // Everything behind the cutting point: a half-plane bounded by the groove's normal there.
        val big = (bmp.width + bmp.height).toFloat() * 2f + 100f
        val nx = -tan[1]
        val ny = tan[0]
        clip.rewind()
        clip.moveTo(pos[0] + nx * big, pos[1] + ny * big)
        clip.lineTo(pos[0] - nx * big, pos[1] - ny * big)
        clip.lineTo(pos[0] - nx * big - tan[0] * big, pos[1] - ny * big - tan[1] * big)
        clip.lineTo(pos[0] + nx * big - tan[0] * big, pos[1] + ny * big - tan[1] * big)
        clip.close()
        cv.save()
        cv.clipPath(clip)
        cv.drawBitmap(bmp, left, top, paint)
        cv.restore()
    }

    companion object {
        fun build(words: String, tf: Typeface, rect: PlateRect, hc: HoursCfg): EtchedWords? {
            if (words.isBlank()) return null
            return try {
                make(words, tf, rect, hc)
            } catch (e: Throwable) {
                null
            }
        }

        private fun bez(t: Float, a: Float, c: Float, b: Float): Float = (1f - t) * (1f - t) * a + 2f * t * (1f - t) * c + t * t * b

        /** The control point of the same parabola between parameters [u] and [v] (blossom of the quadratic). */
        private fun ctl(u: Float, v: Float, a: Float, c: Float, b: Float): Float =
            (1f - u) * (1f - v) * a + ((1f - u) * v + u * (1f - v)) * c + u * v * b

        private fun quad(u: Float, v: Float, ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float): Path =
            Path().apply {
                moveTo(bez(u, ax, cx, bx), bez(u, ay, cy, by))
                quadTo(ctl(u, v, ax, cx, bx), ctl(u, v, ay, cy, by), bez(v, ax, cx, bx), bez(v, ay, cy, by))
            }

        private fun make(words: String, tf: Typeface, rect: PlateRect, hc: HoursCfg): EtchedWords? {
            val ax = rect.x(hc.p0x)
            val ay = rect.y(hc.p0y)
            val cx = rect.x(hc.ctlX)
            val cy = rect.y(hc.ctlY)
            val bx = rect.x(hc.p2x)
            val by = rect.y(hc.p2y)
            // The groove continues past the measured ends, so longer words still have somewhere to go.
            val ta = -0.8f
            val tb = 1.8f
            val path = quad(ta, tb, ax, ay, cx, cy, bx, by)
            val total = PathMeasure(path, false).length
            val l0 = PathMeasure(quad(ta, 0f, ax, ay, cx, cy, bx, by), false).length
            val lref = PathMeasure(quad(0f, 1f, ax, ay, cx, cy, bx, by), false).length
            if (lref < 8f || total < lref) return null

            // Letter size: the "h" ascender is the concept's height.
            val probe = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = tf
                textSize = 100f
                // v2.3.0 R5: even (lining) figures as in the concept; Cormorant's default figures dip below the line.
                fontFeatureSettings = "'lnum'"
            }
            val hb = Rect()
            probe.getTextBounds("h", 0, 1, hb)
            if (hb.height() <= 0) return null
            // v2.6.0: the user's pick (option A) sets letters and spread at [HoursCfg.scale] of the concept groove.
            var fs = 100f * rect.s(hc.asc) / hb.height() * hc.scale
            if (fs < 4f) return null
            // Letter spacing: the reference words span the measured baseline, whatever the typeface's widths.
            probe.textSize = fs
            probe.letterSpacing = 0f
            val refW = max(1f, probe.measureText(hc.ref))
            val ls = ((lref * hc.scale - refW) / (fs * max(1, hc.ref.length))).coerceIn(0f, 0.25f)
            probe.letterSpacing = ls
            var w = probe.measureText(words)
            val maxW = lref * hc.scale * hc.stretch
            if (w > maxW && w > 0f) {
                fs *= maxW / w
                probe.textSize = fs
                w = probe.measureText(words)
            }
            val hOff = (l0 + lref / 2f - w / 2f).coerceIn(0f, max(0f, total - w))

            // Bounds of the words on the groove, plus room for the glow and the cut.
            val m = PathMeasure(path, false)
            val pt = FloatArray(2)
            val tg = FloatArray(2)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (k in 0..24) {
                if (m.getPosTan(hOff + w * k / 24f, pt, tg)) {
                    minX = min(minX, pt[0]); maxX = max(maxX, pt[0])
                    minY = min(minY, pt[1]); maxY = max(maxY, pt[1])
                }
            }
            if (minX > maxX) return null
            val pad = fs * 1.6f
            val left = floor(minX - pad)
            val top = floor(minY - pad)
            val bw = (maxX + pad - left).roundToInt().coerceIn(8, 4096)
            val bh = (maxY + pad - top).roundToInt().coerceIn(8, 4096)

            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.translate(-left, -top)
            fun layer(color: Int, blur: Float): TextPaint =
                TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    typeface = tf
                    textSize = fs
                    letterSpacing = ls
                    fontFeatureSettings = "'lnum'"
                    this.color = color
                    if (blur > 0.5f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
                }
            // A faint warm glow in the lamp light.
            c.drawTextOnPath(words, path, hOff, 0f, layer(0x4CE8B865, fs * 0.09f))
            // The cut: a dark wall on the upper-left side of every stroke.
            c.drawTextOnPath(words, path, hOff - fs * 0.02f, -fs * 0.03f, layer(0xE6050302L.toInt(), fs * 0.012f))
            // The lit rim on the lower-right side.
            c.drawTextOnPath(words, path, hOff + fs * 0.012f, fs * 0.02f, layer(0x73FCE196L.toInt(), 0f))
            // The gold face: bright at the top of the letters, warm gold at the foot (no fade to brown).
            val mid = FloatArray(2)
            val mt = FloatArray(2)
            if (!m.getPosTan(hOff + w / 2f, mid, mt)) return null
            val upX = mt[1]
            val upY = -mt[0]
            val asc = hb.height() * fs / 100f
            val body = layer(0xFFFFFFFFL.toInt(), 0f).apply {
                shader = LinearGradient(
                    mid[0] + upX * asc, mid[1] + upY * asc, mid[0], mid[1],
                    // v2.3.0: matched to the concept's letters (median 201/150/85, highlights 244/205/129)
                    intArrayOf(0xFFF8D68AL.toInt(), 0xFFEAC076L.toInt(), 0xFFC99655L.toInt(), 0xFFA2703AL.toInt()),
                    floatArrayOf(0f, 0.3f, 0.62f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            c.drawTextOnPath(words, path, hOff, 0f, body)
            return EtchedWords(bmp, left, top, path, hOff, w)
        }
    }
}

// ---------------------------------------------------------------- 3 / 4. Optional plates with text slots

private fun fillSlot(t: String, d: RecapData?): String {
    if (d == null) return ""
    val al = d.topAlbum
    val ar = d.artist
    var s = t
    s = s.replace("{album}", if (al != null) cleanTitle(al.title) else "")
    s = s.replace("{albumArtist}", al?.artist ?: "")
    s = s.replace("{albumPlays}", if (al != null) plural(al.plays, "play") else "")
    s = s.replace("{artist}", ar?.name ?: "")
    s = s.replace("{artistPlays}", if (ar != null) plural(ar.plays, "play") else "")
    s = s.replace("{hours}", pressHours(d.totalMs))
    s = s.replace("{listener}", listenerLine(d.peakHour))
    s = s.replace("{mood}", hourMood(d.peakHour))
    s = s.replace("{peak}", hourPhrase(d.peakHour))
    s = s.replace("{name}", d.name.ifBlank { "you" }) // v2.8.0: no default personal name
    s = s.replace("{ofWhat}", d.period.ofWhat.uppercase(Locale.getDefault()))
    s = s.replace("{title}", pressTitle(d))
    s = s.replace("{newRecords}", plural(d.discoveryCount, "new record"))
    for (i in 1..5) {
        val song = d.songs.getOrNull(i - 1)
        s = s.replace("{song$i}", if (song != null) cleanTitle(song.title) + (if (song.artist.isNotBlank()) " — " + song.artist else "") else "")
    }
    return s.trim().trim('·').trim()
}

@Composable
private fun SlotsPlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    k: String,
    d: RecapData?,
    pos: Int,
    n: Int,
) {
    val sc = if (k == RecapPlates.ALBUM) cfg.album else cfg.clock
    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val labels = ArrayList<Label>()
            for (s in sc.slots) {
                val text = fillSlot(s.text, d)
                if (text.isEmpty()) continue
                val tf = when (s.font) {
                    "italic" -> fonts.italic
                    "bold" -> fonts.bold
                    else -> fonts.serif
                }
                labels += Label(
                    if (s.font == "caps") text.uppercase(Locale.getDefault()) else text,
                    textPaint(tf, rect.s(s.size), s.color, s.tracking),
                    rect.x(s.x), rect.y(s.y), rect.s(s.width), false,
                )
            }
            val tap = Label(
                "Tap to continue",
                textPaint(fonts.italic, rect.s(sc.tap.size), cfg.tap, 0.01f),
                rect.x(sc.tap.x), rect.y(sc.tap.y), rect.s(sc.tap.width), false,
            )
            onDrawBehind {
                drawDashes(rect, sc.dashes, n, pos, cfg.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    for (i in labels.indices) labels[i].draw(cv)
                    tap.draw(cv)
                }
            }
        },
    )
}

// ---------------------------------------------------------------- v2.3.0 R5. Twelve moons

private class MoonFaces(val dark: Bitmap, val lit: Array<Bitmap?>)

/** Built off the main thread; [done] with no faces means the build failed (the discs then stay dark). */
private class MoonState(val done: Boolean, val faces: MoonFaces?)

/** Each month's listening against the best month's; any month with plays shows at least a thin sliver. */
private fun moonLevels(d: RecapData?, minLit: Float): FloatArray {
    val out = FloatArray(12)
    val m = d?.months ?: return out
    val k = min(12, m.size)
    var best = 0L
    for (i in 0 until k) best = max(best, m[i])
    if (best <= 0L) return out
    for (i in 0 until k) {
        if (m[i] > 0L) out[i] = max(minLit, (m[i].toDouble() / best.toDouble()).toFloat()).coerceIn(0f, 1f)
    }
    return out
}

/**
 * Paints the moons from the plate's own full moon (the concept's December disc): one dark face (the moon in
 * shadow, a faint trace of its surface) and, per month, the lit part as a phase. The light comes from the right;
 * the terminator is the real one (an ellipse across the disc), softened a touch like the concept's.
 */
private fun buildMoonFaces(src: Bitmap, mc: MoonsCfg, levels: FloatArray): MoonFaces? {
    val n = 160
    val k = mc.source * 4
    if (k + 3 >= mc.discs.size) return null
    val bw = src.width
    val bh = src.height
    if (bw < 8 || bh < 8) return null
    val scx = mc.discs[k] * bw
    val scy = mc.discs[k + 1] * bh
    val srx = mc.discs[k + 2] * bw * mc.sample
    val sry = mc.discs[k + 3] * bw * mc.sample
    if (srx < 2f || sry < 2f) return null
    val x0 = floor(scx - srx).toInt().coerceIn(0, bw - 1)
    val y0 = floor(scy - sry).toInt().coerceIn(0, bh - 1)
    val x1 = (scx + srx).roundToInt().coerceIn(x0, bw - 1)
    val y1 = (scy + sry).roundToInt().coerceIn(y0, bh - 1)
    val rw = x1 - x0 + 1
    val rh = y1 - y0 + 1
    val px = IntArray(rw * rh)
    src.getPixels(px, 0, rw, x0, y0, rw, rh)

    val full = IntArray(n * n)
    val mask = FloatArray(n * n)
    val dark = IntArray(n * n)
    val edge = 5f / n // about 2.5 texture pixels of soft rim
    val ar = mc.darkAdd.red * 255f
    val ag = mc.darkAdd.green * 255f
    val ab = mc.darkAdd.blue * 255f
    for (j in 0 until n) {
        val v = -1f + 2f * (j + 0.5f) / n
        for (i in 0 until n) {
            val u = -1f + 2f * (i + 0.5f) / n
            val sx = (scx + u * srx).toInt().coerceIn(x0, x1) - x0
            val sy = (scy + v * sry).toInt().coerceIn(y0, y1) - y0
            val c = px[sy * rw + sx]
            val idx = j * n + i
            full[idx] = c and 0xFFFFFF
            val m = ((1f - sqrt(u * u + v * v)) / edge + 0.5f).coerceIn(0f, 1f)
            mask[idx] = m
            val r = (((c shr 16) and 0xFF) * mc.darkScale + ar).roundToInt().coerceIn(0, 255)
            val g = (((c shr 8) and 0xFF) * mc.darkScale + ag).roundToInt().coerceIn(0, 255)
            val b = ((c and 0xFF) * mc.darkScale + ab).roundToInt().coerceIn(0, 255)
            dark[idx] = ((m * 255f).roundToInt() shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    val darkBmp = Bitmap.createBitmap(dark, n, n, Bitmap.Config.ARGB_8888)
    val lit = arrayOfNulls<Bitmap>(12)
    val out = IntArray(n * n)
    for (mo in 0 until 12) {
        val f = levels.getOrElse(mo) { 0f }
        if (f <= 0.001f) continue
        val t = 1f - 2f * f
        val whole = f >= 0.995f
        for (j in 0 until n) {
            val v = -1f + 2f * (j + 0.5f) / n
            val e = t * sqrt(max(0f, 1f - v * v))
            for (i in 0 until n) {
                val u = -1f + 2f * (i + 0.5f) / n
                val idx = j * n + i
                var l = if (whole) 1f else ((u - e) / mc.soft + 0.5f).coerceIn(0f, 1f)
                if (!whole && mc.power != 1f) l = Math.pow(l.toDouble(), mc.power.toDouble()).toFloat()
                val a = (l * mask[idx] * 255f).roundToInt().coerceIn(0, 255)
                out[idx] = (a shl 24) or full[idx]
            }
        }
        lit[mo] = Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888)
    }
    return MoonFaces(darkBmp, lit)
}

@Composable
private fun MoonsPlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    d: RecapData?,
    elapsed: () -> Float,
    pos: Int,
    n: Int,
) {
    val mc = cfg.moons
    val levels = remember(d) { moonLevels(d, mc.minLit) }
    val state by produceState(MoonState(false, null), img, levels) {
        val f = withContext(Dispatchers.Default) {
            runCatching { buildMoonFaces(img.asAndroidBitmap(), mc, levels) }.getOrNull()
        }
        value = MoonState(true, f)
    }
    // Until the faces are painted the page stays dark, so the concept's sample moons never show.
    if (!state.done) {
        Spacer(Modifier.fillMaxSize())
        return
    }
    val faces = state.faces
    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val head = CapLine(
                mc.title.text, fonts.serif, mc.titleColor, rect.s(mc.title.cap), rect.s(mc.title.width), mc.title.spaced,
                rect.x(mc.title.x), rect.y(mc.title.base), "H",
            )
            val tap = CapLine(
                mc.tap.text, fonts.italic, mc.tapColor, rect.s(mc.tap.cap), rect.s(mc.tap.width), mc.tap.spaced,
                rect.x(mc.tap.x), rect.y(mc.tap.base), "T",
            )
            val boxes = Array(12) { i ->
                val k = i * 4
                val cx = rect.x(mc.discs[k]) - rect.s(mc.nudge)
                val cy = rect.y(mc.discs[k + 1]) - rect.s(mc.nudge)
                val hw = rect.s(mc.discs[k + 2] * mc.faceX)
                val hh = rect.s(mc.discs[k + 3] * mc.faceY)
                RectF(cx - hw, cy - hh, cx + hw, cy + hh)
            }
            val facePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF07080CL.toInt() }
            onDrawBehind {
                drawDashes(rect, mc.dashes, n, pos, mc.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    head.draw(cv)
                    tap.draw(cv)
                    val e = elapsed()
                    for (i in 0 until 12) {
                        val box = boxes[i]
                        if (faces == null) {
                            cv.drawOval(box, shadePaint)
                            continue
                        }
                        facePaint.alpha = 255
                        cv.drawBitmap(faces.dark, null, box, facePaint)
                        val lit = faces.lit[i] ?: continue
                        // The year lights up month by month, January first.
                        val a = ease((e - 0.5f - i * 0.1f) / 0.8f)
                        if (a > 0.003f) {
                            facePaint.alpha = (255f * a).roundToInt().coerceIn(0, 255)
                            cv.drawBitmap(lit, null, box, facePaint)
                        }
                    }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- v2.3.0 R5. The song that stayed

/** A caption sized by its capital height: spaced out to the measured width, or shrunk to it when wider. */
private class CapLine(
    val text: String,
    tf: Typeface,
    color: Color,
    capPx: Float,
    widthPx: Float,
    spaced: Boolean,
    cx: Float,
    val base: Float,
    capCh: String,
) {
    val paint: TextPaint = textPaint(tf, 100f, color, 0f)
    val x: Float

    init {
        val b = Rect()
        paint.getTextBounds(capCh, 0, capCh.length, b)
        if (b.height() > 0 && capPx > 0f) paint.textSize = max(1f, 100f * capPx / b.height())
        if (text.isNotEmpty() && widthPx > 0f) {
            paint.getTextBounds(text, 0, text.length, b)
            val ink = b.width().toFloat()
            if (ink > widthPx) {
                paint.textSize = max(1f, paint.textSize * widthPx / ink)
            } else if (spaced && text.length > 1 && ink > 0f) {
                paint.letterSpacing = ((widthPx - ink) / (text.length - 1) / paint.textSize).coerceIn(0f, 1f)
            }
        }
        if (text.isNotEmpty()) paint.getTextBounds(text, 0, text.length, b) else b.setEmpty()
        // Centred on the inked letters (letter spacing leaves a gap after the last one).
        x = cx - (b.left + b.right) / 2f
    }

    fun draw(canvas: Canvas) {
        if (text.isNotEmpty()) canvas.drawText(text, x, base, paint)
    }
}

/** Maps a flat face of [w] x [h] units onto its four measured corners (TL, TR, BR, BL as plate fractions). */
private fun planeMatrix(rect: PlateRect, q: FloatArray, w: Float, h: Float): android.graphics.Matrix? {
    if (q.size != 8 || w <= 0f || h <= 0f) return null
    val dst = FloatArray(8) { i -> if (i % 2 == 0) rect.x(q[i]) else rect.y(q[i]) }
    val m = android.graphics.Matrix()
    return if (m.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, dst, 0, 4)) m else null
}

/**
 * One line centred on [cx] as an outline in face units: capital height [cap], shrunk to [maxW] (never below
 * [minScale] of the full size; past that it is cut short with an ellipsis).
 */
private fun planeText(
    text: String,
    tf: Typeface,
    cap: Float,
    maxW: Float,
    cx: Float,
    base: Float,
    capCh: String,
    lining: Boolean,
    minScale: Float,
): Path? {
    if (text.isEmpty() || cap <= 0f || maxW <= 0f) return null
    val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        textSize = 100f
        if (lining) fontFeatureSettings = "'lnum'"
    }
    val b = Rect()
    p.getTextBounds(capCh, 0, capCh.length, b)
    if (b.height() <= 0) return null
    val full = 100f * cap / b.height()
    p.textSize = full
    var t = text
    val w = p.measureText(t)
    if (w > maxW && w > 0f) {
        p.textSize = max(full * minScale, full * maxW / w)
        if (p.measureText(t) > maxW) t = TextUtils.ellipsize(t, p, maxW, TextUtils.TruncateAt.END).toString()
    }
    if (t.isEmpty()) return null
    val path = Path()
    p.getTextPath(t, 0, t.length, cx - p.measureText(t) / 2f, base, path)
    return path
}

@Composable
private fun SongPlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    d: RecapData?,
    elapsed: () -> Float,
    pos: Int,
    n: Int,
) {
    val sc = cfg.song
    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    val song = d?.songs?.firstOrNull()
    val name = if (song != null) labelTitle(song.title) else ""
    val singer = if (song != null) labelArtist(song.artist) else ""
    val plays = song?.plays
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val head = CapLine(
                sc.title.text, fonts.serif, sc.titleColor, rect.s(sc.title.cap), rect.s(sc.title.width), sc.title.spaced,
                rect.x(sc.title.x), rect.y(sc.title.base), "H",
            )
            val tap = CapLine(
                sc.tap.text, fonts.italic, sc.tapColor, rect.s(sc.tap.cap), rect.s(sc.tap.width), sc.tap.spaced,
                rect.x(sc.tap.x), rect.y(sc.tap.base), "T",
            )
            // The nameplate: the song and the singer laid flat on the brass face, then mapped onto it.
            val plate = Path()
            val pm = planeMatrix(rect, sc.plateQuad, sc.plateW, sc.plateH)
            if (pm != null) {
                val l1 = sc.line1
                val l2 = sc.line2
                planeText(name, fonts.inkSerif, l1.cap, sc.plateW * l1.maxW, sc.plateW * l1.u, sc.plateH * l1.v, "H", false, 0.62f)
                    ?.let { plate.addPath(it) }
                planeText(singer, fonts.inkItalic, l2.cap, sc.plateW * l2.maxW, sc.plateW * l2.u, sc.plateH * l2.v, "H", false, 0.62f)
                    ?.let { plate.addPath(it) }
                plate.transform(pm)
            }
            // The counter: one digit centred on each drum, standing as the drums stand.
            val digits = Path()
            val wm = planeMatrix(rect, sc.windowQuad, sc.windowW, sc.windowH)
            if (wm != null && plays != null) {
                val num = plays.coerceAtLeast(0).toString()
                val base = sc.windowH * sc.wheelV + sc.digitCap / 2f
                if (num.length <= 3) {
                    val s = num.padStart(3, '0')
                    for (i in 0 until 3) {
                        planeText(s.substring(i, i + 1), fonts.inkSerif, sc.digitCap, sc.windowW * 0.3f, sc.windowW * sc.wheels[i], base, "0", true, 0.2f)
                            ?.let { digits.addPath(it) }
                    }
                } else {
                    // A thousand plays or more: the whole number across the window.
                    planeText(num, fonts.inkSerif, sc.digitCap, sc.windowW * 0.94f, sc.windowW * 0.5f, base, "0", true, 0.2f)
                        ?.let { digits.addPath(it) }
                }
                digits.transform(wm)
            }
            val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = sc.ink.toArgb()
                style = Paint.Style.FILL
            }
            val digitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = sc.digitColor.toArgb()
                style = Paint.Style.FILL
            }
            onDrawBehind {
                drawDashes(rect, sc.dashes, n, pos, sc.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    head.draw(cv)
                    tap.draw(cv)
                    val a = ease((elapsed() - 0.35f) / 0.6f)
                    if (a > 0.003f) {
                        inkPaint.alpha = (255f * a).roundToInt().coerceIn(0, 255)
                        digitPaint.alpha = (255f * a).roundToInt().coerceIn(0, 255)
                        cv.drawPath(plate, inkPaint)
                        cv.drawPath(digits, digitPaint)
                    }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- v2.3.0 R5. The voice of your year

/**
 * Draws [text] along one rim arc in coin units ([s] units = radius 1), baseline on the arc. The concept's letters
 * fill the arc, so the spacing is solved for it, but never wider than [maxLs] em: a short name stays centred on
 * the arc instead of scattering round it. A name too long keeps 0.08 em between letters and shrinks (to 55%),
 * then ends in an ellipsis.
 */
private fun drawRimText(c: Canvas, text: String, arc: ArcLine, s: Float, paint: TextPaint, maxLs: Float) {
    if (text.isEmpty()) return
    val r = arc.r * s
    val sweep = arc.a1 - arc.a0
    val len = abs(Math.toRadians(sweep.toDouble())).toFloat() * r
    if (r <= 1f || len <= 1f) return
    paint.letterSpacing = 0f
    paint.textSize = 100f
    val hb = Rect()
    paint.getTextBounds("H", 0, 1, hb)
    if (hb.height() <= 0) return
    val full = 100f * arc.cap * s / hb.height()
    paint.textSize = full
    var t = text
    val w0 = paint.measureText(t)
    // A long name keeps a little air between its letters (struck letters never touch) and shrinks instead.
    val minLs = min(0.08f, maxLs)
    val need = w0 + (t.length - 1) * minLs * full
    if (need > len) {
        paint.textSize = max(full * 0.55f, full * len / need)
        paint.letterSpacing = minLs
        if (paint.measureText(t) - minLs * paint.textSize > len) {
            t = TextUtils.ellipsize(t, paint, len, TextUtils.TruncateAt.END).toString()
        }
    } else if (t.length > 1) {
        paint.letterSpacing = ((len - w0) / (t.length - 1) / paint.textSize).coerceIn(minLs, max(minLs, maxLs))
    }
    if (t.isEmpty()) return
    // The arc runs on past both measured ends so no letter ever falls off the path.
    val pad = 40f
    val dir = if (sweep >= 0f) 1f else -1f
    val path = Path()
    path.addArc(RectF(-r, -r, r, r), arc.a0 - dir * pad, sweep + dir * 2f * pad)
    val padLen = Math.toRadians(pad.toDouble()).toFloat() * r
    val b = Rect()
    paint.getTextBounds(t, 0, t.length, b)
    // Centre the inked letters on the middle of the measured arc.
    val hOff = padLen + len / 2f - (b.left + b.right) / 2f
    c.drawTextOnPath(t, path, hOff, 0f, paint)
}

/** The rim lettering struck once into a bitmap the size of the coin: a lit lower edge, then the dark cut. */
private class Medallion(val bmp: Bitmap, val left: Float, val top: Float) {
    companion object {
        fun build(name: String, hours: String, tf: Typeface, rect: PlateRect, vc: VoiceCfg): Medallion? {
            if (name.isEmpty() && hours.isEmpty()) return null
            val s = 1000f
            val ra = rect.s(vc.a)
            val rb = rect.s(vc.b)
            val cx = rect.x(vc.cx)
            val cy = rect.y(vc.cy)
            if (ra < 4f || rb < 4f) return null
            val m = android.graphics.Matrix()
            m.setScale(ra / s, rb / s)
            m.postRotate(vc.rot)
            m.postTranslate(cx, cy)
            val tilt = abs(sin(Math.toRadians(vc.rot.toDouble()))).toFloat()
            val ex = ra * 1.1f + 6f
            val ey = (rb + ra * tilt) * 1.1f + 6f
            val left = floor(cx - ex)
            val top = floor(cy - ey)
            val bw = (2f * ex + 2f).roundToInt().coerceIn(8, 4096)
            val bh = (2f * ey + 2f).roundToInt().coerceIn(8, 4096)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = tf
                fontFeatureSettings = "'lnum'"
            }
            val off = max(0.5f, rect.s(vc.litOffset))
            fun pass(color: Color, alpha: Float, dx: Float, dy: Float) {
                p.color = color.copy(alpha = alpha).toArgb()
                c.save()
                c.translate(-left + dx, -top + dy)
                c.concat(m)
                drawRimText(c, name, vc.top, s, p, vc.maxSpacing)
                drawRimText(c, hours, vc.bottom, s, p, vc.maxSpacing)
                c.restore()
            }
            pass(vc.lit, vc.litAlpha, off, off)
            pass(vc.ink, vc.inkAlpha, 0f, 0f)
            return Medallion(bmp, left, top)
        }
    }
}

@Composable
private fun VoicePlate(
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    d: RecapData?,
    elapsed: () -> Float,
    pos: Int,
    n: Int,
) {
    val vc = cfg.voice
    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    val ar = d?.artist
    val name = if (ar != null) labelArtist(ar.name).uppercase(Locale.getDefault()) else ""
    val hours = if (ar != null && ar.listenedMs > 0L) pressHours(ar.listenedMs).uppercase(Locale.getDefault()) + " TOGETHER" else ""
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val head1 = CapLine(
                vc.title1.text, fonts.serif, vc.titleColor, rect.s(vc.title1.cap), rect.s(vc.title1.width), vc.title1.spaced,
                rect.x(vc.title1.x), rect.y(vc.title1.base), "H",
            )
            val head2 = CapLine(
                vc.title2.text, fonts.serif, vc.titleColor, rect.s(vc.title2.cap), rect.s(vc.title2.width), vc.title2.spaced,
                rect.x(vc.title2.x), rect.y(vc.title2.base), "H",
            )
            val tap = CapLine(
                vc.tap.text, fonts.italic, vc.tapColor, rect.s(vc.tap.cap), rect.s(vc.tap.width), vc.tap.spaced,
                rect.x(vc.tap.x), rect.y(vc.tap.base), "T",
            )
            val coin = runCatching { Medallion.build(name, hours, fonts.inkSerif, rect, vc) }.getOrNull()
            val coinPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            onDrawBehind {
                drawDashes(rect, vc.dashes, n, pos, vc.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    head1.draw(cv)
                    head2.draw(cv)
                    tap.draw(cv)
                    val a = ease((elapsed() - 0.35f) / 0.6f)
                    if (coin != null && a > 0.003f) {
                        coinPaint.alpha = (255f * a).roundToInt().coerceIn(0, 255)
                        cv.drawBitmap(coin.bmp, coin.left, coin.top, coinPaint)
                    }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- 5. The print

@Composable
private fun PrintPlate(
    state: AppState,
    img: ImageBitmap,
    rect: PlateRect,
    sw: Float,
    sh: Float,
    cfg: PlateConfig,
    fonts: PlateFonts,
    d: RecapData?,
    pos: Int,
    n: Int,
    elapsed: () -> Float = { 100f },
    active: Boolean = true,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pc = cfg.print
    var busy by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }

    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    // v1.0.0: the velvet's light follows the phone's tilt while this scene shows.
    DisposableEffect(Unit) {
        RecapUi.wantsTilt = true
        onDispose { RecapUi.wantsTilt = false }
    }
    val motion = state.motion
    Spacer(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = "Your Ondelune pressing, a gold-label record" }
            .drawWithCache {
                val label = if (d == null) null else PrintLabel(d, cfg, fonts, rect.s(pc.radius))
                val lx = rect.x(pc.cx)
                val ly = rect.y(pc.cy)
                val lr = rect.s(pc.radius)
                val lc = Offset(lx, ly)
                val clipCircle = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(lc, lr * 0.985f)) }
                val velvetR = max(sw, sh) * 0.42f
                val velvet = Brush.radialGradient(listOf(Color(0x5C6F8DD8), Color(0x226F8DD8), Color(0x006F8DD8)), Offset.Zero, velvetR)
                val bandW = lr * 0.55f
                val foil = Brush.linearGradient(
                    listOf(Color(0x00FFF4D2), Color(0x55FFF4D2), Color(0xAAFFFBEA), Color(0x55FFF4D2), Color(0x00FFF4D2)),
                    Offset(-bandW, -bandW * 0.35f),
                    Offset(bandW, bandW * 0.35f),
                )
                onDrawBehind {
                    val e = elapsed()
                    // Velvet light: a soft cool sheen drifting across the cloth with the tilt (and a slow idle drift).
                    val tx = motion.tiltX + 0.18f * sin(e * 0.21f)
                    val ty = motion.tiltY + 0.12f * cos(e * 0.17f)
                    val vc = Offset(sw * (0.5f + 0.38f * tx.coerceIn(-1f, 1f)), sh * (0.42f + 0.3f * ty.coerceIn(-1f, 1f)))
                    translate(vc.x, vc.y) { drawCircle(velvet, velvetR, Offset.Zero, blendMode = BlendMode.Screen) }
                    drawDashes(rect, pc.dashes, n, n - 1, cfg.gold, cfg.dashOff)
                    // The label's lines appear one after another, then a slow gold shine sweeps across the foil
                    // (again every 9 s), leaning with the tilt.
                    val reveal = ((e - 0.35f) / 1.6f).coerceIn(0f, 1f)
                    if (label != null) drawIntoCanvas { c -> label.draw(c.nativeCanvas, lx, ly, reveal) }
                    val k = e - 1.4f
                    if (k > 0f) {
                        val cyc = k % 9f
                        if (cyc < 1.8f) {
                            val p = cyc / 1.8f
                            val sx = lx + (p * 2.6f - 1.3f) * lr + motion.tiltX * lr * 0.15f
                            val sy = ly + (p * 1.2f - 0.6f) * lr
                            val a = sin(p * PI.toFloat()) * (if (k < 1.8f) 1f else 0.6f)
                            clipPath(clipCircle) {
                                translate(sx, sy) {
                                    rotate(-28f, Offset.Zero) {
                                        drawRect(foil, Offset(-bandW, -lr * 2.2f), androidx.compose.ui.geometry.Size(bandW * 2f, lr * 4.4f), alpha = a.coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                                    }
                                }
                            }
                        }
                    }
                }
            },
    )
    // 2.15.0: a faint "Tap to close" on the dark strip below the plaques, in the plates' "Tap to continue" italic and
    // colour at low alpha, fading in with the scene. Draw-only: takes no touches.
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    typeface = fonts.italic
                    textSize = max(1f, rect.width * 0.034f)
                    color = cfg.tap.toArgb()
                    letterSpacing = 0.01f
                    textAlign = Paint.Align.CENTER
                }
                val fm = paint.fontMetrics
                val cy = rect.y(min(0.985f, max(0.972f, pc.plaqueY + 0.064f)))
                val baseline = cy - (fm.ascent + fm.descent) / 2f
                val cx = rect.x(0.5f)
                onDrawBehind {
                    val a = ease(elapsed() / 0.9f) * 0.42f
                    if (a > 0.005f) {
                        paint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                        drawIntoCanvas { it.nativeCanvas.drawText("Tap to close", cx, baseline, paint) }
                    }
                }
            },
    )
    // 2.15.0: closing (Back or a tap) stops a running Save/Share at once: the render leaves the composition, which
    // cancels it, and the request is dropped so a quick reopen during the fade-out never fires it again.
    val closing = !RecapUi.open
    LaunchedEffect(closing) { if (closing) shareOpen = false }
    if (d == null) return

    // v1.0.2: Save and Share both offer the square or the 9:16 story, drawn from the wide plate.
    suspend fun capture(shape: ShareShape): Bitmap? = withContext(Dispatchers.Default) {
        runCatching { RecapPlates.renderPrint(context, d, shape) }.getOrNull()
    }

    var saving by remember { mutableStateOf(false) }
    // 2.15.0: the print fading out (after a step back) keeps its plaques on screen for the cross-fade; a tap there
    // then no longer starts a render that the leaving scene would cancel half-way.
    val onSave: () -> Unit = {
        if (active) {
            saving = true
            shareOpen = true
        }
    }
    val onShare: () -> Unit = {
        if (active) {
            saving = false
            shareOpen = true
        }
    }
    // v0.9.9: engraved brass plaques (pre-rendered art with the lettering engraved in); the drawn pills remain only
    // as the fallback when the plaque pictures are missing.
    val plaqueSave by produceState<ImageBitmap?>(null) { value = withContext(Dispatchers.IO) { loadPlaque(context, pc.plaqueSave) } }
    val plaqueShare by produceState<ImageBitmap?>(null) { value = withContext(Dispatchers.IO) { loadPlaque(context, pc.plaqueShare) } }
    val ps = plaqueSave
    val pr = plaqueShare
    if (ps != null && pr != null) {
        val body = rect.s(pc.plaqueW)
        val pw = body / pc.plaqueBody
        val ph = pw * ps.height / ps.width.coerceAtLeast(1)
        val top = rect.y(pc.plaqueY) - ph / 2f
        PlatePlaque(ps, "Save image", rect.x(pc.plaqueX1) - pw / 2f, top, pw, ph, !busy, onSave)
        PlatePlaque(pr, "Share", rect.x(pc.plaqueX2) - pw / 2f, top, pw, ph, !busy, onShare)
    } else {
        val bw = rect.s(pc.btnW)
        val bh = rect.s(pc.btnH)
        val btnText = rect.s(pc.btnText)
        val btnLine = max(1f, rect.s(pc.btnStrokeW))
        val btnFont = remember { SkinStore.font(context, "CormorantGaramond.ttf", 500) ?: fonts.serif }
        val btnTop = rect.y(pc.btnY) - bh / 2f
        PlatePill("Save image", rect.x(pc.btnX1) - bw / 2f, btnTop, bw, bh, btnText, btnLine, btnFont, !busy, onSave)
        PlatePill("Share", rect.x(pc.btnX2) - bw / 2f, btnTop, bw, bh, btnText, btnLine, btnFont, !busy, onShare)
    }
    if (!closing) RecapShareSheet(
        open = shareOpen,
        onDismiss = { shareOpen = false },
        state = state,
        d = d,
        saving = saving,
        onBusy = { busy = it },
        capture = { capture(it) },
    )
}

private fun loadPlaque(context: Context, path: String): ImageBitmap? = runCatching {
    context.assets.open(path).use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
}.getOrNull()

/** v0.9.9: one engraved brass plaque; it sinks a touch and darkens while pressed, and dims while busy. */
@Composable
private fun PlatePlaque(img: ImageBitmap, text: String, x: Float, y: Float, wPx: Float, hPx: Float, enabled: Boolean, onClick: () -> Unit) {
    val density = LocalDensity.current
    var pressed by remember { mutableStateOf(false) }
    val cb by rememberUpdatedState(onClick)
    val en by rememberUpdatedState(enabled)
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
            .graphicsLayer {
                val s = if (pressed) 0.97f else 1f
                scaleX = s
                scaleY = s
                alpha = if (en) 1f else 0.6f
            }
            .drawWithCache {
                val dst = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
                onDrawBehind {
                    drawImage(img, dstSize = dst, filterQuality = FilterQuality.High)
                    if (pressed) drawRect(Color.Black.copy(alpha = 0.18f))
                }
            }
            .semantics { contentDescription = text }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { if (en) cb() },
                )
            },
    )
}

/**
 * The concept's pill (0.9.7): a near-black fill over the velvet, a hairline dark halo, a fine gold line and gold
 * Cormorant text, all drawn natively at plate scale so it matches the concept at any screen size or font scale.
 */
@Composable
private fun PlatePill(
    text: String,
    x: Float,
    y: Float,
    wPx: Float,
    hPx: Float,
    textPx: Float,
    linePx: Float,
    tf: Typeface,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    val wDp = with(density) { wPx.toDp() }
    val hDp = with(density) { hPx.toDp() }
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(wDp, hDp)
            .drawWithCache {
                val inset = linePx / 2f + 1f
                val box = RectF(inset, inset, size.width - inset, size.height - inset)
                val r = box.height() / 2f
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF004050AL.toInt() }
                val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = linePx * 2.4f
                    color = 0x8C000000L.toInt()
                }
                val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = linePx
                    shader = LinearGradient(
                        0f, 0f, 0f, size.height,
                        intArrayOf(0xFFF0CF8CL.toInt(), 0xFFD6AE68L.toInt(), 0xFFB08646L.toInt()),
                        null,
                        Shader.TileMode.CLAMP,
                    )
                }
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    typeface = tf
                    textSize = max(1f, textPx)
                    textAlign = Paint.Align.CENTER
                    shader = LinearGradient(
                        0f, size.height * 0.28f, 0f, size.height * 0.72f,
                        intArrayOf(0xFFF8DC9CL.toInt(), 0xFFE0BA74L.toInt()),
                        null,
                        Shader.TileMode.CLAMP,
                    )
                }
                val maxW = size.width - size.height * 0.8f
                val tw = tp.measureText(text)
                if (tw > maxW && tw > 0f && maxW > 0f) tp.textSize = tp.textSize * maxW / tw
                val fm = tp.fontMetrics
                val baseline = size.height / 2f - (fm.ascent + fm.descent) / 2f
                onDrawBehind {
                    drawIntoCanvas { c ->
                        val cv = c.nativeCanvas
                        tp.alpha = if (enabled) 255 else 128
                        cv.drawRoundRect(box, r, r, fill)
                        cv.drawRoundRect(box, r, r, halo)
                        cv.drawRoundRect(box, r, r, ring)
                        cv.drawText(text, size.width / 2f, baseline, tp)
                    }
                }
            }
            .semantics { contentDescription = text }
            .tap { if (enabled) onClick() },
    )
}

/** The print plate's square crop of the print plate around the record plus the label text. */
@Composable
internal fun PlatePrintSquare(data: RecapData, modifier: Modifier) {
    val context = LocalContext.current
    val cfg = remember { RecapPlates.config(context) }
    val fonts = remember { RecapPlates.fonts(context) }
    val bmp by produceState(RecapPlates.cached(RecapPlates.PRINT)) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { RecapPlates.bitmap(context, RecapPlates.PRINT, RecapPlates.targetHeight(context)) }
        }
    }
    val b = bmp
    Spacer(
        modifier.drawWithCache {
            val side = min(size.width, size.height)
            val left = (size.width - side) / 2f
            val top = (size.height - side) / 2f
            val pc = cfg.print
            val iw = b?.width?.toFloat() ?: cfg.plateW
            val r = pc.radius * iw * (side / (pc.shareSize * iw))
            val label = PrintLabel(data, cfg, fonts, r)
            onDrawBehind {
                drawRect(Color(0xFF060812))
                drawIntoCanvas { c -> drawPrintSquare(c.nativeCanvas, b, cfg, fonts, data, left, top, side, label) }
            }
        },
    )
}

// ---------------------------------------------------------------- v1.0.0: the first-launch entry

/** True when the press scene's pictures are in the app (the first-launch entry then uses it). */
internal fun pressIntroAvailable(context: Context): Boolean =
    RecapPlates.has(context, RecapPlates.INTRO) && RecapPlates.config(context).intro.press != null

/**
 * The first-launch entry (v1.0.0): the Year's pressing room. The press comes down with weight, steam bursts, it
 * lifts on a warm, glowing record and "Ondelune · music by moonlight" settles in under the lamp; then it fades into
 * the app. A tap skips it.
 */
@Composable
internal fun PressIntro(onDone: () -> Unit) {
    val context = LocalContext.current
    val reduce = rememberReduceMotion()
    val cfg = remember { RecapPlates.config(context) }
    val fonts = remember { RecapPlates.fonts(context) }
    val conf = androidx.compose.ui.platform.LocalConfiguration.current
    val wideScreen = conf.screenWidthDp > conf.screenHeightDp * 0.75f
    val pics by produceState<Pair<ImageBitmap?, ImageBitmap?>?>(null) {
        value = withContext(Dispatchers.IO) {
            val h = RecapPlates.targetHeight(context)
            val tall = RecapPlates.bitmap(context, RecapPlates.INTRO, h)?.asImageBitmap()
            val wide = if (wideScreen) RecapPlates.wideBitmap(context, RecapPlates.INTRO, h)?.asImageBitmap() else null
            tall to wide
        }
    }
    DisposableEffect(Unit) { onDispose { RecapPlates.release() } }
    val time = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val fade = remember { Animatable(0f) }
    var skip by remember { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)
    val pc = cfg.intro.press
    val total = (pc?.liftAt ?: 2f) + (pc?.lift ?: 1.5f) + 2.2f
    LaunchedEffect(pics, skip) {
        if (pics == null && !skip) return@LaunchedEffect
        if (skip) {
            fade.animateTo(0f, tween(320))
            done()
            return@LaunchedEffect
        }
        fade.animateTo(1f, tween(if (reduce) 0 else 450))
        if (reduce) {
            time.floatValue = 100f
            delay(1800)
        } else {
            val t0 = withFrameNanos { it }
            while (time.floatValue < total) {
                time.floatValue = withFrameNanos { now -> (now - t0) / 1_000_000_000f }
            }
        }
        fade.animateTo(0f, tween(if (reduce) 0 else 650))
        done()
    }
    val pr = pics
    val tall = pr?.first
    val widePic = pr?.second
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF05070F))
            .graphicsLayer { alpha = fade.value }
            .pointerInput(Unit) { detectTapGestures { skip = true } }
            .semantics { contentDescription = "Ondelune, music by moonlight. Tap to skip." },
    ) {
        if (tall == null) return@BoxWithConstraints
        val sw = constraints.maxWidth.toFloat()
        val sh = constraints.maxHeight.toFloat()
        val rect = remember(sw, sh) { fitPlate(sw, sh, cfg.plateW, cfg.plateH) }
        val elapsed: () -> Float = { time.floatValue }
        val ic = cfg.intro
        val zoomF: () -> Float = { 1f + ic.pushIn * ease(elapsed() / 9f) }
        val pivotP = Offset(rect.x(0.5f), rect.y(0.58f))
        androidx.compose.runtime.CompositionLocalProvider(LocalWidePlate provides widePic) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val q = if (pc == null) -1f else elapsed() - pc.impact
                        if (q in 0f..0.45f) {
                            val amp = rect.width * 0.006f * exp(-q * 9f)
                            translationX = amp * sin(q * 95f)
                            translationY = amp * 0.7f * sin(q * 120f + 1f)
                        } else {
                            translationX = 0f
                            translationY = 0f
                        }
                    },
            ) {
                PlateImage(tall, rect, sw, sh, zoom = zoomF, pivot = pivotP)
                if (pc != null) PressLayer(pc, rect, sw, sh, zoomF, pivotP, elapsed)
            }
        }
        if (pc != null && !reduce) {
            LaunchedEffect(Unit) {
                runCatching { com.ondelune.player.audio.SoundFx.loadRecap(context) }
                while (elapsed() < pc.impact) withFrameNanos { }
                if (elapsed() < pc.impact + 0.3f) {
                    Haptics.pressThud(context)
                    com.ondelune.player.audio.SoundFx.playPress()
                }
            }
        }
        // The lamp, its dust, and the name settling in under it once the record is revealed.
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val lamp = Offset(rect.x(ic.lampX), rect.y(ic.lampY))
                val lampR = max(1f, rect.s(ic.lampR))
                val glow = Brush.radialGradient(listOf(Color(0xFFFFE2A6), Color(0x66F0C070), Color(0x00F0C070)), lamp, lampR)
                // v1.0.4: the name sits on the dark plinth below the press (it used to cross the bright lamp shade),
                // on a soft dark band and with a shadow, so it reads clearly on every screen. v1.0.5: kept within 80% of the
                // screen width, so on the cover screen (where the plate's sides are cropped) it never touches the edges.
                val nameY = 0.862f
                val mottoY = 0.903f
                val name = Label(
                    "ONDELUNE",
                    textPaint(fonts.serif, rect.s(ic.title.size * 1.35f), cfg.title, 0.42f).apply {
                        setShadowLayer(rect.s(0.007f).coerceAtLeast(2f), 0f, rect.s(0.002f), android.graphics.Color.BLACK)
                    },
                    rect.x(0.5f), rect.y(nameY), min(rect.s(0.86f), size.width * 0.8f), true,
                )
                val motto = Label(
                    "music by moonlight",
                    textPaint(fonts.italic, rect.s(ic.title.size * 0.78f), cfg.tap, 0.06f).apply {
                        setShadowLayer(rect.s(0.006f).coerceAtLeast(2f), 0f, rect.s(0.002f), android.graphics.Color.BLACK)
                    },
                    rect.x(0.5f), rect.y(mottoY), min(rect.s(0.62f), size.width * 0.58f), true,
                )
                val bandTop = rect.y(nameY - 0.05f)
                val bandBottom = rect.y(mottoY + 0.05f)
                val band = Brush.verticalGradient(
                    0f to Color(0x0003040A), 0.35f to Color(0xB803040A), 0.65f to Color(0xB803040A), 1f to Color(0x0003040A),
                    startY = bandTop, endY = bandBottom,
                )
                val skipL = Label(
                    "Tap to skip",
                    textPaint(fonts.italic, rect.s(ic.tap.size * 0.8f), cfg.tap.copy(alpha = 0.55f), 0.01f),
                    rect.x(ic.tap.x), rect.y(ic.tap.y), rect.s(0.6f), false,
                )
                onDrawBehind {
                    val e = elapsed()
                    val t = e
                    val breathe = 0.6f + 0.4f * sin(t * 2f * PI.toFloat() / 4.5f)
                    drawCircle(glow, lampR, lamp, alpha = (ic.glow * breathe * lampFlicker(pc, e)).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
                    val showAt = (pc?.liftAt ?: 1f) + 0.5f
                    val a1 = ((e - showAt) / 1.1f).coerceIn(0f, 1f)
                    val a2 = ((e - showAt - 0.5f) / 1.1f).coerceIn(0f, 1f)
                    if (a1 > 0f) drawRect(band, Offset(0f, bandTop), androidx.compose.ui.geometry.Size(size.width, bandBottom - bandTop), alpha = a1)
                    drawIntoCanvas { c ->
                        val cv = c.nativeCanvas
                        if (a1 > 0f) name.draw(cv, a1 * a1 * (3f - 2f * a1))
                        if (a2 > 0f) motto.draw(cv, a2 * a2 * (3f - 2f * a2))
                        val sa = (e / 0.8f).coerceIn(0f, 1f) * (1f - a1)
                        if (sa > 0.01f) skipL.draw(cv, sa)
                    }
                }
            },
        )
    }
}
