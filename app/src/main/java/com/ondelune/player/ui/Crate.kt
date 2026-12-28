package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.max
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.library.Album
import com.ondelune.player.library.FolderNode
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.library.normalize
import com.ondelune.player.store.Playlist
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.SmartList
import com.ondelune.player.store.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/*
 * v0.8: the browse sections' contents, shared by the three browse styles: a Music card's page, the crate's
 * directory card and the wall's directory panel. (Until v0.7 this file held the glass crate sheet.)
 * Albums open with the sleeve pull (Browse.kt); playlists and smart lists open their liner notes on the
 * listening-room wall (PlaylistWall.kt); a long press anywhere opens the usual item menu (Menus.kt).
 */

/** The browse sections in carousel order (Music cards) and label order (the crate's strip, the cards' tab row). */
internal val BROWSE_SECTIONS: List<CrateTab> = listOf(
    CrateTab.RECENT, CrateTab.ARTISTS, CrateTab.ALBUMS, CrateTab.PLAYLISTS,
    CrateTab.SONGS, CrateTab.GENRES, CrateTab.FOLDERS, CrateTab.SMART,
)

fun albumContext(album: Album): PlayContext = PlayContext(PlayContext.ALBUM, album.id.toString(), album.title)

internal fun browsePush(state: AppState, dest: CrateDest) {
    state.ui.crateStack = state.ui.crateStack + dest
}

/** The sleeve pull of [album], from the sleeve's place on screen ([from]; Rect.Zero when unknown). */
internal fun openAlbum(state: AppState, album: Album, from: Rect) {
    state.ui.pullFrom = from
    browsePush(state, CrateDest.AlbumAt(album.id))
}

/** What the section shows under a sleeve pull: the last destination that is not an album. */
internal fun detailDest(stack: List<CrateDest>): CrateDest? = stack.lastOrNull { it !is CrateDest.AlbumAt }

internal fun playAndClose(state: AppState, tracks: List<Track>, start: Int = 0, context: PlayContext? = null) {
    if (tracks.isEmpty()) return
    SoundFx.play(SoundFx.Kind.SLIDE)
    state.play(tracks, start, context)
    state.ui.crateOpen = false
}

internal fun sectionCountLabel(tab: CrateTab, lib: Library?): String {
    if (lib == null) return "Gathering…"
    fun n(k: Int, one: String, many: String): String = "${"%,d".format(k)} ${if (k == 1) one else many}"
    return when (tab) {
        CrateTab.ALBUMS -> n(lib.albums.size, "album", "albums")
        CrateTab.ARTISTS -> n(lib.artists.size, "artist", "artists")
        CrateTab.GENRES -> n(lib.genres.size, "genre", "genres")
        CrateTab.FOLDERS -> n(lib.folderRoot.children.size, "folder", "folders")
        CrateTab.SONGS -> n(lib.tracks.size, "song", "songs")
        CrateTab.RECENT -> n(lib.recentlyAdded.size.coerceAtMost(60), "new record", "new records")
        CrateTab.PLAYLISTS -> n(Store.playlists().size, "playlist", "playlists")
        CrateTab.SMART -> n(Store.smartLists().size + SmartEngine.presets.size + SmartEngine.moodLists.size, "smart list", "smart lists")
    }
}

/** Albums of the recently played songs, newest first; the recently added records when nothing was played yet. */
internal fun recentAlbums(lib: Library): List<Album> {
    val seen = HashSet<Long>()
    val out = ArrayList<Album>()
    val played = Store.allStats().entries.filter { it.value.lastPlayed > 0 }.sortedByDescending { it.value.lastPlayed }
    for (e in played) {
        val t = lib.byId[e.key] ?: continue
        if (seen.add(t.albumId)) lib.albumById[t.albumId]?.let { out += it }
        if (out.size >= 40) break
    }
    return if (out.isEmpty()) lib.recentlyAdded else out
}

