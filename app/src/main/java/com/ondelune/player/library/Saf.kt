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
    fun relativePathOf(treeUri: Uri): String? = treeLocation(treeUri)?.second

    /**
     * 2.15.0: the tree's (storage volume, path on that volume). The volume is "primary" or the SAF volume id
     * (the card's uuid, e.g. "1234-ABCD"). The picker's "Documents" root ("home:Sub") lives in primary/Documents.
     */
    fun treeLocation(treeUri: Uri): Pair<String, String>? = runCatching {
        normalize(splitDocId(DocumentsContract.getTreeDocumentId(treeUri)))
    }.getOrNull()

    // 2.15.0: "home:Sub" is primary storage's Documents/Sub; without this the folder was stored as "Sub" and never matched.
    private fun normalize(loc: Pair<String, String>): Pair<String, String> =
        if (loc.first.equals("home", ignoreCase = true)) {
            "primary" to (if (loc.second.isEmpty()) "Documents" else "Documents/${loc.second}")
        } else {
            loc
        }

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
            val raw = splitDocId(treeId)
            val (treeVol, treeRel) = normalize(raw)
            if (!treeVol.equals(volume, ignoreCase = true)) continue
            if (treeRel.isNotEmpty() && !(track.folder == treeRel || track.folder.startsWith("$treeRel/"))) continue
            // 2.15.0: a "home:" tree names its documents relative to Documents, under its own "home" prefix.
            val docId = if (raw.first.equals("home", ignoreCase = true)) {
                if (target.startsWith("Documents/")) "${raw.first}:${target.removePrefix("Documents/")}" else continue
            } else {
                "$treeVol:$target"
            }
            val docUri = runCatching {
                DocumentsContract.buildDocumentUriUsingTree(tree, docId)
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
