package com.ondelune.player.ui

import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.playlistio.ImportCandidate
import com.ondelune.player.playlistio.PlaylistIo
import kotlinx.coroutines.launch

/** Opens the system picker for playlist files; the results appear in [ImportResultSheet]. */
@Composable
fun rememberPlaylistImporter(state: AppState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val lib = state.library
            if (lib == null) {
                state.toast("The library is still loading")
            } else {
                state.toast(if (uris.size == 1) "Reading the playlist…" else "Reading ${uris.size} playlists…")
                scope.launch {
                    val found = PlaylistIo.readCandidates(context, uris, lib)
                    if (found.isNotEmpty()) state.ui.importResults = found
                }
            }
        }
    }
    return { launcher.launch(PlaylistIo.IMPORT_MIME_TYPES) }
}

/** Opens a folder picker and writes every playlist there as an .m3u8 file. */
@Composable
fun rememberPlaylistExportAll(state: AppState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val lib = state.library
        if (uri != null && lib != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            scope.launch {
                val n = PlaylistIo.exportAll(context, uri, lib)
                state.toast(
                    when (n) {
                        0 -> "Nothing was exported"
                        1 -> "1 playlist exported"
                        else -> "$n playlists exported"
                    },
                )
            }
        }
    }
    return { launcher.launch(null) }
}

/** One card per imported file: name, "matched 47 of 52", the missing songs, Keep or Discard. */
@Composable
fun ImportResultSheet(state: AppState) {
    val ui = state.ui
    val live = ui.importResults
    // v2.2.0 final2: keep the last cards through the sheet's fade-out (the list emptied and the title flipped to plural).
    val held = remember { arrayOfNulls<List<ImportCandidate>>(1) }
    if (live != null) held[0] = live
    val results = held[0]
    val skin = LocalSkin.current
    val view = LocalView.current
    fun remove(c: ImportCandidate) {
        val left = (ui.importResults ?: emptyList()).filter { it.key != c.key }
        ui.importResults = left.ifEmpty { null }
    }
    GlassSheet(live != null, onDismiss = { ui.importResults = null }, heightFraction = 0.82f) {
        SheetTitle(
            if ((results?.size ?: 0) == 1) "Imported playlist" else "Imported playlists",
            "Keep what you like; nothing is saved until you do.",
        )
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(results ?: emptyList(), key = { it.key }) { c ->
                var open by remember(c.key) { mutableStateOf(false) }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.035f))
                        .border(1.dp, skin.accent.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                        .animateContentSize(spring(dampingRatio = 0.9f, stiffness = 380f))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(c.name, color = skin.text, fontFamily = skin.display, fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (c.total > 0) "matched ${c.total - c.missing.size} of ${c.total}" else (c.note ?: "No songs found"),
                        color = skin.accent,
                        fontFamily = skin.displayItalic,
                        fontStyle = FontStyle.Italic,
                        fontSize = 16.sp,
                    )
                    val note = c.note
                    if (note != null && c.total > 0) {
                        Text(note, color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp)
                    }
                    if (c.missing.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            (if (open) "Hide missing songs" else "Show ${c.missing.size} missing song${if (c.missing.size == 1) "" else "s"}"),
                            color = skin.accentBright,
                            fontFamily = skin.body,
                            fontSize = 12.sp,
                            letterSpacing = 1.sp,
                            modifier = Modifier.tap { open = !open }.padding(vertical = 4.dp),
                        )
                        if (open) {
                            Column(Modifier.padding(start = 6.dp, top = 2.dp)) {
                                c.missing.take(300).forEach { e ->
                                    Text(e.display(), color = skin.textDim, fontFamily = skin.body, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (c.missing.size > 300) {
                                    Text("and ${c.missing.size - 300} more", color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        GoldButton("Keep", filled = true, enabled = c.trackIds.isNotEmpty()) {
                            if (ui.importResults?.any { it.key == c.key } != true) return@GoldButton // v2.2.0 final2: a held card (fading out) must not be kept twice
                            view.haptic(HapticFeedbackConstants.CONFIRM)
                            PlaylistIo.keep(c)
                            state.toast("“${c.name}” is in your playlists")
                            remove(c)
                        }
                        GoldButton("Discard") { remove(c) }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
