package com.ondelune.player.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AndroidEngine
import com.ondelune.player.audio.AudioBus
import com.ondelune.player.skin.SkinStore
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v2.6.0 B4b: the "Backup & restore" group in Care. One status line; Create new / Replace latest / Restore latest;
 * every backup in a list (Latest tag, date in words, what it holds, size; damaged ones greyed); a confirm card before
 * any restore; a password prompt for locked backups; automatic backup on/off and its schedule; the folder access;
 * and the file-picker Export / Import, which stay in [CareSection] (their launchers) and arrive as [onExport]/[onImport].
 */
@Composable
internal fun BackupGroup(state: AppState, onExport: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<BackupList.Entry>?>(null) }
    var paused by remember { mutableStateOf(false) }
    var autoFailed by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        entries = withContext(Dispatchers.IO) { runCatching { BackupList.all(context) }.getOrDefault(emptyList()) }
        paused = runCatching { AutoBackup.paused() }.getOrDefault(false)
        autoFailed = !runCatching { AutoBackup.lastOk(context) }.getOrDefault(true)
    }
    // The access is re-read whenever Ondelune comes back (the listener may have just allowed it).
    var direct by remember { mutableStateOf(BackupFiles.hasDirect()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val now = BackupFiles.hasDirect()
        if (now != direct) {
            direct = now
            refresh++
        }
        onPauseOrDispose { }
    }
    val workProfile = remember {
        runCatching { context.getSystemService(android.os.UserManager::class.java)?.isManagedProfile == true }.getOrDefault(false)
    }
    var busy by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BackupList.Entry?>(null) }
    var locked by remember { mutableStateOf<BackupList.Entry?>(null) }
    var wrongPassword by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(Prefs.autoBackup) }
    var every by remember { mutableIntStateOf(Prefs.backupEveryHours) }

    fun save(mode: BackupFiles.SaveMode, password: CharArray? = null) {
        if (busy) return
        busy = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    Store.flush()
                    BackupFiles.save(context, Store.exportAll(), mode, password)
                }.getOrNull()
            }
            password?.fill(' ')
            busy = false
            state.toast(if (saved != null) "Backup saved in ${saved.where}" else "The backup could not be saved")
            refresh++
        }
    }

    fun restore(e: BackupList.Entry, password: CharArray?) {
        if (busy) return
        busy = true
        scope.launch {
            val out = restoreEntry(context, state, e, password)
            busy = false
            when (out) {
                is BackupList.Outcome.Ok -> {
                    locked = null
                    auto = Prefs.autoBackup
                    every = Prefs.backupEveryHours
                    refresh++
                }
                BackupList.Outcome.NeedPassword -> {
                    wrongPassword = false
                    locked = e
                }
                BackupList.Outcome.WrongPassword -> {
                    wrongPassword = true
                    locked = e
                }
                BackupList.Outcome.Damaged -> locked = null
            }
        }
    }

    // 2.6.0 B4c: a backup from anywhere (also a password-protected one), through the same confirm card.
    val importer = rememberLauncherForActivityResult(PersonalOpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val e = withContext(Dispatchers.IO) { runCatching { BackupList.fromUri(context, uri) }.getOrNull() }
                if (e == null) state.toast("That file is not an Ondelune backup") else confirm = e
            }
        }
    }
    var makeLocked by remember { mutableStateOf(false) }

    val list = entries
    val latest = list?.let { BackupList.latest(it) }
    val status = when {
        list == null -> "Looking for backups…"
        latest == null -> "No backup yet"
        else -> "Latest: " + describe(latest)
    }

    // v2.7.0: three plain cards instead of eleven rows: where you stand (Back up now / Restore), automatic backup,
    // and everything else folded under "More options". "Replace latest" is gone: Back up now keeps the newest 5.
    var more by remember { mutableStateOf(false) }
    // The daily schedule follows the switch (also for older settings and after a restore brings back its own).
    LaunchedEffect(auto, refresh) {
        val want = if (Prefs.autoBackup) 24 else 0
        if (Prefs.backupEveryHours != want) {
            Prefs.backupEveryHours = want
            every = want
            runCatching { AutoBackup.schedule(context) }
        }
    }
    SettingGroup("Backup & restore", first = true) {
        BackupCard {
            Text(
                if (list == null) "Looking for backups…" else if (latest == null) "No backup yet" else "Backed up",
                color = skinText(), fontFamily = LocalSkin.current.display, fontSize = 22.sp,
            )
            Text(
                if (latest != null) "Latest: " + describe(latest) else "Make your first backup to keep your playlists, favourites and listening history safe",
                color = skinTextDim(), fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp),
            )
            if (autoFailed && !paused) {
                Text("The last automatic backup could not be saved", color = skinAccent(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            if (paused) {
                Text(
                    "Automatic backups are paused: your saved playlists could not be read when Ondelune started, so your last good backup is kept as it is. Restore it, or start fresh with what is here now.",
                    color = skinAccent(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(8.dp))
                ConsoleRowScope("Start fresh") { m ->
                    GoldButton("Start fresh", m) {
                        Store.startFresh()
                        paused = false
                        runCatching { AutoBackup.changed(context) }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            ConsoleRowScope("Back up now") { m ->
                Row(m, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GoldButton("Back up now", Modifier.weight(1f), filled = true, enabled = !busy) { save(BackupFiles.SaveMode.NEW) }
                    GoldButton("Restore", Modifier.weight(1f), enabled = !busy) { showAll = true }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BackupCard {
            SettingRow(RowIcon.SYNC, "Back up automatically", "After every change, and once a day so your listening history is kept too") {
                MetalToggle(auto) {
                    auto = it
                    Prefs.autoBackup = it
                    // The schedule is part of the switch now: daily while on, off while off.
                    val h = if (it) 24 else 0
                    every = h
                    Prefs.backupEveryHours = h
                    runCatching { AutoBackup.schedule(context) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BackupCard {
            ConsoleRowScope("More options") { m ->
                RegisterPress(true) { more = !more }
                Row(
                    m
                        .fillMaxWidth()
                        .tap { more = !more }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("More options", color = skinText(), fontFamily = LocalSkin.current.display, fontSize = 18.sp)
                        Text("Backup folder, password copy, save, share or open a file", color = skinTextDim(), fontSize = 12.sp)
                    }
                    Text(if (more) "–" else "+", color = skinAccent(), fontSize = 22.sp)
                }
            }
            if (more) {
                Spacer(Modifier.height(6.dp))
                SettingRow(
                    RowIcon.FOLDER,
                    "Backup folder",
                    if (direct) {
                        "Saving to ${BackupFiles.DIRECT_LABEL}"
                    } else {
                        "Saving to ${BackupFiles.label(context)} for now. Allow Ondelune to save in Internal storage/Backups/Ondelune: " +
                            "turn on \"All files access\" for it, then come back"
                    },
                ) {
                    if (!direct) GoldButton("Allow") { BackupFiles.askDirect(context) }
                }
                SettingRow(RowIcon.BACKUP, "Password-locked copy", "A new backup that opens only with a password you choose") {
                    GoldButton("Lock", enabled = !busy) { makeLocked = true }
                }
                SettingRow(
                    RowIcon.EXPORT,
                    "Save a copy elsewhere",
                    "Choose any folder with the file picker" +
                        if (workProfile) ". Ondelune is installed in your work profile, so its backups stay in work storage" else "",
                ) {
                    GoldButton("Save") { onExport() }
                }
                SettingRow(RowIcon.EXPORT, "Share latest backup", "Send it to your cloud drive, email or another app") {
                    GoldButton("Share", enabled = latest != null) {
                        val e = latest ?: return@GoldButton
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { BackupList.share(context, e) }.getOrDefault(false) }
                            if (!ok) state.toast("That backup could not be shared")
                        }
                    }
                }
                SettingRow(RowIcon.IMPORT, "Open a backup file", "Restore a backup saved anywhere on the phone") {
                    GoldButton("Open") {
                        val opened = launchPicker { pkg -> importer.launch(pkg to arrayOf("application/json", "application/octet-stream", "*/*")) }
                        if (!opened) state.toast("The file picker could not open")
                    }
                }
            }
        }
    }

    if (showAll && list != null) {
        AlertDialog(
            onDismissRequest = { showAll = false },
            confirmButton = { GoldButton("Close") { showAll = false } },
            // v2.7.0: a backup saved elsewhere opens from here too.
            dismissButton = {
                GoldButton("Open a file") {
                    showAll = false
                    val opened = launchPicker { pkg -> importer.launch(pkg to arrayOf("application/json", "application/octet-stream", "*/*")) }
                    if (!opened) state.toast("The file picker could not open")
                }
            },
            title = { Text("Choose a backup to restore") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (list.isEmpty()) Text("No backups found yet. Open a backup file instead, or tap Back up now first.")
                    for (e in list.take(40)) {
                        val isLatest = e === latest
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .tap {
                                    if (!e.damaged) {
                                        showAll = false
                                        confirm = e
                                    }
                                }
                                .padding(vertical = 8.dp),
                        ) {
                            val tags = buildList {
                                if (isLatest) add("Latest")
                                if (e.auto) add("automatic")
                                if (e.locked) add("password")
                            }
                            Text(
                                BackupList.whenText(e.savedAt) + if (tags.isEmpty()) "" else "  ·  " + tags.joinToString(" · "),
                                fontSize = 15.sp,
                                modifier = Modifier.padding(bottom = 2.dp),
                                color = if (e.damaged) androidx.compose.ui.graphics.Color.Gray else androidx.compose.ui.graphics.Color.Unspecified,
                            )
                            Text(
                                if (e.damaged) "Damaged: it cannot be restored" else listOf(BackupList.countsText(e.header?.counts), BackupList.sizeText(e.size)).filter { it.isNotEmpty() }.joinToString(" · "),
                                fontSize = 12.sp,
                                color = androidx.compose.ui.graphics.Color.Gray,
                            )
                        }
                    }
                }
            },
        )
    }

    val c = confirm
    if (c != null) {
        AlertDialog(
            onDismissRequest = { confirm = null },
            confirmButton = {
                GoldButton("Restore", filled = true) {
                    confirm = null
                    restore(c, null)
                }
            },
            dismissButton = { GoldButton("Cancel") { confirm = null } },
            title = { Text("Restore this backup?") },
            text = {
                Text(
                    "Saved " + describe(c) + ".\n\nIt is merged with what is here: nothing you have now is removed, " +
                        "things you deleted since stay deleted, and songs that are not on this phone are left out.",
                )
            },
        )
    }

    if (makeLocked) {
        var p1 by remember { mutableStateOf("") }
        var p2 by remember { mutableStateOf("") }
        val good = p1.length >= 4 && p1 == p2
        AlertDialog(
            onDismissRequest = { makeLocked = false },
            confirmButton = {
                GoldButton("Save", filled = true, enabled = good && !busy) {
                    val chars = p1.toCharArray()
                    p1 = ""
                    p2 = ""
                    makeLocked = false
                    save(BackupFiles.SaveMode.NEW, chars)
                }
            },
            dismissButton = { GoldButton("Cancel") { makeLocked = false } },
            title = { Text("Choose a password") },
            text = {
                Column {
                    Text(
                        "At least 4 characters. Keep it safe: without it this backup cannot be opened, not even by Ondelune.",
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    OutlinedTextField(
                        value = p1, onValueChange = { p1 = it }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), placeholder = { Text("Password") },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = p2, onValueChange = { p2 = it }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), placeholder = { Text("Same password again") },
                    )
                }
            },
        )
    }

    val l = locked
    if (l != null) {
        var pw by remember(l) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { locked = null },
            confirmButton = {
                GoldButton("Open", filled = true, enabled = pw.isNotEmpty() && !busy) {
                    val chars = pw.toCharArray()
                    pw = ""
                    restore(l, chars)
                }
            },
            dismissButton = { GoldButton("Cancel") { locked = null } },
            title = { Text("This backup has a password") },
            text = {
                Column {
                    if (wrongPassword) Text("That password did not open it. Try again.", modifier = Modifier.padding(bottom = 8.dp))
                    OutlinedTextField(
                        value = pw,
                        onValueChange = { pw = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("Password") },
                    )
                }
            },
        )
    }
}

/** v2.7.0: one rounded, softly outlined card of the Backup & restore group. */
@Composable
private fun BackupCard(content: @Composable ColumnScope.() -> Unit) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(skin.accent.copy(alpha = 0.06f))
            .border(1.dp, skin.accent.copy(alpha = 0.35f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        content = content,
    )
}

@Composable
private fun skinText() = LocalSkin.current.text

@Composable
private fun skinTextDim() = LocalSkin.current.textDim

@Composable
private fun skinAccent() = LocalSkin.current.accent

private val SCHEDULES = listOf(0 to "Off", 6 to "Every 6 hours", 24 to "Daily", 168 to "Weekly")

/** "Today, 14:05 · automatic · 4 playlists · 120 favourites". */
/** v2.11.0 F4: shared with the setup step. */
internal fun describeBackup(e: BackupList.Entry): String = describe(e)

private fun describe(e: BackupList.Entry): String {
    val parts = ArrayList<String>()
    parts += BackupList.whenText(e.savedAt)
    if (e.auto) parts += "automatic"
    BackupList.countsText(e.header?.counts).takeIf { it.isNotEmpty() }?.let { parts += it }
    return parts.joinToString(" · ")
}

/**
 * 2.6.0 B4c: one smart restore of [e] (merged; songs not on this phone left out), then the app catches up (engine,
 * fade, lists, backup schedule) and one summary line is shown. Never cut short by leaving the screen.
 */
internal suspend fun restoreEntry(context: android.content.Context, state: AppState, e: BackupList.Entry, password: CharArray?): BackupList.Outcome =
    withContext(NonCancellable) {
        val ids = phoneTrackIds(state)
        val out = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = BackupList.read(context, e)
                if (bytes == null) BackupList.Outcome.Damaged else BackupList.restore(bytes, password, ids)
            }.getOrDefault(BackupList.Outcome.Damaged)
        }
        password?.fill(' ')
        when (out) {
            is BackupList.Outcome.Ok -> {
                AudioBus.fadeSec.value = Prefs.fadeSec
                AudioBus.engine.value = if (Prefs.androidEngine == "classic") AndroidEngine.CLASSIC else AndroidEngine.STUDIO
                AudioBus.samsungEffects.value = Prefs.samsungEffects
                state.libraryVersion++
                // The backup's settings came back too: its backup schedule with them.
                runCatching { AutoBackup.schedule(context) }
                runCatching { AutoBackup.changed(context) }
                // 2.16.0: the room it brought back may not be on this phone yet: fetch it (it is put into use when
                // ready) and say so, instead of silently showing Midnight.
                val room = runCatching { roomToFetch(context) }.getOrNull()
                state.toast(restoreLine(out.merged) + (room?.let { ". $it" } ?: ""))
            }
            BackupList.Outcome.Damaged -> state.toast("That backup could not be read")
            else -> Unit
        }
        out
    }

/**
 * 2.16.0: when the restored room is not installed, starts its download (put into use when it finishes, see
 * [PendingRoom]) and returns a line for the listener; null when the room is here.
 */
private fun roomToFetch(context: android.content.Context): String? {
    val want = Prefs.skinId
    if (SkinStore.isInstalled(context, want)) return null
    fun nameOf(id: String) = SkinStore.catalog.firstOrNull { it.id == id }?.name ?: id.replaceFirstChar { it.uppercase() }
    val name = nameOf(want)
    val stand = nameOf(SkinStore.BUILT_IN)
    if (!SkinStore.isOnline(context)) return "Your room, $name, is not on this phone yet: download it in Rooms when you are online. $stand plays until then"
    PendingRoom.set(want)
    SkinStore.download(context, want)
    return "Downloading your room, $name: $stand plays until it is ready"
}

/**
 * 2.6.0 B4c: once per install, when the library has loaded and Ondelune holds no playlists, smart lists or
 * favourites yet, but a readable backup is found: "Restore your latest backup?". Asked once, whatever the answer
 * (the mark lives in noBackupFilesDir, so Android's own app backup never carries it to a new install).
 */
@Composable
internal fun FirstRunRestore(state: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<BackupList.Entry?>(null) }
    val ready = state.library != null
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        offer = withContext(Dispatchers.IO) {
            runCatching {
                val mark = java.io.File(context.noBackupFilesDir, "restore_offered")
                if (mark.exists()) return@runCatching null
                // Judged at launch, before playlist files on the phone are turned into playlists.
                if (!Store.wasEmptyAtStart) {
                    mark.writeText("1")
                    return@runCatching null
                }
                val e = BackupList.latest(BackupList.all(context)) ?: return@runCatching null
                mark.writeText("1")
                e
            }.getOrNull()
        }
    }
    val e = offer ?: return
    AlertDialog(
        onDismissRequest = { offer = null },
        confirmButton = {
            GoldButton("Restore", filled = true) {
                offer = null
                scope.launch {
                    val out = restoreEntry(context, state, e, null)
                    if (out == BackupList.Outcome.NeedPassword || out == BackupList.Outcome.WrongPassword) {
                        state.toast("That backup has a password: restore it from Settings, Care, Backup & restore")
                    }
                }
            }
        },
        dismissButton = { GoldButton("Not now") { offer = null } },
        title = { Text("Restore your latest backup?") },
        text = {
            Text(
                "Found a backup from " + describe(e) + ".\n\nYour playlists, favourites, listening history and settings " +
                    "come back; songs that are not on this phone are left out.",
            )
        },
    )
}
