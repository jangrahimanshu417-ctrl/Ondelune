package com.ondelune.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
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
)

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
)

internal class SlotsCfg(val dashes: PDash, val tap: PText, val slots: List<PSlot>)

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
            val inkC = parseColor(colors.text("ink", ""), Color(0xFF2A1C0C))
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
            )

            val h = root.obj("hours")
            val g = h.obj("groove")
            val hours = HoursCfg(
                PDash.from(h.obj("dashes"), PDash(0.058f, 0.25f, 0.74f, 0.028f, 0.0035f)),
                PText.from(h.obj("title"), PText(0.5f, 0.131f, 0.80f, 0.06f, 0.28f, true)),
                PText.from(h.obj("tap"), PText(0.5f, 0.925f, 0.8f, 0.046f, 0f, false)),
                g.num("cx", 0.10f), g.num("cy", 0.2008f), g.num("radius", 0.93f), g.num("angle", 68f),
                g.num("span", 80f), g.num("size", 0.115f), g.num("reveal", 1.2f),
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
                btn.num("y", 0.915f), btn.num("x1", 0.33f), btn.num("x2", 0.67f), btn.num("w", 0.294f),
                btn.num("h", 0.092f), btn.num("text", 0.05f), btn.num("stroke", 1.5f),
                share.num("cx", 0.5f), share.num("cy", 0.513f), share.num("size", 1.0f).coerceIn(0.2f, 1.5f),
            )
            return PlateConfig(
                plate.num("w", 1080f).coerceAtLeast(1f),
                plate.num("h", 2340f).coerceAtLeast(1f),
                titleC, tapC, goldC, offC, inkC, creamC,
                intro, hours, album, clock, print,
            )
        }
    }
}

internal class PlateFonts(val serif: Typeface, val italic: Typeface, val bold: Typeface)

// ---------------------------------------------------------------- Plates on disk

internal object RecapPlates {
    const val INTRO = "intro"
    const val HOURS = "hours"
    const val ALBUM = "album"
    const val CLOCK = "clock"
    const val PRINT = "print"
    private val KEYS = arrayOf(INTRO, HOURS, ALBUM, CLOCK, PRINT)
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
        val bold = SkinStore.font(context, "PlayfairDisplay.ttf", 700)
            ?: SkinStore.font(context, "CormorantGaramond.ttf", 600)
            ?: Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val f = PlateFonts(serif, italic, bold)
        fontsCache = f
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

    fun release() {
        synchronized(bitmaps) { bitmaps.clear() }
    }

    /** The square share print: the plate around the record plus the label text, [side] px square. */
    fun renderPrintSquare(context: Context, d: RecapData, side: Int): Bitmap? {
        val src = bitmap(context, PRINT, targetHeight(context)) ?: return null
        val c = config(context)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawPrintSquare(canvas, src, c, fonts(context), d, 0f, 0f, side.toFloat())
        val pc = c.print
        PrintRing.label = (pc.radius / pc.shareSize).coerceIn(0.05f, 0.45f)
        PrintRing.record = min(0.47f, pc.record / pc.shareSize).coerceAtLeast(PrintRing.label + 0.02f)
        return out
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
            blendMode = android.graphics.BlendMode.MULTIPLY
        }

