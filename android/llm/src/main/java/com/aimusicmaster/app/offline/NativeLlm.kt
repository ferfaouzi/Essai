package com.aimusicmaster.app.offline

/**
 * JNI bridge to llama.cpp (see src/main/cpp). Runs a GGUF language model fully on the phone's CPU:
 * no network access is involved at any point.
 */
object NativeLlm {
    @Volatile private var listener: ((String) -> Boolean)? = null
    @Volatile private var libLoaded = false

    fun loadLibrary(): Boolean {
        if (!libLoaded) libLoaded = try { System.loadLibrary("aimm_llm"); true } catch (e: UnsatisfiedLinkError) { false }
        return libLoaded
    }

    /** Loads the model. [offset] > 0 reads a GGUF embedded inside a larger file (the APK). Returns null or an error code. */
    fun load(nativeLibDir: String, path: String, offset: Long, nCtx: Int, nThreads: Int): String? =
        nativeLoad(nativeLibDir, path, offset, nCtx, nThreads)

    data class Result(val text: String, val error: String?, val tokens: Int)

    @Synchronized
    fun generate(
        prompt: String, grammar: String, maxTokens: Int, temperature: Float, topP: Float, topK: Int,
        repeatPenalty: Float, seed: Int, onPiece: (String) -> Boolean,
    ): Result {
        listener = onPiece
        try {
            val r = nativeGenerate(prompt, grammar, maxTokens, temperature, topP, topK, repeatPenalty, seed)
            return Result(r[0] ?: "", r[1], r[2]?.toIntOrNull() ?: 0)
        } finally {
            listener = null
        }
    }

    fun cancel() = nativeCancel()
    fun unload() = nativeUnload()
    fun systemInfo(): String = nativeSystemInfo()

    /** Called from native code for each generated piece of text. */
    @Suppress("unused")
    fun onPiece(piece: String): Boolean = listener?.invoke(piece) ?: true

    private external fun nativeLoad(libDir: String, path: String, offset: Long, nCtx: Int, nThreads: Int): String?
    private external fun nativeGenerate(
        prompt: String, grammar: String, maxTokens: Int, temp: Float, topP: Float, topK: Int, repeat: Float, seed: Int,
    ): Array<String?>
    private external fun nativeCancel()
    private external fun nativeUnload()
    private external fun nativeSystemInfo(): String
}
