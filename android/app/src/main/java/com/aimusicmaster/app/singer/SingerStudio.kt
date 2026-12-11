package com.aimusicmaster.app.singer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aimusicmaster.app.flavor.Flavor
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.HeavyWork
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.remix.core.DemucsSeparator
import com.aimusicmaster.app.remix.core.OrtDemucs
import com.aimusicmaster.app.remix.core.RemixEngine
import com.aimusicmaster.app.remix.core.Resampler
import com.aimusicmaster.app.remix.core.Tempo
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import com.aimusicmaster.app.singer.core.KeyDetect
import com.aimusicmaster.app.singer.core.LyricTiming
import com.aimusicmaster.app.singer.core.Mastering
import com.aimusicmaster.app.singer.core.PitchShift
import com.aimusicmaster.app.singer.core.SingerDoc
import com.aimusicmaster.app.singer.core.SingerMix
import com.aimusicmaster.app.singer.core.SingerProject
import com.aimusicmaster.app.singer.core.SingerStyles
import com.aimusicmaster.app.singer.core.Splice
import com.aimusicmaster.app.singer.core.TimedLine
import com.aimusicmaster.app.singer.core.Version
import com.aimusicmaster.app.singer.core.VoiceFx
import com.aimusicmaster.app.singer.core.readPlanar
import com.aimusicmaster.app.singer.core.writePlanar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException

/**
 * The AI Singer on the phone. One current project in filesDir/singer/current. Every change makes a new version
 * (undo / redo), so nothing is ever lost. The singing itself is ACE-Step 1.5 (the app's singing engine); the voice /
 * music split is the remix studio's Demucs network; effects, mastering, key, karaoke timing are app code.
 *
 * Long operations run in [SingerWorker] (foreground); this object holds the project and their progress.
 */
object SingerStudio {
    const val MAX_SECONDS = 6 * 60

    enum class Op { CREATE, IMPORT_SONG, IMPORT_INSTRUMENTAL, SING_OVER, REPLACE, SINGER, STYLE, MAGIC, TEMPO, EXPORT, VIDEO, ADD_VOICE }

    /**
     * How closely a cover follows its source (share of the diffusion steps that see it). Measured on the ARM lab
     * (tools/ci/singer, Whisper + Demucs): at 1.0 the old words come back, at 0.2-0.3 the voice drifts off the music;
     * 0.45 gave the most new words heard (63 %) with the voice in the music's key (fit 0.74 vs 0.69 for the original).
     */
    const val COVER_STRENGTH = 0.45
    /** Singing over an instrumental: best at 0.45 too, but fewer words come out clearly (34 %): shown as experimental. */
    const val OVER_STRENGTH = 0.45
    /** Other style, same words: stays close enough for the words, free enough for the new arrangement. */
    const val STYLE_STRENGTH = 0.35

    data class Job(val op: Op, val stage: String = "", val progress: Float = 0f, val etaSec: Int? = null,
                   val startedAt: Long = System.currentTimeMillis())

    data class Export(val name: String, val uri: Uri?, val file: File, val mime: String)

