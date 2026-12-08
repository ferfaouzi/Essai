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

    /**
     * Blocking: plans then renders one song into [out] (MP3). [progress] gets 0..1 and a stage name,
     * [cancelled] is polled twice a second and stops the running program.
     */
    fun generate(req: Request, out: File, progress: (Double, String) -> Unit, cancelled: () -> Boolean) {
        val work = File(app.cacheDir, "ace-" + System.nanoTime()).apply { mkdirs() }
        try {
            val json = buildJsonObject {
                put("caption", req.caption.take(900))
                put("lyrics", if (req.instrumental) "[Instrumental]" else req.lyrics)
                req.bpm?.let { put("bpm", it.coerceIn(40, 220)) }
                put("duration", req.durationSeconds.coerceIn(10, 600))
                put("vocal_language", if (req.instrumental) "unknown" else vocalLanguage(req.language))
                put("seed", req.seed)
                put("inference_steps", 8)
                put("lm_model", LM_MODEL)
                put("synth_model", DIT_MODEL)
                put("output_format", "mp3")
                put("mp3_bitrate", 192)
            }
            val request = File(work, "song.json").apply { writeText(AppJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json)) }
            // 1) planning: ~5 codes per second of audio plus the model's short reasoning
            val expectedTokens = req.durationSeconds * 5 + 300
            progress(0.0, "ace_planning")
            run(listOf(lm.absolutePath, "--models", dir.absolutePath, "--request", request.absolutePath), work, cancelled) { line ->
                STEP.find(line)?.let { m ->
                    if (line.startsWith("[LM")) progress((m.groupValues[1].toDouble() / expectedTokens).coerceAtMost(1.0) * 0.3, "ace_planning")
                }
            }
            val planned = File(work, "song0.json")
            if (!planned.exists()) throw IllegalStateException("ace_lm_no_output")
            // 2) singing + music (DiT, 8 steps), then the audio decoder (no step output: estimated from the DiT time)
            progress(0.3, "ace_singing")
            var ditStart = 0L
            var ditTime = 0L
            var decoding = false
            run(listOf(synth.absolutePath, "--models", dir.absolutePath, "--request", planned.absolutePath), work, cancelled,
                tick = {
                    if (decoding && ditTime > 0) {
                        val f = (System.currentTimeMillis() - ditStart - ditTime).toDouble() / (ditTime * 2.0)
                        progress(0.65 + 0.3 * f.coerceIn(0.0, 0.98), "ace_mixing")
                    }
                }) { line ->
                if (line.startsWith("[DiT] Step")) {
                    if (ditStart == 0L) ditStart = System.currentTimeMillis()
                    DIT_STEP.find(line)?.let { m ->
                        progress(0.3 + 0.35 * m.groupValues[1].toDouble() / m.groupValues[2].toDouble(), "ace_singing")
                    }
                } else if (line.startsWith("[DiT-Generate] Total")) {
                    ditTime = System.currentTimeMillis() - ditStart
                    decoding = true
                }
            }
            val mp3 = File(work, "song00.mp3")
            if (!mp3.exists() || mp3.length() < 10_000) throw IllegalStateException("ace_synth_no_output")
            out.parentFile?.mkdirs()
            if (!mp3.renameTo(out)) mp3.copyTo(out, overwrite = true)
            progress(1.0, "ace_mixing")
        } finally {
            work.deleteRecursively()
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
        while (!p.waitFor(500, TimeUnit.MILLISECONDS)) {
            if (cancelled()) {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
                throw RenderCancelled()
            }
            tick()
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
        private val DIT_STEP = Regex("Step (\\d+)/(\\d+)")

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
