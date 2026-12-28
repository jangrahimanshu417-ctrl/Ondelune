package com.ondelune.player.ui

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.ondelune.player.store.Store
import java.util.Calendar
import java.util.Locale

/**
 * v2.6.0 B4a: every backup Ondelune can see, newest first, for the Backup & restore screen, and restoring one.
 * With All files access: Internal storage/Backups/Ondelune (+ the older Documents/Backups/Ondelune) read directly.
 * Without it: this install's own files in Documents/Backups/Ondelune, through MediaStore.
 * Everything here blocks: call it off the main thread.
 */
internal object BackupList {
    private const val FALLBACK_PATH = "Documents/Backups/" + BackupFiles.APP
    /** Larger than any real backup; a bigger file is shown as damaged rather than read into memory. */
    private const val MAX_BYTES = 64L * 1024 * 1024

    class Entry(
        val name: String,
        /** Set for files read directly (All files access). */
        val file: java.io.File?,
        /** Set for files found through MediaStore. */
        val uri: Uri?,
        val size: Long,
        val modified: Long,
        /** Null when the file could not be read as an Ondelune backup (shown greyed, never restored). */
        val header: BackupCodec.Header?,
    ) {
        val savedAt: Long get() = header?.savedAt?.takeIf { it > 0L } ?: modified
        val damaged: Boolean get() = header == null
        val auto: Boolean get() = header?.kind == "auto"
        val locked: Boolean get() = header?.encrypted == true
    }

    sealed class Outcome {
        class Ok(val merged: Store.MergeResult) : Outcome()
        object NeedPassword : Outcome()
        object WrongPassword : Outcome()
        object Damaged : Outcome()
    }

