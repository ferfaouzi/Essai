package com.aimusicmaster.app.remix

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.Mixer
import com.aimusicmaster.app.remix.core.RemixEngine
import com.aimusicmaster.app.remix.core.RemixProject
import com.aimusicmaster.app.remix.core.Timbre
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/**
 * The remix studio on the phone: one current project in filesDir/remix/current, the engine files shipped in the
 * APK's native-library folder (extracted at install), and the state the screen shows. Long operations run in
 * [RemixWorker] (foreground, survives the screen going off); this object holds their progress.
 */
object RemixStudio {
    const val MAX_SECONDS = 15 * 60

    enum class Op { IMPORT, SEPARATE, REPLACE, ORIENTAL, EXPORT }

    data class Job(val op: Op, val detail: String = "", val progress: Float = 0f, val startedAt: Long = System.currentTimeMillis()) {
        /** Seconds left, from the time spent so far (null until the progress is meaningful). */
        val remainingSec: Long?
            get() {
                if (progress < 0.04f) return null
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000.0
                return (elapsed * (1 - progress) / progress).toLong()
            }
    }

    data class Export(val name: String, val uri: Uri?, val file: File, val mime: String)

    data class State(
        val project: RemixProject? = null,
        val version: Int = 0,            // bumped on every project change (recomposition key)
        val job: Job? = null,
        val error: String? = null,
        val lastExport: Export? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (::appCtx.isInitialized) return
        appCtx = ctx.applicationContext
        val dir = projectDir(appCtx)
        if (File(dir, "project.properties").exists() && File(dir, "original.wav").exists()) {
            _state.update { it.copy(project = RemixProject(dir).load()) }
        }
    }

    fun projectDir(ctx: Context) = File(ctx.filesDir, "remix/current")

    private fun lib(ctx: Context, name: String) = File(ctx.applicationInfo.nativeLibraryDir, name)
    fun demucsModel(ctx: Context) = lib(ctx, "libaimm_demucs.so")
    fun notesModel(ctx: Context) = lib(ctx, "libaimm_notes.so")
    fun soundFont(ctx: Context) = lib(ctx, "libaimm_sounds.so")
    fun mp3Encoder(ctx: Context) = lib(ctx, "libaimm_mp3.so")

    /** True when the APK carries the separation model, the note model, the sounds and the MP3 encoder. */
    fun available(ctx: Context) = listOf(demucsModel(ctx), notesModel(ctx), soundFont(ctx), mp3Encoder(ctx)).all { it.exists() }

    fun threads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private fun engine(ctx: Context) = RemixEngine(demucsModel(ctx), notesModel(ctx), soundFont(ctx), threads())

    fun changed() = _state.update { it.copy(version = it.version + 1) }
    fun setError(msg: String?) = _state.update { it.copy(error = msg) }
    internal fun setJob(job: Job?) = _state.update { it.copy(job = job) }
    internal fun progress(p: Float) = _state.update { s -> s.copy(job = s.job?.copy(progress = p.coerceIn(0f, 1f))) }

    // ---------------- operations (called by RemixWorker, on a background thread) ----------------

