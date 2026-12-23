package com.ondelune.player.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * v2.11.0 F4: first-time setup asks for the backups folder, so a backup from before (a new phone, a reinstall) is
 * found and offered at once. After a reinstall Ondelune cannot see Internal storage/Backups/Ondelune until "All
 * files access" is allowed again, which is why the later offer (FirstRunRestore) never appeared. This step never
 * blocks setup: Continue is always there.
 */

/** Marks that setup handled the restore question, so FirstRunRestore does not ask again. */
internal fun markRestoreOffered(context: android.content.Context) {
    runCatching { java.io.File(context.noBackupFilesDir, "restore_offered").writeText("1") }
}

/** True (once) when a backup was restored during this setup; setup then skips the room, shelf and view steps. */
internal fun consumeSetupRestored(context: android.content.Context): Boolean = runCatching {
    val f = java.io.File(context.noBackupFilesDir, "setup_restored")
    val was = f.exists()
    if (was) f.delete()
    was
}.getOrDefault(false)

private fun markSetupRestored(context: android.content.Context) {
    runCatching { java.io.File(context.noBackupFilesDir, "setup_restored").writeText("1") }
}

@Composable
internal fun SetupBackupStep(
    state: AppState,
    card: @Composable (title: String, body: String, buttons: @Composable () -> Unit) -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var direct by remember { mutableStateOf(BackupFiles.hasDirect()) }
    var latest by remember { mutableStateOf<BackupList.Entry?>(null) }
    var looked by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<BackupList.Entry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var round by remember { mutableIntStateOf(0) }
    // Looks again every second and a half while this step shows, so allowing access in Android's page is noticed
    // the moment the listener comes back.
    LaunchedEffect(Unit) {
        while (true) {
            direct = BackupFiles.hasDirect()
            val found = withContext(Dispatchers.IO) { runCatching { BackupList.latest(BackupList.all(context)) }.getOrNull() }
            if (found != null || !looked) latest = found
            looked = true
            delay(1500)
            round++
        }
    }
    val opener = rememberLauncherForActivityResult(PersonalOpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val e = withContext(Dispatchers.IO) { runCatching { BackupList.fromUri(context, uri) }.getOrNull() }
                if (e == null || e.damaged) note = "That file is not an Ondelune backup" else picked = e
            }
        }
    }
    fun finish() {
        markRestoreOffered(context)
        onDone()
    }
    fun restore(e: BackupList.Entry, password: CharArray?) {
        if (busy) return
        busy = true
        scope.launch {
            val out = restoreEntry(context, state, e, password)
            if (out is BackupList.Outcome.Ok) markSetupRestored(context) // before anything that could be cancelled
            busy = false
            when (out) {
                is BackupList.Outcome.Ok -> finish()
                BackupList.Outcome.NeedPassword -> askPassword = true
                BackupList.Outcome.WrongPassword -> {
                    askPassword = true
                    note = "That password does not open this backup"
                }
                BackupList.Outcome.Damaged -> note = "That backup could not be read"
            }
        }
    }
    val e = picked ?: latest
    when {
        e != null && askPassword -> card(
            "This backup has a password",
            "Type the password you chose when you saved it." + (note?.let { "\n\n$it" } ?: ""),
        ) {
            FieldText(
                value = pw,
                onValueChange = { pw = it.take(64) },
                placeholder = "Password",
                modifier = Modifier.widthIn(min = 180.dp),
                fontSize = 18.sp,
                onDone = { if (pw.isNotEmpty()) restore(e, pw.toCharArray().also { pw = "" }) },
            )
            GoldButton("Open", filled = true, enabled = pw.isNotEmpty() && !busy) { restore(e, pw.toCharArray().also { pw = "" }) }
            GoldButton("Skip") { finish() }
        }
        e != null -> card(
            "Welcome back",
            "Found a backup from " + describeBackup(e) + ".\n\nYour playlists, favourites, listening history and settings come back; " +
                "songs that are not on this phone are left out." + (note?.let { "\n\n$it" } ?: ""),
        ) {
            GoldButton(if (busy) "Restoring…" else "Restore it", filled = true, enabled = !busy) {
                if (e.locked) askPassword = true else restore(e, null)
            }
            GoldButton("Start fresh", enabled = !busy) { finish() }
        }
        else -> card(
            "Coming back to Ondelune?",
            (
                if (direct) {
                    if (looked) "No backup was found in Backups/Ondelune. If you kept one elsewhere, open it here." else "Looking for your backups…"
                } else {
                    "Allow Ondelune to see your Backups folder and it will find your latest backup, with your playlists, " +
                        "favourites and settings. Or open a backup file yourself."
                }
            ) + (note?.let { "\n\n$it" } ?: ""),
        ) {
            if (!direct) GoldButton("Allow access", filled = true) { BackupFiles.askDirect(context) }
            GoldButton("Open a backup file") {
                note = null
                val opened = launchPicker { pkg -> opener.launch(pkg to arrayOf("application/json", "application/octet-stream", "*/*")) }
                if (!opened) note = "The file picker could not open"
            }
            GoldButton("Continue") { finish() }
        }
    }
    Spacer(Modifier.height(0.dp))
}
