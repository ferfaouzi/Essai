package com.aimusicmaster.app.ui.remix

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.R
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.remix.RemixWorker
import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.RemixProject
import com.aimusicmaster.app.remix.core.Timbre
import com.aimusicmaster.app.ui.components.AnimatedWaves
import com.aimusicmaster.app.ui.components.GoldButton
import com.aimusicmaster.app.ui.components.PremiumCard
import com.aimusicmaster.app.ui.components.SectionTitle
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.HeroGradient
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.TextDim
import com.aimusicmaster.app.util.formatDuration

@Composable
fun RemixScreen() {
    val context = LocalContext.current
    val vm: RemixViewModel = viewModel()
    val state by RemixStudio.state.collectAsState()
    val project = state.project
    val job = state.job
    val busy = job != null
    val available = remember { RemixStudio.available(context) }
    var showChange by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            vm.stop()
            RemixWorker.import(context, uri)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("remix_screen")) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).statusBarsPadding().padding(20.dp)) {
            Text(stringResource(R.string.remix_title), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(stringResource(R.string.remix_subtitle), color = TextDim)
            AnimatedWaves(active = busy || vm.playing, height = 40.dp, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!available) PremiumCard { Text(stringResource(R.string.remix_engine_missing), color = ErrorRed) }
            state.error?.let { err ->
                PremiumCard {
                    Text(errorText(err), color = ErrorRed)
                    TextButton(onClick = { RemixStudio.setError(null) }) { Text(stringResource(R.string.remix_ok)) }
                }
            }
            job?.let { JobCard(it) { RemixWorker.cancel(context) } }

            GoldButton(stringResource(R.string.remix_import), Modifier.testTag("remix_import"), enabled = available && !busy) {
                picker.launch(arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp4", "audio/x-m4a", "audio/aac", "audio/*"))
            }
            Text(stringResource(R.string.remix_import_help), style = MaterialTheme.typography.bodySmall, color = TextDim)

            if (project != null) {
                SongCard(project, vm)
                GoldButton(stringResource(if (project.hasStems) R.string.remix_separate_again else R.string.remix_separate),
                    Modifier.testTag("remix_separate"), enabled = available && !busy) { vm.stop(); RemixWorker.separate(context) }
                if (!project.hasStems) Text(stringResource(R.string.remix_separate_help), style = MaterialTheme.typography.bodySmall, color = TextDim)
                if (project.hasStems) {
                    TracksCard(project, state.version, vm, busy)
                    GoldButton(stringResource(R.string.remix_change), Modifier.testTag("remix_change"), enabled = !busy) { showChange = true }
                    OutlinedButton(onClick = { RemixWorker.orientalize(context) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.remix_oriental))
                    }
                    BeforeAfterCard(vm)
                    GoldButton(stringResource(R.string.remix_export), Modifier.testTag("remix_export"), enabled = !busy) { showExport = true }
                    state.lastExport?.let { e ->
                        PremiumCard {
                            Text(stringResource(R.string.remix_exported, e.name), color = Gold)
                            OutlinedButton(onClick = {
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", e.file)
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = e.mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }) {
                                Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.share))
                            }
                        }
                    }
                }
            }
            Text(stringResource(R.string.remix_honest), style = MaterialTheme.typography.bodySmall, color = TextDim)
        }
    }
    if (showChange && project != null) ChangeDialog(project, onDismiss = { showChange = false }) { stem, timbre ->
        showChange = false
        vm.stop()
        RemixWorker.replace(context, stem, timbre)
    }
    if (showExport) ExportDialog(onDismiss = { showExport = false }) { kind, kbps ->
        showExport = false
        RemixWorker.export(context, kind, kbps)
    }
}

@Composable
private fun errorText(code: String): String = when {
    code == "too_long" -> stringResource(R.string.remix_err_too_long)
    code == "memory" -> stringResource(R.string.remix_err_memory)
    code.contains("not an audio") -> stringResource(R.string.remix_err_not_audio)
    else -> stringResource(R.string.remix_err_generic, code)
}

@Composable
private fun JobCard(job: RemixStudio.Job, onCancel: () -> Unit) {
    PremiumCard {
        val label = when (job.op) {
            RemixStudio.Op.IMPORT -> R.string.remix_job_import
            RemixStudio.Op.SEPARATE -> R.string.remix_job_separate
            RemixStudio.Op.REPLACE -> R.string.remix_job_replace
            RemixStudio.Op.ORIENTAL -> R.string.remix_job_oriental
            RemixStudio.Op.EXPORT -> R.string.remix_job_export
        }
        Text(stringResource(label), fontWeight = FontWeight.Bold)
        LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth(), color = Gold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            val left = job.remainingSec
            Text("${(job.progress * 100).toInt()} %" + (left?.let { " · " + stringResource(R.string.remix_left, formatDuration(it * 1000)) } ?: ""),
                color = TextDim, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun SongCard(p: RemixProject, vm: RemixViewModel) {
    PremiumCard {
        Text(p.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.remix_song_info, p.sourceName, formatDuration((p.durationSec * 1000).toLong()),
            "%.1f".format(p.sourceBytes / 1048576.0), if (p.bpm > 0) "%.0f".format(p.bpm) else "?"),
            color = TextDim, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val on = vm.playing && vm.listen == Listen.BEFORE
            IconButton(onClick = { if (on) vm.toggle() else vm.play(Listen.BEFORE) }) {
                Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(R.string.play), tint = Gold)
            }
            Text(stringResource(R.string.remix_listen_original))
        }
    }
}

@Composable
private fun stemLabel(name: String): String = stringResource(when (name) {
    "vocals" -> R.string.remix_stem_vocals
    "drums" -> R.string.remix_stem_drums
    "bass" -> R.string.remix_stem_bass
    "guitar" -> R.string.remix_stem_guitar
    "piano" -> R.string.remix_stem_piano
    else -> R.string.remix_stem_other
})

@Composable
private fun TracksCard(p: RemixProject, version: Int, vm: RemixViewModel, busy: Boolean) {
    PremiumCard {
        SectionTitle(stringResource(R.string.remix_tracks))
        val order = listOf("vocals", "drums", "bass", "guitar", "piano", "other")
        for (name in order) {
            val t = p.tracks.getValue(name)
            Column(Modifier.fillMaxWidth().testTag("track_$name")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val on = vm.playing && vm.listen == Listen.TRACK && vm.soloTrack == name
                    IconButton(onClick = { if (on) vm.toggle() else vm.play(Listen.TRACK, name) }, enabled = t.audible) {
                        Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(R.string.play), tint = if (t.audible) Gold else TextDim)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stemLabel(name), fontWeight = FontWeight.Bold)
                        val r = t.replacement
                        Text(when {
                            !t.audible -> stringResource(R.string.remix_track_empty)
                            t.muted -> stringResource(R.string.remix_track_removed)
                            r != null -> stringResource(R.string.remix_track_replaced, timbreLabel(r))
                            else -> stringResource(R.string.remix_track_original)
                        }, color = if (r != null && !t.muted) Gold else TextDim, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.remix_keep), style = MaterialTheme.typography.bodySmall, color = TextDim)
                    Switch(checked = !t.muted, onCheckedChange = { RemixStudio.setMuted(name, !it) }, enabled = !busy)
                }
                if (t.audible && !t.muted) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.remix_volume), style = MaterialTheme.typography.bodySmall, color = TextDim)
                        var g by remember(version, name) { mutableStateOf(t.gain) }
                        Slider(value = g, onValueChange = { g = it }, onValueChangeFinished = { RemixStudio.setGain(name, g) },
                            valueRange = 0f..2f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp), enabled = !busy)
                        if (t.replacement != null) TextButton(onClick = { RemixStudio.restore(name) }, enabled = !busy) {
                            Text(stringResource(R.string.remix_restore))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BeforeAfterCard(vm: RemixViewModel) {
    PremiumCard {
        SectionTitle(stringResource(R.string.remix_before_after))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (l in listOf(Listen.BEFORE, Listen.AFTER)) {
                FilterChip(
                    selected = vm.listen == l,
                    onClick = { vm.play(l) },
                    label = { Text(stringResource(if (l == Listen.BEFORE) R.string.remix_before else R.string.remix_after)) },
                    modifier = Modifier.testTag(if (l == Listen.BEFORE) "remix_before" else "remix_after"),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black),
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.toggle() }) {
                Icon(if (vm.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(R.string.play), tint = Gold)
            }
        }
        if (vm.preparing) Text(stringResource(R.string.remix_preparing), color = TextDim, style = MaterialTheme.typography.bodySmall)
        if (vm.durationMs > 0 && vm.listen != Listen.TRACK) {
            Slider(value = (vm.positionMs.toFloat() / vm.durationMs).coerceIn(0f, 1f), onValueChange = { vm.seek(it) })
            Text("${formatDuration(vm.positionMs)} / ${formatDuration(vm.durationMs)}", color = TextDim, style = MaterialTheme.typography.bodySmall)
        }
        Text(stringResource(R.string.remix_before_after_help), color = TextDim, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun timbreLabel(t: Timbre): String = stringResource(
    when (t) {
        Timbre.OUD -> R.string.timbre_oud
        Timbre.QANUN -> R.string.timbre_qanun
        Timbre.NAY -> R.string.timbre_nay
        Timbre.MEZOUED -> R.string.timbre_mezoued
        Timbre.GASBA -> R.string.timbre_gasba
        Timbre.MANDOLE -> R.string.timbre_mandole
        Timbre.GUMBRI -> R.string.timbre_gumbri
        Timbre.VIOLIN_ORIENTAL -> R.string.timbre_violin_oriental
        Timbre.PIANO -> R.string.timbre_piano
        Timbre.ELECTRIC_PIANO -> R.string.timbre_electric_piano
        Timbre.NYLON_GUITAR -> R.string.timbre_nylon_guitar
        Timbre.STEEL_GUITAR -> R.string.timbre_steel_guitar
        Timbre.ELECTRIC_GUITAR -> R.string.timbre_electric_guitar
        Timbre.DISTORTION_GUITAR -> R.string.timbre_distortion_guitar
        Timbre.VIOLIN -> R.string.timbre_violin
        Timbre.CELLO -> R.string.timbre_cello
        Timbre.STRINGS -> R.string.timbre_strings
        Timbre.HARP -> R.string.timbre_harp
        Timbre.FLUTE -> R.string.timbre_flute
        Timbre.CLARINET -> R.string.timbre_clarinet
        Timbre.ALTO_SAX -> R.string.timbre_alto_sax
        Timbre.TENOR_SAX -> R.string.timbre_tenor_sax
        Timbre.TRUMPET -> R.string.timbre_trumpet
        Timbre.ACCORDION -> R.string.timbre_accordion
        Timbre.ORGAN -> R.string.timbre_organ
        Timbre.SYNTH_PAD -> R.string.timbre_synth_pad
        Timbre.SITAR -> R.string.timbre_sitar
        Timbre.ACOUSTIC_BASS -> R.string.timbre_acoustic_bass
        Timbre.ELECTRIC_BASS -> R.string.timbre_electric_bass
        Timbre.SYNTH_BASS -> R.string.timbre_synth_bass
        Timbre.DARBOUKA -> R.string.timbre_darbouka
        Timbre.BENDIR -> R.string.timbre_bendir
        Timbre.ACOUSTIC_KIT -> R.string.timbre_acoustic_kit
        Timbre.ELECTRONIC_KIT -> R.string.timbre_electronic_kit
    }
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChangeDialog(p: RemixProject, onDismiss: () -> Unit, onApply: (String, Timbre) -> Unit) {
    val stems = listOf("guitar", "piano", "other", "bass", "drums").filter { p.tracks.getValue(it).audible }
    var stem by remember { mutableStateOf(stems.firstOrNull() ?: "other") }
    var timbre by remember { mutableStateOf<Timbre?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remix_change_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.remix_change_from), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (s in stems) FilterChip(selected = s == stem, onClick = { stem = s; timbre = null }, label = { Text(stemLabel(s)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Purple))
                }
                Text(stringResource(R.string.remix_change_to), color = TextDim)
                val options = if (stem == "drums") Timbre.kits() else Timbre.melodic()
                val groups = options.groupBy { it.oriental }
                for ((oriental, list) in groups.entries.sortedBy { !it.key }) {
                    Text(stringResource(if (oriental) R.string.remix_group_oriental else R.string.remix_group_western),
                        style = MaterialTheme.typography.labelMedium, color = Gold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (t in list) FilterChip(selected = timbre == t, onClick = { timbre = t }, label = { Text(timbreLabel(t)) },
                            modifier = Modifier.testTag("timbre_${t.id}"),
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black))
                    }
                }
                Text(stringResource(R.string.remix_change_help), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { timbre?.let { onApply(stem, it) } }, enabled = timbre != null, modifier = Modifier.testTag("remix_change_go")) {
                Text(stringResource(R.string.remix_change_go))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportDialog(onDismiss: () -> Unit, onExport: (MixKind, Int) -> Unit) {
    var kind by remember { mutableStateOf(MixKind.FINAL) }
    var kbps by remember { mutableStateOf(320) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remix_export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.remix_export_what), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((k, label) in listOf(MixKind.FINAL to R.string.remix_export_final, MixKind.INSTRUMENTAL to R.string.remix_export_instrumental,
                        MixKind.VOCALS to R.string.remix_export_vocals)) {
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(label)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Purple))
                    }
                }
                Text(stringResource(R.string.remix_export_format), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (b in listOf(128, 192, 256, 320, 0)) {
                        FilterChip(selected = kbps == b, onClick = { kbps = b },
                            label = { Text(if (b == 0) stringResource(R.string.remix_export_wav) else "MP3 $b kbps") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black))
                    }
                }
                Text(stringResource(R.string.remix_export_where), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onExport(kind, kbps) }) { Text(stringResource(R.string.remix_export_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
