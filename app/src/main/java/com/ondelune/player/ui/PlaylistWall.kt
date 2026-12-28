package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ondelune.player.Prefs
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Library
import com.ondelune.player.library.Album
import com.ondelune.player.library.Track
import com.ondelune.player.playlistio.PlaylistAutoImport
import com.ondelune.player.playlistio.PlaylistIo
import com.ondelune.player.skin.BrowseSpec
import com.ondelune.player.skin.WallGeo
import com.ondelune.player.store.Playlist
import com.ondelune.player.store.RuleField
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.SmartList
import com.ondelune.player.store.SmartSort
import com.ondelune.player.store.Store
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * v0.7 "Listening Room Wall" + "liner notes": every playlist and smart list hangs as a framed sleeve on a
 * gallery wall in the room's material, under its own picture light. Tapping a frame lifts it off the wall
 * and lays its liner notes beneath, a cream paper card with the track lines set like a record's sleeve.
 */

internal fun smartContext(list: SmartList): PlayContext = PlayContext(PlayContext.SMART, list.id, list.name.ifBlank { "Smart list" })

internal fun playlistContext(p: Playlist): PlayContext = PlayContext(PlayContext.PLAYLIST, p.id, p.name)

/** "12 songs · 48 min" (or "1 h 52 min" past 100 minutes). */
internal fun songsAndTime(n: Int, ms: Long): String {
    val min = ((ms + 30_000L) / 60_000L).toInt()
    val time = if (min >= 100) "${min / 60} h ${"%02d".format(min % 60)} min" else "$min min"
    return "$n song${if (n == 1) "" else "s"} · $time"
}

/** A labelled action, for the frames' long-press menus and the liner notes' extra plaques. */
internal class LinerAction(val label: String, val perform: () -> Unit)

private sealed class WallEntry(val key: String) {
    class Mix(val playlist: Playlist) : WallEntry("p:" + playlist.id)
    class Smart(val list: SmartList) : WallEntry("s:" + list.id)
    object NewMix : WallEntry("new:p")
    object NewSmart : WallEntry("new:s")
}

private fun destKey(d: CrateDest?): String? = when (d) {
    is CrateDest.PlaylistAt -> "p:" + d.id
    is CrateDest.SmartAt -> "s:" + d.list.id
    else -> null
}

// ---------------------------------------------------------------- The wall

/** The Listening Room wall, full screen while [UiState.wallOpen]; [UiState.wallDest] is the list lifted off it. */
@Composable
fun PlaylistWall(state: AppState) {
    val ui = state.ui
    val reduce = rememberReduceMotion()
    LaunchedEffect(ui.wallOpen) {
        if (!ui.wallOpen) {
            ui.wallDirect = false
            ui.wallDest = null
        }
    }
    // v0.8: a list opened straight from the browse screen: putting its liner notes away closes the wall too.
    LaunchedEffect(ui.wallDest) {
        if (ui.wallDest == null && ui.wallDirect && ui.wallOpen) {
            ui.wallDirect = false
            ui.wallOpen = false
        }
    }
    // "Go to album / artist / folder" from a song's menu opens the crate, which lives below the wall.
    LaunchedEffect(ui.crateOpen) { if (ui.crateOpen) ui.wallOpen = false }
    AnimatedVisibility(
        ui.wallOpen,
        enter = fadeIn(tween(if (reduce) 0 else 320)) + scaleIn(tween(if (reduce) 0 else 380), initialScale = 0.97f),
        exit = fadeOut(tween(if (reduce) 0 else 260)),
    ) {
        WallRoom(state)
    }
}

@Composable
private fun WallRoom(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    val look = rememberSettingsLook()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val reduce = rememberReduceMotion()
    val dens = LocalDensity.current
    val storeVersion by Store.version.collectAsState()
    val prefsVersion by Prefs.version.collectAsState()
    val autoIds by produceState(emptySet<String>(), storeVersion) {
        value = withContext(Dispatchers.IO) { PlaylistAutoImport.importedIds(context) }
    }
    val imported = remember(prefsVersion, autoIds) { Prefs.importedPlaylists + autoIds }
    val playlists = remember(storeVersion) { Store.playlists().sortedByDescending { it.createdAt } }
    val mine = remember(playlists, imported) { playlists.filter { it.id !in imported } }
    val fromFiles = remember(playlists, imported) { playlists.filter { it.id in imported } }
    val smartLists = remember(storeVersion) { Store.smartLists() + SmartEngine.presets + SmartEngine.moodLists }

    // The list lifted off the wall: the frame flies forward, the room dims, the liner notes rise.
    val lift = remember { Animatable(0f) }
    var shown by remember { mutableStateOf<CrateDest?>(null) }
    var liftFrom by remember { mutableStateOf(if (ui.wallDirect) ui.pullFrom else Rect.Zero) }
    val dest = ui.wallDest
    LaunchedEffect(dest) {
        if (dest != null) {
            shown = dest
            if (reduce) lift.snapTo(1f) else lift.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
        } else if (shown != null) {
            if (reduce) lift.snapTo(0f) else lift.animateTo(0f, tween(420, easing = FastOutSlowInEasing))
            shown = null
        }
    }
    val liftedKey = destKey(shown)

    // Cover photos and exports, from a frame's long-press menu.
    var coverFor by remember { mutableStateOf<String?>(null) }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val id = coverFor
        coverFor = null
        if (uri != null && id != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = File(context.filesDir, "covers").apply { mkdirs() }
                        val f = File(dir, UUID.randomUUID().toString() + ".jpg")
                        context.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                        f.absolutePath
                    }.getOrNull()
                }
                val p = Store.playlist(id)
                if (path != null && p == null) deleteCoverFile(context, path)
                if (path != null && p != null) {
                    Store.savePlaylist(p.copy(coverPath = path))
                    deleteCoverFile(context, p.coverPath, keep = path)
                    state.toast("A new cover for “${p.name}”")
                }
            }
        }
    }
    var exportFor by remember { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        val id = exportFor
        exportFor = null
        val p = id?.let { Store.playlist(it) }
        val l = state.library
        if (uri != null && p != null && l != null) {
            scope.launch {
                val ok = PlaylistIo.exportOne(context, uri, p, l)
                state.toast(if (ok) "Playlist exported" else "Export failed")
            }
        }
    }
    val importPlaylists = rememberPlaylistImporter(state)
    val exportAll = rememberPlaylistExportAll(state)

    fun playTracks(tracks: List<Track>, ctx: PlayContext, shuffle: Boolean) {
        if (tracks.isEmpty()) {
            state.toast("Nothing to play here yet")
            return
        }
        SoundFx.play(SoundFx.Kind.SLIDE)
        state.play(if (shuffle) tracks.shuffled() else tracks, 0, ctx)
    }

    fun playSmart(list: SmartList, shuffle: Boolean, close: Boolean) {
        val l = state.library ?: return
        scope.launch {
            val tracks = withContext(Dispatchers.Default) {
                runCatching { SmartEngine.evaluate(list, l, Store.favourites(), Store.allStats()) }.getOrDefault(emptyList())
            }
            playTracks(tracks, smartContext(list), shuffle)
            if (close && tracks.isNotEmpty()) {
                ui.wallOpen = false
                ui.crateOpen = false
            }
        }
    }

    fun openMenu(e: WallEntry) {
        val l = state.library ?: return
        val items = ArrayList<LinerAction>()
        val title: String
        when (e) {
            is WallEntry.Mix -> {
                val p = e.playlist
                title = p.name
                val tracks = p.trackIds.mapNotNull { l.byId[it] }
                items += LinerAction("Play") {
                    playTracks(tracks, playlistContext(p), false)
                    if (tracks.isNotEmpty()) {
                        ui.wallOpen = false
                        ui.crateOpen = false
                    }
                }
                items += LinerAction("Shuffle") {
                    playTracks(tracks, playlistContext(p), true)
                    if (tracks.isNotEmpty()) {
                        ui.wallOpen = false
                        ui.crateOpen = false
                    }
                }
                items += LinerAction("Rename or reorder…") { ui.mixtape = p.id }
                items += LinerAction("Cover photo…") {
                    coverFor = p.id
                    coverPicker.launch(PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build())
                }
                if (p.coverPath != null) items += LinerAction("Use the collage") {
                    val old = Store.playlist(p.id)?.coverPath ?: p.coverPath
                    Store.savePlaylist(p.copy(coverPath = null))
                    deleteCoverFile(context, old)
                }
                items += LinerAction("Export as M3U8") {
                    exportFor = p.id
                    exporter.launch(PlaylistIo.safeFileName(p.name) + ".m3u8")
                }
                items += LinerAction("Delete") {
                    ui.choice = ChoiceRequest("Delete “${p.name}”?", listOf("Delete", "Keep it"), 1) { k ->
                        if (k == 0) {
                            val old = Store.playlist(p.id)?.coverPath
                            Store.deletePlaylist(p.id)
                            deleteCoverFile(context, old)
                            if (destKey(ui.wallDest) == e.key) ui.wallDest = null
                        }
                    }
                }
            }
            is WallEntry.Smart -> {
                val s = e.list
                title = s.name.ifBlank { "Untitled" }
                items += LinerAction("Play") { playSmart(s, shuffle = false, close = true) }
                items += LinerAction("Shuffle") { playSmart(s, shuffle = true, close = true) }
                if (s.preset) {
                    items += LinerAction("Edit a copy") { ui.smartEdit = s.copy(id = UUID.randomUUID().toString(), name = s.name + " (mine)", preset = false) }
                } else {
                    items += LinerAction("Edit the rules") { ui.smartEdit = s }
                    items += LinerAction("Delete") {
                        ui.choice = ChoiceRequest("Delete “$title”?", listOf("Delete", "Keep it"), 1) { k ->
                            if (k == 0) {
                                Store.deleteSmartList(s.id)
                                if (destKey(ui.wallDest) == e.key) ui.wallDest = null
                            }
                        }
                    }
                }
            }
            else -> return
        }
        view.haptic(HapticFeedbackConstants.LONG_PRESS)
        ui.choice = ChoiceRequest(title, items.map { it.label }, -1) { i -> items.getOrNull(i)?.perform?.invoke() }
    }

    fun onFrameTap(e: WallEntry, bounds: Rect) {
        when (e) {
            is WallEntry.Mix -> {
                view.haptic(HapticFeedbackConstants.CONFIRM)
                liftFrom = bounds
                ui.wallDest = CrateDest.PlaylistAt(e.playlist.id)
            }
            is WallEntry.Smart -> {
                view.haptic(HapticFeedbackConstants.CONFIRM)
                liftFrom = bounds
                ui.wallDest = CrateDest.SmartAt(e.list)
            }
            WallEntry.NewMix -> ui.mixtape = ""
            WallEntry.NewSmart -> ui.smartEdit = SmartList.blank()
        }
    }

    // The wall texture follows the scroll at 0.85×.
    val shift = remember { mutableFloatStateOf(0f) }
    val conn = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                shift.floatValue += consumed.y
                return Offset.Zero
            }
        }
    }
    val config = LocalConfiguration.current
    val screenW = with(dens) { config.screenWidthDp.dp.roundToPx() }
    val gallery = skin.spec.lower.gallery
    val wallImg = rememberSkinImage(skin.spec.id, gallery.image, screenW, (screenW / 3).coerceAtLeast(1))

    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        val cols = when {
            maxWidth >= 840.dp -> 4
            maxWidth >= 600.dp -> 3
            else -> 2
        }
        val topPad: Dp = with(dens) { WindowInsets.statusBars.getTop(dens).toDp() } + 70.dp
        WallTexture(wallImg, gallery.railY, look, shift, Modifier.fillMaxSize())

        val cell: @Composable (WallEntry, Modifier) -> Unit = { e, m ->
            WallCell(e, state, look, lifted = e.key == liftedKey, storeVersion = storeVersion, modifier = m, onTap = { b -> onFrameTap(e, b) }, onMenu = { openMenu(e) })
        }
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(conn),
            contentPadding = PaddingValues(top = topPad, bottom = 56.dp),
        ) {
            item(key = "h:mine") { WallHeading("Playlists", look) }
            wallRows(listOf<WallEntry>(WallEntry.NewMix) + mine.map { WallEntry.Mix(it) }, cols, cell)
            item(key = "h:smart") { WallHeading("Smart lists", look) }
            wallRows(listOf<WallEntry>(WallEntry.NewSmart) + smartLists.map { WallEntry.Smart(it) }, cols, cell)
            if (fromFiles.isNotEmpty()) {
                item(key = "h:imported") { WallHeading("Imported", look) }
                wallRows(fromFiles.map { WallEntry.Mix(it) }, cols, cell)
            }
            item(key = "h:import") {
                Box(Modifier.fillMaxWidth().padding(top = 18.dp), contentAlignment = Alignment.Center) {
                    BrassPlaque("Import playlists…") { importPlaylists() }
                }
            }
        }
        WallTopBar(look, onBack = { ui.wallOpen = false }, onImport = { importPlaylists() }, onExport = { exportAll() })

        val open = shown
        if (open != null) {
            LinerNotesLayer(state, look, lift, open, liftFrom)
        }
    }
}

