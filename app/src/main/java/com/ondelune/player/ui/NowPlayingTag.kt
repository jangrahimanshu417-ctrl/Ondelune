package com.ondelune.player.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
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

/** 2.15.0: how a [FitRecordText] line is drawn: its size, its lines, the (maybe shortened) text and the line's full-size height. */
private class RecordFit(val size: Float, val lines: Int, val text: String, val shortened: Boolean, val minH: Int)

/**
 * 2.15.0: a record's title or artist line that is never cut. Drawn exactly as a plain Text (same family, colour, size, spacing)
 * whenever it fits; a longer name first shrinks in 0.5 sp steps down to [minScale], then (when [maxLines] allows) takes a second
 * line, and only then ends in an ellipsis. The ellipsis is placed by hand and drawn with TextOverflow.Visible, because Compose clips
 * an overflowing Text to its box, which cut the tops and tails of the display and hand fonts. With [wrapFirst] the text wraps at
 * full size before it shrinks (the Nightstand's two-line title). The line keeps its full-size height, so nothing below it moves.
 */
@Composable
internal fun FitRecordText(
    text: String,
    color: Color,
    fontFamily: FontFamily,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontStyle: FontStyle? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = 1,
    wrapFirst: Boolean = false,
    minScale: Float = 0.72f,
    contentAlignment: Alignment = Alignment.Center, // 2.15.0: where a shrunk line sits in its full-size height
) {
    val base = LocalTextStyle.current.merge(
        TextStyle(
            color = color, fontSize = fontSize, fontFamily = fontFamily, fontStyle = fontStyle,
            letterSpacing = letterSpacing, lineHeight = lineHeight, textAlign = textAlign,
        ),
    )
    val lines = maxLines.coerceAtLeast(1)
    BoxWithConstraints(modifier) {
        val availPx = constraints.maxWidth
        if (!constraints.hasBoundedWidth || availPx <= 0 || !fontSize.isSp || text.isEmpty()) {
            Text(text, style = base, maxLines = lines, overflow = TextOverflow.Ellipsis)
        } else {
        val measurer = rememberTextMeasurer()
        val dens = LocalDensity.current
        val fit = remember(text, availPx, base, lines, wrapFirst, minScale, dens) {
            fun lay(s: Float, n: Int, str: String): TextLayoutResult = measurer.measure(
                str, base.copy(fontSize = s.sp), overflow = TextOverflow.Clip, softWrap = n > 1, maxLines = n,
                constraints = Constraints(maxWidth = availPx),
            )
            val full = fontSize.value
            val floor = full * minScale.coerceIn(0.3f, 1f)
            val sizes = ArrayList<Float>()
            var v = full
            while (v > floor) {
                sizes += v
                v -= 0.5f
            }
            sizes += floor
            val minH = lay(full, if (wrapFirst) lines else 1, text).size.height
            val plan = if (wrapFirst || lines == 1) sizes.map { it to lines } else sizes.map { it to 1 } + sizes.map { it to lines }
            for ((s, n) in plan) {
                if (!lay(s, n, text).hasVisualOverflow) return@remember RecordFit(s, n, text, false, minH)
            }
            // Still too long at the smallest size: the longest start that fits with an ellipsis.
            var lo = 0
            var hi = text.length
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (!lay(floor, lines, text.take(mid).trimEnd() + "\u2026").hasVisualOverflow) lo = mid else hi = mid - 1
            }
            if (lo > 0 && lo < text.length && text[lo - 1].isHighSurrogate()) lo--
            RecordFit(floor, lines, text.take(lo).trimEnd() + "\u2026", true, minH)
        }
        val minHDp = with(dens) { fit.minH.toDp() }
        Box(Modifier.heightIn(min = minHDp), contentAlignment = contentAlignment) {
            Text(
                fit.text,
                style = if (fit.size == fontSize.value) base else base.copy(fontSize = fit.size.sp),
                maxLines = fit.lines,
                overflow = if (fit.shortened) TextOverflow.Visible else TextOverflow.Ellipsis,
            )
        }
        }
    }
}