/** A playlist's long-press menu (play, queue, mixtape); cover, export and delete live on the listening-room wall. */
internal fun playlistMenu(state: AppState, p: Playlist) {
    val lib = state.library ?: return
    val ui = state.ui
    val tracks = p.trackIds.mapNotNull { lib.byId[it] }
    val labels = listOf("Play", "Shuffle", "Add to the queue", "Rename or reorder…", "Cover, export, delete… (the listening room)")
    fun pick(i: Int) {
        if (i == 0) {
            playAndClose(state, tracks, 0, playlistContext(p))
        } else if (i == 1) {
            playAndClose(state, tracks.shuffled(), 0, playlistContext(p))
        } else if (i == 2) {
            state.enqueue(tracks)
        } else if (i == 3) {
            ui.mixtape = p.id
        } else if (i == 4) {
            ui.openList(CrateDest.PlaylistAt(p.id))
        }
    }
    ui.choice = ChoiceRequest(p.name, labels, -1) { i -> pick(i) }
}

/** The long-press menu of an artist, a genre or a folder: the album menu's actions for all its songs. */
internal fun groupMenu(state: AppState, title: String, tracks: List<Track>) {
    if (tracks.isEmpty()) return
    val ui = state.ui
    fun pick(i: Int) {
        if (i == 0) {
            playAndClose(state, tracks)
        } else if (i == 1) {
            playAndClose(state, tracks.shuffled())
        } else if (i == 2) {
            state.playNext(tracks)
        } else if (i == 3) {
            state.enqueue(tracks)
        } else if (i == 4) {
            ui.addToPlaylist = tracks.map { it.id }
        }
    }
    ui.choice = ChoiceRequest(title, listOf("Play", "Shuffle", "Play next", "Add to the queue", "Add to playlist…"), -1) { i -> pick(i) }
}

/** A smart list's long-press menu: play, shuffle, edit (a copy of a ready-made one) and delete. */
internal fun smartMenu(state: AppState, s: SmartList, scope: CoroutineScope) {
    val lib = state.library ?: return
    val ui = state.ui
    val labels = ArrayList<String>()
    labels += "Play"
    labels += "Shuffle"
    labels += if (s.preset) "Edit a copy" else "Edit the rules"
    if (!s.preset) labels += "Delete"
    fun confirmDelete(k: Int) {
        if (k == 0) Store.deleteSmartList(s.id)
    }
    fun play(shuffle: Boolean) {
        scope.launch {
            val tracks = withContext(Dispatchers.Default) {
                runCatching { SmartEngine.evaluate(s, lib, Store.favourites(), Store.allStats()) }.getOrDefault(emptyList())
            }
            if (tracks.isEmpty()) state.toast("Nothing to play here yet") else playAndClose(state, if (shuffle) tracks.shuffled() else tracks, 0, smartContext(s))
        }
    }
    fun pick(i: Int) {
        if (i == 0) {
            play(false)
        } else if (i == 1) {
            play(true)
        } else if (i == 2) {
            ui.smartEdit = if (s.preset) s.copy(id = UUID.randomUUID().toString(), name = s.name + " (mine)", preset = false) else s
        } else if (i == 3) {
            ui.choice = ChoiceRequest("Delete “${s.name}”?", listOf("Delete", "Keep it"), 1) { k -> confirmDelete(k) }
        }
    }
    ui.choice = ChoiceRequest(s.name.ifBlank { "Untitled" }, labels, -1) { i -> pick(i) }
}

// ---------------------------------------------------------------- Shared pieces

