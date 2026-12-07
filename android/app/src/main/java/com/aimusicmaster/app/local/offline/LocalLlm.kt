package com.aimusicmaster.app.local.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A language model that runs on the phone (implemented by the offline edition with llama.cpp). */
interface LocalLlm {
    /** Display name, e.g. "Qwen3 1.7B". */
    val modelName: String

    /** null when the model can run here, otherwise a reason code (model_missing, not_enough_ram, load_failed...). */
    fun unavailableReason(): String?

    /** Blocking generation constrained by a GBNF grammar. [onText] gets the whole text so far. Throws on failure. */
    fun complete(prompt: String, grammar: String, maxTokens: Int, temperature: Float, seed: Int, onText: (String) -> Unit): String

    fun cancel()

    /** Frees the model's memory (it is loaded again on next use). */
    fun release()
}

/** Text the local AI is writing right now, shown live in the Assistant screen. */
object LiveWriting {
    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active

    fun start() { _text.value = ""; _active.value = true }
    fun update(t: String) { _text.value = t }
    fun stop() { _active.value = false }
}
