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

/**
 * 2.0.5: a side view of an arm laid out straight, drawn as a ribbon that follows the arm's path in the record's
 * plane. [line] is the tube's centre across the picture (picture pixels, positive toward the picture's +normal)
 * sampled every [lineStep] pixels along the pivot-to-stylus axis, starting [lineStart] pixels from the pivot.
 */
class ArmSide(val pic: ArmPicture, val lineStart: Float, val lineStep: Float, val line: FloatArray) {
    fun centre(u: Float): Float {
        val f = ((u - lineStart) / lineStep).coerceIn(0f, (line.size - 1).toFloat())
        val i = f.toInt().coerceAtMost(line.size - 2)
        val t = f - i
        return line[i] + (line[i + 1] - line[i]) * t
    }
}

/**
 * v2.0: an arm design in one metal: a low front view (rooms seen across the table) and a view from above
 * (tabletop). 2.0.5: [side], when present, is used by rooms that play across the near half (armFront).
 */
class ArmDesign(val front: ArmPicture, val top: ArmPicture, val side: ArmSide? = null)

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
        ArmSide(
            ArmPicture("arms/arm_s_gold_side.webp", 870.1f, 118.3f, 6.0f, 197.7f),
            -270.0f,
            20.6862f,
            floatArrayOf(
                -13.6f, -13.6f, -13.6f, -13.6f, -13.8f, -13.1f, -11.7f, -10.1f, -7.9f, -3.4f,
                1.3f, 3.6f, 7.5f, 9.5f, 10.0f, 8.3f, 5.6f, 4.7f, 1.2f, -2.4f,
                -5.7f, -10.6f, -15.9f, -21.4f, -27.0f, -32.2f, -36.7f, -40.4f, -42.9f, -44.0f,
                -43.8f, -42.2f, -39.2f, -35.0f, -29.6f, -23.1f, -15.8f, -8.0f, 0.1f, 8.2f,
                15.8f, 22.3f, 28.1f, 33.2f, 37.4f, 40.8f, 43.4f, 42.5f, 43.4f, 43.8f,
                43.4f, 41.5f, 36.2f, 30.8f, 24.1f, 16.4f,
            ),
        ),
    )
    private val S_BRASS = ArmDesign(
        ArmPicture("arms/arm_s_brass.webp", 872.6f, 304.4f, 26.8f, 621.8f),
        ArmPicture("arms/arm_s_brass_top.webp", 863.4f, 74.9f, 25.2f, 201.0f),
        ArmSide(
            ArmPicture("arms/arm_s_brass_side.webp", 863.4f, 74.9f, 25.2f, 201.0f),
            -270.0f,
            20.3206f,
            floatArrayOf(
                -28.3f, -28.3f, -28.3f, -28.3f, -27.4f, -25.7f, -24.3f, -21.2f, -15.1f, -9.0f,
                -5.4f, -2.4f, -0.0f, 2.7f, 2.7f, 1.9f, 4.7f, 7.6f, 11.3f, 13.1f,
                12.7f, 10.9f, 6.5f, 0.4f, -7.0f, -14.6f, -22.0f, -28.4f, -33.2f, -36.3f,
                -37.2f, -36.0f, -32.6f, -27.3f, -20.4f, -12.2f, -3.4f, 5.7f, 14.6f, 22.9f,
                30.6f, 37.4f, 43.1f, 48.4f, 53.1f, 57.7f, 60.1f, 62.3f, 65.2f, 67.0f,
                67.4f, 65.6f, 63.2f, 60.0f, 55.3f, 50.8f,
            ),
        ),
    )
    private val J_GOLD = ArmDesign(
        ArmPicture("arms/arm_j_gold.webp", 790.0f, 372.7f, 47.0f, 572.3f),
        ArmPicture("arms/arm_j_gold_top.webp", 837.0f, 87.2f, 26.6f, 151.4f),
        ArmSide(
            ArmPicture("arms/arm_j_gold_side.webp", 837.0f, 87.2f, 26.6f, 151.4f),
            -270.0f,
            19.6898f,
            floatArrayOf(
        -8.1f, -8.1f, -8.1f, -8.1f, -7.7f, -6.8f, -5.8f, -5.0f, -3.0f, -1.0f,
        3.3f, 5.5f, 7.2f, 9.6f, 11.7f, 13.2f, 14.4f, 14.5f, 16.3f, 17.6f,
        18.5f, 18.4f, 17.1f, 15.0f, 12.1f, 8.8f, 5.4f, 2.2f, -0.4f, -2.0f,
        -2.5f, -1.8f, 0.0f, 2.9f, 6.5f, 10.6f, 14.9f, 19.2f, 23.6f, 27.5f,
        30.9f, 33.9f, 37.0f, 40.1f, 42.9f, 44.8f, 46.6f, 49.9f, 52.9f, 53.3f,
        53.1f, 53.0f, 54.0f, 54.5f, 52.4f, 52.9f,
            ),
        ),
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

    // v2.3.0 R6: decode outside the lock so a background prewarm never makes the draw path wait on it; a picture
    // not yet cached is decoded right here as before, and whichever decode lands first is the one kept.
    fun bitmap(p: ArmPicture): Bitmap? {
        synchronized(this) { if (bitmaps.containsKey(p.asset)) return bitmaps[p.asset] }
        val ctx = app
        val b = if (ctx == null) null else runCatching {
            ctx.assets.open(p.asset).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) }
        }.getOrNull()
        return synchronized(this) {
            if (bitmaps.containsKey(p.asset)) bitmaps[p.asset] else {
                bitmaps[p.asset] = b
                b
            }
        }
    }

    /** A soft shadow of the picture (its alpha, blurred), and where its top-left sits relative to the picture's. */
    // v2.3.0 R6: same lock pattern as [bitmap]: blur outside the lock, first result kept.
    fun shadow(p: ArmPicture): Pair<Bitmap, Offset>? {
        synchronized(this) { if (shadows.containsKey(p.asset)) return shadows[p.asset] }
        val b = bitmap(p)
        val s = if (b == null) null else runCatching {
            val off = IntArray(2)
            val blur = Paint().apply { maskFilter = BlurMaskFilter(14f, BlurMaskFilter.Blur.NORMAL) }
            b.extractAlpha(blur, off) to Offset(off[0].toFloat(), off[1].toFloat())
        }.getOrNull()
        return synchronized(this) {
            if (shadows.containsKey(p.asset)) shadows[p.asset] else {
                shadows[p.asset] = s
                s
            }
        }
    }

    /**
     * v2.3.0 R6: decodes the room's arm pictures and their shadows ahead of the first swing, so the first move does
     * not stutter. Blocking; call it off the main thread. Pictures already cached are skipped.
     */
    fun prewarm(spec: SkinSpec) {
        val design = forSpec(spec) ?: return
        val pics = ArrayList<ArmPicture>(3)
        val side = design.side
        // v2.3.0 R6 review: armFront lives on UnfoldedSpec (per room plate), not SkinSpec; warm the side view whenever present.
        if (side != null) pics += side.pic
        pics += design.front
        pics += design.top
        for (p in pics) runCatching { shadow(p) }
    }
}