private fun LazyListScope.wallRows(entries: List<WallEntry>, cols: Int, cell: @Composable (WallEntry, Modifier) -> Unit) {
    val rows = entries.chunked(cols)
    items(rows.size, key = { i -> "row:" + rows[i].first().key }, contentType = { "row" }) { i ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            for (e in rows[i]) cell(e, Modifier.weight(1f))
            repeat(cols - rows[i].size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/**
 * The wall: the skin's gallery art cover-cropped and tiled (mirrored) vertically, or a palette fallback; with a vignette.
 * v0.9 A: the tiles are recorded once in their own layer, two periods taller than the screen, and the parallax
 * only moves that layer ([shift] is read in the layer phase): scrolling no longer redraws the wall's images.
 */
@Composable
private fun WallTexture(img: ImageBitmap?, railY: Float, look: SettingsLook, shift: androidx.compose.runtime.MutableFloatState, modifier: Modifier) {
    // The strip below the rail (the plain wall), scaled to 1.5x the screen width and centred; its tile height
    // (one mirrored pair is the period) is known once the size is.
    val period = remember { floatArrayOf(0f) }
    Box(modifier.clipToBounds()) {
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = period[0]
                    translationY = if (img != null && p > 0f) {
                        val off = shift.floatValue * 0.85f
                        val m = off - floor(off / p) * p
                        m - p
                    } else {
                        0f
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val fallback = Brush.verticalGradient(listOf(look.stockHi, look.stock, look.stockLo))
                    val stripes = lerp(look.stock, Color.White, 0.04f)
                    val stripeStep = 26.dp.toPx()
                    var srcTop = 0
                    var srcH = 1
                    var tileW = w
                    var tileH = h
                    var dx = 0f
                    if (img != null) {
                        srcTop = (img.height * (railY + 0.12f).coerceIn(0f, 0.6f)).toInt()
                        srcH = ((img.height * 0.92f).toInt() - srcTop).coerceAtLeast(1)
                        val sc = w * 1.5f / img.width.coerceAtLeast(1)
                        tileW = img.width * sc
                        tileH = (srcH * sc).coerceAtLeast(1f)
                        dx = (w - tileW) / 2f
                    }
                    period[0] = if (img != null) tileH * 2f else 0f
                    val srcOffset = IntOffset(0, srcTop)
                    val srcSize = IntSize(img?.width ?: 1, srcH)
                    val dstSize = IntSize(tileW.roundToInt().coerceAtLeast(1), tileH.roundToInt() + 1)
                    // The layer moves by up to one period, so it holds the screen plus two periods of tiles.
                    val reach = h + tileH * 4f
                    onDrawBehind {
                        if (img == null || !img.isAlive()) {
                            drawRect(fallback)
                            var x = stripeStep / 2f
                            while (x < w) {
                                drawLine(stripes, Offset(x, 0f), Offset(x, h), 1f)
                                x += stripeStep
                            }
                        } else {
                            var j = 0
                            var y = 0f
                            while (y < reach) {
                                val dst = IntOffset(dx.roundToInt(), y.roundToInt())
                                if (j % 2 == 1) {
                                    scale(1f, -1f, Offset(w / 2f, y + tileH / 2f)) {
                                        drawImage(image = img, srcOffset = srcOffset, srcSize = srcSize, dstOffset = dst, dstSize = dstSize)
                                    }
                                } else {
                                    drawImage(image = img, srcOffset = srcOffset, srcSize = srcSize, dstOffset = dst, dstSize = dstSize)
                                }
                                y += tileH
                                j++
                            }
                        }
                    }
                },
        )
        Spacer(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val vignette = Brush.radialGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
                        Offset(size.width / 2f, size.height * 0.45f),
                        max(size.width, size.height) * 0.8f,
                    )
                    val veil = Color.Black.copy(alpha = 0.34f)
                    onDrawBehind {
                        drawRect(veil)
                        drawRect(vignette)
                    }
                },
        )
    }
}

/** A small-caps heading engraved on the wall, between two fine gold rules. */
@Composable
private fun WallHeading(text: String, look: SettingsLook) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, look.gold.copy(alpha = 0.6f)))))
        Box(Modifier.padding(horizontal = 14.dp)) {
            Text(text.uppercase(), color = Color.Black.copy(alpha = 0.6f), fontFamily = skin.body, fontSize = 11.sp, letterSpacing = 4.sp, modifier = Modifier.padding(top = 1.dp))
            Text(text.uppercase(), color = look.goldBright.copy(alpha = 0.9f), fontFamily = skin.body, fontSize = 11.sp, letterSpacing = 4.sp)
        }
        Box(Modifier.weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(look.gold.copy(alpha = 0.6f), Color.Transparent))))
    }
}

@Composable
private fun WallTopBar(look: SettingsLook, onBack: () -> Unit, onImport: () -> Unit, onExport: () -> Unit) {
    val skin = LocalSkin.current
    Box(
        Modifier
            .fillMaxWidth()
            .drawWithCache {
                val fade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Black.copy(alpha = 0.4f), Color.Transparent))
                onDrawBehind { drawRect(fade) }
            }
            .statusBarsPadding()
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { onBack() }
            Column(Modifier.weight(1f)) {
                Text("The listening room", color = look.ink, fontFamily = skin.display, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                SmallCaps("Playlists · smart lists", look.inkDim, size = 9.sp)
            }
            BrassPlaque("Import", compact = true) { onImport() }
            Spacer(Modifier.width(8.dp))
            BrassPlaque("Export", compact = true) { onExport() }
        }
    }
}

