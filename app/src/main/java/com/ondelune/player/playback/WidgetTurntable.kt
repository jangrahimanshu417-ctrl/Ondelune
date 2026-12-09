package com.ondelune.player.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.SizeF
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import com.ondelune.player.MainActivity
import com.ondelune.player.Prefs
import com.ondelune.player.R
import com.ondelune.player.library.ArtCache
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.SkinStore
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * "Ondelune · Turntable" (v0.7): a small living turntable on the home screen. One provider with a responsive
 * RemoteViews (4×2: sleeve and record on the left, text and three engraved buttons on the right; 2×2: the
 * record and sleeve with a single play/pause).
 *
 * The record spins while playing: a ViewFlipper (allowed in RemoteViews) of 12 frames rendered once per album
 * and skin on a background thread, 30° apart, flipping every 110 ms. Paused, the layout without the flipper is
 * used, so nothing turns. There are no periodic updates; the playback service updates it on track changes and on
 * play/pause. Images are served as small PNGs by [CarArtProvider] ("widget" kind), never parcelled as bitmaps.
 */
class WidgetTurntable : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        // Added, resized or the launcher restarted: redraw from what was last shown.
        WidgetState.push(context.applicationContext, null)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: android.os.Bundle) {
        WidgetState.push(context.applicationContext, null)
    }

    companion object {
        const val ACTION_PREV = "com.ondelune.player.widget.PREV"
        const val ACTION_PLAY = "com.ondelune.player.widget.PLAY"
        const val ACTION_NEXT = "com.ondelune.player.widget.NEXT"
    }
}

/** The widget's buttons (not exported: only Ondelune's own PendingIntents reach it). */
class WidgetCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val service = PlaybackService.current
        if (service == null) {
            // The service is gone: show the idle widget, whose buttons open the app.
            WidgetState.push(context.applicationContext, null)
            return
        }
        service.widgetCommand(action)
    }
}

/** What the widget shows. */
class WidgetNow(
    val title: String,
    val artist: String,
    val albumId: Long?,
    val playing: Boolean,
)

/** Builds and pushes the widget; all rendering happens on one background thread. */
object WidgetState {
    private const val FRAMES = 12
    private const val FRAME_PX = 300
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ondelune-widget").apply { priority = Thread.MIN_PRIORITY } }

    @Volatile private var last: WidgetNow? = null

    private val frameIds = intArrayOf(
        R.id.widget_f0, R.id.widget_f1, R.id.widget_f2, R.id.widget_f3, R.id.widget_f4, R.id.widget_f5,
        R.id.widget_f6, R.id.widget_f7, R.id.widget_f8, R.id.widget_f9, R.id.widget_f10, R.id.widget_f11,
    )

    private fun ids(context: Context): IntArray {
        val m = AppWidgetManager.getInstance(context) ?: return IntArray(0)
        return runCatching { m.getAppWidgetIds(ComponentName(context, WidgetTurntable::class.java)) }.getOrNull() ?: IntArray(0)
    }

    /** From the playback service ([now]) or the provider (null: redraw the last state). Cheap when no widget is placed. */
    fun push(context: Context, now: WidgetNow?) {
        if (now != null) {
            last = now
            saveLast(context, now)
        }
        if (ids(context).isEmpty()) return
        val show = now ?: last ?: loadLast(context)
        worker.execute { runCatching { render(context, show) } }
    }

    private fun saveLast(context: Context, n: WidgetNow) {
        context.getSharedPreferences("ondelune_widget", Context.MODE_PRIVATE).edit()
            .putString("title", n.title).putString("artist", n.artist).putLong("album", n.albumId ?: -1L).apply()
    }

    private fun loadLast(context: Context): WidgetNow {
        val sp = context.getSharedPreferences("ondelune_widget", Context.MODE_PRIVATE)
        val album = sp.getLong("album", -1L)
        return WidgetNow(
            title = sp.getString("title", null) ?: "Ondelune",
            artist = sp.getString("artist", null) ?: "Drop the needle",
            albumId = album.takeIf { it >= 0L },
            playing = false,
        )
    }

    // ------------------------------------------------------------------ RemoteViews

