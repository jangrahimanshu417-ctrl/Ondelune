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
import android.os.SystemClock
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

data class AuditProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val current: String = "",
    // 2.16.0: the last run ended before its last file (Cancel, Stop, the overnight window closing, the app killed).
    val stopped: Boolean = false,
) {
    /** 2.16.0: "Stopped · 312 of 2,400 checked" for a run cut short; null while running or after a complete run. */
    fun stoppedLine(): String? =
        if (stopped && !running) "Stopped · ${"%,d".format(done)} of ${"%,d".format(total)} checked" else null
}

/** 2.16.0: the last audit run (saved with the results). [endedAt] is 0 while it runs or when it was cut off by a kill. */
data class AuditRun(val startedAt: Long = 0L, val endedAt: Long = 0L, val done: Int = 0, val total: Int = 0, val complete: Boolean = false)

/** 2.16.0: everything a report needs, in one read (see [LibraryAudit.summary]). */
data class AuditSummary(
    /** Files with a saved result (FLAC only: the audit reads FLAC). */
    val checked: Int,
    val intact: Int,
    val damaged: Int,
    val noSignature: Int,
    /** Could not be opened or read. */
    val notRead: Int,
    val trueMaster: Int,
    val from16Bit: Int,
    val fromLowerRate: Int,
    /** Damaged, not read, or not a true master; sorted by title. */
    val issues: List<AuditResult>,
    /** When the last run ended (or started, when it never ended), else the newest result's time; 0 = never audited. */
    val lastRunAt: Long,
    val lastRun: AuditRun,
)

/** 2.16.0: one run's own stop switch, so the overnight job can never stop the user's run (finding 7). */
class AuditToken(val byUser: Boolean) {
    @Volatile
    var cancelled = false
        private set

    fun cancel() {
        cancelled = true
    }
}

object LibraryAudit {
    private const val FILE = "library_audit.json"
    private const val JOB_ID = 0x0D1A0D17

    val progress = MutableStateFlow(AuditProgress())

    /** Bumped when results change, so badges and the settings group recompose. */
    val version = mutableIntStateOf(0)

    private val lock = Any()
    private val byKey = HashMap<String, AuditResult>()
    private val byUri = HashMap<String, AuditResult>()

    // 2.16.0: files deleted in this session (guarded by [lock]); a run with an older track list skips them instead of listing them unread.
    private val forgotten = HashSet<String>()
    private val loaded = AtomicBoolean(false)

    // 2.15.0: released once the cached results are in memory, so an audit started during warm() waits for them.
    private val loadDone = CountDownLatch(1)
    private val running = AtomicBoolean(false)

    // 2.16.0: the running run's token (replaces the one shared cancel flag).
    @Volatile
    private var active: AuditToken? = null

    // 2.16.0: the tracks handed to runNow, picked up by the service's run (null = the whole library).
    @Volatile
    private var pendingTracks: List<Track>? = null

    @Volatile
    private var lastRun = AuditRun()

    private val saveLock = Any()
    private const val SAVE_MS = 2000L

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

    /** 2.16.0: the saved results file (card BACKUP). */
    fun file(context: Context): File = File(context.filesDir, FILE)

    /**
     * 2.16.0: re-reads [file] after a restore. Merged, never replaced: per file the newer result wins (and the later
     * last run), so a restore during a running audit keeps the run's newer results and the run's own saves keep the
     * restored newer ones. When memory holds anything newer than the file, the file is rewritten at once.
     */
    fun reload(context: Context) {
        val app = context.applicationContext
        loaded.set(true)
        val newerHere = runCatching { load(app) }.getOrDefault(false)
        loadDone.countDown()
        if (newerHere) runCatching { save(app) }
        if (!running.get()) progress.value = restingProgress()
        version.intValue = version.intValue + 1
    }

    /**
     * 2.16.0: a restore's write of [file] and the [reload] after it, with no audit save in between (a running
     * audit's save could otherwise overwrite the restored file before it is read). [write] returns true when it
     * changed the file; then the file is merged into memory.
     */
    fun restoreFile(context: Context, write: (File) -> Boolean) {
        synchronized(saveLock) {
            if (write(file(context))) reload(context)
        }
    }

    /** 2.16.0: counts, issues and the last run in one read, for the audit report. */
    fun summary(): AuditSummary {
        val all = results()
        val issues = all.filter {
            it.seal == AuditSeal.DAMAGED || it.seal == AuditSeal.NOT_CHECKED ||
                it.master == AuditMaster.FROM_16_BIT || it.master == AuditMaster.FROM_LOWER_RATE
        }.sortedBy { it.title.lowercase() }
        val run = lastRun
        val at = when {
            run.endedAt > 0L -> run.endedAt
            run.startedAt > 0L -> run.startedAt
            else -> all.maxOfOrNull { it.at } ?: 0L
        }
        return AuditSummary(
            checked = all.size,
            intact = all.count { it.seal == AuditSeal.INTACT },
            damaged = all.count { it.seal == AuditSeal.DAMAGED },
            noSignature = all.count { it.seal == AuditSeal.NO_SIGNATURE },
            notRead = all.count { it.seal == AuditSeal.NOT_CHECKED },
            trueMaster = all.count { it.master == AuditMaster.TRUE_MASTER },
            from16Bit = all.count { it.master == AuditMaster.FROM_16_BIT },
            fromLowerRate = all.count { it.master == AuditMaster.FROM_LOWER_RATE },
            issues = issues,
            lastRunAt = at,
            lastRun = run,
        )
    }

