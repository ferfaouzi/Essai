package com.aimusicmaster.app.util

import android.content.Context
import com.aimusicmaster.app.local.AudioTools
import java.io.File

/** Helpers for standalone-mode songs, whose audioUrl is a file:// path inside the app. */
object LocalAudio {
    fun isLocal(url: String) = url.startsWith("file://")

    fun fileOf(url: String) = File(url.removePrefix("file://").substringBefore('?'))

    /**
     * Returns a file ready to export in [format] plus its real extension and MIME type. Local songs are MP3, or
     * AAC/M4A after an extension (Android has no MP3 encoder); WAV is decoded on the phone.
     */
    fun export(context: Context, url: String, format: String): Triple<File, String, String> {
        val src = fileOf(url)
        if (format == "wav") {
            val dir = File(context.cacheDir, "export").apply { mkdirs() }
            val out = File(dir, src.nameWithoutExtension + ".wav")
            if (!out.exists() || out.lastModified() < src.lastModified()) AudioTools.toWav(src, out)
            return Triple(out, "wav", "audio/wav")
        }
        return if (src.extension == "m4a") Triple(src, "m4a", "audio/mp4") else Triple(src, "mp3", "audio/mpeg")
    }
}
