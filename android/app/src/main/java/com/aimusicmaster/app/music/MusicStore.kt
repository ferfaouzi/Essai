package com.aimusicmaster.app.music

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.DawStore
import com.aimusicmaster.app.daw.core.Edit
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.daw.DawExport
import com.aimusicmaster.app.library.SongLibrary
import com.aimusicmaster.app.music.core.Midi
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.music.core.SeqRender
import com.aimusicmaster.app.music.core.Sequence
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException

/**
 * Local storage of the scale editor: the user's own scales (filesDir/music/scales.json) and the creations
 * (filesDir/music/creations/<id>.json). The first saved version of a creation is kept as <id>.orig.json so the
 * user can always go back to it; transformations never touch audio files (they work on notes, and audio sent to
 * the multitrack studio is a new track made from a fresh render).
 */
object MusicStore {
    private fun dir(ctx: Context) = File(ctx.filesDir, "music").apply { mkdirs() }
    private fun creations(ctx: Context) = File(dir(ctx), "creations").apply { mkdirs() }
    private val scalesSer = ListSerializer(MusicScale.serializer())

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (f.exists()) f.copyTo(File(f.parentFile, f.name + ".bak"), overwrite = true)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw IOException("cannot_save") }
    }

    private fun <T> readWithBackup(f: File, parse: (String) -> T): T? {
        for (c in listOf(f, File(f.parentFile, f.name + ".bak"))) {
            if (!c.exists()) continue
            try { return parse(c.readText()) } catch (e: Exception) { Log.w("MusicStore", "damaged ${c.name}", e) }
        }
        return null
    }

    // ---------------- scales

    fun customScales(ctx: Context): List<MusicScale> =
        readWithBackup(File(dir(ctx), "scales.json")) { Sequence.JSON.decodeFromString(scalesSer, it) } ?: emptyList()

    /** Saves (adds or replaces by id) a user scale; a built-in scale is saved as a new custom copy. */
    fun saveScale(ctx: Context, s: MusicScale): MusicScale {
        val sc = if (s.builtIn) s.copy(id = java.util.UUID.randomUUID().toString().take(12), builtIn = false, family = "custom") else s.copy(family = "custom")
        val all = customScales(ctx).filter { it.id != sc.id } + sc
        writeAtomic(File(dir(ctx), "scales.json"), Sequence.JSON.encodeToString(scalesSer, all))
        return sc
    }

    fun deleteScale(ctx: Context, id: String) {
        writeAtomic(File(dir(ctx), "scales.json"), Sequence.JSON.encodeToString(scalesSer, customScales(ctx).filter { it.id != id }))
    }

    fun allScales(ctx: Context) = MusicScale.BUILT_IN + customScales(ctx)

    // ---------------- creations

    fun list(ctx: Context): List<Sequence> = (creations(ctx).listFiles() ?: emptyArray())
        .filter { it.name.endsWith(".json") && !it.name.endsWith(".orig.json") }
        .mapNotNull { f -> readWithBackup(f) { Sequence.fromJson(it) } }
        .sortedByDescending { it.updatedAt }

    fun load(ctx: Context, id: String): Sequence? = readWithBackup(File(creations(ctx), "$id.json")) { Sequence.fromJson(it) }

    fun save(ctx: Context, s: Sequence) {
        val f = File(creations(ctx), "${s.id}.json")
        val orig = File(creations(ctx), "${s.id}.orig.json")
        if (!orig.exists()) orig.writeText(s.toJson())
        writeAtomic(f, s.toJson())
    }

    fun original(ctx: Context, id: String): Sequence? = readWithBackup(File(creations(ctx), "$id.orig.json")) { Sequence.fromJson(it) }

    fun hasOriginal(ctx: Context, id: String) = File(creations(ctx), "$id.orig.json").exists()

    fun delete(ctx: Context, id: String) {
        creations(ctx).listFiles()?.filter { it.name.startsWith("$id.") }?.forEach { it.delete() }
    }

    fun duplicate(ctx: Context, s: Sequence, name: String): Sequence {
        val c = s.copy(id = java.util.UUID.randomUUID().toString().take(12), name = name.take(80), updatedAt = System.currentTimeMillis())
        save(ctx, c)
        return c
    }

    // ---------------- import / export

    fun importMidi(ctx: Context, uri: Uri, name: String, scale: MusicScale): Sequence {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("cannot_read")
        if (bytes.size > 4 shl 20) throw IOException("too_long")
        return Midi.read(bytes, name, scale)
    }

    /** Writes the .mid to Download/AI Music Master; returns the file in the cache (to share) and the public uri. */
    fun exportMidi(ctx: Context, s: Sequence): Pair<File, Uri?> {
        val out = File(File(ctx.cacheDir, "export").apply { mkdirs() }, DawExport.safe(s.name) + ".mid")
        out.writeBytes(Midi.write(s))
        return out to toMedia(ctx, out, "audio/midi", MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_DOWNLOADS)
    }

    /** Renders [loops] passes to a 44.1 kHz stereo WAV in the cache. */
    fun renderWav(ctx: Context, s: Sequence, loops: Int, name: String = "melody"): File {
        val a = SeqRender.render(s, loops)
        val f = File(File(ctx.cacheDir, "export").apply { mkdirs() }, "music-$name.wav")
        WavWriter(f, SR, 2).use { it.write(a, a.size / 2) }
        return f
    }

    /** MP3 in Music/AI Music Master and a new Library song. Returns the library id. */
    fun exportAudio(ctx: Context, s: Sequence, loops: Int): Pair<String, Uri?> {
        val wav = renderWav(ctx, s, loops)
        val mp3 = File(wav.parentFile, DawExport.safe(s.name) + ".mp3")
        try {
            RemixStudio.encodeMp3(ctx, wav, mp3, 256)
            val uri = toMedia(ctx, mp3, "audio/mpeg", MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MUSIC)
            val id = SongLibrary.saveAudio(ctx, mp3, null, s.name, "", "Mélodie · " + s.scale.name, "", instrumental = true,
                provider = "melody", source = "melody", kbps = 256)
            return id to uri
        } finally { wav.delete() }
    }

    private fun toMedia(ctx: Context, file: File, mime: String, coll: Uri, base: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$base/AI Music Master")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = try { r.insert(coll, values) } catch (e: Exception) { Log.w("MusicStore", "insert", e); null } ?: return null
        return try {
            r.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: throw IOException("no output")
            values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            r.update(uri, values, null, null); uri
        } catch (e: Exception) { r.delete(uri, null, null); null }
    }

    // ---------------- bridge to the multitrack studio

    /**
     * Renders the creation and adds it as a new audio track (a new source: nothing existing is changed) to the
     * multitrack project [projectId], or to a new project named after the creation. Returns the project id.
     */
    fun sendToProject(ctx: Context, s: Sequence, projectId: String?, loops: Int): String {
        val wav = renderWav(ctx, s, loops, "send")
        try {
            val open = DawSession.project
            if (projectId != null && open?.id == projectId) {
                val src = DawStore.addWav(ctx, open, wav, s.name, "bounce")
                DawSession.edit { p -> Edit.addSourceTrack(p, src, s.name).first }
                return projectId
            }
            val p0 = if (projectId != null) DawStore.load(ctx, projectId) else DawStore.create(ctx, s.name).copy(bpm = s.bpm, beatsPerBar = s.beatsPerBar)
            val src = DawStore.addWav(ctx, p0, wav, s.name, "bounce")
            val p = Edit.addSourceTrack(p0, src, s.name).first
            DawStore.save(ctx, p.copy(updatedAt = System.currentTimeMillis()))
            return p.id
        } finally { wav.delete() }
    }
}
