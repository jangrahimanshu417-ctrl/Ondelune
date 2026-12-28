package com.ondelune.player.mood

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
        var done = total - todo.size
        MoodScheduler.progress.value = MoodProgress(true, done, total)
        try {
            for ((n, t) in todo.withIndex()) {
                if (isStopped) break
                if (n >= BATCH) break
                val f = runCatching { MoodAnalyzer.analyze(ctx, t.uri, t.durationMs) }.getOrNull() ?: MoodFeatures.FAILED
                Store.putMood(t.id, f)
                done++
                MoodScheduler.progress.value = MoodProgress(true, done, total)
            }
        } finally {
            Store.flush()
            MoodScheduler.progress.value = MoodProgress(false, done, total)
        }
        if (done < total && !isStopped) MoodScheduler.continueLater(ctx)
        Result.success()
    }

    companion object {
        const val BATCH = 400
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

    fun continueLater(context: Context) {
        val once = OneTimeWorkRequestBuilder<MoodWorker>()
            .setConstraints(chargingConstraints())
            .setInitialDelay(2, TimeUnit.MINUTES)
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
