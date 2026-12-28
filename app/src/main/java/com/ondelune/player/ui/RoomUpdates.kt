package com.ondelune.player.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ondelune.player.skin.DownloadState
import com.ondelune.player.skin.SkinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 2.6.0 U1: "Room updates": rooms normally refresh by themselves only on Wi-Fi at launch; this checks now, on any
 * connection. On Wi-Fi the changed rooms download straight away; on mobile data their size is shown first.
 */
@Composable
internal fun RoomUpdatesRow(state: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<List<Pair<String, Long>>?>(null) }
    // 2.14.0: the rooms this row started, with their download state at the start; reported once all have finished.
    var watching by remember { mutableStateOf<Map<String, DownloadState?>>(emptyMap()) }
    val downloads by SkinStore.downloads.collectAsState()

    fun names(ids: List<Pair<String, Long>>): String {
        val byId = SkinStore.catalog.associateBy { it.id }
        return ids.joinToString(", ") { (id, _) -> byId[id]?.name ?: id }
    }

    fun start(ids: List<Pair<String, Long>>) {
        val now = SkinStore.downloads.value
        watching = ids.associate { (id, _) -> id to now[id] }
        for ((id, _) in ids) SkinStore.download(context, id)
        state.toast("Updating " + names(ids))
    }

    LaunchedEffect(downloads, watching) {
        if (watching.isEmpty()) return@LaunchedEffect
        val finished = watching.all { (id, from) -> downloads[id].let { it != null && it !== from && !it.running } }
        if (!finished) return@LaunchedEffect
        val failed = watching.keys.filter { downloads[it]?.error != null }.map { it to 0L }
        watching = emptyMap()
        state.toast(if (failed.isEmpty()) "Rooms updated" else "Could not update " + names(failed) + ". Check the connection")
    }

    SettingRow(RowIcon.SYNC, "Room updates", "New art and fixes for the rooms you have. They also arrive by themselves on Wi-Fi") {
        GoldButton(if (checking) "Checking" else "Check", enabled = !checking) {
            checking = true
            scope.launch {
                val found = withContext(Dispatchers.IO) { runCatching { SkinStore.checkUpdates(context) }.getOrNull() }
                val metered = runCatching { SkinStore.isMetered(context) }.getOrDefault(true)
                checking = false
                when {
                    found == null -> state.toast("Could not reach the rooms. Check the connection and try again")
                    found.isEmpty() -> state.toast("Your rooms are up to date")
                    metered -> ask = found
                    else -> start(found)
                }
            }
        }
    }

    val list = ask
    if (list != null) {
        val total = list.sumOf { it.second }
        AlertDialog(
            onDismissRequest = { ask = null },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    start(list)
                }) { Text("Update") }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Later") } },
            title = { Text(if (list.size == 1) "1 room has an update" else "${list.size} rooms have updates") },
            text = { Text(names(list) + ".\n\nAbout " + megabytes(total) + " over mobile data.") },
        )
    }
}

private fun megabytes(bytes: Long): String =
    if (bytes < 1024L * 1024) "${(bytes + 1023) / 1024} KB" else String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