/** Reused per deck: the matrices and paints for drawing a photographed arm, so frames do not allocate. */
class ArmSpritePaints {
    val m = Matrix()
    val ms = Matrix()
    val vals = FloatArray(9)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val shadowPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }

    /** 2.0.5: the ribbon arm's mesh (see [drawSideArm]). */
    val mesh = FloatArray((SIDE_MESH_W + 1) * (SIDE_MESH_H + 1) * 2)
    val tmp = FloatArray(2)

    // 2.15.0: what [mesh] was last built for; the arm is still for most of playback, so an unchanged arm reuses it.
    private var meshGeo: RoomGeo? = null
    private var meshSide: ArmSide? = null
    private var meshBmp: Bitmap? = null
    private var meshPos = Float.NaN
    private var meshLift = Float.NaN
    private var meshSway = Float.NaN

    internal fun meshValid(geo: RoomGeo, side: ArmSide, bmp: Bitmap, pos: Float, lift: Float, swayX: Float): Boolean =
        meshGeo === geo && meshSide === side && meshBmp === bmp && meshPos == pos && meshLift == lift && meshSway == swayX

    internal fun meshBuilt(geo: RoomGeo, side: ArmSide, bmp: Bitmap, pos: Float, lift: Float, swayX: Float) {
        meshGeo = geo
        meshSide = side
        meshBmp = bmp
        meshPos = pos
        meshLift = lift
        meshSway = swayX
    }
}

const val SIDE_MESH_W = 64
const val SIDE_MESH_H = 8
private const val SIDE_THICK = 0.85f

/**
 * v2.0: draws a photographed arm on the deck: its pivot foot on the arm tower's top, its stylus on the groove at
 * [pos] (lifted by [lift]). Along the arm the picture is stretched to the solved length; across it, it keeps the
 * proportion it has at the outer groove, so the arm never thins as it swings. Returns false (nothing drawn) when
 * the picture is not available, so the caller draws the code arm instead.
 */
