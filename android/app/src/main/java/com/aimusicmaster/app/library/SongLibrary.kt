package com.aimusicmaster.app.library

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.aimusicmaster.app.App
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.library.core.LibraryQuery
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.CoverArt
import com.aimusicmaster.app.local.LocalSong
import com.aimusicmaster.app.local.LocalStore
import com.aimusicmaster.app.remix.RemixStudio
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * The song library on the phone. Every song made in the app (Studio, Rythmes, Chant IA, Remix) is stored here:
 * audio + cover + details in the app's files (LocalStore), and a safety copy (audio + details .json) in
 * Documents/AI Music Master/Bibliothèque, which stays on the phone even if the app is uninstalled. "Restaurer"
 * reads that folder back.
 */
object SongLibrary {
    private const val TAG = "SongLibrary"
    const val BACKUP_DIR = "AI Music Master/Bibliothèque"
    private val backupPath get() = Environment.DIRECTORY_DOCUMENTS + "/" + BACKUP_DIR + "/"

    private fun store(): LocalStore = App.instance.local.store
    private fun changed() = try { App.instance.repo.libraryChanged() } catch (_: Exception) {}

    /**
     * Adds (or, with an existing [entryId], updates) a song from an audio file (WAV is encoded to MP3 [kbps];
     * MP3 / M4A are copied). Returns the library id. The previous audio of an updated song is replaced.
     */
    fun saveAudio(
        ctx: Context, audio: File, entryId: String?, title: String, lyrics: String, style: String, language: String,
        instrumental: Boolean, provider: String, source: String, settings: JsonObject = JsonObject(emptyMap()), kbps: Int = 192,
    ): String {
        val st = store()
        val old = entryId?.let { st.song(it) }
        val id = old?.id ?: UUID.randomUUID().toString()
        val stamp = System.currentTimeMillis()
        val isWav = audio.extension.equals("wav", true)
        var out = File(st.audioDir, "$id-$stamp.${if (isWav) "mp3" else audio.extension.lowercase()}")
        try {
            if (isWav) RemixStudio.encodeMp3(ctx, audio, out, kbps) else audio.copyTo(out, overwrite = true)
        } catch (e: Exception) {
            // no MP3 encoder: keep the WAV itself rather than lose the song
            Log.w(TAG, "mp3 encoding failed, keeping WAV", e)
            out.delete()
            out = File(st.audioDir, "$id-$stamp.${audio.extension.lowercase()}")
            audio.copyTo(out, overwrite = true)
        }
        val info = try { AudioTools.info(out) } catch (e: Exception) { out.delete(); throw IOException("audio_processing_failed") }
        val wf = try { AudioTools.waveform(out) } catch (e: Exception) { emptyList() }
        val cover = File(st.coverDir, "$id.jpg")
        if (old == null || !cover.exists()) CoverArt.make(id, wf, cover)
        val song = LocalSong(
            id = id, title = title.trim().ifEmpty { "Chanson" }.take(200), lyrics = lyrics, style = style, language = language,
            instrumental = instrumental, settings = settings, audioFile = out.absolutePath, coverFile = cover.absolutePath,
            durationMs = info.durationMs, sampleRate = info.sampleRate, channels = info.channels, bitrate = info.bitrate,
            waveform = wf, provider = provider, favorite = old?.favorite ?: false,
            createdAt = old?.createdAt ?: Instant.now().toString(), source = source, backupName = old?.backupName,
        )
        st.putSong(song)
        old?.audioFile?.takeIf { it != out.absolutePath }?.let { File(it).delete() }
        backupQuietly(ctx, song)
        changed()
        return id
    }

    // ---------------- safety copy (Documents/AI Music Master/Bibliothèque) ----------------

    private fun backupBase(s: LocalSong) = LibraryQuery.safeName(s.title) + " - " + s.id.take(8)

    /** Writes the safety copy; never throws (the song itself is already saved). */
    fun backupQuietly(ctx: Context, s: LocalSong) {
        try { backup(ctx, s) } catch (e: Exception) { Log.w(TAG, "backup failed for ${s.id}", e) }
    }

