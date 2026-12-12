package com.aimusicmaster.app.ui.music

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.MNote
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.music.core.Sequence

/**
 * State of the scale editor shared by its five tabs (kept while the app runs): the selected scale, the
 * creation being edited with its undo history, the piano-roll selection and clipboard, keyboard settings.
 * Every change autosaves the creation (the very first version stays available as the original).
 */
object MusicEditor {
    var ctx: Context? = null
        private set
    var scales by mutableStateOf<List<MusicScale>>(MusicScale.BUILT_IN)
    var scale by mutableStateOf(MusicScale.BUILT_IN[0])
    var seq by mutableStateOf(Sequence(name = "Mélodie 1", scale = MusicScale.BUILT_IN[0]))
        private set
    var selected by mutableStateOf<Set<String>>(emptySet())
    var clipboard by mutableStateOf<List<MNote>>(emptyList())
    var octave by mutableStateOf(4)
    var solfege by mutableStateOf(true)
    var instrument by mutableStateOf("PIANO")
    var recording by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    /** Grid of the piano roll in beats. */
    var grid by mutableStateOf(0.25f)
    var tab by mutableStateOf(0)
    /** The scale editor's edit panel is open (kept when switching tabs). */
    val scaleEditing = mutableStateOf(false)

    private val undo = ArrayDeque<Sequence>()
    private val redo = ArrayDeque<Sequence>()
    private var mergeKey: String? = null
    private var mergeAt = 0L
    private var saved = false

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        reloadScales()
        MusicStore.list(c).firstOrNull()?.let { open(it) }
    }

    fun reloadScales() { ctx?.let { scales = MusicStore.allScales(it) } }

    /** Applies an edit to the creation; repeated edits with the same [merge] key within 1.5 s make one undo step. */
    fun edit(merge: String? = null, f: (Sequence) -> Sequence) {
        val old = seq
        val n = f(old)
        if (n == old) return
        val now = System.currentTimeMillis()
        if (merge == null || merge != mergeKey || now - mergeAt > 1500) { undo.addLast(old); if (undo.size > 200) undo.removeFirst() }
        mergeKey = merge; mergeAt = now
        redo.clear()
        set(n)
    }

    private fun set(n: Sequence) {
        seq = n
        selected = selected.filter { id -> n.notes.any { it.id == id } }.toSet()
        canUndo = undo.isNotEmpty(); canRedo = redo.isNotEmpty()
        MusicPlayer.update(n)
        save()
    }

    fun undo() { val p = undo.removeLastOrNull() ?: return; redo.addLast(seq); mergeKey = null; set(p) }
    fun redo() { val p = redo.removeLastOrNull() ?: return; undo.addLast(seq); mergeKey = null; set(p) }

    private fun save() {
        val c = ctx ?: return
        if (seq.notes.isEmpty() && !saved) return          // an empty new creation is not listed yet
        try { MusicStore.save(c, seq); saved = true } catch (e: Exception) { message = "save_failed" }
    }

    fun open(s: Sequence) {
        MusicPlayer.stopLoop()
        undo.clear(); redo.clear(); mergeKey = null
        seq = s; scale = s.scale; instrument = s.instrument
        saved = true; selected = emptySet()
        canUndo = false; canRedo = false
    }

    fun newCreation(name: String) {
        open(Sequence(name = name, scale = scale, instrument = instrument))
        saved = false
    }

    /** Back to the first saved version of the creation (undoable). */
    fun restoreOriginal(): Boolean {
        val o = ctx?.let { MusicStore.original(it, seq.id) } ?: return false
        edit { o.copy(updatedAt = System.currentTimeMillis()) }
        scale = o.scale
        return true
    }

    fun selectScale(s: MusicScale) { scale = s }
}
