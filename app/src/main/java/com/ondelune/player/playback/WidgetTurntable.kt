package com.ondelune.player.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ondelune.player.MainActivity
import com.ondelune.player.Prefs
import com.ondelune.player.R
import com.ondelune.player.library.ArtCache
import com.ondelune.player.skin.Palette
import com.ondelune.player.skin.SkinStore
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * v1.0.5 "Room Window": the widget is now a window into the listener's room (the room's own platter, lit as the
 * lamp is, with the record turning) under a smoked-glass strip; the description below is the original design.
 *
 * "Ondelune · Turntable" (v0.7): a small living turntable on the home screen. One provider with a responsive
 * RemoteViews (4×2: sleeve and record on the left, text and three engraved buttons on the right; 2×2: the
 * record and sleeve with a single play/pause).
 *
 * The record spins while playing: a ViewFlipper (allowed in RemoteViews) of 12 frames rendered once per album
 * and skin on a background thread, 30° apart, flipping every 110 ms. Paused, the layout without the flipper is
 * used, so nothing turns. There are no periodic updates; the playback service updates it on track changes and on
 * play/pause. Images are served as small PNGs by [CarArtProvider] ("widget" kind), never parcelled as bitmaps.
 *
 * v0.9.5 royal look: midnight-navy card with a gold hairline, serif title, small-caps gold artist, brass vector
 * buttons and a tiny crescent mark. Same provider, receiver and view ids, so placed widgets keep working.
 */
class WidgetTurntable : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        // Added, resized or the launcher restarted: redraw from what was last shown.
        WidgetState.push(context.applicationContext, null)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: android.os.Bundle) {
        // v2.3.0 R6: a resize changes the box size in the scene key, so this push redraws the frames at the new shape.
        WidgetState.push(context.applicationContext, null)
    }

    companion object {
        const val ACTION_PREV = "com.ondelune.player.widget.PREV"
        const val ACTION_PLAY = "com.ondelune.player.widget.PLAY"
        const val ACTION_NEXT = "com.ondelune.player.widget.NEXT"

        /** 2.16.0: a media-button Play aimed at the playback service (Media3 resumes the saved queue when nothing is loaded). */
        fun mediaPlayIntent(context: Context): Intent =
            Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(context, PlaybackService::class.java))
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
    }
}