@Composable
internal fun BrowseEmpty(loading: Boolean, look: SettingsLook, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val noAccess = remember(loading) {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_MEDIA_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            when {
                loading -> "Gathering your records…"
                // 2.16.0: without music access the crate can never fill; say what actually helps.
                !noAccess -> "The crate is empty for now. Add music to the phone, or choose other folders in Settings → Library."
                else -> "Ondelune needs access to your music. Allow Music and audio for Ondelune in App info, then come back."
            },
            color = look.inkDim,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun QuietLine(text: String, look: SettingsLook) {
    val skin = LocalSkin.current
    Text(
        text,
        color = look.inkDim,
        fontFamily = skin.displayItalic,
        fontStyle = FontStyle.Italic,
        fontSize = 16.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun HiResChipRow(state: AppState) {
    val ui = state.ui
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center) {
        Chip("Hi-res only", ui.browseHiRes) { ui.browseHiRes = !ui.browseHiRes }
    }
}

/** A small-caps heading between two fine gold rules. */
@Composable
private fun SectionRule(text: String, look: SettingsLook) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Hairline(look.gold.copy(alpha = 0.5f)) }
        SmallCaps(text, look.goldBright, Modifier.padding(horizontal = 12.dp), size = 10.sp, spacing = 3.sp)
        Box(Modifier.weight(1f)) { Hairline(look.gold.copy(alpha = 0.5f)) }
    }
}

/** The header of an artist, a genre or a folder: the name in the display serif, a line, Play and Shuffle. */
@Composable
private fun GroupHeader(title: String, subtitle: String, tracks: List<Track>, state: AppState, look: SettingsLook, context: PlayContext? = null) {
    val skin = LocalSkin.current
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // v2.2.0 polish: 32sp line height clipped Devanagari matras when a long name ellipsized; subtitle now ellipsizes.
        Text(title, color = look.ink, fontFamily = skin.display, fontSize = 28.sp, lineHeight = 32.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(subtitle, color = look.gold, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrassPlaque("Play", enabled = tracks.isNotEmpty(), compact = true) { playAndClose(state, tracks, 0, context) }
            BrassPlaque("Shuffle", enabled = tracks.size > 1, compact = true) { playAndClose(state, tracks.shuffled(), 0, context) }
        }
    }
}

/** A line of the engraved directory: the name in the serif, dotted leaders, and a small count at the right. */
@Composable
internal fun DirRow(
    name: String,
    trailing: String,
    look: SettingsLook,
    leading: (@Composable () -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onTap: () -> Unit,
) {
    val skin = LocalSkin.current
    val textW = remember { mutableFloatStateOf(0f) }
    val press = if (onLongPress != null) Modifier.tapAndHold(onTap, onLongPress) else Modifier.tap(onTap)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .then(press)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    // v0.9 A: the leader's dots are worked out once and drawn in one call.
                    .dottedLeader(look.gold, 0.55f, textW, dot = 0.7.dp, step = 4.dp, dy = 6.dp, gap = 6.dp, endInset = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    name,
                    color = look.ink,
                    fontFamily = skin.display,
                    fontSize = 19.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { textW.floatValue = it.size.width.toFloat() },
                    modifier = Modifier.padding(end = 18.dp),
                )
            }
            Text(trailing.uppercase(), color = look.inkDim, fontFamily = skin.body, fontSize = 9.sp, letterSpacing = 1.6.sp, maxLines = 1)
        }
        Hairline(look.gold.copy(alpha = 0.22f))
    }
}

