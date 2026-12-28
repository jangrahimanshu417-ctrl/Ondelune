package com.ondelune.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs

/**
 * 2.6.0 F1: Ondelune's own music folder chooser for first-run setup. The folders come from Android's music index
 * (the same list as Settings > Where the music lives), so no system picker is needed: on phones with a work profile
 * that picker can open on the work side. The system picker stays one tap away for a folder that is not listed.
 */
@Composable
internal fun FolderStep(state: AppState, onSystemPicker: () -> Unit, onBack: () -> Unit, onDone: () -> Unit) {
    val skin = LocalSkin.current
    val lib = state.library
    val folders = remember(lib) {
        lib?.allFolderCounts?.entries
            ?.filter { it.key.count { c -> c == '/' } <= 1 }
            ?.sortedBy { it.key.lowercase() }
            ?.map { it.key to it.value }
            ?: emptyList()
    }
    var picked by remember { mutableStateOf(runCatching { Prefs.chosenFolders }.getOrDefault(emptySet())) }
    Column(
        Modifier.widthIn(max = 560.dp).fillMaxHeight().padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Choose your music folders", color = skin.text, fontFamily = skin.display, fontSize = 28.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "Tick the folders Ondelune should play. You can change this later in Settings.",
            color = skin.text.copy(alpha = 0.8f), fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 16.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            when {
                lib == null -> Text("Looking for your music…", color = skin.textDim, fontFamily = skin.body, fontSize = 14.sp)
                folders.isEmpty() -> Text("No music folders found yet.", color = skin.textDim, fontFamily = skin.body, fontSize = 14.sp)
            }
            for ((path, count) in folders) {
                val on = path in picked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .tap { picked = if (on) picked - path else picked + path }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val box = RoundedCornerShape(4.dp)
                    Box(
                        Modifier
                            .size(22.dp)
                            .background(if (on) skin.accent.copy(alpha = 0.85f) else Color.Transparent, box)
                            .border(1.dp, skin.accent, box),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) Text("✓", color = Color.White, fontSize = 14.sp)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(path.ifEmpty { "Main storage" }, color = skin.text, fontFamily = skin.display, fontSize = 17.sp)
                        Text(if (count == 1) "1 song" else "$count songs", color = skin.textDim, fontFamily = skin.body, fontSize = 12.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GoldButton("Back") { onBack() }
            GoldButton("Done", filled = true, enabled = picked.isNotEmpty()) {
                Prefs.chosenFolders = picked
                Prefs.sourceMode = "folders"
                state.libraryVersion++
                onDone()
            }
        }
        Text(
            "Folder not listed? Use the system picker",
            color = skin.accent, fontFamily = skin.body, fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp).heightIn(min = 44.dp).tap { onSystemPicker() }.padding(horizontal = 10.dp, vertical = 12.dp),
        )
    }
}