/** One framed sleeve on the wall: picture light, brass frame, the cover, the name plate and its count. */
@Composable
private fun WallCell(
    entry: WallEntry,
    state: AppState,
    look: SettingsLook,
    lifted: Boolean,
    storeVersion: Int,
    modifier: Modifier,
    onTap: (Rect) -> Unit,
    onMenu: () -> Unit,
) {
    val skin = LocalSkin.current
    val lib = state.library
    val bounds = remember { BoundsHolder() } // v0.9 A: bounds only when tapped
    val mixTracks = remember(entry.key, lib, storeVersion) {
        if (entry is WallEntry.Mix && lib != null) entry.playlist.trackIds.mapNotNull { lib.byId[it] } else emptyList()
    }
    // v0.9 A: a smart list is worked out once per library, store version and hour (not again each time its frame
    // scrolls back into view), so scrolling the listening room never waits on the smart-list engine.
    // 2.16.0: a Random list's frame is not reshuffled by every play (store-version bump).
    val smartKey = if (entry is WallEntry.Smart && lib != null) SmartTrackCache.key(entry.list, lib, if (entry.list.sort == SmartSort.RANDOM) 0 else storeVersion) else null
    val smartTracks by produceState<List<Track>?>(smartKey?.let { SmartTrackCache.peek(it) }, smartKey) {
        val e = entry
        val k = smartKey
        if (e is WallEntry.Smart && lib != null && k != null) {
            val cached = SmartTrackCache.peek(k)
            if (cached != null) {
                value = cached
            } else {
                val fresh = withContext(Dispatchers.Default) { runCatching { SmartEngine.evaluate(e.list, lib, Store.favourites(), Store.allStats()) }.getOrNull() }
                if (fresh != null) SmartTrackCache.put(k, fresh)
                value = fresh
            }
        } else {
            value = null
        }
    }
    val st = smartTracks
    val (name, line) = when (entry) {
        is WallEntry.Mix -> entry.playlist.name to songsAndTime(mixTracks.size, mixTracks.sumOf { it.durationMs })
        is WallEntry.Smart -> entry.list.name.ifBlank { "Untitled" } to (if (st == null) "Listening…" else songsAndTime(st.size, st.sumOf { it.durationMs }))
        WallEntry.NewMix -> "New playlist" to "Build a mixtape"
        WallEntry.NewSmart -> "New smart list" to "Write its rules"
    }
    BoxWithConstraints(modifier.padding(horizontal = 8.dp)) {
        val frame = maxWidth * 0.84f
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(30.dp))
            Box(
                Modifier
                    .size(frame)
                    .trackBounds(bounds)
                    .graphicsLayer { alpha = if (lifted) 0f else 1f }
                    .pictureLight(look) { 0.7f }
                    .brassFrame(look, frame * 0.045f)
                    .tapAndHold(onTap = { onTap(bounds.rect()) }, onLongPress = { onMenu() }),
            ) {
                when (entry) {
                    is WallEntry.Mix -> if (lib != null) PlaylistCover(entry.playlist, lib, Modifier.fillMaxSize()) else Spacer(Modifier.fillMaxSize().background(placeholderBrush(name)))
                    is WallEntry.Smart -> TrackCollage(smartTracks ?: emptyList(), name, Modifier.fillMaxSize())
                    else -> EmptyFrame(look, Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.height(10.dp))
            NamePlate(name, look, Modifier.widthIn(max = frame))
            Spacer(Modifier.height(4.dp))
            Text(line, color = look.ink.copy(alpha = 0.68f), fontFamily = skin.body, fontSize = 10.sp, letterSpacing = 0.6.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 final2: "123 songs · 1 h 52 min" was cut mid-glyph in a cover-screen cell at font 1.3
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** v0.9 A: smart-list results for the wall's frames, by list, rules, library, store version and hour. */
private object SmartTrackCache {
    private val cache = android.util.LruCache<String, List<Track>>(96)

    fun key(list: SmartList, lib: Library, storeVersion: Int): String {
        val hour = System.currentTimeMillis() / 3_600_000L
        return list.id + "|" + list.hashCode() + "|" + System.identityHashCode(lib) + "|" + storeVersion + "|" + hour
    }

    @Synchronized
    fun peek(key: String): List<Track>? = cache.get(key)

    @Synchronized
    fun put(key: String, tracks: List<Track>) {
        cache.put(key, tracks)
    }
}

/** 2.16.0: a smart list's tracks from the wall's cache (a Random list is not reshuffled by each play). */
internal fun smartCacheKey(list: SmartList, lib: Library, storeVersion: Int): String =
    SmartTrackCache.key(list, lib, if (list.sort == SmartSort.RANDOM) 0 else storeVersion)

/** 2.16.0: the smart list's tracks, cached by [smartCacheKey]; worked out off the main thread when not cached. */
internal suspend fun smartTracksCached(list: SmartList, lib: Library, storeVersion: Int): List<Track> {
    val k = smartCacheKey(list, lib, storeVersion)
    SmartTrackCache.peek(k)?.let { return it }
    val fresh = withContext(Dispatchers.Default) {
        runCatching { SmartEngine.evaluate(list, lib, Store.favourites(), Store.allStats()) }.getOrNull()
    } ?: return emptyList()
    SmartTrackCache.put(k, fresh)
    return fresh
}

/** 2.16.0: a smart list's cover, the same collage its frame shows on the wall (for the room's lower sleeve row). */
@Composable
internal fun SmartListCover(list: SmartList, lib: Library, storeVersion: Int, modifier: Modifier = Modifier) {
    val k = smartCacheKey(list, lib, storeVersion)
    val tracks by produceState(SmartTrackCache.peek(k), k) { value = smartTracksCached(list, lib, storeVersion) }
    TrackCollage(tracks ?: emptyList(), list.name.ifBlank { "Untitled" }, modifier)
}

/** An empty frame's velvet backing with a gold plus. */
@Composable
private fun EmptyFrame(look: SettingsLook, modifier: Modifier) {
    Canvas(modifier.background(Brush.radialGradient(listOf(lerp(look.stock, Color.White, 0.06f), lerp(look.stock, Color.Black, 0.35f))))) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension * 0.14f
        val sw = max(1.5f, size.minDimension * 0.02f)
        drawLine(Color.Black.copy(alpha = 0.5f), c + Offset(-r, 1.5f), c + Offset(r, 1.5f), sw, StrokeCap.Round)
        drawLine(Color.Black.copy(alpha = 0.5f), c + Offset(0f, -r + 1.5f), c + Offset(0f, r + 1.5f), sw, StrokeCap.Round)
        drawLine(look.goldBright, c + Offset(-r, 0f), c + Offset(r, 0f), sw, StrokeCap.Round)
        drawLine(look.goldBright, c + Offset(0f, -r), c + Offset(0f, r), sw, StrokeCap.Round)
    }
}

/** A tiny engraved brass name plate: the name in the serif, in small capitals. */
@Composable
private fun NamePlate(name: String, look: SettingsLook, modifier: Modifier) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(2.dp)
    Box(
        modifier
            .softShadow(2.dp, 0.3f) // v0.9 A
            .clip(shape)
            .background(Brush.verticalGradient(listOf(lerp(look.goldBright, Color.White, 0.15f), look.gold, look.goldDeep)))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.uppercase(),
            color = Color(0xFF22180A),
            fontFamily = skin.display,
            fontSize = 10.sp,
            letterSpacing = 1.4.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = Shadow(Color.White.copy(alpha = 0.4f), Offset(0f, 1f), 0f)),
        )
    }
}

/** A slim brass picture light above the frame, its warm pool on the wall and a wash over the art's top. */
internal fun Modifier.pictureLight(look: SettingsLook, strength: () -> Float): Modifier = this.drawWithCache {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    val hoodW = w * 0.42f
    val hoodH = max(4f, h * 0.045f)
    val hoodY = -h * 0.08f
    val hood = Path().apply {
        moveTo(cx - hoodW * 0.42f, hoodY - hoodH * 0.5f)
        lineTo(cx + hoodW * 0.42f, hoodY - hoodH * 0.5f)
        lineTo(cx + hoodW * 0.5f, hoodY + hoodH * 0.5f)
        lineTo(cx - hoodW * 0.5f, hoodY + hoodH * 0.5f)
        close()
    }
    val brass = Brush.horizontalGradient(listOf(look.goldDeep, look.goldBright, look.gold, look.goldDeep), cx - hoodW / 2f, cx + hoodW / 2f)
    val armW = max(1.5f, w * 0.012f)
    val armTop = Offset(cx - armW / 2f, hoodY - hoodH * 0.5f - h * 0.05f)
    val armSize = Size(armW, h * 0.05f + 1f)
    val poolR = w * 0.75f
    val poolC = Offset(cx, hoodY)
    val pool = Brush.radialGradient(listOf(look.glow.copy(alpha = 0.26f), look.glow.copy(alpha = 0.07f), Color.Transparent), poolC, poolR)
    val wash = Brush.verticalGradient(listOf(look.glow.copy(alpha = 0.2f), Color.Transparent), 0f, h * 0.5f)
    val lip = Brush.horizontalGradient(listOf(Color.Transparent, look.glow, Color.Transparent), cx - hoodW / 2f, cx + hoodW / 2f)
    val lipW = max(1f, h * 0.008f)
    val lipA = Offset(cx - hoodW * 0.48f, hoodY + hoodH * 0.5f)
    val lipB = Offset(cx + hoodW * 0.48f, hoodY + hoodH * 0.5f)
    onDrawWithContent {
        val k = strength().coerceIn(0f, 1f)
        withTransform({ scale(1f, 0.85f, poolC) }) { drawCircle(pool, poolR, poolC, alpha = k) }
        drawContent()
        drawRect(wash, alpha = k)
        drawRect(brass, armTop, armSize)
        drawPath(hood, brass)
        drawLine(lip, lipA, lipB, lipW, alpha = 0.5f + 0.5f * k)
    }
}

