package com.aimusicmaster.app.local.offline

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.synth.RenderCancelled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One-time download of the singing engine's model files, in the foreground (notification with progress). */
class AceDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private fun info(done: Long, total: Long): ForegroundInfo {
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val n = NotificationCompat.Builder(applicationContext, App.CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(applicationContext.getString(R.string.ace_downloading))
            .setContentText("$pct %")
            .setOngoing(true)
            .setSilent(true)
            .setProgress(100, pct, total == 0L)
            .build()
        return ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(0, 0)

    override suspend fun doWork(): Result {
        val ace = AceStep.get(applicationContext)
        try { setForeground(info(ace.state.value.bytes, AceStep.TOTAL)) } catch (_: Exception) {}
        return withContext(Dispatchers.IO) {
            var lastPct = -1
            val watcher = Thread {
                try {
                    while (!Thread.currentThread().isInterrupted) {
                        val s = ace.state.value
                        val pct = (s.bytes * 100 / AceStep.TOTAL).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            try { setForegroundAsync(info(s.bytes, AceStep.TOTAL)) } catch (_: Exception) {}
                        }
                        Thread.sleep(2000)
                    }
                } catch (_: InterruptedException) {}
            }.apply { isDaemon = true; start() }
            try {
                ace.download { isStopped }
                Result.success()
            } catch (e: RenderCancelled) {
                Result.failure()
            } catch (e: java.io.IOException) {
                if (runAttemptCount < 5 && !(e.message ?: "").startsWith("checksum")) Result.retry() else Result.failure()
            } catch (e: Exception) {
                Result.failure()
            } finally {
                watcher.interrupt()
            }
        }
    }

    companion object {
        private const val NAME = "ace-download"
        private const val NOTIF_ID = 0x4ACE

        fun start(context: Context) {
            val req = OneTimeWorkRequestBuilder<AceDownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }
}
