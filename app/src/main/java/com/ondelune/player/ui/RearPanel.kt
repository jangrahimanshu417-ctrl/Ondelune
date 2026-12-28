package com.ondelune.player.ui

import android.content.Intent
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AnalysisService
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.audio.DirectEngine
import com.ondelune.player.audio.OutputPath
import com.ondelune.player.audio.SoundFx
import com.ondelune.player.audio.SoundReport
import com.ondelune.player.library.ArtCache
import com.ondelune.player.library.LibrarySync
import com.ondelune.player.library.Saf
import com.ondelune.player.lyrics.LyricsRepo
import com.ondelune.player.mood.MoodScheduler
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/*
 * v0.7: the settings sections' rows. Everything the rear panel (Library, Audio, Look, Lyrics & art,
 * Backup) and the output panel offered lives here, re-housed in Sound, Room, Library, Lyrics and Care.
 * Each row: an engraved icon, the label in the serif, a helper line and the control (right = on).
 */

@Composable
fun SettingsSectionContent(section: SettingsSection, state: AppState, prefsVersion: Int) {
    when (section) {
        SettingsSection.SOUND -> SoundSection(state, prefsVersion)
        SettingsSection.ROOM -> RoomSection(state, prefsVersion)
        SettingsSection.TOUCH -> TouchSection(prefsVersion) // v2.8.0 C2
        SettingsSection.LIBRARY -> LibrarySection(state, prefsVersion)
        SettingsSection.LISTENING -> ListeningSection(state) // v2.8.0 C2
        SettingsSection.LYRICS -> LyricsSection(state, prefsVersion)
        SettingsSection.CARE -> CareSection(state)
    }
}

/** A quiet engraved status word in place of a control (ALWAYS, ON, CONNECTED…). */
@Composable
private fun StatusWord(text: String, lit: Boolean = false) {
    val skin = LocalSkin.current
    Text(text, color = if (lit) LampGreen else skin.accent, fontSize = 11.sp, letterSpacing = 2.sp, fontFamily = skin.body)
}

@Composable
private fun Pills(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    RegisterChoice(options, selected, onSelect) // v2.9.0 C12: the console's dial can turn through them
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, o -> Chip(o, i == selected) { onSelect(i) } }
    }
}

// ---------------------------------------------------------------- Sound

