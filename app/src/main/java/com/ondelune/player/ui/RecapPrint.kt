package com.ondelune.player.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * v0.9 B: the Ondelune Year's final card, a framed print (1080 × 1350): drawn once with Android's canvas, shown
 * in the last scene, saved to Pictures/Ondelune and shared as a PNG through Ondelune's FileProvider.
 */
object RecapPrint {
    const val W = 1080
    const val H = 1350

    private val GOLD = 0xFFD9B26A.toInt()
    private val GOLD_BRIGHT = 0xFFF0D59A.toInt()
    private val IVORY = 0xFFF2E8D5.toInt()
    private val IVORY_DIM = 0xB3F2E8D5.toInt()

    class Fonts(val display: Typeface, val italic: Typeface, val body: Typeface, val hand: Typeface)

    fun render(d: RecapData, cover: Bitmap?, f: Fonts): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val w = W.toFloat()
        val h = H.toFloat()

        // Velvet, a lamp's pool from the top left, a vignette.
        p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF17110E.toInt(), 0xFF060407.toInt(), Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * 0.22f, h * 0.05f, h * 0.8f, 0x33F0C878, 0x00F0C878, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w / 2f, h / 2f, h * 0.75f, intArrayOf(0x00000000, 0x00000000, 0x99000000.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, p)
        p.shader = null

        // The frame: a brass rule and a hairline inside it.
        p.style = Paint.Style.STROKE
        p.color = GOLD
        p.strokeWidth = 3f
        cv.drawRect(36f, 36f, w - 36f, h - 36f, p)
        p.strokeWidth = 1.2f
        p.color = 0x99D9B26A.toInt()
        cv.drawRect(50f, 50f, w - 50f, h - 50f, p)
        p.style = Paint.Style.FILL

        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        text.textAlign = Paint.Align.CENTER

        // Heading.
        caps(cv, text, "THE ONDELUNE YEAR", w / 2f, 128f, 26f, f.body, GOLD, 0.42f)
        text.typeface = f.italic
        text.textSize = 44f
        text.letterSpacing = 0.02f
        text.color = IVORY
        cv.drawText(fit("Pressed for ${d.name} · ${d.stamp}", text, w - 180f), w / 2f, 194f, text)

