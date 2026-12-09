package com.aimusicmaster.app.local

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aimusicmaster.app.App
import com.aimusicmaster.app.BuildConfig
import com.aimusicmaster.app.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs a standalone-mode generation job on the phone. It is promoted to a foreground worker (visible notification)
 * so Android keeps it alive while the screen is off or the user switches apps.
 */
class LocalGenerationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info(null)

    /** Notification with the real percentage once the job has one (the user can follow it from other apps). */
    private fun info(percent: Int?): ForegroundInfo {
        val b = NotificationCompat.Builder(applicationContext, App.CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(applicationContext.getString(R.string.notif_generating))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
        if (percent == null) b.setProgress(0, 0, true) else b.setProgress(100, percent, false).setContentText("$percent %")
        val id = (inputData.getString(KEY_JOB) ?: "").hashCode() xor 0x5a5a
        return ForegroundInfo(id, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB) ?: return Result.failure()
        try {
            setForeground(getForegroundInfo())
        } catch (_: Exception) {
            // Android 12+ refuses foreground promotion from the background; the job still runs as expedited work.
        }
        coroutineScope {
            val notifier = launch {
                var last = -1
                while (isActive) {
                    delay(3000)
                    val pct = App.instance.local.store.job(jobId)?.progress?.let { (it * 100).toInt() } ?: continue
                    if (pct != last) {
                        last = pct
                        try { setForeground(info(pct)) } catch (_: Exception) {}
                    }
                }
            }
            try {
                App.instance.local.run(jobId)
            } finally {
                notifier.cancel()
            }
        }
        return Result.success()
    }

    companion object {
        private const val KEY_JOB = "job"

        fun enqueue(context: Context, jobId: String) {
            val req = OneTimeWorkRequestBuilder<LocalGenerationWorker>()
                .setInputData(workDataOf(KEY_JOB to jobId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (BuildConfig.OFFLINE) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(name(jobId), ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context, jobId: String) = WorkManager.getInstance(context).cancelUniqueWork(name(jobId))

        private fun name(jobId: String) = "local-$jobId"
    }
}
