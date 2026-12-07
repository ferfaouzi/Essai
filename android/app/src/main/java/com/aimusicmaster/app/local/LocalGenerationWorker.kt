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

/**
 * Runs a standalone-mode generation job on the phone. It is promoted to a foreground worker (visible notification)
 * so Android keeps it alive while the screen is off or the user switches apps.
 */
class LocalGenerationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, App.CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(applicationContext.getString(R.string.notif_generating))
            .setOngoing(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .build()
        val id = (inputData.getString(KEY_JOB) ?: "").hashCode() xor 0x5a5a
        return ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB) ?: return Result.failure()
        try {
            setForeground(getForegroundInfo())
        } catch (_: Exception) {
            // Android 12+ refuses foreground promotion from the background; the job still runs as expedited work.
        }
        App.instance.local.run(jobId)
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
