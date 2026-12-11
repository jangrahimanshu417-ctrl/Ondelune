package com.ondelune.player

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v0.9.5 T5: a local-only crash log. On an uncaught exception one text file is written to filesDir/crash/
 * (time, version, device, Android, thread, the full stack trace with causes), the newest 10 are kept, and the
 * previous default handler runs as before. Nothing is ever sent anywhere.
 */
object CrashLog {
    private const val DIR = "crash"
    private const val KEEP = 10

    @Volatile
    private var dir: File? = null

    class Entry(val file: File, val time: Long)

    fun install(context: Context) {
        runCatching {
            val app = context.applicationContext
            val d = File(app.filesDir, DIR)
            dir = d
            val (versionName, versionCode) = runCatching {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                (pi.versionName ?: "?") to pi.longVersionCode
            }.getOrDefault("?" to 0L)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    write(d, versionName, versionCode, thread, error)
                } catch (ignored: Throwable) {
                }
                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    System.exit(10)
                }
            }
        }
    }

    private fun write(d: File, versionName: String, versionCode: Long, thread: Thread, error: Throwable) {
        if (!d.exists()) d.mkdirs()
        val now = System.currentTimeMillis()
        val sw = StringWriter()
        PrintWriter(sw).use { error.printStackTrace(it) }
        val text = buildString {
            append("Ondelune crash log\n")
            append("Time: ").append(format(now)).append('\n')
            append("Version: ").append(versionName).append(" (").append(versionCode).append(")\n")
            append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Thread: ").append(thread.name).append('\n')
            append('\n')
            append(sw.toString())
        }
        File(d, "crash-$now.txt").writeText(text)
        trim(d)
    }

    private fun trim(d: File) {
        val files = d.listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt") } ?: return
        if (files.size <= KEEP) return
        files.sortedByDescending { timeOf(it) }.drop(KEEP).forEach { runCatching { it.delete() } }
    }

    private fun timeOf(f: File): Long =
        f.name.removePrefix("crash-").removeSuffix(".txt").toLongOrNull() ?: f.lastModified()

    private fun dirOf(context: Context): File = dir ?: File(context.applicationContext.filesDir, DIR)

    /** The kept logs, newest first. */
    fun entries(context: Context): List<Entry> = runCatching {
        val files = dirOf(context).listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?: emptyArray()
        files.map { Entry(it, timeOf(it)) }.sortedByDescending { it.time }
    }.getOrDefault(emptyList())

    fun read(entry: Entry): String = runCatching { entry.file.readText() }.getOrDefault("")

    fun clear(context: Context) {
        runCatching { dirOf(context).listFiles()?.forEach { it.delete() } }
    }

    fun format(time: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))
}
