package com.ondelune.player.ui

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Album
import com.ondelune.player.library.FolderNode
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.store.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The browse "crate": a dark glass sheet with letter-spaced tabs. Fades back after a few idle seconds. */
@Composable
fun CrateSheet(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    val open = ui.crateOpen
    val touch = remember { longArrayOf(0L) }
    // v0.7: the "Hi-res only" filter over Albums, Artists and Songs (Track.isHiRes()).
    var hiResOnly by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(open) {
        if (open) {
            touch[0] = SystemClock.uptimeMillis()
            while (ui.crateOpen) {
                delay(500)
                val busy = ui.menu != null || ui.addToPlaylist != null || ui.choice != null || ui.trackInfo != null ||
                    ui.searchOpen || ui.mixtape != null || ui.smartEdit != null || ui.rearOpen || ui.queueOpen || ui.galleryOpen ||
                    ui.importResults != null || ui.wallOpen
                // A system picker (playlist import or export) puts the app in the background; do not close under it.
                val away = !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (busy || away) touch[0] = SystemClock.uptimeMillis()
                if (SystemClock.uptimeMillis() - touch[0] > 6000) ui.crateOpen = false
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // When the crate is opened from the record box it grows out of the box; otherwise it slides up.
        val origin = ui.crateOrigin
        val sheetW = minOf(maxWidth, 900.dp)
        val sheetH = maxHeight * 0.86f
        val dens = LocalDensity.current
        val pivot = if (origin == null) {
            TransformOrigin.Center
        } else {
            val leftPx = with(dens) { ((maxWidth - sheetW) / 2).toPx() }
            val topPx = with(dens) { (maxHeight - sheetH).toPx() }
            val wPx = with(dens) { sheetW.toPx() }.coerceAtLeast(1f)
            val hPx = with(dens) { sheetH.toPx() }.coerceAtLeast(1f)
            TransformOrigin((origin.x - leftPx) / wPx, (origin.y - topPx) / hPx)
        }
        val enter = if (origin != null) {
            scaleIn(spring(dampingRatio = 0.86f, stiffness = 340f), initialScale = 0.08f, transformOrigin = pivot) + fadeIn(tween(240))
        } else {
            slideInVertically(tween(420)) { it / 2 } + fadeIn(tween(320))
        }
        val exit = if (origin != null) {
            scaleOut(tween(420), targetScale = 0.08f, transformOrigin = pivot) + fadeOut(tween(380))
        } else {
            slideOutVertically(tween(700)) { it / 3 } + fadeOut(tween(700))
        }
        AnimatedVisibility(open, enter = fadeIn(tween(300)), exit = fadeOut(tween(600))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) { detectTapGestures { ui.crateOpen = false } },
            )
        }
        AnimatedVisibility(
            open,
            enter = enter,
            exit = exit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .widthIn(max = 900.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(0.86f)
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xF0151926), Color(0xF8070910))))
                    .border(1.dp, skin.accent.copy(alpha = 0.2f), RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial)
                                touch[0] = SystemClock.uptimeMillis()
                            }
                        }
                    }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .navigationBarsPadding(),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 10.dp)
                        .size(width = 38.dp, height = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(skin.accent.copy(alpha = 0.45f)),
                )
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(CrateTab.entries.toList()) { tab ->
                            val sel = tab == ui.crateTab && ui.crateStack.isEmpty()
                            Column(
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .tap {
                                        if (tab == CrateTab.PLAYLISTS || tab == CrateTab.SMART) {
                                            // v0.7: playlists and smart lists hang on the listening-room wall.
                                            ui.crateOpen = false
                                            ui.wallOpen = true
                                        } else {
                                            ui.crateTab = tab
                                            ui.crateStack = emptyList()
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                SmallCaps(tab.label, if (sel) skin.accentBright else skin.textDim, size = 11.sp, spacing = 2.8.sp)
                                Spacer(Modifier.height(4.dp))
                                Box(Modifier.size(width = 18.dp, height = 1.dp).background(if (sel) skin.accent else Color.Transparent))
                            }
                        }
                        item {
                            Box(
                                Modifier
                                    .padding(start = 6.dp, top = 4.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .border(1.dp, skin.accent.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                                    .tap {
                                        ui.crateOpen = false
                                        ui.rearOpen = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                SmallCaps("Settings", skin.accent, size = 10.sp)
                            }
                        }
                    }
                    GlyphIcon(Glyph.QUEUE, skin.accentBright, 18.dp) { ui.queueOpen = true }
                    GlyphIcon(Glyph.SEARCH, skin.accentBright, 20.dp) { ui.searchOpen = true }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    val lib = state.library
                    if (lib == null || lib.isEmpty) {
                        EmptyCrate(lib == null)
                    } else {
                        val dest = ui.crateStack.lastOrNull()
                        if (dest != null) {
                            CrateDetail(state, lib, dest)
                        } else {
                            val filtered = ui.crateTab == CrateTab.ALBUMS || ui.crateTab == CrateTab.ARTISTS || ui.crateTab == CrateTab.SONGS
                            Column(Modifier.fillMaxSize()) {
                                if (filtered) {
                                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Chip("Hi-res only", hiResOnly) { hiResOnly = !hiResOnly }
                                    }
                                }
                                Box(Modifier.fillMaxWidth().weight(1f)) {
                                    when (ui.crateTab) {
                                        CrateTab.ALBUMS -> AlbumsGrid(
                                            state,
                                            if (hiResOnly) lib.albums.filter { a -> a.tracks.any { it.isHiRes() } } else lib.albums,
                                            header = null,
                                        )
                                        CrateTab.ARTISTS -> ArtistsList(state, lib, hiResOnly)
                                        CrateTab.GENRES -> GenresGrid(state, lib)
                                        CrateTab.FOLDERS -> FolderBrowser(state, lib, "")
                                        CrateTab.SONGS -> SongsList(state, lib, hiResOnly)
                                        CrateTab.RECENT -> RecentShelves(state, lib)
                                        CrateTab.PLAYLISTS, CrateTab.SMART -> WallDoor(state, null)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyCrate(loading: Boolean) {
    val skin = LocalSkin.current
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            if (loading) "Gathering your records…" else "The crate is empty for now. Add music to the phone, or choose other folders in Settings → Library.",
            color = skin.textDim,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 17.sp,
        )
    }
}

fun albumContext(album: Album): PlayContext = PlayContext(PlayContext.ALBUM, album.id.toString(), album.title)

private fun push(state: AppState, dest: CrateDest) {
    state.ui.crateStack = state.ui.crateStack + dest
}

private fun playAndClose(state: AppState, tracks: List<Track>, start: Int = 0, context: PlayContext? = null) {
    SoundFx.play(SoundFx.Kind.SLIDE)
    state.play(tracks, start, context)
    state.ui.crateOpen = false
}

@Composable
fun AlbumTile(album: Album, modifier: Modifier = Modifier, onTap: () -> Unit, onLongPress: () -> Unit) {
    val skin = LocalSkin.current
    Column(modifier.tapAndHold(onTap, onLongPress)) {
        ArtSleeve(album.id, album.tracks.firstOrNull(), album.title, Modifier.fillMaxWidth().aspectRatio(1f))
        Spacer(Modifier.height(6.dp))
        Text(album.title, color = skin.text, fontFamily = skin.display, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(album.artist, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AlbumsGrid(state: AppState, albums: List<Album>, header: (@Composable () -> Unit)?) {
    val view = LocalView.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(124.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (header != null) {
            item(span = { GridItemSpan(maxLineSpan) }) { header() }
        }
        items(albums, key = { it.id }) { album ->
            AlbumTile(
                album,
                onTap = {
                    view.haptic(HapticFeedbackConstants.CONFIRM)
                    playAndClose(state, album.tracks, 0, albumContext(album))
                },
                onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    state.ui.menu = MenuTarget(null, album)
                },
            )
        }
    }
}

@Composable
private fun ArtistsList(state: AppState, lib: Library, hiResOnly: Boolean) {
    val skin = LocalSkin.current
    val artists = remember(lib, hiResOnly) { if (hiResOnly) lib.artists.filter { a -> a.tracks.any { it.isHiRes() } } else lib.artists }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        items(artists, key = { it.name }) { artist ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .tap { push(state, CrateDest.ArtistAt(artist.name)) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(width = 74.dp, height = 50.dp)) {
                    artist.albums.take(3).forEachIndexed { i, a ->
                        ArtSleeve(a.id, a.tracks.firstOrNull(), a.title, Modifier.offset(x = (i * 12).dp).size(50.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(artist.name, color = skin.text, fontFamily = skin.display, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${artist.albums.size} record${if (artist.albums.size == 1) "" else "s"} · ${artist.tracks.size} songs",
                        color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body,
                    )
                }
            }
        }
    }
}

@Composable
private fun GenresGrid(state: AppState, lib: Library) {
    val skin = LocalSkin.current
    if (lib.genres.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Your files carry no genre tags yet.", color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp)
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(lib.genres, key = { it.name }) { g ->
            Column(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF2B1D12), Color(0xFF140D08))))
                    .border(1.dp, skin.accent.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                    .tap { push(state, CrateDest.GenreAt(g.name)) }
                    .padding(12.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(60.dp)) {
                    g.albums.take(4).forEachIndexed { i, a ->
                        ArtSleeve(
                            a.id, a.tracks.firstOrNull(), a.title,
                            Modifier
                                .offset(x = (i * 22).dp, y = (i % 2 * 4).dp)
                                .size(52.dp)
                                .graphicsLayer { rotationZ = (i - 1.5f) * 3f },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(g.name, color = skin.text, fontFamily = skin.display, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${g.tracks.size} songs", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
            }
        }
    }
}

private fun collectTracks(node: FolderNode, out: MutableList<Track>) {
    out += node.tracks
    for (child in node.children.values) collectTracks(child, out)
}

@Composable
private fun FolderBrowser(state: AppState, lib: Library, path: String) {
    val skin = LocalSkin.current
    val node = lib.folderByPath[path] ?: lib.folderRoot
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                Text(
                    if (path.isEmpty()) "All folders" else path.replace("/", "  ›  "),
                    color = skin.accent,
                    fontFamily = skin.body,
                    fontSize = 12.sp,
                    letterSpacing = 1.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                GoldButton("Play folder") {
                    val all = ArrayList<Track>()
                    collectTracks(node, all)
                    playAndClose(state, all.sortedWith(compareBy({ it.folder }, { it.trackNo })))
                }
            }
        }
        items(node.children.values.toList(), key = { "f:" + it.path }) { child ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .tap { push(state, CrateDest.FolderAt(child.path)) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.FOLDER, skin.accent, 22.dp)
                Spacer(Modifier.width(12.dp))
                Text(child.name, color = skin.text, fontFamily = skin.display, fontSize = 17.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${child.totalCount}", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
            }
        }
        val tracks = node.tracks.sortedBy { it.trackNo }
        itemsIndexed(tracks, key = { _, t -> "t:" + t.id }) { i, t ->
            TrackRow(t, onClick = { playAndClose(state, tracks, i) }, onLongPress = { state.ui.menu = MenuTarget(t, null) })
        }
    }
}

@Composable
private fun SongsList(state: AppState, lib: Library, hiResOnly: Boolean) {
    val skin = LocalSkin.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val songs = remember(lib, hiResOnly) { if (hiResOnly) lib.songsAZ.filter { it.isHiRes() } else lib.songsAZ }
    val letterIndex: Map<Char, Int> = remember(lib, hiResOnly, songs) {
        if (!hiResOnly) {
            lib.letterIndex
        } else {
            val m = LinkedHashMap<Char, Int>()
            songs.forEachIndexed { i, t ->
                val c = t.title.firstOrNull()?.let { if (it.isLetter()) it.uppercaseChar() else '#' } ?: '#'
                if (c !in m) m[c] = i
            }
            m
        }
    }
    val letters = remember(letterIndex) { letterIndex.keys.toList() }
    val view = LocalView.current
    Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = listState, contentPadding = PaddingValues(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 16.dp)) {
            itemsIndexed(songs, key = { _, t -> t.id }) { i, t ->
                TrackRow(t, onClick = { playAndClose(state, songs, i) }, onLongPress = { state.ui.menu = MenuTarget(t, null) })
            }
        }
        if (letters.size > 1) {
            Column(
                Modifier
                    .width(26.dp)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp)
                    .pointerInput(letters, letterIndex) {
                        fun jump(y: Float) {
                            val i = ((y / size.height) * letters.size).toInt().coerceIn(0, letters.size - 1)
                            val idx = letterIndex[letters[i]] ?: return
                            scope.launch { listState.scrollToItem(idx) }
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        detectVerticalDragGestures(onDragStart = { jump(it.y) }) { change, _ ->
                            change.consume()
                            jump(change.position.y)
                        }
                    }
                    .pointerInput(letters, letterIndex) {
                        detectTapGestures { p ->
                            val i = ((p.y / size.height) * letters.size).toInt().coerceIn(0, letters.size - 1)
                            letterIndex[letters[i]]?.let { idx -> scope.launch { listState.scrollToItem(idx) } }
                        }
                    },
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                letters.forEach { c -> Text(c.toString(), color = skin.accent, fontSize = 10.sp, fontFamily = skin.body) }
            }
        }
    }
}

@Composable
private fun RecentShelves(state: AppState, lib: Library) {
    val skin = LocalSkin.current
    val storeVersion by Store.version.collectAsState()
    val played = remember(lib, storeVersion) {
        Store.allStats().entries.filter { it.value.lastPlayed > 0 }.sortedByDescending { it.value.lastPlayed }
            .mapNotNull { lib.byId[it.key] }.take(40)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 10.dp)) {
        item { ShelfTitle("Recently added") }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(lib.recentlyAdded, key = { it.id }) { a ->
                    AlbumTile(a, Modifier.width(132.dp), onTap = { playAndClose(state, a.tracks, 0, albumContext(a)) }, onLongPress = { state.ui.menu = MenuTarget(null, a) })
                }
            }
        }
        item { ShelfTitle("Recently played") }
        if (played.isEmpty()) {
            item {
                Text(
                    "Records you play will gather here.",
                    color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            }
        } else {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(played, key = { _, t -> t.id }) { i, t ->
                        Column(
                            Modifier
                                .width(120.dp)
                                .tapAndHold({ playAndClose(state, played, i) }, { state.ui.menu = MenuTarget(t, null) }),
                        ) {
                            ArtSleeve(t.albumId, t, t.album, Modifier.size(120.dp))
                            Spacer(Modifier.height(6.dp))
                            Text(t.title, color = skin.text, fontFamily = skin.display, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, color = skin.textDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = skin.body)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(text: String) {
    val skin = LocalSkin.current
    Text(
        text,
        color = skin.text,
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = 20.sp,
        modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 10.dp),
    )
}

// ---------------------------------------------------------------- Detail pages

@Composable
private fun CrateDetail(state: AppState, lib: Library, dest: CrateDest) {
    val skin = LocalSkin.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 6.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphIcon(Glyph.BACK, skin.accentBright, 18.dp) { state.ui.crateStack = state.ui.crateStack.dropLast(1) }
            SmallCaps("Back", skin.textDim)
        }
        Box(Modifier.weight(1f)) {
            when (dest) {
                is CrateDest.AlbumAt -> lib.albumById[dest.id]?.let { AlbumDetail(state, it) }
                is CrateDest.ArtistAt -> lib.artistByName[dest.name]?.let { ArtistDetail(state, it.name, it.albums, it.tracks) }
                is CrateDest.GenreAt -> lib.genres.firstOrNull { it.name == dest.name }?.let { g ->
                    AlbumsGrid(state, g.albums) { DetailHeader(g.name, "${g.albums.size} records · ${g.tracks.size} songs", g.tracks, state) }
                }
                is CrateDest.FolderAt -> FolderBrowser(state, lib, dest.path)
                is CrateDest.PlaylistAt, is CrateDest.SmartAt -> WallDoor(state, dest)
            }
        }
    }
}

@Composable
private fun DetailHeader(
    title: String,
    subtitle: String,
    tracks: List<Track>,
    state: AppState,
    context: PlayContext? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val skin = LocalSkin.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, color = skin.text, fontFamily = skin.display, fontSize = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            GoldButton("Play", filled = true, enabled = tracks.isNotEmpty()) { playAndClose(state, tracks, 0, context) }
            GoldButton("Shuffle", enabled = tracks.isNotEmpty()) { playAndClose(state, tracks.shuffled(), 0, context) }
            extra?.invoke()
        }
    }
}

@Composable
private fun AlbumDetail(state: AppState, album: Album) {
    // v0.7: the album's framed cover over the same liner notes as the listening-room wall.
    val look = rememberSettingsLook()
    val ink = rememberLinerInk()
    val ctx = albumContext(album)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)) {
        item(key = "cover") {
            Box(Modifier.fillMaxWidth().padding(top = 30.dp, bottom = 22.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(176.dp).pictureLight(look) { 0.8f }.brassFrame(look, 8.dp)) {
                    ArtSleeve(album.id, album.tracks.firstOrNull(), album.title, Modifier.fillMaxSize(), corner = 0.dp)
                }
            }
        }
        linerNotes(
            key = "album:${album.id}",
            title = album.title,
            caption = songsAndTime(album.tracks.size, album.tracks.sumOf { it.durationMs }),
            byline = album.artist + if (album.year > 0) " · ${album.year}" else "",
            note = album.tracks.firstOrNull()?.formatTag(),
            tracks = album.tracks,
            context = ctx,
            state = state,
            ink = ink,
            reorder = null,
            plaques = emptyList(),
        ) { list, i -> playAndClose(state, list, i, ctx) }
    }
}

/** v0.7: playlists and smart lists hang on the listening-room wall; the crate's doors to them lead there. */
@Composable
private fun WallDoor(state: AppState, dest: CrateDest?) {
    val ui = state.ui
    LaunchedEffect(dest) {
        if (ui.crateTab == CrateTab.PLAYLISTS || ui.crateTab == CrateTab.SMART) ui.crateTab = CrateTab.ALBUMS
        ui.crateStack = emptyList()
        ui.crateOpen = false
        ui.wallOpen = true
        if (dest != null) ui.wallDest = dest
    }
}

@Composable
private fun ArtistDetail(state: AppState, name: String, albums: List<Album>, tracks: List<Track>) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 6.dp)) {
        item { Box(Modifier.padding(horizontal = 18.dp)) { DetailHeader(name, "${albums.size} records · ${tracks.size} songs", tracks, state) } }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(albums, key = { _, a -> a.id }) { i, a ->
                    AlbumTile(
                        a,
                        Modifier.width(140.dp).graphicsLayer { rotationZ = if (i % 2 == 0) -2f else 2f },
                        onTap = { playAndClose(state, a.tracks, 0, albumContext(a)) },
                        onLongPress = { state.ui.menu = MenuTarget(null, a) },
                    )
                }
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
            Box(Modifier.padding(horizontal = 18.dp)) {
                TrackRow(t, onClick = { playAndClose(state, tracks, i) }, onLongPress = { state.ui.menu = MenuTarget(t, null) })
            }
        }
    }
}