@Composable
private fun SoundSection(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val context = LocalContext.current
    val status by AudioBus.status.collectAsState()
    val car by AudioBus.carConnected.collectAsState()
    val sleep by AudioBus.sleep.collectAsState()
    val storeVersion by Store.version.collectAsState()
    val fade = remember(prefsVersion) { Prefs.fadeSec }
    val levelling = remember(prefsVersion) { Prefs.levelling } // 2.15.0 RG
    val levelDb by AudioBus.levelDb.collectAsState() // 2.15.0 RG
    val eq = remember(prefsVersion, storeVersion) { Store.eq() }
    var details by remember { mutableStateOf(false) }
    val directUi by DirectEngine.ui.collectAsState()

    SettingGroup("The path", first = true) {
        SettingStack(
            RowIcon.PATH,
            "Path",
            if (status.path == OutputPath.DIRECT) "Ondelune Direct: our own USB driver, untouched to the DAC. App EQ and fades are off." else "Android: through Android's mixer, with EQ and fades",
        ) {
            Column {
                PathChoice(state)
                Spacer(Modifier.height(8.dp))
                PathNote(state)
            }
        }
        SettingStack(RowIcon.ENGINE, "Android engine", "Used whenever the sound goes through Android") {
            Column {
                EngineChoice()
                Spacer(Modifier.height(8.dp))
                EngineNote()
            }
        }
        SettingStack(
            RowIcon.CEILING,
            "DAC volume ceiling",
            "Hearing safety in Pure Direct: Ondelune never sets the DAC louder than this, and the volume keys move one small step at a time" +
                when {
                    directUi.open && directUi.hasVolume -> ""
                    directUi.open -> ". Only for DACs with their own volume control; this DAC uses its own buttons"
                    else -> ". Only for DACs with their own volume control"
                },
        ) { CeilingChoice() }
    }
    SettingGroup("Tone") {
        SettingRow(RowIcon.EQ, "Graphic EQ", if (eq.graphicOn) "On · Android path only" else "Off") { GoldButton("Open") { ui.eqScreen = EqScreen.GRAPHIC } }
        SettingRow(RowIcon.EQ, "Parametric EQ", (if (eq.paramOn) "On" else "Off") + (eq.profileName?.let { " · $it" } ?: "") + (if (eq.paramOn) " · pre-amp %.1f dB".format(eq.preamp) else "")) { // 2.15.0: the pre-amp only applies while on
            GoldButton("Open") { ui.eqScreen = EqScreen.PARAMETRIC }
        }
        SettingRow(RowIcon.IMPORT, "AutoEQ", "Import a ParametricEQ.txt for your earphones") { GoldButton("Import") {
                ui.eqScreen = EqScreen.PARAMETRIC
                ui.eqImportRequest++
            }
        }
        SettingRow(RowIcon.FADE, "Fade between tracks", "Android path only. A gentle fade out and in, not an overlapping crossfade. Skipped within the same album.") {
            val opts = listOf(0, 2, 4, 6, 8, 10, 12)
            RotaryDial(opts.map { if (it == 0) "Off" else "$it s" }, opts.indexOf(fade).coerceAtLeast(0)) {
                Prefs.fadeSec = opts[it]
                AudioBus.fadeSec.value = opts[it]
            }
        }
        // 2.15.0 RG: volume levelling from ReplayGain tags (Android path only; Off keeps the sound exactly as before).
        SettingRow(
            RowIcon.LEVEL,
            "Volume levelling",
            "Evens out loud and quiet records using their ReplayGain tags" + when {
                status.path == OutputPath.DIRECT -> ". Not used in Direct"
                levelling != "off" && levelDb != null -> " · this record %+.1f dB".format(levelDb)
                else -> ""
            },
        ) {
            val levelOpts = listOf("off", "track", "album")
            RotaryDial(listOf("Off", "Track", "Album"), levelOpts.indexOf(levelling).coerceAtLeast(0)) {
                Prefs.levelling = levelOpts[it]
            }
        }
        SettingRow(RowIcon.GAPLESS, "Gapless", "Always on: albums flow without a breath between tracks") { StatusWord("ALWAYS", lit = true) }
    }
    SettingGroup("Night") {
        val s = sleep
        SettingRow(
            RowIcon.SLEEP,
            "Sleep",
            when {
                s == null -> "The music fades and the lamp clicks off. Also: hold the lamp"
                s.endOfAlbum -> "At the end of this album"
                else -> "${formatTime((s.endElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L))} left when this page opened"
            },
        ) { GoldButton(if (s == null) "Set" else "Change") { ui.sleepDial = true } }
    }
    SettingGroup("Proof and details") {
        SettingStack(RowIcon.SEAL, "Signal certificate", "In Pure Direct, proves that the DAC receives exactly the file's own samples") {
            SignalCertificateButton(state)
        }
        SettingRow(RowIcon.PATH, "Signal path", "Every station from the file to your ears, and where the sound is shaped") { // v0.9.5 T10
            GoldButton("Show") { SignalPathUi.open = true }
        }
        SettingRow(RowIcon.REPORT, "Sound report", "Everything about the signal path, copied as text to share") {
            GoldButton("Report") {
                SoundReport.copyAndShare(context)
                state.toast("Sound report copied")
            }
        }
        SettingRow(RowIcon.DETAILS, "Output details", "The signal line, the device, the DAC's formats and live counters") {
            GoldButton(if (details) "Hide" else "Show") { details = !details }
        }
        AnimatedVisibility(details) {
            Column(Modifier.fillMaxWidth().padding(start = 38.dp, top = 4.dp, bottom = 8.dp)) {
                OutputHeadline()
                Spacer(Modifier.height(12.dp))
                OutputFacts(showCeiling = false)
            }
        }
    }
    SettingGroup("In the car") {
        SettingRow(
            RowIcon.CAR,
            "Android Auto",
            "Installed outside Play? In Android Auto's settings tap the version 10 times for developer settings, " +
                "turn on Unknown sources, then add Ondelune under Customize launcher. In the car Ondelune plays through Android (never Direct).",
        ) { StatusWord(if (car) "CONNECTED" else "READY", lit = car) }
    }
}

// ---------------------------------------------------------------- Room

