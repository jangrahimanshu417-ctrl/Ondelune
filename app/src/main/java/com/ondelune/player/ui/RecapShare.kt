package com.ondelune.player.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.ondelune.player.library.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * v0.9.5 T7: the Gold Pressing's share sheet. "Square image" (the print at 1080 × 1080) or "Looping video"
 * (8 s, the record turning under a still label, gold dust, a moment of the top song). Everything runs off the
 * main thread with its own extractor and codecs, so playback is never touched.
 */
@Composable
fun RecapShareSheet(
    open: Boolean,
    onDismiss: () -> Unit,
    state: AppState,
    d: RecapData,
    capture: suspend () -> Bitmap?,
) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var pressing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }

    fun dismiss() {
        job?.cancel()
        onDismiss()
    }

    suspend fun shareSquare(note: String?) {
        val bmp = capture()
        val sq = bmp?.let { withContext(Dispatchers.Default) { RecapShare.square(it) } }
        val uri = sq?.let { withContext(Dispatchers.IO) { RecapShare.saveImage(context, it, d.stamp); RecapShare.imageShareUri(context, it) } }
        if (uri != null) {
            if (note != null) state.toast(note)
            RecapShare.send(context, uri, "image/png")
        } else {
            state.toast("The picture could not be shared")
        }
    }

    BackHandler(enabled = open) { dismiss() }

    GlassSheet(visible = open, onDismiss = { dismiss() }, heightFraction = 0.6f) {
        SheetTitle("Share your pressing", "A still print, or the record turning to a moment of your top song")
        if (pressing) {
            Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Pressing your video…",
                    color = skin.text,
                    fontFamily = skin.displayItalic,
                    fontStyle = FontStyle.Italic,
                    fontSize = 20.sp,
                )
                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier
                        .fillMaxWidth(0.7f)
                        .height(2.dp)
                        .background(skin.accent.copy(alpha = 0.18f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(2.dp)
                            .background(skin.accent),
                    )
                }
                Spacer(Modifier.height(18.dp))
                GoldButton("Cancel") { job?.cancel() }
            }
        } else {
            ShareChoice("Square image", "The print, 1080 × 1080", skin.text, skin.textDim) {
                if (job == null) {
                    job = scope.launch {
                        try {
                            shareSquare(null)
                            onDismiss()
                        } finally {
                            job = null
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            ShareChoice("Looping video", "Eight seconds, the record turning, with your top song", skin.text, skin.textDim) {
                if (job == null) {
                    job = scope.launch {
                        pressing = true
                        progress = 0f
                        try {
                            val bmp = capture()
                            val print = bmp?.let { withContext(Dispatchers.Default) { RecapShare.square(it) } }
                            if (print == null) {
                                state.toast("The picture could not be shared")
                                return@launch
                            }
                            val track = if (d.demo) null else runCatching {
                                state.library.trackOrNull(d.songs.firstOrNull()?.trackId)
                            }.getOrNull()
                            val file = withContext(Dispatchers.Default) {
                                RecapShare.pressVideo(context, print, track) { p -> progress = p }
                            }
                            if (file != null) {
                                val uri = withContext(Dispatchers.IO) {
                                    RecapShare.saveVideo(context, file, d.stamp)
                                    RecapShare.fileUri(context, file)
                                }
                                if (uri != null) RecapShare.send(context, uri, "video/mp4") else state.toast("The video could not be shared")
                            } else {
                                shareSquare("The video would not press, so here is the print")
                            }
                            onDismiss()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            state.toast("The video could not be shared")
                        } finally {
                            pressing = false
                            job = null
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ShareChoice(title: String, sub: String, text: Color, dim: Color, onClick: () -> Unit) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, skin.accent.copy(alpha = 0.35f), shape)
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = text, fontFamily = skin.display, fontSize = 20.sp)
            Text(sub, color = dim, fontFamily = skin.displayItalic, fontStyle = FontStyle.Italic, fontSize = 14.sp)
        }
        Text("›", color = skin.accent, fontSize = 22.sp)
    }
}

/** The work behind [RecapShareSheet]: bitmaps, files, the share intent and the video press. */
/** v0.9.6 RC1: the looping video's turning ring (fractions of the square print's side); the plate print sets its own. */
internal object PrintRing {
    @Volatile var record = 0.47f
    @Volatile var label = 0.47f * 0.64f

    fun reset() {
        record = 0.47f
        label = 0.47f * 0.64f
    }
}

object RecapShare {
    const val SIDE = 1080
    private const val FPS = 30
    private const val SECONDS = 8
    private const val CLIP_US = SECONDS * 1_000_000L
    private const val FADE_S = 0.5f

    fun square(src: Bitmap): Bitmap {
        val b = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        return if (b.width == SIDE && b.height == SIDE) b else Bitmap.createScaledBitmap(b, SIDE, SIDE, true)
    }

    private fun safe(stamp: String) = stamp.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "pressing" }

    /** Pictures/Ondelune; off the main thread. */
    fun saveImage(context: Context, bmp: Bitmap, stamp: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ondelune-pressing-${safe(stamp)}-${System.currentTimeMillis() / 1000L}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Ondelune")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        val ok = resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (!ok) resolver.delete(uri, null, null)
        ok
    }.getOrDefault(false)

    /** Movies/Ondelune; off the main thread. */
    fun saveVideo(context: Context, file: File, stamp: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ondelune-pressing-${safe(stamp)}-${System.currentTimeMillis() / 1000L}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Ondelune")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { out -> FileInputStream(file).use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (!ok) resolver.delete(uri, null, null)
        ok
    }.getOrDefault(false)

    private fun recapDir(context: Context) = File(context.cacheDir, "recap").apply { mkdirs() }

    fun imageShareUri(context: Context, bmp: Bitmap): Uri? = runCatching {
        val file = File(recapDir(context), "ondelune-pressing.png")
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }.getOrNull()

    fun fileUri(context: Context, file: File): Uri? = runCatching {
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

    // ------------------------------------------------------------ The video

    /**
     * Presses the looping video into cache/recap; null if the video itself cannot be made. Audio problems
     * (DRM, unsupported, missing file) only make it silent. Throws CancellationException when cancelled.
     */
    suspend fun pressVideo(context: Context, print: Bitmap, track: Track?, onProgress: (Float) -> Unit): File? {
        val clip: AacClip? = if (track == null) null else try {
            encodeClip(context, track)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            null
        }
        currentCoroutineContext().ensureActive()
        onProgress(0.15f)
        val out = File(recapDir(context), "ondelune-pressing.mp4")
        val tries = if (clip != null) listOf(clip, null) else listOf<AacClip?>(null)
        for (c in tries) {
            out.delete()
            try {
                encodeVideo(out, print, c, onProgress)
                if (out.length() > 0L) return out
            } catch (ce: CancellationException) {
                out.delete()
                throw ce
            } catch (t: Throwable) {
                out.delete()
            }
        }
        return null
    }

    private class AacClip(val format: MediaFormat, val data: List<ByteArray>, val pts: List<Long>, val flags: List<Int>)

    private class Opened(val codec: MediaCodec, val surface: Surface, val side: Int)

    private fun openVideoEncoder(): Opened {
        var last: Throwable? = null
        for (side in intArrayOf(1088, 1024, 720)) {
            var codec: MediaCodec? = null
            try {
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, side, side)
                fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                fmt.setInteger(MediaFormat.KEY_BIT_RATE, if (side >= 1024) 8_000_000 else 5_000_000)
                fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec = c
                c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val s = c.createInputSurface()
                c.start()
                return Opened(c, s, side)
            } catch (t: Throwable) {
                last = t
                runCatching { codec?.release() }
            }
        }
        throw last ?: IllegalStateException("no encoder")
    }

    private suspend fun encodeVideo(out: File, print: Bitmap, clip: AacClip?, onProgress: (Float) -> Unit) {
        val opened = openVideoEncoder()
        val enc = opened.codec
        val surface = opened.surface
        var muxer: MediaMuxer? = null
        var muxStarted = false
        try {
            val m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            val info = MediaCodec.BufferInfo()
            val audioInfo = MediaCodec.BufferInfo()
            var vTrack = -1
            var aTrack = -1
            var aNext = 0
            var vOut = 0
            val turntable = Turntable(print, opened.side)

            fun writeAudioUpTo(ptsUs: Long) {
                if (clip == null || aTrack < 0) return
                while (aNext < clip.data.size && clip.pts[aNext] <= ptsUs) {
                    val bytes = clip.data[aNext]
                    audioInfo.set(0, bytes.size, clip.pts[aNext], clip.flags[aNext])
                    m.writeSampleData(aTrack, ByteBuffer.wrap(bytes), audioInfo)
                    aNext++
                }
            }

            fun drain(eos: Boolean) {
                var idle = 0
                while (true) {
                    val idx = enc.dequeueOutputBuffer(info, if (eos) 10_000L else 1_000L)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!eos) return
                        idle++
                        if (idle > 300) return
                        continue
                    }
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxStarted) {
                            vTrack = m.addTrack(enc.outputFormat)
                            if (clip != null) aTrack = m.addTrack(clip.format)
                            m.start()
                            muxStarted = true
                        }
                        continue
                    }
                    if (idx < 0) continue
                    val buf = enc.getOutputBuffer(idx)
                    val config = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (buf != null && !config && info.size > 0 && muxStarted) {
                        // Surface frames carry wall-clock times; the loop is restamped at an even 30 fps.
                        val pts = vOut * 1_000_000L / FPS
                        vOut++
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        info.presentationTimeUs = pts
                        m.writeSampleData(vTrack, buf, info)
                        writeAudioUpTo(pts)
                    }
                    val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    enc.releaseOutputBuffer(idx, false)
                    if (end) return
                }
            }

            val total = FPS * SECONDS
            for (i in 0 until total) {
                currentCoroutineContext().ensureActive()
                val canvas = surface.lockHardwareCanvas()
                try {
                    turntable.draw(canvas, i / FPS.toFloat())
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(false)
                onProgress(0.15f + 0.8f * (i + 1) / total)
            }
            enc.signalEndOfInputStream()
            drain(true)
            if (!muxStarted || vOut == 0) throw IllegalStateException("no video frames")
            writeAudioUpTo(Long.MAX_VALUE)
            m.stop()
            muxStarted = false
            onProgress(1f)
        } finally {
            runCatching { enc.stop() }
            runCatching { enc.release() }
            runCatching { surface.release() }
            if (muxStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    /** One frame: the still print, the record ring turning beneath a still label, a gold sheen and dust. */
    private class Turntable(private val print: Bitmap, side: Int) {
        private val s = side.toFloat()
        private val c = s / 2f
        private val recR = s * PrintRing.record
        private val labR = s * PrintRing.label
        private val dst = RectF(0f, 0f, s, s)
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val ring = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(c, c, recR * 0.997f, Path.Direction.CW)
            addCircle(c, c, labR, Path.Direction.CW)
        }
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                c,
                c,
                intArrayOf(0x00F0D59A, 0x2EF0D59A, 0x00F0D59A, 0x00F0D59A, 0x22F0D59A, 0x00F0D59A),
                floatArrayOf(0f, 0.07f, 0.17f, 0.5f, 0.57f, 0.67f),
            )
        }
        private val dust = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF0D59A.toInt() }
        private val n = 46
        private val mx = FloatArray(n)
        private val my = FloatArray(n)
        private val mr = FloatArray(n)
        private val mp = FloatArray(n)
        private val mk = IntArray(n)

        init {
            val rnd = java.util.Random(1969L)
            for (i in 0 until n) {
                mx[i] = rnd.nextFloat() * s
                my[i] = rnd.nextFloat() * s
                mr[i] = (1.1f + rnd.nextFloat() * 2.2f) * s / SIDE
                mp[i] = rnd.nextFloat()
                mk[i] = 1 + rnd.nextInt(3)
            }
        }

        fun draw(canvas: Canvas, t: Float) {
            val loop = t / SECONDS
            canvas.drawColor(0xFF060407.toInt())
            canvas.drawBitmap(print, null, dst, bmpPaint)
            // One slow turn per loop, so the video repeats without a seam; the label never moves.
            canvas.save()
            canvas.clipPath(ring)
            canvas.rotate(360f * loop, c, c)
            canvas.drawBitmap(print, null, dst, bmpPaint)
            canvas.restore()
            canvas.save()
            canvas.clipPath(ring)
            sheen.alpha = (190 + 65 * sin(2.0 * PI * loop)).toInt().coerceIn(0, 255)
            canvas.drawCircle(c, c, recR, sheen)
            canvas.restore()
            for (i in 0 until n) {
                val w = sin(2.0 * PI * (mk[i] * loop + mp[i])).toFloat()
                if (w <= 0f) continue
                val a = w * w
                dust.alpha = (a * 46f).toInt()
                canvas.drawCircle(mx[i], my[i], mr[i] * 3.2f, dust)
                dust.alpha = (a * 210f).toInt()
                canvas.drawCircle(mx[i], my[i], mr[i], dust)
            }
        }
    }

    // ------------------------------------------------------------ The top song's moment

    /** 8 s of [track] from about 30% in, 0.5 s fades, AAC-LC stereo 192 kbps at 44.1 or 48 kHz. */
    private suspend fun encodeClip(context: Context, track: Track): AacClip? {
        val pcm = decodeClip(context, track) ?: return null
        return encodeAac(pcm.first, pcm.second)
    }

    /** Interleaved stereo 16-bit samples and their rate, faded in and out; null when it cannot be read. */
    private suspend fun decodeClip(context: Context, track: Track): Pair<ShortArray, Int>? {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            ex.setDataSource(context, track.uri, null)
            if (ex.drmInitData != null) return null
            var ti = -1
            var inFmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    ti = i
                    inFmt = f
                    break
                }
            }
            val fmt = inFmt ?: return null
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            ex.selectTrack(ti)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else track.durationMs * 1000L
            val startUs = if (durUs > CLIP_US * 2) min((durUs * 0.30).toLong(), durUs - CLIP_US) else 0L
            if (startUs > 0L) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // 16-bit integer PCM only, never float.
            fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val d = MediaCodec.createDecoderByType(mime)
            dec = d
            d.configure(fmt, null, null, 0)
            d.start()

            var rate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var out: ShortArray? = null
            var got = 0
            var need = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var guard = 0
            while (guard++ < 20_000) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val ii = d.dequeueInputBuffer(5_000L)
                    if (ii >= 0) {
                        val ib = d.getInputBuffer(ii)
                        val size = if (ib == null) -1 else ex.readSampleData(ib, 0)
                        if (size < 0) {
                            d.queueInputBuffer(ii, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            d.queueInputBuffer(ii, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = d.dequeueOutputBuffer(info, 5_000L)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = d.outputFormat
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT
                    ) return null
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    continue
                }
                if (oi < 0) continue
                if (rate <= 0 || ch <= 0) return null
                val o = out ?: ShortArray(rate * SECONDS * 2).also {
                    need = rate * SECONDS
                    out = it
                }
                val ob = d.getOutputBuffer(oi)
                if (ob != null && info.size > 0) {
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val frames = sb.remaining() / ch
                    val base = info.presentationTimeUs
                    var f = 0
                    while (f < frames && got < need) {
                        val tUs = base + f * 1_000_000L / rate
                        if (tUs >= startUs) {
                            val l = sb.get(f * ch)
                            val r = if (ch >= 2) sb.get(f * ch + 1) else l
                            o[got * 2] = l
                            o[got * 2 + 1] = r
                            got++
                        }
                        f++
                    }
                }
                val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                d.releaseOutputBuffer(oi, false)
                if (end || (need > 0 && got >= need)) break
            }
            val buf = out ?: return null
            if (got < rate * 2) return null
            var pcm = if (got * 2 == buf.size) buf else buf.copyOf(got * 2)
            var outRate = rate
            if (rate != 44100 && rate != 48000) {
                outRate = if (rate % 44100 == 0) 44100 else 48000
                pcm = resample(pcm, rate, outRate)
            }
            fade(pcm, outRate)
            return pcm to outRate
        } finally {
            runCatching { dec?.stop() }
            runCatching { dec?.release() }
            runCatching { ex.release() }
        }
    }

    private fun resample(src: ShortArray, from: Int, to: Int): ShortArray {
        val inFrames = src.size / 2
        val outFrames = max(1, (inFrames.toLong() * to / from).toInt())
        val dst = ShortArray(outFrames * 2)
        val step = from.toDouble() / to
        for (i in 0 until outFrames) {
            val pos = i * step
            val i0 = min(pos.toInt(), inFrames - 1)
            val i1 = min(i0 + 1, inFrames - 1)
            val fr = pos - i0
            for (k in 0..1) {
                val a = src[i0 * 2 + k]
                val b = src[i1 * 2 + k]
                dst[i * 2 + k] = (a + (b - a) * fr).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return dst
    }

    private fun fade(pcm: ShortArray, rate: Int) {
        val frames = pcm.size / 2
        val ramp = min((rate * FADE_S).toInt(), frames / 2).coerceAtLeast(1)
        for (i in 0 until frames) {
            val g = when {
                i < ramp -> i / ramp.toFloat()
                i >= frames - ramp -> (frames - 1 - i) / ramp.toFloat()
                else -> continue
            }
            pcm[i * 2] = (pcm[i * 2] * g).toInt().toShort()
            pcm[i * 2 + 1] = (pcm[i * 2 + 1] * g).toInt().toShort()
        }
    }

    private suspend fun encodeAac(pcm: ShortArray, rate: Int): AacClip? {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val frames = pcm.size / 2
            var pos = 0
            var inputDone = false
            var outFmt: MediaFormat? = null
            val data = ArrayList<ByteArray>()
            val pts = ArrayList<Long>()
            val flags = ArrayList<Int>()
            val info = MediaCodec.BufferInfo()
            var guard = 0
            while (guard++ < 10_000) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val ii = enc.dequeueInputBuffer(5_000L)
                    if (ii >= 0) {
                        val ib = enc.getInputBuffer(ii)
                        val t = pos * 1_000_000L / rate
                        val n = if (ib == null) 0 else min(min(ib.capacity() / 4, 1024), frames - pos)
                        if (ib == null || n <= 0) {
                            enc.queueInputBuffer(ii, 0, 0, t, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            ib.clear()
                            ib.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, pos * 2, n * 2)
                            enc.queueInputBuffer(ii, 0, n * 4, t, 0)
                            pos += n
                        }
                    }
                }
                val oi = enc.dequeueOutputBuffer(info, 5_000L)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outFmt = enc.outputFormat
                    continue
                }
                if (oi < 0) continue
                val ob = enc.getOutputBuffer(oi)
                val config = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (ob != null && !config && info.size > 0) {
                    val bytes = ByteArray(info.size)
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    ob.get(bytes)
                    data.add(bytes)
                    pts.add(info.presentationTimeUs)
                    flags.add(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                }
                val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                enc.releaseOutputBuffer(oi, false)
                if (end) break
            }
            val f = outFmt ?: return null
            if (data.isEmpty()) return null
            return AacClip(f, data, pts, flags)
        } finally {
            runCatching { enc.stop() }
            runCatching { enc.release() }
        }
    }
}