/** A thin bevelled brass frame in the skin's metal; the content sits inside it. */
internal fun Modifier.brassFrame(look: SettingsLook, thickness: Dp): Modifier = this
    .softShadow(10.dp) // v0.9 A: a prerendered soft shadow (was Modifier.shadow: one RenderThread shadow per frame)
    .drawWithCache {
        val t = thickness.toPx()
        val w = size.width
        val h = size.height
        val brass = Brush.linearGradient(listOf(look.goldBright, look.gold, look.goldDeep, look.gold, look.goldBright), Offset.Zero, Offset(w, h))
        val hi = Color.White.copy(alpha = 0.45f)
        val lo = Color.Black.copy(alpha = 0.5f)
        val lw = max(1f, t * 0.18f)
        val moulding = Stroke(max(1f, t * 0.1f))
        val mouldColor = Color.Black.copy(alpha = 0.2f)
        onDrawWithContent {
            drawRect(brass)
            drawContent()
            // The opening's lip: shadow above and left, light below and right.
            drawLine(lo, Offset(t, t), Offset(w - t, t), lw)
            drawLine(lo, Offset(t, t), Offset(t, h - t), lw)
            drawLine(hi, Offset(t, h - t), Offset(w - t, h - t), lw * 0.7f)
            drawLine(hi, Offset(w - t, t), Offset(w - t, h - t), lw * 0.7f)
            // The outer bevel: light top and left, dark bottom and right.
            drawLine(hi, Offset(0f, 0.5f), Offset(w, 0.5f), lw)
            drawLine(hi, Offset(0.5f, 0f), Offset(0.5f, h), lw)
            drawLine(lo, Offset(0f, h - 0.5f), Offset(w, h - 0.5f), lw)
            drawLine(lo, Offset(w - 0.5f, 0f), Offset(w - 0.5f, h), lw)
            drawRect(mouldColor, Offset(t * 0.45f, t * 0.45f), Size(w - t * 0.9f, h - t * 0.9f), style = moulding)
        }
    }
    .padding(thickness)

/** A brass plaque button with engraved lettering (Play, Shuffle, Import…), in the skin's metal. */
@Composable
internal fun BrassPlaque(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, compact: Boolean = false, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val pal = skin.spec.palette
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .shadow(3.dp, shape)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(lerp(pal.accentBright, Color.White, 0.18f), pal.accent, lerp(pal.accent, Color.Black, 0.35f))))
            .tap {
                if (enabled) {
                    view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                }
            }
            .padding(horizontal = if (compact) 11.dp else 20.dp, vertical = if (compact) 5.dp else 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text.uppercase(),
            color = Color(0xFF2B1E0A),
            fontFamily = skin.display,
            fontSize = if (compact) 11.sp else 13.sp,
            letterSpacing = 2.sp,
            maxLines = 1,
            style = TextStyle(shadow = Shadow(Color.White.copy(alpha = 0.45f), Offset(0f, 1.2f), 0f)),
        )
    }
}

// ---------------------------------------------------------------- Covers

/** A playlist sleeve: the chosen photo, or a 2×2 collage of album art. */
@Composable
fun PlaylistCover(playlist: Playlist, lib: Library, modifier: Modifier = Modifier) {
    // v0.9 A: a cover photo is decoded once (off the main thread) and kept, not again each time it scrolls into view.
    val photo by produceState<ImageBitmap?>(playlist.coverPath?.let { CoverPhotos.peek(it) }, playlist.coverPath) {
        val path = playlist.coverPath
        value = if (path == null) {
            null
        } else {
            CoverPhotos.peek(path) ?: withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = File(path).readBytes()
                    com.ondelune.player.library.ArtCache.decodeSampled(bytes, 384)?.asImageBitmap()
                }.getOrNull()
            }?.also { CoverPhotos.put(path, it) }
        }
    }
    val p = photo
    if (p != null) {
        Box(modifier.clip(RoundedCornerShape(3.dp))) {
            Image(p, contentDescription = playlist.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    } else {
        val tracks = remember(playlist.trackIds, lib) { playlist.trackIds.mapNotNull { lib.byId[it] } }
        TrackCollage(tracks, playlist.name, modifier.clip(RoundedCornerShape(3.dp)))
    }
}

/** A 2×2 collage of the first four albums among [tracks]; a placeholder gradient when there are none. */
@Composable
fun TrackCollage(tracks: List<Track>, seed: String, modifier: Modifier = Modifier) {
    val picks = remember(tracks) { tracks.distinctBy { it.albumId }.take(4) }
    Box(modifier.background(placeholderBrush(seed))) {
        if (picks.isNotEmpty()) {
            Column(Modifier.fillMaxSize()) {
                for (row in 0 until 2) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        for (col in 0 until 2) {
                            val t = picks[(row * 2 + col) % picks.size]
                            CachedSleeve(t.albumId, t, t.album, Modifier.weight(1f).fillMaxHeight(), corner = 0.dp) // v0.9 A
                        }
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.MOON, Color.White.copy(alpha = 0.55f), 22.dp)
            }
        }
    }
}

// ---------------------------------------------------------------- The liner notes

private val LINE_H = 46.dp
private const val PAPER_TOP = 0
private const val PAPER_MID = 1
private const val PAPER_BOTTOM = 2

/** The paper, the inks and the gold rule of the liner notes. */
@Immutable
internal class LinerInk(
    val paper: Color,
    val paperEdge: Color,
    val ink: Color,
    val inkDim: Color,
    val accent: Color,
    val rule: Color,
)

@Composable
internal fun rememberLinerInk(): LinerInk {
    val skin = LocalSkin.current
    return remember(skin) {
        val metal = skin.spec.palette.accent
        LinerInk(
            paper = Color(0xFFF2E8D4),
            paperEdge = Color(0xFFE3D4B6),
            ink = Color(0xFF2A2218),
            inkDim = Color(0xFF76695A),
            accent = lerp(metal, Color(0xFF4A2E06), 0.42f),
            rule = lerp(metal, Color(0xFF6B4E1E), 0.25f),
        )
    }
}

/** Reordering a playlist's lines: a handle appears on long-press; dropping a line saves the new order. */
internal class LinerReorder {
    var active by mutableStateOf(false)
    var dragIndex by mutableIntStateOf(-1)
    var dragOffset by mutableFloatStateOf(0f)
    var onMove: (Int, Int) -> Unit = { _, _ -> }
}

/** A tiny paper-grain tile, generated once, drawn repeated at low alpha. */
private object PaperGrain {
    val brush: ShaderBrush by lazy {
        val n = 96
        val px = IntArray(n * n)
        val rnd = java.util.Random(11L)
        for (k in px.indices) {
            val g = if (rnd.nextBoolean()) 255 else 0
            val a = 30 + rnd.nextInt(140)
            px[k] = (a shl 24) or (g shl 16) or (g shl 8) or g
        }
        val bmp = android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888)
        ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
}

/** v0.9 A: one slice's paths and brushes, shared by every line of the same size (lines entering a scroll build nothing). */
private class PaperSlice(
    val shape: Path,
    val left: Brush,
    val right: Brush,
    val topShadow: Brush,
    val bottomShadow: Brush,
    val face: Brush,
    val r: Float,
    val sh: Float,
    val sideTop: Float,
    val sideH: Float,
)

private object PaperSlices {
    private val map = HashMap<String, PaperSlice>()

    @Synchronized
    fun get(key: String, build: () -> PaperSlice): PaperSlice {
        map[key]?.let { return it }
        if (map.size > 24) map.clear()
        val made = build()
        map[key] = made
        return made
    }
}

/** One slice of the cream card (its top, a line, or its foot): paper, grain, rounded ends and a soft shadow. */
private fun Modifier.paper(ink: LinerInk, part: Int): Modifier = this.drawWithCache {
    val w = size.width
    val h = size.height
    val key = "" + w.roundToInt() + "x" + h.roundToInt() + ":" + part + ":" + ink.paper.hashCode() + ":" + ink.paperEdge.hashCode() + ":" + density
    val p = PaperSlices.get(key) {
        val r = 10.dp.toPx()
        val sh = 9.dp.toPx()
        val top = if (part == PAPER_TOP) CornerRadius(r) else CornerRadius.Zero
        val bottom = if (part == PAPER_BOTTOM) CornerRadius(r) else CornerRadius.Zero
        val shape = Path().apply {
            addRoundRect(
                RoundRect(
                    0f, 0f, w, h,
                    topLeftCornerRadius = top,
                    topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom,
                    bottomLeftCornerRadius = bottom,
                ),
            )
        }
        val sideTop = if (part == PAPER_TOP) r else 0f
        val sideH = (h - sideTop - (if (part == PAPER_BOTTOM) r else 0f)).coerceAtLeast(0f)
        PaperSlice(
            shape = shape,
            left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.26f)), -sh, 0f),
            right = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.26f), Color.Transparent), w, w + sh),
            topShadow = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.2f)), -sh, 0f),
            bottomShadow = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.32f), Color.Transparent), h, h + sh * 1.4f),
            face = Brush.horizontalGradient(listOf(ink.paperEdge, ink.paper, ink.paper, ink.paperEdge), 0f, w),
            r = r,
            sh = sh,
            sideTop = sideTop,
            sideH = sideH,
        )
    }
    onDrawBehind {
        drawRect(p.left, Offset(-p.sh, p.sideTop), Size(p.sh, p.sideH))
        drawRect(p.right, Offset(w, p.sideTop), Size(p.sh, p.sideH))
        if (part == PAPER_TOP) drawRect(p.topShadow, Offset(p.r, -p.sh), Size((w - 2 * p.r).coerceAtLeast(0f), p.sh))
        if (part == PAPER_BOTTOM) drawRect(p.bottomShadow, Offset(p.r * 0.5f, h), Size((w - p.r).coerceAtLeast(0f), p.sh * 1.4f))
        drawPath(p.shape, p.face)
        drawPath(p.shape, PaperGrain.brush, alpha = 0.08f)
    }
}

/**
 * The liner notes as lazy-list items: a header (brass Play and Shuffle plaques, the name in the display
 * serif, the count in small caps, a gold hairline), one line per track, and the card's foot.
 */