    init {
        val pc = c.print
        rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c.ink.toArgb()
            alpha = (pc.inkAlpha * 0.8f * 255f).roundToInt().coerceIn(0, 255)
            strokeWidth = max(1f, r * 0.006f)
            blendMode = android.graphics.BlendMode.MULTIPLY
        }
        // Rim text along the top arc.
        rimText = "ONDELUNE · MUSIC BY MOONLIGHT · NO. 1 OF 1"
        rimPaint = ink(c, f.serif, pc.rimSize * r, pc.rimTracking, false)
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
        head += LLine(L_PRESSED, "Pressed for " + d.name.ifBlank { "Ansh" }, null)
        val n = d.songs.size
        if (n > 0) {
            val word = if (n < COUNT_WORDS.size) COUNT_WORDS[n] else n.toString()
            head += LLine(L_SIDE, "Side A — Your $word", null)
            for (i in 0 until n) {
                val s = d.songs[i]
                val t = cleanTitle(s.title)
                head += LLine(L_SONG, if (s.artist.isNotBlank()) "${i + 1}  $t — ${s.artist}" else "${i + 1}  $t", null)
            }
        }
        tail += LLine(L_HOURS, pressHours(d.totalMs), null)
        val al = d.topAlbum
        if (al != null) tail += LLine(L_STAT, "Record ${d.period.ofWhat}: ", "${cleanTitle(al.title)} (${plural(al.plays, "play")})")
        val ar = d.artist
        if (ar != null) tail += LLine(L_STAT, "Artist: ", "${ar.name} (${plural(ar.plays, "play")})")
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
                ink(c, f.italic, pc.sPressed * r * scale, 0f, false),
                ink(c, f.serif, pc.sSide * r * scale, 0.06f, true),
                ink(c, f.serif, pc.sSong * r * scale, 0f, false),
                ink(c, f.italic, pc.sHours * r * scale, 0f, false),
                ink(c, f.serif, pc.sStat * r * scale, 0f, false),
                ink(c, f.serif, pc.sStat * r * scale, 0f, false),
                ink(c, f.italic, pc.sListener * r * scale, 0f, false),
            )
            val statItalic = ink(c, f.italic, pc.sStat * r * scale, 0f, false)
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
            var split = songs.size
            var bestMax = Float.MAX_VALUE
            for (k in 0..songs.size) {
                val top = sum(hHead, 0, hHead.size) + sum(hSong, 0, k)
                val bot = sum(hSong, k, hSong.size) + sum(hTail, 0, hTail.size)
                val m = max(top, bot)
                if (m < bestMax - 0.5f) {
                    bestMax = m
                    split = k
                }
            }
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
        val avail = chord * 0.94f
        if (l.kind == L_RULE) {
            ruleY = top + lh / 2f
            ruleW = min(avail, r * 0.34f)
            return true
        }
        val p = paints[l.kind]
        val baseline = top + lh / 2f + p.textSize * 0.30f
        if (l.b == null) {
            val w = p.measureText(l.a)
            if (w > avail && strict) return false
            val t = if (w > avail) TextUtils.ellipsize(l.a, p, avail, TextUtils.TruncateAt.END).toString() else l.a
            val tw = p.measureText(t)
            texts += t; xs += -tw / 2f; ys += baseline; ps += p
            return true
        }
        val wa = p.measureText(l.a)
        val wb = italic.measureText(l.b)
        if (wa + wb > avail && strict) return false
        val b = if (wa + wb > avail) TextUtils.ellipsize(l.b, italic, max(0f, avail - wa), TextUtils.TruncateAt.END).toString() else l.b
        val wb2 = italic.measureText(b)
        val x0 = -(wa + wb2) / 2f
        texts += l.a; xs += x0; ys += baseline; ps += p
        texts += b; xs += x0 + wa; ys += baseline; ps += italic
        return true
    }

    fun draw(canvas: Canvas, cx: Float, cy: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.drawTextOnPath(rimText, rimPath, rimOffset, 0f, rimPaint)
        for (i in texts.indices) canvas.drawText(texts[i], xs[i], ys[i], ps[i])
        if (!ruleY.isNaN()) canvas.drawLine(-ruleW / 2f, ruleY, ruleW / 2f, ruleY, rulePaint)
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

/** The plate itself, plus the blurred, darkened cover fill on the sides of wide screens. */
@Composable
private fun PlateImage(img: ImageBitmap?, rect: PlateRect, sw: Float, sh: Float, zoom: () -> Float, pivot: Offset) {
    if (img == null) return
    val covers = rect.left <= 0.5f && rect.top <= 0.5f && rect.left + rect.width >= sw - 0.5f && rect.top + rect.height >= sh - 0.5f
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
 * The plate-based Year: intro, run-out, (record of the year), (when you listen), print. Core scenes whose plate is
 * missing use the v0.9.5 scene; optional ones are skipped. Called from RecapContent when any plate exists.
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
    DisposableEffect(Unit) { onDispose { RecapPlates.release() } }

    // Optional scenes only when their plate really decoded.
    val scenes = remember(images) {
        val im = images
        if (im == null) flow else flow.filter { (it != RecapPlates.ALBUM && it != RecapPlates.CLOCK) || im.containsKey(it) }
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
        val id = when (key) {
            RecapPlates.HOURS -> d.songs.firstOrNull()?.trackId
            RecapPlates.ALBUM -> d.topAlbum?.topTrackId ?: d.songs.firstOrNull()?.trackId
            RecapPlates.CLOCK -> d.artist?.topTrackId ?: d.songs.firstOrNull()?.trackId
            else -> null
        }
        val t = state.library.trackOrNull(id)
        if (t != null) {
            delay(350L)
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
        val all = RecapPeriod.entries
        prevHead = periodHead(period)
        onPeriod(all[(period.ordinal + 1) % all.size])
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
                Box(Modifier.fillMaxSize()) {
                    if (imgs == null) {
                        // Plates still decoding: the room stays dark for a moment.
                        Spacer(Modifier.fillMaxSize())
                    } else if (img == null) {
                        FallbackScene(state, k, d, period, demo, onPeriod, onDemo, { go(1) }, elapsed, clock, rect, cfg, pos, n)
                    } else {
                        when (k) {
                            RecapPlates.INTRO -> IntroPlate(
                                img, rect, sw, sh, cfg, fonts, heads, prevHead, { titleFade.value },
                                period.label, { whisper.value }, demo, elapsed, clock, pos, n,
                            )
                            RecapPlates.HOURS -> HoursPlate(img, rect, sw, sh, cfg, fonts, d, elapsed, pos, n)
                            RecapPlates.PRINT -> PrintPlate(state, img, rect, sw, sh, cfg, fonts, d, pos, n)
                            else -> SlotsPlate(img, rect, sw, sh, cfg, fonts, k, d, pos, n)
                        }
                    }
                }
            }
        }
    }
}

