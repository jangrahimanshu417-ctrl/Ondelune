package com.ondelune.player.skin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class SkinInfo(
    val id: String,
    val name: String,
    val tagline: String,
    val swatch: List<Color>,
    /** 2.6.0: a Signature room (the gold badge, listed with the Signature rooms); set by the room list's "signature". */
    val signature: Boolean = false,
)

data class DownloadState(
    val progress: Float = 0f,
    val running: Boolean = false,
    val error: String? = null,
)

/** Built-in and downloadable skin packs: loading, downloading, verifying and deleting. */
object SkinStore {
    /** Downloadable packs live in the public repository's skins/ folder on the main branch. */
    const val BASE_URL = "https://raw.githubusercontent.com/jangrahimanshu417-ctrl/Ondelune/main/skins/"
    const val BUILT_IN = "midnight"
    /** Used when index.json cannot be read. Only [REQUIRED_FILES] must exist; the rest are optional art. */
    val DEFAULT_FILES = listOf(
        "skin.json", "plate_unfolded.webp",
        "lower_gallery.webp", "lower_drawer.webp", "lower_carousel.webp", "lower_shelf.webp", "lower_glass.webp",
        "portrait_full.webp", "portrait_close.webp", "portrait_table.webp", "portrait_minimal.webp",
        "vol_sprite.png", "vol_sprite_portrait.png", "preview.webp",
        "night_unfolded.webp", "night_full.webp", "night_close.webp", "night_table.webp",
        // v0.8: the browse plates (an empty crate, an empty wall); optional.
        BrowseSpec.CRATE_PHONE, BrowseSpec.CRATE_UNFOLDED, BrowseSpec.WALL_PHONE, BrowseSpec.WALL_UNFOLDED,
        // v0.9 A: the Lounge view and its night; optional (a 404 is skipped, the view then plays as "full").
        "portrait_lounge.webp", "night_lounge.webp",
    )
    private val REQUIRED_FILES = setOf("skin.json", "plate_unfolded.webp")

    /** Skins that were retired; never listed, downloaded or loaded again (v0.4: Walnut). */
    val RETIRED: Set<String> = setOf("walnut", "dj")

    /**
     * Rooms taken out of the picker: never listed, offered or refreshed, their downloaded files are removed
     * in [migrate], and a saved choice moves to Midnight (see Prefs). The repository keeps them.
     * 2.0.1: every Classic room is back; only The Bund (2.0) is withdrawn.
     */
    val HIDDEN: Set<String> = setOf("shanghai")

    /** 2.0: picker order (Signature first). Rooms not listed keep index order after these. */
    private val ORDER: List<String> =
        listOf("taj", "riviera", "midnight", "gramophone", "salon", "modern", "studio", "kissa", "study", "noir")

    private val builtInCatalog: List<SkinInfo> = listOf(
        SkinInfo("midnight", "Midnight", "Glass, gold and navy velvet", listOf(Color(0xFF08122C), Color(0xFFC9A35B), Color(0xFFFFB35C))),
        SkinInfo("modern", "Modern Audiophile", "Acrylic, chrome and calm", listOf(Color(0xFF1B1D22), Color(0xFFC9CED6), Color(0xFF8FB8FF))),
        SkinInfo("studio", "Studio", "Brushed steel, faders and quiet focus", listOf(Color(0xFF0E0F11), Color(0xFFD9B27A), Color(0xFF8C9099))),
        SkinInfo("gramophone", "Gramophone Salon", "Emerald velvet, a brass horn and lamplight", listOf(Color(0xFF26120A), Color(0xFFD9A84E), Color(0xFFFF9E4A))),
        SkinInfo("salon", "Salon Deco", "Ivory lacquer and gilded evenings", listOf(Color(0xFF0E0C0A), Color(0xFFC9A96A), Color(0xFFE6CC92))),
        SkinInfo("kissa", "Kissa", "A Tokyo listening bar after rain", listOf(Color(0xFF120C08), Color(0xFFC8894A), Color(0xFFE6AD6C))),
        SkinInfo("study", "The Study", "Leather, mahogany and a green lamp", listOf(Color(0xFF140A08), Color(0xFFC49A52), Color(0xFFE2BE7A))),
        SkinInfo("noir", "Noir Marble", "Black marble, brushed steel, silence", listOf(Color(0xFF0B0B0C), Color(0xFFB9BDC2), Color(0xFFE6E8EA))),
    )

