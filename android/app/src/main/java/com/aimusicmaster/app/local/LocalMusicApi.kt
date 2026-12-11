package com.aimusicmaster.app.local

import android.content.Context
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.CatalogDto
import com.aimusicmaster.app.data.CrashIn
import com.aimusicmaster.app.data.ExtendIn
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.HealthDto
import com.aimusicmaster.app.data.JobDto
import com.aimusicmaster.app.data.LoginIn
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicApi
import com.aimusicmaster.app.data.RegisterIn
import com.aimusicmaster.app.data.RhythmIn
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.data.SongPatch
import com.aimusicmaster.app.data.TokenOut
import com.aimusicmaster.app.data.UserDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import retrofit2.Response
import java.util.UUID

/**
 * Standalone mode: the same MusicApi the screens already use, answered on the phone instead of by the backend.
 * Validation limits mirror backend/app/schemas.py so both modes behave alike.
 */
class LocalMusicApi(private val context: Context, private val engine: LocalEngine) : MusicApi {
    private val store get() = engine.store

    private fun bad(code: String = "validation_error"): Nothing = throw ApiException(code, 422)

    override suspend fun health() = HealthDto(
        status = "ok", musicProvider = if (engine.offline) "on-device" else "elevenlabs",
        lyricsEngineConfigured = engine.offline || engine.keys.has(SecureKeys.ANTHROPIC),
        musicEngineConfigured = engine.offline || engine.keys.has(SecureKeys.ELEVENLABS),
    )

    override suspend fun catalog(): CatalogDto = withContext(Dispatchers.IO) { engine.catalog.dto }

    override suspend fun register(body: RegisterIn): TokenOut = throw ApiException("not_available_offline_mode", 400)
    override suspend fun login(body: LoginIn): TokenOut = throw ApiException("not_available_offline_mode", 400)
    override suspend fun me() = UserDto(id = 0, email = "local", displayName = "")
    override suspend fun patchMe(body: Map<String, String>) = me()
    override suspend fun deleteMe(): Response<Unit> = withContext(Dispatchers.IO) {
        store.wipe()
        if (!engine.offline) {
            engine.keys.put(SecureKeys.ANTHROPIC, "")
            engine.keys.put(SecureKeys.ELEVENLABS, "")
        }
        Response.success(Unit)
    }

    private fun validate(req: LyricsIn) {
        if (req.idea.trim().length < 2 || req.idea.length > 4000) bad()
        if (req.existingLyrics.length > 8000 || req.names.size > 12) bad()
        if (req.action !in setOf("write", "rewrite", "alternative", "assistant")) bad()
    }

    private suspend fun draft(req: LyricsIn): SongDraftDto = withContext(Dispatchers.IO) {
        validate(req)
        engine.requireLyricsKey()
        // Leaving the screen cancels the coroutine; the on-device model is told to stop too.
        val stop = coroutineContext[Job]?.invokeOnCompletion { if (it != null && engine.offline) engine.writer.cancel() }
        val d = try {
            engine.writeDraft(req).copy(id = UUID.randomUUID().toString())
        } finally {
            stop?.dispose()
        }
        store.putDraft(d)
        d
    }

    override suspend fun lyrics(body: LyricsIn) = draft(body)
    override suspend fun assistant(body: LyricsIn) = draft(body.copy(action = "assistant"))
    override suspend fun drafts() = withContext(Dispatchers.IO) { store.drafts() }

    private fun LocalJob.dto() = JobDto(id, kind, status, stage, progress, error, songId, createdAt, updatedAt, startedAt, etaSeconds)

    private fun checkSettings(g: GenerateIn) {
        val s = g.settings
        if (s.bpm != null && s.bpm !in 60..200) bad()
        if (s.durationSeconds !in 30..480 || s.introSeconds !in 0..30 || s.outroSeconds !in 0..30) bad()
        if (s.chorusRepeats !in 1..4 || s.instrumentalBreaks !in 0..3 || s.styles.size > 6 || s.instruments.size > 12) bad()
        if (g.lyrics.length > 8000 || g.description.length > 3000 || g.title.length > 200) bad()
    }

    override suspend fun generate(body: GenerateIn): JobDto = withContext(Dispatchers.IO) {
        val g = body.copy(lyrics = body.lyrics.trim())
        checkSettings(g)
        val instrumental = g.instrumental || g.mode == "instrumental" || g.settings.vocals == "none"
        if (!instrumental && g.lyrics.isBlank() && g.description.isBlank()) bad("lyrics_or_description_required")
        engine.requireMusicKey()
        if (!instrumental && g.lyrics.isBlank()) engine.requireLyricsKey()
        val kind = if (instrumental) "instrumental" else "song"
        engine.createJob(kind, buildJsonObject { put("generate", AppJson.encodeToJsonElement(GenerateIn.serializer(), g)) }).dto()
    }

