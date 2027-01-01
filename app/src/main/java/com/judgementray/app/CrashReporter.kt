package com.judgementray.app

import android.content.Context
import com.judgementray.app.vpn.LogBuffer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash so it can be read in Logs after the app restarts:
 * - Kotlin/Java crashes: caught by an uncaught-exception handler, written to last_crash.txt.
 * - Go core (sing-box) panics: already go to stderr.log via Libbox.redirectStderr.
 * On the next start both are copied into the Logs screen as "CRASH" lines.
 */
object CrashReporter {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val text = buildString {
                    append("time=").append(time)
                    append(" version=").append(version)
                    append(" thread=").append(thread.name).append('\n')
                    append(error.stackTraceToString().take(12_000))
                }
                File(app.filesDir, FILE).writeText(text)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Moves the last crash report(s) into the log buffer, then clears them. */
    fun surfacePrevious(context: Context, stderr: File?) {
        runCatching {
            val f = File(context.filesDir, FILE)
            if (f.exists()) {
                LogBuffer.append("CRASH (app, previous run):")
                f.readLines().take(60).forEach { LogBuffer.append("CRASH $it") }
                f.delete()
            }
        }
        runCatching {
            if (stderr != null && stderr.exists() && stderr.length() > 0) {
                val tail = stderr.readText().takeLast(8_000)
                if (tail.contains("panic") || tail.contains("fatal error")) {
                    LogBuffer.append("CRASH (core, previous run):")
                    tail.lines().takeLast(60).forEach { LogBuffer.append("CRASH $it") }
                    // A core panic while reading the sing-box cache (bbolt "invalid page
                    // type") crashes every start until the file is gone. It only holds
                    // rule-set / fake-ip cache, so removing it is safe.
                    listOf(File(stderr.parentFile, "cache.db"), File(context.filesDir, "cache.db")).forEach { cache ->
                        if (cache.exists() && cache.delete()) LogBuffer.append("CRASH cache.db removed (it is rebuilt)")
                    }
                }
                stderr.writeText("")
            }
        }
    }
}
