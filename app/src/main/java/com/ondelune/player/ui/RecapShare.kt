package com.ondelune.player.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** v1.0.2: the picture shape for saving and sharing the print. 2.15.0: the unused 9:16 STORY shape is removed (retired in v1.0.8). */
enum class ShareShape(val w: Int, val h: Int) {
    SQUARE(1080, 1080),
}

/**
 * v0.9.5 T7, v1.0.2: the Gold Pressing's save/share. Since v1.0.8 there is no sheet: [open] renders the square print
 * (the whole record on the velvet) and shares it, or with [saving] saves it to Pictures › Ondelune. [capture] draws
 * the print in the asked shape, off the main thread.
 */
@Composable
fun RecapShareSheet(
    open: Boolean,
    onDismiss: () -> Unit,
    state: AppState,
    d: RecapData,
    saving: Boolean = false,
    onBusy: (Boolean) -> Unit = {},
    capture: suspend (ShareShape) -> Bitmap?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }

    fun go(shape: ShareShape) {
        if (job != null) return
        job = scope.launch {
            onBusy(true)
            try {
                // v2.2.0 polish: a failed capture (e.g. out of memory) is a toast, never a crash or a stuck Save/Share.
                val bmp = try {
                    capture(shape)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
                if (bmp == null) {
                    state.toast(if (saving) "The picture could not be saved" else "The picture could not be shared")
                } else if (saving) {
                    val ok = withContext(Dispatchers.IO) { RecapShare.saveImage(context, bmp, d.stamp, shape) }
                    state.toast(if (ok) "Saved to Pictures › Ondelune" else "The picture could not be saved")
                } else {
                    val uri = withContext(Dispatchers.IO) { RecapShare.imageShareUri(context, bmp) }
                    if (uri != null) RecapShare.send(context, uri, "image/png") else state.toast("The picture could not be shared")
                }
                onDismiss()
            } finally {
                job = null
                onBusy(false)
            }
        }
    }

    // v1.0.8: the Story shape is retired: Save and Share go straight to the square print (no sheet).
    LaunchedEffect(open) { if (open) go(ShareShape.SQUARE) }
}

/** The work behind [RecapShareSheet]: shapes, files and the share intent. */
object RecapShare {
    const val SIDE = 1080

    fun square(src: Bitmap): Bitmap {
        val b = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        return if (b.width == SIDE && b.height == SIDE) b else Bitmap.createScaledBitmap(b, SIDE, SIDE, true)
    }

    private fun safe(stamp: String) = stamp.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "pressing" }

    /** Pictures/Ondelune; off the main thread. */
    fun saveImage(context: Context, bmp: Bitmap, stamp: String, shape: ShareShape = ShareShape.SQUARE): Boolean = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ondelune-pressing-${shape.name.lowercase()}-${safe(stamp)}-${System.currentTimeMillis() / 1000L}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Ondelune")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        // 2.15.0: a write that throws (disk full, revoked access) no longer leaves an empty pending entry in Pictures.
        val ok = runCatching { resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false }
            .getOrDefault(false)
        if (ok) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } else {
            runCatching { resolver.delete(uri, null, null) }
        }
        ok
    }.getOrDefault(false)

    private fun recapDir(context: Context) = File(context.cacheDir, "recap").apply { mkdirs() }

    fun imageShareUri(context: Context, bmp: Bitmap): Uri? = runCatching {
        val file = File(recapDir(context), "ondelune-pressing.png")
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }.getOrNull()

    fun send(context: Context, uri: Uri, mime: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND)
                .setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri("", uri)
            val chooser = Intent.createChooser(send, "Share your Ondelune pressing").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }
    }
}