internal fun LazyListScope.linerNotes(
    key: String,
    title: String,
    caption: String,
    byline: String?,
    note: String?,
    tracks: List<Track>,
    context: PlayContext?,
    state: AppState,
    ink: LinerInk,
    reorder: LinerReorder?,
    plaques: List<LinerAction>,
    onPlay: (List<Track>, Int) -> Unit,
) {
    item(key = "$key:head") { LinerHeader(title, caption, byline, note, tracks, ink, plaques, onPlay) }
    if (tracks.isEmpty()) {
        item(key = "$key:empty") {
            val skin = LocalSkin.current
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).paper(ink, PAPER_MID).padding(22.dp)) {
                Text("Nothing on this side yet.", color = ink.inkDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
            }
        }
    }
    itemsIndexed(tracks, key = { i, t -> "$key:$i:${t.id}" }, contentType = { _, _ -> "liner" }) { i, t ->
        LinerLine(i, t, tracks, context, state, ink, reorder, onPlay)
    }
    item(key = "$key:foot") { Spacer(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(28.dp).paper(ink, PAPER_BOTTOM)) }
}

@Composable
private fun LinerHeader(
    title: String,
    caption: String,
    byline: String?,
    note: String?,
    tracks: List<Track>,
    ink: LinerInk,
    plaques: List<LinerAction>,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val skin = LocalSkin.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .paper(ink, PAPER_TOP)
            .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            BrassPlaque("Play", enabled = tracks.isNotEmpty()) { onPlay(tracks, 0) }
            BrassPlaque("Shuffle", enabled = tracks.size > 1) { onPlay(tracks.shuffled(), 0) }
        }
        // v0.8: the extra actions (Queue, More, Rules…) on a second, smaller row, so a phone never clips them.
        if (plaques.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                for (a in plaques) BrassPlaque(a.label, compact = true) { a.perform() }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            title,
            color = ink.ink,
            fontFamily = skin.display,
            fontSize = 30.sp,
            lineHeight = 34.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (byline != null) {
            Text(byline, color = ink.inkDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: long bylines cut off without an ellipsis
        }
        Spacer(Modifier.height(4.dp))
        Text(caption.uppercase(), color = ink.inkDim, fontFamily = skin.body, fontSize = 10.sp, letterSpacing = 2.6.sp, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        Hairline(ink.rule)
        if (note != null) {
            Text(note, color = ink.inkDim, fontFamily = skin.body, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** "3  Title · Artist ........ HR 4:12": old-style numbers, serif, dotted leaders, tabular duration. */
@Composable
private fun LinerLine(
    i: Int,
    t: Track,
    tracks: List<Track>,
    context: PlayContext?,
    state: AppState,
    ink: LinerInk,
    reorder: LinerReorder?,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val ctx = state.playContext
    val current = context != null && ctx != null && ctx.kind == context.kind && ctx.id == context.id && state.now.mediaId == t.id.toString()
    val dragging = reorder != null && reorder.dragIndex == i
    val rowPx = with(LocalDensity.current) { LINE_H.toPx() }
    val textW = remember { mutableFloatStateOf(0f) }
    val color = if (current) ink.accent else ink.ink
    Row(
        Modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer {
                translationY = if (dragging) (reorder?.dragOffset ?: 0f) else 0f
                shadowElevation = if (dragging) 8.dp.toPx() else 0f
            }
            .padding(horizontal = 16.dp)
            .height(LINE_H)
            .paper(ink, PAPER_MID)
            .tapAndHold(
                onTap = { onPlay(tracks, i) },
                onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    state.ui.menu = MenuTarget(t, null)
                    if (reorder != null) reorder.active = true
                },
            )
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            when {
                reorder != null && reorder.active -> Box(
                    Modifier
                        .size(28.dp)
                        .pointerInput(i, tracks.size) {
                            detectDragGestures(
                                onDragStart = {
                                    reorder.dragIndex = i
                                    reorder.dragOffset = 0f
                                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                },
                                onDragEnd = {
                                    val to = (i + (reorder.dragOffset / rowPx).roundToInt()).coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
                                    reorder.dragIndex = -1
                                    reorder.dragOffset = 0f
                                    if (to != i) reorder.onMove(i, to)
                                },
                                onDragCancel = {
                                    reorder.dragIndex = -1
                                    reorder.dragOffset = 0f
                                },
                            ) { change, amount ->
                                change.consume()
                                reorder.dragOffset += amount.y
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(16.dp)) { drawGlyph(Glyph.DRAG, ink.inkDim, 1.4.dp.toPx()) }
                }
                current -> Canvas(Modifier.size(13.dp)) { drawGlyph(Glyph.MOON, ink.accent, 1f) }
                else -> Text(
                    "${i + 1}",
                    color = ink.inkDim,
                    fontFamily = skin.display,
                    fontSize = 15.sp,
                    style = TextStyle(fontFeatureSettings = "onum"),
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                // Dotted leaders from the end of the title to the duration (v0.9 A: worked out once, one draw call).
                .dottedLeader(ink.inkDim, 0.7f, textW, dot = 0.7.dp, step = 4.dp, dy = 5.dp, gap = 6.dp, endInset = 2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "${t.title} · ${t.artist}",
                color = color,
                fontFamily = skin.display,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { textW.floatValue = it.size.width.toFloat() },
                modifier = Modifier.padding(end = 18.dp),
            )
        }
        HiResBadge(t, small = true)
        Spacer(Modifier.width(6.dp))
        Text(
            formatTime(t.durationMs),
            color = if (current) ink.accent else ink.inkDim,
            fontFamily = skin.body,
            fontSize = 12.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

/** The lifted frame and its liner notes over the dimmed wall; the frame shrinks as the notes scroll. */
@Composable
private fun LinerNotesLayer(state: AppState, look: SettingsLook, lift: Animatable<Float, AnimationVector1D>, dest: CrateDest, from: Rect) {
    val ui = state.ui
    val lib = state.library ?: return
    val view = LocalView.current
    val storeVersion by Store.version.collectAsState()
    val ink = rememberLinerInk()
    val playlist = remember(storeVersion, dest) { (dest as? CrateDest.PlaylistAt)?.let { Store.playlist(it.id) } }
    val smart = remember(storeVersion, dest) {
        (dest as? CrateDest.SmartAt)?.list?.let { l -> if (l.preset) l else Store.smartLists().firstOrNull { it.id == l.id } ?: l }
    }
    val playlistTracks = remember(playlist, lib) { playlist?.trackIds?.mapNotNull { lib.byId[it] } ?: emptyList() }
    // 2.16.0: the open list keeps the order it was evaluated in for this visit: plays no longer re-run it (Random lists
    // reshuffled under the finger); it re-runs only when its rules, the library or the favourites change, with one
    // shuffle seed per open.
    val openSeed = remember(dest) { System.nanoTime() }
    val favSet = remember(storeVersion) { Store.favourites() }
    val smartTracks by produceState<List<Track>?>(null, smart, lib, favSet) {
        val s = smart
        value = if (s == null) null else withContext(Dispatchers.Default) {
            runCatching { SmartEngine.evaluate(s, lib, favSet, Store.allStats(), openSeed) }.getOrDefault(emptyList())
        }
    }
    val tracks: List<Track> = if (playlist != null) playlistTracks else smartTracks ?: emptyList()
    val title = playlist?.name ?: smart?.name?.ifBlank { "Untitled" } ?: "This playlist is gone"
    val ctx: PlayContext? = when {
        playlist != null -> playlistContext(playlist)
        smart != null -> smartContext(smart)
        else -> null
    }
    val reorder = remember(playlist?.id) { if (playlist != null) LinerReorder() else null }
    reorder?.onMove = { a, b ->
        val p = playlist?.id?.let { Store.playlist(it) }
        if (p != null) {
            val present = p.trackIds.filter { lib.byId.containsKey(it) }.toMutableList()
            val missing = p.trackIds.filter { !lib.byId.containsKey(it) }
            if (a in present.indices && b in present.indices) {
                val moved = present.removeAt(a)
                present.add(b, moved)
                Store.savePlaylist(p.copy(trackIds = present + missing))
            }
        }
    }
    val plaques: List<LinerAction> = remember(smart) {
        val s = smart
        when {
            s == null -> emptyList<LinerAction>()
            s.preset -> listOf(LinerAction("Edit a copy") { ui.smartEdit = s.copy(id = UUID.randomUUID().toString(), name = s.name + " (mine)", preset = false) })
            else -> listOf(LinerAction("Rules") { ui.smartEdit = s })
        }
    }
    val note = if (smart != null && smart.rules.any { it.field == RuleField.MOOD }) {
        "Moods weigh loudness, brightness, tempo and pulse, your listening habits and the hour. Tracks not yet listened to by the mood engine use their tags."
    } else {
        null
    }
    val caption = if (smart != null && smartTracks == null) "Listening…" else songsAndTime(tracks.size, tracks.sumOf { it.durationMs })

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val top = WindowInsets.statusBars.getTop(dens).toFloat() + with(dens) { 64.dp.toPx() }
        val full = min(wPx * 0.6f, hPx * 0.32f).coerceAtLeast(1f)
        val gap = with(dens) { 26.dp.toPx() }
        val headerPx = top + full + gap
        val minFrame = full * 0.4f
        val fullDp = with(dens) { full.toDp() }
        val headerDp = with(dens) { headerPx.toDp() }
        val listState = rememberLazyListState()
        // v1.0.11: the "Now playing" tag scrolls to the song (+2: the top spacer and the liner header).
        FocusTrackEffect(state, listPlace(dest), listState, tracks, 2)

        // The room dims around the lifted frame; the wall stays out of reach while it is up.
        Spacer(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { ui.wallDest = null } }
                .drawBehind { drawRect(Color.Black, alpha = 0.68f * lift.value) },
        )
        // The frame comes forward from its place on the wall to the top of the screen.
        Box(
            Modifier
                .size(fullDp)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    val scroll = if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else headerPx
                    val sizeNow = (headerPx - scroll - gap - top).coerceIn(minFrame, full)
                    val e = lift.value
                    val known = from.width > 1f
                    val fs = if (known) from.width else full * 0.5f
                    val fx = if (known) from.left else (wPx - fs) / 2f
                    val fy = if (known) from.top else hPx
                    val s = fs + (sizeNow - fs) * e
                    translationX = fx + ((wPx - sizeNow) / 2f - fx) * e
                    translationY = fy + (top - fy) * e
                    scaleX = s / full
                    scaleY = s / full
                }
                .pictureLight(look) { 0.7f + 0.3f * lift.value }
                .brassFrame(look, fullDp * 0.045f),
        ) {
            when {
                playlist != null -> PlaylistCover(playlist, lib, Modifier.fillMaxSize())
                else -> TrackCollage(tracks, title, Modifier.fillMaxSize())
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = (1f - lift.value) * hPx * 0.45f
                    alpha = ((lift.value - 0.25f) / 0.75f).coerceIn(0f, 1f)
                },
        ) {
            item(key = "top") { Spacer(Modifier.fillMaxWidth().height(headerDp)) }
            linerNotes(
                key = destKey(dest) ?: "list",
                title = title,
                caption = caption,
                byline = null,
                note = note,
                tracks = tracks,
                context = ctx,
                state = state,
                ink = ink,
                reorder = reorder,
                plaques = plaques,
            ) { list, i ->
                if (ctx != null && list.isNotEmpty()) {
                    view.haptic(HapticFeedbackConstants.CONFIRM)
                    SoundFx.play(SoundFx.Kind.SLIDE)
                    state.play(list, i, ctx)
                }
            }
            item(key = "end") { Spacer(Modifier.height(72.dp)) }
        }
        Box(Modifier.statusBarsPadding().padding(start = 6.dp, top = 6.dp).graphicsLayer { alpha = lift.value }) {
            GlyphIcon(Glyph.BACK, look.goldBright, 18.dp) { ui.wallDest = null }
        }
        // v1.0.11: the "Now playing" tag, top right; another list's song opens its album instead.
        NowPlayingTag(
            state,
            look,
            Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(end = 12.dp, top = 12.dp)
                .graphicsLayer { alpha = lift.value },
            onTap = {
                val t = state.current
                if (t != null && tracks.any { it.id == t.id }) focusTrackIn(state, listPlace(dest), t.id) else openPlayingAlbum(state)
            },
        )
    }
}

// ---------------------------------------------------------------- v0.8 · C — The wall (the browse screen)

/*
 * The listening room's wall as the way into the music: playlists first, then the favourite and most-played
 * records, hung in a salon arrangement (mixed sizes) between the plate's "top" and "bottom", each under a
 * brass picture light in the room's own frame (gilt, black lacquer, walnut or slim chrome), with a small
 * engraved caption. Pan sideways for more. Brass plaques on the ledge open the engraved directory panel.
 * Without the room's wall plate (wall_phone.webp, wall_unfolded.webp) the v0.7 wall backdrop is used.
 */

private const val FRAME_GILT = 0
private const val FRAME_LACQUER = 1
private const val FRAME_WALNUT = 2
private const val FRAME_CHROME = 3

private fun frameStyleFor(id: String): Int = when (id) {
    "gramophone", "salon", "shanghai" -> FRAME_GILT
    "noir", "midnight" -> FRAME_LACQUER
    "study", "kissa" -> FRAME_WALNUT
    "modern", "studio" -> FRAME_CHROME
    else -> FRAME_GILT
}

/** A picture frame in the room's material; the gilt one is the v0.7 brass frame. The content sits inside it. */
private fun Modifier.roomFrame(style: Int, look: SettingsLook, thickness: Dp): Modifier {
    if (style == FRAME_GILT) return this.brassFrame(look, thickness)
    val t = if (style == FRAME_CHROME) thickness * 0.55f else thickness
    return this
        .softShadow(10.dp) // v0.9 A: prerendered (frames pan; no RenderThread shadow per frame)
        .drawWithCache {
            val tp = t.toPx()
            val w = size.width
            val h = size.height
            val colors = when (style) {
                FRAME_LACQUER -> listOf(Color(0xFF2C2C31), Color(0xFF060607), Color(0xFF1C1C20), Color(0xFF020202), Color(0xFF26262A))
                FRAME_WALNUT -> listOf(Color(0xFF6E4728), Color(0xFF3B2414), Color(0xFF5C3A20), Color(0xFF2A190C), Color(0xFF64412A))
                else -> listOf(Color(0xFFF0F2F5), Color(0xFF8E939B), Color(0xFFD8DCE2), Color(0xFF686D75), Color(0xFFE4E7EB))
            }
            val face = Brush.linearGradient(colors, Offset.Zero, Offset(w, h))
            val hi = Color.White.copy(alpha = if (style == FRAME_LACQUER) 0.22f else 0.35f)
            val lo = Color.Black.copy(alpha = 0.5f)
            val lw = max(1f, tp * 0.16f)
            // Black lacquer keeps a fine gold fillet at the opening; walnut a dark rebate.
            val fillet = if (style == FRAME_LACQUER) look.gold.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.45f)
            val filletW = max(1f, tp * 0.12f)
            val filletStroke = Stroke(filletW)
            onDrawWithContent {
                drawRect(face)
                drawContent()
                drawRect(fillet, Offset(tp - filletW, tp - filletW), Size(w - 2 * tp + 2 * filletW, h - 2 * tp + 2 * filletW), style = filletStroke)
                drawLine(hi, Offset(0f, 0.5f), Offset(w, 0.5f), lw)
                drawLine(hi, Offset(0.5f, 0f), Offset(0.5f, h), lw)
                drawLine(lo, Offset(0f, h - 0.5f), Offset(w, h - 0.5f), lw)
                drawLine(lo, Offset(w - 0.5f, 0f), Offset(w - 0.5f, h), lw)
            }
        }
        .padding(t)
}

private sealed class SalonEntry(val key: String, val name: String, val kind: String) {
    class Mix(val playlist: Playlist) : SalonEntry("p:" + playlist.id, playlist.name, "Playlist")
    class Record(val album: Album, kind: String) : SalonEntry("a:" + album.id, album.title, kind)
}

/** One frame's place on the wall (screen pixels, before the pan). */
private class SalonSlot(val x: Float, val y: Float, val side: Float)

/**
 * A salon hang: a big frame, two stacked, two stacked, a medium one, two stacked… each column centred in the
 * band [top, bottom] with room for its picture light above and its caption below.
 */
private fun salonLayout(count: Int, top: Float, bottom: Float, screenW: Float, margin: Float, caption: Float): List<SalonSlot> {
    val out = ArrayList<SalonSlot>(count)
    val band = (bottom - top).coerceAtLeast(caption * 3f)
    val light = 0.14f
    val single = ((band - caption) / (1f + light)).coerceAtLeast(10f)
    val pairRoom = ((band - caption * 2f - caption * 0.5f) / (1f + light) / 1f).coerceAtLeast(10f)
    val gapX = max(margin * 0.8f, single * 0.1f)
    val big = min(single * 0.8f, screenW * 0.5f)
    val medium = min(single * 0.6f, screenW * 0.4f)
    val pattern = intArrayOf(1, 2, 2, 1, 2)
    val pairs = arrayOf(floatArrayOf(0.5f, 0.42f), floatArrayOf(0.4f, 0.52f), floatArrayOf(0.46f, 0.46f))
    var x = margin
    var k = 0
    var col = 0
    while (k < count) {
        val kind = pattern[col % pattern.size]
        if (kind == 1 || k == count - 1) {
            val side = if (col % 2 == 0) big else medium
            val total = side * (1f + light) + caption
            val nudge = if (col % 4 == 3) band * 0.04f else -band * 0.02f
            val y = top + (band - total) / 2f + side * light + nudge
            out += SalonSlot(x, y.coerceAtLeast(top + side * light), side)
            x += side + gapX
            k += 1
        } else {
            val pr = pairs[col % pairs.size]
            val a = min(pairRoom * pr[0], screenW * 0.36f)
            val b = min(pairRoom * pr[1], screenW * 0.36f)
            val w = max(a, b)
            val total = a * (1f + light) + caption + caption * 0.5f + b * (1f + light) + caption
            val y0 = top + (band - total) / 2f
            val ax = x + (w - a) / 2f + (if (col % 2 == 0) w * 0.04f else -w * 0.04f).coerceIn(-(w - a) / 2f - 1f, (w - a) / 2f + 1f)
            val bx = x + (w - b) / 2f
            out += SalonSlot(ax, y0 + a * light, a)
            out += SalonSlot(bx, y0 + a * (1f + light) + caption * 1.5f + b * light, b)
            x += w + gapX
            k += 2
        }
        col++
    }
    return out
}

/** The wall's favourite and most-played records (else the newest ones). */
private fun salonRecords(l: Library?, fav: Set<Long>): List<SalonEntry.Record> {
    if (l == null) return emptyList()
    return runCatching {
        val stats = Store.allStats()
        val scored = l.albums.map { a ->
            var f = 0
            var p = 0
            for (t in a.tracks) {
                if (t.id in fav) f++
                p += stats[t.id]?.playCount ?: 0
            }
            Triple(a, f, p)
        }
        val favs = scored.filter { it.second > 0 }.sortedByDescending { it.second * 1000 + it.third }.map { SalonEntry.Record(it.first, "Favourite") }
        val played = scored.filter { it.second == 0 && it.third > 0 }.sortedByDescending { it.third }.map { SalonEntry.Record(it.first, "Most played") }
        val picked = (favs + played).take(24)
        if (picked.isEmpty()) l.recentlyAdded.take(16).map { SalonEntry.Record(it, "New") } else picked
    }.getOrDefault(emptyList())
}

@Composable
internal fun BrowseWall(state: AppState, look: SettingsLook) {
    val ui = state.ui
    val skin = LocalSkin.current
    val spec = skin.spec
    val lib = state.library
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val reduce = rememberReduceMotion()
    val storeVersion by Store.version.collectAsState()
    val playlists = remember(storeVersion) { Store.playlists().sortedByDescending { it.createdAt } }
    // The favourite and most-played records, else the newest ones.
    // 2.16.0: the first frame already has its records (no salon re-layout a frame later), and they are refreshed when
    // the library or the favourites change, not on every play (frames no longer swap places while the wall is open).
    val favSet = remember(storeVersion) { Store.favourites() }
    val records by produceState(remember(lib) { salonRecords(lib, Store.favourites()) }, lib, favSet) {
        val l = lib
        value = withContext(Dispatchers.Default) { salonRecords(l, favSet) }
    }
    // v0.9.5 T2: every play bumps the store version; the frames that did not change keep their entry instance, so
    // they skip recomposition (and keep their draw caches) instead of the whole wall rebuilding "at random".
    val entryPool = remember { HashMap<String, SalonEntry>() }
    val entries: List<SalonEntry> = remember(playlists, records) {
        val out = ArrayList<SalonEntry>(playlists.size + records.size)
        for (p in playlists) {
            val old = entryPool["p:" + p.id]
            out += if (old is SalonEntry.Mix && old.playlist == p) old else SalonEntry.Mix(p)
        }
        for (r in records) {
            val old = entryPool[r.key]
            out += if (old is SalonEntry.Record && old.album === r.album && old.kind == r.kind) old else r
        }
        entryPool.clear()
        for (e in out) entryPool[e.key] = e
        out
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dens = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val hPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val wide = maxWidth >= 600.dp && maxWidth.value > maxHeight.value * 0.75f
        val geo: WallGeo? = if (wide) spec.browse.wallUnfolded else spec.browse.wallPhone
        val plateName = if (geo != null) (if (wide) BrowseSpec.WALL_UNFOLDED else BrowseSpec.WALL_PHONE) else null
        val loadedPlate = rememberSkinImage(spec.id, plateName, wPx.toInt(), hPx.toInt())
        // v0.9.5 T2: the decoded plate is kept for this room and size, so coming back to the wall (or recomposing it)
        // draws it on the first frame instead of the fallback wall for a frame and then re-laying every frame; the
        // plate decoding for another room is never drawn here (rememberSkinImage keeps its last value).
        val plateKey = WallPlates.key(spec.id, plateName, wPx.toInt(), hPx.toInt())
        val cachedPlate = remember(plateKey) { WallPlates.peek(plateKey) }
        // What rememberSkinImage held when the key changed (the previous room's or size's plate): never kept as this one.
        val stalePlate = remember(plateKey) { arrayOf(loadedPlate) }
        LaunchedEffect(plateKey, loadedPlate) {
            if (loadedPlate != null && plateName != null && loadedPlate !== stalePlate[0] && WallPlates.peek(plateKey) == null) {
                WallPlates.put(spec.id, plateKey, loadedPlate)
            }
        }
        val plate = cachedPlate?.takeIf { it.isAlive() } ?: loadedPlate
        val img = plate
        val fit: CoverFit? = if (img != null && geo != null) CoverFit.of(wPx, hPx, img.width.toFloat(), img.height.toFloat()) else null
        val headerPx = WindowInsets.statusBars.getTop(dens).toFloat() + with(dens) { 64.dp.toPx() }
        val plaqueHalf = with(dens) { 22.dp.toPx() }
        val bandTop: Float
        val bandBottom: Float
        val ledgeY: Float
        if (fit != null && geo != null) {
            bandTop = max(fit.oy + geo.top * fit.dh, headerPx)
            bandBottom = fit.oy + geo.bottom * fit.dh
            // Not coerceIn: a band that reaches the screen's foot would make its bounds cross (an exception).
            ledgeY = (fit.oy + geo.ledgeY * fit.dh).coerceAtLeast(bandBottom).coerceAtMost(hPx - plaqueHalf * 2f)
        } else {
            bandTop = headerPx + with(dens) { 24.dp.toPx() }
            bandBottom = hPx * (if (wide) 0.74f else 0.7f)
            ledgeY = (bandBottom + with(dens) { 44.dp.toPx() }).coerceAtMost(hPx - plaqueHalf * 3f)
        }

        // ---- The wall itself
        if (img != null && fit != null) {
            Spacer(
                Modifier.fillMaxSize().drawWithCache {
                    val topShade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent), 0f, headerPx)
                    onDrawBehind {
                        if (!drawCovered(img, fit)) drawRect(Color.Black.copy(alpha = 0.7f))
                        drawRect(topShade)
                    }
                },
            )
        } else {
            val config = LocalConfiguration.current
            val screenW = with(dens) { config.screenWidthDp.dp.roundToPx() }
            val gallery = spec.lower.gallery
            val wallImg = rememberSkinImage(spec.id, gallery.image, screenW, (screenW / 3).coerceAtLeast(1))
            val still = remember { mutableFloatStateOf(0f) }
            WallTexture(wallImg, gallery.railY, look, still, Modifier.fillMaxSize())
            // A plain ledge in code under the hanging band.
            Spacer(
                Modifier.fillMaxSize().drawWithCache {
                    val ledgeH = 7.dp.toPx()
                    val wood = Brush.verticalGradient(listOf(look.goldBright.copy(alpha = 0.55f), lerp(look.stock, Color.Black, 0.4f), lerp(look.stock, Color.Black, 0.75f)), ledgeY - ledgeH, ledgeY + ledgeH)
                    val shade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), ledgeY + ledgeH, ledgeY + ledgeH * 5f)
                    onDrawBehind {
                        drawRect(wood, Offset(0f, ledgeY - ledgeH), Size(size.width, ledgeH * 2f))
                        drawRect(shade, Offset(0f, ledgeY + ledgeH), Size(size.width, ledgeH * 4f))
                    }
                },
            )
        }

        // ---- The frames, in a salon hang that pans sideways
        // v0.9.5 T2: a room switch releases the old room's plates and its queued art prefetches.
        LaunchedEffect(spec.id) {
            WallPlates.releaseExcept(spec.id)
            SleeveArt.cancelPrefetch()
        }
        // The frames' prerendered shadow, rendered off the main thread before the first frame needs it.
        val shadowPx = with(dens) { 10.dp.toPx() }
        LaunchedEffect(shadowPx) { withContext(Dispatchers.Default) { SoftShadow.warm(shadowPx) } }
        val margin = with(dens) { 22.dp.toPx() }
        val captionPx = with(dens) { 32.dp.toPx() }
        val slots = remember(entries.size, bandTop, bandBottom, wPx) { salonLayout(entries.size, bandTop, bandBottom, wPx, margin, captionPx) }
        val contentW = (slots.maxOfOrNull { it.x + it.side } ?: 0f) + margin
        val minPan = min(0f, wPx - contentW)
        val pan = remember { Animatable(0f) }
        val dragPan = remember { floatArrayOf(0f) }
        LaunchedEffect(minPan) { if (pan.value < minPan) pan.snapTo(minPan) }
        val bucketW = wPx * 0.5f
        val bucket by remember(bucketW) { derivedStateOf { floor(-pan.value / bucketW).toInt() } }
        val style = frameStyleFor(spec.id)
        // v0.9.5 T2: the gesture is not restarted when the records arrive (a new minPan used to cancel a drag in
        // progress: the first-swipe hitch); it reads the latest bound instead.
        val minPanNow = rememberUpdatedState(minPan)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    val tracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            tracker.resetTracking()
                            dragPan[0] = pan.value
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { pan.stop() }
                        },
                        onDragEnd = {
                            val minPan = minPanNow.value
                            val v = tracker.calculateVelocity().x
                            val target = (dragPan[0] + v * 0.35f).coerceIn(minPan, 0f)
                            scope.launch {
                                if (reduce) pan.snapTo(target) else pan.animateTo(target, spring(dampingRatio = 1f, stiffness = 70f), initialVelocity = v)
                            }
                        },
                        onDragCancel = { },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            dragPan[0] = (dragPan[0] + dx).coerceIn(minPanNow.value - 40f, 40f)
                            val p = dragPan[0]
                            // v0.9.5 T2: applied at once, in the same input event (no coroutine dispatched to a later
                            // frame per move, which made the wall lag a frame and step unevenly under the finger).
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { pan.snapTo(p) }
                        },
                    )
                },
        ) {
            // v0.9.5 T2: one screen composed either side (was half a screen), so a fast fling does not compose and
            // decode several frames inside one frame; the art of three more frames either side is decoded ahead.
            val lo = (bucket - 2) * bucketW
            val hi = (bucket + 4) * bucketW
            val context = LocalContext.current
            LaunchedEffect(bucket, entries, slots) {
                try {
                    var first = -1
                    var last = -1
                    for (i in entries.indices) {
                        val sl = slots.getOrNull(i) ?: break
                        if (sl.x + sl.side >= lo && sl.x <= hi) {
                            if (first < 0) first = i
                            last = i
                        }
                    }
                    if (first >= 0) {
                        val from = (first - 3).coerceAtLeast(0)
                        val to = (last + 3).coerceAtMost(entries.size - 1)
                        withContext(Dispatchers.Default) {
                            // In order of distance from the screen, the frames on it first.
                            val order = (from..to).sortedBy { i -> if (i in first..last) 0 else min(kotlin.math.abs(i - first), kotlin.math.abs(i - last)) }
                            for (i in order) {
                                val sl = slots.getOrNull(i) ?: continue
                                prefetchSalon(context, entries[i], sl.side.roundToInt(), lib)
                            }
                        }
                    }
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (ignored: Exception) {
                }
            }
            // v0.9 A: the frames hang on one layer that only translates while the wall pans; each frame keeps its own
            // recorded layer at a fixed place, so a pan frame redraws nothing.
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = pan.value }) {
                entries.forEachIndexed { i, e ->
                    val slot = slots.getOrNull(i)
                    if (slot != null && slot.x + slot.side >= lo && slot.x <= hi) {
                        androidx.compose.runtime.key(e.key) {
                            SalonFrame(state, e, slot, pan, look, style, view)
                        }
                    }
                }
            }
            if (lib == null || lib.isEmpty) {
                Box(Modifier.fillMaxSize().padding(top = with(dens) { bandTop.toDp() })) { BrowseEmpty(lib == null, look) }
            } else if (entries.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(top = with(dens) { (bandTop + 40f).toDp() }), contentAlignment = Alignment.Center) {
                    Text("Play a few records and they will hang here.", color = look.inkDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 17.sp)
                }
            }
        }

        // ---- The brass plaques on the ledge
        LedgePlaques(state, wide, Modifier.fillMaxWidth().padding(top = with(dens) { (ledgeY - plaqueHalf).coerceAtLeast(0f).toDp() }))

        BrowseTopBar(state, look, "Ondelune · The wall")

        // ---- The engraved directory panel over the dimmed wall
        val detail = detailDest(ui.crateStack)
        if ((ui.browsePage || detail != null) && lib != null && !lib.isEmpty) {
            val title = when (detail) {
                is CrateDest.ArtistAt -> "Artists"
                is CrateDest.GenreAt -> "Genres"
                is CrateDest.FolderAt -> "Folders"
                else -> ui.crateTab.label
            }
            val tab = when (detail) {
                is CrateDest.ArtistAt -> CrateTab.ARTISTS
                is CrateDest.GenreAt -> CrateTab.GENRES
                is CrateDest.FolderAt -> CrateTab.FOLDERS
                else -> ui.crateTab
            }
            DirectoryPanel(state, look, title, Modifier.fillMaxSize().padding(top = with(dens) { headerPx.toDp() })) {
                SectionBody(state, lib, tab, detail, look, if (wide) 3 else 2, Modifier.fillMaxSize())
            }
        }
    }
}

