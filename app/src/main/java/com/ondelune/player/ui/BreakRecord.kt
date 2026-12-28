package com.ondelune.player.ui

import android.app.Activity
import android.content.Context
import android.content.IntentSender
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.Track
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * v1.0.7 "Break the record": deleting a song file from the phone, reached from any song's long-press menu (the crate,
 * the wall, playlists, search, the sleeve row) and from the library audit's findings. A quiet card shows the record
 * whole and warns that there is no second pressing; "Hold to break" must be held (about a second) so it never happens
 * by accident; Android then asks its own permission for files Ondelune does not own; once the file is gone the record
 * cracks along gold-lit fractures and falls apart in three shards.
 */

private const val HOLD_MS = 1100
private const val BREAK_MS = 1900

/** The file side: Android's delete request for media files, or a direct delete for folders the listener granted. */
object TrackDelete {
    /** A system confirmation for a media file, or null when the file can be deleted directly. */
    fun request(context: Context, t: Track): IntentSender? = runCatching {
        if (t.uri.authority == MediaStore.AUTHORITY) MediaStore.createDeleteRequest(context.contentResolver, listOf(t.uri)).intentSender else null
    }.getOrNull()

    /** Off the main thread: deletes a file in a granted folder (SAF) or one Ondelune may delete itself. */
    fun deleteDirect(context: Context, t: Track): Boolean = runCatching {
        val r = context.contentResolver
        if (DocumentsContract.isDocumentUri(context, t.uri)) DocumentsContract.deleteDocument(r, t.uri) else r.delete(t.uri, null, null) > 0
    }.getOrDefault(false)

    /** After the file is gone: out of the playlists and favourites, the next song if it was playing, a rescan. */
    fun forget(state: AppState, t: Track) {
        runCatching {
            Store.playlists().filter { t.id in it.trackIds }.forEach { p -> Store.savePlaylist(p.copy(trackIds = p.trackIds.filter { it != t.id })) }
            if (Store.isFavourite(t.id)) Store.toggleFavourite(t.id)
        }
        // 2.16.0: its mood goes too, so the listened-to count and mood picks drop it at once (pass3-extras 9).
        runCatching { Store.forgetMood(t.id) }
        // 2.16.0: out of the audit's Findings and "N damaged" at once, not at the next full audit (pass3-extras 9).
        runCatching { com.ondelune.player.audio.LibraryAudit.forget(state.context, t.uri.toString()) }
        runCatching { if (state.current?.id == t.id) state.next() }
        // 2.16.0: every queued copy leaves the queue too (it would fail to open later); the one playing stays put
        // when there is no next record to move to (pass3-extras 10).
        runCatching {
            val c = state.controller
            if (c != null) {
                val id = t.id.toString()
                val playing = c.currentMediaItemIndex
                for (i in c.mediaItemCount - 1 downTo 0) {
                    if (i != playing && c.getMediaItemAt(i).mediaId == id) c.removeMediaItem(i)
                }
            }
        }
        state.libraryVersion++
    }
}

