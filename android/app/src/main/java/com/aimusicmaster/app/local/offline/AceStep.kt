package com.aimusicmaster.app.local.offline

import android.app.ActivityManager
import android.content.Context
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.synth.RenderCancelled
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * ACE-Step 1.5 run on the phone's processor through acestep.cpp (MIT licence): a real AI music model that writes
 * the melody, sings the lyrics and plays the arrangement in one audio file. No server, no account, no key.
 *
 * Two programs ship in the APK as native libraries (so Android lets the app start them): `libace_lm.so` plans the
 * song (structure, melody codes), `libace_synth.so` turns the plan into 48 kHz stereo audio. The four model files
 * (3.3 GB) are downloaded once from the public Hugging Face repository, checked, and kept in the app's storage.
 */
class AceStep(context: Context) {
    data class ModelFile(val name: String, val size: Long, val sha256: String)

    data class Request(
        val caption: String,
        val lyrics: String,
        val instrumental: Boolean,
        val language: String,
        val durationSeconds: Int,
        val bpm: Int?,
        val seed: Int,
        /** Timbre reference (a voice the user may use): the singing model matches its tone. */
        val refAudio: File? = null,
        /** e.g. "A minor"; null lets the model choose. */
        val keyscale: String? = null,
        /** 48 kHz 16-bit WAV instead of MP3 (for the singer studio, which keeps working on the audio). */
        val wav: Boolean = false,
    )

    /**
     * Change an existing recording with the singing model, without the planning step:
     *  cover-nofsq  same structure, rhythm and melody as [src], new words / voice ([strength] = share of the steps
     *               that follow the source: 1 = closest)
     *  repaint      only [regionStart]..[regionEnd] seconds are made again, the rest of [src] is kept
     */
    data class Edit(
        val task: String,
        val src: File,
        val caption: String,
        val lyrics: String,
        val language: String,
        val seed: Int,
        val refAudio: File? = null,
        val strength: Double = 1.0,
        val regionStart: Double = 0.0,
        val regionEnd: Double = -1.0,
        val keyscale: String? = null,
        val bpm: Int? = null,
    )

    private val app = context.applicationContext
    val dir: File = File(app.filesDir, "acestep")
    private val binDir = File(app.applicationInfo.nativeLibraryDir)
    private val lm = File(binDir, "libace_lm.so")
    private val synth = File(binDir, "libace_synth.so")

    fun binariesPresent() = lm.exists() && synth.exists()

    /** All model files present with the right size and checked once after download or import. */
    fun modelsInstalled(): Boolean =
        FILES.all { File(dir, it.name).length() == it.size } && File(dir, VERIFIED).exists()

    fun installedBytes(): Long = FILES.sumOf { f -> File(dir, f.name).takeIf { it.exists() }?.length() ?: 0L }

    /** Why songs cannot be sung right now, or null when the engine is ready. */
    fun unavailableReason(): String? {
        if (!binariesPresent()) return "engine_missing"
        if (!modelsInstalled()) return "models_missing"
        val mi = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        if (mi.totalMem < MIN_RAM) return "not_enough_ram"
        return null
    }

    fun ready() = unavailableReason() == null

    fun deleteModels() {
        dir.deleteRecursively()
        _state.value = state.value.copy(installed = false)
    }

    /** Where a song stands: overall fraction (0..1), stage key, and seconds left when they can be estimated. */
    data class Progress(val fraction: Double, val stage: String, val etaSeconds: Int?)

