package com.aimusicmaster.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

object Share {
    /** Downloads the MP3 to the app cache and opens the Android share sheet (WhatsApp, Telegram, etc.). */
    suspend fun shareSong(context: Context, url: String, title: String): Boolean {
        val file = withContext(Dispatchers.IO) {
            try {
                val dir = File(context.cacheDir, "share").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "song" }.take(60)
                if (LocalAudio.isLocal(url)) {
                    val src = LocalAudio.fileOf(url)
                    val out = File(dir, "$safe.${src.extension}")
                    src.copyTo(out, overwrite = true)
                    return@withContext out
                }
                val out = File(dir, "$safe.mp3")
                App.instance.client.http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("http ${resp.code}")
                    out.outputStream().use { o -> resp.body!!.byteStream().copyTo(o) }
                }
                out
            } catch (e: IOException) {
                null
            }
        } ?: return false
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (file.extension == "m4a") "audio/mp4" else "audio/mpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun shareText(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun copy(context: Context, label: String, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
