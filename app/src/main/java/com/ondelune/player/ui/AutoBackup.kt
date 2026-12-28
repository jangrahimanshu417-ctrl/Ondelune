package com.ondelune.player.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ondelune.player.Prefs
import com.ondelune.player.store.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * v2.6.0 B3: backups that save themselves.
 *  - About 2 minutes after a change a backup must hold (playlists, smart lists, favourites, EQ), so the newest backup
 *    always knows what was deleted. Runs through WorkManager, so it still happens if the app is closed meanwhile.
 *  - Optionally on a schedule the listener picks (off by default; every 6 hours, daily or weekly).
 * Each automatic save replaces the previous automatic one ([BackupFiles.SaveMode.AUTO]); manual backups are never
 * touched by it. Silent unless it fails: then one short note (at most once a day) and the state for the backup screen.
 */
object AutoBackup {
    private const val SOON = "ondelune_backup_soon"
    private const val PERIODIC = "ondelune_backup_periodic"
    private const val STATE = "ondelune_backup_state"
    private const val DELAY_MIN = 2L
    private const val THROTTLE_MS = 15_000L
    private const val NOTE_GAP_MS = 24 * 60 * 60 * 1000L

    private val lastAsked = AtomicLong(0L)
    private val lock = Any()

    /** Called by Store after a backup-worthy change. Cheap: at most one request every few seconds (EQ sliders). */
    fun changed(context: Context) {
        if (!runCatching { Prefs.autoBackup }.getOrDefault(true)) return
        val now = System.currentTimeMillis()
        val prev = lastAsked.get()
        if (now >= prev && now - prev < THROTTLE_MS) return
        if (!lastAsked.compareAndSet(prev, now)) return
        val req = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setInitialDelay(DELAY_MIN, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
    }

    /** Keeps the scheduled backup in step with [Prefs.backupEveryHours]; call at launch and when the choice changes. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val hours = runCatching { Prefs.backupEveryHours }.getOrDefault(0)
        if (!runCatching { Prefs.autoBackup }.getOrDefault(true)) wm.cancelUniqueWork(SOON)
        if (hours <= 0) {
            wm.cancelUniqueWork(PERIODIC)
            return
        }
        val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(hours.toLong().coerceAtLeast(1L), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /**
     * Saves one automatic backup now (blocking; call off the main thread). False when it failed or was skipped.
     * Skipped while the saved data has not been read yet, when store.json could not be read, or when there are no
     * playlists, smart lists or favourites at all (so an empty or unreadable store never replaces a good backup).
     */
    fun saveNow(context: Context): Boolean {
        if (!runCatching { Prefs.autoBackup }.getOrDefault(true)) return false
        val app = context.applicationContext
        synchronized(lock) {
            if (!Store.isLoaded || Store.isMainUnreadable) return false
            val payload = runCatching { Store.exportAll() }.getOrNull() ?: return fail(app)
            val c = BackupCodec.counts(payload)
            // Judged on the store alone: the listening history lives elsewhere and says nothing about the playlists.
            // Deletion records count as content: after removing everything, the backup must still say so.
            val deletions = payload.optJSONObject("store")?.optJSONObject("deleted")?.length() ?: 0
            if (c.playlists == 0 && c.smartLists == 0 && c.favourites == 0 && deletions == 0) return false
            val sp = state(app)
            val prev = readLastPath(app)
            val saved = runCatching { BackupFiles.save(app, payload, BackupFiles.SaveMode.AUTO, null, prev) }.getOrNull()
                ?: return fail(app)
            // The file to replace next time: only ever this install's own last automatic save.
            sp.edit().putLong("last_at", System.currentTimeMillis()).putBoolean("last_ok", true).apply()
            writeLastPath(app, saved.path)
            return true
        }
    }

    /**
     * True while automatic backups are paused because the saved playlists could not be read at some launch. The backup
     * screen (B4) shows this and offers "Restore latest backup" or "Start fresh" ([Store.startFresh]).
     */
    fun paused(): Boolean = Store.isLoaded && Store.isMainUnreadable

    /** When the last automatic backup was saved (0 = never), for the backup screen. */
    fun lastAt(context: Context): Long = state(context).getLong("last_at", 0L)

    /** False when the most recent automatic attempt failed. */
    fun lastOk(context: Context): Boolean = state(context).getBoolean("last_ok", true)

    private fun fail(app: Context): Boolean {
        val sp = state(app)
        val now = System.currentTimeMillis()
        val noted = sp.getLong("noted_at", 0L)
        sp.edit().putBoolean("last_ok", false).apply()
        if (now < noted || now - noted >= NOTE_GAP_MS) {
            sp.edit().putLong("noted_at", now).apply()
            Handler(Looper.getMainLooper()).post {
                runCatching { Toast.makeText(app, "Ondelune could not save its automatic backup", Toast.LENGTH_LONG).show() }
            }
        }
        return false
    }

    // The last automatic file's path lives in noBackupFilesDir: Android's own app backup must never hand it to a new
    // install or phone, which would then delete a file it did not make.
    private fun lastPathFile(app: Context) = java.io.File(app.noBackupFilesDir, "auto_backup_last_path.txt")

    private fun readLastPath(app: Context): String? =
        runCatching { lastPathFile(app).takeIf { it.exists() }?.readText()?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun writeLastPath(app: Context, path: String?) {
        runCatching { if (path == null) lastPathFile(app).delete() else lastPathFile(app).writeText(path) }
    }

    // Its own small file, so these notes are never carried inside a backup (Prefs is).
    private fun state(context: Context) = context.applicationContext.getSharedPreferences(STATE, Context.MODE_PRIVATE)
}

/** Runs one automatic backup (the "soon" request and the scheduled one). */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        runCatching { Prefs.init(ctx) }
        runCatching { Store.init(ctx) }
        // A save that has started always finishes, even if a newer request replaces this one meanwhile.
        withContext(NonCancellable) { AutoBackup.saveNow(ctx) }
        Result.success()
    }
}
