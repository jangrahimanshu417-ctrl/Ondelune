package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.FormatFilter
import com.ondelune.player.library.Track
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A cassette drawn in code; the reels turn while songs are added and the name is hand-written on the label. */
private fun DrawScope.drawCassette(name: String, reelAngle: Float, fill: Float, skin: SkinUi, paint: android.graphics.Paint) {
    val w = size.width
    val h = size.height
    val corner = CornerRadius(w * 0.04f)
    drawRoundRect(Color.Black.copy(alpha = 0.5f), Offset(6f, 10f), Size(w, h), corner)
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF2A2622), Color(0xFF15120F))), Offset.Zero, Size(w, h), corner)
    drawRoundRect(Color.White.copy(alpha = 0.10f), Offset.Zero, Size(w, h), corner, style = Stroke(2f))
    // Screws
    for (p in listOf(Offset(w * 0.04f, h * 0.06f), Offset(w * 0.96f, h * 0.06f), Offset(w * 0.04f, h * 0.94f), Offset(w * 0.96f, h * 0.94f), Offset(w * 0.5f, h * 0.9f))) {
        drawCircle(Color(0xFF8A8478), w * 0.014f, p)
        drawLine(Color(0xFF3A3630), p - Offset(w * 0.009f, 0f), p + Offset(w * 0.009f, 0f), 1.5f)
    }
    // Label
    val labelTop = h * 0.08f
    val labelH = h * 0.58f
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFF3E6C8), Color(0xFFE5D3AC))), Offset(w * 0.08f, labelTop), Size(w * 0.84f, labelH), CornerRadius(w * 0.015f))
    drawRect(skin.accent.copy(alpha = 0.75f), Offset(w * 0.08f, labelTop + labelH * 0.78f), Size(w * 0.84f, labelH * 0.06f))
    for (k in 0 until 2) {
        val y = labelTop + labelH * (0.42f + 0.2f * k)
        drawLine(Color(0xFF9A8A6A).copy(alpha = 0.5f), Offset(w * 0.12f, y), Offset(w * 0.88f, y), 1f)
    }
    drawIntoCanvas { c ->
        val nc = c.nativeCanvas
        paint.typeface = skin.canvasHand
        paint.textSize = h * 0.13f
        paint.color = android.graphics.Color.argb(230, 40, 30, 60)
        paint.textAlign = android.graphics.Paint.Align.LEFT
        val text = name.ifBlank { "untitled mixtape" }
        val maxW = w * 0.74f
        var shown = text
        while (shown.length > 3 && paint.measureText(shown) > maxW) shown = shown.dropLast(1)
        if (shown != text) shown = shown.dropLast(1) + "…"
        nc.drawText(shown, w * 0.13f, labelTop + labelH * 0.34f, paint)
    }
    // Tape window and reels
    val winTop = labelTop + labelH * 0.46f
    val winH = labelH * 0.28f
    drawRoundRect(Color(0xFF0B0A09), Offset(w * 0.26f, winTop), Size(w * 0.48f, winH), CornerRadius(winH * 0.5f))
    val reelR = winH * 0.42f
    val left = Offset(w * 0.34f, winTop + winH / 2)
    val right = Offset(w * 0.66f, winTop + winH / 2)
    val tapeL = reelR * (1.0f + 0.9f * (1f - fill))
    val tapeR = reelR * (1.0f + 0.9f * fill)
    drawCircle(Color(0xFF3B2A1E), tapeL.coerceAtMost(winH * 0.9f), left)
    drawCircle(Color(0xFF3B2A1E), tapeR.coerceAtMost(winH * 0.9f), right)
    for (center in listOf(left, right)) {
        drawCircle(Color(0xFFE8E2D4), reelR, center)
        rotate(reelAngle, center) {
            for (k in 0 until 6) {
                val a = (k * PI / 3).toFloat()
                drawLine(Color(0xFF2A2622), center, center + Offset(cos(a) * reelR * 0.85f, sin(a) * reelR * 0.85f), reelR * 0.18f, StrokeCap.Round)
            }
        }
        drawCircle(Color(0xFF2A2622), reelR * 0.32f, center)
    }
    // Bottom trapezoid
    drawRoundRect(Color(0xFF1E1B18), Offset(w * 0.18f, h * 0.72f), Size(w * 0.64f, h * 0.22f), CornerRadius(w * 0.02f))
    for (k in 0 until 4) drawCircle(Color(0xFF0B0A09), h * 0.03f, Offset(w * (0.3f + 0.13f * k), h * 0.83f))
}

