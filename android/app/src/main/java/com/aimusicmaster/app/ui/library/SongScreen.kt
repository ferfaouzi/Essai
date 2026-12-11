package com.aimusicmaster.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aimusicmaster.app.App
import com.aimusicmaster.app.R
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.SongDto
import com.aimusicmaster.app.data.SongPatch
import com.aimusicmaster.app.player.PlayerConnection
import com.aimusicmaster.app.player.PlayerState
import com.aimusicmaster.app.ui.GenerationTracker
import com.aimusicmaster.app.ui.components.CopyButton
import com.aimusicmaster.app.ui.components.CoverImage
import com.aimusicmaster.app.ui.components.ErrorBanner
import com.aimusicmaster.app.ui.components.JobCards
import com.aimusicmaster.app.ui.components.LabeledSlider
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.components.Waveform
import com.aimusicmaster.app.ui.studio.rememberNotificationPermission
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.TextDim
import com.aimusicmaster.app.util.Share
import com.aimusicmaster.app.util.formatDuration
import com.aimusicmaster.app.work.DownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.ui.platform.LocalConfiguration
import com.aimusicmaster.app.library.SongLibrary
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongScreen(
    songId: String,
    player: PlayerConnection,
    playerState: PlayerState,
    tracker: GenerationTracker,
    onBack: () -> Unit,
    onOpenSong: (String) -> Unit,
) {
    val repo = App.instance.repo
    val context = LocalContext.current
    // Main dispatcher: navigation and the media controller must be called on the main thread.
    val scope = rememberCoroutineScope { Dispatchers.Main }
    val askNotifications = rememberNotificationPermission()
    val jobs by tracker.jobs.collectAsState()
    var song by remember(songId) { mutableStateOf<SongDto?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showExtend by remember { mutableStateOf(false) }
    var showMp3 by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val lang = LocalConfiguration.current.locales[0].language
    fun runExport(format: String, kbps: Int) {
        val id = song?.id ?: return
        exporting = true
        info = LibraryText.get(lang, "exporting")
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { SongLibrary.export(context, id, format, kbps) }
                info = LibraryText.get(lang, if (format == "txt") "exported_txt" else "exported_audio", name)
            } catch (e: Exception) {
                info = LibraryText.get(lang, "export_failed", e.message ?: e.javaClass.simpleName)
            }
            exporting = false
        }
    }

    LaunchedEffect(songId) {
        repo.song(songId).onSuccess { song = it }.onFailure { error = (it as? ApiException)?.code ?: "unknown" }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding()) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ErrorBanner(error) { error = null }
            info?.let { Text(it, color = Gold) }
            val s = song
            if (s == null && error == null) {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Gold) }
            }
            if (s != null) {
            val isCurrent = playerState.song?.id == s.id
            val progress = if (isCurrent && playerState.durationMs > 0) playerState.positionMs.toFloat() / playerState.durationMs else 0f

            CoverImage(s.coverUrl, Modifier.fillMaxWidth().aspectRatio(1f), corner = 24.dp)
            Text(s.title, style = MaterialTheme.typography.headlineMedium)
            Text(s.style, color = TextDim, style = MaterialTheme.typography.bodySmall)
            if (s.voice.startsWith("!")) {
                Text(stringResource(R.string.song_no_voice), color = Gold, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("song_no_voice"))
            } else if (s.voice.isNotEmpty()) {
                Text(stringResource(R.string.song_voice, java.util.Locale.forLanguageTag(s.voice).displayName),
                    color = TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("song_voice"))
            }

            Waveform(s.waveform, progress, onSeek = { f -> if (isCurrent) player.seekTo(f) else player.play(s) })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(formatDuration(if (isCurrent) playerState.positionMs else 0), color = TextDim)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    FilledIconButton(
                        onClick = { player.toggle(s) }, modifier = Modifier.size(68.dp), shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Gold, contentColor = Black),
                    ) {
                        if (isCurrent && playerState.isBuffering) CircularProgressIndicator(Modifier.size(28.dp), color = Black)
                        else Icon(if (isCurrent && playerState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            stringResource(if (isCurrent && playerState.isPlaying) R.string.pause else R.string.play), Modifier.size(40.dp))
                    }
                }
                Text(formatDuration(s.durationMs), color = TextDim)
            }
            if (isCurrent && playerState.error != null) Text(stringResource(R.string.err_playback), color = ErrorRed)

            JobCards(jobs.filter { it.job.isActive || it.job.songId != null }.take(3), tracker::cancel, tracker::dismiss, onOpenSong)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // new version / extension exist for Studio and Rhythm songs (Chant IA songs are edited in Chant IA)
                if (s.source.isEmpty() || s.source == "studio" || s.source == "rhythm") {
                    Action(Icons.Filled.Autorenew, stringResource(R.string.regenerate)) {
                        askNotifications()
                        tracker.launch(s.title + " (v2)") { repo.regenerate(s.id) }
                    }
                    Action(Icons.Filled.UnfoldMore, stringResource(R.string.extend)) { showExtend = true }
                }
                if (repo.isLocal) {
                    // real files made on the phone: MP3 at the chosen quality, WAV, lyrics as text
                    Action(Icons.Filled.Download, ltr("export_mp3")) { if (!exporting) showMp3 = true }
                    Action(Icons.Filled.Download, ltr("export_wav")) { if (!exporting) runExport("wav", 0) }
                    Action(Icons.Filled.Description, ltr("export_txt")) {
                        if (s.lyrics.isBlank()) info = LibraryText.get(lang, "no_lyrics") else if (!exporting) runExport("txt", 0)
                    }
                    Action(Icons.Filled.ContentCopy, ltr("duplicate")) {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { SongLibrary.duplicate(context, s.id, LibraryText.get(lang, "copy_suffix")) }
                                info = LibraryText.get(lang, "duplicated")
                            } catch (e: Exception) { error = e.message ?: "unknown" }
                        }
                    }
                } else {
                    Action(Icons.Filled.Download, stringResource(if (s.audioUrl.endsWith(".m4a")) R.string.download_m4a else R.string.download_mp3)) {
                        askNotifications()
                        DownloadWorker.enqueue(context, repo.audioUrl(s, "mp3"), s.title, "mp3")
                        info = context.getString(R.string.download_started)
                    }
                    Action(Icons.Filled.Download, stringResource(R.string.download_wav)) {
                        askNotifications()
                        DownloadWorker.enqueue(context, repo.audioUrl(s, "wav"), s.title, "wav")
                        info = context.getString(R.string.download_started)
                    }
                }
                Action(Icons.Filled.Share, stringResource(if (sharing) R.string.preparing else R.string.share)) {
                    if (!sharing) {
                        sharing = true
                        scope.launch {
                            if (!Share.shareSong(context, repo.audioUrl(s), s.title)) error = "network"
                            sharing = false
                        }
                    }
                }
                Action(if (s.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, stringResource(R.string.favorite)) {
                    scope.launch { repo.patchSong(s.id, SongPatch(favorite = !s.favorite)).onSuccess { song = it } }
                }
                Action(Icons.Filled.Edit, stringResource(R.string.rename)) { showRename = true }
                Action(Icons.Filled.Delete, stringResource(R.string.delete), ErrorRed) { showDelete = true }
            }

            if (s.lyrics.isNotBlank()) {
                PremiumCard {
                    SectionTitle(stringResource(R.string.lyrics))
                    SelectionContainer { Text(s.lyrics, style = MaterialTheme.typography.bodyLarge) }
                    CopyButton(stringResource(R.string.copy_lyrics), s.lyrics, Modifier.fillMaxWidth())
                }
            }
            PremiumCard {
                SectionTitle(stringResource(R.string.music_style))
                SelectionContainer { Text(s.style) }
                CopyButton(stringResource(R.string.copy_style), s.style, Modifier.fillMaxWidth())
                if (s.generationPrompt.isNotBlank()) {
                    SectionTitle(stringResource(R.string.generation_prompt))
                    SelectionContainer { Text(s.generationPrompt, style = MaterialTheme.typography.bodySmall, color = TextDim) }
                    CopyButton(stringResource(R.string.copy_prompt), s.generationPrompt, Modifier.fillMaxWidth())
                }
            }
            PremiumCard {
                SectionTitle(stringResource(R.string.audio_details))
                Text(stringResource(R.string.audio_details_value, formatDuration(s.durationMs), s.sampleRate, s.channels, s.bitrate / 1000), color = TextDim)
                Text(stringResource(R.string.engine_value, s.provider), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
            }
        }
    }

    val s = song ?: return
    if (showRename) {
        var name by remember { mutableStateOf(s.title) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(name, { name = it.take(200) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    showRename = false
                    scope.launch { repo.patchSong(s.id, SongPatch(title = name)).onSuccess { song = it } }
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.delete_song_q)) },
            text = { Column { Text(s.title); if (repo.isLocal) Text(ltr("delete_help"), color = TextDim, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = {
                TextButton(onClick = {
                    showDelete = false
                    scope.launch {
                        repo.deleteSong(s.id).onSuccess { player.forget(s.id); onBack() }
                            .onFailure { error = (it as? ApiException)?.code ?: "unknown" }
                    }
                }) { Text(stringResource(R.string.delete), color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showMp3) {
        AlertDialog(
            onDismissRequest = { showMp3 = false },
            title = { Text(ltr("export_quality")) },
            text = {
                Column {
                    listOf(128, 192, 256, 320).forEach { k ->
                        TextButton(onClick = { showMp3 = false; runExport("mp3", k) }, modifier = Modifier.fillMaxWidth()) { Text("MP3 $k kbps") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showMp3 = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showExtend) {
        var seconds by remember { mutableStateOf(60) }
        var extra by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showExtend = false },
            title = { Text(stringResource(R.string.extend)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledSlider(stringResource(R.string.extra_duration), seconds.toFloat(), 20f..180f, "+${seconds}s", { seconds = (it / 5).toInt() * 5 })
                    if (!s.instrumental) {
                        OutlinedTextField(extra, { extra = it.take(4000) }, label = { Text(stringResource(R.string.extra_lyrics)) },
                            placeholder = { Text(stringResource(R.string.extra_lyrics_hint)) }, minLines = 3)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showExtend = false
                    askNotifications()
                    tracker.launch(s.title + " (+)") { repo.extend(s.id, seconds, extra) }
                }) { Text(stringResource(R.string.extend)) }
            },
            dismissButton = { TextButton(onClick = { showExtend = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, tint: Color = Gold, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = { Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp)) },
        colors = AssistChipDefaults.assistChipColors(labelColor = MaterialTheme.colorScheme.onSurface),
    )
}