/** "Title · Artist ........ HR 4:12" on the dark directory: serif, dotted leaders, the hi-res badge and the time. */
@Composable
internal fun SongLine(t: Track, look: SettingsLook, onTap: () -> Unit, onLongPress: () -> Unit) {
    val skin = LocalSkin.current
    val textW = remember { mutableFloatStateOf(0f) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .tapAndHold(onTap, onLongPress)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                // v0.9 A: the leader's dots are worked out once and drawn in one call.
                .dottedLeader(look.gold, 0.5f, textW, dot = 0.7.dp, step = 4.dp, dy = 6.dp, gap = 6.dp, endInset = 2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "${t.title} · ${t.artist}",
                color = look.ink,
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
        Text(formatTime(t.durationMs), color = look.inkDim, fontFamily = skin.body, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
    }
}

/** An album sleeve in a thin gold frame, its title in a thin serif below; tap for the sleeve pull, hold for the menu. */
@Composable
internal fun SleeveTile(state: AppState, album: Album, look: SettingsLook, modifier: Modifier = Modifier) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val bounds = remember { BoundsHolder() } // v0.9 A: bounds only when tapped (not on every scroll frame)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .trackBounds(bounds)
                .tapAndHold(
                    onTap = {
                        view.haptic(HapticFeedbackConstants.CONFIRM)
                        openAlbum(state, album, bounds.rect())
                    },
                    onLongPress = {
                        view.haptic(HapticFeedbackConstants.LONG_PRESS)
                        state.ui.menu = MenuTarget(null, album)
                    },
                )
                .border(0.8.dp, look.gold.copy(alpha = 0.75f))
                .padding(3.dp),
        ) {
            CachedSleeve(album.id, album.tracks.firstOrNull(), album.title, Modifier.fillMaxSize().sleeveWear(album.id), corner = 0.dp) // v0.9 B: wear
        }
        Spacer(Modifier.height(8.dp))
        Text(album.title, color = look.ink, fontFamily = skin.display, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(
            album.artist,
            color = look.inkDim,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** Kept for search results: a plain album tile (art, title, artist). */
@Composable
fun AlbumTile(album: Album, modifier: Modifier = Modifier, onTap: () -> Unit, onLongPress: () -> Unit) {
    val skin = LocalSkin.current
    Column(modifier.tapAndHold(onTap, onLongPress)) {
        CachedSleeve(album.id, album.tracks.firstOrNull(), album.title, Modifier.fillMaxWidth().aspectRatio(1f))
        Spacer(Modifier.height(6.dp))
        Text(album.title, color = skin.text, fontFamily = skin.display, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(album.artist, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- The section bodies

/**
 * One browse section's contents for [tab], or the destination [dest] inside it (an artist's, a genre's or a
 * folder's records). [columns] is the album grid's width: 2 on phones, 3–4 unfolded.
 */
@Composable
internal fun SectionBody(state: AppState, lib: Library, tab: CrateTab, dest: CrateDest?, look: SettingsLook, columns: Int, modifier: Modifier = Modifier) {
    // v1.0.11: the "Now playing" tag above every section's list.
    Column(modifier) {
        NowPlayingLine(state, look)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (dest) {
                is CrateDest.ArtistAt -> {
                    val a = lib.artistByName[dest.name]
                    if (a == null) {
                        QuietLine("This artist is no longer in the library.", look)
                    } else {
                        AlbumsBody(state, a.albums, look, columns, chip = false) {
                            GroupHeader(a.name, "${a.albums.size} record${if (a.albums.size == 1) "" else "s"} · ${a.tracks.size} songs", a.tracks, state, look)
                        }
                    }
                }
                is CrateDest.GenreAt -> {
                    val g = lib.genres.firstOrNull { it.name == dest.name }
                    if (g == null) {
                        QuietLine("No records under this genre any more.", look)
                    } else {
                        AlbumsBody(state, g.albums, look, columns, chip = false) {
                            GroupHeader(g.name, "${g.albums.size} record${if (g.albums.size == 1) "" else "s"} · ${g.tracks.size} songs", g.tracks, state, look)
                        }
                    }
                }
                is CrateDest.FolderAt -> FoldersBody(state, lib, dest.path, look)
                else -> when (tab) {
                    CrateTab.ALBUMS -> {
                        val hi = state.ui.browseHiRes
                        val albums = remember(lib, hi) { if (hi) lib.albums.filter { a -> a.tracks.any { it.isHiRes() } } else lib.albums }
                        AlbumsBody(state, albums, look, columns, chip = true, header = null)
                    }
                    CrateTab.ARTISTS -> ArtistsBody(state, lib, look)
                    CrateTab.GENRES -> GenresBody(state, lib, look)
                    CrateTab.FOLDERS -> FoldersBody(state, lib, "", look)
                    CrateTab.SONGS -> SongsBody(state, lib, look)
                    CrateTab.RECENT -> RecentBody(state, lib, look, columns)
                    CrateTab.PLAYLISTS -> PlaylistsBody(state, lib, look, columns)
                    CrateTab.SMART -> SmartBody(state, look)
                }
            }
        }
    }
}

@Composable
internal fun AlbumsBody(
    state: AppState,
    albums: List<Album>,
    look: SettingsLook,
    columns: Int,
    chip: Boolean,
    header: (@Composable () -> Unit)?,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (header != null) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "head") { header() }
        }
        if (chip) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "chip") { HiResChipRow(state) }
        }
        if (albums.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "quiet") { QuietLine("No records here.", look) }
        }
        items(albums, key = { it.id }, contentType = { "sleeve" }) { album ->
            SleeveTile(state, album, look)
        }
    }
}

