package com.aimusicmaster.app.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.CatalogDto
import com.aimusicmaster.app.data.localized
import com.aimusicmaster.app.ui.components.ChipGroup
import com.aimusicmaster.app.ui.components.LabeledSlider
import com.aimusicmaster.app.ui.components.REGIONS
import com.aimusicmaster.app.ui.components.Selector
import com.aimusicmaster.app.ui.components.VOCAL_IDS
import com.aimusicmaster.app.ui.components.moodLabel
import com.aimusicmaster.app.ui.components.regionLabel
import com.aimusicmaster.app.ui.components.uiLang
import com.aimusicmaster.app.ui.components.vocalLabel
import com.aimusicmaster.app.ui.theme.TextDim

@Composable
fun StylePicker(catalog: CatalogDto?, selected: Set<String>, onToggle: (String) -> Unit) {
    val lang = uiLang()
    if (catalog == null) {
        Text(stringResource(R.string.loading_catalog), color = TextDim)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        REGIONS.forEach { region ->
            val styles = catalog.styles.filter { it.region == region }
            if (styles.isNotEmpty()) {
                Text(regionLabel(region), style = MaterialTheme.typography.labelLarge, color = TextDim)
                ChipGroup(styles.map { it.id to it.names.localized(lang, it.id) }, selected, onToggle)
            }
        }
        if (selected.size > 1) Text(stringResource(R.string.fusion_hint), style = MaterialTheme.typography.bodySmall, color = TextDim)
    }
}

@Composable
fun InstrumentPicker(catalog: CatalogDto?, selected: Set<String>, onToggle: (String) -> Unit) {
    val lang = uiLang()
    catalog ?: return
    ChipGroup(catalog.instruments.map { it.id to it.names.localized(lang, it.id) }, selected, onToggle)
}

@Composable
fun LanguageSelector(catalog: CatalogDto?, selected: String, onSelect: (String) -> Unit) {
    val lang = uiLang()
    val options = catalog?.languages?.map { it.id to it.names.localized(lang, it.id) } ?: listOf("tn" to "Tounsi")
    Selector(stringResource(R.string.song_language), options, selected, onSelect)
}

@Composable
fun VocalSelector(selected: String, onSelect: (String) -> Unit, includeNone: Boolean = false) {
    val ids = if (includeNone) VOCAL_IDS else VOCAL_IDS.filter { it != "none" }
    Selector(stringResource(R.string.vocals), ids.map { it to vocalLabel(it) }, selected, onSelect)
}

@Composable
fun MoodSelector(catalog: CatalogDto?, selected: String, onSelect: (String) -> Unit) {
    val moods = listOf("") + (catalog?.moods ?: emptyList())
    Selector(stringResource(R.string.mood), moods.map { it to moodLabel(it) }, selected, onSelect)
}

@Composable
fun BpmControl(auto: Boolean, bpm: Int, onAuto: (Boolean) -> Unit, onBpm: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.bpm_auto), modifier = Modifier.weight(1f))
        Switch(checked = auto, onCheckedChange = onAuto)
    }
    if (!auto) {
        LabeledSlider(stringResource(R.string.bpm), bpm.toFloat(), 60f..200f, "$bpm BPM", { onBpm(it.toInt()) }, steps = 139)
    }
}

@Composable
fun DurationControl(seconds: Int, onChange: (Int) -> Unit, min: Int = 30, max: Int = 480) {
    LabeledSlider(stringResource(R.string.duration), seconds.toFloat(), min.toFloat()..max.toFloat(),
        "%d:%02d".format(seconds / 60, seconds % 60), { onChange((it / 5).toInt() * 5) })
}

/** All professional controls (Advanced mode). */
@Composable
fun AdvancedControls(vm: StudioViewModel, catalog: CatalogDto?) {
    val f = vm.form
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BpmControl(f.bpmAuto, f.bpm, { a -> vm.update { it.copy(bpmAuto = a) } }, { b -> vm.update { it.copy(bpm = b) } })
        OutlinedTextField(f.groove, { g -> vm.update { it.copy(groove = g.take(120)) } }, label = { Text(stringResource(R.string.groove)) },
            placeholder = { Text(stringResource(R.string.groove_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Selector(stringResource(R.string.music_key), (catalog?.keys ?: listOf("auto")).map { it to if (it == "auto") stringResource(R.string.auto) else it },
            f.key, { k -> vm.update { it.copy(key = k) } })
        MoodSelector(catalog, f.mood) { m -> vm.update { it.copy(mood = m) } }
        OutlinedTextField(f.vocalEmotion, { e -> vm.update { it.copy(vocalEmotion = e.take(80)) } }, label = { Text(stringResource(R.string.vocal_emotion)) },
            placeholder = { Text(stringResource(R.string.vocal_emotion_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LabeledSlider(stringResource(R.string.vocal_intensity), f.vocalIntensity.toFloat(), 0f..100f, "${f.vocalIntensity}%", { v -> vm.update { it.copy(vocalIntensity = v.toInt()) } })
        LabeledSlider(stringResource(R.string.music_intensity), f.musicIntensity.toFloat(), 0f..100f, "${f.musicIntensity}%", { v -> vm.update { it.copy(musicIntensity = v.toInt()) } })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.harmonies), modifier = Modifier.weight(1f))
            Switch(checked = f.harmonies, onCheckedChange = { h -> vm.update { it.copy(harmonies = h) } })
        }
        DurationControl(f.durationSeconds, { d -> vm.update { it.copy(durationSeconds = d) } })
        LabeledSlider(stringResource(R.string.intro_length), f.introSeconds.toFloat(), 0f..30f, "${f.introSeconds} s", { v -> vm.update { it.copy(introSeconds = v.toInt()) } })
        LabeledSlider(stringResource(R.string.outro_length), f.outroSeconds.toFloat(), 0f..30f, "${f.outroSeconds} s", { v -> vm.update { it.copy(outroSeconds = v.toInt()) } })
        LabeledSlider(stringResource(R.string.chorus_repeats), f.chorusRepeats.toFloat(), 1f..4f, "×${f.chorusRepeats}", { v -> vm.update { it.copy(chorusRepeats = v.toInt()) } }, steps = 2)
        LabeledSlider(stringResource(R.string.instrumental_breaks), f.instrumentalBreaks.toFloat(), 0f..3f, "${f.instrumentalBreaks}", { v -> vm.update { it.copy(instrumentalBreaks = v.toInt()) } }, steps = 2)
        OutlinedTextField(f.arrangement, { a -> vm.update { it.copy(arrangement = a.take(300)) } }, label = { Text(stringResource(R.string.arrangement)) },
            placeholder = { Text(stringResource(R.string.arrangement_hint)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Selector(stringResource(R.string.audio_quality), listOf("high" to stringResource(R.string.quality_high), "standard" to stringResource(R.string.quality_standard)),
            f.quality, { q -> vm.update { it.copy(quality = q) } })
    }
}
