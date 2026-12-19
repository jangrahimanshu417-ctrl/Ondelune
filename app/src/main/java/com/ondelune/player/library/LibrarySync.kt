package com.ondelune.player.library

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore // v2.3.0 R6
import com.ondelune.player.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

data class SyncState(val running: Boolean = false, val found: Int = 0, val scanned: Int = 0, val message: String = "")

/** Walks the chosen folders and asks Android's media scanner to index every audio file. */
object LibrarySync {
    val state = MutableStateFlow(SyncState())

    private val audioExt = setOf(
        "flac", "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "aiff", "aif", "alac", "wma", "dsf", "dff", "ape", "wv", "mka",
    )

    suspend fun sync(context: Context) = withContext(Dispatchers.IO) {
        if (state.value.running) return@withContext
        state.value = SyncState(running = true, message = "Looking through your folders…")
        // v2.2.0 final2: leaving Settings mid-sync cancels this; without the finally the button stayed "Syncing…" for good
        try {
            scanAll(context)
        } finally {
            if (state.value.running) state.value = SyncState()
        }
    }

    /**
     * v2.3.0 R6: a fingerprint of Android's media index (version, plus the primary volume's generation). It changes
     * whenever MediaStore's contents change; null when it cannot be read. Does I/O; call it off the main thread.
     */
    fun mediaStamp(context: Context): String? = runCatching {
        "${MediaStore.getVersion(context)}:${MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)}"
    }.getOrNull()

    private suspend fun scanAll(context: Context) {
        val root = Environment.getExternalStorageDirectory()
        val roots: List<File> = if (Prefs.sourceMode == "folders" && Prefs.chosenFolders.isNotEmpty()) {
            Prefs.chosenFolders.map { File(root, it.trim('/')) }
        } else {
            listOf(root)
        }
        val excluded = Prefs.excludedFolders.map { File(root, it.trim('/')).absolutePath }
        val files = ArrayList<String>()
        for (r in roots) walk(r, files, excluded, 0)
        state.value = SyncState(running = true, found = files.size, message = "Indexing ${files.size} files…")

        val done = AtomicInteger(0)
        for (batch in files.chunked(150)) {
            val finished = CompletableDeferred<Unit>()
            val left = AtomicInteger(batch.size)
            MediaScannerConnection.scanFile(context.applicationContext, batch.toTypedArray(), null) { _, _ ->
                val n = done.incrementAndGet()
                if (n % 25 == 0) state.value = state.value.copy(scanned = n)
                if (left.decrementAndGet() == 0) finished.complete(Unit)
            }
            withTimeoutOrNull(45_000) { finished.await() }
        }
        state.value = SyncState(running = false, found = files.size, scanned = done.get(), message = "Synced ${files.size} files")
    }

    private fun walk(dir: File, out: MutableList<String>, excluded: List<String>, depth: Int) {
        if (depth > 10 || !dir.isDirectory) return
        val path = dir.absolutePath
        if (excluded.any { path == it || path.startsWith("$it/") }) return
        if (dir.name.startsWith(".") || (depth == 1 && dir.name == "Android")) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (f in children) {
            if (f.isDirectory) {
                walk(f, out, excluded, depth + 1)
            } else if (f.extension.lowercase() in audioExt) {
                out += f.absolutePath
            }
        }
    }
}
