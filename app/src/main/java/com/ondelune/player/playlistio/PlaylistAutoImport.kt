package com.ondelune.player.playlistio

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.ondelune.player.Prefs
import com.ondelune.player.library.Library
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Finds .m3u/.m3u8/.pls/.xspf files in the music folders (the chosen SAF folders and, through
 * MediaStore, the rest of the phone) and turns them into Ondelune playlists. Each file is tracked by
 * its path (or URI) and last-modified time, so nothing is imported twice and a changed file updates
 * its playlist in place. A playlist the user deleted is not brought back.
 */
object PlaylistAutoImport {
    private const val FILE = "playlist_auto.json"
    private const val MAX_FILES = 400
    private const val MAX_VISITS = 20_000

    private data class Found(val key: String, val uri: Uri, val name: String, val lastModified: Long, val dir: String?)

    // 2.15.0: [lib] is the library fingerprint of the last attempt, so a file that matched nothing is retried when the library changes.
    private data class Record(val lastModified: Long, val playlistId: String?, val deleted: Boolean, val lib: Long = 0L) {
        fun toJson(): JSONObject = JSONObject().put("m", lastModified).put("id", playlistId ?: "").put("del", deleted).put("lib", lib)

        companion object {
            fun from(o: JSONObject): Record = Record(o.optLong("m"), o.optString("id").ifEmpty { null }, o.optBoolean("del"), o.optLong("lib"))
        }
    }

    private val lock = Any()

    /** Returns how many new playlists were created. Safe to call often: unchanged files are skipped. */
    suspend fun run(context: Context, lib: Library): Int = withContext(Dispatchers.IO) {
        if (!Prefs.findPlaylists || lib.isEmpty) return@withContext 0
        synchronized(lock) { runCatching { runLocked(context.applicationContext, lib) }.getOrDefault(0) }
    }

    private fun runLocked(context: Context, lib: Library): Int {
        val found = LinkedHashMap<String, Found>()
        for (t in Prefs.treeUris) {
            val tree = runCatching { Uri.parse(t) }.getOrNull() ?: continue
            runCatching { walkTree(context, tree, found) }
        }
        runCatching { queryMediaStore(context, found) }
        if (found.isEmpty()) return 0

        val records = load(context)
        var matcher: PlaylistMatcher? = null
        var created = 0
        var changed = false
        val libSig = fingerprint(lib)
        // 2.15.0: records are saved even when a later file throws, so a playlist already created is never created again.
        try {
            for (f in found.values) {
                val rec = records[f.key]
                val unmatched = rec != null && !rec.deleted && rec.playlistId == null
                if (rec != null && rec.lastModified == f.lastModified && f.lastModified != 0L && !(unmatched && rec.lib != libSig)) continue
                if (rec != null && rec.deleted) {
                    records[f.key] = rec.copy(lastModified = f.lastModified)
                    changed = true
                    continue
                }
                val bytes = PlaylistIo.readBytes(context, f.uri) ?: continue
                val parsed = PlaylistParsers.parse(f.name, bytes)
                // Files Ondelune wrote itself name the playlist they came from; do not import those again.
                val ownId = Regex("#ONDELUNE:([\\w-]+)").find(String(bytes, Charsets.UTF_8))?.groupValues?.get(1)
                if (ownId != null && Store.playlist(ownId) != null && rec?.playlistId != ownId) {
                    records[f.key] = Record(f.lastModified, null, deleted = true, lib = libSig)
                    changed = true
                    continue
                }
                val m = matcher ?: PlaylistMatcher(lib).also { matcher = it }
                val report = m.match(parsed.entries, f.dir)
                val name = parsed.name?.takeIf { it.isNotBlank() } ?: f.name.substringBeforeLast('.')
                val existingId = rec?.playlistId
                if (existingId != null) {
                    val existing = Store.playlist(existingId)
                    if (existing != null) {
                        if (existing.trackIds != report.trackIds || existing.name != name) {
                            Store.savePlaylist(existing.copy(name = name, trackIds = report.trackIds))
                        }
                        records[f.key] = Record(f.lastModified, existingId, false, libSig)
                    } else {
                        records[f.key] = Record(f.lastModified, null, deleted = true, lib = libSig)
                    }
                } else if (report.trackIds.isNotEmpty()) {
                    val p = Store.createPlaylist(name, report.trackIds)
                    Prefs.importedPlaylists = Prefs.importedPlaylists + p.id
                    records[f.key] = Record(f.lastModified, p.id, false, libSig)
                    created++
                } else {
                    records[f.key] = Record(f.lastModified, null, false, libSig)
                }
                changed = true
            }
        } finally {
            if (changed) save(context, records)
        }
        return created
    }