    override suspend fun rhythm(body: RhythmIn): JobDto = withContext(Dispatchers.IO) {
        if (body.styles.isEmpty() || body.styles.size > 4 || body.bpm !in 60..200 || body.durationSeconds !in 15..240) bad()
        engine.requireMusicKey()
        engine.createJob("rhythm", buildJsonObject { put("rhythm", AppJson.encodeToJsonElement(RhythmIn.serializer(), body)) }).dto()
    }

    override suspend fun jobs(active: Boolean) = withContext(Dispatchers.IO) {
        store.jobs().filter { !active || it.status == "queued" || it.status == "running" }.map { it.dto() }
    }

    override suspend fun job(id: String) = withContext(Dispatchers.IO) {
        (store.job(id) ?: throw ApiException("job_not_found", 404)).dto()
    }

    override suspend fun cancelJob(id: String): JobDto = withContext(Dispatchers.IO) {
        val j = store.job(id) ?: throw ApiException("job_not_found", 404)
        if (j.status == "queued" || j.status == "running") {
            store.updateJob(id, force = true) { it.copy(status = "cancelled", stage = "cancelled") }
            LocalGenerationWorker.cancel(context, id)
        }
        store.job(id)!!.dto()
    }

    override suspend fun songs(favorites: Boolean): List<SongDto> = withContext(Dispatchers.IO) {
        store.songs().filter { !favorites || it.favorite }.sortedByDescending { it.createdAt }.map(engine::toDto)
    }

    private fun localSong(id: String) = store.song(id) ?: throw ApiException("song_not_found", 404)

    override suspend fun song(id: String) = withContext(Dispatchers.IO) { engine.toDto(localSong(id)) }

    override suspend fun patchSong(id: String, body: SongPatch): SongDto = withContext(Dispatchers.IO) {
        if ((body.title?.length ?: 0) > 200) bad()
        val s = store.updateSong(id) { cur ->
            cur.copy(title = body.title?.trim()?.ifEmpty { null } ?: cur.title, favorite = body.favorite ?: cur.favorite)
        } ?: throw ApiException("song_not_found", 404)
        // the safety copy carries the name: rewrite it after a rename
        if (body.title != null) com.aimusicmaster.app.library.SongLibrary.backupQuietly(context, s)
        engine.toDto(store.song(id) ?: s)
    }

    override suspend fun deleteSong(id: String): Response<Unit> = withContext(Dispatchers.IO) {
        com.aimusicmaster.app.library.SongLibrary.removeBackup(context, localSong(id))
        store.deleteSong(id)
        Response.success(Unit)
    }

    override suspend fun regenerate(id: String): JobDto = withContext(Dispatchers.IO) {
        val s = localSong(id)
        engine.requireMusicKey()
        val req = s.settings
        when {
            req["generate"] != null -> {
                val g = AppJson.decodeFromJsonElement(GenerateIn.serializer(), req.getValue("generate")).copy(seed = null)
                engine.createJob("version", buildJsonObject {
                    put("generate", AppJson.encodeToJsonElement(GenerateIn.serializer(), g))
                    put("parent_id", s.id)
                }).dto()
            }
            req["rhythm"] != null -> engine.createJob("rhythm", buildJsonObject { put("rhythm", req.getValue("rhythm")) }).dto()
            else -> throw ApiException("song_not_regenerable", 409)
        }
    }

    override suspend fun extend(id: String, body: ExtendIn): JobDto = withContext(Dispatchers.IO) {
        if (body.extraSeconds !in 20..180 || body.extraLyrics.length > 4000) bad()
        val parent = localSong(id)
        if (parent.durationMs + body.extraSeconds * 1000L > 600_000) bad("max_length_reached")
        engine.requireMusicKey()
        engine.createJob("extend", buildJsonObject {
            put("extend", AppJson.encodeToJsonElement(ExtendIn.serializer(), body))
            put("parent_id", id)
        }).dto()
    }

    // Crash reports stay on the phone in standalone mode (CrashReporter keeps them until a server is configured).
    override suspend fun crash(body: CrashIn): Response<Unit> = throw ApiException("not_available_offline_mode", 400)
}
