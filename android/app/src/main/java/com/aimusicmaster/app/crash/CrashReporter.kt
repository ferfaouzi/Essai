package com.aimusicmaster.app.crash

import android.content.Context
import android.os.Build
import android.util.Log
import com.aimusicmaster.app.BuildConfig
import com.aimusicmaster.app.data.CrashIn
import com.aimusicmaster.app.data.Repository
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Crash reporting without third-party SDKs: an uncaught exception is written to disk, and on the next launch it is
 * sent to the backend (/v1/crash), where it is stored in the crash_reports table.
 */
object CrashReporter {
    private const val DIR = "crashes"

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                File(dir, "${System.currentTimeMillis()}.txt").writeText("thread=${thread.name}\n$sw")
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Also used for caught-but-unexpected errors we want to see. */
    fun log(context: Context, tag: String, error: Throwable) {
        Log.e("AIMusic", tag, error)
        try {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            File(File(context.filesDir, DIR).apply { mkdirs() }, "${System.currentTimeMillis()}-nonfatal.txt")
                .writeText("nonfatal=$tag\n$sw")
        } catch (_: Throwable) {
        }
    }

    suspend fun uploadPending(context: Context, repo: Repository) {
        val files = File(context.filesDir, DIR).listFiles() ?: return
        for (f in files.sortedBy { it.name }.take(20)) {
            val ts = f.name.substringBefore('-').substringBefore('.').toLongOrNull() ?: f.lastModified()
            val report = CrashIn(
                appVersion = BuildConfig.VERSION_NAME,
                device = "${Build.MANUFACTURER} ${Build.MODEL}".take(200),
                androidSdk = Build.VERSION.SDK_INT,
                stacktrace = f.readText().take(60000),
                occurredAtMs = ts,
            )
            if (repo.sendCrash(report).isSuccess) f.delete() else return
        }
    }
}
