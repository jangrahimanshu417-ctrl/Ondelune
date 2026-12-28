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
 *  - 2.16.0: once a day while "Back up automatically" is on (the default), from the first launch on.
 * 2.16.0: the newest [BackupFiles.KEEP] automatic saves this install made are kept ([BackupFiles.SaveMode.AUTO]);
 * manual backups and an earlier install's automatic ones are never touched by it.
 * Silent unless it fails: then one short note (at most once a day) and the state for the backup screen.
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

    /** Keeps the daily backup in step with the "Back up automatically" switch; call at launch and when it changes. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        // 2.16.0: derived from the switch (on by default), not from backup_every_hours, which stayed 0 until the
        // backup screen was opened (and a restore could bring back 0), so no daily backup was ever scheduled.
        val on = runCatching { Prefs.autoBackup }.getOrDefault(true)
        val hours = if (on) 24 else 0
        if (!on) wm.cancelUniqueWork(SOON)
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
     * playlists, smart lists, favourites, deletion records or listening history at all (nothing worth keeping).
     */
    fun saveNow(context: Context): Boolean {
        if (!runCatching { Prefs.autoBackup }.getOrDefault(true)) return false
        val app = context.applicationContext
        synchronized(lock) {
            if (!Store.isLoaded || Store.isMainUnreadable) return false
            val payload = runCatching { Store.exportAll() }.getOrNull() ?: return fail(app)
            val c = BackupCodec.counts(payload)
            // Deletion records count as content: after removing everything, the backup must still say so.
            // 2.16.0: so does the listening history (someone who only plays music still gets backups); an unreadable
            // store is already caught above, and only this install's own automatic files are ever replaced.
            val deletions = payload.optJSONObject("store")?.optJSONObject("deleted")?.length() ?: 0
            if (c.playlists == 0 && c.smartLists == 0 && c.favourites == 0 && c.plays == 0 && deletions == 0) return false
            val sp = state(app)
            val prev = readOwnAutos(app)
            val saved = runCatching { BackupFiles.save(app, payload, BackupFiles.SaveMode.AUTO, null, prev) }.getOrNull()
                ?: return fail(app)
            // The files trimmed next time: only ever this install's own automatic saves, newest first.
            sp.edit().putLong("last_at", System.currentTimeMillis()).putBoolean("last_ok", true).apply()
            val kept = (listOfNotNull(saved.path) + prev).distinct().filter { java.io.File(it).isFile }.take(BackupFiles.KEEP)
            writeOwnAutos(app, kept)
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

    // The automatic files' paths live in noBackupFilesDir: Android's own app backup must never hand them to a new
    // install or phone, which would then delete files it did not make.
    // 2.16.0: one path per line, newest first (a 2.15 file holds the single last one).
    private fun lastPathFile(app: Context) = java.io.File(app.noBackupFilesDir, "auto_backup_last_path.txt")

    private fun readOwnAutos(app: Context): List<String> =
        runCatching { lastPathFile(app).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
            .map { it.trim() }.filter { it.isNotEmpty() }

    private fun writeOwnAutos(app: Context, paths: List<String>) {
        runCatching { if (paths.isEmpty()) lastPathFile(app).delete() else lastPathFile(app).writeText(paths.joinToString("\n")) }
    }

    /** 2.16.0: this install's own automatic backups (direct access only), so manual keep-5 trimming leaves them be. */
    internal fun ownAutoPaths(context: Context): List<String> = readOwnAutos(context.applicationContext)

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
