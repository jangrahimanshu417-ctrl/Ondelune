package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.library.Track
import com.ondelune.player.store.SmartEngine
import com.ondelune.player.store.Store

/*
 * v1.0.11: the "Now playing" tag shown over every music list; a tap takes the list to the playing song.
 * A request is [UiState.focusTrack] plus [UiState.focusPlace], the list that should answer it.
 */

private val TAG_IVORY = Color(0xFFF3EAD6)

internal fun normFolder(path: String): String = path.split('/').filter { it.isNotEmpty() }.joinToString("/")

internal fun songsPlace(): String = "songs"
internal fun folderPlace(path: String): String = "folder:" + normFolder(path)
internal fun albumPlace(id: Long): String = "album:$id"
internal fun listPlace(d: CrateDest): String = when (d) {
    is CrateDest.PlaylistAt -> "list:p:" + d.id
    is CrateDest.SmartAt -> "list:s:" + d.list.id
    else -> ""
}

internal fun focusTrackIn(state: AppState, place: String, id: Long) {
    state.ui.focusPlace = place
    state.ui.focusTrack = id
}

/** v1.0.11: opens the playing song's album (the sleeve pull) and points its liner notes at the song. */
internal fun openPlayingAlbum(state: AppState) {
    val t = state.current ?: return
    val lib = state.library ?: return
    if (lib.albumById[t.albumId] == null) {
        state.toast("This song's album is no longer in the library")
        return
    }
    val ui = state.ui
    if (ui.crateStack.lastOrNull() != CrateDest.AlbumAt(t.albumId)) {
        if (ui.crateOpen && !ui.wallOpen) {
            ui.pullFrom = Rect.Zero
            browsePush(state, CrateDest.AlbumAt(t.albumId))
        } else {
            ui.openCrate(dest = CrateDest.AlbumAt(t.albumId))
        }
    }
    focusTrackIn(state, albumPlace(t.albumId), t.id)
}

/** v1.0.11: what the tag does in the browse screen's lists, by the place showing now. */
internal fun nowPlayingJump(state: AppState) {
    val t = state.current ?: return
    val ui = state.ui
    ui.focusTrack = null
    val top = ui.crateStack.lastOrNull()
    when {
        top is CrateDest.AlbumAt -> openPlayingAlbum(state)
        top is CrateDest.FolderAt || (top == null && ui.crateTab == CrateTab.FOLDERS) -> {
            val path = normFolder(t.folder)
            if (top !is CrateDest.FolderAt || normFolder(top.path) != path) folderJump(state, path)
            focusTrackIn(state, folderPlace(path), t.id)
        }
        top == null && ui.crateTab == CrateTab.SONGS -> {
            if (ui.browseHiRes && !t.isHiRes()) {
                state.toast("The playing song is hidden by \"Hi-res only\"")
            } else {
                focusTrackIn(state, songsPlace(), t.id)
            }
        }
        top == null && (ui.crateTab == CrateTab.PLAYLISTS || ui.crateTab == CrateTab.SMART) -> {
            val dest = playingListDest(state)
            if (dest != null) {
                ui.openList(dest)
                focusTrackIn(state, listPlace(dest), t.id)
            } else {
                openPlayingAlbum(state)
            }
        }
        else -> openPlayingAlbum(state)
    }
}

/** The playlist or smart list the queue was started from, when it still exists. */
internal fun playingListDest(state: AppState): CrateDest? {
    val ctx = state.playContext ?: return null
    return when (ctx.kind) {
        PlayContext.PLAYLIST -> if (Store.playlist(ctx.id) != null) CrateDest.PlaylistAt(ctx.id) else null
        PlayContext.SMART -> {
            val s = Store.smartLists().firstOrNull { it.id == ctx.id }
                ?: SmartEngine.presets.firstOrNull { it.id == ctx.id }
                ?: SmartEngine.moodLists.firstOrNull { it.id == ctx.id }
            s?.let { CrateDest.SmartAt(it) }
        }
        else -> null
    }
}

/**
 * v1.0.11: answers a "Now playing" request aimed at [place]: scrolls [listState] to the song (item
 * [firstIndex] + its position in [tracks]), a little below the top, then clears the request.
 */
@Composable
internal fun FocusTrackEffect(state: AppState, place: String, listState: LazyListState, tracks: List<Track>, firstIndex: Int) {
    val ui = state.ui
    val want = ui.focusTrack
    val wantPlace = ui.focusPlace
    LaunchedEffect(want, wantPlace, place, tracks) {
        if (want == null || wantPlace != place) return@LaunchedEffect
        // A smart list is still being worked out: wait for its tracks.
        if (tracks.isEmpty()) return@LaunchedEffect
        val i = tracks.indexOfFirst { it.id == want }
        if (i < 0) {
            ui.focusTrack = null
            state.toast("The playing song is not in this list")
            return@LaunchedEffect
        }
        val lift = (listState.layoutInfo.viewportSize.height / 3).coerceAtLeast(0)
        listState.animateScrollToItem(firstIndex + i, -lift)
        // Cleared only after the scroll: clearing changes this effect's key and would cancel it.
        ui.focusTrack = null
    }
}

/** v1.0.11: the small bronze "Now playing" pill; shown only while a song is loaded. */
@Composable
internal fun NowPlayingTag(state: AppState, look: SettingsLook, modifier: Modifier = Modifier, onTap: () -> Unit = { nowPlayingJump(state) }) {
    if (state.current == null) return
    val view = LocalView.current
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(50)
    val bronze = androidx.compose.ui.graphics.lerp(look.gold, Color.Black, 0.6f).copy(alpha = 0.82f)
    Row(
        modifier
            .background(bronze, shape)
            .border(0.8.dp, look.gold.copy(alpha = 0.9f), shape)
            .tap {
                view.haptic(HapticFeedbackConstants.CLOCK_TICK)
                onTap()
            }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A little equaliser: three bars.
        Canvas(Modifier.size(10.dp)) {
            val bw = size.width / 5f
            val hs = floatArrayOf(0.55f, 1f, 0.75f)
            for (k in 0..2) {
                val h = size.height * hs[k]
                drawRect(TAG_IVORY, Offset(bw * (k * 2), size.height - h), Size(bw, h))
            }
        }
        Spacer(Modifier.width(6.dp))
        Text("NOW PLAYING", color = TAG_IVORY, fontFamily = skin.body, fontSize = 11.sp, letterSpacing = 1.6.sp, maxLines = 1)
    }
}

/** v1.0.11: the tag on its own thin line, at the end, above a list. */
@Composable
internal fun NowPlayingLine(state: AppState, look: SettingsLook) {
    if (state.current == null) return
    Row(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        NowPlayingTag(state, look)
    }
}
