package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.FormatFilter
import com.ondelune.player.library.SearchResults
import com.ondelune.player.library.Track
import com.ondelune.player.lyrics.LyricsRepo
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.min

/** Sleeves rise from the bottom with a soft, staggered spring. */
@Composable
private fun Rising(key: Any, order: Int, content: @Composable () -> Unit) {
    val p = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        delay(min(order, 14) * 26L)
        p.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
    }
    Box(
        Modifier.graphicsLayer {
            translationY = (1f - p.value) * 90.dp.toPx()
            alpha = p.value.coerceIn(0f, 1f)
        },
    ) { content() }
}

/** The record-crate search: a dark overlay where results rise like sleeves pulled from a crate. */
@Composable
fun SearchOverlay(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    AnimatedVisibility(
        ui.searchOpen,
        enter = fadeIn(tween(260)) + slideInVertically(tween(320)) { -it / 6 },
        exit = fadeOut(tween(240)) + slideOutVertically(tween(260)) { -it / 8 },
    ) {
        val context = LocalContext.current
        val focus = LocalFocusManager.current
        val view = LocalView.current
        val requester = remember { FocusRequester() }
        var query by remember { mutableStateOf("") }
        var filters by remember { mutableStateOf(setOf<FormatFilter>()) }
        var results by remember { mutableStateOf(SearchResults()) }
        // 2.16.0: the query (and filters) [results] belong to; until the new query's results arrive the old ones show
        // dimmed (or nothing), never a false "Nothing in the crate…".
        var resultsFor by remember { mutableStateOf<Pair<String, Set<FormatFilter>>?>(null) }
        var lyrics by remember { mutableStateOf<Map<Long, List<Pair<String, String>>>>(emptyMap()) }
        val storeVersion by Store.version.collectAsState()
        val recent = remember(storeVersion) { Store.recentSearches() }

        LaunchedEffect(Unit) {
            delay(120)
            runCatching { requester.requestFocus() }
            lyrics = withContext(Dispatchers.IO) { LyricsRepo.cachedTexts(context) }
        }
        LaunchedEffect(query, filters, lyrics, state.library) {
            delay(120)
            val index = state.index
            val q = query
            val f = filters
            results = if (index == null) SearchResults() else withContext(Dispatchers.Default) { index.search(q, f, lyrics) }
            resultsFor = q to f
        }

        fun play(list: List<Track>, i: Int, ctx: PlayContext? = null) {
            view.haptic(HapticFeedbackConstants.CONFIRM)
            Store.addRecentSearch(query)
            focus.clearFocus()
            state.play(list, i, ctx)
            ui.searchOpen = false
            ui.crateOpen = false
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xF5050710), Color(0xFA0A0D18))))
                .tap { }
                .statusBarsPadding()
                .navigationBarsPadding() // v2.2.0 polish: in landscape the side nav bar covered the close button and the last results
                .imePadding(),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlyphIcon(Glyph.SEARCH, skin.accent, 20.dp)
                    Spacer(Modifier.width(10.dp))
                    FieldText(
                        query,
                        { query = it },
                        "Title, artist, album, folder, a lyric…",
                        Modifier.weight(1f),
                        focusRequester = requester,
                        fontSize = 22.sp,
                        onDone = { focus.clearFocus() },
                    )
                    GlyphIcon(Glyph.CLOSE, skin.textDim, 18.dp) {
                        focus.clearFocus()
                        ui.searchOpen = false
                    }
                }
                Box(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) { Hairline(skin.accent.copy(alpha = 0.6f)) }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(FormatFilter.entries.toList()) { f ->
                        Chip(f.label, f in filters) {
                            filters = if (f in filters) filters - f else filters + f
                            view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))

                if (query.isBlank() && filters.isEmpty()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        if (recent.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SmallCaps("Recent searches", skin.textDim, Modifier.weight(1f))
                                SmallCaps("Clear", skin.accent, Modifier.tap { Store.clearRecentSearches() })
                            }
                            Spacer(Modifier.height(10.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(recent) { r -> Chip(r, false) { query = r } }
                            }
                        } else {
                            Text(
                                "Try a few letters: “cdl” finds Clair de Lune. Accents and small typos are forgiven.",
                                color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                            )
                        }
                    }
                } else if (results.isEmpty) {
                    if (resultsFor == (query to filters)) {
                        Text(
                            "Nothing in the crate by that name.",
                            color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                            modifier = Modifier.padding(18.dp),
                        )
                    }
                } else {
                    val r = results
                    val fresh = resultsFor == (query to filters)
                    LazyColumn(Modifier.fillMaxSize().graphicsLayer { alpha = if (fresh) 1f else 0.4f }, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 40.dp)) {
                        if (r.albums.isNotEmpty()) {
                            item(key = "h_albums") { GroupTitle("Albums") }
                            item(key = "albums_row") {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    itemsIndexed(r.albums, key = { _, h -> "a" + h.album.id }) { i, h ->
                                        Rising("a${h.album.id}", i) {
                                            Column(Modifier.width(118.dp)) {
                                                AlbumTile(h.album, onTap = { play(h.album.tracks, 0, albumContext(h.album)) }, onLongPress = { ui.menu = MenuTarget(null, h.album) })
                                                WhyTag(h.reason)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (r.artists.isNotEmpty()) {
                            item(key = "h_artists") { GroupTitle("Artists") }
                            item(key = "artists_row") {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    itemsIndexed(r.artists, key = { _, h -> "r" + h.artist.name }) { i, h ->
                                        Rising("r${h.artist.name}", i) {
                                            Chip(h.artist.name, false) {
                                                ui.searchOpen = false
                                                ui.openCrate(CrateTab.ARTISTS, CrateDest.ArtistAt(h.artist.name))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (r.songs.isNotEmpty()) {
                            item(key = "h_songs") { GroupTitle("Songs") }
                            val list = r.songs.map { it.track }
                            itemsIndexed(r.songs, key = { _, h -> "s" + h.track.id }) { i, h ->
                                Rising("s${h.track.id}", i) {
                                    TrackRow(h.track, tag = h.reason.uppercase(), onClick = { play(list, i) }, onLongPress = { ui.menu = MenuTarget(h.track, null) })
                                }
                            }
                        }
                        if (r.folders.isNotEmpty()) {
                            item(key = "h_folders") { GroupTitle("Folders") }
                            itemsIndexed(r.folders, key = { _, h -> "f" + h.folder.path }) { i, h ->
                                Rising("f${h.folder.path}", i) {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .tap {
                                                ui.searchOpen = false
                                                ui.openCrate(CrateTab.FOLDERS, CrateDest.FolderAt(h.folder.path))
                                            }
                                            .padding(vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        GlyphIcon(Glyph.FOLDER, skin.accent, 20.dp)
                                        Spacer(Modifier.width(10.dp))
                                        Text(h.folder.path, color = skin.text, fontFamily = skin.display, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        WhyTag("folder")
                                    }
                                }
                            }
                        }
                        if (r.lyrics.isNotEmpty()) {
                            item(key = "h_lyrics") { GroupTitle("Lyrics") }
                            val list = r.lyrics.map { it.track }
                            itemsIndexed(r.lyrics, key = { _, h -> "l" + h.track.id }) { i, h ->
                                Rising("l${h.track.id}", i) {
                                    Column(Modifier.fillMaxWidth().tapAndHold({ play(list, i) }, { ui.menu = MenuTarget(h.track, null) }).padding(vertical = 8.dp)) {
                                        Text("“${h.line}”", color = skin.accentBright, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("${h.track.title} · ${h.track.artist}", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: long titles cut off without an ellipsis
                                        WhyTag("lyric line")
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
private fun GroupTitle(text: String) {
    val skin = LocalSkin.current
    SmallCaps(text, skin.accent, Modifier.padding(top = 16.dp, bottom = 8.dp), size = 11.sp, spacing = 3.sp)
}

@Composable
private fun WhyTag(reason: String) {
    val skin = LocalSkin.current
    Text(
        reason.uppercase(),
        color = skin.accent,
        fontSize = 9.sp,
        letterSpacing = 1.4.sp,
        fontFamily = skin.body,
        maxLines = 1,
        modifier = Modifier
            .padding(top = 4.dp)
            .border(1.dp, skin.accent.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