/**
 * 2.14.0: removes a replaced or abandoned cover photo. Only a file inside filesDir/covers that no playlist still uses
 * is deleted, and never [keep].
 */
internal fun deleteCoverFile(context: android.content.Context, path: String?, keep: String? = null) {
    if (path == null || path == keep) return
    runCatching {
        val dir = File(context.filesDir, "covers").canonicalFile
        val f = File(path).canonicalFile
        if (f.parentFile == dir && Store.playlists().none { it.coverPath == path }) f.delete()
    }
}

/** The mixtape builder: name it, fill it, reorder it, choose a cover. */
@Composable
fun MixtapeBuilder(state: AppState) {
    val ui = state.ui
    val shownNow = ui.mixtape
    // v2.2.0 final2: hold the last edited mixtape through the fade-out (it flashed to a blank "A new mixtape" on Save/Cancel).
    val heldMix = remember { arrayOfNulls<String>(1) }
    if (shownNow != null) heldMix[0] = shownNow
    val editing = heldMix[0]
    AnimatedVisibility(shownNow != null, enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
        val skin = LocalSkin.current
        val context = LocalContext.current
        val view = LocalView.current
        val scope = rememberCoroutineScope()
        val lib = state.library
        val existing = remember(editing) { editing?.takeIf { it.isNotEmpty() }?.let { Store.playlist(it) } }
        var name by remember(editing) { mutableStateOf(existing?.name ?: "") }
        val ids = remember(editing) { mutableStateListOf<Long>().apply { existing?.trackIds?.let { addAll(it) } } }
        var coverPath by remember(editing) { mutableStateOf(existing?.coverPath) }
        // Photos picked in this session; those not saved to a playlist are deleted when the builder goes away.
        val picked = remember(editing) { ArrayList<String>() }
        DisposableEffect(picked) {
            onDispose { picked.forEach { deleteCoverFile(context, it) } }
        }
        var query by remember { mutableStateOf("") }
        var results by remember { mutableStateOf<List<Track>>(emptyList()) }
        val reel = remember { Animatable(0f) }
        val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
        var dragIndex by remember { mutableIntStateOf(-1) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val rowPx = with(LocalDensity.current) { 58.dp.toPx() }

        LaunchedEffect(query, lib) {
            delay(150)
            val index = state.index
            results = if (index == null || query.isBlank()) emptyList() else withContext(Dispatchers.Default) {
                index.search(query, emptySet<FormatFilter>(), emptyMap()).songs.take(30).map { it.track }
            }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                scope.launch {
                    val path = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(context.filesDir, "covers").apply { mkdirs() }
                            val f = File(dir, UUID.randomUUID().toString() + ".jpg")
                            context.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                            f.absolutePath
                        }.getOrNull()
                    }
                    if (path != null) {
                        val old = coverPath
                        picked += path
                        coverPath = path
                        if (old != null && old in picked) deleteCoverFile(context, old)
                    }
                }
            }
        }

        fun add(t: Track) {
            if (t.id in ids) return
            ids += t.id
            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
            SoundFx.play(SoundFx.Kind.CUE)
            scope.launch { reel.animateTo(reel.value + 540f, tween(1200, easing = FastOutSlowInEasing)) }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFA090B12), Color(0xFF040507))))
                .tap { }
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (existing == null) "A new mixtape" else "Mixtape", color = skin.text, fontFamily = skin.display, fontSize = 26.sp, modifier = Modifier.weight(1f))
                        GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) { ui.mixtape = null }
                    }
                    Spacer(Modifier.height(10.dp))
                    Canvas(Modifier.fillMaxWidth().aspectRatio(1.58f)) {
                        drawCassette(name, reel.value, (ids.size / 24f).coerceIn(0f, 1f), skin, paint)
                    }
                    Spacer(Modifier.height(12.dp))
                    FieldText(name, { name = it }, "Write its name on the label…", Modifier.fillMaxWidth(), fontSize = 26.sp, hand = true)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallCaps("Cover", skin.textDim)
                        Chip("Collage", coverPath == null) {
                            coverPath?.takeIf { it in picked }?.let { deleteCoverFile(context, it) }
                            coverPath = null
                        }
                        Chip("Photo…", coverPath != null) {
                            picker.launch(PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build())
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.SEARCH, skin.accent, 18.dp)
                        Spacer(Modifier.width(8.dp))
                        FieldText(query, { query = it }, "Find songs to record…", Modifier.weight(1f))
                    }
                    Hairline(skin.accent.copy(alpha = 0.5f), Modifier.padding(vertical = 6.dp))
                }
                items(results, key = { "r" + it.id }) { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            TrackRow(t, onClick = { add(t) }, onLongPress = { add(t) })
                        }
                        GlyphIcon(if (t.id in ids) Glyph.CHECK else Glyph.PLUS, skin.accentBright, 18.dp) { add(t) }
                    }
                }
                item {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (ids.isEmpty()) "Side A is still blank." else "Side A · ${ids.size} song${if (ids.size == 1) "" else "s"} · hold to move",
                        color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                itemsIndexed(ids.toList(), key = { i, id -> "t$i:$id" }) { i, id ->
                    val t = lib?.byId?.get(id)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(58.dp)
                            .graphicsLayer {
                                translationY = if (i == dragIndex) dragOffset else 0f
                                shadowElevation = if (i == dragIndex) 14f else 0f
                            }
                            .pointerInput(i, id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        dragIndex = i
                                        dragOffset = 0f
                                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                    },
                                    onDragEnd = {
                                        val to = (i + (dragOffset / rowPx).roundToInt()).coerceIn(0, (ids.size - 1).coerceAtLeast(0))
                                        if (to != i && i < ids.size) {
                                            val moved = ids.removeAt(i)
                                            ids.add(to, moved)
                                        }
                                        dragIndex = -1
                                        dragOffset = 0f
                                    },
                                    onDragCancel = {
                                        dragIndex = -1
                                        dragOffset = 0f
                                    },
                                ) { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("%02d".format(i + 1), color = skin.accent, fontFamily = skin.hand, fontSize = 18.sp, modifier = Modifier.width(34.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t?.title ?: "Missing song", color = skin.text, fontFamily = skin.hand, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t?.artist ?: "", color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: long artist names cut off without an ellipsis
                        }
                        GlyphIcon(Glyph.CLOSE, skin.textDim, 14.dp) { if (i < ids.size) ids.removeAt(i) }
                    }
                }
                item {
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) { // v2.2.0 final2: on the cover screen the three buttons overflowed and Cancel was squeezed/clipped
                        GoldButton("Save mixtape", filled = true, enabled = name.isNotBlank() || ids.isNotEmpty()) {
                            if (ui.mixtape == null) return@GoldButton // v2.2.0 final2: a second tap during the fade-out must not save a duplicate
                            val finalName = name.trim().ifBlank { "Untitled mixtape" }
                            if (existing != null) {
                                Store.savePlaylist(existing.copy(name = finalName, trackIds = ids.toList(), coverPath = coverPath))
                                deleteCoverFile(context, existing.coverPath, keep = coverPath)
                            } else {
                                Store.createPlaylist(finalName, ids.toList(), coverPath)
                            }
                            state.toast("“$finalName” is on the shelf")
                            ui.mixtape = null
                        }
                        if (lib != null && ids.isNotEmpty()) {
                            GoldButton("Play it") {
                                val ctx = existing?.let { PlayContext(PlayContext.PLAYLIST, it.id, name.trim().ifBlank { it.name }) }
                                state.play(ids.mapNotNull { lib.byId[it] }, 0, ctx)
                            }
                        }
                        GoldButton("Cancel") { ui.mixtape = null }
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }
}

