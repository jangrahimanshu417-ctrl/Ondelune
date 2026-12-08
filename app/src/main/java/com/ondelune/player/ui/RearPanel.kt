package com.ondelune.player.ui

import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.SoundReport
import com.ondelune.player.library.ArtCache
import com.ondelune.player.library.LibrarySync
import com.ondelune.player.library.Saf
import com.ondelune.player.lyrics.LyricsRepo
import com.ondelune.player.mood.MoodScheduler
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val PanelText = Color(0xFFC9CDD4)
private val PanelDim = Color(0xFF8A8F98)

@Composable
private fun PanelRow(label: String, hint: String? = null, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Engraved(label, size = 11.sp)
            if (hint != null) Text(hint, color = PanelDim, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
        }
        control()
    }
}

@Composable
private fun PanelDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Color.Black.copy(alpha = 0.45f)))
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.05f)))
}

/** The back of the turntable: brushed metal, engraved labels, RCA sockets, toggles and dials. */
@Composable
fun RearPanel(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val skin = LocalSkin.current
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF2E3137), Color(0xFF1A1C20), Color(0xFF24262B)))),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            var y = 0f
            var i = 0
            while (y < size.height) {
                drawLine(if (i % 3 == 0) Color.White.copy(alpha = 0.03f) else Color.Black.copy(alpha = 0.04f), Offset(0f, y), Offset(size.width, y), 1f)
                y += 2.5f
                i++
            }
            // RCA sockets and a ground post along the top edge.
            val top = 70.dp.toPx() + 30f
            for ((k, col) in listOf(Color(0xFFD33A2C), Color(0xFFEDEDED)).withIndex()) {
                val c = Offset(size.width - (90 - k * 44).dp.toPx(), top)
                drawCircle(Color.Black.copy(alpha = 0.6f), 15.dp.toPx(), c + Offset(2f, 3f))
                drawCircle(Brush.radialGradient(listOf(Color(0xFFF2D58C), Color(0xFF8C6A2A)), c, 15.dp.toPx()), 14.dp.toPx(), c)
                drawCircle(col, 7.dp.toPx(), c, style = Stroke(3.dp.toPx()))
                drawCircle(Color(0xFF0C0C0C), 3.dp.toPx(), c)
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(start = 16.dp, end = 120.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.BACK, skin.accentBright, 18.dp) { ui.rearOpen = false }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    RearTab.entries.forEach { tab ->
                        val sel = ui.rearTab == tab
                        Column(
                            Modifier
                                .tap { ui.rearTab = tab }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Engraved(tab.label, size = 11.sp)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.size(width = 22.dp, height = 2.dp).background(if (sel) skin.accent else Color.Transparent))
                        }
                    }
                }
            }
            Column(
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
                when (ui.rearTab) {
                    RearTab.LIBRARY -> LibraryPanel(state, prefsVersion)
                    RearTab.AUDIO -> AudioPanel(state, prefsVersion)
                    RearTab.LOOK -> LookPanel(state, prefsVersion)
                    RearTab.LYRICS -> LyricsPanel(state, prefsVersion)
                    RearTab.BACKUP -> BackupPanel(state)
                }
                Spacer(Modifier.height(24.dp))
                SerialPlate()
                Spacer(Modifier.height(30.dp))
            }
        }
    }
}

@Composable
private fun SerialPlate() {
    val skin = LocalSkin.current
    Column(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Brush.linearGradient(listOf(Color(0xFFBFC3CA), Color(0xFF8D9199), Color(0xFFB4B8BF))))
            .border(1.dp, Color.Black.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("ONDELUNE  ·  MODEL OL-3", color = Color(0xFF1E2024), fontSize = 11.sp, letterSpacing = 2.sp, fontFamily = skin.body)
        Text("About Ondelune · version 0.3.0", color = Color(0xFF2A2C31), fontSize = 12.sp, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic)
        Text("SERIAL OL-0003 · MUSIC BY MOONLIGHT", color = Color(0xFF3A3D43), fontSize = 9.sp, letterSpacing = 1.6.sp, fontFamily = skin.body)
        Text("Fonts under the SIL Open Font License", color = Color(0xFF3A3D43), fontSize = 9.sp, fontFamily = skin.body)
    }
}