@Composable
private fun RoomSection(state: AppState, prefsVersion: Int) {
    val ui = state.ui
    val skin = LocalSkin.current
    val tilt = remember(prefsVersion) { Prefs.tilt }
    val dayLight = remember(prefsVersion) { Prefs.dayLight }
    val keepOn = remember(prefsVersion) { Prefs.keepScreenOn }

    SettingGroup("The room", first = true) {
        SettingStack(RowIcon.THEME, "Theme", "${skin.spec.name}. Rooms and decks to download, or try them live in Look, with the view and the browse style (also: pinch the deck)" /* v0.9 A */) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // v0.8: the rooms (skins) gallery; it is a setting, not a way into the music, so it stays here.
                GoldButton("Skins") { ui.galleryOpen = true }
                GoldButton("Look", filled = true) {
                    ui.rearOpen = false
                    ui.openLook()
                }
            }
        }
        RoomUpdatesRow(state) // 2.6.0 U1
        SettingRow(RowIcon.VIEW, "View", "Phones, the cover screen and split screen") {
            // v2.2.0: only the views this room offers (a room may hide Close-up).
            val viewChoices = remember(skin.spec) { portraitViewChoices(skin.spec) }
            val cur = remember(prefsVersion, skin.spec) { effectivePortraitView(skin.spec, Prefs.portraitHero) }
            RotaryDial(viewChoices.map { Prefs.PORTRAIT_LABELS[it] }, viewChoices.indexOfFirst { Prefs.PORTRAIT_VIEWS[it] == cur }.coerceAtLeast(0)) {
                viewChoices.getOrNull(it)?.let { i -> Prefs.portraitHero = Prefs.PORTRAIT_VIEWS[i] }
            }
        }
        // v2.9.0 C7: how Settings itself is laid out.
        // v2.9.0 C8: a Signature room with a console block also offers the Console.
        val hasConsole = skin.spec.console != null
        SettingStack(RowIcon.VIEW, "Settings style", if (hasConsole) "Cards to turn through, one list to scroll, or this room's console with its dial" else "Cards to turn through, or one list to scroll") {
            val st = remember(prefsVersion) { effectiveSettingsStyle(skin.spec) }
            val opts = if (hasConsole) listOf("cards", "list", "console") else listOf("cards", "list")
            val labels = if (hasConsole) listOf("Cards", "List", "Console") else listOf("Cards", "List")
            Pills(labels, opts.indexOf(st).coerceAtLeast(0)) {
                if (opts[it] == "list") ui.settingsPage = null // the list has no open card page to go back to
                Prefs.settingsStyle = opts[it]
            }
        }
        SettingRow(RowIcon.SHELF, "Shelf", "The lower panel, unfolded and on phones") {
            // v1.0.9: a Signature room offers only its own styles, under its own names.
            val choices = remember(skin.spec.evening) { lowerChoices(skin.spec) }
            val cur = remember(prefsVersion, skin.spec.evening) { skin.spec.lowerStyleFor(Prefs.lowerStyle) }
            RotaryDial(choices.map { it.second }, choices.indexOfFirst { it.first == cur }.coerceAtLeast(0)) {
                Prefs.lowerStyle = choices[it].first
            }
        }
        // v0.9 A: "Browse style" moved to Look (pinch the deck, or the Look button above).
        NowSlipRow(prefsVersion) // v0.9 B: the next-track slip (also a chip in Look)
    }
    SettingGroup("The lamp") {
        SettingStack(RowIcon.LAMP, "Lamp", "Suite: the room at night, lamplit, the controls resting") { // v1.0.7: two lightings only
            Pills(listOf("Lights on", "Suite"), ui.lampStep.coerceIn(0, 1)) {
                if (it > 0 && AudioBus.carConnected.value) {
                    state.toast("Lights stay up while Android Auto is connected")
                } else {
                    ui.lampStep = it
                    if (it > 0) ui.rearOpen = false
                }
            }
        }
        SettingStack(RowIcon.WARMTH, "Lamp warmth", "Tints the night's pool and the candlelight. Also: double-tap the lamp") {
            Pills(listOf("Amber", "Candle", "Moonlight"), remember(prefsVersion) { Prefs.lampWarmth } % 3) { Prefs.lampWarmth = it }
        }
        // v2.0: follow the clock, or hold a time of day (night by day, if you like); replaces the on/off switch.
        SettingStack(RowIcon.CLOCK, "Time of day", "Clock: day 05:30, dusk 16:30, night 19:30. Or hold one. Also: tap the lamp") {
            val lock = remember(prefsVersion) { Prefs.dayLightLock }
            val idx = when {
                lock == 1 || (lock < 0 && !dayLight) -> 1
                lock == 2 -> 2
                lock == 4 -> 3
                else -> 0
            }
            Pills(listOf("Clock", "Day", "Dusk", "Night"), idx) {
                when (it) {
                    0 -> { Prefs.dayLightLock = -1; Prefs.dayLight = true }
                    1 -> Prefs.dayLightLock = 1
                    2 -> Prefs.dayLightLock = 2
                    else -> Prefs.dayLightLock = 4
                }
            }
        }
    }
    // v2.8.0 C2: Haptics and the mechanical sounds moved to Touch & Feel, the Nightstand to Listening.
    SettingGroup("Motion and screen") {
        SettingRow(RowIcon.TILT, "Tilt effects", "Light moves across the record and the metal as you tilt") { MetalToggle(tilt) { Prefs.tilt = it } }
        // v2.0: the rooms' gentle movements; drawing only, the sound is never touched.
        SettingRow(RowIcon.TILT, "Room movement", "City lights, water, fog and flames move gently. Never affects the sound") {
            val amb = remember(prefsVersion) { Prefs.ambientMotion }
            MetalToggle(amb) { Prefs.ambientMotion = it }
        }
        // v2.2.0: the album as a record on the lock screen (from the next song or queue).
        SettingRow(RowIcon.VIEW, "Lock-screen record", "The lock screen, Now Bar and notification show the album as a record, its cover the label (Android Auto keeps the cover). From the next song") {
            val lr = remember(prefsVersion) { Prefs.lockRecord }
            MetalToggle(lr) { Prefs.lockRecord = it }
        }
        SettingStack(RowIcon.TITLE, "Title size", "The minimal views") {
            val opts = listOf(0.85f, 1f, 1.2f)
            val cur = remember(prefsVersion) { Prefs.coverTitleScale }
            Pills(listOf("Small", "Medium", "Large"), opts.indexOfFirst { kotlin.math.abs(it - cur) < 0.01f }.let { if (it < 0) 1 else it }) {
                Prefs.coverTitleScale = opts[it]
            }
        }
        SettingRow(RowIcon.SCREEN, "Keep screen on", "While music is playing") { MetalToggle(keepOn) { Prefs.keepScreenOn = it } }
    }
}