/** Shown while [UiState.deleteTrack] is set. */
@Composable
fun BreakRecordOverlay(state: AppState) {
    val ui = state.ui
    val t = ui.deleteTrack ?: return
    val context = LocalContext.current
    val view = LocalView.current
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()
    // 0 = asking, 1 = waiting for Android, 2 = breaking
    var phase by remember(t.id) { mutableIntStateOf(0) }
    val hold = remember(t.id) { Animatable(0f) }
    val brk = remember(t.id) { Animatable(0f) }
    val fade = remember(t.id) { Animatable(0f) }
    var holdJob by remember(t.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(t.id) { fade.animateTo(1f, tween(260)) }

    fun close() {
        scope.launch {
            fade.animateTo(0f, tween(240))
            ui.deleteTrack = null
        }
    }

    fun broken() {
        phase = 2
        view.haptic(HapticFeedbackConstants.REJECT)
        TrackDelete.forget(state, t)
        scope.launch {
            brk.animateTo(1f, tween(BREAK_MS, easing = LinearEasing))
            state.toast("The record is broken. “${t.title}” is gone")
            close()
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            broken()
        } else {
            phase = 0
            scope.launch { hold.snapTo(0f) }
            state.toast("Kept. The record stays in the crate")
        }
    }

    fun confirm() {
        phase = 1
        val req = TrackDelete.request(context, t)
        if (req != null) {
            runCatching { launcher.launch(IntentSenderRequest.Builder(req).build()) }.onFailure {
                phase = 0
                state.toast("Android would not let this file be deleted")
            }
        } else {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { TrackDelete.deleteDirect(context, t) }
                if (ok) {
                    broken()
                } else {
                    phase = 0
                    hold.snapTo(0f)
                    state.toast("This file could not be deleted")
                }
            }
        }
    }

    // While it breaks, Back waits (the clean-up must finish); otherwise Back keeps the record.
    BackHandler { if (phase != 2) close() }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(Color(0xE6040508))
            .pointerInput(Unit) { detectTapGestures { if (phase == 0) close() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 420.dp)
                .padding(24.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF15161C), Color(0xFF0A0B0F))))
                .border(1.dp, skin.accent.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState()) // v2.2.0 final: in landscape on the cover screen (~369 dp tall) the card was cut off below the record, hiding "Hold to break"
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val accent = skin.accent
            val bright = skin.accentBright
            Canvas(Modifier.fillMaxWidth().height(210.dp)) {
                val r = min(size.width, size.height) * 0.44f
                val c = Offset(size.width / 2f, size.height / 2f)
                drawBrokenRecord(c, r, brk.value, hold.value, accent, bright, t.id)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                if (phase == 2) "No second pressing" else "Break this record?",
                color = skin.text, fontFamily = skin.display, fontSize = 26.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "“${t.title}” · ${t.artist}",
                color = bright, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "The file will be deleted from this phone, not just from Ondelune. It cannot be recovered.",
                color = skin.textDim, fontFamily = skin.body, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(18.dp))
            if (phase == 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GoldButton("Keep it") { close() }
                    HoldToBreak(
                        hold.value,
                        onPress = {
                            holdJob?.cancel()
                            holdJob = scope.launch {
                                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                hold.snapTo(0f)
                                hold.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                confirm()
                            }
                        },
                        onRelease = {
                            // A finger lifted before the ring closes leaves the record whole.
                            if (hold.value < 1f) {
                                holdJob?.cancel()
                                scope.launch { hold.animateTo(0f, tween(220)) }
                            }
                        },
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text("hold the gold button to break it", color = skin.textDim.copy(alpha = 0.7f), fontFamily = skin.body, fontSize = 10.sp, letterSpacing = 1.2.sp)
            } else {
                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

/** The gold "Hold to break" pill: its ring fills while held; letting go early springs it back. */
@Composable
private fun HoldToBreak(progress: Float, onPress: () -> Unit, onRelease: () -> Unit) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(skin.accentBright.copy(alpha = 0.22f), skin.accent.copy(alpha = 0.10f))))
            .border(1.dp, skin.accentBright.copy(alpha = 0.85f), shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    onPress()
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.none { it.pressed }) break
                    }
                    onRelease()
                }
            }
            .padding(horizontal = 18.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(16.dp)) {
                drawCircle(skin.accent.copy(alpha = 0.3f), size.minDimension / 2f, style = Stroke(1.5.dp.toPx()))
                drawArc(skin.accentBright, -90f, 360f * progress, false, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
            }
            Spacer(Modifier.size(8.dp))
            Text("Hold to break", color = skin.accentBright, fontFamily = skin.body, fontSize = 13.sp, letterSpacing = 1.2.sp)
        }
    }
}

/**
 * The record: black vinyl with fine grooves and a gold label, a lamp sheen. [hold] 0..1 draws hairline cracks
 * creeping in from the impact point; [b] 0..1 is the break: the fractures flash gold, then three shards drift apart,
 * turn and fall, fading, with a little gold dust.
 */