    /** 2.15.0: changes when songs are added, removed or replaced (order-independent). */
    private fun fingerprint(lib: Library): Long {
        var h = lib.tracks.size.toLong()
        for (t in lib.tracks) h += t.id * -7046029254386353131L + (t.id ushr 29)
        return h
    }

    private fun isPlaylistName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in PlaylistParsers.AUTO_EXTENSIONS

    private fun walkTree(context: Context, tree: Uri, out: MutableMap<String, Found>) {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val stack = ArrayList<Pair<String, Int>>()
        stack.add(rootId to 0)
        var visits = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (stack.isNotEmpty() && visits < MAX_VISITS && out.size < MAX_FILES) {
            val (docId, depth) = stack.removeAt(stack.size - 1)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cursor = runCatching { context.contentResolver.query(children, projection, null, null, null) }.getOrNull() ?: continue
            cursor.use { c ->
                while (c.moveToNext()) {
                    visits++
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: ""
                    val mime = c.getString(2) ?: ""
                    val modified = if (c.isNull(3)) 0L else c.getLong(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 8 && !name.startsWith(".")) stack.add(id to depth + 1)
                    } else if (isPlaylistName(name)) {
                        val path = PlaylistIo.docIdToPath(id)
                        val key = path?.lowercase() ?: "${tree}#$id"
                        if (!out.containsKey(key)) {
                            out[key] = Found(key, DocumentsContract.buildDocumentUriUsingTree(tree, id), name, modified, path?.substringBeforeLast('/', "")?.ifEmpty { null })
                        }
                    }
                }
            }
        }
    }

    private fun queryMediaStore(context: Context, out: MutableMap<String, Found>) {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
        )
        val nameCol = MediaStore.Files.FileColumns.DISPLAY_NAME
        val selection = "($nameCol LIKE ? OR $nameCol LIKE ? OR $nameCol LIKE ? OR $nameCol LIKE ?)"
        val args = arrayOf("%.m3u", "%.m3u8", "%.pls", "%.xspf")
        val chosen = Prefs.chosenFolders.map { it.trim('/') }.filter { it.isNotEmpty() }
        val excluded = Prefs.excludedFolders.map { it.trim('/') }.filter { it.isNotEmpty() }
        val foldersOnly = Prefs.sourceMode == "folders" && chosen.isNotEmpty()
        context.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
            while (c.moveToNext() && out.size < MAX_FILES) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                if (!isPlaylistName(name)) continue
                val data = if (c.isNull(2)) null else c.getString(2)
                val modified = if (c.isNull(3)) 0L else c.getLong(3) * 1000L
                val rel = (if (c.isNull(4)) "" else c.getString(4) ?: "").trim('/')
                if (foldersOnly && chosen.none { rel == it || rel.startsWith("$it/") }) continue
                if (excluded.any { rel == it || rel.startsWith("$it/") }) continue
                val key = data?.lowercase() ?: "media:$id"
                if (out.containsKey(key)) continue
                out[key] = Found(key, ContentUris.withAppendedId(collection, id), name, modified, data?.substringBeforeLast('/', "")?.ifEmpty { null })
            }
        }
    }

    /** Ids of the playlists made from files found in the music folders (the wall's "Imported" section). */
    fun importedIds(context: Context): Set<String> = synchronized(lock) {
        runCatching {
            load(context.applicationContext).values.mapNotNull { if (it.deleted) null else it.playlistId }.toSet()
        }.getOrDefault(emptySet())
    }

    /**
     * 2.16.0: merges a backup's import records ([json]: its "playlistAuto" object) into this phone's, under the same
     * lock as a scan, after the backup's playlists were restored. A record this phone lacks is added when it says
     * "deleted" or points at a playlist that exists now. When this phone already imported the same file (same path
     * key, or a unique same file name with a same-named playlist) into its own new playlist while the backup's
     * playlist for it was restored too, the restored one is kept, the phone's copy removed and the record re-linked,
     * so the file never shows twice. The phone's own other records are kept as they are.
     */
    fun mergeRestored(context: Context, json: String) {
        val app = context.applicationContext
        synchronized(lock) {
            runCatching {
                val bk = JSONObject(json)
                val records = load(app)
                val imported = Prefs.importedPlaylists
                var changed = false
                val relinked = HashSet<String>()
                fun fileName(key: String): String = key.substringAfterLast('#').substringAfterLast('/').substringAfterLast(':')
                // The phone's own auto-created live playlist for a file: the only copy that may be dropped as a duplicate.
                fun ownLive(r: Record?): String? {
                    if (r == null || r.deleted) return null
                    val id = r.playlistId ?: return null
                    return if (id in imported && Store.playlist(id) != null) id else null
                }
                val keys = bk.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val b = bk.optJSONObject(k)?.let { Record.from(it) } ?: continue
                    val bLive = b.playlistId?.takeIf { !b.deleted && Store.playlist(it) != null }
                    var localKey: String? = if (records.containsKey(k)) k else null
                    if (localKey == null && bLive != null) {
                        val bName = Store.playlist(bLive)?.name
                        val n = fileName(k)
                        val same = records.keys.filter { lk ->
                            n.isNotEmpty() && lk !in relinked && fileName(lk).equals(n, ignoreCase = true) && !bk.has(lk) &&
                                ownLive(records[lk])?.let { Store.playlist(it)?.name == bName } == true
                        }
                        if (same.size == 1) localKey = same[0]
                    }
                    if (localKey == null) {
                        if (b.deleted || bLive != null) {
                            records[k] = b
                            changed = true
                        }
                        continue
                    }
                    val here = records[localKey] ?: continue
                    if (localKey in relinked || here.deleted || bLive == null || here.playlistId == bLive) continue
                    val dup = ownLive(here)
                    if (dup != null) {
                        Store.deletePlaylist(dup)
                        Prefs.importedPlaylists = Prefs.importedPlaylists - dup
                    } else if (here.playlistId != null && Store.playlist(here.playlistId) != null) {
                        continue // the phone's playlist was not made by a scan: leave both as they are
                    }
                    if (bLive !in Prefs.importedPlaylists) Prefs.importedPlaylists = Prefs.importedPlaylists + bLive
                    // The backup's file time: an unchanged file is not re-read; a file changed since the backup
                    // updates the restored playlist in place at the next scan.
                    records[localKey] = Record(b.lastModified, bLive, false, here.lib)
                    relinked += localKey
                    changed = true
                }
                if (changed) save(app, records)
            }
        }
    }

    private fun load(context: Context): HashMap<String, Record> {
        val map = HashMap<String, Record>()
        runCatching {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return map
            val o = JSONObject(f.readText())
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                o.optJSONObject(k)?.let { map[k] = Record.from(it) }
            }
        }
        return map
    }

    private fun save(context: Context, records: Map<String, Record>) {
        runCatching {
            val o = JSONObject()
            records.forEach { (k, v) -> o.put(k, v.toJson()) }
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            val target = File(context.filesDir, FILE)
            if (!tmp.renameTo(target)) {
                target.writeText(o.toString())
                tmp.delete()
            }
        }
    }
}