    data class State(
        val project: SingerProject? = null,
        val version: Int = 0,
        val job: Job? = null,
        val error: String? = null,
        val lastExport: Export? = null,
        val voices: List<VoiceLibrary.Voice> = emptyList(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (::appCtx.isInitialized) return
        appCtx = ctx.applicationContext
        val p = SingerProject(projectDir(appCtx)).load()
        _state.update { it.copy(project = p, voices = VoiceLibrary.list(appCtx)) }
    }

    fun projectDir(ctx: Context) = File(ctx.filesDir, "singer/current")

    /** Why singing cannot run now (engine_missing / models_missing / not_enough_ram / separation_missing), or null. */
    fun unavailableReason(ctx: Context): String? {
        AceStep.get(ctx).unavailableReason()?.let { return it }
        if (!RemixStudio.demucsModel(ctx).exists()) return "separation_missing"
        return null
    }

    fun changed() = _state.update { it.copy(version = it.version + 1) }
    fun setError(e: String?) = _state.update { it.copy(error = e) }
    internal fun setJob(j: Job?) = _state.update { it.copy(job = j) }
    private fun progress(p: Float, stage: String = _state.value.job?.stage ?: "", eta: Int? = null) =
        _state.update { s -> s.copy(job = s.job?.copy(progress = p.coerceIn(0f, 1f), stage = stage, etaSec = eta)) }
    fun refreshVoices() = _state.update { it.copy(voices = VoiceLibrary.list(appCtx)) }

    private fun project(): SingerProject = _state.value.project ?: SingerProject(projectDir(appCtx)).load().also { p -> _state.update { it.copy(project = p) } }

    /** Settings edits from the screen (saved at once: the app reopens exactly here). */
    fun edit(block: (SingerDoc) -> SingerDoc) {
        project().update(block)
        changed()
    }

    fun undo() { project().undo(); changed() }
    fun redo() { project().redo(); changed() }

    /** Starts an empty project (the previous one is deleted). */
    fun newProject(keepSettings: Boolean = true) {
        val old = project().doc
        val dir = projectDir(appCtx)
        dir.deleteRecursively()
        val p = SingerProject(dir)
        if (keepSettings) p.update { SingerDoc(lyrics = old.lyrics, voice = old.voice, styles = old.styles, durationSec = old.durationSec, language = old.language, fx = old.fx, master = old.master) }
        else p.save()
        _state.update { it.copy(project = p, version = it.version + 1, lastExport = null) }
    }

    /**
     * Saves the current version (mastered mix) in the Library: the first time a new song, afterwards the same song is
     * updated, so "Nouveau projet" never loses it. A failure here never fails the singing itself.
     */
    fun saveToLibrary(ctx: Context) {
        try {
            val p = project()
            val v = p.version ?: return
            progress(0.99f, "library")
            val mix = preview(ctx, mastered = true) ?: return
            val doc = p.doc
            val title = doc.title.ifBlank { com.aimusicmaster.app.library.core.LibraryQuery.titleFromLyrics(v.lyrics.ifBlank { doc.lyrics }, "Chanson IA") }
            val style = doc.styles.mapNotNull { SingerStyles.byId[it]?.id?.replaceFirstChar { c -> c.uppercase() } }.joinToString(" + ")
                .ifEmpty { doc.source ?: "" }
            val id = com.aimusicmaster.app.library.SongLibrary.saveAudio(ctx, mix, doc.libraryId, title, v.lyrics.ifBlank { doc.lyrics },
                style, doc.language, instrumental = v.vocals == null, provider = AceStep.PROVIDER, source = "singer")
            if (doc.libraryId != id) p.update { it.copy(libraryId = id) }
        } catch (e: Exception) {
            android.util.Log.w("SingerStudio", "library save failed", e)
        }
    }

    // ---------------- helpers ----------------

    /** Any audio (MP3, WAV, M4A...) or a 48 kHz engine WAV -> 44.1 kHz stereo WAV. */
    private fun to44(src: File, dst: File, work: File) {
        val wav = if (src.extension.equals("wav", true) && runCatching { WavReader(src).use { true } }.getOrDefault(false)) src
        else File(work, "decoded.wav").also { AudioTools.toWav(src, it) }
        WavReader(wav).use { r -> WavWriter(dst, 44_100, 2).use { w -> Resampler(r.sampleRate, 44_100).process(r, w, stereo = true) } }
    }

    /** Voice / music split (Demucs 6 sources: voice = "vocals", music = the five others summed). */
    private fun split(mix: File, vocalsOut: File, musicOut: File, work: File, from: Float, to: Float, cancelled: () -> Boolean) {
        val stems = File(work, "stems").apply { deleteRecursively(); mkdirs() }
        progress(from, "separate")
        val files = OrtDemucs(RemixStudio.demucsModel(appCtx), RemixStudio.threads()).use { net ->
            WavReader(mix).use { DemucsSeparator(net).separate(it, stems, { f -> progress(from + (to - from) * f * 0.95f, "separate") }, cancelled) }
        }
        files.getValue("vocals").copyTo(vocalsOut, overwrite = true)
        SingerMix.sum(files.filterKeys { it != "vocals" }.values.toList(), musicOut)
        stems.deleteRecursively()
        progress(to, "separate")
    }

    private fun timing(vocals: File?, lyrics: String, duration: Double): List<TimedLine> {
        if (vocals == null || !vocals.exists()) return emptyList()
        val lines = LyricTiming.lines(lyrics)
        if (lines.isEmpty()) return emptyList()
        val (mono, sr) = SingerMix.mono(vocals)
        return LyricTiming.align(lines, LyricTiming.phrases(LyricTiming.envelope(mono, sr)), duration)
    }

    private fun duration(f: File) = WavReader(f).use { it.durationSec }

    /** Tempo and key of the accompaniment, stored in the project. */
    private fun analyze(p: SingerProject, music: File) {
        val mono22 = RemixEngine.mono22k(music)
        val bpm = Tempo.bpm(Tempo.envelope(mono22))
        val key = KeyDetect.detect(mono22, 22_050)
        p.update { it.copy(detectedBpm = bpm, detectedKey = key?.label) }
    }

    private fun ace() = AceStep.get(appCtx)

    /** keyscale and bpm of the engine's own plan (song0.json), when present. */
    private fun plannedMeta(plan: File): Pair<String?, Int?>? = try {
        if (!plan.exists()) null else {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(plan.readText()) as kotlinx.serialization.json.JsonObject
            val key = (o["keyscale"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
            val bpm = (o["bpm"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()?.takeIf { it in 40..220 }
            if (key == null && bpm == null) null else key to bpm
        }
    } catch (e: Exception) { null }

    /** Runs the singing engine alone in memory (the lyrics AI is released, other heavy jobs wait). */
    private fun <T> heavy(block: () -> T): T = runBlocking {
        HeavyWork.lock.lock()
        try {
            try { Flavor.localLlm(appCtx)?.release() } catch (_: Exception) {}
            block()
        } finally {
            HeavyWork.lock.unlock()
        }
    }

    private fun aceProgress(from: Float, to: Float): (AceStep.Progress) -> Unit = { pr ->
        progress(from + (to - from) * pr.fraction.toFloat(), pr.stage, pr.etaSeconds)
    }

    private fun voiceRef(p: SingerProject): File? {
        val v = p.doc.voice
        v.voiceId?.let { id -> VoiceLibrary.file(appCtx, id).takeIf { it.exists() }?.let { return it } }
        if (v.keepCurrent) p.version?.vocals?.let { p.file(it) }?.takeIf { it.exists() }?.let { return it }
        return null
    }

    private fun currentMix(p: SingerProject, work: File): File {
        val v = p.version ?: throw IOException("no_song")
        val out = File(work, "current-mix.wav")
        SingerMix.mix(p.file(v.music), v.vocals?.let { p.file(it) }, out, 1f, 1f)
        return out
    }

    private fun work(name: String) = File(appCtx.cacheDir, "singer-$name").apply { deleteRecursively(); mkdirs() }

    private fun caption(p: SingerProject, choir: Boolean = false) = SingerStyles.caption(p.doc.styles, p.doc.voice, choir)

    private fun requireLyrics(p: SingerProject): String {
        val l = p.doc.lyrics.trim()
        if (LyricTiming.lines(l).isEmpty()) throw IOException("no_lyrics")
        return l
    }

    private fun language(p: SingerProject): String {
        val text = p.doc.lyrics
        val arabic = text.count { it in '؀'..'ۿ' }
        val latin = text.count { it.isLetter() && it < 'ɐ' }
        return when {
            arabic > latin -> if (p.doc.language in listOf("tn", "dz", "ma", "msa", "eg", "lb", "ar")) p.doc.language else "tn"
            p.doc.language == "en" -> "en"
            else -> "fr"
        }
    }

    // ---------------- operations (SingerWorker, background thread) ----------------

    /** Lyrics -> a sung song with its own accompaniment. */
    fun create(choir: Boolean, cancelled: () -> Boolean) {
        val p = project()
        val lyrics = requireLyrics(p)
        val w = work("create")
        val raw = File(w, "song48.wav")
        val d = p.doc
        heavy {
            ace().generate(AceStep.Request(caption(p, choir), lyrics, false, language(p), d.durationSec.coerceIn(30, MAX_SECONDS),
                d.bpm ?: SingerStyles.defaultBpm(d.styles), d.seed, d.voice.voiceId?.let { VoiceLibrary.file(appCtx, it) }?.takeIf { it.exists() },
                d.key, wav = true), File(w, "ace"), raw, aceProgress(0f, 0.8f), cancelled)
        }
        val song = File(w, "song.wav"); to44(raw, song, w)
        val vocals = p.newFile("voice"); val music = p.newFile("music")
        split(song, vocals, music, w, 0.8f, 0.97f, cancelled)
        analyze(p, music)
        // the key and tempo the engine itself planned beat any detector: later edits (new lyrics, sing over) reuse
        // them, and a wrong key there costs a lot of intelligibility (lab: 0.31 -> 0.60 words with the planned key)
        plannedMeta(File(w, "ace/song0.json"))?.let { (key, bpm) ->
            p.update { it.copy(detectedKey = key ?: it.detectedKey, detectedBpm = bpm?.toDouble() ?: it.detectedBpm) }
        }
        val dur = duration(song)
        p.push(Version(0, "create", music = music.name, vocals = vocals.name, lyrics = lyrics, timing = timing(vocals, lyrics, dur), durationSec = dur))
        w.deleteRecursively()
        changed()
    }

    private fun importAudio(uri: Uri, w: File): Pair<File, String> {
        val resolver = appCtx.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
        val copy = File(w, "source." + name.substringAfterLast('.', "audio").lowercase().take(5))
        resolver.openInputStream(uri)?.use { i -> copy.outputStream().use { i.copyTo(it, 1 shl 16) } } ?: throw IOException("cannot read the file")
        val info = try { AudioTools.info(copy) } catch (e: Exception) { throw IOException("not an audio file") }
        if (info.durationMs > MAX_SECONDS * 1000L) throw IOException("too_long")
        val out = File(w, "source44.wav")
        to44(copy, out, w)
        return out to name
    }

    /** An existing song: kept as "Original", split into voice + music (the music is then kept exactly). */
    fun importSong(uri: Uri, cancelled: () -> Boolean) {
        val w = work("import")
        progress(0.02f, "import")
        val (src, name) = importAudio(uri, w)
        newProject()
        val p = project()
        src.copyTo(p.source, overwrite = true)
        val vocals = p.newFile("voice"); val music = p.newFile("music")
        split(p.source, vocals, music, w, 0.15f, 0.95f, cancelled)
        analyze(p, music)
        val dur = duration(p.source)
        p.update { it.copy(source = name, title = name.substringBeforeLast('.')) }
        p.push(Version(0, "import", detail = name, music = music.name, vocals = vocals.name, lyrics = "", durationSec = dur))
        w.deleteRecursively()
        changed()
    }

    /** The user's own instrumental: kept sample for sample under the voice. */
    fun importInstrumental(uri: Uri, cancelled: () -> Boolean) {
        val w = work("import")
        progress(0.05f, "import")
        val (src, name) = importAudio(uri, w)
        if (cancelled()) throw InterruptedException()
        newProject()
        val p = project()
        src.copyTo(p.source, overwrite = true)
        val music = p.newFile("music")
        src.copyTo(music, overwrite = true)
        progress(0.7f, "analyze")
        analyze(p, music)
        p.update { it.copy(source = name, title = name.substringBeforeLast('.'), bpm = it.detectedBpm.takeIf { b -> b > 0 }?.toInt()) }
        p.push(Version(0, "import_instrumental", detail = name, music = music.name, vocals = null, durationSec = duration(music)))
        w.deleteRecursively()
        changed()
    }

    /**
     * The lyrics sung over the current accompaniment: the engine follows the accompaniment (cover of it, same bars),
     * its new voice is separated and laid on the ORIGINAL accompaniment file, so the music stays exactly the same.
     */
    fun singOver(choir: Boolean, cancelled: () -> Boolean) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val lyrics = requireLyrics(p)
        val w = work("over")
        val music = p.file(v.music)
        val raw = File(w, "sung48.wav")
        heavy {
            ace().edit(AceStep.Edit("cover-nofsq", music, caption(p, choir), lyrics, language(p), p.doc.seed,
                refAudio = p.doc.voice.voiceId?.let { VoiceLibrary.file(appCtx, it) }?.takeIf { it.exists() },
                strength = OVER_STRENGTH, keyscale = p.doc.key ?: p.doc.detectedKey,
                bpm = p.doc.bpm ?: p.doc.detectedBpm.toInt().takeIf { it > 0 }), File(w, "ace"), raw, aceProgress(0f, 0.75f), cancelled)
        }
        val sung = File(w, "sung.wav"); to44(raw, sung, w)
        val vocals = p.newFile("voice"); val discard = File(w, "music-ignored.wav")
        split(sung, vocals, discard, w, 0.75f, 0.97f, cancelled)
        val dur = duration(music)
        p.push(Version(0, "over", music = v.music, vocals = vocals.name, lyrics = lyrics, timing = timing(vocals, lyrics, dur), durationSec = dur))
        w.deleteRecursively()
        changed()
    }

    /**
     * Same song, new words (Replace lyrics - keep original voice) or same words, other singer ([singerOnly]).
     * The whole song is the cover source and the current singer the timbre reference; only the new voice is kept,
     * over the unchanged accompaniment.
     */
    fun replace(singerOnly: Boolean, cancelled: () -> Boolean) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val lyrics = if (singerOnly) v.lyrics.ifBlank { p.doc.lyrics } else requireLyrics(p)
        if (LyricTiming.lines(lyrics).isEmpty()) throw IOException("no_lyrics")
        val w = work("replace")
        val src = currentMix(p, w)
        val raw = File(w, "new48.wav")
        // a new singer: the chosen voice only; new words: the current singer (identity lock) unless another is chosen
        val ref = if (singerOnly) p.doc.voice.voiceId?.let { VoiceLibrary.file(appCtx, it) }?.takeIf { it.exists() } else voiceRef(p)
        val cap = if (singerOnly) caption(p) else caption(p)
        heavy {
            ace().edit(AceStep.Edit("cover-nofsq", src, cap, lyrics, language(p), p.doc.seed, refAudio = ref,
                strength = COVER_STRENGTH, keyscale = p.doc.key ?: p.doc.detectedKey,
                bpm = p.doc.bpm ?: p.doc.detectedBpm.toInt().takeIf { it > 0 }), File(w, "ace"), raw, aceProgress(0f, 0.75f), cancelled)
        }
        val res = File(w, "new.wav"); to44(raw, res, w)
        val vocals = p.newFile("voice")
        split(res, vocals, File(w, "music-ignored.wav"), w, 0.75f, 0.97f, cancelled)
        val dur = duration(p.file(v.music))
        p.push(Version(0, if (singerOnly) "singer" else "replace", music = v.music, vocals = vocals.name, lyrics = lyrics,
            timing = timing(vocals, lyrics, dur), durationSec = dur))
        w.deleteRecursively()
        changed()
    }

    /** Other music style, same words and structure: the engine reinterprets the song (voice and music both new). */
    fun restyle(cancelled: () -> Boolean) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val lyrics = v.lyrics.ifBlank { p.doc.lyrics }
        val w = work("style")
        val src = currentMix(p, w)
        val raw = File(w, "style48.wav")
        heavy {
            ace().edit(AceStep.Edit("cover-nofsq", src, caption(p), lyrics, language(p), p.doc.seed, refAudio = voiceRef(p),
                strength = STYLE_STRENGTH, bpm = p.doc.detectedBpm.toInt().takeIf { it > 0 }), File(w, "ace"), raw, aceProgress(0f, 0.75f), cancelled)
        }
        val res = File(w, "style.wav"); to44(raw, res, w)
        val vocals = p.newFile("voice"); val music = p.newFile("music")
        split(res, vocals, music, w, 0.75f, 0.97f, cancelled)
        analyze(p, music)
        val dur = duration(res)
        p.push(Version(0, "style", detail = p.doc.styles.joinToString(), music = music.name, vocals = vocals.name, lyrics = lyrics,
            timing = timing(vocals, lyrics, dur), durationSec = dur))
        w.deleteRecursively()
        changed()
    }

    /**
     * Magic Replace: only [t0]..[t1] seconds change. [target] = lyrics (new words there), voice (sung again) or music
     * (new accompaniment there). The engine repaints the region in context; then only the chosen part of it is
     * spliced in with short crossfades, everything outside the region keeps the previous version's audio.
     */
    fun magic(target: String, t0: Double, t1: Double, newLyrics: String, cancelled: () -> Boolean) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        if (t1 - t0 < 0.5) throw IOException("region_too_short")
        val lyrics = if (target == "lyrics") newLyrics.ifBlank { p.doc.lyrics } else v.lyrics.ifBlank { p.doc.lyrics }
        val w = work("magic")
        val src = currentMix(p, w)
        val raw = File(w, "magic48.wav")
        heavy {
            ace().edit(AceStep.Edit("repaint", src, caption(p), if (v.vocals == null) "" else lyrics, language(p), p.doc.seed + v.id,
                refAudio = voiceRef(p), regionStart = t0, regionEnd = t1), File(w, "ace"), raw, aceProgress(0f, 0.7f), cancelled)
        }
        val res = File(w, "magic.wav"); to44(raw, res, w)
        val rv = File(w, "r-voice.wav"); val rm = File(w, "r-music.wav")
        split(res, rv, rm, w, 0.7f, 0.92f, cancelled)
        progress(0.94f, "splice")
        val dur = duration(p.file(v.music))
        val nv: Version = if (target == "music") {
            val music = p.newFile("music")
            Splice.region(p.file(v.music), rm, music, t0, t1)
            v.copy(op = "magic_music", detail = "%.1f-%.1f".format(t0, t1), music = music.name, createdAt = System.currentTimeMillis())
        } else {
            val vocals = p.newFile("voice")
            val base = v.vocals?.let { p.file(it) } ?: File(w, "silence.wav").also { s -> WavWriter(s, 44_100, 2).use { it.write(FloatArray(2), 1) } }
            Splice.region(base, rv, vocals, t0, t1)
            v.copy(op = if (target == "lyrics") "magic_lyrics" else "magic_voice", detail = "%.1f-%.1f".format(t0, t1), vocals = vocals.name,
                lyrics = lyrics, timing = timing(vocals, lyrics, dur), createdAt = System.currentTimeMillis())
        }
        p.push(nv)
        if (target == "lyrics") p.update { it.copy(lyrics = lyrics) }
        w.deleteRecursively()
        changed()
    }

    /** Whole song faster / slower without changing its pitch (music and voice together, so they stay in sync). */
    fun tempo(factor: Double, cancelled: () -> Boolean) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        fun stretch(f: File, out: File) {
            WavReader(f).use { r ->
                val planar = readPlanar(r, 0, r.frames.toInt())
                val outLen = (r.frames / factor).toInt()
                val y = PitchShift.stretch(planar, outLen)
                WavWriter(out, 44_100, r.channels).use { writePlanar(it, y) }
            }
        }
        progress(0.1f, "tempo")
        val music = p.newFile("music"); stretch(p.file(v.music), music)
        if (cancelled()) throw InterruptedException()
        progress(0.55f, "tempo")
        val vocals = v.vocals?.let { val o = p.newFile("voice"); stretch(p.file(it), o); o }
        val timing = v.timing.map { it.copy(start = it.start / factor, end = it.end / factor) }
        p.update { it.copy(detectedBpm = it.detectedBpm * factor) }
        p.push(v.copy(op = "tempo", detail = "x%.2f".format(factor), music = music.name, vocals = vocals?.name, timing = timing,
            durationSec = v.durationSec / factor, createdAt = System.currentTimeMillis()))
        changed()
    }

