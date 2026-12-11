package com.aimusicmaster.app.singer.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** How the voice is chosen for a generation. */
@Serializable
data class VoiceChoice(
    val gender: String = "female",          // female | male
    /** A voice from "My voices" (own recording or a clip the user is allowed to use), as timbre reference. */
    val voiceId: String? = null,
    /** Keep the singer of the current version (Voice identity lock): its voice is the timbre reference. */
    val keepCurrent: Boolean = true,
    val emotions: List<String> = emptyList(),  // emotional, powerful, soft, breathy, joyful, sad...
)

/** One state of the song. Files are names inside the project's files/ folder, shared between versions. */
@Serializable
data class Version(
    val id: Int,
    val op: String,                 // create | over | import | replace | magic_lyrics | magic_voice | magic_music | record | tempo
    val detail: String = "",
    val music: String,              // accompaniment kept under the voice
    val vocals: String? = null,     // lead voice (null: instrumental only)
    val lyrics: String = "",
    val timing: List<TimedLine> = emptyList(),
    val durationSec: Double = 0.0,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class SingerDoc(
    val title: String = "",
    val lyrics: String = "",                    // the editor's text (saved on every change)
    val voice: VoiceChoice = VoiceChoice(),
    val styles: List<String> = listOf("pop"),
    val bpm: Int? = null,                       // null = automatic
    val key: String? = null,                    // e.g. "A minor"; null = automatic
    val durationSec: Int = 60,
    val language: String = "fr",
    val seed: Int = 7,
    val fx: VoiceFxSettings = VoiceFxSettings(),
    val master: MasterSettings = MasterSettings(),
    val musicGain: Float = 1f,
    val musicMuted: Boolean = false,
    val voiceMuted: Boolean = false,
    val source: String? = null,                 // imported file name (Original for A/B)
    val detectedBpm: Double = 0.0,
    val detectedKey: String? = null,
    val versions: List<Version> = emptyList(),
    val current: Int = -1,                      // index in versions (undo / redo move it)
    val libraryId: String? = null,              // this song in the Library (updated after each new version)
)

/**
 * A singer project on disk:
 *   project.json     everything above (written atomically after every change: the app resumes where it stopped)
 *   source.wav       the imported song or instrumental, 44.1 kHz stereo ("Original" in the A/B comparison)
 *   files/          accompaniment and voice files of the versions
 *   cache/           rendered voice effects, preview mix, mastered export (rebuilt when something changes)
 */
class SingerProject(val dir: File) {
    var doc = SingerDoc()
        private set

    val source get() = File(dir, "source.wav")
    val filesDir get() = File(dir, "files")
    val cacheDir get() = File(dir, "cache")
    fun file(name: String) = File(filesDir, name)

    val version: Version? get() = doc.versions.getOrNull(doc.current)
    val canUndo get() = doc.current > 0
    val canRedo get() = doc.current < doc.versions.size - 1

    fun load(): SingerProject {
        val f = File(dir, "project.json")
        if (f.exists()) doc = try { JSON.decodeFromString(SingerDoc.serializer(), f.readText()) } catch (_: Exception) { SingerDoc() }
        return this
    }

    fun update(block: (SingerDoc) -> SingerDoc) {
        doc = block(doc)
        save()
    }

    fun save() {
        dir.mkdirs()
        val tmp = File(dir, "project.json.tmp")
        tmp.writeText(JSON.encodeToString(SingerDoc.serializer(), doc))
        if (!tmp.renameTo(File(dir, "project.json"))) { tmp.copyTo(File(dir, "project.json"), true); tmp.delete() }
    }

    /** A new file name in files/ (never reused, so older versions keep theirs). */
    fun newFile(prefix: String): File {
        filesDir.mkdirs()
        var i = doc.versions.size
        while (true) {
            val f = File(filesDir, "$prefix-$i.wav")
            if (!f.exists()) return f
            i++
        }
    }

    /** Adds [v] after the current version (later "redo" versions are dropped) and makes it current. */
    fun push(v: Version) {
        val kept = doc.versions.take(doc.current + 1)
        val id = (doc.versions.maxOfOrNull { it.id } ?: 0) + 1
        var list = kept + v.copy(id = id)
        // keep at most MAX versions: the oldest go (the first one, the original, stays)
        while (list.size > MAX_VERSIONS) list = listOf(list.first()) + list.drop(2)
        doc = doc.copy(versions = list, current = list.size - 1)
        save()
        collect()
    }

    fun undo() { if (canUndo) update { it.copy(current = it.current - 1) } }
    fun redo() { if (canRedo) update { it.copy(current = it.current + 1) } }

    /** Deletes files no version uses any more. */
    fun collect() {
        val used = doc.versions.flatMap { listOfNotNull(it.music, it.vocals) }.toSet()
        filesDir.listFiles()?.forEach { if (it.name !in used) it.delete() }
    }

    companion object {
        const val MAX_VERSIONS = 20
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
