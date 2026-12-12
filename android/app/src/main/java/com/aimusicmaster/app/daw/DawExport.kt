package com.aimusicmaster.app.daw

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.aimusicmaster.app.daw.core.AudioSource
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.FlacWriter
import com.aimusicmaster.app.daw.core.Render
import com.aimusicmaster.app.library.SongLibrary
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.RemixStudio
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Export formats of the studio. */
enum class ExportFormat(val ext: String, val mime: String) {
    MP3("mp3", "audio/mpeg"), WAV("wav", "audio/wav"), FLAC("flac", "audio/flac"), M4A("m4a", "audio/mp4"), MP4("mp4", "video/mp4")
}

data class ExportResult(val name: String, val file: File, val uri: Uri?, val mime: String, val libraryId: String?)

/**
 * Renders the project (exactly what the player plays) and writes MP3 / WAV / FLAC / M4A, or an MP4 that puts the new
 * mix on the imported video's picture. Files go to Music/AI Music Master (videos: Movies/AI Music Master) and,
 * if asked, to the Library.
 */
object DawExport {
    fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "Projet" }.take(60)

    fun export(
        ctx: Context, p: DawProject, sources: (String) -> AudioSource?, format: ExportFormat, kbps: Int, toLibrary: Boolean,
        progress: (Float) -> Unit, cancelled: () -> Boolean,
    ): ExportResult {
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.startsWith("daw-")) it.delete() }
        val base = safe(p.name)
        val out = File(dir, "daw-$base.${format.ext}")
        val wav = File(dir, "daw-$base-mix.wav")
        val mixShare = if (format == ExportFormat.WAV || format == ExportFormat.FLAC) 0.9f else 0.7f
        when (format) {
            ExportFormat.FLAC -> FlacWriter(out, p.sampleRate, 2).use { w ->
                Render.mixdown(p, sources, { b, n -> w.write(b, n) }, progress = { progress(it * mixShare) }, cancelled = cancelled)
            }
            else -> Render.mixdownToWav(p, sources, wav, progress = { progress(it * mixShare) }, cancelled = cancelled)
        }
        when (format) {
            ExportFormat.WAV -> { wav.renameTo(out) }
            ExportFormat.MP3 -> { RemixStudio.encodeMp3(ctx, wav, out, kbps) }
            ExportFormat.M4A -> { toAac(wav, out, kbps) }
            ExportFormat.MP4 -> {
                val video = p.videoFile?.let(::File)?.takeIf { it.exists() } ?: throw IOException("no_video")
                val m4a = File(dir, "daw-$base-audio.m4a")
                toAac(wav, m4a, kbps)
                progress(0.85f)
                muxVideo(video, m4a, out)
                m4a.delete()
            }
            ExportFormat.FLAC -> {}
        }
        if (!out.exists() || out.length() < 100) throw IOException("export_failed")
        progress(0.93f)
        val shown = out.name.removePrefix("daw-")
        val uri = saveToMedia(ctx, out, shown, format)
        var libId: String? = null
        if (toLibrary && format != ExportFormat.MP4) {
            try {
                val src = if (format == ExportFormat.MP3 || !wav.exists()) out else wav
                libId = SongLibrary.saveAudio(ctx, src, null, p.name, "", "Studio multipiste", "", instrumental = false,
                    provider = "daw", source = "daw", kbps = if (format == ExportFormat.MP3) kbps else 256)
            } catch (e: Exception) { Log.w("DawExport", "library save failed", e) }
        }
        wav.delete()
        progress(1f)
        return ExportResult(shown, out, uri, format.mime, libId)
    }

    private fun toAac(wav: File, out: File, kbps: Int) {
        com.aimusicmaster.app.remix.core.WavReader(wav).use { r ->
            AudioTools.AacWriter(out, r.sampleRate, 2, kbps.coerceIn(96, 320) * 1000).use { w ->
                val block = 4096; val f = FloatArray(block * 2); val s = ShortArray(block * 2)
                var pos = 0L
                while (pos < r.frames) {
                    val n = minOf(block.toLong(), r.frames - pos).toInt()
                    r.read(pos, n, f)
                    for (i in 0 until n * 2) s[i] = (f[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    w.writeInterleaved(s, n * 2)
                    pos += n
                }
            }
        }
    }

    /** New MP4 = the original video track (copied, not re-encoded) + the new AAC sound. */
    fun muxVideo(video: File, audio: File, out: File) {
        val vx = MediaExtractor(); val ax = MediaExtractor()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            vx.setDataSource(video.absolutePath); ax.setDataSource(audio.absolutePath)
            val vt = (0 until vx.trackCount).firstOrNull { vx.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: throw IOException("no_video_track")
            val at = (0 until ax.trackCount).first { ax.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val vf = vx.getTrackFormat(vt)
            if (vf.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(vf.getInteger(MediaFormat.KEY_ROTATION))
            vx.selectTrack(vt); ax.selectTrack(at)
            val mv = muxer.addTrack(vf); val ma = muxer.addTrack(ax.getTrackFormat(at))
            val videoDurUs = if (vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            muxer.start()
            val buf = ByteBuffer.allocate(4 shl 20)
            val info = MediaCodec.BufferInfo()
            var vDone = false; var aDone = false
            // interleave by time
            while (!vDone || !aDone) {
                val takeVideo = !vDone && (aDone || vx.sampleTime <= ax.sampleTime)
                val ex = if (takeVideo) vx else ax
                val n = ex.readSampleData(buf, 0)
                if (n < 0 || (!takeVideo && ex.sampleTime > videoDurUs)) { if (takeVideo) vDone = true else aDone = true; continue }
                info.offset = 0; info.size = n; info.presentationTimeUs = ex.sampleTime
                info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(if (takeVideo) mv else ma, buf, info)
                ex.advance()
            }
            muxer.stop()
        } finally {
            try { muxer.release() } catch (_: Exception) {}
            vx.release(); ax.release()
        }
    }

    private fun saveToMedia(ctx: Context, file: File, name: String, format: ExportFormat): Uri? {
        val isVideo = format == ExportFormat.MP4
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC) + "/AI Music Master")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = if (isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val resolver = ctx.contentResolver
        val uri = try { resolver.insert(coll, values) } catch (e: Exception) { Log.w("DawExport", "insert", e); null } ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: throw IOException("no output")
            values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null); null
        }
    }
}