    /** A sung take recorded over the music (already 44.1 kHz mono): becomes the voice of a new version. */
    fun addRecordedTake(take: File, startOffsetSec: Double) {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val vocals = p.newFile("voice")
        WavReader(take).use { r ->
            WavWriter(vocals, 44_100, 2).use { w ->
                // the take started when the music was at [startOffsetSec]: pad so both line up
                val pad = (startOffsetSec * 44_100).toLong()
                val n = r.frames.toInt()
                val mono = FloatArray(n).also { r.read(0, n, it) }
                val zero = FloatArray(44_100 * 2)
                var left = pad
                while (left > 0) { val k = minOf(left, 44_100L).toInt(); w.write(zero, k); left -= k }
                w.write(FloatArray(n * 2) { mono[it / 2] }, n)
            }
        }
        val dur = duration(p.file(v.music))
        val lyrics = v.lyrics.ifBlank { p.doc.lyrics }
        p.push(v.copy(op = "record", vocals = vocals.name, timing = timing(vocals, lyrics, dur), lyrics = lyrics, createdAt = System.currentTimeMillis()))
        changed()
    }

    /** Adds a voice to "My voices" (recorded or imported, with the user's consent sentence). */
    fun addVoice(source: Uri?, recorded: File?, name: String, consent: String, cancelled: () -> Boolean) {
        val w = work("voice")
        val wav = File(w, "voice44.wav")
        val origin: String
        if (recorded != null) { to44(recorded, wav, w); origin = "recorded" }
        else { val (f, _) = importAudio(source ?: throw IOException("no file"), w); f.copyTo(wav, true); origin = "imported" }
        if (cancelled()) throw InterruptedException()
        // a reference needs a few seconds of voice; long clips are cut to 60 s (the model pools them anyway)
        val secs = duration(wav)
        if (secs < 4) throw IOException("voice_too_short")
        val cut = if (secs > 60) File(w, "cut.wav").also { c -> WavReader(wav).use { r -> WavWriter(c, 44_100, 2).use { o -> writePlanar(o, readPlanar(r, 0, 60 * 44_100)) } } } else wav
        VoiceLibrary.add(appCtx, cut, name, origin, consent, minOf(secs, 60.0))
        refreshVoices()
        w.deleteRecursively()
    }