@Composable
private fun ArtistsBody(state: AppState, lib: Library, look: SettingsLook) {
    val hi = state.ui.browseHiRes
    val artists = remember(lib, hi) { if (hi) lib.artists.filter { a -> a.tracks.any { it.isHiRes() } } else lib.artists }
    val view = LocalView.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 40.dp)) {
        item(key = "chip", contentType = "chip") { HiResChipRow(state) }
        items(artists, key = { "a:" + it.name }, contentType = { "dir" }) { artist ->
            DirRow(
                artist.name,
                "${artist.albums.size} record${if (artist.albums.size == 1) "" else "s"}",
                look,
                onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    groupMenu(state, artist.name, artist.tracks)
                },
            ) {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                browsePush(state, CrateDest.ArtistAt(artist.name))
            }
        }
    }
}

@Composable
private fun GenresBody(state: AppState, lib: Library, look: SettingsLook) {
    val view = LocalView.current
    if (lib.genres.isEmpty()) {
        QuietLine("Your files carry no genre tags yet.", look)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 40.dp)) {
        items(lib.genres, key = { "g:" + it.name }, contentType = { "dir" }) { g ->
            DirRow(
                g.name,
                "${g.tracks.size} songs",
                look,
                onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    groupMenu(state, g.name, g.tracks)
                },
            ) {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                browsePush(state, CrateDest.GenreAt(g.name))
            }
        }
    }
}

private fun collectTracks(node: FolderNode, out: MutableList<Track>) {
    out += node.tracks
    for (child in node.children.values) collectTracks(child, out)
}

/** v0.9.5: "Track 2" before "Track 10": digit runs compare by value, the rest case-insensitively. */
internal val naturalOrder: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    var result = 0
    while (result == 0 && i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var ei = i
            while (ei < a.length && a[ei].isDigit()) ei++
            var ej = j
            while (ej < b.length && b[ej].isDigit()) ej++
            val da = a.substring(i, ei).trimStart('0')
            val db = b.substring(j, ej).trimStart('0')
            result = if (da.length != db.length) da.length - db.length else da.compareTo(db)
            i = ei
            j = ej
        } else {
            result = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            i++
            j++
        }
    }
    if (result != 0) result else (a.length - i) - (b.length - j)
}

/** v0.9.5: songs inside one folder: track number first (unnumbered last), then the file name, naturally. */
internal val folderSongOrder: Comparator<Track> = Comparator { x, y ->
    val nx = if (x.trackNo > 0) x.trackNo else Int.MAX_VALUE
    val ny = if (y.trackNo > 0) y.trackNo else Int.MAX_VALUE
    if (nx != ny) nx.compareTo(ny) else naturalOrder.compare(x.fileName.ifEmpty { x.title }, y.fileName.ifEmpty { y.title })
}

/** Every song under a folder (recursive), folder by folder (natural order), then track number and name. */
internal fun folderTracks(node: FolderNode): List<Track> {
    val all = ArrayList<Track>()
    collectTracks(node, all)
    return all.sortedWith { x, y ->
        val f = naturalOrder.compare(x.folder, y.folder)
        if (f != 0) f else folderSongOrder.compare(x, y)
    }
}

/** v0.9.5: jumps the folder view to [path] ("" = all folders), replacing the folder steps on top of the stack. */
internal fun folderJump(state: AppState, path: String) {
    val base = state.ui.crateStack.dropLastWhile { it is CrateDest.FolderAt }
    state.ui.crateStack = if (path.isEmpty()) base else base + CrateDest.FolderAt(path)
}

