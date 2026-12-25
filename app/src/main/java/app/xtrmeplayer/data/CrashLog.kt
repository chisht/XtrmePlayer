package app.xtrmeplayer.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small on-device problem report. Crashes and sync failures are appended to a file that Settings shows, so a
 * problem on a TV (where nobody can read logcat) can still be reported precisely. It cannot record an ANR: Android
 * kills a frozen app without running any handler.
 */
object CrashLog {
    private const val FILE = "problem_report.txt"
    private const val MAX_CHARS = 8000

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            note(app, "CRASH on thread ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
    }

    @Synchronized
    fun note(context: Context, title: String, error: Throwable? = null) {
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val entry = buildString {
                append(stamp).append("  ").append(title)
                if (error != null) append('\n').append(Log.getStackTraceString(error).trim())
                append("\n\n")
            }
            val file = File(context.applicationContext.filesDir, FILE)
            val existing = if (file.exists()) file.readText() else ""
            file.writeText((entry + existing).take(MAX_CHARS))
        } catch (_: Throwable) {
            // Reporting a problem must never cause another one.
        }
    }

    fun read(context: Context): String = try {
        File(context.applicationContext.filesDir, FILE).takeIf { it.exists() }?.readText().orEmpty()
    } catch (_: Throwable) { "" }

    fun clear(context: Context) {
        try { File(context.applicationContext.filesDir, FILE).delete() } catch (_: Throwable) {}
    }
}
