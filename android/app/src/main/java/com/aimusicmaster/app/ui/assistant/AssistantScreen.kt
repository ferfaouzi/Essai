package com.aimusicmaster.app.ui.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.DraftBus
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.data.localized
import com.aimusicmaster.app.ui.components.AnimatedWaves
import com.aimusicmaster.app.ui.components.CopyButton
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.components.uiLang
import com.aimusicmaster.app.ui.studio.LanguageSelector
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import com.aimusicmaster.app.util.Share
import kotlinx.coroutines.launch

class AssistantViewModel : ViewModel() {
    private val repo = App.instance.repo
    var request by mutableStateOf("")
    var language by mutableStateOf("tn")
    var loading by mutableStateOf(false)
        private set
    var result by mutableStateOf<SongDraftDto?>(null)
        private set
    var error by mutableStateOf<String?>(null)

    fun run(action: String = "assistant") {
        if (loading || request.isBlank()) return
        loading = true
        error = null
        viewModelScope.launch {
            val req = LyricsIn(action = action, idea = request.trim(), language = language,
                existingLyrics = if (action == "assistant") "" else result?.lyrics.orEmpty())
            val r = if (action == "assistant") repo.assistant(req) else repo.writeLyrics(req)
            r.onSuccess { result = it }.onFailure { error = (it as? ApiException)?.code ?: "unknown" }
            loading = false
        }
    }
}

@Composable
fun AssistantScreen(onGenerate: () -> Unit) {
    val vm: AssistantViewModel = viewModel()
    val catalog by App.instance.repo.catalog.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.assistant_title), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(stringResource(R.string.assistant_subtitle), color = TextDim)
            AnimatedWaves(active = vm.loading, height = 40.dp, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ErrorBanner(vm.error) { vm.error = null }
            PremiumCard {
                OutlinedTextField(vm.request, { vm.request = it.take(4000) }, label = { Text(stringResource(R.string.assistant_request)) },
                    placeholder = { Text(stringResource(R.string.assistant_example)) }, minLines = 4, modifier = Modifier.fillMaxWidth())
                LanguageSelector(catalog, vm.language) { vm.language = it }
                GoldButton(stringResource(R.string.create_prompt), enabled = vm.request.isNotBlank(), loading = vm.loading) { vm.run() }
                if (vm.loading) Text(stringResource(R.string.writing_in_progress), color = TextDim, style = MaterialTheme.typography.bodySmall)
                LiveAiText(vm.loading)
            }
            vm.result?.let { draft ->
                DraftResult(draft)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.run("rewrite") }, enabled = !vm.loading, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.improve_lyrics))
                    }
                    OutlinedButton(onClick = { vm.run("alternative") }, enabled = !vm.loading, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.alternative_version))
                    }
                }
                GoldButton(stringResource(R.string.generate_this_song)) {
                    DraftBus.send(draft)
                    onGenerate()
                }
            }
        }
    }
}

/** Lyrics + music style + generation prompt + production brief, each with its own COPY button. */
@Composable
fun DraftResult(draft: SongDraftDto) {
    val context = LocalContext.current
    val lang = uiLang()
    val catalog by App.instance.repo.catalog.collectAsState()
    PremiumCard {
        SectionTitle(draft.title)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CopyButton(stringResource(R.string.copy_lyrics), draft.lyrics, Modifier.weight(1f))
            OutlinedButton(onClick = { Share.shareText(context, draft.title + "\n\n" + draft.lyrics) }) { Text(stringResource(R.string.share)) }
        }
        SelectionContainer { Text(draft.lyrics, style = MaterialTheme.typography.bodyLarge) }
        if (draft.rhymeScheme.isNotBlank()) Text(stringResource(R.string.rhyme_scheme) + ": " + draft.rhymeScheme, color = TextDim, style = MaterialTheme.typography.bodySmall)
        if (draft.pronunciationNotes.isNotBlank()) Text(stringResource(R.string.pronunciation) + ": " + draft.pronunciationNotes, color = TextDim, style = MaterialTheme.typography.bodySmall)
    }
    PremiumCard {
        SectionTitle(stringResource(R.string.music_style))
        SelectionContainer { Text(draft.musicStyle) }
        CopyButton(stringResource(R.string.copy_style), draft.musicStyle, Modifier.fillMaxWidth())
    }
    PremiumCard {
        SectionTitle(stringResource(R.string.generation_prompt))
        SelectionContainer { Text(draft.generationPrompt, style = MaterialTheme.typography.bodyMedium) }
        CopyButton(stringResource(R.string.copy_prompt), draft.generationPrompt, Modifier.fillMaxWidth())
    }
    PremiumCard {
        SectionTitle(stringResource(R.string.production_brief))
        val instrumentNames = draft.instruments.joinToString(", ") { id ->
            catalog?.instruments?.firstOrNull { it.id == id }?.names?.localized(lang, id) ?: id
        }
        BriefLine(stringResource(R.string.rhythm), draft.rhythmInstructions)
        BriefLine(stringResource(R.string.instruments), instrumentNames)
        BriefLine(stringResource(R.string.vocal_direction), draft.vocalDirection)
        BriefLine(stringResource(R.string.production), draft.productionNotes)
    }
}

@Composable
private fun BriefLine(label: String, value: String) {
    if (value.isBlank()) return
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = Gold)
        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** Offline edition: shows the lyrics while the on-device AI writes them, token by token. */
@Composable
fun LiveAiText(loading: Boolean) {
    val active by com.aimusicmaster.app.local.offline.LiveWriting.active.collectAsState()
    val text by com.aimusicmaster.app.local.offline.LiveWriting.text.collectAsState()
    if (loading && active && text.isNotBlank()) {
        Text(stringResource(R.string.offline_ai_writing), color = Gold, style = MaterialTheme.typography.bodySmall)
        Text(text.takeLast(1200), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("live_ai_text"))
    }
}
