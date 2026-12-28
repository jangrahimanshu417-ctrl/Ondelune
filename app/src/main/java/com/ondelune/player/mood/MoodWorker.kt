package com.ondelune.player.mood

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ondelune.player.Prefs
import com.ondelune.player.library.LibraryRepository
import com.ondelune.player.store.MoodFeatures
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class MoodProgress(val running: Boolean = false, val done: Int = 0, val total: Int = 0)

/** Listens to the library while the phone charges, a batch at a time, saving after every track. */
class MoodWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    // v2.2.0 final3: one analysis at a time per process (PERIODIC/ONCE/_next/_now may start together); a run that
    // finds one going simply succeeds and leaves the progress to it (the running one schedules continueLater).
    override suspend fun doWork(): Result {
        // v2.14.0: an "Analyse now" request that finds a (charging) run going retries later instead of being lost.
        if (!busy.compareAndSet(false, true)) return if (inputData.getBoolean(KEY_NOW, false)) Result.retry() else Result.success()
        try {
            return work()
        } finally {
            busy.set(false)
        }
    }

    private suspend fun work(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext Result.success()
        }
        Prefs.init(ctx)
        Store.init(ctx)
        val library = runCatching { LibraryRepository.load(ctx) }.getOrNull() ?: return@withContext Result.retry()
        val total = library.tracks.size
        val todo = library.tracks.filter { !Store.hasMood(it.id) }
        // 2.15.0: failed tracks are retried (at most MAX_ATTEMPTS in total, RETRY_GAP_MS apart) after the new ones.
        val retries = MoodRetries(ctx)
        val now = System.currentTimeMillis()
        val retryTodo = library.tracks.filter { t -> Store.mood(t.id)?.failed == true && retries.due(t.id, now) }
        var done = total - todo.size
        // 2.15.0: time-based batch — stop and continue later after BATCH_MS, well inside WorkManager's 10-minute limit;
        // HARD_STOP_MS aborts a decode still running near the limit (that track is not recorded as failed).
        val started = SystemClock.elapsedRealtime()
        val hardStop = { isStopped || SystemClock.elapsedRealtime() - started > HARD_STOP_MS }
        var more = false
        MoodScheduler.progress.value = MoodProgress(true, done, total)
        try {
            for (t in todo + retryTodo) {
                if (isStopped) { more = true; break }
                if (SystemClock.elapsedRealtime() - started > BATCH_MS) { more = true; break }
                val retry = Store.hasMood(t.id)
                val f = runCatching { MoodAnalyzer.analyze(ctx, t.uri, t.durationMs, hardStop) }.getOrNull()
                if (f == null && hardStop()) { more = true; break } // 2.15.0: stopped, not failed — analysed again next run
                if (f != null) {
                    Store.putMood(t.id, f) // putMood overwrites, so a successful retry replaces the FAILED entry
                    retries.clear(t.id)
                } else {
                    if (!retry) Store.putMood(t.id, MoodFeatures.FAILED)
                    retries.failed(t.id, System.currentTimeMillis(), first = !retry)
                }
                if (!retry) {
                    done++
                    MoodScheduler.progress.value = MoodProgress(true, done, total)
                }
            }
        } finally {
            Store.flush()
            MoodScheduler.progress.value = MoodProgress(false, done, total)
        }
        // 2.15.0: an "Analyse now" run keeps going without the charger; others wait for it as before.
        if (more && !isStopped) MoodScheduler.continueLater(ctx, inputData.getBoolean(KEY_NOW, false))
        Result.success()
    }

    companion object {
        const val BATCH_MS = 8 * 60_000L
        const val HARD_STOP_MS = 9 * 60_000L
        const val KEY_NOW = "now"
        private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

object MoodScheduler {
    private const val PERIODIC = "ondelune_mood_periodic"
    private const val ONCE = "ondelune_mood_once"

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
    }

    fun continueLater(context: Context, now: Boolean = false) {
        // 2.15.0: a run started by "Analyse now" continues with the same (battery-not-low) constraint.
        val once = OneTimeWorkRequestBuilder<MoodWorker>()
            .setConstraints(if (now) Constraints.Builder().setRequiresBatteryNotLow(true).build() else chargingConstraints())
            .setInitialDelay(2, TimeUnit.MINUTES)
            .setInputData(workDataOf(MoodWorker.KEY_NOW to now))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE + "_next", ExistingWorkPolicy.REPLACE, once)
    }

    /** Starts now without waiting for the charger (the battery must not be low). */
    fun runNow(context: Context) {
        val once = OneTimeWorkRequestBuilder<MoodWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(workDataOf(MoodWorker.KEY_NOW to true))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE + "_now", ExistingWorkPolicy.KEEP, once)
    }
}

/**
 * 2.15.0: attempt count and last attempt time of tracks whose analysis failed, so a transient failure is retried
 * (at most [MAX_ATTEMPTS] in total, at least [RETRY_GAP_MS] apart). A FAILED entry with no record (from before
 * 2.15.0) counts as one attempt made long ago.
 */
private class MoodRetries(context: Context) {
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
