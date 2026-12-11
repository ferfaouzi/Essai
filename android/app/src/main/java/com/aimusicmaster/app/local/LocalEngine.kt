package com.aimusicmaster.app.local

import android.content.Context
import com.aimusicmaster.app.BuildConfig
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.ExtendIn
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.RhythmIn
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.flavor.Flavor
import com.aimusicmaster.app.local.offline.OfflineSongWriter
import com.aimusicmaster.app.local.offline.PhraseLyricist
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.local.offline.LyricVoice
import com.aimusicmaster.app.local.offline.SongIdeas
import com.aimusicmaster.app.local.offline.SynthRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The "server inside the app": runs the same pipeline as backend/app/jobs.py on the phone.
 *  * online edition, standalone mode: lyrics by Claude, audio by ElevenLabs (the user's own keys)
 *  * offline edition: lyrics by the on-device AI model (or the phrase-bank lyricist), audio by the local synth engine,
 *    nothing leaves the phone
 * then probe, waveform, cover, library.
 */
class LocalEngine(private val context: Context, baseHttp: OkHttpClient) {
    val store = LocalStore(context)
    val keys = SecureKeys(context)
    val catalog: LocalCatalog by lazy { LocalCatalog.get(context) }
    val builder: PromptBuilder by lazy { PromptBuilder(catalog) }

    /** Long timeouts: Claude thinks before answering and ElevenLabs renders the whole song before replying. */
    val http: OkHttpClient = baseHttp.newBuilder()
        .readTimeout(600, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()
    val lyrics: LyricsEngine by lazy { LyricsEngine(http, catalog) { keys.get(SecureKeys.ANTHROPIC) } }
    val music = ElevenLabs(http) { keys.get(SecureKeys.ELEVENLABS) }

    /** true in the offline edition: no key, no account, no network. */
    val offline: Boolean = BuildConfig.OFFLINE
    val writer: OfflineSongWriter by lazy {
        val bank = PhraseLyricist.parse(context.assets.open("lyricbank.json").bufferedReader().use { it.readText() })
        OfflineSongWriter(catalog, bank) { Flavor.localLlm(context) }
    }

    /** Writes a song draft: on-device in the offline edition, with Claude otherwise. Blocking. */
    fun writeDraft(req: LyricsIn): SongDraftDto = if (offline) writer.write(req) else lyrics.writeSong(req)

    /** Voice used for each running job ("fr-FR"…), or "!reason" when the song had to be made without one. */
    private val jobVoices = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** ACE-Step 1.5 singing engine (offline edition), once its model files are on the phone. */
    val ace: AceStep by lazy { AceStep.get(context) }
    private fun aceReady() = offline && ace.ready()
    private val jobProviders = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val provider get() = if (offline) SynthRenderer.PROVIDER else "elevenlabs"
    private val audioExt get() = if (offline) SynthRenderer.EXT else "mp3"

    fun toDto(s: LocalSong) = SongDto(
        id = s.id, parentId = s.parentId, title = s.title, lyrics = s.lyrics, style = s.style,
        generationPrompt = s.generationPrompt, language = s.language, instrumental = s.instrumental,
        durationMs = s.durationMs, sampleRate = s.sampleRate, channels = s.channels, bitrate = s.bitrate,
        waveform = s.waveform, provider = s.provider, favorite = s.favorite, createdAt = s.createdAt,
        audioUrl = "file://" + s.audioFile, coverUrl = "file://" + s.coverFile, voice = s.voice,
        source = s.source.ifEmpty { if (s.settings["rhythm"] != null) "rhythm" else "studio" },
    )

    fun requireMusicKey() {
        if (offline) return
        if (!keys.has(SecureKeys.ELEVENLABS)) throw ApiException("local_elevenlabs_key_missing", 503)
    }

    fun requireLyricsKey() {
        if (offline) return
        if (!keys.has(SecureKeys.ANTHROPIC)) throw ApiException("local_anthropic_key_missing", 503)
    }

    fun createJob(kind: String, request: JsonObject): LocalJob {
        if (store.jobs().count { it.status == "queued" || it.status == "running" } >= MAX_ACTIVE) {
            throw ApiException("too_many_active_jobs", 429)
        }
        val job = LocalJob(id = UUID.randomUUID().toString(), kind = kind, request = request)
        store.putJob(job)
        LocalGenerationWorker.enqueue(context, job.id)
        return job
    }

    private fun update(id: String, f: (LocalJob) -> LocalJob) {
        val j = store.updateJob(id, f = f)
        if (j == null || j.status == "cancelled") throw CancellationException("cancelled")
    }

    /** Never moves the bar backwards: each stage only adds work done. */
    private fun progress(id: String, p: Double, stage: String? = null, eta: Int? = null) =
        update(id) { it.copy(progress = maxOf(it.progress, p), stage = stage ?: it.stage, etaSeconds = eta) }

    /** Jobs being executed in this process: a second start of the same job (Android restarting the work) waits. */
    private val running = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * One heavy render at a time: two songs sung together would each need ~3 GB and both would crawl
     * (or Android would close the app). The second song waits with the "waiting" stage and starts right after.
     */
    private val heavy = HeavyWork.lock

    /** Runs one job to the end. Never throws except for cancellation; failures are written to the job. */
    suspend fun run(jobId: String) {
        val job = store.job(jobId) ?: return
        if (job.status != "queued" && job.status != "running") return
        if (!running.add(jobId)) return
        try {
            val resumed = job.status == "running"
            update(jobId) {
                it.copy(status = "running", stage = if (resumed) it.stage else "starting", progress = maxOf(it.progress, 0.01),
                    startedAt = it.startedAt ?: System.currentTimeMillis())
            }
            val songId = withContext(Dispatchers.IO) { execute(jobId, job.kind, job.request) }
            update(jobId) { it.copy(status = "succeeded", stage = "done", progress = 1.0, songId = songId, etaSeconds = 0) }
            aceWork(jobId).deleteRecursively()
        } catch (e: CancellationException) {
            if (store.job(jobId)?.status == "cancelled") { aceWork(jobId).deleteRecursively(); return }
            // Android stopped the work: the job stays "running" and its saved steps are reused when it restarts
            throw e
        } catch (e: ApiException) {
            fail(jobId, e.code)
        } catch (e: Exception) {
            fail(jobId, "internal_error")
        } finally {
            running.remove(jobId)
        }
    }

    /** Saved steps of an ACE-Step song (its plan), kept until the song is stored so an interrupted song resumes. */
    private fun aceWork(jobId: String) = File(context.filesDir, "ace-work/$jobId")

    /** Jobs left running when the app was closed: queue them again (WorkManager keeps an already queued one). */
    fun resumeInterrupted() {
        val active = store.jobs().filter { it.status == "queued" || it.status == "running" }
        active.forEach { LocalGenerationWorker.enqueue(context, it.id) }
        // saved steps of songs that no longer exist
        val ids = active.map { it.id }.toSet()
        File(context.filesDir, "ace-work").listFiles()?.filter { it.name !in ids }?.forEach { it.deleteRecursively() }
    }

    fun fail(jobId: String, code: String) {
        store.updateJob(jobId) { it.copy(status = "failed", stage = "failed", error = code, etaSeconds = null) }
        aceWork(jobId).deleteRecursively()
    }

    private suspend fun execute(jobId: String, kind: String, req: JsonObject): String {
        val parentId = req["parent_id"]?.jsonPrimitive?.content
        return when (kind) {
            "song", "instrumental", "version" ->
                generateSong(jobId, AppJson.decodeFromJsonElement(GenerateIn.serializer(), req.getValue("generate")), parentId)
            "rhythm" -> generateRhythm(jobId, AppJson.decodeFromJsonElement(RhythmIn.serializer(), req.getValue("rhythm")))
            "extend" -> extend(jobId, parentId!!, AppJson.decodeFromJsonElement(ExtendIn.serializer(), req.getValue("extend")))
            else -> throw ApiException("unknown_job_kind")
        }
    }

    /** Renders audio while moving the progress bar through the "composing" stage (time estimate, like the server). */
    private suspend fun render(
        jobId: String, mj: MusicJob, dest: File, settings: MusicSettingsDto, melody: Boolean = true, language: String = "",
        useAce: Boolean = false,
    ) {
        if (useAce) return renderAce(jobId, mj, dest, settings, language)
        if (offline) return renderLocal(jobId, mj, dest, settings, melody, language)
        renderRemote(jobId, mj, dest)
    }

    /** ACE-Step on the phone: the model sings the lyrics over its own arrangement (real progress, cancellable). */
    private suspend fun renderAce(jobId: String, mj: MusicJob, dest: File, s: MusicSettingsDto, language: String) {
        val alive = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        if (heavy.isLocked) progress(jobId, 0.0, "waiting")
        heavy.lock()
        try {
            renderAceLocked(jobId, mj, dest, s, language) { alive?.isActive == false }
        } finally {
            heavy.unlock()
        }
    }

    private fun renderAceLocked(jobId: String, mj: MusicJob, dest: File, s: MusicSettingsDto, language: String, stopped: () -> Boolean) {
        progress(jobId, 0.05, "ace_prep")
        // the lyrics AI and the singing engine do not fit in memory together on an 8 GB phone
        try { Flavor.localLlm(context)?.release() } catch (_: Exception) {}
        val lyrics = mj.plan.filter { it.lines.isNotEmpty() }.joinToString("\n\n") { "[${it.name}]\n" + it.lines.joinToString("\n") }
        val style = s.styles.firstNotNullOfOrNull { catalog.styleById[it] }
        val bpm = s.bpm ?: style?.bpm?.let { (it.getOrElse(0) { 90 } + it.getOrElse(1) { 120 }) / 2 }
        val words = mj.plan.flatMap { it.lines }.joinToString("\n")
        val lang = if (words.isBlank()) language else SongIdeas(catalog).detectLanguage(words).let { d ->
            if (AceStep.vocalLanguage(d) == AceStep.vocalLanguage(language)) language else d
        }
        val caption = listOf(mj.styleLine, style?.descriptor ?: "").filter { it.isNotBlank() }.joinToString(". ")
        val instrumental = mj.instrumental || lyrics.isBlank()
        var lastP = 0.0
        var lastStage = ""
        try {
            ace.generate(
                AceStep.Request(caption, lyrics, instrumental, lang, (mj.durationMs / 1000).coerceIn(10, 600), bpm,
                    (mj.seed ?: 1).coerceAtLeast(0)), aceWork(jobId), dest,
                { pr ->
                    // instrumental songs have no voice: the voice stage only makes the instruments
                    val stage = if (instrumental && pr.stage == "ace_voice") "ace_instruments" else pr.stage
                    progress(jobId, pr.fraction, stage, pr.etaSeconds)
                    lastP = pr.fraction; lastStage = stage
                },
                { stopped() || store.job(jobId)?.status == "cancelled" })
            jobProviders[jobId] = AceStep.PROVIDER
        } catch (e: com.aimusicmaster.app.synth.RenderCancelled) {
            dest.delete()
            throw CancellationException("cancelled")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("LocalEngine", "ACE-Step failed at $lastStage ${(lastP * 100).toInt()}%", e)
            dest.delete()
            throw ApiException("ace_failed")
        }
    }

    /** Local synth: real progress from the renderer, cancellable between audio blocks. */
    private fun renderLocal(jobId: String, mj: MusicJob, dest: File, s: MusicSettingsDto, melody: Boolean, language: String) {
        progress(jobId, 0.15, "composing")
        val style = s.styles.firstNotNullOfOrNull { catalog.styleById[it] }
        val defaultBpm = style?.bpm?.let { (it.getOrElse(0) { 90 } + it.getOrElse(1) { 120 }) / 2 } ?: 100
        val spec = SynthRenderer.spec(mj.plan, s, mj.seed ?: 1, melody, defaultBpm)
        val cancelled = { store.job(jobId)?.status == "cancelled" }
        val withVoice = melody && !mj.instrumental && mj.hasLyrics && s.vocals != "none" && mj.plan.any { it.lines.isNotEmpty() }
        val musicFrom = if (withVoice) 0.3 else 0.15
        val voice: ((com.aimusicmaster.app.synth.Composition) -> FloatArray?)? = if (!withVoice) null else fun(comp: com.aimusicmaster.app.synth.Composition): FloatArray? {
            progress(jobId, 0.15, "voice")
            val bounds = comp.sectionBounds
            val blocks = mj.plan.indices.filter { it + 1 < bounds.size }
                .map { LyricVoice.Block(mj.plan[it].lines.toList(), bounds[it], bounds[it + 1]) }
            // the words decide the voice: Arabic script gets an Arabic voice, Latin text French or English
            val words = mj.plan.flatMap { it.lines }.joinToString("\n")
            val detected = SongIdeas(catalog).detectLanguage(words)
            val lang = if (LyricVoice.localeFor(detected).language == LyricVoice.localeFor(language).language) language else detected
            val r = try {
                LyricVoice(context).render(blocks, lang, s.vocals, comp.totalSamples, comp.barSamples,
                    { f -> progress(jobId, 0.15 + 0.15 * f) }, cancelled)
            } catch (e: com.aimusicmaster.app.synth.RenderCancelled) {
                throw e
            } catch (e: Exception) {
                LyricVoice.Result(null, "", "tts_error")
            }
            jobVoices[jobId] = if (r.track != null) r.voice else "!" + r.reason
            progress(jobId, musicFrom, "composing")
            return r.track
        }
        var last = 0.0
        try {
            SynthRenderer.render(spec, dest, { f ->
                val p = musicFrom + (0.9 - musicFrom) * f
                if (p - last >= 0.02) { last = p; progress(jobId, p) }
            }, cancelled, voice)
        } catch (e: com.aimusicmaster.app.synth.RenderCancelled) {
            throw CancellationException("cancelled")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ApiException("audio_processing_failed")
        }
    }

    private suspend fun renderRemote(jobId: String, mj: MusicJob, dest: File) = coroutineScope {
        progress(jobId, 0.15, "composing")
        val expectedMs = maxOf(30_000.0, mj.durationMs * 0.6)
        val ticker = launch {
            val start = System.currentTimeMillis()
            while (isActive) {
                delay(2000)
                val frac = minOf(0.95, (System.currentTimeMillis() - start) / expectedMs)
                progress(jobId, 0.15 + 0.7 * frac)
            }
        }
        try {
            music.generate(mj, dest)
        } finally {
            ticker.cancel()
        }
    }

    private suspend fun generateSong(jobId: String, g0: GenerateIn, parentId: String?): String {
        var g = g0
        val instrumental = g.instrumental || g.mode == "instrumental" || g.settings.vocals == "none"
        requireMusicKey()
        var lyricsText = g.lyrics
        var title = g.title
        var styleExtra = ""
        var promptExtra = ""
        if (!instrumental && lyricsText.isBlank()) {
            progress(jobId, 0.05, "writing_lyrics")
            val draft = writeDraft(
                LyricsIn(action = if (g.mode == "simple") "assistant" else "write",
                    idea = g.description.ifBlank { g.title.ifBlank { "a song" } }, language = g.language, settings = g.settings)
            )
            lyricsText = draft.lyrics
            if (title.isBlank()) title = draft.title
            if (g.mode == "simple") {
                val ss = draft.suggestedSettings
                val s = g.settings
                g = g.copy(settings = s.copy(
                    styles = s.styles.ifEmpty { ss.styles.filter { it in catalog.styleById }.take(3) },
                    bpm = s.bpm ?: ss.bpm.coerceIn(60, 200),
                    mood = s.mood.ifBlank { ss.mood },
                    vocalEmotion = s.vocalEmotion.ifBlank { ss.vocalEmotion },
                    key = if (s.key.isBlank() || s.key == "auto") ss.key else s.key,
                ))
            }
            // The offline writer builds these from the same settings: adding them again would only repeat them.
            if (!offline) {
                styleExtra = draft.musicStyle
                promptExtra = draft.generationPrompt
            }
            progress(jobId, 0.12)
        }
        if (title.isBlank()) title = g.description.take(60).ifBlank { "Untitled" }
        var styleLine = builder.buildStyleLine(g.settings, instrumental)
        if (styleExtra.isNotBlank()) styleLine = if (styleLine.isNotBlank()) "$styleLine, $styleExtra" else styleExtra
        var prompt = builder.buildGenerationPrompt(g.settings, g.language, instrumental, title, g.description)
        if (promptExtra.isNotBlank()) prompt = promptExtra + "\n" + prompt
        val plan = builder.sectionPlan(lyricsText, g.settings, instrumental)
        val seed = g.seed ?: kotlin.random.Random.nextInt(0, Int.MAX_VALUE)
        val id = UUID.randomUUID().toString()
        val useAce = aceReady()
        val audio = File(store.audioDir, "$id.${if (useAce) "mp3" else audioExt}")
        render(jobId, MusicJob(styleLine, prompt, plan, lyricsText.isNotBlank(), instrumental,
            g.settings.durationSeconds * 1000, seed, g.settings.quality), audio, g.settings, language = g.language, useAce = useAce)
        val stored = g.copy(lyrics = lyricsText, title = title, seed = seed)
        return storeSong(jobId, id, audio, title, lyricsText, styleLine, prompt, g.language, instrumental,
            buildJsonObject { put("generate", AppJson.encodeToJsonElement(GenerateIn.serializer(), stored)) }, parentId)
    }

    private suspend fun generateRhythm(jobId: String, r: RhythmIn): String {
        requireMusicKey()
        val s = MusicSettingsDto(styles = r.styles, instruments = r.instruments, bpm = r.bpm, groove = r.groove, vocals = "none",
            musicIntensity = r.intensity, durationSeconds = maxOf(30, r.durationSeconds), key = r.key, introSeconds = 0,
            outroSeconds = 0, customStyle = "rhythm track, percussion-forward groove loop")
        val styleLine = builder.buildStyleLine(s, true)
        val prompt = "Rhythm / beat track. Percussion and groove are the focus, with bass and light harmonic support. " +
            "Keep the tempo steady and loop-friendly.\n" + builder.buildGenerationPrompt(s, "", true) +
            (if (r.notes.isNotBlank()) "\nNotes: ${r.notes}" else "")
        val id = UUID.randomUUID().toString()
        val audio = File(store.audioDir, "$id.$audioExt")
        val seed = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
        // The synth needs sections: a rhythm track is an intro, a long groove with a variation, and an ending.
        val plan = if (offline) rhythmPlan(r.durationSeconds * 1000) else emptyList()
        render(jobId, MusicJob(styleLine, prompt, plan, false, true, r.durationSeconds * 1000, seed), audio, s, melody = false)
        val names = r.styles.mapNotNull { catalog.styleById[it]?.names?.get("en") }.joinToString(" + ")
        return storeSong(jobId, id, audio, "$names ${r.bpm} BPM", "", styleLine, prompt, "", true,
            buildJsonObject { put("rhythm", AppJson.encodeToJsonElement(RhythmIn.serializer(), r)) }, null)
    }

    private suspend fun extend(jobId: String, parentId: String, e: ExtendIn): String {
        requireMusicKey()
        val parent = store.song(parentId) ?: throw ApiException("song_not_found", 404)
        var extra = e.extraLyrics.trim()
        if (extra.isEmpty() && !parent.instrumental) {
            builder.parseSections(parent.lyrics).firstOrNull { it.kind == "chorus" }?.let {
                extra = "[Chorus]\n" + it.lines.joinToString("\n") + "\n\n[Outro]"
            }
        }
        val baseSettings = parent.settings["generate"]?.jsonObject?.get("settings")
            ?.let { AppJson.decodeFromJsonElement(MusicSettingsDto.serializer(), it) } ?: MusicSettingsDto()
        val settings = baseSettings.copy(durationSeconds = maxOf(30, e.extraSeconds), introSeconds = 0, chorusRepeats = 1,
            instrumentalBreaks = 0)
        val instrumental = parent.instrumental || extra.isEmpty()
        val plan = builder.sectionPlan(extra, settings, instrumental)
        val work = File(context.cacheDir, "extend-$jobId").apply { mkdirs() }
        try {
            val useAce = aceReady()
            val part = File(work, "part.${if (useAce) "mp3" else audioExt}")
            val parentSeed = parent.settings["generate"]?.jsonObject?.get("seed")?.jsonPrimitive?.content?.toIntOrNull()
            render(jobId, MusicJob(parent.style,
                "Seamless continuation of an existing song: same key, tempo, instrumentation, mix and singer. " +
                    "Starts mid-song, no intro.\n" + parent.generationPrompt,
                plan.filter { it.kind != "intro" }.ifEmpty { plan }, extra.isNotEmpty(), instrumental, e.extraSeconds * 1000, parentSeed),
                part, settings, language = parent.language, useAce = useAce)
            progress(jobId, 0.9, "merging")
            val id = UUID.randomUUID().toString()
            val out = File(store.audioDir, "$id.m4a")
            try {
                AudioTools.crossfadeConcat(File(parent.audioFile), part, out, work)
            } catch (ex: Exception) {
                out.delete()
                throw ApiException("audio_processing_failed")
            }
            val fullLyrics = parent.lyrics + if (extra.isNotEmpty()) "\n\n$extra" else ""
            return storeSong(jobId, id, out, parent.title + " (Extended)", fullLyrics, parent.style, parent.generationPrompt,
                parent.language, parent.instrumental, parent.settings, parent.id)
        } finally {
            work.deleteRecursively()
        }
    }

    private fun storeSong(
        jobId: String, id: String, audio: File, title: String, lyrics: String, style: String, prompt: String,
        language: String, instrumental: Boolean, settings: JsonObject, parentId: String?,
    ): String {
        if (jobProviders[jobId] == AceStep.PROVIDER) progress(jobId, 0.99, "ace_export") else progress(jobId, 0.92, "processing")
        val (info, wf) = try {
            AudioTools.info(audio) to AudioTools.waveform(audio)
        } catch (e: Exception) {
            audio.delete()
            throw ApiException("audio_processing_failed")
        }
        val cover = File(store.coverDir, "$id.jpg")
        CoverArt.make(id, wf, cover)
        store.putSong(LocalSong(id = id, parentId = parentId, title = title.take(200), lyrics = lyrics, style = style,
            generationPrompt = prompt, language = language, instrumental = instrumental, settings = settings,
            audioFile = audio.absolutePath, coverFile = cover.absolutePath, durationMs = info.durationMs,
            sampleRate = info.sampleRate, channels = info.channels, bitrate = info.bitrate, waveform = wf, provider = jobProviders.remove(jobId) ?: provider,
            voice = jobVoices.remove(jobId) ?: "", source = if (settings["rhythm"] != null) "rhythm" else "studio"))
        store.song(id)?.let { com.aimusicmaster.app.library.SongLibrary.backupQuietly(context, it) }
        return id
    }

    private fun rhythmPlan(totalMs: Int): List<Section> {
        val intro = minOf(4000, totalMs / 8)
        val outro = minOf(4000, totalMs / 8)
        val body = totalMs - intro - outro
        return listOf(Section("Intro", durationMs = intro), Section("Groove", durationMs = body / 2),
            Section("Chorus Groove", durationMs = body - body / 2), Section("Outro", durationMs = outro))
    }

    companion object {
        const val MAX_ACTIVE = 3
    }
}

/** One heavy AI job at a time across the app (studio songs and the singer studio share the phone's memory). */
object HeavyWork {
    val lock = kotlinx.coroutines.sync.Mutex()
}
