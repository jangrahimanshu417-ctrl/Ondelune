package com.ondelune.player.library

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri // 2.15.0
import android.os.Environment
import android.os.storage.StorageManager // 2.15.0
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
        // 2.15.0: claim the run atomically, so two quick taps (Settings and setup) cannot start two scans.
        val idle = state.value
        if (idle.running) return@withContext
        if (!state.compareAndSet(idle, SyncState(running = true, message = "Looking through your folders…"))) return@withContext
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
        val base = "${MediaStore.getVersion(context)}:${MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)}"
        // 2.15.0: an SD card or USB drive has its own generation; without it, songs added there never reloaded the library.
        // Phones with only internal storage keep exactly the old stamp.
        val others = runCatching {
            MediaStore.getExternalVolumeNames(context)
                .filter { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }
                .sorted()
                .joinToString("") { v -> ";$v=" + runCatching { MediaStore.getGeneration(context, v) }.getOrDefault(-1L) }
        }.getOrDefault("")
        base + others
    }.getOrNull()

    /** 2.15.0: one storage volume to walk: its top directory and the folders under it to walk. */
    private class VolumeRoots(val top: File, val roots: MutableList<File> = ArrayList())

    /** 2.15.0: mounted volumes by SAF id ("primary" or the card's uuid, upper-cased) to their top directory. */
    private fun mountedVolumes(context: Context): LinkedHashMap<String, File> {
        val out = LinkedHashMap<String, File>()
        out["PRIMARY"] = Environment.getExternalStorageDirectory()
        val sm = runCatching { context.getSystemService(StorageManager::class.java) }.getOrNull() ?: return out
        val vols = runCatching { sm.storageVolumes }.getOrNull() ?: return out
        for (v in vols) {
            if (v.isPrimary) continue
            val st = v.state
            if (st != Environment.MEDIA_MOUNTED && st != Environment.MEDIA_MOUNTED_READ_ONLY) continue
            val uuid = v.uuid ?: continue
            val dir = runCatching { v.directory }.getOrNull() ?: continue
            out[uuid.uppercase()] = dir
        }
        return out
    }

    /**
     * 2.15.0: where each chosen folder really lives. Folders are stored as paths without their volume, so a folder picked
     * on an SD card or USB drive ("1234-ABCD:Music" -> "Music") used to be walked on the phone's own storage. Each folder
     * is now walked on internal storage (as before), on the volume of any picked tree that names it, and on any other
     * mounted volume that has it (the library lists songs by folder on every volume).
     */
    private fun resolveRoots(context: Context): List<VolumeRoots> {
        val volumes = mountedVolumes(context)
        val byVolume = LinkedHashMap<String, VolumeRoots>()
        volumes.forEach { (id, dir) -> byVolume[id] = VolumeRoots(dir) }
        val primary = byVolume.getValue("PRIMARY")
        if (Prefs.sourceMode == "folders" && Prefs.chosenFolders.isNotEmpty()) {
            val trees = Prefs.treeUris.mapNotNull { t -> runCatching { Uri.parse(t) }.getOrNull()?.let { Saf.treeLocation(it) } }
            for (raw in Prefs.chosenFolders) {
                val rel = raw.trim('/')
                primary.roots += File(primary.top, rel)
                for ((id, vr) in byVolume) {
                    if (id == "PRIMARY") continue
                    val named = trees.any { (vol, treeRel) -> vol.equals(id, ignoreCase = true) && treeRel == rel }
                    val dir = File(vr.top, rel)
                    if (named || dir.isDirectory) vr.roots += dir
                }
            }
        } else {
            byVolume.values.forEach { it.roots += it.top }
        }
        return byVolume.values.filter { it.roots.isNotEmpty() }
    }

    private suspend fun scanAll(context: Context) {
        val volumes = resolveRoots(context)
        val excludedRel = Prefs.excludedFolders.map { it.trim('/') }
        val seen = LinkedHashSet<String>()
        val walkedRoots = ArrayList<File>()
        for (v in volumes) {
            val excluded = excludedRel.map { File(v.top, it).absolutePath }
            val androidDir = File(v.top, "Android").absolutePath
            for (r in v.roots) {
                walk(r, seen, excluded, androidDir, 0)
                walkedRoots += r
            }
        }
        val files = seen.toList()

        // 2.15.0 (A2 idea 1): only hand the scanner what is new or changed, plus indexed songs whose file is gone
        // (scanning a missing path removes its row). Before, every file was rescanned on every Sync.
        state.value = SyncState(running = true, found = files.size, message = "Comparing with Android's index…")
        val known = indexedUnder(context, walkedRoots)
        val toScan = ArrayList<String>()
        for (path in files) {
            val k = known[path]
            if (k == null) {
                toScan += path
                continue
            }
            val f = File(path)
            val changed = f.lastModified() / 1000L != k.modifiedSec || (k.size > 0L && f.length() != k.size)
            if (changed) toScan += path
        }
        var removed = 0
        for ((path, k) in known) {
            if (path in seen) continue
            if (!k.audio && File(path).extension.lowercase() !in audioExt) continue
            if (!File(path).exists()) {
                toScan += path
                removed++
            }
        }

        state.value = SyncState(running = true, found = toScan.size, message = "Indexing ${toScan.size} files…")
        val done = AtomicInteger(0)
        for (batch in toScan.chunked(150)) {
            val finished = CompletableDeferred<Unit>()
            val left = AtomicInteger(batch.size)
            MediaScannerConnection.scanFile(context.applicationContext, batch.toTypedArray(), null) { _, _ ->
                val n = done.incrementAndGet()
                if (n % 25 == 0) state.value = state.value.copy(scanned = n)
                if (left.decrementAndGet() == 0) finished.complete(Unit)
            }
            withTimeoutOrNull(45_000) { finished.await() }
            state.value = state.value.copy(scanned = done.get())
        }
        val changedCount = toScan.size - removed
        val detail = when {
            toScan.isEmpty() -> ", all up to date"
            removed == 0 -> ", $changedCount new or changed"
            else -> ", $changedCount new or changed, $removed removed"
        }
        state.value = SyncState(running = false, found = files.size, scanned = done.get(), message = "Synced ${files.size} files$detail")
    }

    private class Indexed(val modifiedSec: Long, val size: Long, val audio: Boolean)

    /** 2.15.0: what MediaStore already holds under the roots: path -> (date modified, size). Empty when it cannot be read. */
    private fun indexedUnder(context: Context, roots: List<File>): Map<String, Indexed> {
        val out = HashMap<String, Indexed>()
        val prefixes = roots.map { it.absolutePath.trimEnd('/') + "/" }.distinct()
        if (prefixes.isEmpty()) return out
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        for (prefix in prefixes) {
            val like = prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            runCatching {
                context.contentResolver.query(uri, projection, "${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'", arrayOf(like), null)?.use { c ->
                    val dataCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                    val dmCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                    while (c.moveToNext()) {
                        val path = c.getString(dataCol) ?: continue
                        if (!path.startsWith(prefix)) continue // LIKE ignores case; the file system does not
                        val dm = if (c.isNull(dmCol)) -1L else c.getLong(dmCol)
                        val size = if (c.isNull(sizeCol)) 0L else c.getLong(sizeCol)
                        val audio = !c.isNull(typeCol) && c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
                        out[path] = Indexed(dm, size, audio)
                    }
                }
            }
        }
        return out
    }

    private fun walk(dir: File, out: MutableSet<String>, excluded: List<String>, androidDir: String, depth: Int) {
        if (depth > 10 || !dir.isDirectory) return
        val path = dir.absolutePath
        if (excluded.any { path == it || path.startsWith("$it/") }) return
        // 2.15.0: skip the volume's own Android folder, not any child folder named "Android" of a chosen folder.
        if (dir.name.startsWith(".") || path == androidDir) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (f in children) {
            if (f.isDirectory) {
                walk(f, out, excluded, androidDir, depth + 1)
            } else if (f.extension.lowercase() in audioExt) {
                out += f.absolutePath
            }
        }
    }
}
