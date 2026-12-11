package com.aimusicmaster.app.local

import android.content.Context
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.SongDraftDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant

@Serializable
data class LocalJob(
    val id: String,
    val kind: String,
    val status: String = "queued",
    val stage: String = "queued",
    val progress: Double = 0.0,
    val error: String? = null,
    val songId: String? = null,
    val request: JsonObject,
    val createdAt: String = Instant.now().toString(),
    val updatedAt: String = Instant.now().toString(),
    /** When the work started (epoch ms), for the elapsed time shown on the card. */
    val startedAt: Long? = null,
    /** Seconds left, when the engine can estimate them. */
    val etaSeconds: Int? = null,
)

@Serializable
data class LocalSong(
    val id: String,
    val parentId: String? = null,
    val title: String,
    val lyrics: String = "",
    val style: String = "",
    val generationPrompt: String = "",
    val language: String = "",
    val instrumental: Boolean = false,
    val settings: JsonObject = JsonObject(emptyMap()),
    val audioFile: String,
    val coverFile: String,
    val durationMs: Long = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val bitrate: Int = 0,
    val waveform: List<Float> = emptyList(),
    val provider: String = "elevenlabs",
    /** Offline edition: the phone voice that reads the lyrics ("fr-FR"), or "!reason" when there was none. */
    val voice: String = "",
    val favorite: Boolean = false,
    val createdAt: String = Instant.now().toString(),
    /** Where the song was made: studio | rhythm | singer | remix | restored ("" = older songs, read from settings). */
    val source: String = "",
    /** Name of its safety copy in Documents/AI Music Master/Bibliothèque (kept after uninstalling the app). */
    val backupName: String? = null,
)

/** On-device database for standalone mode: small JSON files, written atomically, guarded by one lock. */
class LocalStore(context: Context) {
    val root: File = File(context.filesDir, "studio").apply { mkdirs() }
    val audioDir: File = File(root, "audio").apply { mkdirs() }
    val coverDir: File = File(root, "covers").apply { mkdirs() }
    private val songsFile = File(root, "songs.json")
    private val jobsFile = File(root, "jobs.json")
    private val draftsFile = File(root, "drafts.json")
    private val lock = Any()

    /**
     * Reads a list. A damaged file is never treated as "empty" (the next save would then erase every song): the
     * previous good copy (.bak) is used, and the damaged file is kept aside for inspection.
     */
    private fun <T> read(file: File, ser: kotlinx.serialization.KSerializer<List<T>>): List<T> {
        val bak = File(file.parentFile, file.name + ".bak")
        if (file.exists()) {
            try {
                return AppJson.decodeFromString(ser, file.readText())
            } catch (e: Exception) {
                android.util.Log.e("LocalStore", "damaged ${file.name}, using the backup", e)
                file.copyTo(File(file.parentFile, file.name + ".damaged-" + System.currentTimeMillis()), overwrite = true)
            }
        }
        return try {
            if (bak.exists()) AppJson.decodeFromString(ser, bak.readText()) else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun <T> write(file: File, ser: kotlinx.serialization.KSerializer<List<T>>, items: List<T>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(AppJson.encodeToString(ser, items))
        if (file.exists()) file.copyTo(File(file.parentFile, file.name + ".bak"), overwrite = true)
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    private val songSer = ListSerializer(LocalSong.serializer())
    private val jobSer = ListSerializer(LocalJob.serializer())
    private val draftSer = ListSerializer(SongDraftDto.serializer())

    fun songs(): List<LocalSong> = synchronized(lock) { read(songsFile, songSer) }
    fun song(id: String): LocalSong? = songs().firstOrNull { it.id == id }
    fun putSong(s: LocalSong) = synchronized(lock) {
        write(songsFile, songSer, listOf(s) + read(songsFile, songSer).filterNot { it.id == s.id })
    }
    fun updateSong(id: String, f: (LocalSong) -> LocalSong): LocalSong? = synchronized(lock) {
        val list = read(songsFile, songSer)
        val cur = list.firstOrNull { it.id == id } ?: return null
        val next = f(cur)
        write(songsFile, songSer, list.map { if (it.id == id) next else it })
        next
    }
    fun deleteSong(id: String) = synchronized(lock) {
        val list = read(songsFile, songSer)
        list.firstOrNull { it.id == id }?.let { File(it.audioFile).delete(); File(it.coverFile).delete() }
        write(songsFile, songSer, list.filterNot { it.id == id })
    }

    /**
     * Jobs are read from disk once and kept in memory: a song updates its progress every second and checks for the
     * cancel button twice a second, and parsing the whole jobs file each time took processor time from the engine.
     * Every change is still written to disk at once (a stopped app resumes from it).
     */
    @Volatile private var jobsCache: List<LocalJob>? = null
    private fun jobsLocked(): List<LocalJob> = jobsCache ?: read(jobsFile, jobSer).also { jobsCache = it }
    private fun writeJobs(list: List<LocalJob>) { jobsCache = list; write(jobsFile, jobSer, list) }

    fun jobs(): List<LocalJob> = synchronized(lock) { jobsLocked() }
    fun job(id: String): LocalJob? = jobs().firstOrNull { it.id == id }
    fun putJob(j: LocalJob) = synchronized(lock) {
        writeJobs((listOf(j) + jobsLocked().filterNot { it.id == j.id }).take(200))
    }
    /** Returns null when the job no longer exists; never overwrites a cancelled job unless [force]. */
    fun updateJob(id: String, force: Boolean = false, f: (LocalJob) -> LocalJob): LocalJob? = synchronized(lock) {
        val list = jobsLocked()
        val cur = list.firstOrNull { it.id == id } ?: return null
        if (cur.status == "cancelled" && !force) return cur
        val next = f(cur).copy(updatedAt = Instant.now().toString())
        if (next == cur.copy(updatedAt = next.updatedAt)) return cur
        writeJobs(list.map { if (it.id == id) next else it })
        next
    }

    fun drafts(): List<SongDraftDto> = synchronized(lock) { read(draftsFile, draftSer) }
    fun putDraft(d: SongDraftDto) = synchronized(lock) {
        write(draftsFile, draftSer, (listOf(d) + read(draftsFile, draftSer)).take(300))
    }

    fun jobsInLastDay(): Int {
        val since = Instant.now().minusSeconds(86_400)
        return jobs().count { runCatching { Instant.parse(it.createdAt).isAfter(since) }.getOrDefault(false) }
    }

    fun wipe() = synchronized(lock) { jobsCache = null; root.deleteRecursively(); root.mkdirs(); audioDir.mkdirs(); coverDir.mkdirs() }
}