    /** The known skins plus any other id listed in the repository's index.json (cached in app storage). */
    @Volatile
    private var remoteCatalog: List<SkinInfo> = emptyList()

    /** sizeBytes per skin from the repository's index.json; a change means the pack was updated. */
    private val remoteSizes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * v2.12.1: the pack version per skin from the index (its skin.json "version"); 0 when the index names none.
     * A download whose skin.json is older (the repository's file cache still serving the previous copy) is not
     * stamped as current, so the next check offers the update again instead of saying the room is up to date.
     */
    private val remoteVersions = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 2.14.0: bumped after fonts were fetched, so [com.ondelune.player.ui.rememberSkinUi] loads them again. */
    val fontsVersion = MutableStateFlow(0)

    /** Bumped whenever a pack is (re)downloaded, so an open room reloads its updated art. */
    val packVersion = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** 2.16.0: bumped whenever the room list from the index changes, so open pickers list the new rooms. */
    val catalogVersion = MutableStateFlow(0)

    private fun stampFile(context: Context, id: String): File = File(dir(context, id), ".pack_size")

    /** The installed pack's skin.json "version"; 0 when missing or unreadable. */
    private fun installedVersion(context: Context, id: String): Int =
        runCatching { JSONObject(File(dir(context, id), "skin.json").readText()).optInt("version", 0) }.getOrDefault(0)

    /**
     * Installed packs whose repository copy changed (new art, fixes) are fetched again quietly, on Wi-Fi only.
     * Packs downloaded by older versions have no stamp and are refreshed once.
     */
    private fun updateOutdated(context: Context) {
        if (isMetered(context)) return
        for ((id, _) in outdated(context)) download(context, id)
    }

    /** Installed packs whose repository copy differs from the one on the phone, with the new pack's size. */
    private fun outdated(context: Context): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        for ((id, size) in remoteSizes) {
            if (id == BUILT_IN || id in RETIRED || id in HIDDEN || size <= 0L) continue
            if (!File(dir(context, id), "skin.json").exists()) continue
            val local = runCatching { stampFile(context, id).readText().trim().toLong() }.getOrDefault(-1L)
            // 2.14.0: a newer index "version" than the installed skin.json also counts (size-neutral updates).
            val want = remoteVersions[id] ?: 0
            val have = if (want > 0) installedVersion(context, id) else 0
            if (local != size || (want > 0 && want > have)) out += id to size
        }
        return out
    }

    /**
     * 2.6.0 U1: "Check for room updates": fetches the index now, on any connection, and returns the installed rooms
     * whose pack changed (id to size in bytes); nothing is downloaded yet. Null when offline or unreachable.
     * Blocking: call off the main thread.
     */
    fun checkUpdates(context: Context): List<Pair<String, Long>>? {
        val app = context.applicationContext
        if (!isOnline(app)) return null
        val text = fetchIndex() ?: return null
        val list = parseIndex(text)
        if (list.isEmpty()) return null
        runCatching {
            indexFile(app).parentFile?.mkdirs()
            indexFile(app).writeText(text)
        }
        remoteCatalog = list
        catalogVersion.update { it + 1 } // 2.16.0: pickers observe the catalog
        refresh(app)
        return outdated(app)
    }

    val catalog: List<SkinInfo>
        get() {
            val known = builtInCatalog.map { it.id }.toSet()
            val all = (builtInCatalog + remoteCatalog.filter { it.id !in known && it.id !in RETIRED })
                .filter { it.id !in HIDDEN }
            // 2.6.0: a Signature room not named in ORDER joins the Signature rooms (after Taj and Riviera).
            return all.sortedBy { info ->
                ORDER.indexOf(info.id).let { if (it >= 0) it.toFloat() else if (info.signature) 1.5f else ORDER.size.toFloat() }
            }
        }

    val downloadable: List<SkinInfo> get() = catalog.filter { it.id != BUILT_IN }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()

