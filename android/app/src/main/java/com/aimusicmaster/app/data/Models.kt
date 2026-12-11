package com.aimusicmaster.app.data

import kotlinx.serialization.Serializable

// JSON uses snake_case on the wire; the Json instance in Network.kt applies JsonNamingStrategy.SnakeCase.

@Serializable
data class UserDto(
    val id: Int,
    val email: String,
    val displayName: String = "",
    val uiLanguage: String = "ar",
)

@Serializable
data class TokenOut(val token: String, val user: UserDto)

@Serializable
data class RegisterIn(
    val email: String,
    val password: String,
    val displayName: String = "",
    val uiLanguage: String = "ar",
)

@Serializable
data class LoginIn(val email: String, val password: String)

@Serializable
data class MusicSettingsDto(
    val styles: List<String> = emptyList(),
    val customStyle: String = "",
    val instruments: List<String> = emptyList(),
    val bpm: Int? = null,
    val groove: String = "",
    val vocals: String = "male",
    val vocalEmotion: String = "",
    val vocalIntensity: Int = 60,
    val musicIntensity: Int = 60,
    val harmonies: Boolean = false,
    val durationSeconds: Int = 150,
    val introSeconds: Int = 8,
    val outroSeconds: Int = 8,
    val chorusRepeats: Int = 2,
    val instrumentalBreaks: Int = 0,
    val key: String = "auto",
    val mood: String = "",
    val arrangement: String = "",
    val quality: String = "high",
)

@Serializable
data class JobDto(
    val id: String,
    val kind: String,
    val status: String,
    val stage: String,
    val progress: Double = 0.0,
    val error: String? = null,
    val songId: String? = null,
    val createdAt: String = "",
    val updatedAt: String? = null,
    /** Epoch ms when the work started (offline edition). */
    val startedAt: Long? = null,
    /** Seconds left when the engine can estimate them (offline edition). */
    val etaSeconds: Int? = null,
) {
    val isActive: Boolean get() = status == "queued" || status == "running"
}

@Serializable
data class SongDto(
    val id: String,
    val parentId: String? = null,
    val title: String,
    val lyrics: String = "",
    val style: String = "",
    val generationPrompt: String = "",
    val language: String = "",
    val instrumental: Boolean = false,
    val durationMs: Long = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val bitrate: Int = 0,
    val waveform: List<Float> = emptyList(),
    val provider: String = "",
    val favorite: Boolean = false,
    val createdAt: String = "",
    val audioUrl: String,
    val coverUrl: String,
    /** Offline edition only: voice reading the lyrics, or "!reason" when the phone had none. */
    val voice: String = "",
    /** Where it was made: studio | rhythm | singer | remix | restored. */
    val source: String = "",
)

@Serializable
data class StyleDto(
    val id: String,
    val region: String,
    val names: Map<String, String>,
    val bpm: List<Int> = listOf(90, 120),
    val descriptor: String = "",
)

@Serializable
data class NamedDto(val id: String, val names: Map<String, String>)

@Serializable
data class CatalogDto(
    val styles: List<StyleDto> = emptyList(),
    val instruments: List<NamedDto> = emptyList(),
    val languages: List<NamedDto> = emptyList(),
    val songTypes: List<String> = emptyList(),
    val moods: List<String> = emptyList(),
    val keys: List<String> = emptyList(),
    val vocals: List<String> = emptyList(),
)

@Serializable
data class LyricsIn(
    val action: String = "write",
    val idea: String,
    val language: String = "tn",
    val songType: String = "complete",
    val mood: String = "",
    val names: List<String> = emptyList(),
    val existingLyrics: String = "",
    val settings: MusicSettingsDto? = null,
)

@Serializable
data class SuggestedSettingsDto(
    val styles: List<String> = emptyList(),
    val instruments: List<String> = emptyList(),
    val bpm: Int = 100,
    val vocals: String = "male",
    val vocalEmotion: String = "",
    val key: String = "auto",
    val mood: String = "",
    val musicIntensity: Int = 60,
    val vocalIntensity: Int = 60,
)

@Serializable
data class SongDraftDto(
    val id: String = "",
    val title: String,
    val language: String = "",
    val lyrics: String,
    val musicStyle: String = "",
    val rhythmInstructions: String = "",
    val instruments: List<String> = emptyList(),
    val vocalDirection: String = "",
    val productionNotes: String = "",
    val generationPrompt: String = "",
    val rhymeScheme: String = "",
    val pronunciationNotes: String = "",
    val suggestedSettings: SuggestedSettingsDto = SuggestedSettingsDto(),
)

@Serializable
data class GenerateIn(
    val mode: String,
    val title: String = "",
    val description: String = "",
    val lyrics: String = "",
    val language: String = "tn",
    val instrumental: Boolean = false,
    val settings: MusicSettingsDto = MusicSettingsDto(),
    val seed: Int? = null,
)

@Serializable
data class ExtendIn(val extraSeconds: Int = 60, val extraLyrics: String = "")

@Serializable
data class RhythmIn(
    val styles: List<String>,
    val instruments: List<String> = emptyList(),
    val bpm: Int = 110,
    val groove: String = "",
    val durationSeconds: Int = 60,
    val intensity: Int = 70,
    val key: String = "auto",
    val notes: String = "",
)

@Serializable
data class SongPatch(val title: String? = null, val favorite: Boolean? = null)

@Serializable
data class CrashIn(
    val appVersion: String,
    val device: String,
    val androidSdk: Int,
    val stacktrace: String,
    val occurredAtMs: Long,
)

@Serializable
data class HealthDto(
    val status: String = "",
    val musicProvider: String = "",
    val lyricsEngineConfigured: Boolean = false,
    val musicEngineConfigured: Boolean = false,
)

@Serializable
data class ErrorBody(val detail: kotlinx.serialization.json.JsonElement? = null)
