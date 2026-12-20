package com.ondelune.player.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.ondelune.player.Prefs

/**
 * v2.5.2: where backups live. One shared place for all of the listener's apps: a "Backups" folder at the top of the
 * phone's storage, chosen once with the system folder picker (Android lets an app write there only through a folder
 * the user grants), each app in its own subfolder: Backups/Ondelune/Ondelune-backup-<date>.ondelune.json.
 * Until a folder is chosen (or if its permission is gone, e.g. after a reinstall) backups go to
 * Documents/Backups/Ondelune, which needs no permission.
 */
object BackupFiles {
    const val APP = "Ondelune"
    private const val PREFIX = "$APP-backup-"
    private const val EXT = ".ondelune.json"
    private const val MIME = "application/json"
    private const val FALLBACK_PATH = "Documents/Backups/$APP"
    private const val EXTERNAL = "com.android.externalstorage.documents"

    // ---- v2.5.3: Internal storage/Backups/<app>, written directly once the listener allows "All files access"

    const val DIRECT_LABEL = "Internal storage/Backups/$APP"

    /** True once the listener allowed Ondelune to manage the phone's files (Settings > All files access). */
    fun hasDirect(): Boolean = runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)

    private fun directDir(): java.io.File = java.io.File(android.os.Environment.getExternalStorageDirectory(), "Backups/$APP")

    /** Opens Ondelune's own "All files access" page (falls back to the list of all apps). */
    fun askDirect(context: Context) {
        val pkg = Uri.parse("package:" + context.packageName)
        val ok = runCatching {
            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!ok) runCatching {
            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** The backups in Internal storage/Backups/<app>, newest first. */
    fun directFiles(): List<java.io.File> {
        if (!hasDirect()) return emptyList()
        // Also the earlier quick saves (Documents/Backups/<app>), so nothing made before the access was allowed is lost.
        val dirs = listOf(directDir(), java.io.File(android.os.Environment.getExternalStorageDirectory(), FALLBACK_PATH))
        val files = dirs.flatMap { d ->
            (d.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(".json") && f.length() > 0L } ?: emptyArray()).toList()
        }
        return files.sortedByDescending { it.lastModified() }
    }

    fun readFile(f: java.io.File): String = f.readText(Charsets.UTF_8)

    /** The chosen shared folder, only while this install still holds write access to it. */
    fun tree(context: Context): Uri? {
        val raw = runCatching { Prefs.backupTree }.getOrDefault("")
        if (raw.isBlank()) return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val held = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission && it.isReadPermission }
        return if (held) uri else null
    }

    /** Keeps the folder the listener picked (permission persisted across restarts). */
    fun setTree(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        Prefs.backupTree = uri.toString()
    }

    /** Where backups go now, for the settings line. */
    fun label(context: Context): String {
        if (hasDirect()) return DIRECT_LABEL
        val t = tree(context) ?: return FALLBACK_PATH
        val id = runCatching { DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return "your Backups folder/$APP"
        val path = id.substringAfter(':', id).trim('/')
        return (if (path.isEmpty()) APP else "$path/$APP")
    }

    /** Where the folder picker starts: the top of this profile's own storage (so it never opens on the Work tab). */
    fun storageRoot(): Uri = DocumentsContract.buildDocumentUri(EXTERNAL, "primary:Backups")

    /** Where the file pickers start: this app's backup folder. */
    fun pickerStart(context: Context): Uri = runCatching {
        // Worked out, not looked up (this runs on the main thread): the subfolder's id is "<folder id>/Ondelune".
        val t = tree(context)
        if (t != null && t.authority == EXTERNAL) {
            DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t) + "/" + APP)
        } else {
            null
        }
    }.getOrNull() ?: DocumentsContract.buildDocumentUri(EXTERNAL, "primary:$FALLBACK_PATH")

    fun fileName(): String {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.US).format(java.util.Date())
        return "$PREFIX$day$EXT"
    }

    /** Writes [text] as a new backup; returns the folder shown to the listener. */
    fun save(context: Context, text: String): String {
        if (hasDirect()) {
            val ok = runCatching {
                val dir = directDir()
                if (!dir.isDirectory && !dir.mkdirs()) error("No folder")
                val f = java.io.File(dir, fileName())
                val tmp = java.io.File(dir, f.name + ".part")
                tmp.writeText(text, Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    tmp.delete()
                    error("Not renamed")
                }
            }.isSuccess
            if (ok) return DIRECT_LABEL
        }
        val t = tree(context)
        if (t != null) {
            var file: Uri? = null
            val ok = runCatching {
                val dir = appDir(context, t, create = true) ?: error("No folder")
                file = DocumentsContract.createDocument(context.contentResolver, dir, MIME, fileName()) ?: error("No file")
                context.contentResolver.openOutputStream(file!!, "wt")?.use { it.write(text.toByteArray()) } ?: error("Not writable")
            }.isSuccess
            if (ok) return label(context)
            // A half-written file would hide the good copy from "Restore latest backup".
            file?.let { f -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, f) } }
        }
        saveFallback(context, text)
        return FALLBACK_PATH
    }

    /** The newest backup's text: from the shared folder (any install's), else this install's Documents copy. */
    fun latest(context: Context): String? {
        directFiles().firstOrNull()?.let { f -> runCatching { readFile(f) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it } }
        val t = tree(context)
        if (t != null) {
            runCatching { latestInTree(context, t) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return runCatching { latestFallback(context) }.getOrNull()
    }

    // ---- the shared folder (document tree)

    private fun appDir(context: Context, tree: Uri, create: Boolean): Uri? {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        findChild(context, tree, rootId, APP, dir = true)?.let { return DocumentsContract.buildDocumentUriUsingTree(tree, it) }
        if (!create) return null
        return DocumentsContract.createDocument(context.contentResolver, root, DocumentsContract.Document.MIME_TYPE_DIR, APP)
    }

    private fun findChild(context: Context, tree: Uri, parentId: String, name: String, dir: Boolean): String? {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        context.contentResolver.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                if (c.getString(1) == name && isDir == dir) return c.getString(0)
            }
        }
        return null
    }

    private fun latestInTree(context: Context, tree: Uri): String? {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val dirId = findChild(context, tree, rootId, APP, dir = true) ?: return null
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        var best: String? = null
        var bestTime = Long.MIN_VALUE
        context.contentResolver.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!name.startsWith(PREFIX) || !name.endsWith(".json")) continue
                val time = if (c.isNull(2)) 0L else c.getLong(2)
                if (best == null || time > bestTime) {
                    best = c.getString(0)
                    bestTime = time
                }
            }
        }
        val id = best ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    // ---- the no-permission fallback (Documents/Backups/<app>, this install's own files)

    private fun saveFallback(context: Context, text: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName())
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FALLBACK_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: error("No storage")
        try {
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("Not writable")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun latestFallback(context: Context): String? {
        val resolver = context.contentResolver
        val col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val id = resolver.query(
            col,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$PREFIX%", "$FALLBACK_PATH%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return null
        val uri = android.content.ContentUris.withAppendedId(col, id)
        return resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