private val SALON_LIGHT: () -> Float = { 0.78f }

/** v0.9.5 T2: the decoded wall plates of the current room, by name and size (released on a room switch). */
private object WallPlates {
    private val map = HashMap<String, ImageBitmap>()

    fun key(skinId: String, name: String?, w: Int, h: Int): String = "$skinId/$name@${w}x$h"

    @Synchronized
    fun peek(key: String): ImageBitmap? = map[key]?.takeIf { it.isAlive() }

    @Synchronized
    fun put(skinId: String, key: String, img: ImageBitmap) {
        val prefix = "$skinId/"
        map.keys.removeAll { !it.startsWith(prefix) }
        if (map.size >= 4) map.clear()
        map[key] = img
    }

    @Synchronized
    fun releaseExcept(skinId: String) {
        val prefix = "$skinId/"
        map.keys.removeAll { !it.startsWith(prefix) }
    }
}

/** v0.9.5 T2: decodes a wall frame's art ahead of time (its sleeve, its cover photo or its collage's four sleeves). */
private fun prefetchSalon(context: android.content.Context, e: SalonEntry, side: Int, lib: Library?) {
    when (e) {
        is SalonEntry.Record -> SleeveArt.prefetch(context, e.album.id, e.album.tracks.firstOrNull(), side)
        is SalonEntry.Mix -> {
            val path = e.playlist.coverPath
            if (path != null) {
                if (CoverPhotos.peek(path) == null) {
                    runCatching { com.ondelune.player.library.ArtCache.decodeSampled(File(path).readBytes(), 384)?.asImageBitmap() }
                        .getOrNull()?.let { CoverPhotos.put(path, it) }
                }
            } else if (lib != null) {
                val seen = HashSet<Long?>()
                for (id in e.playlist.trackIds) {
                    val t = lib.byId[id] ?: continue
                    if (seen.add(t.albumId)) SleeveArt.prefetch(context, t.albumId, t, 384)
                    if (seen.size >= 4) break
                }
            }
        }
    }
}

