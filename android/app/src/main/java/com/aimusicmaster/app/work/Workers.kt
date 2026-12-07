package com.aimusicmaster.app.work

import android.Manifest
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.ui.MainActivity
import com.aimusicmaster.app.util.LocalAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private fun canNotify(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun openAppIntent(context: Context, songId: String?): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (songId != null) putExtra(MainActivity.EXTRA_SONG_ID, songId)
    }
    return PendingIntent.getActivity(
        context, songId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/**
 * Follows a generation job on the backend while the app is in the background and notifies when the song is ready.
 * Each run polls for up to ~8 minutes (WorkManager's limit is 10), then chains a new run if the job is still going.
 */
class JobWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: ""
        val repo = App.instance.repo
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 8 * 60_000) {
            val r = repo.job(jobId)
            val job = r.getOrNull()
            if (job == null) {
                val code = (r.exceptionOrNull() as? com.aimusicmaster.app.data.ApiException)?.code
                if (code == "job_not_found" || code == "invalid_token" || code == "missing_token") return Result.failure()
                return Result.retry()
            }
            when (job.status) {
                "succeeded" -> {
                    repo.libraryChanged()
                    notify(applicationContext, jobId.hashCode(), applicationContext.getString(R.string.notif_song_ready),
                        title, job.songId)
                    return Result.success()
                }
                "failed" -> {
                    notify(applicationContext, jobId.hashCode(), applicationContext.getString(R.string.notif_song_failed),
                        title, null)
                    return Result.success()
                }
                "cancelled" -> return Result.success()
            }
            delay(4000)
        }
        enqueue(applicationContext, jobId, title, WorkManagerPolicy.Append)
        return Result.success()
    }

    enum class WorkManagerPolicy { Replace, Append }

    companion object {
        private const val KEY_JOB = "job"
        private const val KEY_TITLE = "title"

        fun enqueue(context: Context, jobId: String, title: String, policy: WorkManagerPolicy = WorkManagerPolicy.Replace) {
            val req = OneTimeWorkRequestBuilder<JobWatchWorker>()
                .setInputData(workDataOf(KEY_JOB to jobId, KEY_TITLE to title))
                // local / offline jobs run on the phone: watching them needs no network
                .setConstraints(Constraints.Builder().setRequiredNetworkType(
                    if (App.instance.session.isLocal) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .setInitialDelay(if (policy == WorkManagerPolicy.Append) 2 else 0, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "job-$jobId",
                if (policy == WorkManagerPolicy.Append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                req,
            )
        }

        fun cancel(context: Context, jobId: String) {
            WorkManager.getInstance(context).cancelUniqueWork("job-$jobId")
        }

        fun notify(context: Context, id: Int, title: String, text: String, songId: String?) {
            if (!canNotify(context)) return
            val n = NotificationCompat.Builder(context, App.CHANNEL_JOBS)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context, songId))
                .build()
            try {
                NotificationManagerCompat.from(context).notify(id, n)
            } catch (_: SecurityException) {
            }
        }
    }
}

/** Saves a song (MP3 or WAV) into the phone's Music/AI Music Master folder through MediaStore (no storage permission). */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val name = inputData.getString(KEY_NAME) ?: "song"
        val format = inputData.getString(KEY_FORMAT) ?: "mp3"
        val ctx = applicationContext
        val local = if (LocalAudio.isLocal(url)) {
            try { LocalAudio.export(ctx, url, format) } catch (e: Exception) {
                JobWatchWorker.notify(ctx, url.hashCode(), ctx.getString(R.string.notif_download_failed), name, null)
                return@withContext Result.failure()
            }
        } else null
        val ext = local?.second ?: format
        val mime = local?.third ?: if (format == "wav") "audio/wav" else "audio/mpeg"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/AI Music Master")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: return@withContext Result.failure()
        try {
            if (local != null) {
                resolver.openOutputStream(uri)?.use { out -> local.first.inputStream().use { it.copyTo(out) } }
                    ?: throw IOException("cannot open output")
                if (local.first.parentFile?.name == "export") local.first.delete()
            } else {
                App.instance.client.http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("http ${resp.code}")
                    val body = resp.body ?: throw IOException("empty body")
                    resolver.openOutputStream(uri)?.use { out -> body.byteStream().copyTo(out) }
                        ?: throw IOException("cannot open output")
                }
            }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            JobWatchWorker.notify(ctx, url.hashCode(), ctx.getString(R.string.notif_download_done), "$name.$ext", null)
            Result.success()
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            if (runAttemptCount < 2) Result.retry() else {
                JobWatchWorker.notify(ctx, url.hashCode(), ctx.getString(R.string.notif_download_failed), name, null)
                Result.failure()
            }
        }
    }

    companion object {
        private const val KEY_URL = "url"
        private const val KEY_NAME = "name"
        private const val KEY_FORMAT = "format"

        fun enqueue(context: Context, url: String, name: String, format: String) {
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "song" }.take(80)
            val network = if (LocalAudio.isLocal(url)) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED
            val req = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(KEY_URL to url, KEY_NAME to safe, KEY_FORMAT to format))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("dl-$url", ExistingWorkPolicy.KEEP, req)
        }
    }
}