    // ---------------- listening and export ----------------

    private fun fxKey(p: SingerProject) = "${p.version?.id}-${p.version?.vocals}-${p.doc.fx.hashCode()}-${p.doc.detectedBpm.toInt()}"

    /** The voice with the editor's effects (cached until the version or the effects change). */
    fun voiceWithFx(ctx: Context, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): File? {
        val p = project()
        val v = p.version ?: return null
        val src = v.vocals?.let { p.file(it) }?.takeIf { it.exists() } ?: return null
        val out = File(p.cacheDir.apply { mkdirs() }, "voice-fx.wav")
        val key = File(p.cacheDir, "voice-fx.key")
        if (out.exists() && key.exists() && key.readText() == fxKey(p)) return out
        VoiceFx.render(src, out, p.doc.fx, p.doc.detectedBpm, progress, cancelled)
        key.writeText(fxKey(p))
        return out
    }

    /** Music + voice of the current version with the editor's settings; [mastered] adds the mastering chain. */
    fun preview(ctx: Context, mastered: Boolean, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): File? {
        val p = project()
        val v = p.version ?: return null
        val voice = if (p.doc.voiceMuted) null else voiceWithFx(ctx, { progress(it * 0.5f) }, cancelled)
        val mix = File(p.cacheDir.apply { mkdirs() }, "mix.wav")
        val key = "${fxKey(p)}-${p.doc.musicGain}-${p.doc.musicMuted}-${p.doc.voiceMuted}-${v.music}"
        val mk = File(p.cacheDir, "mix.key")
        if (!(mix.exists() && mk.exists() && mk.readText() == key)) {
            SingerMix.mix(p.file(v.music), voice, mix, if (p.doc.musicMuted) 0f else p.doc.musicGain, 1f, { progress(0.5f + it * 0.2f) }, cancelled)
            mk.writeText(key)
            File(p.cacheDir, "master.wav").delete()
        }
        if (!mastered || !p.doc.master.enabled) return mix
        val m = File(p.cacheDir, "master.wav")
        val mkey = File(p.cacheDir, "master.key")
        val k2 = key + p.doc.master.hashCode()
        if (!(m.exists() && mkey.exists() && mkey.readText() == k2)) {
            Mastering.master(mix, m, p.doc.master, { progress(0.7f + it * 0.3f) }, cancelled)
            mkey.writeText(k2)
        }
        return m
    }

