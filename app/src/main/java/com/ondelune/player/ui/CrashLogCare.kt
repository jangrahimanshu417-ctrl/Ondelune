package com.ondelune.player.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ondelune.player.CrashLog

/*
 * v0.9.5 T5: Settings › Care › Crash log. Local only: shows the kept logs, copies them to the clipboard or
 * clears them. Any failure hides the row instead of crashing.
 */

@Composable
fun CrashLogCare(state: AppState) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    val entries = remember(refresh) { runCatching { CrashLog.entries(context) }.getOrDefault(emptyList()) }
    val hint = if (entries.isEmpty()) {
        "No crashes recorded. Kept on this phone only, never sent"
    } else {
        "${entries.size} kept · newest ${CrashLog.format(entries.first().time)}. Never sent anywhere"
    }
    SettingGroup("Crash log") {
        SettingRow(RowIcon.REPORT, "Crash log", hint) {
            GoldButton("View") {
                refresh++
                open = true
            }
        }
    }
    if (open) {
        CrashLogSheet(
            entries = entries,
            onDismiss = { open = false },
            onCopy = {
                val ok = runCatching {
                    val text = entries.joinToString("\n\n----------------\n\n") { CrashLog.read(it) }
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Ondelune crash log", text))
                    cm != null
                }.getOrDefault(false)
                state.toast(if (ok) "Crash log copied" else "The crash log could not be copied")
            },
            onClear = {
                state.ui.choice = ChoiceRequest("Clear the crash log?", listOf("Clear it", "Keep it"), -1) { i ->
                    if (i == 0) {
                        CrashLog.clear(context)
                        refresh++
                        open = false
                        state.toast("Crash log cleared")
                    }
                }
                open = false
            },
        )
    }
}

@Composable
private fun CrashLogSheet(
    entries: List<CrashLog.Entry>,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
) {
    val skin = LocalSkin.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassSheet(visible = true, onDismiss = onDismiss, heightFraction = 0.82f) {
            SheetTitle("Crash log", "Kept on this phone only. Nothing is ever sent.")
            Row(Modifier.fillMaxWidth()) {
                GoldButton("Copy", enabled = entries.isNotEmpty()) { onCopy() }
                Spacer(Modifier.width(10.dp))
                GoldButton("Clear", enabled = entries.isNotEmpty()) { onClear() }
                Spacer(Modifier.width(10.dp))
                GoldButton("Close") { onDismiss() }
            }
            Spacer(Modifier.height(12.dp))
            if (entries.isEmpty()) {
                Text("No crashes recorded.", color = skin.textDim, fontFamily = skin.body, fontSize = 14.sp)
            } else {
                LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(entries, key = { it.file.name }) { e ->
                        var expanded by remember(e.file.name) { mutableStateOf(false) }
                        val text = remember(e.file.name) { CrashLog.read(e) }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White.copy(alpha = 0.035f))
                                .border(1.dp, skin.accent.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                                .tap { expanded = !expanded }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            Text(CrashLog.format(e.time), color = skin.accent, fontFamily = skin.display, fontSize = 18.sp)
                            Text(
                                if (expanded) text else text.lineSequence().drop(7).take(3).joinToString("\n"),
                                color = skin.textDim,
                                fontFamily = skin.body,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