@Composable
private fun LibraryPanel(state: AppState, prefsVersion: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skin = LocalSkin.current
    val sync by LibrarySync.state.collectAsState()
    val mood by MoodScheduler.progress.collectAsState()
    val storeVersion by Store.version.collectAsState()
    val mode = remember(prefsVersion) { Prefs.sourceMode }
    val chosen = remember(prefsVersion) { Prefs.chosenFolders }
    val excluded = remember(prefsVersion) { Prefs.excludedFolders }
    val minSec = remember(prefsVersion) { Prefs.minTrackSec }
    val lib = state.library
    val folders = remember(lib) {
        lib?.allFolderCounts?.entries?.filter { it.key.count { c -> c == '/' } <= 1 }?.sortedBy { it.key.lowercase() } ?: emptyList()
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Prefs.treeUris = Prefs.treeUris + uri.toString()
            val rel = Saf.relativePathOf(uri)
            if (rel != null) {
                Prefs.chosenFolders = Prefs.chosenFolders + rel
                Prefs.sourceMode = "folders"
                state.libraryVersion++
                state.toast(if (rel.isEmpty()) "Whole storage added" else "Added $rel")
            }
        }
    }
    PanelRow("Music source", "Where Ondelune looks for records") {
        RotaryDial(listOf("Whole phone", "Chosen folders"), if (mode == "folders") 1 else 0) {
            Prefs.sourceMode = if (it == 1) "folders" else "all"
            state.libraryVersion++
        }
    }
    PanelRow("Add a folder", "Also lets Ondelune read cover.jpg and .lrc files there") {
        GoldButton("Choose…") { treePicker.launch(null) }
    }
    PanelDivider()
    Engraved("Folders with music", Modifier.padding(top = 8.dp, bottom = 4.dp))
    if (folders.isEmpty()) Text("No music folders found yet.", color = PanelDim, fontSize = 12.sp)
    folders.forEach { (path, count) ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(path, color = PanelText, fontSize = 14.sp, fontFamily = skin.body)
                Text("$count songs", color = PanelDim, fontSize = 11.sp)
            }
            if (mode == "folders") {
                Chip("Use", path in chosen) {
                    Prefs.chosenFolders = if (path in chosen) chosen - path else chosen + path
                    state.libraryVersion++
                }
                Spacer(Modifier.width(6.dp))
            }
            Chip("Exclude", path in excluded) {
                Prefs.excludedFolders = if (path in excluded) excluded - path else excluded + path
                state.libraryVersion++
            }
        }
    }
    val extraChosen = chosen.filter { c -> folders.none { it.key == c } }
    extraChosen.forEach { c ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(c.ifEmpty { "Whole storage" }, color = PanelText, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Chip("Remove", false) {
                Prefs.chosenFolders = Prefs.chosenFolders - c
                state.libraryVersion++
            }
        }
    }
    PanelDivider()
    val syncHint = if (sync.running) {
        sync.message + (if (sync.scanned > 0) " ${sync.scanned}/${sync.found}" else "")
    } else {
        sync.message.ifEmpty { "Index new files in your folders" }
    }
    PanelRow("Sync", syncHint) {
        GoldButton(if (sync.running) "Syncing…" else "Sync", enabled = !sync.running) {
            scope.launch {
                LibrarySync.sync(context)
                state.libraryVersion++
            }
        }
    }
    PanelRow("Minimum length", "Shorter files are left out") {
        val opts = listOf(0, 10, 30, 60)
        RotaryDial(opts.map { if (it == 0) "Any" else "$it s" }, opts.indexOf(minSec).coerceAtLeast(0)) {
            Prefs.minTrackSec = opts[it]
            state.libraryVersion++
        }
    }
    PanelRow("Rescan", "Reload the library from Android's index") {
        GoldButton("Rescan") { state.libraryVersion++ }
    }
    PanelDivider()
    val importPlaylists = rememberPlaylistImporter(state)
    val exportAll = rememberPlaylistExportAll(state)
    val findPlaylists = remember(prefsVersion) { Prefs.findPlaylists }
    PanelRow("Import playlists…", "M3U, M3U8, PLS, XSPF, and CSV from Exportify or YouTube Music") {
        GoldButton("Import") { importPlaylists() }
    }
    PanelRow("Export all playlists…", "Each playlist as an .m3u8 file in a folder you choose") {
        GoldButton("Export", enabled = lib != null) { exportAll() }
    }
    PanelRow("Find playlist files when syncing", "Playlists already in your music folders become Ondelune playlists, and stay up to date") {
        MetalToggle(findPlaylists) { Prefs.findPlaylists = it }
    }
    PanelDivider()
    val total = lib?.tracks?.size ?: 0
    val analysed = remember(storeVersion, mood) { Store.moodCount() }
    PanelRow(
        "Mood engine",
        when {
            mood.running -> "Listening to your library… ${"%,d".format(mood.done)} / ${"%,d".format(mood.total)}"
            total == 0 -> "Waiting for your library"
            analysed >= total -> "Every record has been listened to"
            else -> "Listened to ${"%,d".format(analysed)} / ${"%,d".format(total)}. It listens while the phone charges."
        },
    ) {
        GoldButton("Listen now", enabled = !mood.running) {
            MoodScheduler.runNow(context)
            state.toast("The mood engine is listening")
        }
    }
    Text(
        "Moods come from loudness, dynamics, brightness, tempo and pulse, with your tags, the hour and your habits. No musical key is detected.",
        color = PanelDim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun AudioPanel(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val context = LocalContext.current
    val path by AudioBus.path.collectAsState()
    val fade = remember(prefsVersion) { Prefs.fadeSec }
    val eq = remember(prefsVersion, Store.version.collectAsState().value) { Store.eq() }
    PanelRow("Path", if (path == OutputPath.DIRECT) "Ondelune Direct: our own USB driver, untouched to the DAC. App EQ and fades are off." else "Android: through Android's mixer, with EQ and fades") {
        RotaryDial(listOf("Direct", "Android"), if (path == OutputPath.DIRECT) 0 else 1) {
            if (it == 0) {
                SoundPath.choose(state, SoundPath.DIRECT, null)
            } else {
                SoundPath.choose(state, if (Prefs.samsungEffects) SoundPath.SAMSUNG else SoundPath.ANDROID, null)
            }
        }
    }
    PanelRow("Gapless", "Always on: albums flow without a breath between tracks") {
        Text("ON", color = LampGreen, fontSize = 12.sp, letterSpacing = 2.sp)
    }
    PanelRow("Fade between tracks", "Android path only. A gentle fade out and in, not an overlapping crossfade. Skipped within the same album.") {
        val opts = listOf(0, 2, 4, 6, 8, 10, 12)
        RotaryDial(opts.map { if (it == 0) "Off" else "$it s" }, opts.indexOf(fade).coerceAtLeast(0)) {
            Prefs.fadeSec = opts[it]
            AudioBus.fadeSec.value = opts[it]
        }
    }
    PanelDivider()
    PanelRow("Graphic EQ", if (eq.graphicOn) "On" else "Off") { GoldButton("Open") { ui.eqScreen = EqScreen.GRAPHIC } }
    PanelRow("Parametric EQ", (if (eq.paramOn) "On" else "Off") + (eq.profileName?.let { " · $it" } ?: "") + " · pre-amp %.1f dB".format(eq.preamp)) {
        GoldButton("Open") { ui.eqScreen = EqScreen.PARAMETRIC }
    }
    PanelRow("AutoEQ", "Import a ParametricEQ.txt for your earphones") { GoldButton("Import") { ui.eqScreen = EqScreen.PARAMETRIC } }
    PanelDivider()
    PanelRow("DAC", "Formats, status and the signal path") { GoldButton("Output panel") { ui.outputOpen = true } }
    PanelRow("Sound report", "Everything about the signal path, copied as text to share") {
        GoldButton("Report") {
            SoundReport.copyAndShare(context)
            state.toast("Sound report copied")
        }
    }
    PanelDivider()
    val car by AudioBus.carConnected.collectAsState()
    PanelRow(
        "Android Auto",
        "Installed outside Play? In Android Auto's settings tap the version 10 times for developer settings, " +
            "turn on Unknown sources, then add Ondelune under Customize launcher. In the car Ondelune plays through Android (never Direct).",
    ) {
        Text(if (car) "CONNECTED" else "READY", color = if (car) LampGreen else PanelDim, fontSize = 12.sp, letterSpacing = 2.sp)
    }
}

@Composable
private fun LookPanel(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val view = LocalView.current
    val p = remember(prefsVersion) {
        listOf(Prefs.tilt, Prefs.haptics, Prefs.sounds, Prefs.keepScreenOn)
    }
    PanelRow("Look", "Try skins, shelves and views on the live screen. Also: pinch the deck") {
        GoldButton("Look", filled = true) {
            ui.rearOpen = false
            ui.openLook()
        }
    }
    PanelRow("Skins", "Rooms and decks to download") { GoldButton("Gallery") { ui.galleryOpen = true } }
    PanelRow("Shelf", "The lower panel, unfolded and on phones") {
        val cur = remember(prefsVersion) { Prefs.lowerStyle }
        RotaryDial(Prefs.LOWER_LABELS, Prefs.LOWER_STYLES.indexOf(cur).coerceAtLeast(0)) {
            Prefs.lowerStyle = Prefs.LOWER_STYLES[it]
        }
    }
    PanelRow("View", "Phones, the cover screen and split screen") {
        val cur = remember(prefsVersion) { Prefs.portraitHero }
        RotaryDial(Prefs.PORTRAIT_LABELS, Prefs.PORTRAIT_VIEWS.indexOf(cur).coerceAtLeast(0)) {
            Prefs.portraitHero = Prefs.PORTRAIT_VIEWS[it]
        }
    }
    PanelRow("Lamp", "Suite: the room at night. Candlelit: deeper still. Also: tap the lamp") {
        RotaryDial(listOf("Lights on", "Suite", "Candlelit"), ui.lampStep.coerceIn(0, 2)) {
            if (it > 0 && com.ondelune.player.audio.AudioBus.carConnected.value) {
                state.toast("Lights stay up while Android Auto is connected")
            } else {
                ui.lampStep = it
                if (it > 0) ui.rearOpen = false
            }
        }
    }
    PanelRow("Lamp warmth", "Tints the night's pool and the candlelight. Also: double-tap the lamp") {
        RotaryDial(listOf("Amber", "Candle", "Moonlight"), remember(prefsVersion) { Prefs.lampWarmth } % 3) { Prefs.lampWarmth = it }
    }
    PanelRow("Tilt effects", "Light moves across the record as you tilt") { MetalToggle(p[0]) { Prefs.tilt = it } }
    PanelRow("Haptics", "Soft ticks and detents · strength follows the phone's touch vibration setting") {
        MetalToggle(p[1]) {
            Prefs.haptics = it
            if (it) view.haptic(HapticFeedbackConstants.CONFIRM)
        }
    }
    PanelRow("Mechanical sounds", "Never while Ondelune Direct is active") { MetalToggle(p[2]) { Prefs.sounds = it } }
    PanelRow("Sound level", null) {
        val opts = listOf(0.1f, 0.25f, 0.4f, 0.6f)
        val cur = remember(prefsVersion) { Prefs.soundVolume }
        RotaryDial(listOf("Hush", "Soft", "Clear", "Present"), opts.indexOfFirst { kotlin.math.abs(it - cur) < 0.02f }.let { if (it < 0) 1 else it }) {
            Prefs.soundVolume = opts[it]
            com.ondelune.player.audio.SoundFx.play(com.ondelune.player.audio.SoundFx.Kind.CLICK)
        }
    }
    PanelRow("Keep screen on", "While music is playing") { MetalToggle(p[3]) { Prefs.keepScreenOn = it } }
    PanelRow("Title size", "The minimal views") {
        val opts = listOf(0.85f, 1f, 1.2f)
        val cur = remember(prefsVersion) { Prefs.coverTitleScale }
        RotaryDial(listOf("Small", "Medium", "Large"), opts.indexOfFirst { kotlin.math.abs(it - cur) < 0.01f }.let { if (it < 0) 1 else it }) { Prefs.coverTitleScale = opts[it] }
    }
    PanelRow("Replay intro", "The dust cover and the gesture hints, once more") {
        GoldButton("Replay") {
            Store.resetCoach()
            Prefs.introSeen = false
            ui.rearOpen = false
        }
    }
}

@Composable
private fun LyricsPanel(state: AppState, prefsVersion: Int) {
    val context = LocalContext.current
    val online = remember(prefsVersion) { Prefs.lyricsOnline }
    val lrc = remember(prefsVersion) { Prefs.preferLrc }
    PanelRow("Online lyrics", "From LRCLIB on Wi-Fi, after lyrics in the file and beside it") { MetalToggle(online) { Prefs.lyricsOnline = it } }
    PanelRow("Prefer .lrc files", "Synced files beside the song come first") { MetalToggle(lrc) { Prefs.preferLrc = it } }
    PanelRow("Lyrics cache", "Search covers saved lyrics only") {
        GoldButton("Clear") {
            LyricsRepo.clearCache(context)
            state.toast("Lyrics cache cleared")
        }
    }
    PanelRow("Artwork cache", null) {
        GoldButton("Clear") {
            ArtCache.clear()
            state.toast("Artwork will be fetched again")
        }
    }
}

@Composable
private fun BackupPanel(state: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        Store.flush()
                        val text = Store.exportAll().toString(2)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                        true
                    }.getOrDefault(false)
                }
                state.toast(if (ok) "Backup saved" else "The backup could not be written")
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                        Store.importAll(JSONObject(text))
                    }.getOrDefault(false)
                }
                if (ok) {
                    AudioBus.fadeSec.value = Prefs.fadeSec
                    AudioBus.engine.value = if (Prefs.androidEngine == "classic") AndroidEngine.CLASSIC else AndroidEngine.STUDIO
                    state.libraryVersion++
                }
                state.toast(if (ok) "Everything is restored" else "That file is not an Ondelune backup")
            }
        }
    }
    PanelRow("Export", "Playlists, smart lists, plays, favourites, moods, EQ and settings in one .ondelune.json file") {
        GoldButton("Export") { exporter.launch("backup.ondelune.json") }
    }
    PanelRow("Import", "Replaces what is here with the backup") {
        GoldButton("Import") { importer.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }
    }
}
