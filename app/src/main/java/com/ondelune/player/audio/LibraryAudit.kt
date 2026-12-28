package com.ondelune.player.audio

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import androidx.compose.runtime.mutableIntStateOf
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.library.Track
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * v0.9.5 T11: the library audit. For every FLAC file: re-decode it with the certificate's own integer decoder
 * (FlacReference, never float, never MediaCodec) and compare with the MD5 signature in STREAMINFO (Intact /
 * Damaged / No signature); for files that claim more than 16 bits or more than 48 kHz, look for a counterfeit
 * master (low bits never used → upscaled from 16-bit; an empty band above the old Nyquist → upsampled).
 * Runs on one lowest-priority thread, cancellable, from Settings or overnight (charging + idle, JobScheduler).
 * Results are cached per file (uri + size + modified time) in filesDir/library_audit.json, so re-runs only read
 * new or changed files. Never touches playback.
 */

enum class AuditSeal { INTACT, DAMAGED, NO_SIGNATURE, NOT_CHECKED }

enum class AuditMaster { TRUE_MASTER, FROM_16_BIT, FROM_LOWER_RATE, NOT_CHECKED }

data class AuditResult(
    val key: String,
    val uri: String,
    val title: String,
    val artist: String,
    val seal: AuditSeal,
    val master: AuditMaster,
    /** For [AuditMaster.FROM_LOWER_RATE]: the likely original rate (44100 or 48000). */
    val fromRate: Int,
    val note: String,
    val at: Long,
) {
    /** Classy, never alarming wording. */
    fun masterLine(): String? = when (master) {
        AuditMaster.FROM_16_BIT -> "Not a true master · upscaled from 16-bit"
        AuditMaster.FROM_LOWER_RATE -> "Not a true master · upsampled from ${khz(fromRate)}"
        else -> null
    }

    fun sealLine(): String = when (seal) {
        AuditSeal.INTACT -> "Intact · the signature matches"
        AuditSeal.DAMAGED -> "Damaged · the pressing differs from its signature"
        AuditSeal.NO_SIGNATURE -> "No signature · the file was pressed without one"
        AuditSeal.NOT_CHECKED -> "Not read" + if (note.isNotBlank()) " · $note" else ""
    }
}

data class AuditProgress(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val current: String = "")

object LibraryAudit {
    private const val FILE = "library_audit.json"
    private const val JOB_ID = 0x0D1A0D17

    val progress = MutableStateFlow(AuditProgress())

    /** Bumped when results change, so badges and the settings group recompose. */
    val version = mutableIntStateOf(0)

    private val lock = Any()
    private val byKey = HashMap<String, AuditResult>()
    private val byUri = HashMap<String, AuditResult>()
    private val loaded = AtomicBoolean(false)

    // 2.15.0: released once the cached results are in memory, so an audit started during warm() waits for them.
    private val loadDone = CountDownLatch(1)
    private val running = AtomicBoolean(false)

    @Volatile
    private var cancelFlag = false

