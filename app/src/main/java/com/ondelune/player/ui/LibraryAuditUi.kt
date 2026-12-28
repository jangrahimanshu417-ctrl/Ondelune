package com.ondelune.player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ondelune.player.audio.AnalysisService
import com.ondelune.player.audio.AuditMaster
import com.ondelune.player.audio.AuditSeal
import com.ondelune.player.audio.LibraryAudit

/**
 * v0.9.5 T11: "Library audit" in the Library settings card. Audit the library (progress, cancel), a one-line
 * summary, and the findings list (damaged pressings and counterfeit masters only). It also runs by itself
 * overnight while the phone charges and sleeps.
 */
@Composable
fun LibraryAuditGroup(state: AppState) {
    val skin = LocalSkin.current
    val context = LocalContext.current
    val progress by LibraryAudit.progress.collectAsState()
    // 2.16.0: the audit runs in AnalysisService; queued behind the mood listening it is "running" before progress shows it.
    val jobs by AnalysisService.running.collectAsState()
    val running = progress.running || AnalysisService.AUDIT in jobs
    val ver = LibraryAudit.version.intValue
    var showFindings by remember { mutableStateOf(false) }
    // 2.16.0: only records still in the library (a deleted file's finding no longer lingers until the next full audit).
    val lib = state.library
    val results = remember(ver, progress.running, lib) {
        val all = runCatching { LibraryAudit.results() }.getOrDefault(emptyList())
        val uris = lib?.tracks?.mapTo(HashSet()) { it.uri.toString() }
        if (uris == null) all else all.filter { it.uri in uris }
    }
    val intact = results.count { it.seal == AuditSeal.INTACT }
    val damaged = results.filter { it.seal == AuditSeal.DAMAGED }
    val unsigned = results.count { it.seal == AuditSeal.NO_SIGNATURE }
    val counterfeit = results.filter { it.master == AuditMaster.FROM_16_BIT || it.master == AuditMaster.FROM_LOWER_RATE }

    SettingGroup("Library audit") {
        // 2.16.0 (pass3-extras #8): a run cut short says so ("Stopped · 312 of 2,400 checked"), never the plain summary.
        val stopped = if (running) null else progress.stoppedLine()
        val summary = "${"%,d".format(intact)} intact · ${damaged.size} damaged · $unsigned without signature · ${counterfeit.size} not a true master"
        SettingStack(
            RowIcon.SEAL,
            "Audit the library",
            when {
                progress.running -> "Reading every FLAC against its signature… ${"%,d".format(progress.done)} / ${"%,d".format(progress.total)}"
                running -> "The audit is about to begin…"
                stopped != null -> "$stopped · tap Continue to finish" + if (results.isNotEmpty()) "\n$summary" else ""
                results.isEmpty() -> "Checks each FLAC against its own signature and spots masters that are not what they claim. It also runs overnight while the phone charges."
                else -> summary
            },
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (running) {
                    GoldButton("Cancel") { LibraryAudit.cancel() }
                } else {
                    GoldButton(if (stopped != null) "Continue" else "Audit") {
                        LibraryAudit.runNow(context, state.library?.tracks)
                        state.toast("The audit has begun, quietly")
                    }
                }
                GoldButton("View report") { state.ui.report = "audit" } // 2.16.0: The Library Audit report
            }
        }
        if (damaged.isNotEmpty() || counterfeit.isNotEmpty()) {
            SettingRow(RowIcon.DETAILS, "Findings", "Damaged pressings and masters that are not what they claim. Hold one to delete the file") {
                GoldButton(if (showFindings) "Hide" else "Show") { showFindings = !showFindings }
            }
            AnimatedVisibility(showFindings) {
                Column(Modifier.fillMaxWidth().padding(start = 38.dp, top = 2.dp, bottom = 8.dp)) {
                    // v2.2.0 polish: sorted once per result set, not on every recomposition.
                    val list = remember(results) { (damaged + counterfeit).distinctBy { it.uri }.sortedBy { it.title.lowercase() }.take(200) }
                    // v1.0.7: press and hold a finding to delete that file ("Break the record").
                    val byUri = remember(state.library) { state.library?.tracks?.associateBy { it.uri.toString() } ?: emptyMap() }
                    list.forEach { r ->
                        val tr = byUri[r.uri]
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .then(if (tr != null) Modifier.tapAndHold({ }, { state.ui.deleteTrack = tr }) else Modifier)
                                .padding(vertical = 5.dp),
                        ) {
                            Text("${r.title} · ${r.artist}", color = skin.text, fontFamily = skin.body, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // v2.2.0 polish: long titles ended mid-letter
                            if (r.seal == AuditSeal.DAMAGED) {
                                Text(r.sealLine(), color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp)
                            }
                            val m = r.masterLine()
                            if (m != null) Text(m, color = skin.textDim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
