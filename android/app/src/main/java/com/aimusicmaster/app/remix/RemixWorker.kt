package com.aimusicmaster.app.remix

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.SeparationCancelled
import com.aimusicmaster.app.remix.core.Timbre
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs one remix studio operation in the foreground (notification with the percentage), one at a time. */
class RemixWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info(null)

    private fun info(percent: Int?): ForegroundInfo {
        val b = NotificationCompat.Builder(applicationContext, App.CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(applicationContext.getString(R.string.remix_notif))
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
        if (percent == null) b.setProgress(0, 0, true) else b.setProgress(100, percent, false).setContentText("$percent %")
        return ForegroundInfo(0x7e31, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        RemixStudio.init(ctx)
        val op = RemixStudio.Op.valueOf(inputData.getString(KEY_OP) ?: return Result.failure())
        try { setForeground(getForegroundInfo()) } catch (_: Exception) {}
        RemixStudio.setError(null)
        RemixStudio.setJob(RemixStudio.Job(op, inputData.getString(KEY_STEM) ?: ""))
        val cancelled = { isStopped }
        return coroutineScope {
            val notifier = launch {
                var last = -1
                while (isActive) {
                    delay(2000)
                    val pct = ((RemixStudio.state.value.job?.progress ?: 0f) * 100).toInt()
                    if (pct != last) { last = pct; try { setForeground(info(pct)) } catch (_: Exception) {} }
                }
            }
            try {
                withContext(Dispatchers.Default) {
                    when (op) {
                        RemixStudio.Op.IMPORT -> RemixStudio.import(ctx, Uri.parse(inputData.getString(KEY_URI)), cancelled)
                        RemixStudio.Op.SEPARATE -> RemixStudio.separate(ctx, cancelled)
                        RemixStudio.Op.REPLACE -> RemixStudio.replace(ctx, inputData.getString(KEY_STEM)!!,
                            Timbre.byId(inputData.getString(KEY_TIMBRE)!!)!!, cancelled)
                        RemixStudio.Op.ORIENTAL -> RemixStudio.orientalize(ctx, cancelled)
                        RemixStudio.Op.EXPORT -> RemixStudio.export(ctx, MixKind.valueOf(inputData.getString(KEY_KIND)!!),
                            inputData.getInt(KEY_KBPS, 192), cancelled)
                    }
                }
                Result.success()
            } catch (e: SeparationCancelled) {
                Result.failure()
            } catch (e: InterruptedException) {
                Result.failure()
            } catch (e: OutOfMemoryError) {
                RemixStudio.setError("memory")
                Result.failure()
            } catch (e: Exception) {
                if (isStopped) Result.failure() else {
                    RemixStudio.setError(e.message ?: e.javaClass.simpleName)
                    Result.failure()
                }
            } finally {
                notifier.cancel()
                RemixStudio.setJob(null)
            }
        }
    }

    companion object {
        private const val NAME = "remix-studio"
        private const val KEY_OP = "op"
        private const val KEY_URI = "uri"
        private const val KEY_STEM = "stem"
        private const val KEY_TIMBRE = "timbre"
        private const val KEY_KIND = "kind"
        private const val KEY_KBPS = "kbps"

        private fun enqueue(ctx: Context, vararg pairs: Pair<String, Any?>) {
            val op = pairs.first { it.first == KEY_OP }.second as String
            RemixStudio.setJob(RemixStudio.Job(RemixStudio.Op.valueOf(op)))
            val req = OneTimeWorkRequestBuilder<RemixWorker>()
                .setInputData(workDataOf(*pairs))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, req)
        }

        fun import(ctx: Context, uri: Uri) = enqueue(ctx, KEY_OP to "IMPORT", KEY_URI to uri.toString())
        fun separate(ctx: Context) = enqueue(ctx, KEY_OP to "SEPARATE")
        fun replace(ctx: Context, stem: String, timbre: Timbre) =
            enqueue(ctx, KEY_OP to "REPLACE", KEY_STEM to stem, KEY_TIMBRE to timbre.id)
        fun orientalize(ctx: Context) = enqueue(ctx, KEY_OP to "ORIENTAL")
        fun export(ctx: Context, kind: MixKind, kbps: Int) =
            enqueue(ctx, KEY_OP to "EXPORT", KEY_KIND to kind.name, KEY_KBPS to kbps)

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
            RemixStudio.setJob(null)
        }
    }
}