        // The top album: its sleeve, with the record peeking out to the right.
        val side = 340f
        val sx = w / 2f - side / 2f - 60f
        val sy = 240f
        val rc = sx + side * 0.86f
        val ry = sy + side / 2f
        val rr = side * 0.47f
        p.color = 0xFF0C0C0E.toInt()
        cv.drawCircle(rc, ry, rr, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f
        var g = 0.40f
        while (g < 0.97f) {
            p.color = if (((g * 100).toInt() % 3) == 0) 0x24FFFFFF else 0x12FFFFFF
            cv.drawCircle(rc, ry, rr * g, p)
            g += 0.025f
        }
        p.style = Paint.Style.FILL
        p.color = GOLD
        cv.drawCircle(rc, ry, rr * 0.30f, p)
        p.color = 0xFF2A1C08.toInt()
        cv.drawCircle(rc, ry, rr * 0.03f, p)
        p.color = 0x66000000
        cv.drawRect(sx + 8f, sy + 12f, sx + side + 8f, sy + side + 12f, p)
        if (cover != null && !cover.isRecycled) {
            val s = minOf(cover.width, cover.height)
            val src = Rect((cover.width - s) / 2, (cover.height - s) / 2, (cover.width - s) / 2 + s, (cover.height - s) / 2 + s)
            cv.drawBitmap(cover, src, RectF(sx, sy, sx + side, sy + side), p)
        } else {
            p.shader = LinearGradient(sx, sy, sx + side, sy + side, 0xFF3A2A1C.toInt(), 0xFF120C08.toInt(), Shader.TileMode.CLAMP)
            cv.drawRect(sx, sy, sx + side, sy + side, p)
            p.shader = null
            p.style = Paint.Style.STROKE
            p.color = 0x55D9B26A
            p.strokeWidth = 2f
            cv.drawCircle(sx + side / 2f, sy + side / 2f, side * 0.3f, p)
            p.style = Paint.Style.FILL
        }
        p.style = Paint.Style.STROKE
        p.color = 0x44FFFFFF
        p.strokeWidth = 1.5f
        cv.drawRect(sx, sy, sx + side, sy + side, p)
        p.style = Paint.Style.FILL

        // Hours, in gold ink.
        val (num, unit) = hoursText(d.totalMs)
        text.typeface = f.hand
        text.textSize = 150f
        text.letterSpacing = 0f
        text.color = GOLD_BRIGHT
        cv.drawText(num, w / 2f, 770f, text)
        text.typeface = f.italic
        text.textSize = 34f
        text.color = IVORY_DIM
        cv.drawText(unit, w / 2f, 818f, text)

        // Two columns: the record and the artist.
        val colL = w * 0.29f
        val colR = w * 0.71f
        caps(cv, text, "RECORD " + d.period.ofWhat.uppercase(), colL, 890f, 18f, f.body, GOLD, 0.3f)
        caps(cv, text, "ARTIST " + d.period.ofWhat.uppercase(), colR, 890f, 18f, f.body, GOLD, 0.3f)
        text.typeface = f.display
        text.textSize = 36f
        text.letterSpacing = 0f
        text.color = IVORY
        cv.drawText(fit(d.topAlbum?.title ?: "—", text, w * 0.38f), colL, 938f, text)
        cv.drawText(fit(d.artist?.name ?: "—", text, w * 0.38f), colR, 938f, text)
        text.typeface = f.italic
        text.textSize = 26f
        text.color = IVORY_DIM
        cv.drawText(fit(d.topAlbum?.let { "${it.artist} · ${it.plays} plays" } ?: "", text, w * 0.38f), colL, 976f, text)
        cv.drawText(fit(d.artist?.let { "${it.plays} plays" } ?: "", text, w * 0.38f), colR, 976f, text)

        // Your five.
        caps(cv, text, "YOUR FIVE", w / 2f, 1040f, 18f, f.body, GOLD, 0.42f)
        text.typeface = f.display
        text.textSize = 28f
        text.color = IVORY
        var y = 1082f
        d.songs.take(5).forEachIndexed { i, s ->
            cv.drawText(fit("${i + 1}.  ${s.title} — ${s.artist}", text, w - 200f), w / 2f, y, text)
            y += 36f
        }

        // The hour, and the discoveries.
        text.typeface = f.italic
        text.textSize = 28f
        text.color = GOLD
        val found = if (d.discoveryCount > 0) " · ${d.discoveryCount} new " + (if (d.discoveryCount == 1) "record" else "records") else ""
        cv.drawText(fit(listenerLine(d.peakHour) + found, text, w - 200f), w / 2f, 1284f, text)
        caps(cv, text, "ONDELUNE · MUSIC BY MOONLIGHT", w / 2f, h - 64f, 15f, f.body, 0x99D9B26A.toInt(), 0.36f)
        return bmp
    }

    private fun caps(cv: Canvas, t: Paint, s: String, x: Float, y: Float, size: Float, tf: Typeface, color: Int, spacing: Float) {
        t.typeface = tf
        t.textSize = size
        t.letterSpacing = spacing
        t.color = color
        cv.drawText(s, x, y, t)
    }

    /** [s] cut with an ellipsis to [maxW]. */
    private fun fit(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var n = s.length
        while (n > 1 && p.measureText(s, 0, n) + p.measureText("…") > maxW) n--
        return s.substring(0, n).trimEnd() + "…"
    }

    /** Saves the print to Pictures/Ondelune (no permission needed for the app's own pictures). */
    fun save(context: Context, bmp: Bitmap, stamp: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val safe = stamp.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "year" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ondelune-year-$safe-${System.currentTimeMillis() / 1000L}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Ondelune")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        val ok = resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
        if (!ok) resolver.delete(uri, null, null)
        ok
    }.getOrDefault(false)

    /** Writes the print for the share sheet (cache/recap, through Ondelune's FileProvider); call off the main thread. */
    fun shareUri(context: Context, bmp: Bitmap): Uri? = runCatching {
        val dir = File(context.cacheDir, "recap").apply { mkdirs() }
        val file = File(dir, "ondelune-year.png")
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }.getOrNull()

    /** Opens the share sheet for a print written by [shareUri]. */
    fun startShare(context: Context, uri: Uri) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(send, "Share your Ondelune Year").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }
    }
}
