package com.aimusicmaster.app.ui.studio

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.DraftBus
import com.aimusicmaster.app.ui.GenerationTracker
import com.aimusicmaster.app.ui.assistant.DraftResult
import com.aimusicmaster.app.ui.components.AnimatedWaves
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.JobCards
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.components.Selector
import com.aimusicmaster.app.ui.components.songTypeLabel
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.TextDim

@Composable
fun rememberNotificationPermission(): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
fun StudioScreen(tracker: GenerationTracker, onOpenSong: (String) -> Unit) {
    val vm: StudioViewModel = viewModel()
    val catalog by App.instance.repo.catalog.collectAsState()
    val jobs by tracker.jobs.collectAsState()
    val trackerError by tracker.error.collectAsState()
    val pendingDraft by DraftBus.pending.collectAsState()
    val askNotifications = rememberNotificationPermission()
    val f = vm.form

    LaunchedEffect(pendingDraft) {
        DraftBus.take()?.let { vm.applyDraft(it) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        // ---------- hero ----------
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(stringResource(R.string.studio_subtitle), color = TextDim)
            AnimatedWaves(active = jobs.any { it.job.isActive }, height = 48.dp, modifier = Modifier.padding(top = 12.dp))
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ErrorBanner(trackerError) { tracker.clearError() }
            ErrorBanner(vm.error) { vm.error = null }
            JobCards(jobs, onCancel = tracker::cancel, onDismiss = tracker::dismiss, onOpenSong = onOpenSong)

            // ---------- modes ----------
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioMode.entries.forEach { m ->
                    FilterChip(
                        selected = vm.mode == m, onClick = { vm.mode = m },
                        label = { Text(stringResource(modeLabel(m))) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black),
                    )
                }
            }
            Text(stringResource(modeHelp(vm.mode)), style = MaterialTheme.typography.bodySmall, color = TextDim)

            when (vm.mode) {
                StudioMode.SIMPLE -> PremiumCard {
                    OutlinedTextField(f.description, { d -> vm.update { it.copy(description = d.take(3000)) } },
                        label = { Text(stringResource(R.string.song_idea)) }, placeholder = { Text(stringResource(R.string.song_idea_hint)) },
                        minLines = 4, modifier = Modifier.fillMaxWidth())
                    LanguageSelector(catalog, f.language) { l -> vm.update { it.copy(language = l) } }
                    InstrumentalSwitch(f.instrumental) { i -> vm.update { it.copy(instrumental = i) } }
                    if (!f.instrumental) VocalSelector(f.vocals, { v -> vm.update { it.copy(vocals = v) } })
                    DurationControl(f.durationSeconds, { d -> vm.update { it.copy(durationSeconds = d) } })
                }

                StudioMode.CUSTOM -> {
                    PremiumCard {
                        OutlinedTextField(f.title, { t -> vm.update { it.copy(title = t.take(200)) } }, label = { Text(stringResource(R.string.title)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        InstrumentalSwitch(f.instrumental) { i -> vm.update { it.copy(instrumental = i) } }
                        if (!f.instrumental) {
                            LyricsEditor(vm)
                            VocalSelector(f.vocals, { v -> vm.update { it.copy(vocals = v) } })
                        }
                        LanguageSelector(catalog, f.language) { l -> vm.update { it.copy(language = l) } }
                        OutlinedTextField(f.customStyle, { s -> vm.update { it.copy(customStyle = s.take(400)) } },
                            label = { Text(stringResource(R.string.music_style)) }, placeholder = { Text(stringResource(R.string.music_style_hint)) },
                            minLines = 2, modifier = Modifier.fillMaxWidth())
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.styles))
                        StylePicker(catalog, f.styles, vm::toggleStyle)
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.instruments))
                        InstrumentPicker(catalog, f.instruments, vm::toggleInstrument)
                        DurationControl(f.durationSeconds, { d -> vm.update { it.copy(durationSeconds = d) } })
                    }
                }

                StudioMode.LYRICS -> {
                    PremiumCard {
                        SectionTitle(stringResource(R.string.ai_songwriter))
                        OutlinedTextField(f.idea, { d -> vm.update { it.copy(idea = d.take(4000)) } },
                            label = { Text(stringResource(R.string.song_idea)) }, placeholder = { Text(stringResource(R.string.lyrics_idea_hint)) },
                            minLines = 3, modifier = Modifier.fillMaxWidth())
                        LanguageSelector(catalog, f.language) { l -> vm.update { it.copy(language = l) } }
                        Selector(stringResource(R.string.song_type), (catalog?.songTypes ?: listOf("complete")).map { it to songTypeLabel(it) },
                            f.songType, { t -> vm.update { it.copy(songType = t) } })
                        MoodSelector(catalog, f.mood) { m -> vm.update { it.copy(mood = m) } }
                        OutlinedTextField(f.names, { n -> vm.update { it.copy(names = n.take(300)) } },
                            label = { Text(stringResource(R.string.names_to_include)) }, placeholder = { Text(stringResource(R.string.names_hint)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        GoldButton(stringResource(R.string.write_lyrics), enabled = f.idea.isNotBlank(), loading = vm.writing) { vm.writeLyrics("write") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { vm.writeLyrics("rewrite") }, enabled = f.lyrics.isNotBlank() && !vm.writing,
                                modifier = Modifier.weight(1f)) { Text(stringResource(R.string.improve_lyrics)) }
                            OutlinedButton(onClick = { vm.writeLyrics("alternative") }, enabled = f.lyrics.isNotBlank() && !vm.writing,
                                modifier = Modifier.weight(1f)) { Text(stringResource(R.string.alternative_version)) }
                        }
                        if (vm.writing) Text(stringResource(R.string.writing_in_progress), color = TextDim, style = MaterialTheme.typography.bodySmall)
                    }
                    PremiumCard {
                        LyricsEditor(vm)
                    }
                    vm.draft?.let { DraftResult(it) }
                }

                StudioMode.INSTRUMENTAL -> {
                    PremiumCard {
                        OutlinedTextField(f.title, { t -> vm.update { it.copy(title = t.take(200)) } }, label = { Text(stringResource(R.string.title)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(f.description, { d -> vm.update { it.copy(description = d.take(3000)) } },
                            label = { Text(stringResource(R.string.instrumental_idea)) }, placeholder = { Text(stringResource(R.string.instrumental_idea_hint)) },
                            minLines = 2, modifier = Modifier.fillMaxWidth())
                        BpmControl(f.bpmAuto, f.bpm, { a -> vm.update { it.copy(bpmAuto = a) } }, { b -> vm.update { it.copy(bpm = b) } })
                        MoodSelector(catalog, f.mood) { m -> vm.update { it.copy(mood = m) } }
                        DurationControl(f.durationSeconds, { d -> vm.update { it.copy(durationSeconds = d) } })
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.styles))
                        StylePicker(catalog, f.styles, vm::toggleStyle)
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.instruments))
                        InstrumentPicker(catalog, f.instruments, vm::toggleInstrument)
                    }
                }

                StudioMode.ADVANCED -> {
                    PremiumCard {
                        OutlinedTextField(f.title, { t -> vm.update { it.copy(title = t.take(200)) } }, label = { Text(stringResource(R.string.title)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(f.description, { d -> vm.update { it.copy(description = d.take(3000)) } },
                            label = { Text(stringResource(R.string.song_idea)) }, placeholder = { Text(stringResource(R.string.advanced_idea_hint)) },
                            minLines = 2, modifier = Modifier.fillMaxWidth())
                        InstrumentalSwitch(f.instrumental) { i -> vm.update { it.copy(instrumental = i) } }
                        if (!f.instrumental) {
                            LyricsEditor(vm)
                            VocalSelector(f.vocals, { v -> vm.update { it.copy(vocals = v) } })
                        }
                        LanguageSelector(catalog, f.language) { l -> vm.update { it.copy(language = l) } }
                        OutlinedTextField(f.customStyle, { s -> vm.update { it.copy(customStyle = s.take(400)) } },
                            label = { Text(stringResource(R.string.music_style)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.styles))
                        StylePicker(catalog, f.styles, vm::toggleStyle)
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.instruments))
                        InstrumentPicker(catalog, f.instruments, vm::toggleInstrument)
                    }
                    PremiumCard {
                        SectionTitle(stringResource(R.string.pro_controls))
                        AdvancedControls(vm, catalog)
                    }
                }
            }

            GoldButton(
                text = stringResource(if (vm.mode == StudioMode.LYRICS) R.string.generate_song_from_lyrics else R.string.generate),
                enabled = vm.canGenerate(),
            ) {
                askNotifications()
                vm.generate(tracker)
            }
            if (com.aimusicmaster.app.BuildConfig.OFFLINE) {
                val aceReady = androidx.compose.runtime.remember { com.aimusicmaster.app.local.offline.AceStep.get(App.instance).ready() }
                Text(stringResource(if (aceReady) R.string.studio_ace_note else R.string.offline_studio_note),
                    style = MaterialTheme.typography.bodySmall, color = Gold, modifier = Modifier.testTag("offline_studio_note"))
                if (!aceReady) Text(stringResource(R.string.studio_ace_missing), style = MaterialTheme.typography.bodySmall, color = TextDim)
            }
            Text(stringResource(if (App.instance.session.isLocal) R.string.background_note_local else R.string.background_note), style = MaterialTheme.typography.bodySmall, color = TextDim)
        }
    }
}

@Composable
private fun InstrumentalSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.instrumental_only), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LyricsEditor(vm: StudioViewModel) {
    OutlinedTextField(
        vm.form.lyrics, { l -> vm.update { it.copy(lyrics = l.take(8000)) } },
        label = { Text(stringResource(R.string.lyrics)) },
        placeholder = { Text(stringResource(R.string.lyrics_placeholder)) },
        minLines = 8, modifier = Modifier.fillMaxWidth(),
        supportingText = { Text("${vm.form.lyrics.length}/8000") },
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("[Intro]", "[Verse 1]", "[Pre-Chorus]", "[Chorus]", "[Verse 2]", "[Bridge]", "[Final Chorus]", "[Outro]").forEach { tag ->
            FilterChip(selected = false, onClick = {
                vm.update { it.copy(lyrics = (it.lyrics.trimEnd() + "\n\n" + tag + "\n").trimStart()) }
            }, label = { Text(tag, color = Purple) })
        }
    }
}

private fun modeLabel(m: StudioMode) = when (m) {
    StudioMode.SIMPLE -> R.string.mode_simple
    StudioMode.CUSTOM -> R.string.mode_custom
    StudioMode.LYRICS -> R.string.mode_lyrics
    StudioMode.INSTRUMENTAL -> R.string.mode_instrumental
    StudioMode.ADVANCED -> R.string.mode_advanced
}

private fun modeHelp(m: StudioMode) = when (m) {
    StudioMode.SIMPLE -> R.string.mode_simple_help
    StudioMode.CUSTOM -> R.string.mode_custom_help
    StudioMode.LYRICS -> R.string.mode_lyrics_help
    StudioMode.INSTRUMENTAL -> R.string.mode_instrumental_help
    StudioMode.ADVANCED -> R.string.mode_advanced_help
}