    private fun backup(ctx: Context, s: LocalSong) {
        val audio = File(s.audioFile)
        if (!audio.exists()) return
        removeBackup(ctx, s)
        val base = backupBase(s)
        val audioName = "$base.${audio.extension}"
        val audioUri = insert(ctx, audioName, mimeOf(audio)) { o -> audio.inputStream().use { it.copyTo(o) } } ?: return
        val meta = s.copy(audioFile = audioName, coverFile = "", waveform = emptyList(), backupName = base)
        val json = AppJson.encodeToString(LocalSong.serializer(), meta).toByteArray()
        if (insert(ctx, "$base.json", "application/json") { it.write(json) } == null) {
            ctx.contentResolver.delete(audioUri, null, null)
            return
        }
        store().updateSong(s.id) { it.copy(backupName = base) }
    }

    private fun mimeOf(f: File) = when (f.extension.lowercase()) {
        "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "m4a", "aac" -> "audio/mp4"; else -> "application/octet-stream"
    }

    private fun insert(ctx: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, backupPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try {
            r.openOutputStream(uri)?.use(write) ?: throw IOException("no output")
            values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            r.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            r.delete(uri, null, null)
            null
        }
    }

    /** Deletes this install's safety copy of [s] (copies left by an earlier install cannot be touched by Android rules). */
    fun removeBackup(ctx: Context, s: LocalSong) {
        val base = s.backupName ?: return
        try {
            val r = ctx.contentResolver
            r.delete(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf(backupPath, "$base.%"))
        } catch (e: Exception) {
            Log.w(TAG, "could not remove backup $base", e)
        }
    }

    /** Deletes a song (audio, cover, safety copy). Only called after the user confirmed. */
    fun delete(ctx: Context, id: String) {
        store().song(id)?.let { removeBackup(ctx, it) }
        store().deleteSong(id)
        changed()
    }

    // ---------------- restore ----------------

    data class RestoreResult(val added: Int, val skipped: Int, val failed: Int)

