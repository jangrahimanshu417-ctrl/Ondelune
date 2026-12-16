package com.ondelune.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.ondelune.player.skin.SkinSpec
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * v2.0: one photographed tonearm (cut from the approved concepts), with the two points it is placed by: the
 * foot of its pivot post ([bx], [by]) and the stylus tip ([tx], [ty]), in the picture's own pixels.
 */
class ArmPicture(val asset: String, val bx: Float, val by: Float, val tx: Float, val ty: Float)

/** v2.0: an arm design in one metal: a low front view (rooms seen across the table) and a view from above (tabletop). */
class ArmDesign(val front: ArmPicture, val top: ArmPicture)

/**
 * v2.0 photographed arms. Signature rooms (with an evening) get the Jeweller's J-arm in gold; Classic rooms the
 * Heritage S-arm in gold, or aged brass where the room's metal is brass. Rooms in steel or chrome keep the
 * code-drawn arm. Pictures are decoded once, on first use, from the app's assets; a picture that cannot be read
 * leaves the code-drawn arm in place.
 */
object ArmSprites {
    private val S_GOLD = ArmDesign(
        ArmPicture("arms/arm_s_gold.webp", 872.6f, 304.4f, 26.8f, 621.8f),
        ArmPicture("arms/arm_s_gold_top.webp", 870.1f, 118.3f, 6.0f, 197.7f),
    )
    private val S_BRASS = ArmDesign(
        ArmPicture("arms/arm_s_brass.webp", 872.6f, 304.4f, 26.8f, 621.8f),
        ArmPicture("arms/arm_s_brass_top.webp", 863.4f, 74.9f, 25.2f, 201.0f),
    )
    private val J_GOLD = ArmDesign(
        ArmPicture("arms/arm_j_gold.webp", 790.0f, 372.7f, 47.0f, 572.3f),
        ArmPicture("arms/arm_j_gold_top.webp", 837.0f, 87.2f, 26.6f, 151.4f),
    )

    @Volatile private var app: Context? = null
    private val bitmaps = HashMap<String, Bitmap?>()
    private val shadows = HashMap<String, Pair<Bitmap, Offset>?>()

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** v2.0 widget: always a photographed arm (the room's, else the gold S-arm). */
    fun forWidget(spec: SkinSpec): ArmDesign = forSpec(spec) ?: S_GOLD

    /** The photographed arm for a room, or null for the code-drawn one. */
    fun forSpec(spec: SkinSpec): ArmDesign? = when {
        spec.evening != null -> J_GOLD
        spec.arm.style == "brass" -> S_BRASS
        spec.arm.style == "gold" -> S_GOLD
        else -> null
    }

    @Synchronized
    fun bitmap(p: ArmPicture): Bitmap? {
        if (bitmaps.containsKey(p.asset)) return bitmaps[p.asset]
        val ctx = app
        val b = if (ctx == null) null else runCatching {
            ctx.assets.open(p.asset).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) }
        }.getOrNull()
        bitmaps[p.asset] = b
        return b
    }

    /** A soft shadow of the picture (its alpha, blurred), and where its top-left sits relative to the picture's. */
    @Synchronized
    fun shadow(p: ArmPicture): Pair<Bitmap, Offset>? {
        if (shadows.containsKey(p.asset)) return shadows[p.asset]
        val b = bitmap(p)
        val s = if (b == null) null else runCatching {
            val off = IntArray(2)
            val blur = Paint().apply { maskFilter = BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL) }
            b.extractAlpha(blur, off) to Offset(off[0].toFloat(), off[1].toFloat())
        }.getOrNull()
        shadows[p.asset] = s
        return s
    }
}

/** Reused per deck: the matrices and paints for drawing a photographed arm, so frames do not allocate. */
class ArmSpritePaints {
    val m = Matrix()
    val ms = Matrix()
    val vals = FloatArray(9)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val shadowPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }
}

/**
 * v2.0: draws a photographed arm on the deck: its pivot foot on the arm tower's top, its stylus on the groove at
 * [pos] (lifted by [lift]). Along the arm the picture is stretched to the solved length; across it, it keeps the
 * proportion it has at the outer groove, so the arm never thins as it swings. Returns false (nothing drawn) when
 * the picture is not available, so the caller draws the code arm instead.
 */
fun DrawScope.drawPhotoArm(geo: RoomGeo, pos: Float, lift: Float, design: ArmDesign, sp: ArmSpritePaints, swayX: Float = 0f): Boolean {
    val topDown = geo.platRy / max(geo.platRx, 1f) > 0.5f
    val pic = if (topDown) design.top else design.front
    val bmp = ArmSprites.bitmap(pic) ?: return false
    val solver = geo.arm
    val a = solver.angleAt(pos)
    val px = solver.px
    val py = solver.py
    val len = solver.length
    val liftH = lift * geo.armH * 0.24f
    val p0 = geo.project(px, py, geo.armH)
    val s = geo.project(px + len * cos(a), py + len * sin(a), liftH)
    val ao = solver.outer
    val sRef = geo.project(px + len * cos(ao), py + len * sin(ao), 0f)
    // Picture axes: along (pivot -> tip) and across.
    var usx = pic.tx - pic.bx
    var usy = pic.ty - pic.by
    val ls = hypot(usx, usy).coerceAtLeast(1f)
    usx /= ls
    usy /= ls
    val nsx = -usy
    val nsy = usx
    // Screen axes.
    var udx = s.x - p0.x
    var udy = s.y - p0.y
    val ld = hypot(udx, udy).coerceAtLeast(1f)
    udx /= ld
    udy /= ld
    val ndx = -udy
    val ndy = udx
    val along = ld / ls
    // 2.0.3: a room whose arm plays the near half is sized to the arm's longest look (it only ever foreshortens).
    val across = if (geo.spec.armFront) geo.armReach / ls else hypot(sRef.x - p0.x, sRef.y - p0.y) / ls
    // M = [ud*along, nd*across] * [us; ns]
    val m00 = udx * along * usx + ndx * across * nsx
    val m01 = udx * along * usy + ndx * across * nsy
    val m10 = udy * along * usx + ndy * across * nsx
    val m11 = udy * along * usy + ndy * across * nsy
    val tx = p0.x + swayX - (m00 * pic.bx + m01 * pic.by)
    val ty = p0.y - (m10 * pic.bx + m11 * pic.by)
    val v = sp.vals
    v[0] = m00; v[1] = m01; v[2] = tx
    v[3] = m10; v[4] = m11; v[5] = ty
    v[6] = 0f; v[7] = 0f; v[8] = 1f
    sp.m.setValues(v)
    drawIntoCanvas { c ->
        val nc = c.nativeCanvas
        // The arm's soft shadow, cast down and to the right onto the record.
        ArmSprites.shadow(pic)?.let { (sb, off) ->
            sp.ms.set(sp.m)
            sp.ms.preTranslate(off.x, off.y)
            sp.ms.postTranslate(geo.armH * 0.25f, geo.armH * 0.55f * (1f - 0.4f * lift))
            sp.shadowPaint.alpha = (255f * 0.30f * (1f - 0.6f * lift)).toInt().coerceIn(0, 255)
            nc.drawBitmap(sb, sp.ms, sp.shadowPaint)
        }
        nc.drawBitmap(bmp, sp.m, sp.paint)
    }
    return true
}
