package com.ondelune.player.mood

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ondelune.player.Prefs
import com.ondelune.player.audio.AnalysisService
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.library.Track
import com.ondelune.player.store.MoodFeatures
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [done] counts tracks with a reading (failed ones included) out of [total] tracks in the library.
 * 2.16.0: [resting] — a charging run is between batches (still [running] while the next batch starts) or waits for
 * the charger; [user] — the run is the user's "Listen now" (AnalysisService), charging runs are false;
 * [lowBattery] — a "Listen now" run did not start or paused because the battery is low (it continues while charging).
 */
data class MoodProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val resting: Boolean = false,
    val user: Boolean = false,
    val lowBattery: Boolean = false,
)

/** Listens to the library while the phone charges, a batch at a time, saving after every track. */
class MoodWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    // 2.16.0: set by work() when this batch ended with tracks left; the follow-up is enqueued after busy is released.
    private var continueAfter = false

    // v2.2.0 final3: one analysis at a time per process (PERIODIC/ONCE/_next may start together); a run that
    // finds one going simply succeeds and leaves the progress to it (the running one schedules continueLater).
    override suspend fun doWork(): Result {
        // 2.16.0: a "Listen now" run (AnalysisService) owns the whole library; a charging run steps aside at once.
        if (MoodRunner.claimed()) return Result.success()
        if (!MoodRunner.busy.compareAndSet(false, true)) return Result.success()
        val result = try {
            work()
        } finally {
            MoodRunner.busy.set(false)
        }
        // 2.16.0: enqueued once busy is free, so the next batch can start right away (no 2-minute gap).
        if (continueAfter) MoodScheduler.continueLater(applicationContext)
        return result
    }

    private suspend fun work(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (!MoodRunner.hasPermission(ctx)) return@withContext Result.success()
        val plan = MoodRunner.plan(ctx) ?: return@withContext Result.retry()
        var done = plan.done
        // 2.15.0: time-based batch — stop and continue later after BATCH_MS, well inside WorkManager's 10-minute limit;
        // HARD_STOP_MS aborts a decode still running near the limit (that track is not recorded as failed).
        val started = SystemClock.elapsedRealtime()
        val hardStop = { isStopped || MoodRunner.claimed() || SystemClock.elapsedRealtime() - started > HARD_STOP_MS }
        var more = false
        MoodScheduler.progress.value = MoodProgress(true, done, plan.total)
        try {
            for (t in plan.work) {
                if (isStopped || MoodRunner.claimed()) { more = true; break }
                if (SystemClock.elapsedRealtime() - started > BATCH_MS) { more = true; break }
                val step = MoodRunner.analyseOne(ctx, t, plan.retries, hardStop)
                if (step == MoodRunner.Step.STOPPED) { more = true; break } // 2.15.0: stopped, not failed — analysed again next run
                if (step == MoodRunner.Step.NEW) {
                    done++
                    MoodScheduler.progress.value = MoodProgress(true, done, plan.total)
                }
            }
        } finally {
            Store.flush()
            // 2.16.0: a run that yielded to "Listen now" leaves the progress to it. Between batches on the charger the
            // row stays "listening" (the next batch starts within seconds); off the charger it says it is resting.
            if (!MoodRunner.claimed()) {
                MoodScheduler.publishEnd(MoodProgress(more && !isStopped && MoodRunner.charging(ctx), done, plan.total, resting = more))
            }
        }
        // A stopped job (unplugged) is rescheduled by WorkManager itself; a yielded one is finished by "Listen now".
        continueAfter = more && !isStopped && !MoodRunner.claimed()
        Result.success()
    }

    companion object {
        const val BATCH_MS = 8 * 60_000L
        const val HARD_STOP_MS = 9 * 60_000L
    }
}

/**
 * 2.16.0: the whole-library analysis behind "Listen now", run by AnalysisService on its own (foreground) thread.
 * Shares the per-track logic (retries, attempt records, putMood) with the charging [MoodWorker].
 */
object MoodRunner {
    /** One analysis at a time per process (charging batches and "Listen now"). */
    internal val busy = AtomicBoolean(false)

    private val userRuns = java.util.concurrent.atomic.AtomicInteger(0)

    private const val BATTERY_CHECK_MS = 30_000L

    internal enum class Step { NEW, RETRY, STOPPED }

    internal class Plan(val total: Int, val done: Int, val work: List<Track>, val retries: MoodRetries)

