package com.ondelune.player.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.ondelune.player.Prefs
import com.ondelune.player.R
import com.ondelune.player.mood.MoodRunner
import com.ondelune.player.store.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * 2.16.0: "Library care" — the user's library audit and mood listening, run to the end in a foreground service
 * (type dataSync) on one lowest-priority thread with a partial wake lock, so leaving the app, locking the phone or
 * swiping Ondelune away no longer stops them midway (pass3-extras). Jobs queue: the audit first, then the mood
 * listening. An ongoing low-importance notification shows the progress, opens the app on a tap and has a Stop
 * action. The service stops itself once the queue is empty. When the foreground service cannot be started, the same
 * queue still runs on a plain thread with the wake lock (best effort, as before 2.16.0).
 */
class AnalysisService : Service() {

    private var lastStartId = 0
    private var foreground = false
    private var lastNotifyAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopAll()
            if (!isWorkerAlive()) finishIfIdle()
            return START_NOT_STICKY
        }
        // Always go foreground first: a startForegroundService() must be answered with startForeground().
        val ok = runCatching {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
        }.isSuccess
        ensureWorker(applicationContext)
        // Nothing left to do (the job ended before this start arrived): do not linger in the foreground.
        if (ok && !isWorkerAlive()) finishIfIdle()
        if (!ok) {
            // Not allowed (e.g. Android 15's daily dataSync allowance is spent): the queue keeps running without it.
            runCatching { stopSelf() }
        }
        return START_NOT_STICKY
    }

    /** Swiped from recents: keep running (stopWithTask="false" in the manifest). */
    override fun onTaskRemoved(rootIntent: Intent?) {
    }

    /** Android 15: the dataSync allowance ran out — the jobs save where they are and the service stops now. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopAll()
        stopNow()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        foreground = false
        super.onDestroy()
    }

    private fun stopNow() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        foreground = false
        runCatching { stopSelf() }
    }

    /** On the main thread once the worker has ended: stops unless a newer start arrived meanwhile. */
    private fun finishIfIdle() {
        if (isWorkerAlive() || hasQueued()) return
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        foreground = false
        // A start that is still on its way has a newer id, so this does not stop the service under it.
        if (!stopSelfResult(lastStartId)) ensureWorker(applicationContext)
    }

    private fun updateNotification(force: Boolean) {
        if (!foreground) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotifyAt < NOTIFY_MS) return
        lastNotifyAt = now
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            val ch = NotificationChannel(CHANNEL, "Ondelune · Library care", NotificationManager.IMPORTANCE_LOW).apply {
                description = "The library audit and the mood listening, while they run"
                setShowBadge(false)
            }
            runCatching { nm.createNotificationChannel(ch) }
        }
        val job = current ?: synchronized(lock) { queue.firstOrNull() } ?: AUDIT
        val p = shown
        val verb = if (job == MOOD) "Listening to your records" else "Checking your records"
        val text = if (p != null && p.job == job && p.total > 0) {
            "$verb · ${"%,d".format(p.done.coerceAtMost(p.total))} of ${"%,d".format(p.total)}"
        } else {
            "$verb…"
        }
        val launch = (packageManager.getLaunchIntentForPackage(packageName) ?: Intent(this, com.ondelune.player.MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, AnalysisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.media3_notification_small_icon)
            .setContentTitle("Ondelune · Library care")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(this, R.drawable.media3_notification_small_icon), "Stop", stop).build(),
            )
        if (p != null && p.job == job && p.total > 0) b.setProgress(p.total, p.done.coerceAtMost(p.total), false) else b.setProgress(0, 0, true)
        return b.build()
    }

    private data class Shown(val job: String, val done: Int, val total: Int)

    companion object {
        const val AUDIT = "audit"
        const val MOOD = "mood"

        private const val ACTION_START = "com.ondelune.player.analysis.START"
        private const val ACTION_STOP = "com.ondelune.player.analysis.STOP"
        private const val EXTRA_JOB = "job"
        private const val CHANNEL = "ondelune_library_care"
        private const val NOTIF_ID = 0x0D1A0D18
        private const val NOTIFY_MS = 1000L

        // The wake lock is re-armed on progress; a stuck job lets it lapse after WAKE_MS instead of draining the battery.
        private const val WAKE_MS = 10L * 60L * 1000L
        private const val WAKE_RENEW_MS = 60L * 1000L

        private val lock = Any()
        private val queue = ArrayList<String>()
        private val stopRequested = HashSet<String>()

        @Volatile
        private var current: String? = null

        @Volatile
        private var workerAlive = false

        @Volatile
        private var shown: Shown? = null

        @Volatile
        private var instance: AnalysisService? = null

        private val main by lazy { Handler(Looper.getMainLooper()) }

        private val _running = MutableStateFlow<Set<String>>(emptySet())

        /** The jobs queued or running (AUDIT, MOOD); empty when the service is idle. */
        val running: StateFlow<Set<String>> = _running.asStateFlow()

        /** Queues [job] (AUDIT or MOOD) and starts the service; a job already queued or running is not added twice. */
        fun start(context: Context, job: String) {
            if (job != AUDIT && job != MOOD) return
            val app = context.applicationContext
            synchronized(lock) {
                val runningNow = current == job && job !in stopRequested
                if (!runningNow && job !in queue) {
                    queue += job
                    // The audit always goes before the mood listening.
                    queue.sortBy { if (it == AUDIT) 0 else 1 }
                }
                publish()
            }
            val started = runCatching {
                app.startForegroundService(Intent(app, AnalysisService::class.java).setAction(ACTION_START).putExtra(EXTRA_JOB, job))
            }.isSuccess
            // Not allowed to start a foreground service right now: run the queue anyway on a plain thread.
            if (!started) ensureWorker(app)
        }

        /** Drops [job] from the queue, or asks it to stop (it saves where it is) when it is the one running. */
        fun stop(context: Context, job: String) {
            cancelJob(job)
        }

        /** Same as [stop], for callers without a Context (LibraryAudit.cancel()). */
        internal fun cancelJob(job: String) {
            synchronized(lock) {
                queue.remove(job)
                if (current == job) stopRequested += job
                publish()
            }
        }

        internal fun isStopRequested(job: String): Boolean = synchronized(lock) { job in stopRequested }

        private fun stopAll() {
            synchronized(lock) {
                queue.clear()
                current?.let { stopRequested += it }
                publish()
            }
        }

        private fun hasQueued(): Boolean = synchronized(lock) { queue.isNotEmpty() }

        private fun isWorkerAlive(): Boolean = synchronized(lock) { workerAlive }

        private fun publish() {
            val s = LinkedHashSet<String>()
            current?.let { if (it !in stopRequested) s += it }
            s += queue
            _running.value = s
        }

        private fun ensureWorker(app: Context) {
            synchronized(lock) {
                if (workerAlive || queue.isEmpty()) return
                workerAlive = true
            }
            Thread({ drain(app) }, "ondelune-library-care").start()
        }

        private fun drain(app: Context) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            val pm = app.getSystemService(PowerManager::class.java)
            val wake = runCatching {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ondelune:LibraryCare")?.apply { setReferenceCounted(false) }
            }.getOrNull()
            var armedAt = 0L
            fun arm(force: Boolean) {
                val now = SystemClock.elapsedRealtime()
                if (!force && now - armedAt < WAKE_RENEW_MS) return
                armedAt = now
                runCatching { wake?.acquire(WAKE_MS) }
            }
            try {
                runCatching { Prefs.init(app) }
                runCatching { Store.init(app) }
                while (true) {
                    val job = synchronized(lock) {
                        val j = queue.removeFirstOrNull()
                        current = j
                        if (j != null) stopRequested.remove(j)
                        publish()
                        j
                    } ?: break
                    shown = Shown(job, 0, 0)
                    arm(true)
                    main.post { instance?.updateNotification(true) }
                    val onProgress: (Int, Int) -> Unit = { done, total ->
                        shown = Shown(job, done, total)
                        arm(false)
                        main.post { instance?.updateNotification(false) }
                    }
                    runCatching {
                        when (job) {
                            AUDIT -> LibraryAudit.runUser(app, { isStopRequested(AUDIT) }, onProgress)
                            MOOD -> MoodRunner.runAll(app, { isStopRequested(MOOD) }, onProgress)
                            else -> Unit
                        }
                    }
                    synchronized(lock) {
                        current = null
                        stopRequested.remove(job)
                        publish()
                    }
                }
            } finally {
                synchronized(lock) {
                    current = null
                    workerAlive = false
                    publish()
                }
                shown = null
                runCatching { wake?.let { if (it.isHeld) it.release() } }
                main.post {
                    val s = instance
                    if (s != null) s.finishIfIdle() else ensureWorker(app)
                }
            }
        }
    }
}