/** One framed sleeve on the wall: its picture light, the room's frame, and the engraved caption below. */
@Composable
private fun SalonFrame(
    state: AppState,
    e: SalonEntry,
    slot: SalonSlot,
    pan: Animatable<Float, AnimationVector1D>,
    look: SettingsLook,
    style: Int,
    view: android.view.View,
) {
    val skin = LocalSkin.current
    val lib = state.library
    val dens = LocalDensity.current
    val sideDp = with(dens) { slot.side.toDp() }
    // Where the frame is now (it pans): the lifted sleeve or frame starts from there.
    fun bounds(): Rect = Rect(slot.x + pan.value, slot.y, slot.x + pan.value + slot.side, slot.y + slot.side)
    // v0.9.5 T2: the light, frame and shadow modifiers are built once per frame size and room, so a recomposition
    // does not give their drawWithCache blocks new lambdas (which rebuilt their paths, gradients and shadow plans).
    val decor = remember(sideDp, look, style) {
        Modifier
            .size(sideDp)
            .pictureLight(look, SALON_LIGHT)
            .roomFrame(style, look, sideDp * 0.06f)
    }
    val nameStyle = remember { TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 2f)) }
    Column(
        Modifier
            .width(sideDp)
            .graphicsLayer {
                // v0.9 A: a fixed place on the wall; the pan moves the whole hang (see BrowseWall).
                translationX = slot.x
                translationY = slot.y
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            decor
                .tapAndHold(
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        when (e) {
                            is SalonEntry.Mix -> state.ui.openList(CrateDest.PlaylistAt(e.playlist.id), bounds())
                            is SalonEntry.Record -> openAlbum(state, e.album, bounds())
                        }
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        if (e is SalonEntry.Mix) playlistMenu(state, e.playlist)
                        if (e is SalonEntry.Record) state.ui.menu = MenuTarget(null, e.album)
                    },
                ),
        ) {
            when (e) {
                is SalonEntry.Mix -> if (lib != null) PlaylistCover(e.playlist, lib, Modifier.fillMaxSize()) else Spacer(Modifier.fillMaxSize().background(placeholderBrush(e.name)))
                is SalonEntry.Record -> CachedSleeve(e.album.id, e.album.tracks.firstOrNull(), e.album.title, Modifier.fillMaxSize(), corner = 0.dp, px = slot.side.roundToInt())
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            e.name,
            color = look.ink.copy(alpha = 0.9f),
            fontFamily = skin.display,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = nameStyle,
        )
        Text(
            e.kind.uppercase(),
            color = look.gold.copy(alpha = 0.85f),
            fontFamily = skin.body,
            fontSize = 7.5.sp,
            letterSpacing = 1.6.sp,
            maxLines = 1,
        )
    }
}

