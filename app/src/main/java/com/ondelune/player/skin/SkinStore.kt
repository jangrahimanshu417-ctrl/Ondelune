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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
        "lower_shelf.webp", "lower_crate.webp", "lower_tabletop.webp", "lower_glass.webp",
        "cover_backdrop.webp", "cover_tonearm.webp", "vol_sprite.png", "preview.webp",
    )
    private val REQUIRED_FILES = setOf("skin.json", "plate_unfolded.webp")

    val catalog: List<SkinInfo> = listOf(
        SkinInfo("midnight", "Midnight", "Glass, gold and navy velvet", listOf(Color(0xFF08122C), Color(0xFFC9A35B), Color(0xFFFFB35C))),
        SkinInfo("modern", "Modern Audiophile", "Acrylic, chrome and calm", listOf(Color(0xFF1B1D22), Color(0xFFC9CED6), Color(0xFF8FB8FF))),
        SkinInfo("walnut", "70s Walnut", "Walnut grain and amber warmth", listOf(Color(0xFF2A170C), Color(0xFFE0A14A), Color(0xFFFFB35C))),
        SkinInfo("studio", "Studio", "Brushed steel, faders and quiet focus", listOf(Color(0xFF0E0F11), Color(0xFFD9B27A), Color(0xFF8C9099))),
        SkinInfo("gramophone", "Vintage Gramophone", "Brass, mahogany and shellac", listOf(Color(0xFF26120A), Color(0xFFD9A84E), Color(0xFFFF9E4A))),
    )

    val downloadable: List<SkinInfo> get() = catalog.filter { it.id != BUILT_IN }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()

    private val _downloads = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadState>> = _downloads.asStateFlow()

    private val _installed = MutableStateFlow<Set<String>>(setOf(BUILT_IN))
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    fun dir(context: Context, id: String): File = File(File(context.filesDir, "skins"), id)

    /** v0.3: the DJ skin became Studio. Old DJ files are removed and Studio is fetched for those who used DJ. */
    fun migrate(context: Context) {
        val old = dir(context, "dj")
        if (old.exists()) {
            old.deleteRecursively()
            if (isOnline(context)) download(context, "studio")
        }
        File(File(context.filesDir, "skins"), "dj.part").deleteRecursively()
    }

    fun refresh(context: Context) {
        val set = HashSet<String>()
        set += BUILT_IN
        for (s in downloadable) if (File(dir(context, s.id), "skin.json").exists()) set += s.id
        _installed.value = set
    }

    fun isInstalled(context: Context, id: String): Boolean =
        id == BUILT_IN || File(dir(context, id), "skin.json").exists()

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
        "walnut" -> SkinSpec(
            id = "walnut", name = "70s Walnut",
            palette = Palette(Color(0xFFE0A14A), Color(0xFFFFCF86), Color(0xFFFFF1DE), Color(0xFFC4A98C), Color(0xFF1E120A), Color(0xFFFFB35C), Color.Black),
            fonts = FontSpec("PlayfairDisplay.ttf", "PlayfairDisplay-Italic.ttf", "Jost.ttf"),
            arm = ArmSpec("chrome", "s", 1f), buttons = "chrome-round",
            sounds = SoundSpec("wood", 0.25f),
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
        else -> SkinSpec.MIDNIGHT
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

    fun preview(context: Context, id: String): ImageBitmap? {
        val bytes = (if (id == BUILT_IN) null else readFile(context, id, "preview.webp"))
            ?: runCatching { context.assets.open("skins_preview/$id.webp").use { it.readBytes() } }.getOrNull()
            ?: readFile(context, BUILT_IN, "preview.webp").takeIf { id == BUILT_IN }
            ?: return null
        return decodeCached("preview/$id", bytes, 512, 512)
    }

    private fun decodeCached(key: String, bytes: ByteArray, targetW: Int, targetH: Int): ImageBitmap? {
        synchronized(bitmaps) { bitmaps[key]?.let { if (!it.isRecycled) return it.asImageBitmap() } }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val tw = targetW.coerceAtLeast(64)
        val th = targetH.coerceAtLeast(64)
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
            val keys = bitmaps.keys.filter { (it.startsWith("midnight/") || downloadable.any { s -> it.startsWith("${s.id}/") }) && !it.startsWith("$id/") }
            keys.mapNotNull { bitmaps.remove(it) }
        }
        if (stale.isNotEmpty()) {
            Handler(Looper.getMainLooper()).postDelayed({ stale.forEach { if (!it.isRecycled) it.recycle() } }, 4000)
        }
    }

    // ---------- Fonts ----------

    private val fonts = HashMap<String, Typeface?>()

    /** Loads a font from assets/fonts, or null when it was not bundled (falls back to system serif/sans). */
    fun font(context: Context, name: String, weight: Int = 400): Typeface? {
        val key = "$name@$weight"
        synchronized(fonts) { if (fonts.containsKey(key)) return fonts[key] }
        val path = "fonts/$name"
        val exists = runCatching { context.assets.open(path).close(); true }.getOrDefault(false)
        val tf: Typeface? = if (!exists) {
            null
        } else {
            runCatching {
                Typeface.Builder(context.assets, path)
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            }.getOrNull() ?: runCatching { Typeface.createFromAsset(context.assets, path) }.getOrNull()
        }
        synchronized(fonts) { fonts[key] = tf }
        return tf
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

    private fun setState(id: String, state: DownloadState?) {
        val m = HashMap(_downloads.value)
        if (state == null) m.remove(id) else m[id] = state
        _downloads.value = m
    }

    fun downloadAll(context: Context) {
        downloadable.forEach { if (!isInstalled(context, it.id)) download(context, it.id) }
    }

    fun download(context: Context, id: String) {
        val app = context.applicationContext
        synchronized(jobs) {
            if (jobs[id]?.isActive == true) return
            jobs[id] = scope.launch {
                setState(id, DownloadState(0f, running = true))
                val result = runCatching { fetchPack(app, id) }
                if (result.isSuccess) {
                    setState(id, DownloadState(1f, running = false))
                    refresh(app)
                } else {
                    val msg = result.exceptionOrNull()?.message ?: "Download failed"
                    setState(id, DownloadState(0f, running = false, error = msg))
                }
            }
        }
    }

    fun delete(context: Context, id: String) {
        if (id == BUILT_IN) return
        dir(context, id).deleteRecursively()
        synchronized(bitmaps) {
            bitmaps.keys.filter { it.startsWith("$id/") || it == "preview/$id" }.forEach { bitmaps.remove(it) }
        }
        setState(id, null)
        refresh(context)
    }

    private fun fileList(id: String): List<String> {
        val index = runCatching { String(httpGet(BASE_URL + "index.json") { _, _ -> }, Charsets.UTF_8) }.getOrNull()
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

    private fun fetchPack(context: Context, id: String) {
        val files = fileList(id)
        val part = File(File(context.filesDir, "skins"), "$id.part")
        part.deleteRecursively()
        part.mkdirs()
        val fetched = ArrayList<String>()
        files.forEachIndexed { index, name ->
            val bytes = try {
                httpGet("$BASE_URL$id/$name") { read, total ->
                    val fileFrac = if (total > 0) read.toFloat() / total else 0.5f
                    setState(id, DownloadState((index + fileFrac.coerceIn(0f, 1f)) / files.size, running = true))
                }
            } catch (e: HttpStatusException) {
                // Optional art that is not in the repository yet is drawn procedurally instead.
                if (name in REQUIRED_FILES || e.code != 404) throw e
                null
            }
            if (bytes != null) {
                File(part, name).writeBytes(bytes)
                fetched += name
            }
        }
        // Verify: skin.json parses and every image decodes.
        val json = File(part, "skin.json")
        if (!json.exists()) error("The pack has no skin.json")
        JSONObject(json.readText())
        for (name in fetched) {
            if (name.endsWith(".webp") || name.endsWith(".png") || name.endsWith(".jpg")) {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(File(part, name).absolutePath, o)
                if (o.outWidth <= 0) error("$name did not decode")
            }
        }
        val target = dir(context, id)
        target.deleteRecursively()
        if (!part.renameTo(target)) {
            part.copyRecursively(target, overwrite = true)
            part.deleteRecursively()
        }
        synchronized(bitmaps) {
            bitmaps.keys.filter { it.startsWith("$id/") || it == "preview/$id" }.forEach { bitmaps.remove(it) }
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
            conn.setRequestProperty("User-Agent", "Ondelune/0.3")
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