    /** Copies the chosen file, decodes it (MP3, WAV, M4A... whatever Android decodes) and makes it the project. */
    fun import(ctx: Context, uri: Uri, cancelled: () -> Boolean) {
        val resolver = ctx.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "song"; var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val work = File(ctx.cacheDir, "remix-import").apply { deleteRecursively(); mkdirs() }
        val ext = name.substringAfterLast('.', "audio").lowercase().take(5)
        val copy = File(work, "source.$ext")
        resolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it, 1 shl 16) } }
            ?: throw IOException("cannot read the file")
        if (size < 0) size = copy.length()
        progress(0.1f)
        val info = try { AudioTools.info(copy) } catch (e: Exception) { throw IOException("not an audio file") }
        if (info.durationMs > MAX_SECONDS * 1000L) throw IOException("too_long")
        val pcm = File(work, "decoded.wav")
        AudioTools.toWav(copy, pcm)
        if (cancelled()) throw InterruptedException()
        progress(0.4f)
        val dir = projectDir(ctx)
        val tmpDir = File(dir.parentFile, "importing").apply { deleteRecursively(); mkdirs() }
        val project = RemixProject(tmpDir)
        project.title = name.substringBeforeLast('.')
        project.sourceName = name
        project.sourceBytes = size
        engine(ctx).importWav(pcm, project) { progress(0.4f + it * 0.6f) }
        dir.deleteRecursively()
        if (!tmpDir.renameTo(dir)) throw IOException("cannot store the project")
        work.deleteRecursively()
        File(ctx.cacheDir, "remix-preview.wav").delete()
        _state.update { it.copy(project = RemixProject(dir).load(), version = it.version + 1, lastExport = null) }
    }

    fun separate(ctx: Context, cancelled: () -> Boolean) {
        val p = _state.value.project ?: throw IOException("no song")
        engine(ctx).separate(p, { progress(it) }, cancelled)
        File(ctx.cacheDir, "remix-preview.wav").delete()
        changed()
    }

    fun replace(ctx: Context, stem: String, timbre: Timbre, cancelled: () -> Boolean) {
        val p = _state.value.project ?: throw IOException("no song")
        engine(ctx).replace(p, stem, timbre, { progress(it) }, cancelled)
        File(ctx.cacheDir, "remix-preview.wav").delete()
        changed()
    }

    fun orientalize(ctx: Context, cancelled: () -> Boolean) {
        val p = _state.value.project ?: throw IOException("no song")
        engine(ctx).orientalize(p, { progress(it) }, cancelled)
        File(ctx.cacheDir, "remix-preview.wav").delete()
        changed()
    }

    /** Mix of [kind] as WAV, then MP3 at [kbps] (0 = keep WAV); saved in Music/AI Music Master. */
    fun export(ctx: Context, kind: MixKind, kbps: Int, cancelled: () -> Boolean): Export {
        val p = _state.value.project ?: throw IOException("no song")
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.startsWith("remix-")) it.delete() }
        val suffix = when (kind) { MixKind.FINAL -> "remix"; MixKind.INSTRUMENTAL -> "instrumental"; MixKind.VOCALS -> "voix"; MixKind.ORIGINAL -> "original" }
        val safe = p.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "song" }.take(60)
        val wav = File(dir, "remix-$safe - $suffix.wav")
        WavWriter(wav, 44_100, 2).use { Mixer.mix(p, kind, it, { f -> progress(f * if (kbps > 0) 0.6f else 0.95f) }, cancelled) }
        val file: File; val mime: String
        if (kbps > 0) {
            file = File(dir, "remix-$safe - $suffix.mp3")
            encodeMp3(ctx, wav, file, kbps)
            wav.delete()
            mime = "audio/mpeg"
        } else {
            file = wav; mime = "audio/wav"
        }
        progress(0.97f)
        val shownName = file.name.removePrefix("remix-")
        val uri = saveToMusic(ctx, file, shownName, mime)
        val e = Export(shownName, uri, file, mime)
        if (kind == MixKind.FINAL) {
            // the finished remix also goes to the Library (a failure there does not fail the export)
            try {
                com.aimusicmaster.app.library.SongLibrary.saveAudio(ctx, file, null, p.title.ifBlank { "Remix" } + " (remix)", "",
                    "Remix", "", instrumental = false, provider = "remix", source = "remix")
            } catch (ex: Exception) { android.util.Log.w("RemixStudio", "library save failed", ex) }
        }
        _state.update { it.copy(lastExport = e) }
        return e
    }

    fun encodeMp3(ctx: Context, wav: File, mp3: File, kbps: Int) {
        val pb = ProcessBuilder(mp3Encoder(ctx).absolutePath, "-i", wav.absolutePath, "-o", mp3.absolutePath, "-b", kbps.toString())
            .redirectErrorStream(true)
        val proc = pb.start()
        val log = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0 || !mp3.exists() || mp3.length() < 1000) throw IOException("mp3 encoder failed ($code): ${log.takeLast(300)}")
    }

    internal fun saveToMusic(ctx: Context, file: File, name: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/AI Music Master")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: throw IOException("no output")
            values.clear(); values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            null
        }
    }

    // ---------------- quick changes (on the screen) ----------------

    fun setGain(stem: String, gain: Float) = edit { it.tracks.getValue(stem).gain = gain }
    fun setMuted(stem: String, muted: Boolean) = edit { it.tracks.getValue(stem).muted = muted }
    fun restore(stem: String) = edit { it.tracks.getValue(stem).replacement = null }
    fun useReplacement(stem: String, timbre: Timbre) = edit { it.tracks.getValue(stem).replacement = timbre }

    private fun edit(block: (RemixProject) -> Unit) {
        val p = _state.value.project ?: return
        block(p)
        p.save()
        File(appCtx.cacheDir, "remix-preview.wav").delete()
        changed()
    }

    /** The current remix as a WAV for "After" (rebuilt only when the settings changed). */
    fun preview(ctx: Context): File? {
        val p = _state.value.project ?: return null
        if (!p.hasStems) return p.original
        val f = File(ctx.cacheDir, "remix-preview.wav")
        if (!f.exists()) {
            val tmp = File(ctx.cacheDir, "remix-preview.tmp")
            WavWriter(tmp, 44_100, 2).use { Mixer.mix(p, MixKind.FINAL, it) }
            tmp.renameTo(f)
        }
        return f
    }
}