    /** Loads the cached results once, off the main thread. */
    fun warm(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            runCatching { load(app) }
            loadDone.countDown()
            version.intValue = version.intValue + 1
        }, "ondelune-audit-load").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** True when this file was found to be a counterfeit master (for the hi-res badge's faint mark). */
    fun notTrueMaster(uri: String): Boolean {
        val r = synchronized(lock) { byUri[uri] } ?: return false
        return r.master == AuditMaster.FROM_16_BIT || r.master == AuditMaster.FROM_LOWER_RATE
    }

    fun results(): List<AuditResult> = synchronized(lock) { byUri.values.toList() }

    fun isRunning(): Boolean = running.get()

    fun cancel() {
        cancelFlag = true
    }

    /** From the Settings button: a lowest-priority thread over [tracks] (or the whole library when null). */
    fun runNow(context: Context, tracks: List<Track>?) {
        val app = context.applicationContext
        if (running.get()) return
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            runCatching { run(app, tracks) }
        }, "ondelune-audit").start()
    }

    /** Schedules the overnight audit (charging + idle). Called from the Application; idempotent. */
    fun schedule(context: Context) {
        val js = context.getSystemService(JobScheduler::class.java) ?: return
        if (js.getPendingJob(JOB_ID) != null) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, LibraryAuditJob::class.java))
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setPeriodic(24L * 60L * 60L * 1000L)
            .build()
        js.schedule(info)
    }

    /** Blocking: audits every FLAC in [tracks] that is new or changed. Returns false when cancelled. */
    fun run(context: Context, tracks: List<Track>?): Boolean {
        if (!running.compareAndSet(false, true)) return true
        cancelFlag = false
        try {
            ensureLoaded(context)
            val all = tracks ?: runCatching { LibraryRepository.load(context).tracks }.getOrNull() ?: return true
            val flacs = all.filter { isFlac(it) }
            progress.value = AuditProgress(true, 0, flacs.size)
            var sinceSave = 0
            flacs.forEachIndexed { i, t ->
                if (cancelFlag) return false
                progress.value = AuditProgress(true, i, flacs.size, t.title)
                val mtime = modifiedTime(context, t.uri) ?: t.dateAdded
                val key = "${t.uri}|${t.sizeBytes}|$mtime"
                val cached = synchronized(lock) { byKey[key] }
                if (cached == null) {
                    val r = try {
                        auditOne(context, t, key) { cancelFlag }
                    } catch (cancelled: CancelledAudit) {
                        return false
                    } catch (e: Throwable) {
                        AuditResult(key, t.uri.toString(), t.title, t.artist, AuditSeal.NOT_CHECKED, AuditMaster.NOT_CHECKED, 0, "could not be opened", System.currentTimeMillis())
                    }
                    synchronized(lock) {
                        byUri[r.uri]?.let { old -> byKey.remove(old.key) }
                        byKey[key] = r
                        byUri[r.uri] = r
                    }
                    version.intValue = version.intValue + 1
                    if (++sinceSave >= 20) {
                        sinceSave = 0
                        runCatching { save(context) }
                    }
                }
            }
            // Forget files no longer in the library.
            val live = all.mapTo(HashSet()) { it.uri.toString() }
            synchronized(lock) {
                val gone = byUri.keys.filter { it !in live }
                gone.forEach { u -> byUri.remove(u)?.let { byKey.remove(it.key) } }
            }
            return true
        } finally {
            runCatching { save(context) }
            version.intValue = version.intValue + 1
            progress.value = AuditProgress(false, progress.value.total, progress.value.total)
            running.set(false)
        }
    }

    /** 2.15.0: loads the cache here, or waits (bounded, never on the main thread) for warm()'s load to finish. */
    private fun ensureLoaded(context: Context) {
        if (loaded.compareAndSet(false, true)) {
            runCatching { load(context) }
            loadDone.countDown()
        } else if (Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { loadDone.await(15, TimeUnit.SECONDS) }
        }
    }

    private fun isFlac(t: Track): Boolean =
        (t.mime?.lowercase()?.contains("flac") == true) || t.fileName.lowercase().endsWith(".flac")

    private fun modifiedTime(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    private class CancelledAudit : RuntimeException()

    // ------------------------------------------------------------------ one file

    private fun auditOne(context: Context, t: Track, key: String, cancelled: () -> Boolean): AuditResult {
        val signature = readSignature(context, t.uri)
        val noSig = signature == null || signature.all { it == 0.toByte() }
        val ref = FlacReference(context, t.uri)
        var seal = AuditSeal.NOT_CHECKED
        var master = AuditMaster.NOT_CHECKED
        var fromRate = 0
        var note = ""
        try {
            val info = ref.open()
            val bits = info.bits
            val bytesPer = (bits + 7) / 8
            val md5 = MessageDigest.getInstance("MD5")
            val checkBits = bits > 16
            val checkRate = info.rate > 48000
            val lowShift = if (checkBits) bits - 16 else 0
            val lowMask = if (checkBits) (1L shl lowShift) - 1L else 0L
            var lowFirst = Long.MIN_VALUE
            var lowConstant = true
            val spec = if (checkRate) Spectrum(info) else null
            val dec = FlacFrameDecoder(info)
            val r = ref.reader(info.audioStart)
            var decoded = 0L
            var frameIdx = 0L
            var damaged = false
            var buf = ByteArray(0)
            try {
                while (info.totalSamples <= 0L || decoded < info.totalSamples) {
                    if (cancelled()) throw CancelledAudit()
                    if (!dec.decodeFrame(r)) break
                    val h = dec.header
                    val n = h.blockSize
                    val ch = h.channels
                    val need = n * ch * bytesPer
                    if (buf.size < need) buf = ByteArray(need)
                    var p = 0
                    for (i in 0 until n) {
                        for (c in 0 until ch) {
                            val s = dec.channel(c)[i]
                            var v = s
                            for (b in 0 until bytesPer) {
                                buf[p++] = (v and 0xFF).toByte()
                                v = v shr 8
                            }
                            if (checkBits && lowConstant) {
                                val low = s and lowMask
                                if (lowFirst == Long.MIN_VALUE) lowFirst = low else if (low != lowFirst) lowConstant = false
                            }
                        }
                    }
                    md5.update(buf, 0, need)
                    spec?.offer(dec, n, ch, bits, frameIdx)
                    decoded += n
                    frameIdx++
                }
            } catch (e: CancelledAudit) {
                throw e
            } catch (e: FlacError) {
                damaged = true
                note = e.message ?: ""
            } catch (e: java.io.EOFException) {
                damaged = true
                note = "shorter than its header says"
            } catch (unreadable: IOException) {
                return AuditResult(key, t.uri.toString(), t.title, t.artist, AuditSeal.NOT_CHECKED, AuditMaster.NOT_CHECKED, 0, "could not be read", System.currentTimeMillis())
            }
            if (info.totalSamples > 0L && decoded < info.totalSamples && !damaged) {
                damaged = true
                note = "shorter than its header says"
            }
            seal = when {
                damaged -> AuditSeal.DAMAGED
                noSig -> AuditSeal.NO_SIGNATURE
                md5.digest().contentEquals(signature) -> AuditSeal.INTACT
                else -> AuditSeal.DAMAGED
            }
            if (!damaged && decoded > 0L) {
                master = AuditMaster.TRUE_MASTER
                if (checkBits && lowConstant && lowFirst != Long.MIN_VALUE) {
                    master = AuditMaster.FROM_16_BIT
                } else if (spec != null) {
                    val from = spec.upsampledFrom()
                    if (from > 0) {
                        master = AuditMaster.FROM_LOWER_RATE
                        fromRate = from
                    }
                }
            }
        } catch (e: CancelledAudit) {
            throw e
        } catch (e: FlacError) {
            seal = AuditSeal.NOT_CHECKED
            note = e.message ?: "not readable"
        } finally {
            ref.close()
        }
        return AuditResult(key, t.uri.toString(), t.title, t.artist, seal, master, fromRate, note, System.currentTimeMillis())
    }

    /** The 16-byte MD5 from STREAMINFO (after an optional ID3v2 tag), or null. */
    private fun readSignature(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            val ins = DataInputStream(raw.buffered())
            val head = ByteArray(4)
            ins.readFully(head)
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                val rest = ByteArray(6)
                ins.readFully(rest)
                val flags = rest[1].toInt() and 0xFF
                var size = 0L
                for (k in 2 until 6) size = (size shl 7) or (rest[k].toLong() and 0x7F)
                if ((flags and 0x10) != 0) size += 10L
                var left = size
                while (left > 0L) {
                    val s = ins.skip(left)
                    if (s <= 0L) {
                        if (ins.read() < 0) return@use null
                        left--
                    } else {
                        left -= s
                    }
                }
                ins.readFully(head)
            }
            if (String(head, Charsets.ISO_8859_1) != "fLaC") return@use null
            val blockHead = ByteArray(4)
            ins.readFully(blockHead)
            if ((blockHead[0].toInt() and 0x7F) != 0) return@use null
            val si = ByteArray(34)
            ins.readFully(si)
            si.copyOfRange(18, 34)
        }
    }.getOrNull()

    // ------------------------------------------------------------------ spectrum (analysis only)

    /** Averages a power spectrum over up to [MAX_WINDOWS] windows spread through the file. */
    private class Spectrum(private val info: FlacInfo) {
        private val n: Int
        private val power: DoubleArray
        private val window: DoubleArray
        private val re: DoubleArray
        private val im: DoubleArray
        private val stride: Long
        var windows = 0
            private set

        init {
            var size = 1
            while (size * 2 <= maxOf(1024, minOf(info.maxBlock, 8192))) size *= 2
            n = size
            power = DoubleArray(n / 2)
            window = DoubleArray(n) { 0.5 - 0.5 * cos(2.0 * PI * it / (n - 1)) }
            re = DoubleArray(n)
            im = DoubleArray(n)
            val frames = if (info.totalSamples > 0L && info.maxBlock > 0) info.totalSamples / info.maxBlock else 4000L
            stride = maxOf(1L, frames / (MAX_WINDOWS + 1))
        }

        fun offer(dec: FlacFrameDecoder, blockSize: Int, channels: Int, bits: Int, frameIdx: Long) {
            if (windows >= MAX_WINDOWS || frameIdx % stride != stride / 2 || blockSize < n) return
            val scale = 1.0 / (1L shl (bits - 1)).toDouble()
            var energy = 0.0
            val c0 = dec.channel(0)
            val c1 = if (channels > 1) dec.channel(1) else c0
            for (i in 0 until n) {
                val x = (c0[i] + c1[i]) * 0.5 * scale
                energy += x * x
                re[i] = x * window[i]
                im[i] = 0.0
            }
            if (energy / n < 1e-8) return // near silence says nothing
            fft(re, im)
            for (k in 0 until n / 2) power[k] += re[k] * re[k] + im[k] * im[k]
            windows++
        }

        /** 44100 or 48000 when the band above that rate's Nyquist is empty next to the band just below it; else 0. */
        fun upsampledFrom(): Int {
            if (windows < 4) return 0
            val rate = info.rate
            val fs0 = if (rate % 44100 == 0) 44100 else 48000
            val hz = rate.toDouble() / n
            fun band(lo: Double, hi: Double): Double {
                val a = (lo / hz).toInt().coerceIn(1, power.size - 1)
                val b = (hi / hz).toInt().coerceIn(a + 1, power.size)
                var s = 0.0
                for (k in a until b) s += power[k]
                return s / (b - a)
            }
            val below = band(0.40 * fs0, 0.45 * fs0)
            val above = band(0.52 * fs0, minOf(0.62 * fs0, 0.45 * rate))
            if (below <= 0.0) return 0
            // A cliff of more than 45 dB right at the old Nyquist: the file was made at the lower rate.
            return if (above < below * 3.2e-5) fs0 else 0
        }

        companion object {
            const val MAX_WINDOWS = 48

            fun fft(re: DoubleArray, im: DoubleArray) {
                val n = re.size
                var j = 0
                for (i in 1 until n) {
                    var bit = n shr 1
                    while ((j and bit) != 0) {
                        j = j xor bit
                        bit = bit shr 1
                    }
                    j = j xor bit
                    if (i < j) {
                        val tr = re[i]; re[i] = re[j]; re[j] = tr
                        val ti = im[i]; im[i] = im[j]; im[j] = ti
                    }
                }
                var len = 2
                while (len <= n) {
                    val ang = -2.0 * PI / len
                    val wr = cos(ang)
                    val wi = sin(ang)
                    var i = 0
                    while (i < n) {
                        var cr = 1.0
                        var ci = 0.0
                        for (k in 0 until len / 2) {
                            val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                            val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                            re[i + k + len / 2] = re[i + k] - ar
                            im[i + k + len / 2] = im[i + k] - ai
                            re[i + k] += ar
                            im[i + k] += ai
                            val nr = cr * wr - ci * wi
                            ci = cr * wi + ci * wr
                            cr = nr
                        }
                        i += len
                    }
                    len = len shl 1
                }
            }
        }
    }

    // ------------------------------------------------------------------ cache

    private fun fromJson(o: JSONObject) = AuditResult(
        key = o.optString("key"),
        uri = o.optString("uri"),
        title = o.optString("title"),
        artist = o.optString("artist"),
        seal = runCatching { AuditSeal.valueOf(o.optString("seal")) }.getOrDefault(AuditSeal.NOT_CHECKED),
        master = runCatching { AuditMaster.valueOf(o.optString("master")) }.getOrDefault(AuditMaster.NOT_CHECKED),
        fromRate = o.optInt("fromRate"),
        note = o.optString("note"),
        at = o.optLong("at"),
    )

    private fun load(context: Context) {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return
        val arr = JSONObject(f.readText()).optJSONArray("results") ?: return
        val list = ArrayList<AuditResult>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list += fromJson(o)
        }
        synchronized(lock) {
            for (r in list) {
                if (r.key.isEmpty() || r.uri.isEmpty()) continue
                // 2.6.0: a newer result already in memory (a restore that ran first) is kept.
                val cur = byUri[r.uri]
                if (cur != null && cur.at >= r.at) continue
                byKey[r.key] = r
                byUri[r.uri] = r
            }
        }
    }

    /** 2.6.0: the audit history for a backup (the saved results as they are), or null when there is none. */
    fun exportForBackup(context: Context): JSONArray? {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()).optJSONArray("results") }.getOrNull()
    }

    /** 2.6.0: a backup's audit history merged in: per file, the newer check wins; nothing here is removed. */
    fun mergeFromBackup(context: Context, arr: JSONArray) {
        ensureLoaded(context)
        val list = ArrayList<AuditResult>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            runCatching { fromJson(o) }.getOrNull()?.let { list += it }
        }
        var changed = false
        synchronized(lock) {
            for (r in list) {
                if (r.key.isEmpty() || r.uri.isEmpty()) continue
                val cur = byUri[r.uri]
                if (cur != null && cur.at >= r.at) continue
                if (cur != null) byKey.remove(cur.key)
                byKey[r.key] = r
                byUri[r.uri] = r
                changed = true
            }
        }
        if (changed) {
            save(context)
            version.intValue = version.intValue + 1
        }
    }

    private fun save(context: Context) {
        val arr = JSONArray()
        synchronized(lock) {
            for (r in byUri.values) {
                arr.put(
                    JSONObject()
                        .put("key", r.key).put("uri", r.uri).put("title", r.title).put("artist", r.artist)
                        .put("seal", r.seal.name).put("master", r.master.name).put("fromRate", r.fromRate)
                        .put("note", r.note).put("at", r.at),
                )
            }
        }
        val root = JSONObject().put("version", 1).put("results", arr)
        val tmp = File(context.filesDir, "$FILE.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(File(context.filesDir, FILE))) {
            File(context.filesDir, FILE).writeText(root.toString())
            tmp.delete()
        }
    }
}

/** The overnight audit: JobScheduler runs it while the phone charges and sleeps; stopped the moment either ends. */
class LibraryAuditJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            val finished = runCatching { LibraryAudit.run(app, null) }.getOrDefault(true)
            runCatching { jobFinished(params, !finished) }
        }, "ondelune-audit-job").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        LibraryAudit.cancel()
        return true
    }
}