    private fun render(context: Context, n: WidgetNow) {
        val ids = ids(context)
        if (ids.isEmpty()) return
        val alive = PlaybackService.current != null
        val playing = n.playing && alive
        val skinId = Prefs.skinId
        val pal = runCatching { SkinStore.loadSpec(context, skinId).palette }.getOrElse { Palette() }
        // ASCII only: the names must pass CarArt.WIDGET_NAME ([a-z0-9_-]) or the provider refuses them.
        val skinKey = skinId.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(20).ifEmpty { "skin" }
        val key = "${n.albumId ?: -1L}_$skinKey"
        val frames = ensureFrames(context, key, n.albumId, pal)
        val bg = ensureBackground(context, skinKey, pal)

        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun command(action: String, code: Int): PendingIntent =
            if (!alive) {
                open
            } else {
                PendingIntent.getBroadcast(
                    context, code,
                    Intent(context, WidgetCommandReceiver::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }

        fun build(layout: Int, wide: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, layout)
            if (bg != null) v.setImageViewUri(R.id.widget_bg, bg)
            frames?.sleeve?.let { v.setImageViewUri(R.id.widget_sleeve, it) }
            if (playing) {
                frames?.frames?.forEachIndexed { i, u -> v.setImageViewUri(frameIds[i], u) }
            } else {
                frames?.frames?.firstOrNull()?.let { v.setImageViewUri(R.id.widget_record, it) }
            }
            v.setOnClickPendingIntent(R.id.widget_sleeve, open)
            v.setOnClickPendingIntent(R.id.widget_bg, open)
            v.setImageViewResource(R.id.widget_play, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            v.setContentDescription(R.id.widget_play, if (playing) "Pause" else "Play")
            v.setOnClickPendingIntent(R.id.widget_play, command(WidgetTurntable.ACTION_PLAY, 2))
            if (wide) {
                v.setTextViewText(R.id.widget_title, n.title)
                v.setTextViewText(R.id.widget_artist, n.artist)
                v.setTextColor(R.id.widget_title, pal.text.toArgb())
                v.setTextColor(R.id.widget_artist, pal.textDim.toArgb())
                v.setOnClickPendingIntent(R.id.widget_prev, command(WidgetTurntable.ACTION_PREV, 1))
                v.setOnClickPendingIntent(R.id.widget_next, command(WidgetTurntable.ACTION_NEXT, 3))
            }
            v.setContentDescription(R.id.widget_sleeve, "${n.title}, ${n.artist}. Open Ondelune")
            return v
        }

        val wide = build(if (playing) R.layout.widget_turntable_wide_playing else R.layout.widget_turntable_wide, true)
        val small = build(if (playing) R.layout.widget_turntable_small_playing else R.layout.widget_turntable_small, false)
        val views = RemoteViews(mapOf(SizeF(110f, 110f) to small, SizeF(220f, 110f) to wide))
        val m = AppWidgetManager.getInstance(context) ?: return
        for (id in ids) runCatching { m.updateAppWidget(id, views) }
    }

    // ------------------------------------------------------------------ Images (files served by CarArtProvider)

    private class Frames(val frames: List<Uri>, val sleeve: Uri)

    private var cachedKey: String? = null
    private var cached: Frames? = null

    private fun dir(context: Context): File = File(context.cacheDir, CarArt.WIDGET_DIR).apply { mkdirs() }

    private fun uri(name: String): Uri = CarArt.widget(name)

    /** Twelve frames of the record (the album art on the label, 30° apart) and the sleeve, once per album and skin. */
    private fun ensureFrames(context: Context, key: String, albumId: Long?, pal: Palette): Frames? {
        if (key == cachedKey) cached?.let { return it }
        val d = dir(context)
        val names = List(FRAMES) { "f${it}_$key.png" }
        val sleeveName = "s_$key.png"
        val have = names.all { File(d, it).isFile } && File(d, sleeveName).isFile
        if (!have) {
            // Only one album's frames are kept.
            d.listFiles()?.forEach { f -> if (f.name.startsWith("f") || f.name.startsWith("s_")) f.delete() }
            val art = albumId?.let { runCatching { ArtCache.loadBitmap(context, it, null, FRAME_PX) }.getOrNull() }
            try {
                for (i in 0 until FRAMES) {
                    val bmp = recordFrame(art, i * 360f / FRAMES, pal)
                    save(bmp, File(d, names[i]))
                    bmp.recycle()
                }
                val sleeve = sleeve(art, pal)
                save(sleeve, File(d, sleeveName))
                sleeve.recycle()
            } catch (e: Exception) {
                return null
            } finally {
                art?.recycle()
            }
        }
        val f = Frames(names.map { uri(it) }, uri(sleeveName))
        cachedKey = key
        cached = f
        return f
    }

    private fun ensureBackground(context: Context, skin: String, pal: Palette): Uri? {
        val name = "bg_$skin.png"
        val f = File(dir(context), name)
        if (!f.isFile) {
            val ok = runCatching {
                val b = background(pal)
                save(b, f)
                b.recycle()
            }.isSuccess
            if (!ok) return null
        }
        return uri(name)
    }

    private fun save(bmp: Bitmap, f: File) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(f)) {
            tmp.copyTo(f, overwrite = true)
            tmp.delete()
        }
    }