    /** 2.16.0: tracks per format ("FLAC", "MP3", …, from [Track.codec]), most first. */
    fun formatCounts(tracks: List<Track>): List<Pair<String, Int>> =
        tracks.groupingBy { it.codec }.eachCount().toList().sortedByDescending { it.second }

    /** 2.16.0: tracks per quality tier, in this order: "Hi-res" (lossless above 16-bit or 48 kHz), "CD quality" (other lossless), "Lossy". */
    fun qualityCounts(tracks: List<Track>): List<Pair<String, Int>> {
        var hi = 0
        var cd = 0
        var lossy = 0
        for (t in tracks) {
            when {
                !t.isLossless -> lossy++
                (t.bits ?: 0) > 16 || (t.sampleRate ?: 0) > 48000 || t.codec == "DSD" -> hi++
                else -> cd++
            }
        }
        return listOf("Hi-res" to hi, "CD quality" to cd, "Lossy" to lossy)
    }

    /** From the Settings Cancel button (and the service's Stop): stops the run going, whoever started it. */
    fun cancel() {
        active?.cancel()
        AnalysisService.cancelJob(AnalysisService.AUDIT)
    }

    /** 2.16.0: the overnight job's stop — only ever stops the job's own run, never the user's. */
    internal fun cancelJobRun(token: AuditToken?) {
        token?.cancel()
    }

    /**
     * From the Settings button: [tracks] (or the whole library when null) in the "Library care" foreground service,
     * so it runs to the end with the screen off or the app swiped away. 2.16.0: was a bare thread (finding 6).
     */
    fun runNow(context: Context, tracks: List<Track>?) {
        pendingTracks = tracks
        AnalysisService.start(context, AnalysisService.AUDIT)
    }

