package org.hello.reader.core.util

import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only crash log (owner decision: no third-party crash SDK).
 *
 * On an uncaught exception, the stack trace is written to `filesDir/crash/last_crash.txt`
 * and the previous handler runs (so the system still shows the crash and the process dies).
 * Nothing leaves the device unless the user taps "Share crash report" in Settings.
 *
 * Privacy: only the exception chain, the app version and the device model/SDK are written.
 * Tokens and passwords are never in exception messages (they travel in headers and the vault).
 */
object CrashLog {
    const val MAX_CHARS = 48_000
    private const val DIR = "crash"
    private const val FILE = "last_crash.txt"

    fun file(filesDir: File): File = File(File(filesDir, DIR), FILE)

    /** Chains in front of the existing default handler. Call once from Application.onCreate. */
    fun install(filesDir: File, versionName: String, versionCode: Int) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                write(filesDir, format(thread.name, throwable, versionName, versionCode, Date()))
            } catch (_: Throwable) {
                // Never let crash logging mask the original crash.
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun format(threadName: String, t: Throwable, versionName: String, versionCode: Int, at: Date): String {
        val trace = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(at)
        val header = buildString {
            appendLine("Hello Reader crash report")
            appendLine("Time: $stamp")
            appendLine("App: $versionName ($versionCode)")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android SDK ${Build.VERSION.SDK_INT}")
            appendLine("Thread: $threadName")
            appendLine()
        }
        return (header + trace).take(MAX_CHARS)
    }

    /** Atomic write (temp file + rename) so a half-written report is never shown. */
    fun write(filesDir: File, report: String) {
        val target = file(filesDir)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$FILE.tmp")
        tmp.writeText(report)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    fun read(filesDir: File): String? = file(filesDir).takeIf { it.isFile && it.length() > 0 }?.readText()

    fun clear(filesDir: File) {
        file(filesDir).delete()
    }
}