/** The widget's buttons (not exported: only Ondelune's own PendingIntents reach it). */
class WidgetCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val service = PlaybackService.current
        if (service == null) {
            val app = context.applicationContext
            // 2.14.0: the process was killed with live buttons still on the home screen. Play starts the saved queue
            // through a controller (the session's resumption restores it); previous and next open the app.
            if (action == WidgetTurntable.ACTION_PLAY) {
                // 2.16.0: start the service with a media-button Play (its playback resumption restores the saved
                // queue); a widget click may start a media foreground service. The controller path is the fallback.
                // Only with a saved queue: a foreground start with nothing to resume never posts its notification (crash).
                val started = QueueMemory.hasSaved(app) &&
                    runCatching { app.startForegroundService(WidgetTurntable.mediaPlayIntent(app)) }.isSuccess
                if (!started) startFromWidget(app)
                return
            }
            runCatching {
                app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            // The service is gone: show the idle widget, whose buttons open the app.
            WidgetState.push(app, null)
            return
        }
        service.widgetCommand(action)
    }

    private fun startFromWidget(app: Context) {
        val pending = goAsync()
        val done = AtomicBoolean(false)
        var controller: MediaController? = null
        val future = runCatching {
            MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        }.getOrNull()
        val main = Handler(Looper.getMainLooper())
        fun finish(ok: Boolean) {
            if (!done.compareAndSet(false, true)) return
            runCatching {
                val c = controller
                if (c != null) {
                    c.release()
                } else if (future != null) {
                    MediaController.releaseFuture(future)
                }
                Unit
            }
            if (!ok) runCatching { WidgetState.push(app, null) }
            runCatching { pending.finish() }
        }
        if (future == null) {
            finish(false)
            return
        }
        main.postDelayed({ finish(false) }, 10_000L)
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                finish(false)
            } else {
                controller = c
                val started = runCatching {
                    c.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying) finish(true)
                        }
                    })
                    c.prepare()
                    c.play()
                }.isSuccess
                if (!started) finish(false) else if (c.isPlaying) finish(true)
            }
        }, app.mainExecutor)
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
        // v2.2.0 final2: a newer push supersedes a queued one, so fast skipping never renders a backlog of 24-frame sets.
        val gen = pushGen.incrementAndGet()
        worker.execute { if (gen == pushGen.get()) runCatching { render(context, show) } }
    }

    private val pushGen = java.util.concurrent.atomic.AtomicInteger(0)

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
        // v1.0.5 Room Window: the room's own platter with the record turning on it, lit as the lamp is.
        // 2.0: the room's night (the Suite, or the clock's or a held night) lights the window as in the app.
        val night = lampNight || runCatching { com.ondelune.player.ui.DayLight.nightMix > 0.5f }.getOrDefault(false)
        // 2.0 Royal Room Window: the song is set into the picture, so the frames follow the song too.
        val songKey = Integer.toHexString((n.title + "\u0001" + n.artist).hashCode())
        // v2.3.0 R6: frames are drawn at the widget's real box (px); the size is in the key so a resize redraws.
        val box = runCatching { boxPx(context, ids) }.getOrNull()
        val boxKey = box?.let { "${it.first}x${it.second}" } ?: "def"
        val key = "${n.albumId ?: -1L}_${skinKey}_${if (night) "n" else "d"}_${songKey}_$boxKey"
        val scenes = runCatching { royalScenes(context, key, n, skinId, night, pal, box) }.getOrNull()
            ?: runCatching { ensureScenes(context, "${n.albumId ?: -1L}_${skinKey}_${if (night) "n" else "d"}", n.albumId, skinId, night, pal) }.getOrNull()

        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // 2.16.0: with the service gone (reboot, launcher restart, after Prev/Next) Play starts the service and resumes the
        // saved queue instead of opening the app; Prev/Next still open it.
        val resume = PendingIntent.getForegroundService(
            context, 3, WidgetTurntable.mediaPlayIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val canResume = QueueMemory.hasSaved(context)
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
            val set = if (wide) scenes?.wide else scenes?.small
            if (playing) {
                set?.forEachIndexed { i, u -> if (i < frameIds.size) v.setImageViewUri(frameIds[i], u) }
                v.setOnClickPendingIntent(R.id.widget_flipper, open)
            } else {
                set?.firstOrNull()?.let { v.setImageViewUri(R.id.widget_record, it) }
                v.setOnClickPendingIntent(R.id.widget_record, open)
            }
            v.setOnClickPendingIntent(R.id.widget_bg, open)
            v.setImageViewResource(R.id.widget_play, if (playing) R.drawable.widget_brass_pause else R.drawable.widget_brass_play)
            v.setContentDescription(R.id.widget_play, if (playing) "Pause" else "Play")
            // 2.16.0: only with a saved queue: a foreground start with nothing to resume never shows its notification (crash).
            v.setOnClickPendingIntent(R.id.widget_play, if (alive) command(WidgetTurntable.ACTION_PLAY, 2) else if (canResume) resume else open)
            v.setTextViewText(R.id.widget_title, n.title)
            if (wide) {
                v.setTextViewText(R.id.widget_artist, n.artist)
                v.setOnClickPendingIntent(R.id.widget_prev, command(WidgetTurntable.ACTION_PREV, 1))
                v.setOnClickPendingIntent(R.id.widget_next, command(WidgetTurntable.ACTION_NEXT, 3))
            }
            v.setContentDescription(R.id.widget_bg, "${n.title}, ${n.artist}. Open Ondelune")
            return v
        }

        val wide = build(if (playing) R.layout.widget_turntable_wide_playing else R.layout.widget_turntable_wide, true)
        val small = build(if (playing) R.layout.widget_turntable_small_playing else R.layout.widget_turntable_small, false)
        val views = RemoteViews(mapOf(SizeF(110f, 110f) to small, SizeF(220f, 110f) to wide))
        val m = AppWidgetManager.getInstance(context) ?: return
        for (id in ids) runCatching { m.updateAppWidget(id, chooseBySize(m, id, views, small, wide)) }
    }

    /**
     * v0.9.5: the launcher's size list picks 4x2 or 2x2 by itself; a launcher that reports only min/max sizes
     * (or none) gets the layout chosen here from the widget's current width.
     */
    private fun chooseBySize(m: AppWidgetManager, id: Int, responsive: RemoteViews, small: RemoteViews, wide: RemoteViews): RemoteViews {
        val opts = runCatching { m.getAppWidgetOptions(id) }.getOrNull() ?: return responsive
        val sizes = runCatching { opts.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java) }.getOrNull()
        if (!sizes.isNullOrEmpty()) return responsive
        val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        if (w <= 0) return responsive
        return if (w >= 200) wide else small
    }

    // v2.3.0 R6: the widget's box in pixels from the launcher's options (portrait: min width x max height;
    // landscape: max width x min height), scaled down to stay under BOX_MAX_PX pixels (about 1.5 MB as ARGB_8888)
    // and BOX_MAX_SIDE per side; null when the options carry no size (the fixed 2:1 / square frames are used then).
    private const val BOX_MAX_PX = 380_000f
    private const val BOX_MAX_SIDE = 1400f

    private fun boxPx(context: Context, ids: IntArray): Pair<Int, Int>? {
        val m = AppWidgetManager.getInstance(context) ?: return null
        val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        for (id in ids) {
            val opts = runCatching { m.getAppWidgetOptions(id) }.getOrNull() ?: continue
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            val wDp = (if (landscape) maxW else minW).takeIf { it > 0 } ?: max(minW, maxW)
            val hDp = (if (landscape) minH else maxH).takeIf { it > 0 } ?: max(minH, maxH)
            if (wDp <= 0 || hDp <= 0) continue
            val w = wDp * density
            val h = hDp * density
            val sc = minOf(1f, kotlin.math.sqrt(BOX_MAX_PX / (w * h)), BOX_MAX_SIDE / max(w, h))
            return Pair(max(64, (w * sc).toInt()), max(64, (h * sc).toInt()))
        }
        return null
    }

    // ------------------------------------------------------------------ Images (files served by CarArtProvider)

    // ------------------------------------------------------------------ v1.0.5 Room Window

    /** The lamp's night in the app (Suite or Candlelit): the window shows the room's night plates. */
    @Volatile var lampNight: Boolean = false
        private set

    @Volatile private var lastSkin: String? = null

    /** From the app when the lamp or the room changes: redraws a placed widget (cheap when none is placed). */
    fun ambience(context: Context, night: Boolean, skinId: String) {
        val changed = night != lampNight || (lastSkin != null && lastSkin != skinId)
        lampNight = night
        lastSkin = skinId
        if (changed) push(context.applicationContext, null)
    }

    private class Scenes(val wide: List<Uri>, val small: List<Uri>)

    private var scenesKey: String? = null
    private var scenesCached: Scenes? = null

    // 2.15.0: true when every frame of the [key] set is still on disk
    private fun sceneFilesExist(context: Context, key: String): Boolean {
        val d = dir(context)
        return (0 until FRAMES).all { File(d, "w${it}_$key.png").isFile && File(d, "q${it}_$key.png").isFile }
    }

    private const val WIDE_W = 640
    private const val WIDE_H = 320
    private const val SMALL = 360

    /** Twelve turning frames of the room window, wide (2:1) and small (square), once per album, room and lamp. */
    private fun ensureScenes(context: Context, key: String, albumId: Long?, skinId: String, night: Boolean, pal: Palette): Scenes? {
        // 2.15.0: the system may clear cacheDir under storage pressure; reuse the cached set only if its files remain
        if (key == scenesKey) scenesCached?.let { if (sceneFilesExist(context, key)) return it }
        val d = dir(context)
        val wideNames = List(FRAMES) { "w${it}_$key.png" }
        val smallNames = List(FRAMES) { "q${it}_$key.png" }
        val have = (wideNames + smallNames).all { File(d, it).isFile }
        if (!have) {
            // Only one set is kept: the old record frames, sleeves and earlier windows go.
            d.listFiles()?.forEach { f ->
                val nm = f.name
                if (nm.startsWith("f") || nm.startsWith("s_") || nm.startsWith("w") || nm.startsWith("q")) f.delete()
            }
            val spec = SkinStore.loadSpec(context, skinId)
            val art = albumId?.let { runCatching { ArtCache.loadBitmap(context, it, null, FRAME_PX) }.getOrNull() }
            val vinyl = SkinStore.readCommon(context, "vinyl_topdown.png")?.let { b ->
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                runCatching { BitmapFactory.decodeByteArray(b, 0, b.size, o) }.getOrNull()
            }
            try {
                val u = spec.unfolded
                val widePlate = decodePlate(context, skinId, if (night) "night_unfolded.webp" else null, u.plate, 1400)
                    ?: return null
                val wideWin = window(widePlate, u.platter.cx, u.platter.cy, u.platter.rx, u.platter.ry, WIDE_W, WIDE_H, 1.9f, 0.34f)
                widePlate.recycle()
                val table = spec.portrait.table
                val tablePlate = if (table?.plate != null) {
                    decodePlate(context, skinId, if (night) "night_table.webp" else null, table.plate!!, 900)
                } else {
                    null
                }
                val smallWin = if (tablePlate != null && table != null) {
                    window(tablePlate, table.platter.cx, table.platter.cy, table.platter.rx, table.platter.ry, SMALL, SMALL, 1.42f, 0.44f)
                        .also { tablePlate.recycle() }
                } else {
                    val p2 = decodePlate(context, skinId, if (night) "night_unfolded.webp" else null, u.plate, 1000) ?: return null
                    window(p2, u.platter.cx, u.platter.cy, u.platter.rx, u.platter.ry, SMALL, SMALL, 1.35f, 0.44f).also { p2.recycle() }
                }
                for (i in 0 until FRAMES) {
                    val angle = i * 360f / FRAMES
                    val a = sceneFrame(wideWin, vinyl, art, angle, pal)
                    save(a, File(d, wideNames[i]))
                    a.recycle()
                    val b = sceneFrame(smallWin, vinyl, art, angle, pal)
                    save(b, File(d, smallNames[i]))
                    b.recycle()
                }
                wideWin.bmp.recycle()
                smallWin.bmp.recycle()
            } catch (e: Exception) {
                return null
            } finally {
                art?.recycle()
                vinyl?.recycle()
            }
        }
        val sc = Scenes(wideNames.map { uri(it) }, smallNames.map { uri(it) })
        scenesKey = key
        scenesCached = sc
        return sc
    }

    // ------------------------------------------------------------------ 2.0 Royal Room Window

    private const val ROYAL_W = 840
    private const val ROYAL_H = 420
    private const val ROYAL_Q = 440

    /**
     * 2.0: the wide widget is a slice of the listener's room, softly out of focus, framed by a hairline of gold;
     * on the left the room's turntable seen from directly above (the record, its label ring and the room's
     * photographed arm), on the right the song set in the room's own serif over a soft shadow. The square widget
     * keeps the record and arm, centred. Twelve turning frames per song, room and lamp; null on any failure (the
     * v1.0.5 window is used then).
     */
    private fun royalScenes(context: Context, key: String, n: WidgetNow, skinId: String, night: Boolean, pal: Palette, box: Pair<Int, Int>? = null): Scenes? {
        // 2.15.0: the system may clear cacheDir under storage pressure; reuse the cached set only if its files remain
        if (key == scenesKey) scenesCached?.let { if (sceneFilesExist(context, key)) return it }
        val d = dir(context)
        val wideNames = List(FRAMES) { "w${it}_$key.png" }
        val smallNames = List(FRAMES) { "q${it}_$key.png" }
        val have = (wideNames + smallNames).all { File(d, it).isFile }
        if (!have) {
            d.listFiles()?.forEach { f ->
                val nm = f.name
                if (nm.startsWith("f") || nm.startsWith("s_") || nm.startsWith("w") || nm.startsWith("q")) f.delete()
            }
            val spec = SkinStore.loadSpec(context, skinId)
            val art = n.albumId?.let { runCatching { ArtCache.loadBitmap(context, it, null, FRAME_PX) }.getOrNull() }
            val vinyl = SkinStore.readCommon(context, "vinyl_topdown.png")?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull() }
            val ring = runCatching { context.assets.open("rings/$skinId.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()
            val armPic = com.ondelune.player.ui.ArmSprites.forWidget(spec).top
            val arm = com.ondelune.player.ui.ArmSprites.bitmap(armPic)
            val display = (spec.fonts.display.takeIf { it.isNotBlank() }?.let { SkinStore.font(context, it, 500) }) ?: android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.NORMAL)
            var wideBg: Bitmap? = null
            var smallBg: Bitmap? = null
            try {
                val plate = decodePlate(context, skinId, if (night) "night_full.webp" else null, spec.portrait.full?.plate ?: "portrait_full.webp", 900)
                    ?: decodePlate(context, skinId, if (night) "night_unfolded.webp" else null, spec.unfolded.plate, 1000)
                    ?: return null
                // v2.3.0 R6: both sets at the box's shape when known (else 2:1 and square, as before); the record's
                // radius is bounded by the width too so it never leaves the frame. Identical to before at 2:1 / 1:1.
                val ww = box?.first ?: ROYAL_W
                val wh = box?.second ?: ROYAL_H
                val qw = box?.first ?: ROYAL_Q
                val qh = box?.second ?: ROYAL_Q
                wideBg = royalBackground(plate, ww, wh, 0.16f, true, n, display, pal)
                smallBg = royalBackground(plate, qw, qh, 0.10f, false, n, display, pal)
                plate.recycle()
                val wr = minOf(wh * 0.39f, ww * 0.195f)
                val qr = minOf(qw, qh) * 0.35f
                for (i in 0 until FRAMES) {
                    val angle = i * 360f / FRAMES
                    val a = royalFrame(wideBg, ww * 0.25f, wh * 0.5f, wr, vinyl, art, ring, arm, armPic, angle, pal)
                    save(a, File(d, wideNames[i]))
                    a.recycle()
                    val b = royalFrame(smallBg, qw * 0.45f, qh * 0.5f, qr, vinyl, art, ring, arm, armPic, angle, pal)
                    save(b, File(d, smallNames[i]))
                    b.recycle()
                }
            } catch (e: Exception) {
                return null
            } finally {
                wideBg?.recycle()
                smallBg?.recycle()
                art?.recycle()
                vinyl?.recycle()
                ring?.recycle()
            }
        }
        val sc = Scenes(wideNames.map { uri(it) }, smallNames.map { uri(it) })
        scenesKey = key
        scenesCached = sc
        return sc
    }

    /**
     * The still part of a royal frame: a slice of the room's picture ([topFrac] down it), out of focus and a
     * little darker; for the wide one ([withText]) a soft shadow on the right with the mark, title and artist;
     * the gold hairline frame.
     */
    private fun royalBackground(
        plate: Bitmap, w: Int, h: Int, topFrac: Float, withText: Boolean, n: WidgetNow, display: android.graphics.Typeface, pal: Palette,
    ): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val pw = plate.width.toFloat()
        val ph = plate.height.toFloat()
        val aspect = w.toFloat() / h
        var cw = pw
        var ch = cw / aspect
        if (ch > ph) {
            ch = ph
            cw = ch * aspect
        }
        val left = (pw - cw) / 2f
        val top = (topFrac * ph).coerceIn(0f, max(0f, ph - ch))
        val src = android.graphics.Rect(left.toInt(), top.toInt(), (left + cw).toInt(), (top + ch).toInt())
        // Out of focus: drawn small, then up again with filtering (twice, for a smooth blur).
        val tiny = Bitmap.createBitmap(max(8, w / 7), max(8, h / 7), Bitmap.Config.ARGB_8888)
        val fp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(tiny).drawBitmap(plate, src, RectF(0f, 0f, tiny.width.toFloat(), tiny.height.toFloat()), fp)
        val mid = Bitmap.createBitmap(max(16, w / 3), max(16, h / 3), Bitmap.Config.ARGB_8888)
        Canvas(mid).drawBitmap(tiny, null, RectF(0f, 0f, mid.width.toFloat(), mid.height.toFloat()), fp)
        c.drawBitmap(mid, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), fp)
        tiny.recycle()
        mid.recycle()
        // v2.3.0 R6: sizes follow u (the height of the 2:1 band, or the square's side) and the frame follows the
        // shorter side, so any box shape keeps the same proportions; at 2:1 / 1:1 these equal h as before.
        val u = if (withText) minOf(h.toFloat(), w / 2f) else minOf(w, h).toFloat()
        val yOff = (h - u) / 2f
        val dim = Paint()
        dim.color = 0x52000000
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dim)
        // A warm pool where the turntable sits.
        val pool = Paint(Paint.ANTI_ALIAS_FLAG)
        val pcx = if (withText) w * 0.25f else w * 0.45f
        pool.shader = RadialGradient(pcx, h * 0.5f, u * 0.62f, intArrayOf(0x2EFFD9A0, 0x00000000), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), pool)
        if (withText) {
            val shade = Paint()
            shade.shader = LinearGradient(
                w * 0.42f, 0f, w.toFloat(), 0f,
                intArrayOf(0x00000000, 0x8C0A0806.toInt(), 0xB80A0806.toInt()), floatArrayOf(0f, 0.38f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
            val x0 = w * 0.535f
            val colW = (w * 0.425f).toInt()
            // The mark: a small gold crescent and the name, wide-spaced.
            val gold = 0xFFD9B26A.toInt()
            val mark = Paint(Paint.ANTI_ALIAS_FLAG)
            mark.typeface = display
            mark.textSize = u * 0.046f
            mark.letterSpacing = 0.32f
            mark.color = gold
            val my = yOff + u * 0.17f
            drawCrescent(c, x0 + u * 0.017f, my - u * 0.015f, u * 0.019f, gold)
            c.drawText("ONDELUNE", x0 + u * 0.05f, my, mark)
            // The title (up to two lines) and the artist, in the room's serif; ivory and gold, with a soft shadow.
            val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
            tp.typeface = display
            tp.textSize = u * 0.092f
            tp.color = 0xFFF4E9CF.toInt()
            tp.setShadowLayer(u * 0.012f, 0f, u * 0.004f, 0xCC000000.toInt())
            val title = android.text.StaticLayout.Builder.obtain(n.title, 0, n.title.length, tp, colW)
                .setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).setLineSpacing(0f, 0.95f).build()
            c.save()
            c.translate(x0, yOff + u * 0.25f)
            title.draw(c)
            c.restore()
            val ap = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
            ap.typeface = display
            ap.textSize = u * 0.056f
            ap.letterSpacing = 0.06f
            ap.color = gold
            ap.setShadowLayer(u * 0.01f, 0f, u * 0.003f, 0xCC000000.toInt())
            val artist = android.text.TextUtils.ellipsize(n.artist, ap, colW.toFloat(), android.text.TextUtils.TruncateAt.END).toString()
            c.drawText(artist, x0, yOff + u * 0.25f + title.height + u * 0.085f, ap)
        }
        // The gold hairline frame.
        val fr = Paint(Paint.ANTI_ALIAS_FLAG)
        fr.style = Paint.Style.STROKE
        val fs = minOf(w, h).toFloat()
        fr.strokeWidth = max(1.5f, fs * 0.006f)
        fr.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(0xFF8A6A2F.toInt(), 0xFFF2D58C.toInt(), 0xFF9C7A38.toInt(), 0xFFE8C778.toInt()), null, Shader.TileMode.CLAMP)
        val ins = fs * 0.022f
        c.drawRoundRect(RectF(ins, ins, w - ins, h - ins), fs * 0.07f, fs * 0.07f, fr)
        return out
    }

    /** A small crescent (the logo's moon) in [color], centred at ([cx], [cy]). */
    private fun drawCrescent(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val moon = Path()
        moon.addCircle(cx, cy, r, Path.Direction.CW)
        val bite = Path()
        bite.addCircle(cx + r * 0.45f, cy - r * 0.18f, r * 0.86f, Path.Direction.CW)
        moon.op(bite, Path.Op.DIFFERENCE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = color
        c.drawPath(moon, p)
    }

    /**
     * One royal frame: the background, the platter (a dark disc in a brass rim) and the record from directly
     * above, its label (the art) and the room's ring turned by [angle], the still groove sheen, and the room's
     * photographed arm from above, its stylus on the outer grooves.
     */
    private fun royalFrame(
        bg: Bitmap, cx: Float, cy: Float, r: Float, vinyl: Bitmap?, art: Bitmap?, ring: Bitmap?,
        arm: Bitmap?, armPic: com.ondelune.player.ui.ArmPicture, angle: Float, pal: Palette,
    ): Bitmap {
        val out = bg.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val fp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Contact shadow and platter.
        val sh = Paint(Paint.ANTI_ALIAS_FLAG)
        sh.shader = RadialGradient(cx + r * 0.04f, cy + r * 0.07f, r * 1.2f, intArrayOf(0x99000000.toInt(), 0x00000000), floatArrayOf(0.78f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx + r * 0.04f, cy + r * 0.07f, r * 1.2f, sh)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG)
        rim.shader = android.graphics.SweepGradient(
            cx, cy,
            intArrayOf(0xFF7A5A26.toInt(), 0xFFF0D38A.toInt(), 0xFF8F6E33.toInt(), 0xFFE2C27A.toInt(), 0xFF6E5021.toInt(), 0xFF7A5A26.toInt()),
            null,
        )
        c.drawCircle(cx, cy, r * 1.06f, rim)
        val mat = Paint(Paint.ANTI_ALIAS_FLAG)
        mat.color = 0xFF0B0A0A.toInt()
        c.drawCircle(cx, cy, r * 1.02f, mat)
        // The record.
        if (vinyl != null) {
            val clip = Path()
            clip.addCircle(cx, cy, r, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            c.drawBitmap(vinyl, null, RectF(cx - r, cy - r, cx + r, cy + r), fp)
            c.restore()
        } else {
            val disc = Paint(Paint.ANTI_ALIAS_FLAG)
            disc.shader = RadialGradient(cx, cy, r, intArrayOf(0xFF1C1C1F.toInt(), 0xFF0E0E10.toInt(), 0xFF060607.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, disc)
        }
        val lr = r * 0.34f
        c.save()
        c.rotate(angle, cx, cy)
        val lclip = Path()
        lclip.addCircle(cx, cy, lr, Path.Direction.CW)
        c.save()
        c.clipPath(lclip)
        if (art != null) {
            val side = minOf(art.width, art.height)
            val src = android.graphics.Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2)
            c.drawBitmap(art, src, RectF(cx - lr, cy - lr, cx + lr, cy + lr), fp)
        } else {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG)
            lp.color = pal.accent.toArgb()
            c.drawCircle(cx, cy, lr, lp)
        }
        c.restore()
        if (ring != null) c.drawBitmap(ring, null, RectF(cx - lr, cy - lr, cx + lr, cy + lr), fp)
        c.restore()
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        sheen.shader = android.graphics.SweepGradient(
            cx, cy,
            intArrayOf(0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x22FFFFFF, 0x00FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.04f, 0.09f, 0.5f, 0.54f, 0.59f, 1f),
        )
        val band = Path()
        band.fillType = Path.FillType.EVEN_ODD
        band.addCircle(cx, cy, r * 0.985f, Path.Direction.CW)
        band.addCircle(cx, cy, lr * 1.02f, Path.Direction.CW)
        c.save()
        c.rotate(-58f, cx, cy)
        c.drawPath(band, sheen)
        c.restore()
        val spindle = Paint(Paint.ANTI_ALIAS_FLAG)
        spindle.shader = RadialGradient(cx - r * 0.006f, cy - r * 0.006f, r * 0.03f, intArrayOf(0xFFF4F4F6.toInt(), 0xFF8A8A90.toInt()), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, max(1.5f, r * 0.024f), spindle)
        // The arm: its pivot foot outside the platter, up and to the right; its stylus on the outer grooves.
        if (arm != null) {
            val px = cx + r * 1.04f
            val py = cy - r * 0.52f
            val tx = cx + r * 0.46f
            val ty = cy + r * 0.56f
            val sx = armPic.tx - armPic.bx
            val sy = armPic.ty - armPic.by
            val dx = tx - px
            val dy = ty - py
            val scale = kotlin.math.hypot(dx, dy) / kotlin.math.hypot(sx, sy).coerceAtLeast(1f)
            val rot = Math.toDegrees((kotlin.math.atan2(dy, dx) - kotlin.math.atan2(sy, sx)).toDouble()).toFloat()
            val m = Matrix()
            m.postTranslate(-armPic.bx, -armPic.by)
            m.postScale(scale, scale)
            m.postRotate(rot)
            m.postTranslate(px, py)
            // A soft shadow first (the arm's own shape, darkened, offset down-right).
            val shp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            shp.colorFilter = android.graphics.PorterDuffColorFilter(0x73000000, android.graphics.PorterDuff.Mode.SRC_IN)
            val ms = Matrix(m)
            ms.postTranslate(r * 0.05f, r * 0.08f)
            c.drawBitmap(arm, ms, shp)
            c.drawBitmap(arm, m, fp)
        }
        return out
    }

    /** A room plate decoded near [targetW] wide; the night version when asked for and present, else the day one. */
    private fun decodePlate(context: Context, skinId: String, nightName: String?, dayName: String, targetW: Int): Bitmap? {
        val bytes = (nightName?.let { SkinStore.readFile(context, skinId, it) }) ?: SkinStore.readFile(context, skinId, dayName) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= targetW) sample *= 2
        val o2 = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2) }.getOrNull()
    }

    /** The window's still picture and where the record lies in it (pixels). */
    private class Win(val bmp: Bitmap, val cx: Float, val cy: Float, val rx: Float, val ry: Float)

    /**
     * Crops the plate to an [outW] x [outH] window around the platter (fractions [pcx], [pcy], [prx] of the width,
     * [pry] of the height): about [span] platter widths across, the platter's centre [atY] down the window.
     */
    private fun window(plate: Bitmap, pcx: Float, pcy: Float, prx: Float, pry: Float, outW: Int, outH: Int, span: Float, atY: Float): Win {
        val w = plate.width.toFloat()
        val h = plate.height.toFloat()
        val cxp = pcx * w
        val cyp = pcy * h
        val rxp = prx * w
        val ryp = pry * h
        val aspect = outW.toFloat() / outH
        var cw = (rxp * 2f * span).coerceAtMost(w)
        var ch = cw / aspect
        if (ch > h) {
            ch = h
            cw = ch * aspect
        }
        val left = (cxp - cw / 2f).coerceIn(0f, max(0f, w - cw))
        val top = (cyp - ch * atY).coerceIn(0f, max(0f, h - ch))
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(plate, android.graphics.Rect(left.toInt(), top.toInt(), (left + cw).toInt(), (top + ch).toInt()), RectF(0f, 0f, outW.toFloat(), outH.toFloat()), p)
        // A soft vignette so the strip and the corners settle into the room.
        val vg = Paint(Paint.ANTI_ALIAS_FLAG)
        vg.shader = RadialGradient(outW * 0.5f, outH * 0.42f, max(outW, outH) * 0.75f, intArrayOf(0x00000000, 0x00000000, 0x8C000000.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vg)
        val k = outW / cw
        // The record lies just inside the platter's rim, as in the room (0.96 of the platter).
        return Win(out, (cxp - left) * k, (cyp - top) * k, rxp * 0.96f * k, ryp * 0.96f * k)
    }

    /** One frame: the window, and the record on the platter with its label (the album art) turned by [angle]. */
    private fun sceneFrame(win: Win, vinyl: Bitmap?, art: Bitmap?, angle: Float, pal: Palette): Bitmap {
        val out = win.bmp.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val r = win.rx
        val sq = (win.ry / r.coerceAtLeast(1f)).coerceIn(0.05f, 1f)
        c.save()
        c.translate(win.cx, win.cy)
        c.scale(1f, sq)
        val disc = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (vinyl != null) {
            val clip = Path()
            clip.addCircle(0f, 0f, r, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            c.drawBitmap(vinyl, null, RectF(-r, -r, r, r), disc)
            c.restore()
        } else {
            disc.shader = RadialGradient(0f, 0f, r, intArrayOf(0xFF1C1C1F.toInt(), 0xFF0E0E10.toInt(), 0xFF060607.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(0f, 0f, r, disc)
        }
        val lr = r * 0.34f
        c.save()
        c.rotate(angle)
        val lclip = Path()
        lclip.addCircle(0f, 0f, lr, Path.Direction.CW)
        c.clipPath(lclip)
        if (art != null) {
            val side = minOf(art.width, art.height)
            val src = android.graphics.Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2)
            c.drawBitmap(art, src, RectF(-lr, -lr, lr, lr), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG)
            lp.color = pal.accent.toArgb()
            c.drawCircle(0f, 0f, lr, lp)
        }
        c.restore()
        // The groove sheen stays still while the label turns, so the record reads as spinning.
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        sheen.shader = android.graphics.SweepGradient(
            0f, 0f,
            intArrayOf(0x00FFFFFF, 0x2EFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x22FFFFFF, 0x00FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.04f, 0.09f, 0.5f, 0.54f, 0.59f, 1f),
        )
        val ring = Path()
        ring.fillType = Path.FillType.EVEN_ODD
        ring.addCircle(0f, 0f, r * 0.985f, Path.Direction.CW)
        ring.addCircle(0f, 0f, lr * 1.02f, Path.Direction.CW)
        c.save()
        c.rotate(-58f)
        c.drawPath(ring, sheen)
        c.restore()
        val spindle = Paint(Paint.ANTI_ALIAS_FLAG)
        spindle.color = 0xFFE6E6EA.toInt()
        c.drawCircle(0f, 0f, max(1.5f, r * 0.022f), spindle)
        c.restore()
        return out
    }

    private class Frames(val frames: List<Uri>, val sleeve: Uri)

    private var cachedKey: String? = null
    private var cached: Frames? = null

    private fun dir(context: Context): File = File(context.cacheDir, CarArt.WIDGET_DIR).apply { mkdirs() }

    private fun uri(name: String): Uri = CarArt.widget(name)

    /** Twelve frames of the record (the album art on the label, 30° apart) and the sleeve, once per album and skin. */
    private fun ensureFrames(context: Context, key: String, albumId: Long?, pal: Palette): Frames? {
        val d = dir(context)
        val names = List(FRAMES) { "f${it}_$key.png" }
        val sleeveName = "s_$key.png"
        // 2.15.0: reuse the cached set only while its files are still in cacheDir (the system may clear it)
        if (key == cachedKey) cached?.let { if (names.all { n -> File(d, n).isFile } && File(d, sleeveName).isFile) return it }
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
        // v0.9.5: the royal card (midnight navy, gold hairline) for every skin; the old "bg_" files are left unused.
        val name = "bgroyal_$skin.png"
        val f = File(dir(context), name)
        if (!f.isFile) {
            val ok = runCatching {
                val b = royalBackground()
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

    /** v0.9.5 royal card: midnight navy, a soft moonlit glow, a thin gold hairline inset from the edge. */
    private fun royalBackground(): Bitmap {
        val w = 480
        val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val card = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF101F46.toInt(), 0xFF040918.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(card, 30f, 30f, p)
        p.shader = RadialGradient(w * 0.28f, h * 0.18f, w * 0.65f, 0x2A8FA8E0, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRoundRect(card, 30f, 30f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.4f
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(0xCCF0D9A0.toInt(), 0x99C9A35B.toInt(), 0xCC8A6A30.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(7f, 7f, w - 7f, h - 7f), 24f, 24f, p)
        p.shader = null
        p.strokeWidth = 0.8f
        p.color = 0x33C9A35B
        c.drawRoundRect(RectF(11f, 11f, w - 11f, h - 11f), 20f, 20f, p)
        return bmp
    }

    private val ROYAL_IVORY = 0xFFF2E6C8.toInt()
    private val ROYAL_GOLD = 0xFFC9A35B.toInt()

    private fun lighten(c: Int, f: Float): Int = scale(c, f)

    private fun darken(c: Int, f: Float): Int = scale(c, f)

    private fun scale(c: Int, f: Float): Int {
        val r = (((c shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((c shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((c and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