    /** All backups, newest first (by the date saved inside the file, else the file's own date). */
    fun all(context: Context): List<Entry> {
        val out = ArrayList<Entry>()
        if (BackupFiles.hasDirect()) {
            for (f in BackupFiles.directFiles()) {
                val size = f.length()
                // 2.15.0: only the header of a locked backup is read for the list (see peekStream).
                val header = if (size in 1..MAX_BYTES) runCatching { f.inputStream().use { peekStream(it) } }.getOrNull() else null
                out += Entry(f.name, f, null, size, f.lastModified(), header)
            }
        } else {
            val resolver = context.contentResolver
            val col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val cols = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
            )
            runCatching {
                resolver.query(
                    col, cols,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf(BackupFiles.APP + "-backup-%", "$FALLBACK_PATH%"),
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        if (!BackupFiles.isOwn(name)) continue
                        val uri = ContentUris.withAppendedId(col, c.getLong(0))
                        val size = if (c.isNull(2)) 0L else c.getLong(2)
                        val modified = (if (c.isNull(3)) 0L else c.getLong(3)) * 1000L
                        val header = if (size in 1..MAX_BYTES) {
                            runCatching { resolver.openInputStream(uri)?.use { peekStream(it) } }.getOrNull()
                        } else {
                            null
                        }
                        out += Entry(name, null, uri, size, modified, header)
                    }
                }
            }
        }
        return out.sortedByDescending { it.savedAt }
    }

    /** Magic + length + the largest header BackupCodec accepts: all that [BackupCodec.peek] reads of a locked file. */
    private val HEAD_BYTES = BackupCodec.MAGIC.length + 4 + 64 * 1024

    /**
     * 2.15.0: the same result as BackupCodec.peek(whole file), without reading a locked backup's ciphertext.
     * A plain backup is JSON, so it is still read in full (2.5.x files need their content for the counts).
     */
    private fun peekStream(s: java.io.InputStream): BackupCodec.Header? {
        val head = s.readNBytes(HEAD_BYTES)
        if (head.size < HEAD_BYTES || BackupCodec.isEncrypted(head)) return BackupCodec.peek(head)
        return BackupCodec.peek(head + s.readBytes())
    }

    /** 2.6.0 B4c: a file the listener picked (any folder); null when it is not an Ondelune backup. */
    fun fromUri(context: Context, uri: Uri): Entry? {
        val bytes = context.contentResolver.openInputStream(uri)?.use { s ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = s.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
                if (buf.size() > MAX_BYTES) return null
            }
            buf.toByteArray()
        } ?: return null
        val header = BackupCodec.peek(bytes) ?: return null
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "backup"
        return Entry(name, null, uri, bytes.size.toLong(), 0L, header)
    }

    /** 2.6.0 B4c: opens the share sheet with a copy of [e] (from the app's cache, through its file provider). */
    fun share(context: Context, e: Entry): Boolean {
        val bytes = read(context, e) ?: return false
        val dir = java.io.File(context.cacheDir, "backups").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = java.io.File(dir, e.name.substringAfterLast('/').ifBlank { "Ondelune-backup.ondelune.json" })
        f.writeBytes(bytes)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType(if (e.locked) "application/octet-stream" else "application/json")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("", uri)
        val chooser = android.content.Intent.createChooser(send, "Share the backup").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }

    /** The newest backup that can be read (the "Latest" one), or null. */
    fun latest(list: List<Entry>): Entry? = list.firstOrNull { !it.damaged }

    fun read(context: Context, e: Entry): ByteArray? = runCatching {
        when {
            e.file != null -> e.file.readBytes()
            e.uri != null -> context.contentResolver.openInputStream(e.uri)?.use { it.readBytes() }
            else -> null
        }
    }.getOrNull()

    /** A smart restore (merged; songs not in [onPhone] left out) of [bytes]; [password] only for locked backups. */
    fun restore(bytes: ByteArray, password: CharArray?, onPhone: Set<Long>?): Outcome {
        return when (val d = BackupCodec.decode(bytes, password)) {
            is BackupCodec.Decoded.Ok -> Store.mergeImport(d.payload, onPhone)?.let { Outcome.Ok(it) } ?: Outcome.Damaged
            BackupCodec.Decoded.NeedPassword -> Outcome.NeedPassword
            BackupCodec.Decoded.WrongPassword -> Outcome.WrongPassword
            is BackupCodec.Decoded.Corrupt -> Outcome.Damaged
        }
    }

    // ---- words for the list

    /** "Today, 14:05", "Yesterday, 21:40", "Monday, 09:12", else "12 Dec 2026". */
    fun whenText(t: Long, now: Long = System.currentTimeMillis()): String {
        if (t <= 0L) return "Date unknown"
        val mid = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        // Boundaries from the calendar (not 24 h steps), so a clock change never shifts them.
        fun midnight(days: Int): Long = (mid.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, days) }.timeInMillis
        val today = midnight(0)
        val tomorrow = midnight(1)
        val yesterday = midnight(-1)
        val weekAgo = midnight(-6)
        val time = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(t))
        return when {
            t >= today && t < tomorrow -> "Today, $time"
            t >= yesterday && t < today -> "Yesterday, $time"
            t >= weekAgo && t < yesterday -> java.text.SimpleDateFormat("EEEE", Locale.getDefault()).format(java.util.Date(t)) + ", " + time
            else -> java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(java.util.Date(t))
        }
    }

    fun sizeText(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 - 512 -> "${(bytes + 512) / 1024} KB" // 2.15.0: never "1024 KB"; that rounds to "1.0 MB"
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** "4 playlists · 120 favourites · 3,210 plays" (only what the backup holds). */
    fun countsText(c: BackupCodec.Counts?): String {
        if (c == null) return ""
        fun n(k: Int, one: String, many: String) = String.format(Locale.getDefault(), "%,d", k) + " " + (if (k == 1) one else many)
        val parts = ArrayList<String>()
        if (c.playlists > 0) parts += n(c.playlists, "playlist", "playlists")
        if (c.smartLists > 0) parts += n(c.smartLists, "smart list", "smart lists")
        if (c.favourites > 0) parts += n(c.favourites, "favourite", "favourites")
        if (c.plays > 0) parts += n(c.plays, "play", "plays")
        return parts.joinToString(" · ")
    }
}
