package com.aimusicmaster.app.library

import android.content.Context
import com.aimusicmaster.app.App
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.local.LocalSong
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.singer.SingerStudio
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Settings › Stockage et données: what takes space on the phone, cache cleaning, and the full backup
 * (one .zip with every song, its cover and details, and the recorded voices) and its restore.
 */
object DataManager {
    data class Usage(
        val songs: Long, val singingEngine: Long, val singerProject: Long, val remixProject: Long,
        val voices: Long, val cache: Long, val freeOnPhone: Long,
    ) {
        val total get() = songs + singingEngine + singerProject + remixProject + voices + cache
    }

    private fun size(f: File): Long = if (!f.exists()) 0 else f.walk().filter { it.isFile }.sumOf { it.length() }

    fun usage(ctx: Context): Usage {
        val files = ctx.filesDir
        return Usage(
            songs = size(File(files, "studio")),
            singingEngine = size(File(files, "acestep")),
            singerProject = size(File(files, "singer")),
            remixProject = size(File(files, "remix")),
            voices = size(File(files, "voices")),
            cache = size(ctx.cacheDir),
            freeOnPhone = files.usableSpace,
        )
    }

    /** True while a song, a remix or a singing job runs (their working files are in the cache). */
    fun busy(ctx: Context): Boolean {
        val local = try { App.instance.local.store.jobs().any { it.status == "queued" || it.status == "running" } } catch (e: Exception) { false }
        return local || SingerStudio.state.value.job != null || RemixStudio.state.value.job != null ||
            AceStep.get(ctx).state.value.downloading
    }

    /**
     * Empties the cache (previews, exports already saved, work files, cover thumbnails) and removes temporary
     * leftovers in the app's files. Songs, projects, voices and the singing engine are never touched.
     * Returns the bytes freed, or -1 when a job is running (nothing is deleted then).
     */
    fun clearCache(ctx: Context): Long {
        if (busy(ctx)) return -1
        var freed = 0L
        ctx.cacheDir.listFiles()?.forEach { freed += size(it); it.deleteRecursively() }
        val leftovers = listOf(File(ctx.filesDir, "remix/importing"), File(ctx.filesDir, "studio/songs.json.tmp"),
            File(ctx.filesDir, "studio/jobs.json.tmp"), File(ctx.filesDir, "studio/drafts.json.tmp"))
        leftovers.forEach { if (it.exists()) { freed += size(it); it.deleteRecursively() } }
        File(ctx.filesDir, "studio").listFiles()?.filter { it.name.contains(".damaged-") && it.lastModified() < System.currentTimeMillis() - 7 * 86_400_000L }
            ?.forEach { freed += it.length(); it.delete() }
        return freed
    }

    // ---------------- full backup ----------------

    private const val MANIFEST = "aimusicmaster-backup.json"
    private val songsSer = ListSerializer(LocalSong.serializer())

    /** Writes every song (audio, cover, details) and the recorded voices into one ZIP. Returns the number of songs. */
    fun backup(ctx: Context, out: OutputStream, progress: (Float) -> Unit = {}): Int {
        val store = App.instance.local.store
        val songs = store.songs().filter { File(it.audioFile).exists() }
        val manifest = songs.map { s ->
            s.copy(audioFile = "audio/" + File(s.audioFile).name, coverFile = "covers/" + File(s.coverFile).name)
        }
        val voices = File(ctx.filesDir, "voices").walk().filter { it.isFile }.toList()
        val total = (songs.size * 2 + voices.size).coerceAtLeast(1)
        var done = 0
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(AppJson.encodeToString(songsSer, manifest).toByteArray())
            zip.closeEntry()
            for (s in songs) {
                for ((dir, path) in listOf("audio" to s.audioFile, "covers" to s.coverFile)) {
                    val f = File(path)
                    if (f.exists()) {
                        // audio is already compressed: store it as is (faster, same size)
                        zip.putNextEntry(ZipEntry("$dir/${f.name}"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    progress(++done / total.toFloat())
                }
            }
            val vroot = File(ctx.filesDir, "voices")
            for (v in voices) {
                zip.putNextEntry(ZipEntry("voices/" + v.relativeTo(vroot).invariantSeparatorsPath))
                v.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                progress(++done / total.toFloat())
            }
        }
        return songs.size
    }

    data class RestoreResult(val added: Int, val skipped: Int, val voices: Int)

    /** Reads a backup ZIP: songs not in the library are added (nothing existing is replaced or deleted). */
    fun restore(ctx: Context, input: InputStream): RestoreResult {
        val store = App.instance.local.store
        val known = store.songs().map { it.id }.toHashSet()
        var manifest: List<LocalSong>? = null
        var voices = 0
        val vroot = File(ctx.filesDir, "voices").apply { mkdirs() }
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.replace('\\', '/')
                if (e.isDirectory || name.split('/').any { it == ".." }) continue
                when {
                    name == MANIFEST -> manifest = AppJson.decodeFromString(songsSer, zip.readBytes().decodeToString())
                    name.startsWith("audio/") || name.startsWith("covers/") -> {
                        val dir = if (name.startsWith("audio/")) store.audioDir else store.coverDir
                        val dest = File(dir, name.substringAfterLast('/'))
                        if (!dest.exists()) dest.outputStream().use { zip.copyTo(it) }
                    }
                    name.startsWith("voices/") -> {
                        val dest = File(vroot, name.removePrefix("voices/"))
                        if (dest.canonicalPath.startsWith(vroot.canonicalPath) && !dest.exists()) {
                            dest.parentFile?.mkdirs()
                            dest.outputStream().use { zip.copyTo(it) }
                            voices++
                        }
                    }
                }
            }
        }
        val list = manifest ?: throw IOException("not_a_backup")
        var added = 0; var skipped = 0
        for (s in list.reversed()) {
            if (s.id in known) { skipped++; continue }
            val audio = File(store.audioDir, s.audioFile.substringAfterLast('/'))
            if (!audio.exists()) { skipped++; continue }
            store.putSong(s.copy(audioFile = audio.absolutePath, coverFile = File(store.coverDir, s.coverFile.substringAfterLast('/')).absolutePath))
            added++
        }
        if (added > 0) App.instance.repo.libraryChanged()
        try { SingerStudio.refreshVoices() } catch (_: Exception) {}
        return RestoreResult(added, skipped, voices)
    }
}
