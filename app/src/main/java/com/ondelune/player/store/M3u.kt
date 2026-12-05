package com.ondelune.player.store

import com.ondelune.player.library.Library
import com.ondelune.player.library.normalize

/** M3U and M3U8 import and export. Paths are absolute where Android knows them. */
object M3u {
    fun export(p: Playlist, lib: Library): String {
        val sb = StringBuilder("#EXTM3U\n")
        sb.append("#PLAYLIST:").append(p.name).append('\n')
        for (id in p.trackIds) {
            val t = lib.byId[id] ?: continue
            sb.append("#EXTINF:").append(t.durationMs / 1000).append(',').append(t.artist).append(" - ").append(t.title).append('\n')
            sb.append(t.path ?: if (t.folder.isEmpty()) t.fileName else "${t.folder}/${t.fileName}").append('\n')
        }
        return sb.toString()
    }

    /** Returns the matched track ids, in order, and the playlist name if the file names one. */
    fun import(text: String, lib: Library): Pair<String?, List<Long>> {
        val byPath = HashMap<String, Long>()
        val byName = HashMap<String, Long>()
        val byRel = HashMap<String, Long>()
        val byTitle = HashMap<String, Long>()
        for (t in lib.tracks) {
            t.path?.let { byPath[it.lowercase()] = t.id }
            byName.putIfAbsent(t.fileName.lowercase(), t.id)
            byRel[(if (t.folder.isEmpty()) t.fileName else "${t.folder}/${t.fileName}").lowercase()] = t.id
            byTitle.putIfAbsent(normalize("${t.artist} - ${t.title}"), t.id)
        }
        var name: String? = null
        var pendingTitle: String? = null
        val out = ArrayList<Long>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            if (line.startsWith("#PLAYLIST:")) {
                name = line.substringAfter(':').trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#EXTINF:")) {
                pendingTitle = line.substringAfter(',', "").trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#")) continue
            val path = line.replace('\\', '/').removePrefix("file://")
            val lower = path.lowercase()
            val id = byPath[lower]
                ?: byRel.entries.firstOrNull { lower.endsWith(it.key) }?.value
                ?: byName[lower.substringAfterLast('/')]
                ?: pendingTitle?.let { byTitle[normalize(it)] }
            if (id != null && id !in out) out += id
            pendingTitle = null
        }
        return name to out
    }
}