// ---------------------------------------------------------------- Touch & Feel (v2.8.0 C2)

@Composable
private fun TouchSection(prefsVersion: Int) {
    val view = LocalView.current
    val haptics = remember(prefsVersion) { Prefs.haptics }
    val sounds = remember(prefsVersion) { Prefs.sounds }
    SettingGroup("In your hand", first = true) {
        SettingRow(RowIcon.HAPTIC, "Haptics", "Soft ticks and detents · strength follows the phone's touch vibration setting") {
            MetalToggle(haptics) {
                Prefs.haptics = it
                if (it) view.haptic(HapticFeedbackConstants.CONFIRM)
            }
        }
    }
    SettingGroup("Mechanical sounds") {
        SettingRow(RowIcon.SPEAKER, "Mechanical sounds", "The clicks of the arm, the lamp and the dials. Never while Ondelune Direct is active") { MetalToggle(sounds) { Prefs.sounds = it } }
        SettingRow(RowIcon.LEVEL, "Sound level", "How loud the mechanical sounds are") {
            val opts = listOf(0.1f, 0.25f, 0.4f, 0.6f)
            val cur = remember(prefsVersion) { Prefs.soundVolume }
            RotaryDial(listOf("Hush", "Soft", "Clear", "Present"), opts.indexOfFirst { kotlin.math.abs(it - cur) < 0.02f }.let { if (it < 0) 1 else it }) {
                Prefs.soundVolume = opts[it]
                SoundFx.play(SoundFx.Kind.CLICK)
            }
        }
    }
}

// ---------------------------------------------------------------- Listening (v2.8.0 C2)

@Composable
private fun ListeningSection(state: AppState) {
    val ui = state.ui
    SettingGroup("Your listening", first = true) { OndeluneYearRow(state) } // the Year, the Hall of Records, the Rediscovery Case
    SettingGroup("By the bed") {
        // v2.2.0: the Nightstand, a full-screen turning record that stays over the lock screen.
        SettingRow(RowIcon.VIEW, "Nightstand", "A turning record and a quiet clock. Lock the phone from it and it stays on the lock screen") {
            GoldButton("Open") {
                ui.nightstandOpen = true // v2.8.0 C1: Settings stays open underneath, so Back returns here
            }
        }
    }
    ListeningHistoryCare(state) // your name on the Year's label and clearing the history (moved from Care)
}

// ---------------------------------------------------------------- Library

