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
            (d.listFiles { f -> f.isFile && isOwn(f.name) && f.length() > 0L } ?: emptyArray()).toList()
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
        // v2.6.0: saves go only to Internal storage/Backups (direct) or the Documents fallback.
        return if (hasDirect()) DIRECT_LABEL else FALLBACK_PATH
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

    /** v2.6.0: how a save treats the backups already there. */
    enum class SaveMode { NEW, REPLACE_LATEST, AUTO }

    /** A verified backup on disk: [where] for the listener, [name] its file name. */
    class Saved(val where: String, val name: String, val path: String? = null)

    /** Copies kept in the folder; the newest (just verified) is never deleted. */
    const val KEEP = 5

    private const val EXT_ENC = ".ondelune.enc"
    private const val AUTO_TAG = "-auto"

    /** Ondelune's own backup files (and only those): never a .part, never someone else's file. */
    fun isOwn(name: String): Boolean =
        name.startsWith(PREFIX) && (name.endsWith(EXT) || name.endsWith(EXT_ENC)) && !name.endsWith(".part")

    private fun isAuto(name: String): Boolean = Regex("-auto(-\\d+)?$").containsMatchIn(name.removeSuffix(EXT).removeSuffix(EXT_ENC))

    fun fileName(auto: Boolean = false, encrypted: Boolean = false): String {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.US).format(java.util.Date())
        return PREFIX + day + (if (auto) AUTO_TAG else "") + (if (encrypted) EXT_ENC else EXT)
    }

    /** 2.5.x callers: a new plain backup of [text]; returns the folder shown to the listener. */
    fun save(context: Context, text: String): String =
        save(context, org.json.JSONObject(text), SaveMode.NEW, null).where

    /**
     * v2.6.0 B1: writes [payload] as a backup, safely. The bytes go to a hidden .part file, are flushed and synced,
     * read back and decoded (with [password] when set) and their counts compared with what was saved; only then is the
     * file renamed into place. A file that fails is deleted and the old backups stay untouched. After a good save:
     * REPLACE_LATEST removes the backup that was newest before it; AUTO keeps the newest [KEEP] of this install's own
     * automatic saves ([ownAutos], newest first); manual saves keep the newest [KEEP] of the rest (2.16.0).
     * Throws when nothing could be saved. Call off the main thread.
     */
    fun save(context: Context, payload: org.json.JSONObject, mode: SaveMode, password: CharArray?, ownAutos: List<String> = emptyList()): Saved {
        val encrypted = password != null && password.isNotEmpty()
        val kind = if (mode == SaveMode.AUTO) "auto" else "manual"
        val bytes = BackupCodec.encode(payload, kind, password)
        val expected = BackupCodec.counts(payload)
        if (hasDirect()) {
            val before = directFiles()
            val made = runCatching {
                writeVerified(directDir(), fileName(mode == SaveMode.AUTO, encrypted), bytes, password, expected)
            }.getOrNull()
            if (made != null) {
                prune(context, made, mode, before, ownAutos)
                scan(context, made)
                return Saved(DIRECT_LABEL, made.name, made.absolutePath)
            }
        }
        val name = fileName(mode == SaveMode.AUTO, encrypted)
        saveFallback(context, name, bytes, password, expected)
        // Without All files access, MediaStore shows (and lets us delete) only this install's own files; with it, it
        // would show every install's, so then nothing is removed here.
        // 2.16.0: manual saves are trimmed to the newest [KEEP] here too (before, only the direct path did it).
        if (!hasDirect()) runCatching { pruneFallback(context, name, auto = mode == SaveMode.AUTO) }
        return Saved(FALLBACK_PATH, name)
    }

    private fun writeVerified(dir: java.io.File, wanted: String, bytes: ByteArray, password: CharArray?, expected: BackupCodec.Counts): java.io.File {
        if (!dir.isDirectory && !dir.mkdirs()) error("No folder")
        var f = java.io.File(dir, wanted)
        var n = 2
        while (f.exists()) {
            // Two saves in the same second: keep both.
            f = java.io.File(dir, wanted.replaceFirst(PREFIX, "").let { PREFIX + it.substringBefore('.') + "-" + n + "." + it.substringAfter('.') })
            n++
        }
        val tmp = java.io.File(dir, "." + f.name + ".part")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (tmp.length() != bytes.size.toLong()) error("Short write")
            if (!BackupCodec.verify(tmp.readBytes(), password, expected)) error("Did not verify")
            if (!tmp.renameTo(f)) error("Not renamed")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        return f
    }

    /**
     * After [made] verified: the mode's replacement, then the newest [KEEP]. Never touches [made].
     * AUTO removes only this install's own automatic files ([ownAutos]) beyond the newest [KEEP] (with [made]), never a
     * manual backup and never an automatic one left by an earlier install. Manual saves trim everything else
     * (this install's automatic saves excluded, so daily saves never push the listener's own backups out).
     */
    private fun prune(context: Context, made: java.io.File, mode: SaveMode, before: List<java.io.File>, ownAutos: List<String>) {
        val gone = ArrayList<java.io.File>()
        when (mode) {
            SaveMode.REPLACE_LATEST -> before.firstOrNull()?.let { gone += it }
            SaveMode.AUTO -> {
                val stale = ownAutos.filter { it != made.absolutePath }.drop(KEEP - 1).toHashSet()
                before.filter { it.absolutePath in stale && isAuto(it.name) }.forEach { gone += it }
            }
            SaveMode.NEW -> Unit
        }
        for (f in gone) if (f.absolutePath != made.absolutePath && isOwn(f.name)) runCatching { f.delete() }
        if (mode == SaveMode.AUTO) {
            if (gone.isNotEmpty()) scan(context, *gone.toTypedArray())
            return
        }
        val autos = runCatching { AutoBackup.ownAutoPaths(context) }.getOrDefault(emptyList()).toHashSet()
        val all = directFiles().filter { it.absolutePath !in autos }
        all.drop(KEEP).forEach { f ->
            if (f.absolutePath != made.absolutePath && isOwn(f.name)) runCatching { if (f.delete()) gone += f }
        }
        if (gone.isNotEmpty()) scan(context, *gone.toTypedArray())
    }

    private fun scan(context: Context, vararg files: java.io.File) {
        runCatching { android.media.MediaScannerConnection.scanFile(context, files.map { it.absolutePath }.toTypedArray(), null, null) }
    }

    /** The newest plain backup's text (password-protected ones are read through the backups list). */
    fun latest(context: Context): String? {
        for (f in directFiles()) {
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
            if (BackupCodec.isEncrypted(bytes)) continue
            val text = String(bytes, Charsets.UTF_8)
            if (text.isNotBlank()) return text
        }
        // New saves never go to the 2.5.2 picked folder any more, so it is only the last resort.
        runCatching { latestFallback(context) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        val t = tree(context) ?: return null
        return runCatching { latestInTree(context, t) }.getOrNull()?.takeIf { it.isNotBlank() }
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

    private fun saveFallback(context: Context, name: String, bytes: ByteArray, password: CharArray?, expected: BackupCodec.Counts) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (BackupCodec.isEncrypted(bytes)) "application/octet-stream" else MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FALLBACK_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: error("No storage")
        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes); it.flush() } ?: error("Not writable")
            val back = resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Not readable")
            if (back.size != bytes.size || !BackupCodec.verify(back, password, expected)) error("Did not verify")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /**
     * After a verified save to the fallback folder: only the newest [KEEP] of its kind stay (automatic or manual, only
     * this install's own files, never [keep]). 2.16.0: automatic saves keep 5 too, and manual saves are trimmed here.
     */
    private fun pruneFallback(context: Context, keep: String, auto: Boolean) {
        val resolver = context.contentResolver
        val col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val mine = ArrayList<Long>()
        resolver.query(
            col,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$PREFIX%", "$FALLBACK_PATH%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name != keep && isOwn(name) && isAuto(name) == auto) mine += c.getLong(0)
            }
        }
        // [keep] is the newest of its kind, so KEEP - 1 others stay beside it.
        val old = mine.drop(KEEP - 1)
        // Files another install made cannot be deleted without asking; they are simply left.
        for (id in old) runCatching { resolver.delete(android.content.ContentUris.withAppendedId(col, id), null, null) }
    }

    private fun latestFallback(context: Context): String? {
        val resolver = context.contentResolver
        val col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val id = resolver.query(
            col,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$PREFIX%$EXT", "$FALLBACK_PATH%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return null
        val uri = android.content.ContentUris.withAppendedId(col, id)
        return resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