    /**
     * Imports every song of a folder the user picked (normally Documents/AI Music Master/Bibliothèque, or any folder of
     * MP3 / WAV / M4A): songs with their .json details come back exactly; other audio files come back with their name.
     * Songs already in the library are skipped.
     */
    fun restore(ctx: Context, tree: Uri, progress: (Int, Int) -> Unit = { _, _ -> }): RestoreResult {
        val r = ctx.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val files = mutableListOf<Pair<String, Uri>>()
        r.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(2) ?: ""
                val name = c.getString(1)
                if (mime != DocumentsContract.Document.MIME_TYPE_DIR && name != null) {
                    files += name to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        val byName = files.toMap()
        val st = store()
        val existing = st.songs()
        val knownIds = existing.map { it.id }.toHashSet()
        val knownNames = existing.mapNotNull { it.backupName }.toHashSet()
        var added = 0; var skipped = 0; var failed = 0
        val usedAudio = HashSet<String>()
        val metas = files.filter { it.first.endsWith(".json", true) }
        val audios = files.filter { it.first.substringAfterLast('.').lowercase() in AUDIO_EXT }
        val total = metas.size + audios.size
        var done = 0
        for ((name, uri) in metas) {
            progress(++done, total)
            try {
                val meta = r.openInputStream(uri)?.use { AppJson.decodeFromString(LocalSong.serializer(), it.readBytes().decodeToString()) } ?: continue
                usedAudio += meta.audioFile
                if (meta.id in knownIds) { skipped++; continue }
                val audioUri = byName[meta.audioFile]
                if (audioUri == null) { failed++; continue }
                if (importOne(ctx, audioUri, meta.audioFile, meta)) { added++; knownIds += meta.id } else failed++
            } catch (e: Exception) {
                Log.w(TAG, "restore $name failed", e); failed++
            }
        }
        for ((name, uri) in audios) {
            if (name in usedAudio) continue
            progress(++done, total)
            val base = name.substringBeforeLast('.')
            if (base in knownNames || existing.any { File(it.audioFile).name == name }) { skipped++; continue }
            val meta = LocalSong(id = UUID.randomUUID().toString(), title = base.take(200), audioFile = name, coverFile = "",
                provider = "import", source = "restored", backupName = base)
            try { if (importOne(ctx, uri, name, meta)) added++ else failed++ } catch (e: Exception) { failed++ }
        }
        if (added > 0) changed()
        return RestoreResult(added, skipped, failed)
    }

    private val AUDIO_EXT = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")

    private fun importOne(ctx: Context, uri: Uri, name: String, meta: LocalSong): Boolean {
        val st = store()
        val ext = name.substringAfterLast('.', "mp3").lowercase()
        val out = File(st.audioDir, "${meta.id}-${System.currentTimeMillis()}.$ext")
        ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } } ?: return false
        val info = try { AudioTools.info(out) } catch (e: Exception) { out.delete(); return false }
        val wf = try { AudioTools.waveform(out) } catch (e: Exception) { emptyList() }
        val cover = File(st.coverDir, "${meta.id}.jpg")
        CoverArt.make(meta.id, wf, cover)
        st.putSong(meta.copy(audioFile = out.absolutePath, coverFile = cover.absolutePath, waveform = wf,
            durationMs = info.durationMs, sampleRate = info.sampleRate, channels = info.channels, bitrate = info.bitrate))
        return true
    }

    // ---------------- actions ----------------

    /** Copy of a song (own audio file and cover), titled "… (copie)". */
    fun duplicate(ctx: Context, id: String, suffix: String): String {
        val st = store()
        val s = st.song(id) ?: throw IOException("song_not_found")
        val nid = UUID.randomUUID().toString()
        val src = File(s.audioFile)
        val audio = File(st.audioDir, "$nid-${System.currentTimeMillis()}.${src.extension}")
        src.copyTo(audio)
        val cover = File(st.coverDir, "$nid.jpg")
        CoverArt.make(nid, s.waveform, cover)
        val copy = s.copy(id = nid, parentId = s.id, title = (s.title + " " + suffix).take(200), audioFile = audio.absolutePath,
            coverFile = cover.absolutePath, favorite = false, createdAt = Instant.now().toString(), backupName = null)
        st.putSong(copy)
        backupQuietly(ctx, copy)
        changed()
        return nid
    }

    /**
     * Exports to Music/AI Music Master (audio) or Documents/AI Music Master (lyrics).
     * format: mp3 (with [kbps] 128 / 192 / 256 / 320) | wav | txt. Returns the shown file name.
     */
    fun export(ctx: Context, id: String, format: String, kbps: Int = 320): String {
        val s = store().song(id) ?: throw IOException("song_not_found")
        val dto = App.instance.local.toDto(s)
        val name = LibraryQuery.safeName(s.title)
        val dir = File(ctx.cacheDir, "library-export").apply { deleteRecursively(); mkdirs() }
        try {
            when (format) {
                "txt" -> {
                    val shown = "$name - paroles.txt"
                    insertTo(ctx, shown, "text/plain", Environment.DIRECTORY_DOCUMENTS + "/AI Music Master/",
                        LibraryQuery.lyricsText(dto).toByteArray()) ?: throw IOException("export_failed")
                    return shown
                }
                "wav" -> {
                    val wav = File(dir, "$name.wav")
                    AudioTools.toWav(File(s.audioFile), wav)
                    RemixStudio.saveToMusic(ctx, wav, wav.name, "audio/wav") ?: throw IOException("export_failed")
                    return wav.name
                }
                else -> {
                    val wav = File(dir, "decoded.wav")
                    AudioTools.toWav(File(s.audioFile), wav)
                    val mp3 = File(dir, "$name ($kbps kbps).mp3")
                    RemixStudio.encodeMp3(ctx, wav, mp3, kbps)
                    RemixStudio.saveToMusic(ctx, mp3, mp3.name, "audio/mpeg") ?: throw IOException("export_failed")
                    return mp3.name
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun insertTo(ctx: Context, name: String, mime: String, path: String, bytes: ByteArray): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try { r.openOutputStream(uri)?.use { it.write(bytes) }; uri } catch (e: Exception) { r.delete(uri, null, null); null }
    }

    /** Bytes used by the library's audio and covers. */
    fun bytesUsed(): Long = store().let { st -> listOf(st.audioDir, st.coverDir).sumOf { d -> d.walk().filter { it.isFile }.sumOf { it.length() } } }
}
