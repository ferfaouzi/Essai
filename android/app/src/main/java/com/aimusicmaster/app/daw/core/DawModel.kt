package com.aimusicmaster.app.daw.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * The multitrack studio's project, without Android. Everything is immutable: an edit builds a new project, so undo /
 * redo is a list of earlier projects and the audio thread always reads one consistent version.
 * Positions and lengths are in frames at [DawProject.sampleRate] (44.1 kHz stereo).
 */
const val SR = 44_100

fun newId(): String = UUID.randomUUID().toString().take(12)

/** One audio file of the project (imported, recorded, separated, processed): sources/<id>.wav, never modified. */
@Serializable
data class SourceInfo(
    val id: String,
    val name: String,
    val frames: Long,
    val kind: String = KIND_IMPORT,
    /** For a processed copy: the source it was made from (the original stays in the project). */
    val parent: String? = null,
) {
    companion object {
        const val KIND_IMPORT = "import"
        const val KIND_RECORD = "record"
        const val KIND_STEM = "stem"
        const val KIND_PROCESSED = "processed"
        const val KIND_BOUNCE = "bounce"
    }
}

/** One effect in a chain; parameters missing from [params] use the type's default. */
@Serializable
data class FxSlot(
    val id: String = newId(),
    val type: FxType,
    val enabled: Boolean = true,
    val params: Map<String, Float> = emptyMap(),
) {
    fun p(key: String): Float = params[key] ?: type.param(key).default
}

/** A region of a source placed on a track: plays source frames [offset, offset+length) from timeline frame [start]. */
@Serializable
data class Clip(
    val id: String = newId(),
    val sourceId: String,
    val start: Long,
    val offset: Long = 0,
    val length: Long,
    val gainDb: Float = 0f,
    val fadeIn: Long = 0,
    val fadeOut: Long = 0,
    val name: String = "",
) {
    val end: Long get() = start + length
}

@Serializable
data class Track(
    val id: String = newId(),
    val name: String,
    val color: Long,
    val volumeDb: Float = 0f,
    /** -1 (left) .. 1 (right). */
    val pan: Float = 0f,
    val mute: Boolean = false,
    val solo: Boolean = false,
    /** Recording goes to the armed track. */
    val armed: Boolean = false,
    val fx: List<FxSlot> = emptyList(),
    val clips: List<Clip> = emptyList(),
) {
    val end: Long get() = clips.maxOfOrNull { it.end } ?: 0L
}

@Serializable
data class DawProject(
    val id: String = newId(),
    val name: String,
    val sampleRate: Int = SR,
    val bpm: Float = 120f,
    val beatsPerBar: Int = 4,
    val tracks: List<Track> = emptyList(),
    val masterDb: Float = 0f,
    val masterFx: List<FxSlot> = emptyList(),
    val sources: Map<String, SourceInfo> = emptyMap(),
    /** Imported video (MP4) kept untouched in the project: exports can put the new mix back on its picture. */
    val videoFile: String? = null,
    val videoName: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val format: Int = 1,
) {
    /** End of the last clip (the song's length). */
    val length: Long get() = tracks.maxOfOrNull { it.end } ?: 0L

    fun track(id: String): Track? = tracks.firstOrNull { it.id == id }
    fun clip(id: String): Pair<Track, Clip>? {
        for (t in tracks) t.clips.firstOrNull { it.id == id }?.let { return t to it }
        return null
    }

    val framesPerBeat: Double get() = sampleRate * 60.0 / bpm
    val framesPerBar: Double get() = framesPerBeat * beatsPerBar

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
        fun fromJson(s: String): DawProject = JSON.decodeFromString(serializer(), s)

        /** Track colours (DAW-like, readable on the dark theme). */
        val COLORS = longArrayOf(
            0xFFE5484D, 0xFFF59E0B, 0xFFEAB308, 0xFF22C55E, 0xFF14B8A6, 0xFF3B82F6,
            0xFF8B5CF6, 0xFFEC4899, 0xFFA3E635, 0xFF06B6D4, 0xFFF97316, 0xFFD946EF,
        )
    }
}

/** Undo / redo: earlier and later versions of the project (cheap: the versions share unchanged parts). */
class History(private val max: Int = 200) {
    private val past = ArrayDeque<DawProject>()
    private val future = ArrayDeque<DawProject>()

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    /** Call before replacing [current] by an edited version. */
    fun push(current: DawProject) {
        past.addLast(current)
        if (past.size > max) past.removeFirst()
        future.clear()
    }

    fun undo(current: DawProject): DawProject? {
        val p = past.removeLastOrNull() ?: return null
        future.addLast(current)
        return p
    }

    fun redo(current: DawProject): DawProject? {
        val n = future.removeLastOrNull() ?: return null
        past.addLast(current)
        return n
    }

    fun clear() { past.clear(); future.clear() }
}
