package com.aimusicmaster.app.flavor

import android.app.ActivityManager
import android.content.Context
import com.aimusicmaster.app.local.offline.LocalLlm
import com.aimusicmaster.app.offline.NativeLlm
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Qwen3-1.7B (Q4_K_M GGUF, Apache 2.0) shipped inside the APK as lib/<abi>/libaimm_model.so: Android extracts it to
 * the app's native library folder at install, so it is on the phone from the first launch, with no download.
 * The model is memory-mapped on first use and released after a few idle minutes to give the RAM back.
 */
class BundledLlm(private val context: Context) : LocalLlm {
    override val modelName = "Qwen3 1.7B"
    private val lock = Any()
    private var loaded = false
    private var loadError: String? = null
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "llm-idle").apply { isDaemon = true } }
    private var idle: ScheduledFuture<*>? = null

    val modelFile: File get() = File(context.applicationInfo.nativeLibraryDir, MODEL_FILE)

    override fun unavailableReason(): String? {
        if (!NativeLlm.loadLibrary()) return "native_missing"
        val f = modelFile
        if (!f.exists() || f.length() < 100L * 1024 * 1024) return "model_missing"
        val mi = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        if (mi.totalMem < MIN_RAM) return "not_enough_ram"
        return loadError
    }

    private fun ensureLoaded() {
        if (loaded) return
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = if (cores >= 8) 4 else if (cores >= 4) cores - 2 else 1
        val err = NativeLlm.load(context.applicationInfo.nativeLibraryDir, modelFile.absolutePath, 0, N_CTX, threads.coerceAtLeast(1))
        if (err != null) {
            loadError = err
            throw IllegalStateException(err)
        }
        loaded = true
    }

    override fun complete(prompt: String, grammar: String, maxTokens: Int, temperature: Float, seed: Int, onText: (String) -> Unit): String =
        synchronized(lock) {
            idle?.cancel(false)
            try {
                ensureLoaded()
                val sb = StringBuilder()
                val r = NativeLlm.generate(prompt, grammar, maxTokens, temperature, 0.92f, 40, 1.1f, seed) { piece ->
                    sb.append(piece)
                    onText(sb.toString())
                    true
                }
                when (r.error) {
                    null -> r.text
                    "cancelled" -> throw java.util.concurrent.CancellationException("cancelled")
                    else -> throw IllegalStateException(r.error)
                }
            } finally {
                idle = timer.schedule(Runnable { release() }, IDLE_MINUTES, TimeUnit.MINUTES)
            }
        }

    override fun cancel() = NativeLlm.cancel()

    override fun release() {
        synchronized(lock) {
            if (loaded) {
                NativeLlm.unload()
                loaded = false
            }
        }
    }

    companion object {
        const val MODEL_FILE = "libaimm_model.so"
        const val N_CTX = 3072
        const val IDLE_MINUTES = 3L
        /** Model (1.1 GB, mapped) + context (~0.4 GB): below ~2.8 GB of RAM the phone would kill other apps or us. */
        const val MIN_RAM = 2_800L * 1024 * 1024
    }
}