fun DrawScope.drawPhotoArm(geo: RoomGeo, pos: Float, lift: Float, design: ArmDesign, sp: ArmSpritePaints, swayX: Float = 0f): Boolean {
    val side = design.side
    if (geo.spec.armFront && side != null && drawSideArm(geo, pos, lift, side, sp, swayX)) return true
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

/**
 * 2.0.5: draws the arm like a real one turning in 3D. The tube's centre line is laid in the record's plane, turned
 * to the arm's angle and seen through the room's perspective, so it foreshortens and its bends flatten as a real arm's
 * do; the tube keeps its true thickness across the line of sight, as a round tube does. The pivot stays on the
 * tower's top and the stylus on the groove. Returns false when the picture is not available.
 */
fun DrawScope.drawSideArm(geo: RoomGeo, pos: Float, lift: Float, side: ArmSide, sp: ArmSpritePaints, swayX: Float): Boolean {
    val pic = side.pic
    val bmp = ArmSprites.bitmap(pic) ?: return false
    val solver = geo.arm
    val a = solver.angleAt(pos)
    val px = solver.px
    val py = solver.py
    val len = solver.length
    var usx = pic.tx - pic.bx
    var usy = pic.ty - pic.by
    val ls = hypot(usx, usy).coerceAtLeast(1f)
    usx /= ls
    usy /= ls
    val nsx = -usy
    val nsy = usx
    val k = len / ls // record radii per picture pixel
    val dx = cos(a)
    val dy = sin(a)
    val nx = -dy
    val ny = dx
    val armH = geo.armH
    val liftH = lift * armH * 0.24f
    val kx = k * geo.platRx * SIDE_THICK // screen pixels per picture pixel across the tube
    // The centre line at u (picture pixels from the pivot along the arm), on screen.
    fun cx(u: Float): Float = geo.center.x + (px + k * (u * dx + side.centre(u) * nx)) * geo.platRx
    fun cy(u: Float): Float {
        val t = (u / ls).coerceIn(0f, 1f)
        return geo.center.y + (py + k * (u * dy + side.centre(u) * ny)) * geo.platRy - (armH + (liftH - armH) * t)
    }
    // A picture point (u along the arm, w across it) on screen, before pinning: its spot on the centre line, moved
    // across the tube's on-screen direction by its true-scale distance from the centre.
    val tmp = sp.tmp
    fun ribbon(u: Float, w: Float) {
        val tx = cx(u + 4f) - cx(u - 4f)
        val ty = cy(u + 4f) - cy(u - 4f)
        val tl = hypot(tx, ty).coerceAtLeast(0.001f)
        val off = (w - side.centre(u)) * kx
        tmp[0] = cx(u) - ty / tl * off
        tmp[1] = cy(u) + tx / tl * off
    }
    // Pins: the pivot must sit on the tower's top and the stylus on the groove; the difference is shared out
    // along the arm.
    val p0 = geo.project(px, py, armH)
    val st = geo.project(px + len * dx, py + len * dy, liftH)
    val v = sp.mesh
    // 2.15.0: the 65x9 mesh depends only on these inputs; rebuild it only when one changes.
    if (!sp.meshValid(geo, side, bmp, pos, lift, swayX)) {
    ribbon(0f, 0f)
    val ox0 = p0.x - tmp[0]
    val oy0 = p0.y - tmp[1]
    ribbon(ls, 0f)
    val oxt = st.x - tmp[0]
    val oyt = st.y - tmp[1]
    var idx = 0
    for (j in 0..SIDE_MESH_H) {
        val qy = bmp.height * j / SIDE_MESH_H.toFloat()
        for (i in 0..SIDE_MESH_W) {
            val qx = bmp.width * i / SIDE_MESH_W.toFloat()
            val u = (qx - pic.bx) * usx + (qy - pic.by) * usy
            val w = (qx - pic.bx) * nsx + (qy - pic.by) * nsy
            ribbon(u, w)
            val f = (u / ls).coerceIn(0f, 1f)
            v[idx] = tmp[0] + ox0 * (1f - f) + oxt * f + swayX
            v[idx + 1] = tmp[1] + oy0 * (1f - f) + oyt * f
            idx += 2
        }
    }
    sp.meshBuilt(geo, side, bmp, pos, lift, swayX)
    }
    // The shadow: the arm's soft shadow on the record, placed along the pivot-to-stylus line.
    var udx = st.x - p0.x
    var udy = st.y - p0.y
    val ld = hypot(udx, udy).coerceAtLeast(1f)
    udx /= ld
    udy /= ld
    val ndx = -udy
    val ndy = udx
    val along = ld / ls
    val m00 = udx * along * usx + ndx * kx * nsx
    val m01 = udx * along * usy + ndx * kx * nsy
    val m10 = udy * along * usx + ndy * kx * nsx
    val m11 = udy * along * usy + ndy * kx * nsy
    val vals = sp.vals
    vals[0] = m00; vals[1] = m01; vals[2] = p0.x + swayX - (m00 * pic.bx + m01 * pic.by)
    vals[3] = m10; vals[4] = m11; vals[5] = p0.y - (m10 * pic.bx + m11 * pic.by)
    vals[6] = 0f; vals[7] = 0f; vals[8] = 1f
    sp.m.setValues(vals)
    drawIntoCanvas { c ->
        val nc = c.nativeCanvas
        ArmSprites.shadow(pic)?.let { (sb, off) ->
            sp.ms.set(sp.m)
            sp.ms.preTranslate(off.x, off.y)
            sp.ms.postTranslate(armH * 0.25f, armH * 0.55f * (1f - 0.4f * lift))
            sp.shadowPaint.alpha = (255f * 0.26f * (1f - 0.6f * lift)).toInt().coerceIn(0, 255)
            nc.drawBitmap(sb, sp.ms, sp.shadowPaint)
        }
        nc.drawBitmapMesh(bmp, SIDE_MESH_W, SIDE_MESH_H, v, 0, null, 0, sp.paint)
    }
    return true
}