    /**
     * Blocking: plans then renders one song into [out] (MP3).
     *
     * The work goes in [workDir], which survives an interruption: when the plan (melody codes) is already there the
     * planning step is skipped, so a song stopped by Android or a reboot resumes at the singing step.
     *
     * Progress bands (fraction of the whole song), each moved by the engine's own counters:
     *  prep 0-10 % (models load, song metadata), music 10-45 % (melody / rhythm codes, one per 0.2 s of audio),
     *  voice 45-70 % (the 8 diffusion steps that make the voice and the instruments together),
     *  render 70-85 % (audio decoder, tile by tile), master 85-95 % (loudness normalisation),
     *  export 95-99 % (MP3 encoder, second by second). The caller reaches 100 % once the file is stored and read back.
     */
    fun generate(req: Request, workDir: File, out: File, onProgress: (Progress) -> Unit, cancelled: () -> Boolean) {
        workDir.mkdirs()
        val secs = req.durationSeconds.coerceIn(10, 600)
        val timings = Timings.load(app)
        val clock = StageClock(timings, secs, onProgress)
        val planned = File(workDir, "song0.json")
        if (!validPlan(planned)) {
            planned.delete()
            val json = buildJsonObject {
                put("caption", req.caption.take(900))
                put("lyrics", if (req.instrumental) "[Instrumental]" else req.lyrics)
                req.bpm?.let { put("bpm", it.coerceIn(40, 220)) }
                req.keyscale?.let { put("keyscale", it) }
                put("duration", secs)
                put("vocal_language", if (req.instrumental) "unknown" else vocalLanguage(req.language))
                put("seed", req.seed)
                put("inference_steps", 8)
                put("lm_model", LM_MODEL)
                put("synth_model", DIT_MODEL)
                put("output_format", if (req.wav) "wav16" else "mp3")
                put("mp3_bitrate", 192)
            }
            val request = File(workDir, "song.json")
            request.writeText(AppJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json))
            val expectedCodes = secs * 5
            clock.enter(Stage.PREP)
            run(listOf(lm.absolutePath, "--models", dir.absolutePath, "--request", request.absolutePath), workDir, cancelled,
                tick = clock::tick) { line ->
                when {
                    line.startsWith("[LM-Phase1] Prefill") -> clock.mark("lm_load")
                    line.startsWith("[LM-Phase1] Step") -> STEP.find(line)?.let { clock.inside(Stage.PREP, 0.3 + 0.6 * (it.groupValues[1].toDouble() / 300).coerceAtMost(1.0)) }
                    line.startsWith("[LM-Phase2] Prefill") -> clock.enter(Stage.MUSIC)
                    line.startsWith("[LM-Phase2] Step") -> CODES.find(line)?.let { clock.inside(Stage.MUSIC, it.groupValues[1].toDouble() / expectedCodes) }
                }
            }
            if (!validPlan(File(workDir, "song0.json"))) throw IllegalStateException("ace_lm_no_output")
        }
        // the plan is saved: from here an interrupted song restarts at the singing step
        clock.enter(Stage.VOICE)
        val mp3 = File(workDir, if (req.wav) "song00.wav" else "song00.mp3")
        mp3.delete()
        val synthCmd = listOf(synth.absolutePath, "--models", dir.absolutePath, "--request", planned.absolutePath,
            "--vae-chunk", VAE_CHUNK.toString(), "--vae-overlap", VAE_OVERLAP.toString()) +
            (req.refAudio?.let { listOf("--ref-audio", it.absolutePath) } ?: emptyList())
        run(synthCmd, workDir, cancelled,
            tick = clock::tick) { line ->
            when {
                line.startsWith("[DiT] Step") -> DIT_STEP.find(line)?.let { m ->
                    if (m.groupValues[1] == "1") clock.mark("synth_load")
                    clock.inside(Stage.VOICE, m.groupValues[1].toDouble() / m.groupValues[2].toDouble())
                }
                line.startsWith("[DiT-Generate] Total") -> clock.enter(Stage.RENDER)
                line.startsWith("[VAE] Tile") -> DIT_STEP.find(line)?.let { m ->
                    clock.inside(Stage.RENDER, m.groupValues[1].toDouble() / m.groupValues[2].toDouble())
                }
                line.startsWith("[VAE-Decode") -> clock.enter(Stage.MASTER)
                line.startsWith("[MP3] Progress") -> DIT_STEP.find(line)?.let { m ->
                    clock.enter(Stage.EXPORT)
                    clock.inside(Stage.EXPORT, m.groupValues[1].toDouble() / m.groupValues[2].toDouble().coerceAtLeast(1.0))
                }
            }
        }
        if (!mp3.exists() || mp3.length() < 10_000) throw IllegalStateException("ace_synth_no_output")
        out.parentFile?.mkdirs()
        if (!mp3.renameTo(out)) mp3.copyTo(out, overwrite = true)
        clock.inside(Stage.EXPORT, 1.0)
        clock.finish()?.let { it.save(app) }
    }

    /**
     * Blocking: runs [e] on the synthesizer and writes a 48 kHz WAV to [out]. Progress: load + reading the source
     * 0-15 %, the diffusion steps 15-75 %, the audio decoder 75-95 %, writing 95-99 %.
     */
    fun edit(e: Edit, workDir: File, out: File, onProgress: (Progress) -> Unit, cancelled: () -> Boolean) {
        workDir.mkdirs()
        val json = buildJsonObject {
            put("task_type", e.task)
            put("caption", e.caption.take(900))
            put("lyrics", e.lyrics.ifBlank { "[Instrumental]" })
            put("vocal_language", if (e.lyrics.isBlank()) "unknown" else vocalLanguage(e.language))
            put("seed", e.seed)
            put("inference_steps", 8)
            put("synth_model", DIT_MODEL)
            put("output_format", "wav16")
            e.keyscale?.let { put("keyscale", it) }
            e.bpm?.let { put("bpm", it.coerceIn(40, 220)) }
            if (e.task == "repaint") {
                put("repainting_start", e.regionStart)
                put("repainting_end", e.regionEnd)
            } else {
                put("audio_cover_strength", e.strength.coerceIn(0.0, 1.0))
            }
        }
        val request = File(workDir, "edit.json")
        request.writeText(AppJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json))
        val result = File(workDir, "edit0.wav")
        result.delete()
        val start = System.currentTimeMillis()
        var frac = 0.0
        fun emit(f: Double, stage: String) {
            frac = maxOf(frac, f)
            val el = (System.currentTimeMillis() - start) / 1000.0
            onProgress(Progress(frac, stage, if (frac > 0.2) (el * (1 - frac) / frac).toInt().coerceAtLeast(1) else null))
        }
        emit(0.02, "ace_prep")
        val cmd = listOf(synth.absolutePath, "--models", dir.absolutePath, "--request", request.absolutePath,
            "--src-audio", e.src.absolutePath, "--vae-chunk", VAE_CHUNK.toString(), "--vae-overlap", VAE_OVERLAP.toString()) +
            (e.refAudio?.let { listOf("--ref-audio", it.absolutePath) } ?: emptyList())
        run(cmd, workDir, cancelled, tick = { emit(frac, if (frac < 0.15) "ace_prep" else if (frac < 0.75) "ace_voice" else "ace_render") }) { line ->
            when {
                line.startsWith("[Encode-Src]") -> emit(0.12, "ace_prep")
                line.startsWith("[DiT] Step") -> DIT_STEP.find(line)?.let { m ->
                    emit(0.15 + 0.60 * m.groupValues[1].toDouble() / m.groupValues[2].toDouble(), "ace_voice")
                }
                line.startsWith("[VAE] Tile") -> DIT_STEP.find(line)?.let { m ->
                    emit(0.75 + 0.20 * m.groupValues[1].toDouble() / m.groupValues[2].toDouble(), "ace_render")
                }
                line.startsWith("[VAE-Decode") -> emit(0.95, "ace_export")
            }
        }
        if (!result.exists() || result.length() < 10_000) throw IllegalStateException("ace_synth_no_output")
        out.parentFile?.mkdirs()
        if (!result.renameTo(out)) result.copyTo(out, overwrite = true)
        emit(0.99, "ace_export")
    }

    private fun validPlan(f: File): Boolean = try {
        f.length() > 50 && f.readText().contains("\"audio_codes\"")
    } catch (_: Exception) {
        false
    }

    enum class Stage(val key: String, val from: Double, val to: Double) {
        PREP("ace_prep", 0.0, 0.10),
        MUSIC("ace_music", 0.10, 0.45),
        VOICE("ace_voice", 0.45, 0.70),
        RENDER("ace_render", 0.70, 0.85),
        MASTER("ace_master", 0.85, 0.95),
        EXPORT("ace_export", 0.95, 0.99),
    }

    /**
     * Seconds each stage took on this phone, per second of song where the work grows with the length.
     * Starts from rough values for a mid-range phone and learns from every finished song (moving average), so the
     * time-left estimate gets right after the first song.
     */
    @kotlinx.serialization.Serializable
    data class Timings(
        // first-song guesses: ARM bench (2 cores, phone instruction set) x 1.3, corrected after every song
        val prep: Double = 25.0,            // fixed: models load + song metadata
        val musicPerSec: Double = 0.75,     // melody codes
        val voicePerSec: Double = 6.0,      // decoder load, text encoding, 8 diffusion steps
        val renderPerSec: Double = 2.6,     // audio decoder
        val master: Double = 2.0,           // fixed
        val exportPerSec: Double = 0.05,    // MP3
        val learned: Int = 0,
    ) {
        fun estimate(stage: Stage, secs: Int): Double = when (stage) {
            Stage.PREP -> prep
            Stage.MUSIC -> musicPerSec * secs
            Stage.VOICE -> voicePerSec * secs
            Stage.RENDER -> renderPerSec * secs
            Stage.MASTER -> master
            Stage.EXPORT -> exportPerSec * secs
        }

        fun save(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("timings", AppJson.encodeToString(Timings.serializer(), this)).apply()
        }

        companion object {
            private const val PREFS = "ace_engine"
            fun load(context: Context): Timings = try {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("timings", null)
                    ?.let { AppJson.decodeFromString(Timings.serializer(), it) } ?: Timings()
            } catch (_: Exception) {
                Timings()
            }
        }
    }

    /**
     * Turns the engine's counters into the overall percentage and a time-left estimate. The estimate uses this phone's
     * learned stage times, scaled by how fast the stages already finished went compared with what was expected.
     */
    private class StageClock(private val t: Timings, private val secs: Int, private val emit: (Progress) -> Unit) {
        private val start = System.currentTimeMillis()
        private var stage = Stage.PREP
        private var stageStart = start
        private var frac = 0.0
        private val took = mutableMapOf<Stage, Double>()
        private val skipped = mutableSetOf<Stage>()
        private var lastEmit = 0L

        @Suppress("UNUSED_PARAMETER")
        fun mark(what: String) = tick()

        fun enter(s: Stage) {
            if (s.ordinal < stage.ordinal || (s == stage && stageStart != start)) return
            if (s == stage) { stageStart = System.currentTimeMillis(); return }
            val now = System.currentTimeMillis()
            took[stage] = (now - stageStart) / 1000.0
            // stages jumped over (a resumed song skips the planning) are not timed
            for (o in Stage.entries) if (o.ordinal > stage.ordinal && o.ordinal < s.ordinal) skipped += o
            if (stage == Stage.PREP && took[stage]!! < 1.0) skipped += Stage.PREP
            stage = s
            stageStart = now
            frac = 0.0
            emitNow(true)
        }

        fun inside(s: Stage, f: Double) {
            if (s != stage) enter(s)
            if (s != stage) return
            frac = maxOf(frac, f.coerceIn(0.0, 1.0))
            emitNow(false)
        }

        fun tick() = emitNow(false)

        private fun fraction() = stage.from + (stage.to - stage.from) * frac

        private fun eta(): Int? {
            val inStage = (System.currentTimeMillis() - stageStart) / 1000.0
            // measured speed so far against this phone's usual stage times
            val doneExpected = took.keys.filter { it !in skipped }.sumOf { t.estimate(it, secs) }
            val doneActual = took.filterKeys { it !in skipped }.values.sum()
            if (doneExpected <= 0 && t.learned == 0 && frac < 0.2) return null
            val scale = if (doneExpected > 0) (doneActual / doneExpected).coerceIn(0.3, 4.0) else 1.0
            val current = if (frac >= 0.1) inStage * (1 - frac) / frac
                else maxOf(0.0, t.estimate(stage, secs) * scale - inStage)
            val later = Stage.entries.filter { it.ordinal > stage.ordinal }.sumOf { t.estimate(it, secs) * scale }
            return (current + later).toInt().coerceAtLeast(1)
        }

        private fun emitNow(force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastEmit < 1000) return
            lastEmit = now
            emit(Progress(fraction(), stage.key, eta()))
        }

        /** New learned timings once the song is done, or null when this run cannot teach anything (resumed run). */
        fun finish(): Timings? {
            took[stage] = (System.currentTimeMillis() - stageStart) / 1000.0
            if (Stage.entries.any { it in skipped || it !in took }) return null
            fun avg(old: Double, new: Double) = if (t.learned == 0) new else old * 0.5 + new * 0.5
            val s = secs.toDouble()
            return Timings(
                prep = avg(t.prep, took[Stage.PREP]!!),
                musicPerSec = avg(t.musicPerSec, took[Stage.MUSIC]!! / s),
                voicePerSec = avg(t.voicePerSec, took[Stage.VOICE]!! / s),
                renderPerSec = avg(t.renderPerSec, took[Stage.RENDER]!! / s),
                master = avg(t.master, took[Stage.MASTER]!!),
                exportPerSec = avg(t.exportPerSec, took[Stage.EXPORT]!! / s),
                learned = t.learned + 1,
            )
        }
    }

    private fun run(
        cmd: List<String>, work: File, cancelled: () -> Boolean, tick: () -> Unit = {}, onLine: (String) -> Unit,
    ) {
        val pb = ProcessBuilder(cmd).directory(work).redirectErrorStream(true)
        pb.environment()["ACE_THREADS"] = threads().toString()
        val p = pb.start()
        val tail = ArrayDeque<String>()
        val reader = Thread {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(tail) { tail.addLast(line); if (tail.size > 40) tail.removeFirst() }
                    try { onLine(line) } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        try {
            while (!p.waitFor(500, TimeUnit.MILLISECONDS)) {
                if (cancelled()) throw RenderCancelled()
                tick()
            }
        } finally {
            // stopped for any reason (cancel button, Android stopping the work, an error): never leave the engine running
            if (p.isAlive) {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
        reader.join(3000)
        if (p.exitValue() != 0) {
            val last = synchronized(tail) { tail.joinToString("\n") }
            android.util.Log.e("AceStep", "${cmd.first().substringAfterLast('/')} exit ${p.exitValue()}\n$last")
            throw IllegalStateException("ace_exit_${p.exitValue()}")
        }
    }

    // ---------------- download (one time, public files, no account) ----------------

    data class State(
        val installed: Boolean = false,
        val downloading: Boolean = false,
        val bytes: Long = 0,
        val total: Long = TOTAL,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state

    fun refreshState() {
        _state.value = _state.value.copy(installed = modelsInstalled(), bytes = installedBytes() + partialBytes())
    }

    private fun partialBytes() = FILES.sumOf { f -> File(dir, f.name + ".part").takeIf { it.exists() }?.length() ?: 0L }

    /**
     * Blocking download of the missing model files, resumable, each one checked against its SHA-256.
     * Throws on network errors (the caller retries later); [cancelled] stops between blocks.
     */
    fun download(cancelled: () -> Boolean) {
        dir.mkdirs()
        _state.value = _state.value.copy(downloading = true, error = null)
        try {
            for (f in FILES) {
                val dest = File(dir, f.name)
                if (dest.length() == f.size) continue
                val part = File(dir, f.name + ".part")
                if (part.length() > f.size) part.delete()
                var attempt = 0
                while (part.length() < f.size) {
                    try {
                        fetch(REPO_URL + f.name, part, f.size, cancelled)
                    } catch (e: RenderCancelled) {
                        throw e
                    } catch (e: java.io.IOException) {
                        if (++attempt >= 5) throw e
                        Thread.sleep(3000L * attempt)
                    }
                }
                _state.value = _state.value.copy(error = null)
                if (sha256(part) != f.sha256) {
                    part.delete()
                    throw java.io.IOException("checksum_mismatch:${f.name}")
                }
                if (!part.renameTo(dest)) throw java.io.IOException("rename_failed")
            }
            File(dir, VERIFIED).writeText("ok")
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = if (e is RenderCancelled) null else (e.message ?: e.javaClass.simpleName))
            throw e
        } finally {
            _state.value = _state.value.copy(downloading = false)
            refreshState()
        }
    }

    private fun fetch(url: String, part: File, size: Long, cancelled: () -> Boolean) {
        val have = part.length()
        val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AIMusicStudio/1.0 (Android)")
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        try {
            val code = c.responseCode
            val append = code == 206
            if (code != 200 && code != 206) throw java.io.IOException("http_$code")
            java.io.FileOutputStream(part, append).use { o ->
                c.inputStream.use { i ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        if (cancelled()) throw RenderCancelled()
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        last += n
                        if (last > 4_000_000) {
                            last = 0
                            _state.value = _state.value.copy(bytes = installedBytes() + partialBytes())
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    init {
        refreshState()
    }

    companion object {
        const val PROVIDER = "ace-step-1.5"
        const val REPO_URL = "https://huggingface.co/Serveurperso/ACE-Step-1.5-GGUF/resolve/main/"
        const val LM_MODEL = "acestep-5Hz-lm-0.6B-Q8_0.gguf"
        const val DIT_MODEL = "acestep-v15-turbo-Q4_K_M.gguf"
        private const val VERIFIED = ".verified"
        const val MIN_RAM = 5_500_000_000L

        val FILES = listOf(
            ModelFile("Qwen3-Embedding-0.6B-Q8_0.gguf", 784_144_960, "972f23255e46adfe744a0eb9a0039f3c63988f65753b0968d776e8b27168c321"),
            ModelFile("acestep-5Hz-lm-0.6B-Q8_0.gguf", 709_846_656, "bdaf9e292d4470f31c19cafeaca1b74936a114667e3a85e5d33b65247e9908ec"),
            ModelFile("acestep-v15-turbo-Q4_K_M.gguf", 1_445_710_272, "55b4d8514850f3d0f82536f37e99673aaf48df802b5ae5b153eea32a2e2daa5e"),
            ModelFile("vae-BF16.gguf", 337_420_928, "0599862ac5d15cd308e1d2e368373aea6c02e25ebd1737ad4a4562a0901b0ef8"),
        )
        val TOTAL = FILES.sumOf { it.size }

        private val STEP = Regex("Step (\\d+)")
        private val CODES = Regex("(\\d+) total codes")
        private val DIT_STEP = Regex("(\\d+)/(\\d+)")

        /** Audio decoder tiles: 256 latent frames (10 s) with 8 frames of context on each side. The decoder sees
         *  less than 8 frames around a sample, so the result equals a single-piece decode (measured: max difference
         *  6e-8), while the memory stays near 1 GB instead of 2.7 GB for 30 s and 3.6 GB for longer songs. */
        const val VAE_CHUNK = 256
        const val VAE_OVERLAP = 8

        fun vocalLanguage(lang: String) = when (lang) {
            "tn", "dz", "ma", "msa", "eg", "lb", "ar" -> "ar"
            "fr" -> "fr"
            "en" -> "en"
            else -> "unknown"
        }

        /** Big cores do the work; on 8-core phones more threads only wait for the small cores. */
        fun threads(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return if (cores >= 8) 4 else (cores - 1).coerceAtLeast(1)
        }

        @Volatile private var instance: AceStep? = null
        fun get(context: Context): AceStep = instance ?: synchronized(this) {
            instance ?: AceStep(context).also { instance = it }
        }
    }
}
