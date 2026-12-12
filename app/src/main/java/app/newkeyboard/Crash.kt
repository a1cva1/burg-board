package app.newkeyboard

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves the last crash to a file so the app can show/copy it for a
 *  bug report. Chains to the previous handler so Android still shows
 *  its normal crash behaviour. */
object Crash {
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val writer = StringWriter()
                error.printStackTrace(PrintWriter(writer))
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(Date())
                File(appContext.filesDir, "last_crash.txt").writeText(
                    "Burg Board crash\n$stamp\nThread: ${thread.name}\n\n$writer"
                )
            } catch (e: Exception) {
                // Never let crash reporting crash the crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun lastCrash(context: Context): String? {
        val file = File(context.filesDir, "last_crash.txt")
        return if (file.exists()) file.readText().takeIf { it.isNotBlank() } else null
    }

    fun clear(context: Context) {
        File(context.filesDir, "last_crash.txt").delete()
    }
}
