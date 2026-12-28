package com.ondelune.player.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.Prefs
import com.ondelune.player.history.ListenHistory
import kotlinx.coroutines.launch

/*
 * v0.9 B: the settings rows for the listening history, The Ondelune Year and the next-track slip. RearPanel.kt
 * calls each with one line.
 */

/** Settings › Listening (v2.8.0, was Library): the Year, the Hall of Records and the Rediscovery Case. */
@Composable
fun OndeluneYearRow(state: AppState) {
    SettingRow(RowIcon.MOOD, "The Ondelune Year", "Your listening, pressed into a few quiet scenes. Any time of the year") {
        GoldButton("Open", filled = true) { openRecap(state) }
    }
    // v2.2.0: the Hall of Records, next to the Year.
    SettingRow(RowIcon.AWARD, "Hall of Records", "A framed disc for every album you keep coming back to: gold at 50 plays, platinum at 100, diamond at 250") {
        GoldButton("Open", filled = true) { openHall(state) }
    }
    // v2.2.0: The Monday Selection; v2.7.0: The Rediscovery Case, refilled as you play.
    SettingRow(RowIcon.SHELF, "The Rediscovery Case", "Seven albums you have not heard in six months or more. Play one and a new forgotten album takes its place") {
        GoldButton("Open", filled = true) { openMonday(state) }
    }
}

/** Settings › Room: the small paper note naming the next track. */
@Composable
fun NowSlipRow(prefsVersion: Int) {
    val on = remember(prefsVersion) { Prefs.nowSlip }
    SettingRow(RowIcon.PLAYLIST, "Next-track slip", "A paper note on the table names the next song. Tap it for the queue") {
        MetalToggle(on) { Prefs.nowSlip = it }
    }
}

/** Settings › Listening (v2.8.0, was Care): the name on the Year's label and clearing the history (with a confirm). */
@Composable
fun ListeningHistoryCare(state: AppState) {
    val scope = rememberCoroutineScope()
    SettingGroup("Listening history") {
        SettingStack(RowIcon.TITLE, "Your name", "Pressed on the label of The Ondelune Year") {
            var text by remember { mutableStateOf(Prefs.listenerName) }
            // v2.9.0: only a copy that was edited saves on leaving (the console can show this row twice while it fades).
            val initial = remember { arrayOf(Prefs.listenerName) }
            // Saved when leaving the page or pressing Done, not on every letter (each save redraws the room).
            val latest = remember { arrayOf(text) }
            latest[0] = text
            DisposableEffect(Unit) {
                onDispose {
                    val v = latest[0].trim()
                    if (v != initial[0].trim() && v != Prefs.listenerName) Prefs.listenerName = v // v2.8.0: a cleared name stays cleared
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FieldText(
                    value = text,
                    onValueChange = { text = it.take(40) },
                    placeholder = "Your name", // v2.8.0: was a sample name
                    modifier = Modifier.weight(1f),
                    fontSize = 18.sp,
                    onDone = {
                        val v = text.trim()
                        Prefs.listenerName = v
                        initial[0] = v
                    },
                )
                Spacer(Modifier.width(10.dp))
            }
        }
        SettingRow(RowIcon.CACHE, "Clear listening history", "Forgets every recorded play on this phone. The Year starts again; play counts and favourites stay") {
            GoldButton("Clear") {
                state.ui.choice = ChoiceRequest("Clear the listening history?", listOf("Clear it", "Keep it"), -1) { i ->
                    if (i == 0) {
                        scope.launch {
                            ListenHistory.clear()
                            state.toast("Listening history cleared")
                        }
                    }
                }
            }
        }
    }
}