    private fun recordFrame(art: Bitmap?, angle: Float, pal: Palette): Bitmap {
        val s = FRAME_PX
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = s / 2f
        val cy = s / 2f
        val r = s * 0.48f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(cx, cy, r, intArrayOf(0xFF1C1C1F.toInt(), 0xFF0E0E10.toInt(), 0xFF060607.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        for (i in 0 until 28) {
            val rr = r * (0.37f + 0.60f * i / 27f)
            p.strokeWidth = if (i % 9 == 4) 1.6f else 0.8f
            p.color = if (i % 3 == 0) 0x14FFFFFF else 0x09FFFFFF
            c.drawCircle(cx, cy, rr, p)
        }
        // The label turns with the record.
        val lr = r * 0.34f
        c.save()
        c.rotate(angle, cx, cy)
        val clip = Path()
        clip.addCircle(cx, cy, lr, Path.Direction.CW)
        c.clipPath(clip)
        if (art != null) {
            val side = minOf(art.width, art.height).toFloat()
            val shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val m = Matrix()
            val k = lr * 2f / side
            m.setTranslate(-(art.width - side) / 2f, -(art.height - side) / 2f)
            m.postScale(k, k)
            m.postTranslate(cx - lr, cy - lr)
            shader.setLocalMatrix(m)
            val ap = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            ap.shader = shader
            c.drawCircle(cx, cy, lr, ap)
        } else {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG)
            lp.color = pal.accent.toArgb()
            c.drawCircle(cx, cy, lr, lp)
            lp.style = Paint.Style.STROKE
            lp.strokeWidth = 1.5f
            lp.color = 0x66000000
            c.drawCircle(cx, cy, lr * 0.76f, lp)
            lp.style = Paint.Style.FILL
            c.drawCircle(cx, cy - lr * 0.62f, lr * 0.06f, lp)
        }
        c.restore()
        // The fixed sheen: it stays still while the label turns, so the record reads as spinning.
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        sheen.shader = android.graphics.SweepGradient(
            cx, cy,
            intArrayOf(0x00FFFFFF, 0x22FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1AFFFFFF, 0x00FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.04f, 0.09f, 0.5f, 0.54f, 0.59f, 1f),
        )
        val ring = Path()
        ring.fillType = Path.FillType.EVEN_ODD
        ring.addCircle(cx, cy, r * 0.985f, Path.Direction.CW)
        ring.addCircle(cx, cy, lr * 1.02f, Path.Direction.CW)
        c.save()
        c.rotate(-58f, cx, cy)
        c.drawPath(ring, sheen)
        c.restore()
        val rim = Paint(Paint.ANTI_ALIAS_FLAG)
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = 1.6f
        rim.color = 0x38FFFFFF
        c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), 200f, 140f, false, rim)
        val spindle = Paint(Paint.ANTI_ALIAS_FLAG)
        spindle.color = 0xFFE6E6EA.toInt()
        c.drawCircle(cx, cy, r * 0.025f, spindle)
        return bmp
    }

    private fun sleeve(art: Bitmap?, pal: Palette): Bitmap {
        val s = FRAME_PX
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(0f, 0f, s.toFloat(), s.toFloat())
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (art != null) {
            val side = minOf(art.width, art.height)
            val src = android.graphics.Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2)
            val path = Path()
            path.addRoundRect(rect, 6f, 6f, Path.Direction.CW)
            c.save()
            c.clipPath(path)
            c.drawBitmap(art, src, rect, p)
            c.restore()
        } else {
            p.shader = LinearGradient(0f, 0f, s.toFloat(), s.toFloat(), pal.accent.toArgb(), pal.background.toArgb(), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, 6f, 6f, p)
            p.shader = null
        }
        // Card-stock sheen and a fine edge.
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        sheen.shader = LinearGradient(0f, 0f, s * 0.7f, s.toFloat(), 0x22FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, 6f, 6f, sheen)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG)
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = 1.5f
        edge.color = 0x33FFFFFF
        c.drawRoundRect(RectF(0.75f, 0.75f, s - 0.75f, s - 0.75f), 6f, 6f, edge)
        return bmp
    }

    /** A small piece of the skin's material: its background with a soft light and a fine accent hairline. */
    private fun background(pal: Palette): Bitmap {
        val w = 480
        val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bgc = pal.background.toArgb()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), lighten(bgc, 1.25f), darken(bgc, 0.6f), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 28f, 28f, p)
        p.shader = RadialGradient(w * 0.3f, h * 0.2f, w * 0.7f, (pal.glow.toArgb() and 0x00FFFFFF) or 0x22000000, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 28f, 28f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.5f
        p.color = (pal.accent.toArgb() and 0x00FFFFFF) or 0x66000000
        c.drawRoundRect(RectF(5f, 5f, w - 5f, h - 5f), 24f, 24f, p)
        return bmp
    }

    private fun lighten(c: Int, f: Float): Int = scale(c, f)

    private fun darken(c: Int, f: Float): Int = scale(c, f)

    private fun scale(c: Int, f: Float): Int {
        val r = (((c shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((c shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((c and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