    private val _downloads = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadState>> = _downloads.asStateFlow()

    private val _installed = MutableStateFlow<Set<String>>(setOf(BUILT_IN))
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    fun dir(context: Context, id: String): File = File(File(context.filesDir, "skins"), id)

    /**
     * v0.3: the DJ skin became Studio. Old DJ files are removed and Studio is fetched for those who used DJ.
     * v0.4: Walnut was retired; its downloaded files are deleted and a saved choice falls back to Midnight.
     */
    fun migrate(context: Context) {
        val old = dir(context, "dj")
        if (old.exists()) {
            old.deleteRecursively() // 2.0: Studio is hidden, so DJ users simply land on Midnight
        }
        File(File(context.filesDir, "skins"), "dj.part").deleteRecursively()
        dir(context, "walnut").deleteRecursively()
        // Hidden rooms give their space back (the repository keeps them). 2.0.1: only The Bund.
        for (id in HIDDEN) {
            dir(context, id).deleteRecursively()
            File(File(context.filesDir, "skins"), "$id.part").deleteRecursively()
        }
        File(File(context.filesDir, "skins"), "walnut.part").deleteRecursively()
        // 2.14.0: downloads cut off when the process was killed leave <id>.part folders behind.
        // Only when nothing is downloading (migrate runs at startup).
        if (synchronized(jobs) { jobs.values.none { it.isActive } }) {
            File(context.filesDir, "skins").listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.endsWith(".part")) f.deleteRecursively()
            }
        }
        loadCachedIndex(context)
        refreshIndex(context)
    }

    fun refresh(context: Context) {
        val set = HashSet<String>()
        set += BUILT_IN
        for (s in downloadable) if (File(dir(context, s.id), "skin.json").exists()) set += s.id
        // Any other downloaded pack (a skin added to index.json later) counts as installed too.
        val root = File(context.filesDir, "skins")
        root.listFiles()?.forEach { f ->
            if (f.isDirectory && !f.name.endsWith(".part") && f.name !in RETIRED && File(f, "skin.json").exists()) set += f.name
        }
        _installed.value = set
    }

    private fun indexFile(context: Context): File = File(File(context.filesDir, "skins"), "index.json")

    private fun parseIndex(text: String): List<SkinInfo> = runCatching {
        val arr = JSONObject(text).optJSONArray("skins") ?: return emptyList()
        val out = ArrayList<SkinInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty() || id in RETIRED || id.contains('/') || id.contains("..")) continue
            val sw = o.optJSONArray("swatch")
            val swatch = if (sw != null && sw.length() > 0) {
                (0 until sw.length()).mapNotNull { k -> runCatching { Color(android.graphics.Color.parseColor(sw.optString(k))) }.getOrNull() }
            } else {
                listOf(Color(0xFF14161C), Color(0xFFC9A35B), Color(0xFFFFB35C))
            }
            out += SkinInfo(
                id, o.optString("name").ifBlank { id.replaceFirstChar { it.uppercase() } }, o.optString("tagline"), swatch,
                signature = o.optBoolean("signature", false),
            )
            remoteSizes[id] = o.optLong("sizeBytes", 0L)
            remoteVersions[id] = o.optInt("version", 0)
        }
        out
    }.getOrDefault(emptyList())

    private fun loadCachedIndex(context: Context) {
        val f = indexFile(context)
        if (f.exists()) {
            remoteCatalog = parseIndex(runCatching { f.readText() }.getOrDefault(""))
            catalogVersion.update { it + 1 } // 2.16.0: pickers observe the catalog
        }
    }

    /**
     * v1.0.9: the repository's index. index3.json (rooms that need 1.0.9 or later, such as the Signature rooms)
     * is read first; older apps only know index.json, so they never list a room they cannot show.
     */
    private fun fetchIndex(): String? =
        runCatching { String(httpGet(BASE_URL + "index3.json?t=" + System.currentTimeMillis() / 60_000L) { _, _ -> }, Charsets.UTF_8) }.getOrNull()
            ?.takeIf { runCatching { JSONObject(it).optJSONArray("skins") != null }.getOrDefault(false) }
            ?: runCatching { String(httpGet(BASE_URL + "index.json?t=" + System.currentTimeMillis() / 60_000L) { _, _ -> }, Charsets.UTF_8) }.getOrNull()

    /** Fetches index.json in the background so skins added to the repository appear without an app update. */
    fun refreshIndex(context: Context) {
        val app = context.applicationContext
        if (!isOnline(app)) return
        scope.launch {
            val text = fetchIndex() ?: return@launch
            val list = parseIndex(text)
            if (list.isEmpty()) return@launch
            runCatching {
                indexFile(app).parentFile?.mkdirs()
                indexFile(app).writeText(text)
            }
            remoteCatalog = list
            catalogVersion.update { it + 1 } // 2.16.0: pickers observe the catalog
            refresh(app)
            runCatching { updateOutdated(app) }
        }
    }

    fun isInstalled(context: Context, id: String): Boolean =
        id == BUILT_IN || (id !in RETIRED && File(dir(context, id), "skin.json").exists())

    /** Reads a pack file: built-in from assets, downloaded from filesDir. */
    fun readFile(context: Context, id: String, name: String): ByteArray? = runCatching {
        if (id == BUILT_IN) {
            context.assets.open("skins/$id/$name").use { it.readBytes() }
        } else {
            val f = File(dir(context, id), name)
            if (f.exists()) f.readBytes() else null
        }
    }.getOrNull()

    fun readCommon(context: Context, name: String): ByteArray? = runCatching {
        context.assets.open("common/$name").use { it.readBytes() }
    }.getOrNull()

    fun loadSpec(context: Context, id: String): SkinSpec {
        val text = readFile(context, id, "skin.json")?.toString(Charsets.UTF_8)
        if (text == null) return if (id == BUILT_IN) SkinSpec.MIDNIGHT else fallbackSpec(id)
        return SkinSpec.parse(text, fallbackSpec(id))
    }

    /** Used for fallback rendering before (or without) the real skin.json. Measurements stay at defaults. */
    fun fallbackSpec(id: String): SkinSpec = when (id) {
        "modern" -> SkinSpec(
            id = "modern", name = "Modern Audiophile",
            palette = Palette(Color(0xFFC9CED6), Color(0xFFF2F5FA), Color(0xFFF2F2F2), Color(0xFF9DA3AD), Color(0xFF14161B), Color(0xFFBFD8FF), Color.Black),
            fonts = FontSpec("Jost.ttf", "Jost.ttf", "Jost.ttf"),
            arm = ArmSpec("chrome", "straight", 0.9f), buttons = "chrome-round",
            sounds = SoundSpec("studio", 0.25f),
        )
        "studio" -> SkinSpec(
            id = "studio", name = "Studio",
            palette = Palette(Color(0xFFD9B27A), Color(0xFFF3D9AE), Color(0xFFEDEDEF), Color(0xFF9A9DA3), Color(0xFF0B0C0E), Color(0xFFFFB35C), Color.Black),
            fonts = FontSpec("PlayfairDisplay.ttf", "PlayfairDisplay-Italic.ttf", "Jost.ttf"),
            arm = ArmSpec("black", "s", 1.1f), buttons = "rubber-pad",
            sounds = SoundSpec("studio", 0.25f), strobeDots = true,
        )
        "gramophone" -> SkinSpec(
            id = "gramophone", name = "Vintage Gramophone",
            palette = Palette(Color(0xFFD9A84E), Color(0xFFFFE3A0), Color(0xFFFFEFD6), Color(0xFFC9A57A), Color(0xFF1A0B05), Color(0xFFFF9E4A), Color.Black),
            fonts = FontSpec("IMFellEnglish.ttf", "IMFellEnglish-Italic.ttf", "IMFellEnglish.ttf"),
            arm = ArmSpec("brass", "s", 1.2f), buttons = "brass-ornate",
            sounds = SoundSpec("brass", 0.25f),
        )
        BUILT_IN -> SkinSpec.MIDNIGHT
        // A skin listed only in index.json: Midnight's defaults under its own id until its skin.json loads.
        else -> SkinSpec.MIDNIGHT.copy(id = id, name = catalog.firstOrNull { it.id == id }?.name ?: id)
    }

    // ---------- Bitmaps ----------

    private val bitmaps = HashMap<String, Bitmap>()

    /** Decodes a plate with inSampleSize matched to the screen. Cached per skin. */
    fun plate(context: Context, id: String, name: String, targetW: Int, targetH: Int): ImageBitmap? {
        val bytes = readFile(context, id, name) ?: return null
        return decodeCached("$id/$name", bytes, targetW, targetH)
    }

    fun vinyl(context: Context, target: Int): ImageBitmap? {
        val bytes = readCommon(context, "vinyl_topdown.png") ?: return null
        return decodeCached("common/vinyl", bytes, target, target)
    }

    /** Any optional image of a pack (lower art, cover art, sprites); null when the pack does not have it. */
    fun image(context: Context, id: String, name: String?, targetW: Int, targetH: Int): ImageBitmap? {
        if (name.isNullOrBlank()) return null
        return plate(context, id, name, targetW, targetH)
    }

    /** A small copy of a pack image for previews (setup, Look); cached apart, so the full-size plate stays sharp. */
    fun thumb(context: Context, id: String, name: String?, targetW: Int, targetH: Int): ImageBitmap? {
        if (name.isNullOrBlank()) return null
        val bytes = readFile(context, id, name) ?: return null
        return decodeCached("thumb/$id/$name", bytes, targetW, targetH)
    }

    fun preview(context: Context, id: String): ImageBitmap? {
        val bytes = (if (id == BUILT_IN) null else readFile(context, id, "preview.webp"))
            ?: runCatching { context.assets.open("skins_preview/$id.webp").use { it.readBytes() } }.getOrNull()
            ?: readFile(context, BUILT_IN, "preview.webp").takeIf { id == BUILT_IN }
            ?: remotePreview(context, id) // v1.0.11: rooms newer than the app show their own preview, not a placeholder
            ?: return null
        return decodeCached("preview/$id", bytes, 512, 512)
    }

    /**
     * v1.0.11: the preview of a room that is listed but neither bundled nor downloaded, fetched once from the
     * repository and kept in app storage. Called off the main thread (the gallery loads previews on IO).
     */
    private fun remotePreview(context: Context, id: String): ByteArray? {
        if (id == BUILT_IN || id in RETIRED || id.contains('/') || id.contains("..")) return null
        val f = File(File(context.filesDir, "skins_preview"), "$id.webp")
        if (f.exists() && f.length() > 0) return runCatching { f.readBytes() }.getOrNull()
        if (!isOnline(context.applicationContext)) return null
        val bytes = runCatching { httpGet(BASE_URL + "$id/preview.webp") { _, _ -> } }.getOrNull() ?: return null
        if (bytes.size < 64) return null
        runCatching {
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        return bytes
    }

    private fun decodeCached(key: String, bytes: ByteArray, targetW: Int, targetH: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val tw = targetW.coerceAtLeast(64)
        val th = targetH.coerceAtLeast(64)
        // v2.2.0 final2: a copy decoded for a smaller window (cover screen) is not reused, upscaled, after unfolding
        synchronized(bitmaps) {
            bitmaps[key]?.let {
                if (!it.isRecycled && it.width >= minOf(tw, bounds.outWidth) && it.height >= minOf(th, bounds.outHeight)) return it.asImageBitmap()
            }
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull() ?: return null
        synchronized(bitmaps) { bitmaps[key] = bmp }
        return bmp.asImageBitmap()
    }

    /** Drops cached plates of other skins and recycles them a moment later, once nothing draws them. */
    fun releaseExcept(id: String) {
        val stale = synchronized(bitmaps) {
            val keys = bitmaps.keys.filter {
                ((it.startsWith("midnight/") || downloadable.any { s -> it.startsWith("${s.id}/") }) && !it.startsWith("$id/")) ||
                    (it.startsWith("thumb/") && !it.startsWith("thumb/$id/"))
            }
            // v2.2.0 final3: thumbs may still be on screen (room picker, Look mode): uncached here, never recycled (GC frees them).
            keys.mapNotNull { k -> bitmaps.remove(k)?.takeIf { !k.startsWith("thumb/") } }
        }
        if (stale.isNotEmpty()) {
            Handler(Looper.getMainLooper()).postDelayed({ stale.forEach { if (!it.isRecycled) it.recycle() } }, 4000)
        }
    }

    // ---------- Fonts ----------

    private val fonts = HashMap<String, Typeface?>()

    /**
     * Loads a font from assets/fonts or, v2.3.0, from the open-licence copy fetched into app storage
     * (filesDir/fonts, see [fetchFonts]); null when neither exists (falls back to system serif/sans).
     */
    fun font(context: Context, name: String, weight: Int = 400): Typeface? {
        val key = "$name@$weight"
        synchronized(fonts) { if (fonts.containsKey(key)) return fonts[key] }
        val path = "fonts/$name"
        val exists = runCatching { context.assets.open(path).close(); true }.getOrDefault(false)
        val tf: Typeface? = if (exists) {
            runCatching {
                Typeface.Builder(context.assets, path)
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            }.getOrNull() ?: runCatching { Typeface.createFromAsset(context.assets, path) }.getOrNull()
        } else {
            val file = File(File(context.filesDir, FONT_DIR), name)
            if (!file.isFile || file.length() < 1024L) {
                null
            } else {
                runCatching {
                    Typeface.Builder(file)
                        .setFontVariationSettings("'wght' $weight")
                        .build()
                }.getOrNull() ?: runCatching { Typeface.createFromFile(file) }.getOrNull()
            }
        }
        synchronized(fonts) { fonts[key] = tf }
        return tf
    }

    private const val FONT_DIR = "fonts"
    private const val FONT_BASE = "https://raw.githubusercontent.com/google/fonts/main/ofl/"

    /** v2.3.0: the typefaces the rooms and the Recap ask for (SIL Open Font Licence), and where each one lives. */
    private val FONT_SOURCES: List<Pair<String, List<String>>> = listOf(
        "CormorantGaramond.ttf" to listOf("cormorantgaramond/CormorantGaramond%5Bwght%5D.ttf"),
        "CormorantGaramond-Italic.ttf" to listOf("cormorantgaramond/CormorantGaramond-Italic%5Bwght%5D.ttf"),
        "Jost.ttf" to listOf("jost/Jost%5Bwght%5D.ttf"),
        "PlayfairDisplay.ttf" to listOf("playfairdisplay/PlayfairDisplay%5Bwght%5D.ttf"),
        "PlayfairDisplay-Italic.ttf" to listOf("playfairdisplay/PlayfairDisplay-Italic%5Bwght%5D.ttf"),
        "IMFellEnglish.ttf" to listOf("imfellenglish/IMFeENrm28P.ttf"),
        "IMFellEnglish-Italic.ttf" to listOf("imfellenglish/IMFeENit28P.ttf"),
        "Caveat.ttf" to listOf("caveat/Caveat%5Bwght%5D.ttf"),
    )

    @Volatile private var fontsFetching = false

    /**
     * v2.3.0: fetches any missing room/Recap typeface once into filesDir/fonts (about 2 MB in all), in the
     * background, only when online. A failed or partial file is never kept; the next launch tries again.
     * Fonts already loaded as "missing" are forgotten so the next screen that asks picks the real one up.
     */
    fun fetchFonts(context: Context) {
        if (fontsFetching) return
        val app = context.applicationContext
        fontsFetching = true
        scope.launch {
            var got = false
            try {
                val dir = File(app.filesDir, FONT_DIR)
                val missing = FONT_SOURCES.filter { (name, _) ->
                    val inAssets = runCatching { app.assets.open("fonts/$name").close(); true }.getOrDefault(false)
                    val f = File(dir, name)
                    !inAssets && !(f.isFile && f.length() >= 1024L)
                }
                if (missing.isEmpty() || !isOnline(app)) return@launch
                dir.mkdirs()
                for ((name, paths) in missing) {
                    for (rel in paths) {
                        if (fetchFont(FONT_BASE + rel, File(dir, name))) {
                            got = true
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                // offline or storage trouble: system fonts stay until the next launch
            } finally {
                if (got) {
                    synchronized(fonts) { fonts.entries.removeAll { it.value == null } }
                    fontsVersion.value++
                }
                fontsFetching = false
            }
        }
    }

    /** One font file: written to a .part file, checked to be a real TrueType/OpenType font, then renamed. */
    private fun fetchFont(url: String, dest: File): Boolean {
        val part = File(dest.parentFile, dest.name + ".part")
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Ondelune/2.3")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
            var total = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 8_000_000L) return false
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total < 10_000L) return false
            val head = ByteArray(4)
            val read = part.inputStream().use { it.read(head) }
            val tag = if (read == 4) String(head, Charsets.ISO_8859_1) else ""
            val sfnt = read == 4 && head[0].toInt() == 0 && head[1].toInt() == 1 && head[2].toInt() == 0 && head[3].toInt() == 0
            if (!sfnt && tag != "OTTO" && tag != "true") return false
            if (dest.exists()) dest.delete()
            return part.renameTo(dest)
        } catch (e: Exception) {
            return false
        } finally {
            runCatching { conn?.disconnect() }
            if (part.exists()) part.delete()
        }
    }

    // ---------- Downloads ----------

    fun isMetered(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // v2.2.0 final3: atomic update; parallel download jobs no longer lose each other's (final) states.
    private fun setState(id: String, state: DownloadState?) {
        _downloads.update { old ->
            val m = HashMap(old)
            if (state == null) m.remove(id) else m[id] = state
            m
        }
    }

    fun downloadAll(context: Context) {
        downloadable.forEach { if (!isInstalled(context, it.id)) download(context, it.id) }
    }

    fun download(context: Context, id: String) {
        val app = context.applicationContext
        synchronized(jobs) {
            if (jobs[id]?.isActive == true) return
            // 2.16.0: running at once (not inside the coroutine), so Delete is hidden from the very tap on Refresh.
            setState(id, DownloadState(0f, running = true))
            jobs[id] = scope.launch {
                val result = runCatching { fetchPack(app, id) }
                if (!isActive) {
                    // 2.16.0: cancelled by delete(): leave no partial files and no state behind (unless a new download began).
                    synchronized(jobs) {
                        if (jobs[id]?.isActive != true) {
                            runCatching { File(File(app.filesDir, "skins"), "$id.part").deleteRecursively() }
                            setState(id, null)
                        }
                    }
                    return@launch
                }
                if (result.isSuccess) {
                    setState(id, DownloadState(1f, running = false))
                    refresh(app)
                    packVersion.value = packVersion.value + 1
                } else {
                    // v2.2.0 final: a failed (offline, disk full, corrupt) download gives its partial files' space back.
                    runCatching { File(File(app.filesDir, "skins"), "$id.part").deleteRecursively() }
                    val msg = result.exceptionOrNull()?.message ?: "Download failed"
                    setState(id, DownloadState(0f, running = false, error = msg))
                }
            }
        }
    }

    /** 2.16.0: cancels any download of the room at once, then deletes its files off the main thread. */
    fun deleteInBackground(context: Context, id: String) {
        if (id == BUILT_IN) return
        val app = context.applicationContext
        synchronized(jobs) { jobs.remove(id)?.cancel() }
        scope.launch { delete(app, id) }
    }

    /** Blocking (file I/O): call off the main thread, or use [deleteInBackground]. */
    fun delete(context: Context, id: String) {
        if (id == BUILT_IN) return
        // 2.16.0: a running download/refresh is cancelled first, else it would install the room again when done.
        synchronized(jobs) { jobs.remove(id)?.cancel() }
        File(File(context.filesDir, "skins"), "$id.part").deleteRecursively()
        dir(context, id).deleteRecursively()
        synchronized(bitmaps) {
            bitmaps.keys.filter { it.startsWith("$id/") || it.startsWith("thumb/$id/") || it == "preview/$id" }.forEach { bitmaps.remove(it) }
        }
        setState(id, null)
        refresh(context)
    }

    private fun fileList(id: String): List<String> {
        val index = fetchIndex()
            ?: return DEFAULT_FILES
        return runCatching {
            val arr = JSONObject(index).optJSONArray("skins")
            var files: List<String>? = null
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("id") != id) continue
                    val f = o.optJSONArray("files") ?: break
                    files = (0 until f.length()).map { f.optString(it) }.filter { it.isNotBlank() && !it.contains("..") && !it.contains('/') }
                }
            }
            files?.takeIf { it.isNotEmpty() } ?: DEFAULT_FILES
        }.getOrDefault(DEFAULT_FILES)
    }

    // 2.16.0: suspend so a delete() can cancel it between files and, under the jobs lock, before it installs.
    private suspend fun fetchPack(context: Context, id: String) {
        val self = currentCoroutineContext()[Job]
        val files = fileList(id)
        val part = File(File(context.filesDir, "skins"), "$id.part")
        part.deleteRecursively()
        part.mkdirs()
        val fetched = ArrayList<String>()
        files.forEachIndexed { index, name ->
            currentCoroutineContext().ensureActive()
            val bytes = try {
                // v2.12.1: the pack's size in the query, so a cached copy of the previous file is not reused.
                httpGet("$BASE_URL$id/$name?v=${remoteSizes[id] ?: 0L}_${remoteVersions[id] ?: 0}") { read, total ->
                    val fileFrac = if (total > 0) read.toFloat() / total else 0.5f
                    if (self?.isActive != false) setState(id, DownloadState((index + fileFrac.coerceIn(0f, 1f)) / files.size, running = true))
                }
            } catch (e: HttpStatusException) {
                // Optional art that is not in the repository yet is drawn procedurally instead.
                if (name in REQUIRED_FILES || e.code != 404) throw e
                null
            }
            currentCoroutineContext().ensureActive()
            if (bytes != null) {
                File(part, name).writeBytes(bytes)
                fetched += name
            }
        }
        // Verify: skin.json parses and every image decodes.
        val json = File(part, "skin.json")
        if (!json.exists()) error("The pack has no skin.json")
        val gotVersion = JSONObject(json.readText()).optInt("version", 0)
        for (name in fetched) {
            if (name.endsWith(".webp") || name.endsWith(".png") || name.endsWith(".jpg")) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(File(part, name).absolutePath, o)
                if (o.outWidth <= 0) error("$name did not decode")
            }
        }
        val target = dir(context, id)
        // 2.16.0: checked and installed under the jobs lock, so a delete() either comes after (and removes it) or cancels first.
        synchronized(jobs) {
            if (self?.isActive == false) throw kotlinx.coroutines.CancellationException("Download cancelled")
            target.deleteRecursively()
            if (!part.renameTo(target)) {
                part.copyRecursively(target, overwrite = true)
                part.deleteRecursively()
            }
        }
        synchronized(bitmaps) {
            bitmaps.keys.filter { it.startsWith("$id/") || it.startsWith("thumb/$id/") || it == "preview/$id" }.forEach { bitmaps.remove(it) }
        }
        val size = remoteSizes[id] ?: 0L
        val want = remoteVersions[id] ?: 0
        if (want > 0 && gotVersion < want) {
            // v2.12.1: an older copy arrived; leave the room unstamped so the update is offered (and fetched) again.
            runCatching { stampFile(context, id).delete() }
        } else if (size > 0L) {
            runCatching { stampFile(context, id).writeText(size.toString()) }
        }
    }

    /** GET with redirects followed by hand (also across protocols), reporting progress. */
    private fun httpGet(url: String, onProgress: (Long, Long) -> Unit): ByteArray {
        var current = url
        repeat(6) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Ondelune/0.4")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect without a location")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                if (code != 200) throw HttpStatusException(code, current.substringAfterLast('/'))
                val total = conn.contentLengthLong
                val out = java.io.ByteArrayOutputStream(if (total > 0) total.toInt() else 64 * 1024)
                conn.inputStream.use { input ->
                    val buf = ByteArray(32 * 1024)
                    var read = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        onProgress(read, total)
                    }
                    // v2.2.0 final: a connection cut mid-file must not install a truncated plate (its header still decodes).
                    if (total > 0 && read != total) throw java.io.IOException("Incomplete download of ${current.substringAfterLast('/')}")
                }
                return out.toByteArray()
            } finally {
                conn.disconnect()
            }
        }
        error("Too many redirects")
    }
}

class HttpStatusException(val code: Int, file: String) : java.io.IOException("HTTP $code for $file")