@Composable
private fun LibrarySection(state: AppState, prefsVersion: Int) {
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
    val findPlaylists = remember(prefsVersion) { Prefs.findPlaylists }
    val lib = state.library
    val folders = remember(lib) {
        lib?.allFolderCounts?.entries?.filter { it.key.count { c -> c == '/' } <= 1 }?.sortedBy { it.key.lowercase() } ?: emptyList()
    }
    val counts = remember(storeVersion) { Store.playlists().size to Store.smartLists().size }
    // 2.6.0 F1: re-read whenever Ondelune comes back (the listener may have just allowed All files access).
    var direct by remember { mutableStateOf(BackupFiles.hasDirect()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        direct = BackupFiles.hasDirect()
        onPauseOrDispose { }
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val rel = Saf.relativePathOf(uri)
            if (rel != null) {
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                if (uri.toString() !in Prefs.treeUris) Prefs.treeUris = Prefs.treeUris + uri.toString() // 2.16.0: no duplicate grants
                val already = Prefs.sourceMode == "folders" && rel in Prefs.chosenFolders
                Prefs.chosenFolders = Prefs.chosenFolders + rel
                Prefs.excludedFolders = Prefs.excludedFolders - rel // 2.16.0: a folder picked on purpose is not left excluded
                Prefs.sourceMode = "folders"
                state.libraryVersion++
                state.toast(if (already) "${rel.ifEmpty { "Whole storage" }} is already in your library" else if (rel.isEmpty()) "Whole storage added" else "Added $rel")
            } else {
                // 2.16.0 (pass3-settings #3): a folder Ondelune cannot map used to do nothing at all, silently; nothing is kept for it.
                state.toast("This folder can't be added: Ondelune can only use folders on the phone's storage or a memory card")
            }
        }
    }
    val importPlaylists = rememberPlaylistImporter(state)
    val exportAll = rememberPlaylistExportAll(state)

    SettingGroup("Where the music lives", first = true) {
        SettingStack(RowIcon.FOLDER, "Music source", "Where Ondelune looks for records") {
            Pills(listOf("Whole phone", "Chosen folders"), if (mode == "folders") 1 else 0) {
                Prefs.sourceMode = if (it == 1) "folders" else "all"
                state.libraryVersion++
            }
        }
        SettingRow(RowIcon.ADD, "Add a folder", "With the system picker, for a folder not listed below. Also lets Ondelune read cover.jpg and .lrc files there") {
            GoldButton("Choose…") { treePicker.launch(null) }
        }
        // 2.6.0 F1: with All files access, covers and lyrics beside the songs are read straight from their folders.
        SettingRow(
            RowIcon.FILE,
            "Covers and lyrics beside your songs",
            if (direct) "Read straight from your music folders" else "Allow \"All files access\" and Ondelune reads cover.jpg and .lrc files in every music folder, no folder picking needed",
        ) {
            if (!direct) GoldButton("Allow") { BackupFiles.askDirect(context) }
        }
        Column(Modifier.padding(start = 38.dp, top = 4.dp, bottom = 6.dp)) {
            SmallCaps("Folders with music", skin.textDim, size = 9.sp)
            Spacer(Modifier.height(4.dp))
            if (folders.isEmpty()) Text("No music folders found yet.", color = skin.textDim, fontSize = 12.sp, fontFamily = skin.body)
            // 2.16.0 (pass3-settings SMOOTH, card SETTINGS #4): the cover-screen preview shows only the first rows; keyed rows.
            val shownFolders = if (LocalSettingsPreview.current) folders.take(4) else folders
            shownFolders.forEach { (path, count) ->
                key(path) {
                ConsoleRowScope(path) { m ->
                // The dial turns through the folder's states: Use / Not used / Excluded, or Included / Excluded.
                if (mode == "folders") {
                    RegisterChoice(listOf("Use", "Not used", "Excluded"), if (path in excluded) 2 else if (path in chosen) 0 else 1) { i ->
                        Prefs.chosenFolders = if (i == 0) chosen + path else chosen - path
                        Prefs.excludedFolders = if (i == 2) excluded + path else excluded - path
                        state.libraryVersion++
                    }
                } else {
                    RegisterChoice(listOf("Included", "Excluded"), if (path in excluded) 1 else 0) { i ->
                        if ((i == 1) != (path in excluded)) {
                            Prefs.excludedFolders = if (path in excluded) excluded - path else excluded + path
                            state.libraryVersion++
                        }
                    }
                }
                Row(m.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(path, color = skin.text, fontSize = 15.sp, fontFamily = skin.display)
                        Text("$count songs", color = skin.textDim, fontSize = 11.sp, fontFamily = skin.body)
                    }
                    // 2.16.0 (pass3-settings #2): touch does what the dial does; Use and Exclude are never both lit.
                    if (mode == "folders") {
                        Chip("Use", path in chosen && path !in excluded) {
                            val use = path !in chosen || path in excluded
                            Prefs.chosenFolders = if (use) chosen + path else chosen - path
                            if (use) Prefs.excludedFolders = excluded - path
                            state.libraryVersion++
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Chip("Exclude", path in excluded) {
                        val exclude = path !in excluded
                        Prefs.excludedFolders = if (exclude) excluded + path else excluded - path
                        if (exclude && mode == "folders") Prefs.chosenFolders = chosen - path
                        state.libraryVersion++
                    }
                }
                }
                }
            }
            val extraChosen = chosen.filter { c -> folders.none { it.key == c } }
            extraChosen.forEach { c ->
                key(c) {
                ConsoleRowScope(c.ifEmpty { "Whole storage" }) { m ->
                RegisterPress(true) {
                    Prefs.chosenFolders = Prefs.chosenFolders - c
                    state.libraryVersion++
                }
                Row(m.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.ifEmpty { "Whole storage" }, color = skin.text, fontSize = 15.sp, fontFamily = skin.display, modifier = Modifier.weight(1f))
                    Chip("Remove", false) {
                        Prefs.chosenFolders = Prefs.chosenFolders - c
                        state.libraryVersion++
                    }
                }
                }
                }
            }
        }
        val syncHint = if (sync.running) {
            sync.message + (if (sync.scanned > 0) " ${sync.scanned}/${sync.found}" else "")
        } else {
            sync.message.ifEmpty { "Index new files in your folders" }
        }
        SettingRow(RowIcon.SYNC, "Sync", syncHint) {
            GoldButton(if (sync.running) "Syncing…" else "Sync", enabled = !sync.running) {
                // v2.2.0 final2: leaving the page mid-sync cancelled it and left "Syncing…" stuck (running never cleared); it now finishes on its own.
                scope.launch(NonCancellable) {
                    LibrarySync.sync(context)
                    state.libraryVersion++
                }
            }
        }
        SettingRow(RowIcon.LENGTH, "Minimum length", "Shorter files are left out") {
            val opts = listOf(0, 10, 30, 60)
            RotaryDial(opts.map { if (it == 0) "Any" else "$it s" }, opts.indexOf(minSec).coerceAtLeast(0)) {
                Prefs.minTrackSec = opts[it]
                state.libraryVersion++
            }
        }
        SettingRow(RowIcon.RESCAN, "Rescan", "Reload the library from Android's index") {
            GoldButton("Rescan") { state.libraryVersion++ }
        }
    }
    // 2.16.0: the page the record box opens on (Prefs.crateDefault; Back from it closes the crate).
    SettingGroup("The record box") {
        SettingStack(RowIcon.VIEW, "Crate opens on", "The page the record box opens on. Back from it closes the box") {
            val keys = listOf("ALBUMS", "PLAYLISTS", "ARTISTS", "SONGS", "RECENT", "GENRES", "FOLDERS", "SMART")
            val cur = remember(prefsVersion) { Prefs.crateDefault }
            Pills(
                listOf("Albums", "Playlists", "Artists", "Songs", "Recent", "Genres", "Folders", "Smart lists"),
                keys.indexOf(cur).coerceAtLeast(0),
            ) { Prefs.crateDefault = keys[it] }
        }
    }
    // v0.8: setup only. Your playlists and smart lists (new, edit, play) live behind the record box.
    SettingGroup("Playlist files") {
        SettingRow(
            RowIcon.IMPORT,
            "Import playlists…",
            "M3U, M3U8, PLS, XSPF, and CSV from Exportify or YouTube Music. You have ${counts.first} playlist${if (counts.first == 1) "" else "s"} and ${counts.second} smart list${if (counts.second == 1) "" else "s"}: touch the record box to see them",
        ) {
            GoldButton("Import") { importPlaylists() }
        }
        SettingRow(RowIcon.EXPORT, "Export all playlists…", "Each playlist as an .m3u8 file in a folder you choose") {
            GoldButton("Export", enabled = lib != null) { exportAll() }
        }
        SettingRow(RowIcon.FIND, "Find playlist files when syncing", "Playlists already in your music folders become Ondelune playlists, and stay up to date") {
            MetalToggle(findPlaylists) { Prefs.findPlaylists = it }
        }
    }
    SettingGroup("Mood engine") {
        val total = lib?.tracks?.size ?: 0
        // 2.16.0: "Listen now" runs in AnalysisService (to the end, screen off or app closed); a charging run still shows here.
        val jobs by AnalysisService.running.collectAsState()
        val userRun = AnalysisService.MOOD in jobs || (mood.running && mood.user)
        val moodRunning = mood.running || userRun
        // 2.16.0 (pass3-extras #1): counted as the run counts (tracks that could not be read included), so a finished
        // library says so and the number never drops when a run ends; the unreadable ones are named apart.
        val moodCounts = rememberMoodCounts(state, moodRunning)
        val heard = if (mood.running) maxOf(mood.done, moodCounts.attempted) else moodCounts.attempted
        val of = if (total > 0) total else mood.total
        val unread = if (moodCounts.failed > 0) " · ${"%,d".format(moodCounts.failed)} could not be read" else ""
        SettingStack(
            RowIcon.MOOD,
            "Mood engine",
            when {
                userRun -> "Listening to your library… ${"%,d".format(heard)} / ${"%,d".format(of)}"
                mood.running && mood.resting -> "Listening while the phone charges… ${"%,d".format(heard)} / ${"%,d".format(of)}"
                mood.running -> "Listening to your library… ${"%,d".format(heard)} / ${"%,d".format(of)}"
                total == 0 -> "Waiting for your library"
                moodCounts.attempted >= total -> "Every record has been listened to$unread"
                mood.lowBattery -> "Paused at ${"%,d".format(heard)} / ${"%,d".format(of)}: the battery is low. It continues while the phone charges$unread"
                mood.resting -> "Paused at ${"%,d".format(heard)} / ${"%,d".format(of)} — it continues while the phone charges$unread"
                else -> "Listened to ${"%,d".format(heard)} / ${"%,d".format(of)}$unread. It listens while the phone charges."
            },
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (userRun) {
                    GoldButton("Stop") { AnalysisService.stop(context, AnalysisService.MOOD) }
                } else {
                    // Enabled during a charging run too: the user's run takes it over (MoodRunner).
                    GoldButton("Listen now") { startListening(context, state) }
                }
                GoldButton("View report") { state.ui.report = "mood" }
            }
        }
        Text(
            "Moods come from loudness, dynamics, brightness, tempo and pulse, with your tags, the hour and your habits. No musical key is detected.",
            color = skin.textDim, fontSize = 11.sp, fontFamily = skin.body, modifier = Modifier.padding(start = 38.dp, top = 2.dp),
        )
    }
    LibraryAuditGroup(state) // v0.9.5 T11: library audit + "Not a true master"
}