/** The records (albums) of the songs under a folder, in the library's order. */
internal fun folderAlbums(lib: Library, node: FolderNode): List<Album> {
    val ids = HashSet<Long>()
    val all = ArrayList<Track>()
    collectTracks(node, all)
    for (t in all) ids += t.albumId
    return lib.albums.filter { it.id in ids }
}

@Composable
private fun FoldersBody(state: AppState, lib: Library, path: String, look: SettingsLook) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val node = lib.folderByPath[path] ?: lib.folderRoot
    val children = remember(node) { node.children.values.sortedWith { a, b -> naturalOrder.compare(a.name, b.name) } }
    val tracks = remember(node) { node.tracks.sortedWith(folderSongOrder) }
    val crumbs = remember(path) {
        val parts = path.split('/').filter { it.isNotEmpty() }
        listOf("" to "All folders") + parts.mapIndexed { i, part -> parts.take(i + 1).joinToString("/") to part }
    }
    // v1.0.11: the "Now playing" tag scrolls to the song (after the crumb and the sub-folders).
    val listState = rememberLazyListState()
    FocusTrackEffect(state, folderPlace(node.path), listState, tracks, 1 + children.size)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 40.dp)) {
        item(key = "crumb") {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                // Breadcrumb: each step is tappable and jumps back up to that folder.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (path.isNotEmpty()) {
                        Text(
                            "‹",
                            color = look.gold,
                            fontFamily = skin.body,
                            fontSize = 20.sp,
                            modifier = Modifier
                                .tap {
                                    view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                    folderJump(state, path.substringBeforeLast('/', ""))
                                }
                                .padding(end = 10.dp),
                        )
                    }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        crumbs.forEachIndexed { i, (p, label) ->
                            val last = i == crumbs.size - 1
                            if (i > 0) Text("  ›  ", color = look.gold.copy(alpha = 0.6f), fontFamily = skin.body, fontSize = 12.sp, maxLines = 1)
                            Text(
                                label,
                                color = if (last) look.gold else look.gold.copy(alpha = 0.7f),
                                fontFamily = skin.body,
                                fontSize = 12.sp,
                                letterSpacing = 1.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = (if (last) Modifier.weight(1f, fill = false) else Modifier.widthIn(max = 96.dp)).then(
                                    if (last) Modifier else Modifier.tap {
                                        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                                        folderJump(state, p)
                                    },
                                ),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrassPlaque("Play folder", enabled = node.totalCount > 0 || node.tracks.isNotEmpty(), compact = true) {
                        playAndClose(state, folderTracks(node))
                    }
                    BrassPlaque("Shuffle folder", enabled = node.totalCount > 1 || node.tracks.size > 1, compact = true) {
                        playAndClose(state, folderTracks(node).shuffled())
                    }
                }
            }
        }
        items(children, key = { "f:" + it.path }, contentType = { "dir" }) { child ->
            DirRow(
                child.name,
                "${child.totalCount}",
                look,
                leading = { GlyphIcon(Glyph.FOLDER, look.gold, 22.dp) },
                onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    groupMenu(state, child.name, folderTracks(child))
                },
            ) {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                browsePush(state, CrateDest.FolderAt(child.path))
            }
        }
        itemsIndexed(tracks, key = { _, t -> "t:" + t.id }, contentType = { _, _ -> "song" }) { i, t ->
            SongLine(t, look, onTap = { playAndClose(state, tracks, i) }, onLongPress = {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                state.ui.menu = MenuTarget(t, null)
            })
        }
    }
}