/** The brass plaques on the ledge (at least 44 dp tall): the sections, and More on narrow screens. */
@Composable
private fun LedgePlaques(state: AppState, wide: Boolean, modifier: Modifier) {
    val ui = state.ui
    fun openSection(t: CrateTab) {
        ui.crateStack = emptyList()
        ui.crateTab = t
        ui.browsePage = true
    }
    val main = listOf(CrateTab.ALBUMS, CrateTab.ARTISTS, CrateTab.GENRES, CrateTab.FOLDERS, CrateTab.SONGS)
    Row(
        modifier.padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        for (t in main) {
            LedgePlaque(t.label, Modifier.weight(1f, fill = false).widthIn(min = 48.dp, max = 120.dp)) { openSection(t) }
        }
        if (wide) {
            LedgePlaque("Recent", Modifier.weight(1f, fill = false).widthIn(min = 48.dp, max = 120.dp)) { openSection(CrateTab.RECENT) }
            LedgePlaque("Playlists", Modifier.weight(1f, fill = false).widthIn(min = 48.dp, max = 120.dp)) { openSection(CrateTab.PLAYLISTS) }
            LedgePlaque("Smart lists", Modifier.weight(1f, fill = false).widthIn(min = 48.dp, max = 130.dp)) { openSection(CrateTab.SMART) }
        } else {
            LedgePlaque("More", Modifier.weight(1f, fill = false).widthIn(min = 46.dp, max = 100.dp)) {
                val more = listOf(CrateTab.RECENT, CrateTab.PLAYLISTS, CrateTab.SMART)
                ui.choice = ChoiceRequest("More", more.map { it.label }, -1) { i -> more.getOrNull(i)?.let { openSection(it) } }
            }
        }
    }
}

/** A brass plaque with engraved lettering, tall enough to tap. */
@Composable
private fun LedgePlaque(text: String, modifier: Modifier, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val pal = skin.spec.palette
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .shadow(4.dp, shape)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(lerp(pal.accentBright, Color.White, 0.16f), pal.accent, lerp(pal.accent, Color.Black, 0.4f))))
            .tap {
                view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                SoundFx.play(SoundFx.Kind.CLICK)
                onClick()
            }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = Color(0xFF2B1E0A),
            fontFamily = skin.display,
            fontSize = 13.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = Shadow(Color.White.copy(alpha = 0.45f), Offset(0f, 1.2f), 0f)),
        )
    }
}