// ---------------------------------------------------------------- Lyrics

@Composable
private fun LyricsSection(state: AppState, prefsVersion: Int) {
    val context = LocalContext.current
    val online = remember(prefsVersion) { Prefs.lyricsOnline }
    val lrc = remember(prefsVersion) { Prefs.preferLrc }
    SettingGroup("Where the words come from", first = true) {
        SettingRow(RowIcon.LYRICS, "Lyrics in the file", "Embedded lyrics (FLAC and Ogg comments, MP3 USLT and SYLT, M4A) always come first") {
            StatusWord("FIRST")
        }
        SettingRow(RowIcon.FILE, "Prefer .lrc files", "When a song has both, use the synced .lrc before a plain .txt") { MetalToggle(lrc) { Prefs.preferLrc = it } }
        SettingRow(RowIcon.FIND, "Online lyrics", "From LRCLIB on Wi-Fi, after lyrics in the file and beside it") { MetalToggle(online) { Prefs.lyricsOnline = it } }
    }
    SettingGroup("Caches") {
        SettingRow(RowIcon.CACHE, "Lyrics cache", "Search covers saved lyrics only") {
            GoldButton("Clear") {
                LyricsRepo.clearCache(context)
                state.toast("Lyrics cache cleared")
            }
        }
        SettingRow(RowIcon.ART, "Artwork cache", "Covers are read again from the files and folders") {
            GoldButton("Clear") {
                ArtCache.clear()
                SleeveArt.clear() // v0.9 A: the browse screens' larger sleeves too
                state.toast("Artwork will be fetched again")
            }
        }
    }
}