@Composable
private fun SongsBody(state: AppState, lib: Library, look: SettingsLook) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hi = state.ui.browseHiRes
    val songs = remember(lib, hi) { if (hi) lib.songsAZ.filter { it.isHiRes() } else lib.songsAZ }
    val letterIndex: Map<Char, Int> = remember(lib, hi, songs) {
        if (!hi) {
            lib.letterIndex
        } else {
            val m = LinkedHashMap<Char, Int>()
            songs.forEachIndexed { i, t ->
                // 2.16.0: the same normalised key songsAZ is sorted by (raw "É"/"(" gave stray letters and '#' mid-list).
                val c = normalize(t.title).firstOrNull()?.let { if (it.isLetter()) it.uppercaseChar() else '#' } ?: '#'
                if (c !in m) m[c] = i
            }
            m
        }
    }
    val letters = remember(letterIndex) { letterIndex.keys.toList() }
    FocusTrackEffect(state, songsPlace(), listState, songs, 1) // v1.0.11: +1 for the hi-res chip
    val view = LocalView.current
    val skin = LocalSkin.current
    // v2.2.0 final2: one rail letter's slot (the theme's 24 sp line, scaled by font size)
    val lineH = LocalTextStyle.current.lineHeight
    val railSlot = with(LocalDensity.current) { max(if (lineH.isSp) lineH.toDp().value else 0f, 10.sp.toDp().value * 1.25f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val railH = maxHeight
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxHeight(),
            state = listState,
            contentPadding = PaddingValues(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 40.dp),
        ) {
            item(key = "chip", contentType = "chip") { HiResChipRow(state) }
            itemsIndexed(songs, key = { _, t -> t.id }, contentType = { _, _ -> "song" }) { i, t ->
                SongLine(t, look, onTap = { playAndClose(state, songs, i) }, onLongPress = {
                    view.haptic(HapticFeedbackConstants.LONG_PRESS)
                    state.ui.menu = MenuTarget(t, null)
                })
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
                            // +1: the hi-res chip is the list's first item.
                            val idx = letterIndex[letters[i]] ?: return
                            scope.launch { listState.scrollToItem(idx + 1) }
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
                            letterIndex[letters[i]]?.let { idx -> scope.launch { listState.scrollToItem(idx + 1) } }
                        }
                    },
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // v2.2.0 final2: Latin + Devanagari initials (60+) ran past the rail's height and off its touch map; show an even sample that fits (each where a touch lands)
                val cap = ((railH.value - 16f) / railSlot).toInt().coerceAtLeast(2)
                val shown = if (letters.size <= cap) letters else List(cap) { j -> letters[(((j + 0.5f) * letters.size) / cap).toInt().coerceIn(0, letters.size - 1)] }
                shown.forEach { c -> Text(c.toString(), color = look.gold, fontSize = 10.sp, fontFamily = skin.body) }
            }
        }
    }
    }
}

private fun recentlyPlayed(lib: Library): List<Track> =
    Store.allStats().entries.filter { it.value.lastPlayed > 0 }.sortedByDescending { it.value.lastPlayed }
        .mapNotNull { lib.byId[it.key] }.take(30)

