package com.aimusicmaster.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Hands a lyrics draft from the AI assistant / lyrics writer to the studio ("Generate this song"). */
object DraftBus {
    private val _pending = MutableStateFlow<SongDraftDto?>(null)
    val pending: StateFlow<SongDraftDto?> = _pending

    fun send(draft: SongDraftDto) { _pending.value = draft }
    fun take(): SongDraftDto? = _pending.value.also { _pending.value = null }
    fun clear() { _pending.value = null }
}
