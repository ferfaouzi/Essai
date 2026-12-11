package com.aimusicmaster.app.singer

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
import com.aimusicmaster.app.remix.core.SeparationCancelled
import com.aimusicmaster.app.synth.RenderCancelled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Runs one AI Singer operation in the foreground (notification with the percentage), one at a time. */
class SingerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info(null)

    private fun info(percent: Int?): ForegroundInfo {
        val b = NotificationCompat.Builder(applicationContext, App.CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(applicationContext.getString(R.string.singer_notif))
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
        if (percent == null) b.setProgress(0, 0, true) else b.setProgress(100, percent, false).setContentText("$percent %")
        return ForegroundInfo(0x7e32, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        SingerStudio.init(ctx)
        val op = SingerStudio.Op.valueOf(inputData.getString(KEY_OP) ?: return Result.failure())
        try { setForeground(getForegroundInfo()) } catch (_: Exception) {}
        SingerStudio.setError(null)
        SingerStudio.setJob(SingerStudio.Job(op))
        val cancelled = { isStopped }
        val d = inputData
        return coroutineScope {
            val notifier = launch {
                var last = -1
                while (isActive) {
                    delay(2000)
                    val pct = ((SingerStudio.state.value.job?.progress ?: 0f) * 100).toInt()
                    if (pct != last) { last = pct; try { setForeground(info(pct)) } catch (_: Exception) {} }
                }
            }
            try {
                withContext(Dispatchers.Default) {
                    when (op) {
                        SingerStudio.Op.CREATE -> SingerStudio.create(d.getBoolean(KEY_CHOIR, false), cancelled)
                        SingerStudio.Op.IMPORT_SONG -> SingerStudio.importSong(Uri.parse(d.getString(KEY_URI)), cancelled)
                        SingerStudio.Op.IMPORT_INSTRUMENTAL -> SingerStudio.importInstrumental(Uri.parse(d.getString(KEY_URI)), cancelled)
                        SingerStudio.Op.SING_OVER -> SingerStudio.singOver(d.getBoolean(KEY_CHOIR, false), cancelled)
                        SingerStudio.Op.REPLACE -> SingerStudio.replace(false, cancelled)
                        SingerStudio.Op.SINGER -> SingerStudio.replace(true, cancelled)
                        SingerStudio.Op.STYLE -> SingerStudio.restyle(cancelled)
                        SingerStudio.Op.MAGIC -> SingerStudio.magic(d.getString(KEY_TARGET)!!, d.getDouble(KEY_T0, 0.0), d.getDouble(KEY_T1, 0.0),
                            d.getString(KEY_TEXT) ?: "", cancelled)
                        SingerStudio.Op.TEMPO -> SingerStudio.tempo(d.getDouble(KEY_FACTOR, 1.0), cancelled)
                        SingerStudio.Op.EXPORT -> SingerStudio.export(ctx, d.getString(KEY_KIND) ?: "final", d.getInt(KEY_KBPS, 320), cancelled)
                        SingerStudio.Op.VIDEO -> SingerStudio.exportVideo(ctx, cancelled)
                        SingerStudio.Op.ADD_VOICE -> SingerStudio.addVoice(d.getString(KEY_URI)?.let { Uri.parse(it) },
                            d.getString(KEY_FILE)?.let { File(it) }, d.getString(KEY_TEXT) ?: "", d.getString(KEY_CONSENT) ?: "", cancelled)
                    }
                    if (op in LIBRARY_OPS) SingerStudio.saveToLibrary(ctx)
                }
                Result.success()
            } catch (e: Exception) {
                val stopped = isStopped || e is InterruptedException || e is SeparationCancelled || e is RenderCancelled ||
                    e is kotlinx.coroutines.CancellationException
                if (!stopped) {
                    android.util.Log.e("SingerWorker", "$op failed", e)
                    SingerStudio.setError(e.message ?: e.javaClass.simpleName)
                }
                Result.failure()
            } catch (e: OutOfMemoryError) {
                SingerStudio.setError("memory")
                Result.failure()
            } finally {
                notifier.cancel()
                SingerStudio.setJob(null)
            }
        }
    }

    companion object {
        /** Operations that make a new sung version: the result goes to the Library automatically. */
        private val LIBRARY_OPS = setOf(SingerStudio.Op.CREATE, SingerStudio.Op.SING_OVER, SingerStudio.Op.REPLACE,
            SingerStudio.Op.SINGER, SingerStudio.Op.STYLE, SingerStudio.Op.MAGIC, SingerStudio.Op.TEMPO)
        private const val NAME = "singer-studio"
        private const val KEY_OP = "op"
        private const val KEY_URI = "uri"
        private const val KEY_FILE = "file"
        private const val KEY_CHOIR = "choir"
        private const val KEY_TARGET = "target"
        private const val KEY_T0 = "t0"
        private const val KEY_T1 = "t1"
        private const val KEY_TEXT = "text"
        private const val KEY_CONSENT = "consent"
        private const val KEY_FACTOR = "factor"
        private const val KEY_KIND = "kind"
        private const val KEY_KBPS = "kbps"

        private fun enqueue(ctx: Context, op: SingerStudio.Op, vararg pairs: Pair<String, Any?>) {
            SingerStudio.setError(null)
            SingerStudio.setJob(SingerStudio.Job(op))
            val req = OneTimeWorkRequestBuilder<SingerWorker>()
                .setInputData(workDataOf(KEY_OP to op.name, *pairs))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, req)
        }

        fun create(ctx: Context, choir: Boolean) = enqueue(ctx, SingerStudio.Op.CREATE, KEY_CHOIR to choir)
        fun importSong(ctx: Context, uri: Uri) = enqueue(ctx, SingerStudio.Op.IMPORT_SONG, KEY_URI to uri.toString())
        fun importInstrumental(ctx: Context, uri: Uri) = enqueue(ctx, SingerStudio.Op.IMPORT_INSTRUMENTAL, KEY_URI to uri.toString())
        fun singOver(ctx: Context, choir: Boolean) = enqueue(ctx, SingerStudio.Op.SING_OVER, KEY_CHOIR to choir)
        fun replace(ctx: Context) = enqueue(ctx, SingerStudio.Op.REPLACE)
        fun singer(ctx: Context) = enqueue(ctx, SingerStudio.Op.SINGER)
        fun restyle(ctx: Context) = enqueue(ctx, SingerStudio.Op.STYLE)
        fun magic(ctx: Context, target: String, t0: Double, t1: Double, lyrics: String) =
            enqueue(ctx, SingerStudio.Op.MAGIC, KEY_TARGET to target, KEY_T0 to t0, KEY_T1 to t1, KEY_TEXT to lyrics)
        fun tempo(ctx: Context, factor: Double) = enqueue(ctx, SingerStudio.Op.TEMPO, KEY_FACTOR to factor)
        fun export(ctx: Context, kind: String, kbps: Int) = enqueue(ctx, SingerStudio.Op.EXPORT, KEY_KIND to kind, KEY_KBPS to kbps)
        fun video(ctx: Context) = enqueue(ctx, SingerStudio.Op.VIDEO)
        fun addVoice(ctx: Context, uri: Uri?, recorded: File?, name: String, consent: String) =
            enqueue(ctx, SingerStudio.Op.ADD_VOICE, KEY_URI to uri?.toString(), KEY_FILE to recorded?.absolutePath, KEY_TEXT to name, KEY_CONSENT to consent)

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
            SingerStudio.setJob(null)
        }
    }
}