@Composable
private fun RecentBody(state: AppState, lib: Library, look: SettingsLook, columns: Int) {
    val view = LocalView.current
    val storeVersion by Store.version.collectAsState()
    // 2.15.0: sorting every play stat ran on the main thread on each play; the first frame is computed once, refreshes run off-thread and keep the last list meanwhile.
    // 2.15.0: key(lib) so a rescan never keeps the old library's tracks on screen (tappable) while the refresh runs.
    val played by key(lib) {
        produceState(remember { recentlyPlayed(lib) }, storeVersion) {
            value = withContext(Dispatchers.Default) { recentlyPlayed(lib) }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { SectionRule("Recently played", look) }
        if (played.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { QuietLine("Records you play will gather here.", look) }
        }
        itemsIndexed(played, key = { _, t -> "p:" + t.id }, span = { _, _ -> GridItemSpan(maxLineSpan) }, contentType = { _, _ -> "song" }) { i, t ->
            SongLine(t, look, onTap = { playAndClose(state, played, i) }, onLongPress = {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                state.ui.menu = MenuTarget(t, null)
            })
        }
        item(span = { GridItemSpan(maxLineSpan) }) { SectionRule("Recently added", look) }
        items(lib.recentlyAdded, key = { "a:" + it.id }, contentType = { "sleeve" }) { album -> SleeveTile(state, album, look) }
    }
}

@Composable
private fun PlaylistsBody(state: AppState, lib: Library, look: SettingsLook, columns: Int) {
    val skin = LocalSkin.current
    val view = LocalView.current
    val ui = state.ui
    val storeVersion by Store.version.collectAsState()
    val playlists = remember(storeVersion) { Store.playlists().sortedByDescending { it.createdAt } }
    val importPlaylists = rememberPlaylistImporter(state)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                BrassPlaque("Import…", compact = true) { importPlaylists() }
                BrassPlaque("The listening room", compact = true) {
                    ui.wallDirect = false
                    ui.wallOpen = true
                }
            }
        }
        item(key = "new") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .border(0.8.dp, look.gold.copy(alpha = 0.6f))
                        .tap {
                            view.haptic(HapticFeedbackConstants.CONFIRM)
                            ui.mixtape = ""
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(28.dp)) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val r = size.minDimension / 2f
                        drawLine(look.goldBright, c + Offset(-r, 0f), c + Offset(r, 0f), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(look.goldBright, c + Offset(0f, -r), c + Offset(0f, r), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("New playlist", color = look.ink, fontFamily = skin.display, fontSize = 15.sp, maxLines = 1)
                Text("Build a mixtape", color = look.inkDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp, maxLines = 1)
            }
        }
        items(playlists, key = { "p:" + it.id }, contentType = { "mix" }) { p ->
            val bounds = remember { BoundsHolder() } // v0.9 A
            val count = remember(p.trackIds, lib) { p.trackIds.count { lib.byId.containsKey(it) } }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .trackBounds(bounds)
                        .tapAndHold(
                            onTap = {
                                view.haptic(HapticFeedbackConstants.CONFIRM)
                                ui.openList(CrateDest.PlaylistAt(p.id), bounds.rect())
                            },
                            onLongPress = {
                                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                                playlistMenu(state, p)
                            },
                        )
                        .brassFrame(look, 5.dp),
                ) {
                    PlaylistCover(p, lib, Modifier.fillMaxSize())
                }
                Spacer(Modifier.height(8.dp))
                Text(p.name, color = look.ink, fontFamily = skin.display, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count song${if (count == 1) "" else "s"}", color = look.inkDim, fontFamily = skin.body, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SmartBody(state: AppState, look: SettingsLook) {
    val view = LocalView.current
    val ui = state.ui
    val scope = rememberCoroutineScope()
    val storeVersion by Store.version.collectAsState()
    val mine = remember(storeVersion) { Store.smartLists() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 40.dp)) {
        item(key = "new") {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center) {
                BrassPlaque("New smart list", compact = true) { ui.smartEdit = SmartList.blank() }
            }
        }
        if (mine.isNotEmpty()) {
            item(key = "h:mine") { SectionRule("Yours", look) }
            items(mine, key = { "s:" + it.id }, contentType = { "smart" }) { s -> SmartRow(state, s, look, scope, view) }
        }
        item(key = "h:ready") { SectionRule("Ready-made", look) }
        items(SmartEngine.presets, key = { "r:" + it.id }, contentType = { "smart" }) { s -> SmartRow(state, s, look, scope, view) }
        item(key = "h:moods") { SectionRule("Moods", look) }
        items(SmartEngine.moodLists, key = { "m:" + it.id }, contentType = { "smart" }) { s -> SmartRow(state, s, look, scope, view) }
    }
}

@Composable
private fun SmartRow(state: AppState, s: SmartList, look: SettingsLook, scope: CoroutineScope, view: android.view.View) {
    val bounds = remember { BoundsHolder() } // v0.9 A
    Box(Modifier.fillMaxWidth().trackBounds(bounds)) {
        DirRow(
            s.name.ifBlank { "Untitled" },
            if (s.preset) "ready-made" else "${s.rules.size} rule${if (s.rules.size == 1) "" else "s"}",
            look,
            leading = { EngravedRowIcon(RowIcon.SMART, Modifier.size(22.dp)) },
            onLongPress = {
                view.haptic(HapticFeedbackConstants.LONG_PRESS)
                smartMenu(state, s, scope)
            },
        ) {
            view.haptic(HapticFeedbackConstants.CONFIRM)
            state.ui.openList(CrateDest.SmartAt(s), bounds.rect())
        }
    }
}
