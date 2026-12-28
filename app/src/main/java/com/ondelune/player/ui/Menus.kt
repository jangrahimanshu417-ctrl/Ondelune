package com.ondelune.player.ui

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.SleepTimer
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.store.Store
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

@Composable
private fun MenuItem(text: String, glyph: Glyph? = null, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val view = LocalView.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .tap {
                view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
            .padding(vertical = 13.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            GlyphIcon(glyph, skin.accent, 18.dp)
            Spacer(Modifier.width(14.dp))
        }
        Text(text, color = skin.text, fontFamily = skin.display, fontSize = 18.sp)
    }
}

/** Long-press menu for a song or an album. */
@Composable
fun TrackMenuSheet(state: AppState) {
    val ui = state.ui
    val live = ui.menu
    // v2.2.0 final2: keep the song/album through the sheet's slide-out (it emptied to a blank header and three bare actions).
    val held = remember { arrayOfNulls<MenuTarget>(1) }
    if (live != null) held[0] = live
    val target = held[0]
    val skin = LocalSkin.current
    GlassSheet(visible = live != null, onDismiss = { ui.menu = null }, maxWidth = 560.dp, heightFraction = 0.8f) {
        val t = target?.track
        val a = target?.album ?: t?.let { state.library?.albumOf(it) }
        val tracks = when {
            t != null -> listOf(t)
            a != null -> a.tracks
            else -> emptyList()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArtSleeve(a?.id ?: t?.albumId, t ?: a?.tracks?.firstOrNull(), a?.title ?: t?.album ?: "", Modifier.size(64.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(t?.title ?: a?.title ?: "", color = skin.text, fontFamily = skin.display, fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(t?.artist ?: a?.artist ?: "", color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: long artist names cut off without an ellipsis
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                // v2.2.0 final2: the held song stays visible while the sheet slides out; swallow taps then so nothing runs twice.
                .pointerInput(live == null) {
                    if (live == null) awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                },
        ) {
            if (t == null && a != null) {
                MenuItem("Play", Glyph.PLAY) {
                    state.play(a.tracks, 0, albumContext(a))
                    ui.menu = null
                    ui.crateOpen = false
                }
            }
            MenuItem("Play next", Glyph.NEXT) {
                state.playNext(tracks)
                ui.menu = null
            }
            MenuItem("Add to queue", Glyph.QUEUE) {
                state.enqueue(tracks)
                ui.menu = null
            }
            MenuItem("Add to playlist…", Glyph.PLUS) {
                ui.addToPlaylist = tracks.map { it.id }
                ui.menu = null
            }
            if (t != null) {
                val storeVersion by Store.version.collectAsState()
                val fav = remember(storeVersion, t.id) { Store.isFavourite(t.id) }
                MenuItem(if (fav) "Remove from favourites" else "Favourite", if (fav) Glyph.HEART_FILLED else Glyph.HEART) {
                    val now = Store.toggleFavourite(t.id)
                    state.toast(if (now) "Added to favourites" else "Removed from favourites")
                    ui.menu = null
                }
            }
            // v1.0.11: "Delete from phone…" sits high in the list (it was last, below the fold on small screens),
            // and an album's menu offers it too: one song goes straight to the warning, more open the tracks.
            if (t != null) {
                MenuItem("Delete from phone…", Glyph.MORE) {
                    ui.menu = null
                    ui.deleteTrack = t
                }
            } else if (a != null && a.tracks.isNotEmpty()) {
                MenuItem("Delete from phone…", Glyph.MORE) {
                    ui.menu = null
                    if (a.tracks.size == 1) {
                        ui.deleteTrack = a.tracks[0]
                    } else {
                        ui.openCrate(CrateTab.ALBUMS, CrateDest.AlbumAt(a.id))
                        state.toast("Hold a song to delete it from your phone")
                    }
                }
            }
            if (a != null && t != null) {
                MenuItem("Go to album", Glyph.MORE) {
                    ui.menu = null
                    ui.openCrate(CrateTab.ALBUMS, CrateDest.AlbumAt(a.id))
                }
            } else if (a != null) {
                MenuItem("See the tracks", Glyph.MORE) {
                    ui.menu = null
                    ui.openCrate(CrateTab.ALBUMS, CrateDest.AlbumAt(a.id))
                }
            }
            val artistName = a?.artist ?: t?.artist
            if (artistName != null && state.library?.artistByName?.containsKey(artistName) == true) {
                MenuItem("Go to artist", Glyph.MORE) {
                    ui.menu = null
                    ui.openCrate(CrateTab.ARTISTS, CrateDest.ArtistAt(artistName))
                }
            }
            val folder = t?.folder ?: a?.tracks?.firstOrNull()?.folder
            if (!folder.isNullOrEmpty()) {
                MenuItem("Go to folder", Glyph.FOLDER) {
                    ui.menu = null
                    ui.openCrate(CrateTab.FOLDERS, CrateDest.FolderAt(folder))
                }
            }
            if (t != null) {
                MenuItem("Track info", Glyph.MORE) {
                    ui.menu = null
                    ui.trackInfo = t
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Quick "Add to playlist" with "New playlist…". */
@Composable
fun AddToPlaylistSheet(state: AppState) {
    val ui = state.ui
    val ids = ui.addToPlaylist
    // Keep the song count through the sheet's slide-out; taps then do nothing (ids is null).
    val held = remember { arrayOfNulls<List<Long>>(1) }
    if (ids != null) held[0] = ids
    val shown = held[0]
    val skin = LocalSkin.current
    GlassSheet(visible = ids != null, onDismiss = { ui.addToPlaylist = null }, maxWidth = 560.dp, heightFraction = 0.75f) {
        val storeVersion by Store.version.collectAsState()
        val playlists = remember(storeVersion) { Store.playlists().sortedByDescending { it.createdAt } }
        var name by remember { mutableStateOf("") }
        SheetTitle("Add to playlist", if ((shown?.size ?: 0) == 1) "One song" else "${shown?.size ?: 0} songs")
        Row(verticalAlignment = Alignment.CenterVertically) {
            FieldText(name, { name = it }, "New playlist…", Modifier.weight(1f), fontSize = 18.sp)
            GoldButton("Create", filled = true, enabled = name.isNotBlank()) {
                if (ids == null) return@GoldButton
                val p = Store.createPlaylist(name.trim(), ids)
                state.toast("Added to “${p.name}”")
                ui.addToPlaylist = null
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
            items(playlists, key = { it.id }) { p ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .tap {
                            if (ids == null) return@tap
                            Store.addToPlaylist(p.id, ids)
                            state.toast("Added to “${p.name}”")
                            ui.addToPlaylist = null
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val lib = state.library
                    if (lib != null) PlaylistCover(p, lib, Modifier.size(44.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = skin.text, fontFamily = skin.display, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${p.trackIds.size} song${if (p.trackIds.size == 1) "" else "s"}", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body) // v2.2.0 final2: "1 songs"
                    }
                }
            }
        }
    }
}

/** Track info: format, path and listening statistics. */
@Composable
fun TrackInfoSheet(state: AppState) {
    val ui = state.ui
    val t = ui.trackInfo
    val skin = LocalSkin.current
    GlassSheet(visible = t != null, onDismiss = { ui.trackInfo = null }, maxWidth = 600.dp) {
        if (t != null) {
            val stats = remember(t.id) { Store.stats(t.id) }
            val mood = remember(t.id) { Store.mood(t.id) }
            SheetTitle(t.title, "${t.artist} · ${t.album}")
            Column(Modifier.verticalScroll(rememberScrollState())) {
                InfoLine("Format", t.formatTag() + if (t.isLossless) " · lossless" else " · lossy")
                InfoLine("Duration", formatTime(t.durationMs))
                if (t.year > 0) InfoLine("Year", t.year.toString())
                t.genre?.let { InfoLine("Genre", it) }
                t.composer?.let { InfoLine("Composer", it) }
                InfoLine("File", t.fileName)
                InfoLine("Folder", t.folder.ifEmpty { "—" })
                t.path?.let { InfoLine("Path", it) }
                if (t.sizeBytes > 0) InfoLine("Size", "%.1f MB".format(t.sizeBytes / 1_048_576.0))
                InfoLine("Plays", stats.playCount.toString())
                InfoLine("Completed", stats.completed.toString())
                InfoLine("Skipped", stats.skipCount.toString())
                InfoLine("Replays", stats.replays.toString())
                InfoLine("Last played", if (stats.lastPlayed > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(stats.lastPlayed)) else "Not yet")
                if (mood != null && !mood.failed) {
                    InfoLine("Loudness", "%.1f dBFS".format(mood.rmsDb))
                    InfoLine("Brightness", "%.0f Hz".format(mood.centroidHz))
                    if (mood.tempo > 0) InfoLine("Tempo", "%.0f BPM (confidence %.0f%%)".format(mood.tempo, mood.tempoConfidence * 100))
                } else {
                    InfoLine("Mood engine", "Not listened to yet")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
fun InfoLine(label: String, value: String) {
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, color = skin.textDim, fontSize = 13.sp, fontFamily = skin.body, modifier = Modifier.width(112.dp))
        Text(value, color = skin.text, fontSize = 14.sp, fontFamily = skin.body, modifier = Modifier.weight(1f))
    }
}

/** A short choice, used for confirmations and pickers. */
@Composable
fun ChoiceSheet(state: AppState) {
    val ui = state.ui
    val req = ui.choice
    val skin = LocalSkin.current
    GlassSheet(visible = req != null, onDismiss = { ui.choice = null }, maxWidth = 520.dp, heightFraction = 0.7f) {
        if (req != null) {
            SheetTitle(req.title)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                req.options.forEachIndexed { i, o ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .tap {
                                ui.choice = null
                                req.onPick(i)
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(o, color = if (i == req.selected) skin.accentBright else skin.text, fontFamily = skin.display, fontSize = 18.sp, modifier = Modifier.weight(1f))
                        if (i == req.selected) GlyphIcon(Glyph.CHECK, skin.accentBright, 16.dp)
                    }
                }
            }
        }
    }
}

/** The sleep-timer dial that pops up near the lamp. */
@Composable
fun SleepDial(state: AppState, anchor: Offset?) {
    val ui = state.ui
    val skin = LocalSkin.current
    val view = LocalView.current
    val sleep by AudioBus.sleep.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // v2.2.0 final2: the dial (260 dp wide, ~430 dp tall) is kept on screen; under a low or right-hand lamp it ran off the edge.
        val boxW = constraints.maxWidth
        val boxH = constraints.maxHeight
        val dialH = remember { mutableIntStateOf(0) }
        AnimatedVisibility(ui.sleepDial, enter = fadeIn(tween(200)), exit = fadeOut(tween(300))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) { detectTapGestures { ui.sleepDial = false } })
        }
        AnimatedVisibility(
            ui.sleepDial,
            enter = scaleIn(tween(260), initialScale = 0.6f) + fadeIn(tween(200)),
            exit = scaleOut(tween(220), targetScale = 0.7f) + fadeOut(tween(200)),
            modifier = if (anchor != null) {
                Modifier.offset {
                    val x = (anchor.x - 40.dp.toPx()).toInt().coerceAtMost(boxW - 260.dp.roundToPx() - 8).coerceAtLeast(8)
                    val y = (anchor.y + 30.dp.toPx()).toInt().coerceAtMost(boxH - dialH.intValue - 8).coerceAtLeast(8)
                    androidx.compose.ui.unit.IntOffset(x, y)
                }
            } else {
                Modifier.align(Alignment.Center)
            },
        ) {
            Column(
                Modifier
                    .width(260.dp)
                    .onSizeChanged { dialH.intValue = it.height }
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xF0161A26), Color(0xF8090B12))))
                    .border(1.dp, skin.accent.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Sleep", color = skin.text, fontFamily = skin.display, fontSize = 24.sp)
                val s = sleep
                var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(s) {
                    while (true) {
                        nowMs = SystemClock.elapsedRealtime()
                        delay(1000)
                    }
                }
                Text(
                    when {
                        s == null -> "The lamp dims as the music fades"
                        s.endOfAlbum -> "Until the end of this album"
                        else -> "${formatTime((s.endElapsed - nowMs).coerceAtLeast(0L))} left"
                    },
                    color = skin.accent, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                val options = listOf(15, 30, 45, 60)
                Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(200.dp)) {
                        drawCircle(skin.accent.copy(alpha = 0.25f), size.minDimension * 0.4f, style = Stroke(1f))
                        for (k in 0 until 60) {
                            val a = Math.toRadians(k * 6.0 - 90.0)
                            val r0 = size.minDimension * (if (k % 15 == 0) 0.36f else 0.38f)
                            val r1 = size.minDimension * 0.4f
                            val c = Offset(size.width / 2, size.height / 2)
                            drawLine(skin.accent.copy(alpha = if (k % 15 == 0) 0.8f else 0.25f), c + Offset((cos(a) * r0).toFloat(), (sin(a) * r0).toFloat()), c + Offset((cos(a) * r1).toFloat(), (sin(a) * r1).toFloat()), 1f)
                        }
                    }
                    options.forEachIndexed { i, m ->
                        val a = Math.toRadians(i * 90.0 - 90.0 + 45.0)
                        Box(
                            Modifier
                                .offset(x = (cos(a) * 62).dp, y = (sin(a) * 62).dp)
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(skin.accent.copy(alpha = 0.12f))
                                .border(1.dp, skin.accent.copy(alpha = 0.6f), CircleShape)
                                .tap {
                                    view.haptic(HapticFeedbackConstants.CONFIRM)
                                    AudioBus.sleep.value = SleepTimer(SystemClock.elapsedRealtime() + m * 60_000L, m * 60_000L, false)
                                    state.toast("Sleep in $m minutes")
                                    ui.sleepDial = false
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("$m", color = skin.accentBright, fontFamily = skin.display, fontSize = 20.sp)
                        }
                    }
                    GlyphIcon(Glyph.MOON, skin.accentBright, 26.dp)
                }
                Spacer(Modifier.height(10.dp))
                GoldButton("End of album") {
                    AudioBus.sleep.value = SleepTimer(0L, 0L, true)
                    state.toast("Sleep at the end of this album")
                    ui.sleepDial = false
                }
                if (s != null) {
                    Spacer(Modifier.height(8.dp))
                    GoldButton("Cancel timer") {
                        AudioBus.sleep.value = null
                        state.toast("Sleep timer cancelled")
                        ui.sleepDial = false
                    }
                }
            }
        }
    }
}

/**
 * The easter egg's touch layer and the quiet caption after the dead-wax etching. A tap anywhere (or play, or
 * Back) reverses it: the camera pulls back and the light returns to the lamp's previous step.
 */
@Composable
fun EggOverlay(state: AppState) {
    val ui = state.ui
    val skin = LocalSkin.current
    if (!ui.eggOpen) return
    val caption = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay((EGG_SWEEP_END * 1000).toLong() + 600)
        caption.animateTo(1f, tween(1200))
        delay(4000)
        caption.animateTo(0f, tween(1500))
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { ui.eggOpen = false } },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            "A · (N) · S · H — a signature in notes",
            color = skin.accentBright,
            fontFamily = skin.displayItalic,
            fontStyle = FontStyle.Italic,
            fontSize = 17.sp,
            letterSpacing = 1.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(bottom = 140.dp, start = 24.dp, end = 24.dp)
                .graphicsLayer { alpha = caption.value * 0.85f },
        )
    }
    LaunchedEffect(Unit) {
        // The music-box motif, as the raking light starts its sweep (silent in Direct).
        delay((EGG_SWEEP_START * 1000).toLong())
        SoundFx.playSignature()
    }
}
