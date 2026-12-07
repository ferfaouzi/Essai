package com.aimusicmaster.app.ui.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aimusicmaster.app.App
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.ui.GenerationTracker
import kotlinx.coroutines.launch

enum class StudioMode(val api: String) { SIMPLE("simple"), CUSTOM("custom"), LYRICS("lyrics"), INSTRUMENTAL("instrumental"), ADVANCED("advanced") }

data class StudioForm(
    val title: String = "",
    val description: String = "",
    val lyrics: String = "",
    val language: String = "tn",
    val instrumental: Boolean = false,
    val styles: Set<String> = emptySet(),
    val customStyle: String = "",
    val instruments: Set<String> = emptySet(),
    val bpmAuto: Boolean = true,
    val bpm: Int = 110,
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
    // lyrics writer
    val idea: String = "",
    val songType: String = "complete",
    val names: String = "",
) {
    fun settings(): MusicSettingsDto = MusicSettingsDto(
        styles = styles.toList(), customStyle = customStyle, instruments = instruments.toList(),
        bpm = if (bpmAuto) null else bpm, groove = groove, vocals = if (instrumental) "none" else vocals,
        vocalEmotion = vocalEmotion, vocalIntensity = vocalIntensity, musicIntensity = musicIntensity,
        harmonies = harmonies, durationSeconds = durationSeconds, introSeconds = introSeconds,
        outroSeconds = outroSeconds, chorusRepeats = chorusRepeats, instrumentalBreaks = instrumentalBreaks,
        key = key, mood = mood, arrangement = arrangement, quality = quality,
    )
}

class StudioViewModel : ViewModel() {
    private val repo = App.instance.repo
    var mode by mutableStateOf(StudioMode.SIMPLE)
    var form by mutableStateOf(StudioForm())
        private set
    var draft by mutableStateOf<SongDraftDto?>(null)
        private set
    var writing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun update(f: (StudioForm) -> StudioForm) { form = f(form) }

    fun toggleStyle(id: String) = update { if (id in it.styles) it.copy(styles = it.styles - id) else if (it.styles.size < 6) it.copy(styles = it.styles + id) else it }
    fun toggleInstrument(id: String) = update { if (id in it.instruments) it.copy(instruments = it.instruments - id) else if (it.instruments.size < 12) it.copy(instruments = it.instruments + id) else it }

    fun canGenerate(): Boolean = when (mode) {
        StudioMode.SIMPLE -> form.description.isNotBlank()
        StudioMode.CUSTOM, StudioMode.ADVANCED -> form.instrumental || form.lyrics.isNotBlank() || form.description.isNotBlank()
        StudioMode.INSTRUMENTAL -> form.styles.isNotEmpty() || form.customStyle.isNotBlank() || form.description.isNotBlank()
        StudioMode.LYRICS -> form.lyrics.isNotBlank()
    }

    fun generate(tracker: GenerationTracker) {
        val f = form
        val instrumental = mode == StudioMode.INSTRUMENTAL || f.instrumental
        val req = GenerateIn(
            mode = if (mode == StudioMode.LYRICS) "custom" else mode.api,
            title = f.title.trim(),
            description = f.description.trim(),
            lyrics = if (instrumental) "" else f.lyrics.trim(),
            language = f.language,
            instrumental = instrumental,
            settings = f.settings().copy(vocals = if (instrumental) "none" else f.vocals),
        )
        val title = f.title.ifBlank { f.description.take(40) }
        tracker.launch(title) { repo.generate(req) }
    }

    /** AI songwriter: write / rewrite / alternative version. */
    fun writeLyrics(action: String) {
        val f = form
        if (writing) return
        writing = true
        error = null
        viewModelScope.launch {
            val req = LyricsIn(
                action = action,
                idea = f.idea.ifBlank { f.title.ifBlank { f.description.ifBlank { "song" } } },
                language = f.language, songType = f.songType, mood = f.mood,
                names = f.names.split(',', '،').map { it.trim() }.filter { it.isNotEmpty() },
                existingLyrics = if (action == "write") "" else f.lyrics,
                settings = f.settings(),
            )
            repo.writeLyrics(req)
                .onSuccess { applyDraft(it, switchMode = false) }
                .onFailure { error = (it as? ApiException)?.code ?: "unknown" }
            writing = false
        }
    }

    fun applyDraft(d: SongDraftDto, switchMode: Boolean = true) {
        draft = d
        val s = d.suggestedSettings
        update {
            it.copy(
                title = d.title, lyrics = d.lyrics,
                styles = if (it.styles.isEmpty()) s.styles.toSet() else it.styles,
                instruments = if (it.instruments.isEmpty()) s.instruments.toSet() else it.instruments,
                bpmAuto = false, bpm = s.bpm.coerceIn(60, 200),
                vocals = if (s.vocals in listOf("male", "female", "duet", "group", "male_with_female_backing", "female_with_male_backing")) s.vocals else it.vocals,
                vocalEmotion = s.vocalEmotion, mood = s.mood.ifBlank { it.mood },
                key = s.key.ifBlank { "auto" },
                musicIntensity = s.musicIntensity.coerceIn(0, 100), vocalIntensity = s.vocalIntensity.coerceIn(0, 100),
                customStyle = d.musicStyle.take(400),
                language = d.language.ifBlank { it.language }.let { l -> if (l.length <= 3) l else it.language },
            )
        }
        if (switchMode) mode = StudioMode.CUSTOM
    }
}