// ---------------------------------------------------------------- Care

@Composable
private fun CareSection(state: AppState) {
    val ui = state.ui
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skin = LocalSkin.current
    // v2.5.0: the picker is asked for in Ondelune's own profile (see PersonalCreateDocument), never handed elsewhere.
    val exporter = rememberLauncherForActivityResult(PersonalCreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        Store.flush()
                        // 2.6.0: with the backup header (date, counts), like every other save.
                        val bytes = BackupCodec.encode(Store.exportAll(), "manual", null)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        true
                    }.getOrDefault(false)
                }
                state.toast(if (ok) "Backup saved" else "The backup could not be written")
            }
        }
    }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0.7.0"
    }
    // v2.5.2: one tap, no picker (the Export fallback): the backup goes to Ondelune's backup folder.
    val saveToDownloads: () -> Unit = {
        scope.launch {
            val where = withContext(Dispatchers.IO) {
                runCatching {
                    Store.flush()
                    BackupFiles.save(context, Store.exportAll().toString(2))
                }.getOrNull()
            }
            state.toast(if (where != null) "Backup saved in $where" else "The backup could not be written")
        }
    }
    // v2.6.0 B4b: the whole Backup & restore group (BackupScreen.kt); the picker launchers stay here.
    BackupGroup(
        state,
        onExport = {
            // v2.5.0: when the system picker cannot open (for example its profile is paused), save to Backups instead.
            val opened = launchPicker { pkg -> exporter.launch(pkg to "backup.ondelune.json") }
            if (!opened) saveToDownloads()
        },
    )
    CrashLogCare(state) // v0.9.5 T5: local-only crash log (view, copy, clear)
    SettingGroup("Once more") {
        SettingRow(RowIcon.REPLAY, "Replay intro", "The pressing room and the gesture hints, once more") {
            GoldButton("Replay") {
                Store.resetCoach()
                Prefs.introSeen = false
                ui.rearOpen = false
            }
        }
        SettingRow(RowIcon.REPLAY, "Replay the opening", "The spindle, the record falling into place, and your room") {
            GoldButton("Replay") {
                ui.rearOpen = false
                ui.openingRequest++
            }
        }
        SettingRow(RowIcon.RESET, "Run setup again", "Music source, room, shelf and view, as on the first day. Nothing is deleted") {
            GoldButton("Begin") {
                ui.rearOpen = false
                Prefs.onboardStep = ""
                Prefs.onboardingDone = false
            }
        }
    }
    FrameMeterCare(state) // v0.9.5 T1 workshop; v0.9.8: always visible (Frame meter + Frame report)
    SettingGroup("About") {
        SettingRow(RowIcon.INFO, "Ondelune", "Version $version · music by moonlight") { StatusWord("OL-7") }
        Column(Modifier.padding(start = 38.dp, top = 2.dp, bottom = 8.dp)) {
            Text(
                "A sample-exact, vinyl-turntable music player, made for the Galaxy Z Fold.",
                color = skin.text.copy(alpha = 0.8f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 15.sp,
            )
            Spacer(Modifier.height(10.dp))
            SmallCaps("Credits and licences", skin.accent, size = 9.sp)
            Spacer(Modifier.height(4.dp))
            for (line in CREDITS) {
                Text(line, color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp, modifier = Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

private val CREDITS = listOf(
    "Fonts: Cormorant Garamond, Jost, Playfair Display, Oswald, IM Fell English and Caveat, under the SIL Open Font License.",
    "Playback: AndroidX Media3 (Apache License 2.0); FFmpeg decoding through Jellyfin's Media3 FFmpeg extension (LGPL).",
    "Online lyrics: LRCLIB (lrclib.net).",
    "Interface: Jetpack Compose and Kotlin (Apache License 2.0).",
)

/**
 * v2.5.0: Android's document picker packages, tried in this order. Naming the picker keeps the request in Ondelune's
 * own profile: on phones with a managed work profile an unnamed request can be answered by the work profile's picker
 * (only work storage, and nothing at all while work apps are paused). null = the system's usual choice, last.
 */
internal val PICKER_PACKAGES = listOf("com.google.android.documentsui", "com.android.documentsui", null)

/** Launches with each picker package in turn until one opens; false when none could. */
internal inline fun launchPicker(launch: (String?) -> Unit): Boolean {
    for (pkg in PICKER_PACKAGES) {
        if (runCatching { launch(pkg) }.isSuccess) return true
    }
    return false
}

/** CreateDocument with an optional picker package (input: package to suggested file name). */
private class PersonalCreateDocument(private val mime: String) :
    androidx.activity.result.contract.ActivityResultContract<Pair<String?, String>, android.net.Uri?>() {
    override fun createIntent(context: android.content.Context, input: Pair<String?, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime)
            .putExtra(Intent.EXTRA_TITLE, input.second)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, BackupFiles.pickerStart(context))
            .apply { input.first?.let { setPackage(it) } }

    override fun parseResult(resultCode: Int, intent: Intent?): android.net.Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

/** OpenDocument with an optional picker package (input: package to accepted types). */
internal class PersonalOpenDocument :
    androidx.activity.result.contract.ActivityResultContract<Pair<String?, Array<String>>, android.net.Uri?>() {
    override fun createIntent(context: android.content.Context, input: Pair<String?, Array<String>>): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, input.second)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, BackupFiles.pickerStart(context))
            .apply { input.first?.let { setPackage(it) } }

    override fun parseResult(resultCode: Int, intent: Intent?): android.net.Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

private enum class RestoreResult { OK, NONE, FAILED }

/** v2.5.2: the folder picker (input: picker package to the start folder); the grant is made persistable. */
private class PersonalOpenTree : androidx.activity.result.contract.ActivityResultContract<Pair<String?, android.net.Uri>, android.net.Uri?>() {
    override fun createIntent(context: android.content.Context, input: Pair<String?, android.net.Uri>): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, input.second)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
            .apply { input.first?.let { setPackage(it) } }

    override fun parseResult(resultCode: Int, intent: Intent?): android.net.Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

/** 2.6.0: the phone's song ids for a smart restore; null while the library is not loaded (then nothing is left out). */
internal fun phoneTrackIds(state: AppState): Set<Long>? = state.library?.takeIf { !it.isEmpty }?.byId?.keys

/** 2.6.0: the one summary line after a smart restore. */
internal fun restoreLine(m: Store.MergeResult?): String {
    if (m == null) return "Everything is restored"
    fun n(k: Int, one: String, many: String) = "$k ${if (k == 1) one else many}"
    val parts = ArrayList<String>()
    if (m.playlistsAdded > 0) parts += n(m.playlistsAdded, "playlist", "playlists") + " added"
    if (m.favouritesAdded > 0) parts += n(m.favouritesAdded, "favourite", "favourites") + " added"
    if (m.songsLeftOut > 0) parts += n(m.songsLeftOut, "song", "songs") + " not on this phone left out"
    if (m.keptDeleted > 0) parts += n(m.keptDeleted, "item", "items") + " you deleted stayed deleted"
    return if (parts.isEmpty()) "Restored: history and settings merged" else "Restored: " + parts.joinToString(", ")
}