    /** True while "Listen now" runs (or AnalysisService holds the mood job): charging workers must not analyse. */
    internal fun claimed(): Boolean =
        userRuns.get() > 0 || runCatching { AnalysisService.MOOD in AnalysisService.running.value }.getOrDefault(false)

    internal fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED

    internal fun charging(context: Context): Boolean =
        runCatching { context.getSystemService(BatteryManager::class.java)?.isCharging == true }.getOrDefault(false)

    /** True when the battery is low and the phone is not charging ("Listen now" then waits for the charger). */
    fun batteryLow(context: Context): Boolean {
        val low = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true
        }.getOrDefault(false)
        return low && !charging(context)
    }

    /** Loads the library and lists the tracks still to analyse: new ones first, then failed ones due a retry. */
    internal fun plan(context: Context): Plan? {
        Prefs.init(context)
        Store.init(context)
        val library = runCatching { LibraryRepository.load(context) }.getOrNull() ?: return null
        return plan(context, library.tracks)
    }

    private fun plan(context: Context, tracks: List<Track>): Plan {
        val todo = tracks.filter { !Store.hasMood(it.id) }
        // 2.15.0: failed tracks are retried (at most MAX_ATTEMPTS in total, RETRY_GAP_MS apart) after the new ones.
        val retries = MoodRetries(context)
        val now = System.currentTimeMillis()
        val retryTodo = tracks.filter { t -> Store.mood(t.id)?.failed == true && retries.due(t.id, now) }
        return Plan(tracks.size, tracks.size - todo.size, todo + retryTodo, retries)
    }

    /** Analyses one track and records the result (or the failure and its attempt). */
    internal fun analyseOne(context: Context, t: Track, retries: MoodRetries, shouldStop: () -> Boolean): Step {
        val retry = Store.hasMood(t.id)
        val f = runCatching { MoodAnalyzer.analyze(context, t.uri, t.durationMs, shouldStop) }.getOrNull()
        if (f == null && shouldStop()) return Step.STOPPED
        if (f != null) {
            Store.putMood(t.id, f) // putMood overwrites, so a successful retry replaces the FAILED entry
            retries.clear(t.id)
        } else {
            if (!retry) Store.putMood(t.id, MoodFeatures.FAILED)
            retries.failed(t.id, System.currentTimeMillis(), first = !retry)
        }
        return if (retry) Step.RETRY else Step.NEW
    }

    /** Tracks still to analyse (new + failed ones due a retry). BLOCKING (loads the library): call off the main thread. */
    fun pending(context: Context): Int {
        val ctx = context.applicationContext
        if (!hasPermission(ctx)) return 0
        return plan(ctx)?.work?.size ?: 0
    }

    /** Same as [pending] for an already loaded track list (reads the retry records: call off the main thread). */
    fun pending(context: Context, tracks: List<Track>): Int {
        val ctx = context.applicationContext
        Store.init(ctx)
        return plan(ctx, tracks).work.size
    }

    /**
     * BLOCKING: analyses every track still to do (incl. due retries) until done, [shouldStop] or a low battery
     * (off the charger). [onProgress] gets (tracks handled this run, tracks to handle this run). A charging run in
     * progress yields within milliseconds. Returns how many tracks were analysed (read or failed) this run.
     * Whatever is left is picked up by the charging runs.
     */
    fun runAll(context: Context, shouldStop: () -> Boolean, onProgress: (done: Int, total: Int) -> Unit): Int {
        val ctx = context.applicationContext
        if (!hasPermission(ctx)) return 0
        val before = MoodScheduler.progress.value
        userRuns.incrementAndGet()
        try {
            MoodScheduler.progress.value = MoodProgress(true, before.done, before.total, user = true)
            while (!busy.compareAndSet(false, true)) {
                if (shouldStop()) {
                    MoodScheduler.progress.value = MoodProgress(false, before.done, before.total)
                    return 0
                }
                Thread.sleep(100)
            }
            val handled = try {
                listen(ctx, before, shouldStop, onProgress)
            } finally {
                busy.set(false)
            }
            return handled
        } finally {
            userRuns.decrementAndGet()
        }
    }

    private fun listen(ctx: Context, before: MoodProgress, shouldStop: () -> Boolean, onProgress: (Int, Int) -> Unit): Int {
        val plan = plan(ctx)
        if (plan == null) {
            MoodScheduler.progress.value = MoodProgress(false, before.done, before.total)
            return 0
        }
        val n = plan.work.size
        var done = plan.done
        var handled = 0
        var low = false
        var stopped = false
        var lastCheck = 0L
        val priority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(Process.THREAD_PRIORITY_DEFAULT)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        MoodScheduler.progress.value = MoodProgress(true, done, plan.total, user = true)
        runCatching { onProgress(0, n) }
        try {
            for (t in plan.work) {
                if (shouldStop()) { stopped = true; break }
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastCheck >= BATTERY_CHECK_MS) {
                    lastCheck = nowMs
                    if (batteryLow(ctx)) { low = true; break }
                }
                val step = analyseOne(ctx, t, plan.retries, shouldStop)
                if (step == Step.STOPPED) { stopped = true; break }
                handled++
                if (step == Step.NEW) done++
                MoodScheduler.progress.value = MoodProgress(true, done, plan.total, user = true)
                runCatching { onProgress(handled, n) }
            }
        } finally {
            Store.flush()
            runCatching { Process.setThreadPriority(priority) }
            MoodScheduler.progress.value = MoodProgress(false, done, plan.total, resting = low || stopped, lowBattery = low)
        }
        if (low || stopped) MoodScheduler.continueLater(ctx)
        return handled
    }
}

