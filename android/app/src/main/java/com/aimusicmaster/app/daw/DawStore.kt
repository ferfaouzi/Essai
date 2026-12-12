package com.aimusicmaster.app.daw

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.aimusicmaster.app.daw.core.AudioSource
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.Edit
import com.aimusicmaster.app.daw.core.PcmFile
import com.aimusicmaster.app.daw.core.Peaks
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.daw.core.SourceInfo
import com.aimusicmaster.app.daw.core.newId
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.core.Resampler
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Multitrack projects on the phone: filesDir/daw/<id>/project.json + sources/<sourceId>.wav (16-bit stereo 44.1 kHz,
 * with a .pk waveform overview) + the imported video, if any. Imported files are copied: the user's originals are
 * never modified, and every edit is non-destructive (clips point into sources that never change).
 */
object DawStore {
    private const val TAG = "DawStore"
    const val MAX_IMPORT_SEC = 20 * 60

    fun root(ctx: Context) = File(ctx.filesDir, "daw").apply { mkdirs() }
    fun dir(ctx: Context, id: String) = File(root(ctx), id)
    fun sourceFile(ctx: Context, projectId: String, sourceId: String) = File(dir(ctx, projectId), "sources/$sourceId.wav")
    fun peaksFile(ctx: Context, projectId: String, sourceId: String) = File(dir(ctx, projectId), "sources/$sourceId.pk")

    fun list(ctx: Context): List<DawProject> = root(ctx).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { d ->
        try { load(ctx, d.name) } catch (e: Exception) { Log.w(TAG, "skipping ${d.name}", e); null }
    }.sortedByDescending { it.updatedAt }

    fun load(ctx: Context, id: String): DawProject {
        val d = dir(ctx, id)
        val f = File(d, "project.json"); val bak = File(d, "project.json.bak")
        return try { DawProject.fromJson(f.readText()) } catch (e: Exception) {
            if (bak.exists()) DawProject.fromJson(bak.readText()) else throw e
        }
    }

    @Synchronized
    fun save(ctx: Context, p: DawProject) {
        val d = dir(ctx, p.id).apply { mkdirs() }
        val f = File(d, "project.json"); val tmp = File(d, "project.json.tmp")
        tmp.writeText(p.toJson())
        if (f.exists()) f.copyTo(File(d, "project.json.bak"), overwrite = true)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun create(ctx: Context, name: String): DawProject {
        val p = DawProject(name = name)
        save(ctx, p)
        return p
    }

    fun delete(ctx: Context, id: String) { dir(ctx, id).deleteRecursively() }

    fun duplicate(ctx: Context, id: String, name: String): DawProject {
        val p = load(ctx, id)
        val n = p.copy(id = newId(), name = name, createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(),
            videoFile = p.videoFile?.let { File(it).name })
        val to = dir(ctx, n.id)
        dir(ctx, id).copyRecursively(to, overwrite = true)
        val fixed = n.copy(videoFile = n.videoFile?.let { File(to, it).absolutePath })
        save(ctx, fixed)
        return fixed
    }

    /** Removes the files of sources no clip uses (on close: the undo history is gone by then). */
    fun cleanUnused(ctx: Context, p: DawProject): DawProject {
        val unused = Edit.unusedSources(p)
        if (unused.isEmpty()) return p
        for (s in unused) { sourceFile(ctx, p.id, s).delete(); peaksFile(ctx, p.id, s).delete() }
        val n = p.copy(sources = p.sources - unused)
        save(ctx, n)
        return n
    }

    fun displayName(ctx: Context, uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "audio"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
        } catch (_: Exception) {}
        return name
    }

    class Imported(val source: SourceInfo, val name: String, val video: File?)