    /**
     * 2.16.0: the user's run, on AnalysisService's thread, with its own token. An overnight run going is stopped first
     * (it saves; files it finished are not read again), so unplugging or waking the phone can no longer stop this one.
     */
    internal fun runUser(context: Context, shouldStop: () -> Boolean, onProgress: (Int, Int) -> Unit): Boolean {
        val token = AuditToken(true)
        active?.takeIf { !it.byUser }?.cancel()
        val until = SystemClock.elapsedRealtime() + 30_000L
        while (running.get() && SystemClock.elapsedRealtime() < until) {
            if (shouldStop()) return false
            // Again each time: an overnight run that was just starting may have set its token after the first look.
            active?.takeIf { !it.byUser }?.cancel()
            Thread.sleep(100L)
        }
        val tracks = pendingTracks
        pendingTracks = null
        return run(context, tracks, token, shouldStop, onProgress)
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

    /**
     * Blocking: audits every FLAC in [tracks] that is new or changed. Returns false when stopped ([token] cancelled or
     * [shouldStop]). 2.16.0: each caller passes its own [token]; progress is saved every ~2 s and on stop, and a run
     * cut short is published (and saved) as stopped at the file it reached, never as complete (finding 8).
     */
    fun run(
        context: Context,
        tracks: List<Track>?,
        token: AuditToken = AuditToken(false),
        shouldStop: () -> Boolean = { false },
        onProgress: ((Int, Int) -> Unit)? = null,
    ): Boolean {
        if (!running.compareAndSet(false, true)) return true
        active = token
        val stop = { token.cancelled || shouldStop() }
        var started = false
        var completed = false
        var reached = 0
        var total = 0
        try {
            ensureLoaded(context)
            if (stop()) return false
            val all = tracks ?: runCatching { LibraryRepository.load(context).tracks }.getOrNull() ?: return true
            val flacs = all.filter { isFlac(it) }
            total = flacs.size
            started = true
            lastRun = AuditRun(startedAt = System.currentTimeMillis(), done = 0, total = total)
            progress.value = AuditProgress(true, 0, total)
            onProgress?.invoke(0, total)
            var lastSave = SystemClock.elapsedRealtime()
            for ((i, t) in flacs.withIndex()) {
                if (stop()) return false
                progress.value = AuditProgress(true, i, total, t.title)
                onProgress?.invoke(i, total)
                val mtime = modifiedTime(context, t.uri) ?: t.dateAdded
                val key = "${t.uri}|${t.sizeBytes}|$mtime"
                val skip = synchronized(lock) { byKey[key] != null || t.uri.toString() in forgotten }
                if (!skip) {
                    val r = try {
                        auditOne(context, t, key, stop)
                    } catch (cancelled: CancelledAudit) {
                        return false
                    } catch (e: Throwable) {
                        AuditResult(key, t.uri.toString(), t.title, t.artist, AuditSeal.NOT_CHECKED, AuditMaster.NOT_CHECKED, 0, "could not be opened", System.currentTimeMillis())
                    }
                    synchronized(lock) {
                        if (r.uri !in forgotten) {
                            byUri[r.uri]?.let { old -> byKey.remove(old.key) }
                            byKey[key] = r
                            byUri[r.uri] = r
                        }
                    }
                    version.intValue = version.intValue + 1
                }
                reached = i + 1
                // 2.16.0: saved every ~2 s (was every 20 new files: a kill lost up to 19 results).
                val now = SystemClock.elapsedRealtime()
                if (now - lastSave >= SAVE_MS) {
                    lastSave = now
                    lastRun = lastRun.copy(done = reached)
                    runCatching { save(context) }
                }
            }
            // Forget files no longer in the library.
            val live = all.mapTo(HashSet()) { it.uri.toString() }
            synchronized(lock) {
                val gone = byUri.keys.filter { it !in live }
                gone.forEach { u -> byUri.remove(u)?.let { byKey.remove(it.key) } }
            }
            completed = true
            reached = total
            return true
        } finally {
            if (started) {
                lastRun = lastRun.copy(endedAt = System.currentTimeMillis(), done = reached, total = total, complete = completed)
                onProgress?.invoke(reached, total)
            }
            runCatching { save(context) }
            version.intValue = version.intValue + 1
            progress.value = restingProgress()
            if (active === token) active = null
            running.set(false)
        }
    }

    /** 2.16.0: what the UI shows between runs: the last run's reach, marked stopped when it did not finish. */
    private fun restingProgress(): AuditProgress {
        val r = lastRun
        return AuditProgress(false, r.done, r.total, "", stopped = r.startedAt > 0L && !r.complete)
    }

    /**
     * 2.16.0: a file that was deleted (Break the record) leaves the results at once — out of Findings and the
     * "N damaged" count — instead of at the end of the next full audit (finding 9). Saved off the main thread.
     */
    fun forget(context: Context, uri: String) {
        val app = context.applicationContext
        synchronized(lock) {
            forgotten += uri
            byUri.remove(uri)?.also { byKey.remove(it.key) }
        } ?: return
        version.intValue = version.intValue + 1
        Thread({ runCatching { save(app) } }, "ondelune-audit-save").start()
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

    /** Merges the saved file into memory (newer per file wins). True when memory holds something newer than the file. */
    private fun load(context: Context): Boolean {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return false
        val root = JSONObject(f.readText())
        var newerHere = false
        // 2.16.0: the last run, so a run cut off by a kill still reads "Stopped · N of M checked" after a restart.
        val fileRun = root.optJSONObject("lastRun")?.let { o ->
            AuditRun(o.optLong("startedAt"), o.optLong("endedAt"), o.optInt("done"), o.optInt("total"), o.optBoolean("complete"))
        }
        if (fileRun != null && fileRun.startedAt > lastRun.startedAt) {
            lastRun = fileRun
            if (!running.get()) progress.value = restingProgress()
        } else if (lastRun.startedAt > (fileRun?.startedAt ?: 0L)) {
            newerHere = true
        }
        val arr = root.optJSONArray("results") ?: JSONArray()
        val list = ArrayList<AuditResult>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list += fromJson(o)
        }
        synchronized(lock) {
            val inFile = HashMap<String, Long>(list.size * 2)
            for (r in list) {
                if (r.key.isEmpty() || r.uri.isEmpty() || r.uri in forgotten) continue
                inFile[r.uri] = maxOf(inFile[r.uri] ?: Long.MIN_VALUE, r.at)
                // 2.6.0: a newer result already in memory (a restore that ran first, a running audit) is kept.
                val cur = byUri[r.uri]
                if (cur != null && cur.at >= r.at) continue
                // 2.16.0: the replaced result's key goes too (it could make a run skip a file that changed).
                if (cur != null) byKey.remove(cur.key)
                byKey[r.key] = r
                byUri[r.uri] = r
            }
            if (!newerHere) newerHere = byUri.values.any { v -> (inFile[v.uri] ?: Long.MIN_VALUE) < v.at }
        }
        return newerHere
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

    // 2.16.0: one writer at a time (the run, forget() and a backup merge share the .tmp file).
    private fun save(context: Context) = synchronized(saveLock) { saveLocked(context) }

    private fun saveLocked(context: Context) {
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
        val r = lastRun
        val root = JSONObject().put("version", 1).put("results", arr)
        if (r.startedAt > 0L) {
            root.put(
                "lastRun",
                JSONObject().put("startedAt", r.startedAt).put("endedAt", r.endedAt).put("done", r.done)
                    .put("total", r.total).put("complete", r.complete),
            )
        }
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
    // 2.16.0: this job's own token: onStopJob stops only the job's run, never a run the user started (finding 7).
    @Volatile
    private var token: AuditToken? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        val t = AuditToken(false)
        token = t
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            val finished = runCatching { LibraryAudit.run(app, null, t) }.getOrDefault(true)
            runCatching { jobFinished(params, !finished) }
        }, "ondelune-audit-job").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        LibraryAudit.cancelJobRun(token)
        return true
    }
}