object MoodScheduler {
    private const val PERIODIC = "ondelune_mood_periodic"
    private const val ONCE = "ondelune_mood_once"
    private const val RESTING_MS = 90_000L

    val progress = MutableStateFlow(MoodProgress())

    private fun chargingConstraints() = Constraints.Builder()
        .setRequiresCharging(true)
        .setRequiresBatteryNotLow(true)
        .build()

    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        val periodic = PeriodicWorkRequestBuilder<MoodWorker>(12, TimeUnit.HOURS)
            .setConstraints(chargingConstraints())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val once = OneTimeWorkRequestBuilder<MoodWorker>()
            .setConstraints(chargingConstraints())
            .build()
        wm.enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, once)
        // 2.16.0: "Listen now" is AnalysisService now; drop a 2.15.0 "_now" request still waiting.
        runCatching { wm.cancelUniqueWork(ONCE + "_now") }
    }

    /** Next charging batch (also after a "Listen now" run that stopped early). */
    fun continueLater(context: Context) {
        // 2.16.0: no initial delay — it is enqueued after the previous batch released the analysis, and on the
        // charger neither Doze nor standby quotas defer it.
        val once = OneTimeWorkRequestBuilder<MoodWorker>()
            .setConstraints(chargingConstraints())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE + "_next", ExistingWorkPolicy.REPLACE, once)
    }

    /** 2.16.0: publishes a batch's end; a "still listening" gap falls back to not running if no batch follows. */
    internal fun publishEnd(p: MoodProgress) {
        progress.value = p
        if (p.running) {
            runCatching {
                Handler(Looper.getMainLooper()).postDelayed({ progress.compareAndSet(p, p.copy(running = false)) }, RESTING_MS)
            }
        }
    }

    /** "Listen now": analyses the whole library in AnalysisService (foreground, survives leaving the app). */
    fun runNow(context: Context) {
        AnalysisService.start(context, AnalysisService.MOOD)
    }
}

/**
 * 2.15.0: attempt count and last attempt time of tracks whose analysis failed, so a transient failure is retried
 * (at most [MAX_ATTEMPTS] in total, at least [RETRY_GAP_MS] apart). A FAILED entry with no record (from before
 * 2.15.0) counts as one attempt made long ago.
 */
internal class MoodRetries(context: Context) {
    private val sp = context.getSharedPreferences("ondelune_mood_retries", Context.MODE_PRIVATE)

    private fun attempts(id: Long) = sp.getInt("a$id", 1)

    fun due(id: Long, now: Long): Boolean =
        attempts(id) < MAX_ATTEMPTS && now - sp.getLong("t$id", 0L) >= RETRY_GAP_MS

    fun failed(id: Long, now: Long, first: Boolean) {
        val n = if (first) 1 else attempts(id) + 1
        sp.edit().putInt("a$id", n).putLong("t$id", now).apply()
    }

    fun clear(id: Long) {
        if (sp.contains("a$id") || sp.contains("t$id")) sp.edit().remove("a$id").remove("t$id").apply()
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_GAP_MS = 7L * 24 * 60 * 60 * 1000
    }
}
