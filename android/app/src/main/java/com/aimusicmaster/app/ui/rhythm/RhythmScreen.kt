package com.aimusicmaster.app.ui.rhythm

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.RhythmIn
import com.aimusicmaster.app.ui.GenerationTracker
import com.aimusicmaster.app.ui.components.AnimatedWaves
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.JobCards
import com.aimusicmaster.app.ui.components.LabeledSlider
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.components.Selector
import com.aimusicmaster.app.ui.studio.DurationControl
import com.aimusicmaster.app.ui.studio.InstrumentPicker
import com.aimusicmaster.app.ui.studio.StylePicker
import com.aimusicmaster.app.ui.studio.rememberNotificationPermission
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim

private data class Preset(val label: String, val styles: Set<String>, val instruments: Set<String>, val bpm: Int)

private val PRESETS = listOf(
    Preset("Mezoued + Rai + Sax", setOf("mezoued", "rai"), setOf("saxophone"), 108),
    Preset("Rkrouki + Gasba + E-Bass", setOf("rkrouki", "gasba"), setOf("electronic_bass"), 128),
    Preset("Rai + Chaabi (DZ/MA)", setOf("rai", "moroccan_chaabi", "algerian_chaabi"), emptySet(), 118),
    Preset("Arabic Pop + Orchestra", setOf("egyptian_pop"), setOf("orchestra", "modern_drums"), 104),
    Preset("Stambali + Techno", setOf("stambali", "techno"), setOf("gumbri"), 124),
    Preset("Gnawa + Afrobeat", setOf("gnawa", "afrobeat"), setOf("gumbri"), 110),
    Preset("Tunisian Rap", setOf("tunisian_rap"), setOf("808", "darbouka"), 90),
)

class RhythmViewModel : ViewModel() {
    var styles by mutableStateOf(setOf("mezoued"))
    var instruments by mutableStateOf(setOf<String>())
    var bpm by mutableStateOf(110)
    var groove by mutableStateOf("")
    var duration by mutableStateOf(60)
    var intensity by mutableStateOf(70)
    var key by mutableStateOf("auto")
    var notes by mutableStateOf("")

    fun toggleStyle(id: String) {
        styles = if (id in styles) styles - id else if (styles.size < 4) styles + id else styles
    }

    fun toggleInstrument(id: String) {
        instruments = if (id in instruments) instruments - id else if (instruments.size < 10) instruments + id else instruments
    }

    fun request() = RhythmIn(styles.toList(), instruments.toList(), bpm, groove.trim(), duration, intensity, key, notes.trim())
}

@Composable
fun RhythmScreen(tracker: GenerationTracker, onOpenSong: (String) -> Unit) {
    val vm: RhythmViewModel = viewModel()
    val repo = App.instance.repo
    val catalog by repo.catalog.collectAsState()
    val jobs by tracker.jobs.collectAsState()
    val error by tracker.error.collectAsState()
    val askNotifications = rememberNotificationPermission()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.rhythm_title), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(stringResource(R.string.rhythm_subtitle), color = TextDim)
            AnimatedWaves(active = jobs.any { it.job.isActive && it.job.kind == "rhythm" }, height = 40.dp, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ErrorBanner(error) { tracker.clearError() }
            JobCards(jobs.filter { it.job.kind == "rhythm" }, tracker::cancel, tracker::dismiss, onOpenSong)

            SectionTitle(stringResource(R.string.fusion_presets))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PRESETS.forEach { p ->
                    AssistChip(onClick = {
                        vm.styles = p.styles; vm.instruments = p.instruments; vm.bpm = p.bpm
                    }, label = { Text(p.label) })
                }
            }
            PremiumCard {
                SectionTitle(stringResource(R.string.styles_mix))
                StylePicker(catalog, vm.styles, vm::toggleStyle)
            }
            PremiumCard {
                SectionTitle(stringResource(R.string.instruments))
                InstrumentPicker(catalog, vm.instruments, vm::toggleInstrument)
            }
            PremiumCard {
                LabeledSlider(stringResource(R.string.bpm), vm.bpm.toFloat(), 60f..200f, "${vm.bpm} BPM", { vm.bpm = it.toInt() }, steps = 139)
                OutlinedTextField(vm.groove, { vm.groove = it.take(120) }, label = { Text(stringResource(R.string.groove)) },
                    placeholder = { Text(stringResource(R.string.groove_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LabeledSlider(stringResource(R.string.music_intensity), vm.intensity.toFloat(), 0f..100f, "${vm.intensity}%", { vm.intensity = it.toInt() })
                DurationControl(vm.duration, { vm.duration = it }, min = 15, max = 240)
                Selector(stringResource(R.string.music_key), (catalog?.keys ?: listOf("auto")).map { it to if (it == "auto") stringResource(R.string.auto) else it },
                    vm.key, { vm.key = it })
                OutlinedTextField(vm.notes, { vm.notes = it.take(500) }, label = { Text(stringResource(R.string.notes)) },
                    placeholder = { Text(stringResource(R.string.rhythm_notes_hint)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            }
            GoldButton(stringResource(R.string.generate_rhythm), enabled = vm.styles.isNotEmpty()) {
                askNotifications()
                val req = vm.request()
                val title = vm.styles.joinToString(" + ") { id -> catalog?.styles?.firstOrNull { it.id == id }?.names?.get("en") ?: id } + " ${vm.bpm} BPM"
                tracker.launch(title) { repo.rhythm(req) }
            }
        }
    }
}
