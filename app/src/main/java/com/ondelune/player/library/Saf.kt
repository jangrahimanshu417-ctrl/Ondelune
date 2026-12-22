package com.ondelune.player.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.ondelune.player.Prefs

/** Reads files the system folder picker granted us, by building document ids from relative paths. */
object Saf {

    /** "primary:Music/Lossless" -> ("primary", "Music/Lossless"). */
    fun splitDocId(docId: String): Pair<String, String> {
        val volume = docId.substringBefore(':', "primary")
        val rel = docId.substringAfter(':', "").trim('/')
        return volume to rel
    }

    /** Converts a tree URI from ACTION_OPEN_DOCUMENT_TREE to a MediaStore-style relative path. */
    fun relativePathOf(treeUri: Uri): String? = runCatching {
        splitDocId(DocumentsContract.getTreeDocumentId(treeUri)).second
    }.getOrNull()

    private fun safVolume(mediaVolume: String?): String {
        val v = mediaVolume ?: return "primary"
        return if (v == "external_primary" || v == "external") "primary" else v
    }

    fun readSibling(context: Context, track: Track, fileName: String, maxBytes: Int = 4 * 1024 * 1024): ByteArray? {
        // 2.6.0 F1: with All files access, the file beside the song is read straight from its folder (no grant needed).
        if (runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)) {
            val dir = track.path?.let { java.io.File(it).parentFile }
            if (dir != null && !fileName.contains('/')) {
                val f = java.io.File(dir, fileName)
                val bytes = runCatching { if (f.isFile && f.length() <= maxBytes) f.readBytes() else null }.getOrNull()
                if (bytes != null) return bytes
            }
        }
        val trees = Prefs.treeUris
        if (trees.isEmpty()) return null
        val volume = safVolume(track.volume)
        val target = if (track.folder.isEmpty()) fileName else "${track.folder}/$fileName"
        for (t in trees) {
            val tree = runCatching { Uri.parse(t) }.getOrNull() ?: continue
            val treeId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
            val (treeVol, treeRel) = splitDocId(treeId)
            if (!treeVol.equals(volume, ignoreCase = true)) continue
            if (treeRel.isNotEmpty() && !(track.folder == treeRel || track.folder.startsWith("$treeRel/"))) continue
            val docUri = runCatching {
                DocumentsContract.buildDocumentUriUsingTree(tree, "$treeVol:$target")
            }.getOrNull() ?: continue
            val bytes = runCatching {
                context.contentResolver.openInputStream(docUri)?.use { input ->
                    val data = input.readBytes()
                    if (data.size > maxBytes) null else data
                }
            }.getOrNull()
            if (bytes != null) return bytes
        }
        return null
    }
}
