package com.ondelune.player.playlistio

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.ondelune.player.library.Library
import com.ondelune.player.library.Track
import com.ondelune.player.store.Playlist
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A playlist file that was read and matched, waiting for the user's Keep or Discard. */
data class ImportCandidate(
    val key: String,
    val name: String,
    val total: Int,
    val trackIds: List<Long>,
    val missing: List<PlaylistEntry>,
    val note: String?,
)

/** Reading playlist files from the system picker, and writing M3U8 files. */
object PlaylistIo {
    const val MAX_BYTES = 8 * 1024 * 1024

    /** MIME types offered to the system picker; the last one keeps files with odd types selectable. */
    val IMPORT_MIME_TYPES = arrayOf(
        "audio/x-mpegurl", "audio/mpegurl", "application/x-mpegurl", "application/vnd.apple.mpegurl",
        "audio/x-scpls", "audio/scpls", "application/pls+xml",
        "application/xspf+xml",
        "text/csv", "text/comma-separated-values", "application/csv", "text/plain",
        "*/*",
    )

    /** Reads, parses and matches the chosen files. Never throws; unreadable files are reported as such. */
    suspend fun readCandidates(context: Context, uris: List<Uri>, lib: Library): List<ImportCandidate> = withContext(Dispatchers.IO) {
        val matcher = PlaylistMatcher(lib)
        uris.mapIndexed { i, uri ->
            val fileName = runCatching { displayName(context, uri) }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Playlist"
            val bytes = readBytes(context, uri)
            if (bytes == null) {
                ImportCandidate("$i:$uri", fileName.substringBeforeLast('.'), 0, emptyList(), emptyList(), "This file could not be opened")
            } else {
                val parsed = PlaylistParsers.parse(fileName, bytes)
                val baseDir = runCatching { absolutePathOf(context, uri) }.getOrNull()?.substringBeforeLast('/', "")?.ifEmpty { null }
                val report = matcher.match(parsed.entries, baseDir)
                ImportCandidate(
                    key = "$i:$uri",
                    name = parsed.name?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast('.').ifBlank { "Imported playlist" },
                    total = report.total,
                    trackIds = report.trackIds,
                    missing = report.missing,
                    note = parsed.note ?: if (report.total == 0) "No songs found in this file" else null,
                )
            }
        }
    }

    fun keep(c: ImportCandidate): Playlist = Store.createPlaylist(c.name, c.trackIds).also {
        com.ondelune.player.Prefs.importedPlaylists = com.ondelune.player.Prefs.importedPlaylists + it.id
    }

    fun displayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getString(0)
        }
        return null
    }

    fun readBytes(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) return@runCatching null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** "primary:Music/Lists/a.m3u" -> "/storage/emulated/0/Music/Lists/a.m3u"; "1A2B-3C4D:x" -> "/storage/1A2B-3C4D/x". */
    fun docIdToPath(docId: String): String? {
        if (docId.startsWith("raw:")) return docId.removePrefix("raw:")
        val colon = docId.indexOf(':')
        if (colon <= 0) return null
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trim('/')
        val root = when {
            volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
            Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$").matches(volume) -> "/storage/$volume"
            else -> return null
        }
        return if (rel.isEmpty()) root else "$root/$rel"
    }

    /** The real file path behind a picker URI, when Android lets us know it. */
    fun absolutePathOf(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        val authority = uri.authority ?: return null
        if (authority == "com.android.externalstorage.documents") {
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
                ?: return null
            return docIdToPath(id)
        }
        if (authority == "com.android.providers.downloads.documents") {
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            if (id.startsWith("raw:")) return id.removePrefix("raw:")
            return null
        }
        if (authority == MediaStore.AUTHORITY) {
            return runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                }
            }.getOrNull()
        }
        return null
    }

    /** The folder an OpenDocumentTree URI points at, as an absolute path, when known. */
    fun treePath(treeUri: Uri): String? = runCatching { docIdToPath(DocumentsContract.getTreeDocumentId(treeUri)) }.getOrNull()

    /** The best location line for a track: relative to the export folder, else absolute, else the content URI. */
    fun bestPath(t: Track, exportDir: String?): String {
        val path = t.path
        if (path != null && path.startsWith("/")) {
            if (exportDir != null && sameRoot(path, exportDir)) {
                val rel = runCatching { File(path).relativeTo(File(exportDir)).invariantSeparatorsPath }.getOrNull()
                if (!rel.isNullOrEmpty()) return rel
            }
            return path
        }
        return t.uri.toString()
    }

    private fun sameRoot(a: String, b: String): Boolean {
        fun root(p: String): String {
            val m = Regex("^(/storage/emulated/\\d+|/storage/[^/]+|/sdcard)").find(p)
            return m?.value ?: "/"
        }
        return root(a) == root(b)
    }

    fun exportText(p: Playlist, lib: Library, exportDir: String?): String {
        val sb = StringBuilder("#EXTM3U\n")
        sb.append("#PLAYLIST:").append(p.name.replace('\n', ' ')).append('\n')
        sb.append("#ONDELUNE:").append(p.id).append('\n')
        for (id in p.trackIds) {
            val t = lib.byId[id] ?: continue
            val secs = if (t.durationMs > 0) t.durationMs / 1000 else -1
            sb.append("#EXTINF:").append(secs).append(',').append(t.artist.replace('\n', ' ')).append(" - ").append(t.title.replace('\n', ' ')).append('\n')
            sb.append(bestPath(t, exportDir)).append('\n')
        }
        return sb.toString()
    }

    fun safeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(80).ifBlank { "playlist" }

    /** Writes one playlist to a document the user created with the system picker. */
    suspend fun exportOne(context: Context, uri: Uri, playlist: Playlist, lib: Library): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val dir = absolutePathOf(context, uri)?.substringBeforeLast('/', "")?.ifEmpty { null }
            val text = exportText(playlist, lib, dir)
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("no stream")
            fixExtension(context, uri)
            true
        }.getOrDefault(false)
    }

    /** Some providers append ".m3u" to a name that already ends in ".m3u8"; put it right. */
    private fun fixExtension(context: Context, uri: Uri) {
        runCatching {
            val name = displayName(context, uri) ?: return
            if (name.endsWith(".m3u8.m3u", ignoreCase = true)) {
                DocumentsContract.renameDocument(context.contentResolver, uri, name.dropLast(4))
            }
        }
    }

    /** Writes every playlist as "<name>.m3u8" into a folder chosen with OpenDocumentTree; returns how many. */
    suspend fun exportAll(context: Context, treeUri: Uri, lib: Library): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return@withContext 0
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
        val dir = docIdToPath(treeId)
        val existing = HashMap<String, String>()
        runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    existing[name.lowercase()] = id
                }
            }
        }
        var count = 0
        val used = HashSet<String>()
        for (p in Store.playlists()) {
            var file = safeFileName(p.name) + ".m3u8"
            var n = 2
            while (!used.add(file.lowercase())) {
                file = safeFileName(p.name) + " ($n).m3u8"
                n++
            }
            val ok = runCatching {
                val docId = existing[file.lowercase()]
                val target = if (docId != null) {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                } else {
                    DocumentsContract.createDocument(resolver, parent, "application/octet-stream", file)
                } ?: error("could not create $file")
                resolver.openOutputStream(target, "wt")?.use { it.write(exportText(p, lib, dir).toByteArray(Charsets.UTF_8)) } ?: error("no stream")
                fixExtension(context, target)
                true
            }.getOrDefault(false)
            if (ok) count++
        }
        count
    }
}