private fun periodHead(p: RecapPeriod): String = when (p) {
    RecapPeriod.YEAR -> "THE ONDELUNE YEAR"
    RecapPeriod.MONTH -> "THE ONDELUNE MONTH"
    RecapPeriod.ALL -> "THE ONDELUNE YEARS"
}

/** A core scene without its plate: the v0.9.5 scene on its velvet, with the plate flow's dashes. */
@Composable
private fun FallbackScene(
    state: AppState,
    k: String,
    d: RecapData?,
    period: RecapPeriod,
    demo: Boolean,
    onPeriod: (RecapPeriod) -> Unit,
    onDemo: () -> Unit,
    onNext: () -> Unit,
    elapsed: () -> Float,
    clock: () -> Float,
    rect: PlateRect,
    cfg: PlateConfig,
    pos: Int,
    n: Int,
) {
    val enter: () -> Float = { (elapsed() / 2.6f).coerceIn(0f, 1f) }
    PressBackdrop(clock) { if (k == RecapPlates.HOURS) 0.35f else ease((elapsed() / 2.6f - 0.3f) / 0.4f) }
    if (d != null) {
        when (k) {
            RecapPlates.INTRO -> PressIntroScene(d, period, demo, onPeriod = onPeriod, onDemo = onDemo, onTitleTap = onNext, enter = enter, clock = clock)
            RecapPlates.HOURS -> PressHoursScene(d, enter, clock)
            RecapPlates.PRINT -> PressFinalScene(state, d, enter)
            else -> Spacer(Modifier.fillMaxSize())
        }
    }
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            drawDashes(rect, PDash(0.045f, 0.2f, 0.8f, 0.028f, 0.0035f), n, pos, cfg.gold, cfg.dashOff)
        },
    )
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
    PlateImage(
        img, rect, sw, sh,
        zoom = { 1f + ic.pushIn * ease(elapsed() / 9f) },
        pivot = Offset(rect.x(0.5f), rect.y(0.58f)),
    )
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
                drawCircle(glow, lampR, lamp, alpha = (ic.glow * breathe).coerceIn(0f, 1f), blendMode = BlendMode.Screen)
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
            // The groove arc: text runs left to right, upright, along a circle centred above it.
            val gcx = rect.x(hc.cx)
            val gcy = rect.y(hc.cy)
            val gr = max(1f, rect.s(hc.radius))
            val span = hc.span.coerceIn(5f, 300f)
            val path = Path().apply {
                addArc(RectF(gcx - gr, gcy - gr, gcx + gr, gcy + gr), hc.angle + span / 2f, -span)
            }
            val len = (gr * Math.toRadians(span.toDouble())).toFloat()
            val gold = textPaint(fonts.serif, rect.s(hc.size), Color(0xFFE6C27A), 0.01f)
            var tw = gold.measureText(words)
            if (tw > len * 0.92f && tw > 0f) {
                gold.textSize = gold.textSize * len * 0.92f / tw
                tw = gold.measureText(words)
            }
            val h0 = max(0f, (len - tw) / 2f)
            // Gold gradient along the words' run.
            val a0 = Math.toRadians((hc.angle + span / 2f).toDouble())
            val a1 = Math.toRadians((hc.angle - span / 2f).toDouble())
            gold.shader = LinearGradient(
                gcx + gr * kotlin.math.cos(a0).toFloat(), gcy + gr * kotlin.math.sin(a0).toFloat(),
                gcx + gr * kotlin.math.cos(a1).toFloat(), gcy + gr * kotlin.math.sin(a1).toFloat(),
                intArrayOf(0xFF8E6628.toInt(), 0xFFF3DCA2.toInt(), 0xFFC99A4A.toInt(), 0xFFF8E3A8.toInt(), 0xFF9A7030.toInt()),
                floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
                Shader.TileMode.CLAMP,
            )
            val px = max(1f, rect.width / 1080f)
            val shadow = textPaint(fonts.serif, gold.textSize, Color(0xFF140B03), 0.01f).apply { alpha = 220 }
            val light = textPaint(fonts.serif, gold.textSize, Color(0xFFFFF0C8), 0.01f).apply { alpha = 95 }
            // Write-on reveal: prefixes and offsets made once.
            val len1 = words.length
            val prefix = Array(len1 + 1) { words.substring(0, it) }
            val chars = Array(len1) { words.substring(it, it + 1) }
            val offs = FloatArray(len1) { gold.measureText(words, 0, it) }
            val reveal = max(0.05f, hc.reveal)
            onDrawBehind {
                drawDashes(rect, hc.dashes, n, pos, cfg.gold, cfg.dashOff)
                drawIntoCanvas { c ->
                    val cv = c.nativeCanvas
                    title.draw(cv)
                    tap.draw(cv)
                    if (len1 > 0) {
                        val p = ((elapsed() - 0.45f) / reveal).coerceIn(0f, 1f) * len1
                        val k = p.toInt().coerceIn(0, len1)
                        val frac = p - k
                        val whole = prefix[k]
                        if (k > 0) {
                            cv.drawTextOnPath(whole, path, h0, -px, shadow)
                            cv.drawTextOnPath(whole, path, h0, px, light)
                            cv.drawTextOnPath(whole, path, h0, 0f, gold)
                        }
                        if (k < len1 && frac > 0.01f) {
                            val a = (frac * 255f).roundToInt().coerceIn(0, 255)
                            val sa = shadow.alpha
                            val la = light.alpha
                            shadow.alpha = sa * a / 255
                            light.alpha = la * a / 255
                            gold.alpha = a
                            cv.drawTextOnPath(chars[k], path, h0 + offs[k], -px, shadow)
                            cv.drawTextOnPath(chars[k], path, h0 + offs[k], px, light)
                            cv.drawTextOnPath(chars[k], path, h0 + offs[k], 0f, gold)
                            shadow.alpha = sa
                            light.alpha = la
                            gold.alpha = 255
                        }
                    }
                }
            }
        },
    )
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
    s = s.replace("{name}", d.name.ifBlank { "Ansh" })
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
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pc = cfg.print
    var busy by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }

    PlateImage(img, rect, sw, sh, zoom = { 1f }, pivot = Offset(sw / 2f, sh / 2f))
    Spacer(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = "Your Ondelune pressing, a gold-label record" }
            .drawWithCache {
                val label = if (d == null) null else PrintLabel(d, cfg, fonts, rect.s(pc.radius))
                val lx = rect.x(pc.cx)
                val ly = rect.y(pc.cy)
                onDrawBehind {
                    drawDashes(rect, pc.dashes, n, n - 1, cfg.gold, cfg.dashOff)
                    if (label != null) drawIntoCanvas { c -> label.draw(c.nativeCanvas, lx, ly) }
                }
            },
    )
    if (d == null) return

    suspend fun capture(): Bitmap? = withContext(Dispatchers.Default) {
        runCatching { RecapPlates.renderPrintSquare(context, d, 1080) }.getOrNull()
    }

    val bw = rect.s(pc.btnW)
    val bh = rect.s(pc.btnH)
    val bwDp = with(density) { bw.toDp() }
    val bhDp = with(density) { bh.toDp() }
    val textSp = with(density) { rect.s(pc.btnText).toSp() }
    val serif = remember { FontFamily(fonts.serif) }
    val btnTop = rect.y(pc.btnY) - bh / 2f
    PlatePill("Save image", rect.x(pc.btnX1) - bw / 2f, btnTop, bwDp, bhDp, textSp, pc.btnStroke, cfg, serif, !busy) {
        busy = true
        scope.launch {
            val bmp = capture()
            val ok = bmp != null && withContext(Dispatchers.IO) { RecapPrint.save(context, bmp, d.stamp) }
            busy = false
            state.toast(if (ok) "Saved to Pictures › Ondelune" else "The picture could not be saved")
        }
    }
    PlatePill("Share", rect.x(pc.btnX2) - bw / 2f, btnTop, bwDp, bhDp, textSp, pc.btnStroke, cfg, serif, !busy) {
        shareOpen = true
    }
    RecapShareSheet(
        open = shareOpen,
        onDismiss = { shareOpen = false },
        state = state,
        d = d,
        capture = { capture() },
    )
}

/** An outlined gold pill: 1.5 dp gold stroke, transparent fill, cream serif text. */
@Composable
private fun PlatePill(
    text: String,
    x: Float,
    y: Float,
    w: androidx.compose.ui.unit.Dp,
    h: androidx.compose.ui.unit.Dp,
    textSize: androidx.compose.ui.unit.TextUnit,
    stroke: Float,
    cfg: PlateConfig,
    family: FontFamily,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(w, h)
            .clip(shape)
            .border(stroke.coerceIn(0.5f, 4f).dp, cfg.gold, shape)
            .tap { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (enabled) cfg.cream else cfg.cream.copy(alpha = 0.5f),
            fontFamily = family,
            fontSize = textSize,
            maxLines = 1,
        )
    }
}

/** GoldPressingPrint's plate branch: the square crop of the print plate around the record plus the label text. */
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