private fun DrawScope.drawBrokenRecord(c: Offset, r: Float, b: Float, hold: Float, accent: Color, bright: Color, seed: Long) {
    val p = Offset(c.x + r * 0.28f, c.y - r * 0.22f) // the point of impact, on the grooves
    val rnd = java.util.Random(seed xor 0x5EEDL)
    val base = floatArrayOf(-0.35f, 1.75f, 3.85f) // fracture directions (radians)
    val cracks = base.map { a ->
        val pts = ArrayList<Offset>()
        var q = p
        pts += q
        val steps = 9
        for (i in 1..steps) {
            val ang = a + (rnd.nextFloat() - 0.5f) * 0.55f
            val len = r * 2.4f / steps
            q = Offset(q.x + cos(ang) * len, q.y + sin(ang) * len)
            pts += q
        }
        pts
    }
    val crackGrow = (hold * 0.35f + b / 0.18f).coerceIn(0f, 1f)
    val split = ((b - 0.24f) / 0.76f).coerceIn(0f, 1f)

    fun record() {
        drawCircle(Brush.radialGradient(listOf(Color(0xFF1E1E23), Color(0xFF09090B)), c, r), r, c)
        var rr = r * 0.96f
        while (rr > r * 0.4f) {
            drawCircle(Color(0xFF2C2C33).copy(alpha = 0.45f), rr, c, style = Stroke(0.7f))
            rr -= r * 0.028f
        }
        drawArc(bright.copy(alpha = 0.10f), 200f, 34f, true, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2f, r * 2f))
        drawArc(bright.copy(alpha = 0.07f), 20f, 34f, true, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2f, r * 2f))
        val lr = r * 0.34f
        drawCircle(Brush.radialGradient(listOf(bright, accent, accent.copy(red = accent.red * 0.6f, green = accent.green * 0.6f, blue = accent.blue * 0.6f)), c - Offset(lr * 0.3f, lr * 0.3f), lr * 1.5f), lr, c)
        drawCircle(Color.Black.copy(alpha = 0.25f), lr * 0.9f, c, style = Stroke(0.8f))
        drawCircle(Color(0xFF0A0A0C), r * 0.025f + 1f, c)
    }

    if (split <= 0f) {
        record()
        if (crackGrow > 0f) {
            val flash = if (b > 0f) (1f - ((b - 0.12f) / 0.12f).coerceIn(0f, 1f)) else 0f
            val rec = Path().apply { addOval(Rect(c, r)) }
            clipPath(rec) {
                for (pts in cracks) {
                    val n = ((pts.size - 1) * crackGrow).toInt().coerceAtLeast(1)
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1..n) lineTo(pts[i].x, pts[i].y)
                    }
                    drawPath(path, bright.copy(alpha = 0.18f + 0.5f * flash), style = Stroke(4.5f + 6f * flash, cap = StrokeCap.Round))
                    drawPath(path, Color(0xFFFFF4D6).copy(alpha = 0.55f + 0.45f * flash), style = Stroke(1.2f, cap = StrokeCap.Round))
                }
            }
            if (flash > 0f) {
                drawCircle(Brush.radialGradient(listOf(bright.copy(alpha = 0.5f * flash), Color.Transparent), p, r * 0.5f), r * 0.5f, p)
            }
        }
        return
    }
    // The shards: wedges between neighbouring fractures, each drifting along its middle direction.
    val e = split
    for (k in base.indices) {
        val a = cracks[k]
        val bpts = cracks[(k + 1) % base.size]
        var a0 = base[k]
        var a1 = base[(k + 1) % base.size]
        if (a1 <= a0) a1 += (2 * PI).toFloat()
        val mid = (a0 + a1) / 2f
        val wedge = Path().apply {
            moveTo(a[0].x, a[0].y)
            for (q in a) lineTo(q.x, q.y)
            val far = r * 2.6f
            val steps = 12
            for (i in 0..steps) {
                val ang = a0 + (a1 - a0) * i / steps
                lineTo(p.x + cos(ang) * far, p.y + sin(ang) * far)
            }
            for (i in bpts.indices.reversed()) lineTo(bpts[i].x, bpts[i].y)
            close()
        }
        val dx = cos(mid) * r * 0.42f * e
        val dy = sin(mid) * r * 0.30f * e + r * 1.1f * e * e
        val rot = (if (k % 2 == 0) 1f else -1f) * 22f * e
        val alpha = (1f - e * e).coerceIn(0f, 1f)
        if (alpha <= 0.01f) continue
        translate(dx, dy) {
            rotate(rot, p) {
                clipPath(wedge) {
                    drawContext.canvas.saveLayer(Rect(0f, 0f, size.width, size.height), androidx.compose.ui.graphics.Paint().apply { this.alpha = alpha })
                    record()
                    drawContext.canvas.restore()
                }
                drawPath(wedge, bright.copy(alpha = 0.35f * alpha), style = Stroke(1f))
            }
        }
    }
    // Gold dust from the break.
    val dust = java.util.Random(seed)
    for (i in 0 until 26) {
        val ang = dust.nextFloat() * 2f * PI.toFloat()
        val sp = r * (0.2f + dust.nextFloat() * 0.9f)
        val q = Offset(p.x + cos(ang) * sp * e, p.y + sin(ang) * sp * e + r * 0.8f * e * e)
        drawCircle(bright.copy(alpha = (1f - e) * 0.8f), 1.2f + dust.nextFloat() * 2f, q)
    }
}