    /**
     * Imports any audio (MP3, WAV, AAC/M4A, FLAC, OGG…) or video (MP4: its sound becomes a track, the video is kept
     * in the project for MP4 export) as a new source.
     */
    fun import(ctx: Context, p: DawProject, uri: Uri, progress: (Float) -> Unit, cancelled: () -> Boolean, title: String? = null): Imported {
        val file = displayName(ctx, uri)
        val name = title?.let { it + "." + file.substringAfterLast('.', "mp3") } ?: file
        val mime = try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null } ?: ""
        val ext = name.substringAfterLast('.', "").lowercase().take(5)
        val isVideo = mime.startsWith("video/") || ext in setOf("mp4", "m4v", "mov", "3gp", "webm", "mkv")
        val work = File(ctx.cacheDir, "daw-import").apply { deleteRecursively(); mkdirs() }
        try {
            val copy = File(work, "source.${ext.ifEmpty { if (isVideo) "mp4" else "audio" }}")
            ctx.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it, 1 shl 16) } }
                ?: throw IOException("cannot_read")
            progress(0.15f)
            if (cancelled()) throw InterruptedException()
            val info = try { AudioTools.info(copy) } catch (e: Exception) { throw IOException(if (isVideo) "no_audio_in_video" else "not_audio") }
            if (info.durationMs > MAX_IMPORT_SEC * 1000L) throw IOException("too_long")
            val decoded = File(work, "decoded.wav")
            AudioTools.toWav(copy, decoded)
            progress(0.55f)
            if (cancelled()) throw InterruptedException()
            val src = addWav(ctx, p, decoded, name.substringBeforeLast('.'), SourceInfo.KIND_IMPORT) { progress(0.55f + it * 0.4f) }
            var video: File? = null
            if (isVideo) {
                video = File(dir(ctx, p.id), "video-${src.id}.${ext.ifEmpty { "mp4" }}")
                copy.copyTo(video, overwrite = true)
            }
            progress(1f)
            return Imported(src, name, video)
        } finally {
            work.deleteRecursively()
        }
    }

    /** Makes a project source from any WAV (any rate, mono or stereo): resampled to 44.1 kHz stereo, with peaks. */
    fun addWav(ctx: Context, p: DawProject, wav: File, name: String, kind: String, parent: String? = null,
               progress: (Float) -> Unit = {}): SourceInfo {
        val id = newId()
        val out = sourceFile(ctx, p.id, id).apply { parentFile?.mkdirs() }
        val tmp = File(out.parentFile, "$id.tmp")
        val frames = WavReader(wav).use { r ->
            if (r.sampleRate == SR && !r.isFloat) {
                PcmFile.fromWav(wav, tmp)
            } else {
                WavWriter(tmp, SR, 2).use { w -> Resampler(r.sampleRate, SR).process(r, w, stereo = true, progress = progress) }
                WavReader(tmp).use { it.frames }
            }
        }
        if (frames <= 0) { tmp.delete(); throw IOException("empty") }
        if (!tmp.renameTo(out)) throw IOException("cannot_store")
        PcmFile(out).use { peaksFile(ctx, p.id, id).writeBytes(Peaks.build(it)) }
        return SourceInfo(id, name.take(80), frames, kind, parent)
    }
}

/** Open source files of the current project, shared by the player, the exports and the waveform view. */
class SourceCache(private val ctx: Context) {
    private var projectId: String? = null
    private val open = ConcurrentHashMap<String, AudioSource>()
    private val peaks = ConcurrentHashMap<String, ByteArray>()

    @Synchronized
    fun use(p: DawProject) {
        if (p.id != projectId) { closeAll(); projectId = p.id }
        for (id in p.sources.keys) {
            if (open[id] == null) {
                try { open[id] = PcmFile(DawStore.sourceFile(ctx, p.id, id)) } catch (e: Exception) { Log.w("SourceCache", "source $id", e) }
            }
            if (peaks[id] == null) peaks[id] = Peaks.load(DawStore.peaksFile(ctx, p.id, id))
        }
    }

    fun get(id: String): AudioSource? = open[id]
    fun peaks(id: String): ByteArray = peaks[id] ?: ByteArray(0)

    @Synchronized
    fun closeAll() {
        open.values.forEach { try { it.close() } catch (_: Exception) {} }
        open.clear(); peaks.clear(); projectId = null
    }
}