    /** The version before the current one (or the imported original) for the A/B comparison. */
    fun previousMix(ctx: Context): File? {
        val p = project()
        if (p.doc.current <= 0) return p.source.takeIf { it.exists() }
        val prev = p.doc.versions[p.doc.current - 1]
        val out = File(p.cacheDir.apply { mkdirs() }, "previous-${prev.id}.wav")
        if (!out.exists()) {
            p.cacheDir.listFiles()?.filter { it.name.startsWith("previous-") }?.forEach { it.delete() }
            SingerMix.mix(p.file(prev.music), prev.vocals?.let { p.file(it) }, out, 1f, 1f)
        }
        return out
    }

    /** kind = final | voice | music; kbps 0 = WAV. Saved in Music/AI Music Master. */
    fun export(ctx: Context, kind: String, kbps: Int, cancelled: () -> Boolean): Export {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.startsWith("singer-")) it.delete() }
        val wav: File = when (kind) {
            "voice" -> voiceWithFx(ctx, { progress(it * 0.6f, "export") }, cancelled) ?: throw IOException("no_voice")
            "music" -> p.file(v.music)
            else -> preview(ctx, mastered = true, { progress(it * 0.75f, "export") }, cancelled) ?: throw IOException("no_song")
        }
        val title = p.doc.title.ifBlank { "Chanson" }.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60)
        val suffix = when (kind) { "voice" -> "voix"; "music" -> "instrumental"; else -> "chant IA" }
        val file: File; val mime: String
        if (kbps > 0) {
            file = File(dir, "singer-$title - $suffix.mp3")
            RemixStudio.encodeMp3(ctx, wav, file, kbps)
            mime = "audio/mpeg"
        } else {
            file = File(dir, "singer-$title - $suffix.wav"); wav.copyTo(file, true); mime = "audio/wav"
        }
        progress(0.97f, "export")
        val shown = file.name.removePrefix("singer-")
        val e = Export(shown, RemixStudio.saveToMusic(ctx, file, shown, mime), file, mime)
        _state.update { it.copy(lastExport = e) }
        return e
    }

    /** Lyric video (MP4) of the final mastered song with karaoke lines and a visualizer; saved in Movies. */
    fun exportVideo(ctx: Context, cancelled: () -> Boolean): Export {
        val p = project()
        val v = p.version ?: throw IOException("no_song")
        val wav = preview(ctx, mastered = true, { progress(it * 0.2f, "export") }, cancelled) ?: throw IOException("no_song")
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name.startsWith("singer-") && it.extension == "mp4") it.delete() }
        val title = p.doc.title.ifBlank { "Chanson" }.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60)
        val file = File(dir, "singer-$title - video.mp4")
        val offset = p.doc.fx.offsetMs / 1000.0
        val lines = v.timing.map { it.copy(start = it.start + offset, end = it.end + offset) }
        LyricVideo.render(wav, lines, p.doc.title.ifBlank { "AI Music Master" }, file, work("video"), { progress(0.2f + it * 0.77f, "video") }, cancelled)
        val shown = file.name.removePrefix("singer-")
        val uri = saveVideo(ctx, file, shown)
        val e = Export(shown, uri, file, "video/mp4")
        _state.update { it.copy(lastExport = e) }
        return e
    }

    private fun saveVideo(ctx: Context, file: File, name: String): Uri? {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/AI Music Master")
            put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try {
            r.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: throw IOException("no output")
            values.clear(); values.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
            r.update(uri, values, null, null); uri
        } catch (e: IOException) { r.delete(uri, null, null); null }
    }

    /** Sends the current mix to the remix studio (instrument change, 6-track mixer). */
    fun toRemix(ctx: Context): File {
        val mix = preview(ctx, mastered = false) ?: throw IOException("no_song")
        val out = File(ctx.cacheDir, "singer-to-remix.wav")
        mix.copyTo(out, overwrite = true)
        return out
    }
}
