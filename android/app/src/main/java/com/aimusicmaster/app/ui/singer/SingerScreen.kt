package com.aimusicmaster.app.ui.singer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aimusicmaster.app.singer.SingerStudio
import com.aimusicmaster.app.singer.SingerWorker
import com.aimusicmaster.app.singer.VoiceLibrary
import com.aimusicmaster.app.singer.core.KeyDetect
import com.aimusicmaster.app.singer.core.LyricTiming
import com.aimusicmaster.app.singer.core.SingerDoc
import com.aimusicmaster.app.singer.core.SingerProject
import com.aimusicmaster.app.singer.core.SingerStyles
import com.aimusicmaster.app.singer.core.Syllables
import com.aimusicmaster.app.singer.core.VoiceFxSettings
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

private val goldChip @Composable get() = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Color.Black)
private val purpleChip @Composable get() = FilterChipDefaults.filterChipColors(selectedContainerColor = Purple)

private fun sec(s: Double) = formatDuration((s * 1000).toLong())

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SingerScreen(onOpenRemix: () -> Unit = {}) {
    val context = LocalContext.current
    val vm: SingerViewModel = viewModel()
    val state by SingerStudio.state.collectAsState()
    val project = state.project
    val doc = project?.doc ?: SingerDoc()
    val version = project?.version
    val busy = state.job != null
    val reason = remember(state.version) { SingerStudio.unavailableReason(context) }
    var start by remember { mutableStateOf(if (doc.source != null && version?.vocals == null) "instr" else if (doc.source != null) "song" else "new") }
    var dialog by remember { mutableStateOf<String?>(null) }

    val pickInstr = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.stop(); SingerWorker.importInstrumental(context, uri) }
    }
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.stop(); SingerWorker.importSong(context, uri) }
    }
    val pickTxt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = try { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (_: Exception) { null }
            if (text != null) SingerStudio.edit { it.copy(lyrics = text.replace("\r\n", "\n").take(8000)) }
        }
    }
    val audioTypes = arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp4", "audio/x-m4a", "audio/aac", "audio/*")

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("singer_screen")) {
        Column(Modifier.fillMaxWidth().background(HeroGradient).padding(20.dp)) {
            Text(tr("title"), style = MaterialTheme.typography.headlineMedium, color = Gold)
            Text(tr("subtitle"), color = TextDim)
            AnimatedWaves(active = busy || vm.playing, height = 40.dp, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (reason != null) PremiumCard { Text(tr("unavail_$reason"), color = ErrorRed, modifier = Modifier.testTag("singer_unavailable")) }
            state.error?.let { err ->
                PremiumCard {
                    Text(errorText(err), color = ErrorRed)
                    TextButton(onClick = { SingerStudio.setError(null) }) { Text(tr("ok")) }
                }
            }
            vm.aiError?.let { e -> PremiumCard { Text(if (e == "mic") tr("err_mic") else tr("err_generic", e), color = ErrorRed); TextButton(onClick = { vm.aiError = null }) { Text(tr("ok")) } } }
            state.job?.let { JobCard(it) { SingerWorker.cancel(context) } }

            // ---------- starting point ----------
            PremiumCard {
                SectionTitle(tr("start"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((k, l) in listOf("new" to "start_new", "instr" to "start_instr", "song" to "start_song")) {
                        FilterChip(selected = start == k, onClick = { start = k }, label = { Text(tr(l)) }, colors = purpleChip,
                            modifier = Modifier.testTag("singer_start_$k"))
                    }
                }
                when (start) {
                    "instr" -> {
                        OutlinedButton(onClick = { pickInstr.launch(audioTypes) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("singer_import_instr")) { Text(tr("import_instr")) }
                        Text(tr("import_instr_help"), style = MaterialTheme.typography.bodySmall, color = TextDim)
                    }
                    "song" -> {
                        OutlinedButton(onClick = { pickSong.launch(audioTypes) }, enabled = !busy && reason == null, modifier = Modifier.fillMaxWidth().testTag("singer_import_song")) { Text(tr("import_song")) }
                        Text(tr("import_song_help"), style = MaterialTheme.typography.bodySmall, color = TextDim)
                    }
                }
                if (project != null && version != null) ProjectLine(project, doc, busy, vm)
                else if (project != null && start == "new" && doc.versions.isEmpty()) Unit
            }

            // ---------- lyrics ----------
            LyricsCard(doc, busy, vm, onTxt = { pickTxt.launch(arrayOf("text/plain", "text/*")) })

            // ---------- voice ----------
            VoiceCard(doc, state.voices, busy, hasSong = version?.vocals != null, onRecord = { dialog = "record_voice" }, onImport = { dialog = "import_voice" })

            // ---------- style ----------
            StyleCard(doc, busy)

            // ---------- main action ----------
            val instrumentalOnly = version != null && version.vocals == null
            if (version == null || instrumentalOnly) {
                GoldButton(tr(if (instrumentalOnly) "go_over" else "go_create"), Modifier.testTag("singer_go"),
                    enabled = !busy && reason == null && LyricTiming.lines(doc.lyrics).isNotEmpty() && !(start == "instr" && version == null)) {
                    vm.stop()
                    if (instrumentalOnly) SingerWorker.singOver(context, choir = doc.voice.emotions.contains("choir"))
                    else { SingerStudio.newProject(); SingerWorker.create(context, choir = doc.voice.emotions.contains("choir")) }
                }
                if (instrumentalOnly) Text(tr("over_help"), style = MaterialTheme.typography.bodySmall, color = Gold)
                Text(tr("go_create_help"), style = MaterialTheme.typography.bodySmall, color = TextDim)
            }

            if (version != null && project != null) {
                ListenCard(project, vm, busy)
                if (version.vocals != null || version.op == "import_instrumental") ChangeCard(version.vocals != null, busy, reason == null, vm,
                    onMagic = { dialog = "magic" }, onRecordTake = { dialog = "record_take" }, onOpenRemix = onOpenRemix)
                if (version.vocals != null) EditorCard(doc, busy, vm)
                MasterCard(doc, vm)
                GoldButton(tr("export"), Modifier.testTag("singer_export"), enabled = !busy) { dialog = "export" }
                OutlinedButton(onClick = { SingerWorker.video(context) }, enabled = !busy && version.vocals != null,
                    modifier = Modifier.fillMaxWidth().testTag("singer_video")) { Text(tr("video")) }
                Text(tr("video_help"), style = MaterialTheme.typography.bodySmall, color = TextDim)
                state.lastExport?.let { e ->
                    PremiumCard {
                        Text(tr("exported", e.name), color = Gold)
                        OutlinedButton(onClick = {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", e.file)
                            val send = Intent(Intent.ACTION_SEND).apply { type = e.mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text(tr("share")) }
                    }
                }
            }
            Text(tr("honest"), style = MaterialTheme.typography.bodySmall, color = TextDim)
        }
    }

    when (dialog) {
        "export" -> ExportDialog(onDismiss = { dialog = null }) { kind, kbps -> dialog = null; SingerWorker.export(context, kind, kbps) }
        "magic" -> if (project != null) MagicDialog(project, vm, onDismiss = { dialog = null }) { target, text ->
            dialog = null; vm.stop()
            SingerWorker.magic(context, target, vm.regionStart.toDouble(), vm.regionEnd.toDouble(), text)
        }
        "record_voice", "import_voice" -> VoiceDialog(recordMode = dialog == "record_voice", vm, onDismiss = { dialog = null })
        "record_take" -> TakeDialog(vm, onDismiss = { dialog = null })
    }
}

@Composable
private fun errorText(code: String): String = when {
    code == "no_lyrics" -> tr("err_no_lyrics")
    code == "no_song" -> tr("err_no_song")
    code == "too_long" -> tr("err_too_long")
    code == "memory" -> tr("err_memory")
    code == "region_too_short" -> tr("err_region_too_short")
    code == "voice_too_short" -> tr("err_voice_too_short")
    else -> tr("err_generic", code)
}

@Composable
private fun JobCard(job: SingerStudio.Job, onCancel: () -> Unit) {
    PremiumCard {
        Text(tr("job_${job.op.name}"), fontWeight = FontWeight.Bold)
        if (job.stage.isNotBlank()) Text(tr("stage_${job.stage}"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth().testTag("singer_progress"), color = Gold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${(job.progress * 100).toInt()} %" + (job.etaSec?.let { " · " + tr("left", formatDuration(it * 1000L)) } ?: ""),
                color = TextDim, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onCancel) { Text(tr("cancel")) }
        }
    }
}

@Composable
private fun ProjectLine(p: SingerProject, doc: SingerDoc, busy: Boolean, vm: SingerViewModel) {
    val v = p.version ?: return
    Spacer(Modifier.width(1.dp))
    Text(doc.title.ifBlank { tr("project") }, fontWeight = FontWeight.Bold)
    Text(tr("version", doc.current + 1, doc.versions.size, tr("op_${v.op}")), color = Gold, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("singer_version"))
    Text(tr("info", sec(v.durationSec), if (doc.detectedBpm > 0) "%.0f".format(doc.detectedBpm) else "?", doc.detectedKey ?: "?"),
        color = TextDim, style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { vm.stop(); SingerStudio.undo() }, enabled = !busy && p.canUndo, modifier = Modifier.testTag("singer_undo")) {
            Icon(Icons.AutoMirrored.Filled.Undo, tr("undo"), tint = if (p.canUndo) Gold else TextDim)
        }
        IconButton(onClick = { vm.stop(); SingerStudio.redo() }, enabled = !busy && p.canRedo, modifier = Modifier.testTag("singer_redo")) {
            Icon(Icons.AutoMirrored.Filled.Redo, tr("redo"), tint = if (p.canRedo) Gold else TextDim)
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { vm.stop(); SingerStudio.newProject() }, enabled = !busy) { Text(tr("new_project")) }
    }
}

@Composable
private fun LyricsCard(doc: SingerDoc, busy: Boolean, vm: SingerViewModel, onTxt: () -> Unit) {
    var idea by remember { mutableStateOf("") }
    PremiumCard {
        SectionTitle(tr("lyrics"))
        // local text state so typing is smooth; saved to the project on every change
        var text by remember(doc.lyrics.hashCode() / 7919) { mutableStateOf(doc.lyrics) }
        OutlinedTextField(value = text, onValueChange = { t -> text = t; SingerStudio.edit { it.copy(lyrics = t) } },
            placeholder = { Text(tr("lyrics_hint")) }, enabled = !busy && !vm.writing,
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp).testTag("singer_lyrics"))
        val lines = LyricTiming.lines(text)
        if (lines.isNotEmpty()) {
            val counts = lines.map { Syllables.count(it) }
            Text(tr("lyrics_stats", lines.size, counts.average().toInt()), color = TextDim, style = MaterialTheme.typography.bodySmall)
            lines.zip(counts).firstOrNull { it.second > 16 }?.let { (l, c) ->
                Text(tr("lyrics_long", c, l.take(40)), color = Gold, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(tr("lyrics_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onTxt, enabled = !busy) { Text(tr("import_txt")) }
            OutlinedButton(onClick = { vm.aiLyrics("rewrite", idea) }, enabled = !busy && !vm.writing && lines.isNotEmpty()) { Text(tr("ai_fix")) }
        }
        OutlinedTextField(value = idea, onValueChange = { idea = it }, label = { Text(tr("ai_idea")) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { vm.aiLyrics("write", idea) }, enabled = !busy && !vm.writing, modifier = Modifier.fillMaxWidth()) {
            Text(if (vm.writing) tr("ai_writing") else tr("ai_write"))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCard(doc: SingerDoc, voices: List<VoiceLibrary.Voice>, busy: Boolean, hasSong: Boolean, onRecord: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    val v = doc.voice
    PremiumCard {
        SectionTitle(tr("voice"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (g in listOf("female", "male")) FilterChip(selected = v.gender == g, onClick = { SingerStudio.edit { it.copy(voice = it.voice.copy(gender = g)) } },
                label = { Text(tr(g)) }, colors = goldChip, modifier = Modifier.testTag("singer_gender_$g"))
        }
        Text(tr("my_voices"), style = MaterialTheme.typography.labelMedium, color = Gold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = v.voiceId == null, onClick = { SingerStudio.edit { it.copy(voice = it.voice.copy(voiceId = null)) } }, label = { Text(tr("no_voice")) }, colors = purpleChip)
            for (x in voices) FilterChip(selected = v.voiceId == x.id, onClick = { SingerStudio.edit { it.copy(voice = it.voice.copy(voiceId = x.id)) } },
                label = { Text(x.name) }, colors = purpleChip)
        }
        v.voiceId?.let { id ->
            TextButton(onClick = { VoiceLibrary.delete(context, id); SingerStudio.refreshVoices(); SingerStudio.edit { it.copy(voice = it.voice.copy(voiceId = null)) } }) {
                Text(tr("delete"), color = ErrorRed)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onRecord, enabled = !busy) { Icon(Icons.Filled.Mic, null); Spacer(Modifier.width(4.dp)); Text(tr("record_my_voice")) }
            OutlinedButton(onClick = onImport, enabled = !busy) { Text(tr("import_voice")) }
        }
        Text(tr("voice_ref_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        if (hasSong) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("keep_voice"))
                Text(tr("keep_voice_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = v.keepCurrent, onCheckedChange = { c -> SingerStudio.edit { it.copy(voice = it.voice.copy(keepCurrent = c)) } })
        }
        Text(tr("emotion"), style = MaterialTheme.typography.labelMedium, color = Gold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (e in SingerStyles.EMOTIONS.keys) {
                val on = e in v.emotions
                FilterChip(selected = on, onClick = {
                    SingerStudio.edit { it.copy(voice = it.voice.copy(emotions = if (on) it.voice.emotions - e else (it.voice.emotions + e).takeLast(3))) }
                }, label = { Text(tr("emo_$e")) }, colors = goldChip)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("choir"), modifier = Modifier.weight(1f))
            val on = "choir" in v.emotions
            Switch(checked = on, onCheckedChange = { c -> SingerStudio.edit { it.copy(voice = it.voice.copy(emotions = if (c) it.voice.emotions + "choir" else it.voice.emotions - "choir")) } },
                modifier = Modifier.testTag("singer_choir"))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleCard(doc: SingerDoc, busy: Boolean) {
    PremiumCard {
        SectionTitle(tr("style"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in SingerStyles.ALL) {
                val on = s.id in doc.styles
                FilterChip(selected = on, enabled = !busy, onClick = {
                    SingerStudio.edit { it.copy(styles = if (on) (it.styles - s.id).ifEmpty { listOf("pop") } else (it.styles + s.id).takeLast(3)) }
                }, label = { Text(tr("st_${s.id}")) }, colors = goldChip, modifier = Modifier.testTag("singer_style_${s.id}"))
            }
        }
        if (doc.detectedBpm > 0) Text(tr("detected", "%.0f".format(doc.detectedBpm), doc.detectedKey ?: "?"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        // tempo
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("tempo") + " : " + (doc.bpm?.toString() ?: tr("auto")), modifier = Modifier.width(130.dp))
            FilterChip(selected = doc.bpm == null, onClick = { SingerStudio.edit { it.copy(bpm = if (it.bpm == null) SingerStyles.defaultBpm(it.styles) else null) } },
                label = { Text(tr("auto")) }, colors = purpleChip)
        }
        doc.bpm?.let { b ->
            var x by remember(b) { mutableStateOf(b.toFloat()) }
            Slider(value = x, onValueChange = { x = it }, onValueChangeFinished = { SingerStudio.edit { it.copy(bpm = x.toInt()) } }, valueRange = 60f..180f)
        }
        // key
        Text(tr("key") + " : " + (doc.key ?: tr("auto")))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(selected = doc.key == null, onClick = { SingerStudio.edit { it.copy(key = null) } }, label = { Text(tr("auto")) }, colors = purpleChip)
            val minor = doc.key?.endsWith("minor") ?: true
            for (n in KeyDetect.NOTES) {
                val k = "$n " + if (minor) "minor" else "major"
                FilterChip(selected = doc.key == k, onClick = { SingerStudio.edit { it.copy(key = k) } }, label = { Text(n) }, colors = goldChip)
            }
            FilterChip(selected = doc.key != null && !minor, onClick = { SingerStudio.edit { d -> d.copy(key = (d.key ?: "A minor").substringBefore(' ') + " major") } },
                label = { Text(tr("major")) }, colors = purpleChip)
            FilterChip(selected = doc.key != null && minor, onClick = { SingerStudio.edit { d -> d.copy(key = (d.key ?: "A minor").substringBefore(' ') + " minor") } },
                label = { Text(tr("minor")) }, colors = purpleChip)
        }
        var dur by remember(doc.durationSec) { mutableStateOf(doc.durationSec.toFloat()) }
        Text(tr("duration", formatDuration(dur.toLong() * 1000)))
        Slider(value = dur, onValueChange = { dur = it }, onValueChangeFinished = { SingerStudio.edit { it.copy(durationSec = (dur / 5).toInt() * 5) } },
            valueRange = 30f..240f, modifier = Modifier.testTag("singer_duration"))
    }
}

@Composable
private fun ListenCard(p: SingerProject, vm: SingerViewModel, busy: Boolean) {
    val v = p.version ?: return
    val dur = v.durationSec.toFloat().coerceAtLeast(1f)
    LaunchedEffect(v.id) { if (vm.regionEnd <= vm.regionStart || vm.regionEnd > dur) { vm.regionStart = 0f; vm.regionEnd = minOf(dur, 10f) } }
    PremiumCard {
        SectionTitle(tr("listen"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (l in SingerListen.entries) FilterChip(selected = vm.listen == l, onClick = { vm.play(l) }, colors = goldChip,
                label = { Text(tr(if (l == SingerListen.BEFORE) "before" else "after")) }, modifier = Modifier.testTag("singer_${l.name.lowercase()}"),
                enabled = l == SingerListen.AFTER || p.doc.current > 0 || p.source.exists())
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.toggle() }, modifier = Modifier.testTag("singer_play")) {
                Icon(if (vm.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, tint = Gold)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("mastered"), modifier = Modifier.weight(1f))
            Switch(checked = vm.mastered, onCheckedChange = { vm.mastered = it; vm.invalidate() })
        }
        if (vm.preparing) Text(tr("preparing"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        if (vm.durationMs > 0) {
            Slider(value = (vm.positionMs.toFloat() / vm.durationMs).coerceIn(0f, 1f), onValueChange = { vm.seek(it) })
            Text("${formatDuration(vm.positionMs)} / ${formatDuration(vm.durationMs)}", color = TextDim, style = MaterialTheme.typography.bodySmall)
        }
        Text(tr("ab_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)

        // karaoke: the line being sung is highlighted (voice offset included)
        if (v.timing.isNotEmpty()) {
            SectionTitle(tr("karaoke"))
            val t = vm.positionMs / 1000.0 - p.doc.fx.offsetMs / 1000.0
            Column(Modifier.testTag("singer_karaoke")) {
                for (line in v.timing) {
                    val now = vm.playing && t >= line.start && t < line.end + 0.3
                    val inRegion = line.start >= vm.regionStart - 0.05 && line.end <= vm.regionEnd + 0.05
                    Text(line.text, color = if (now) Gold else if (inRegion) Color.White else TextDim,
                        fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                        style = if (now) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().clickable {
                            vm.regionStart = (line.start - 0.15).toFloat().coerceAtLeast(0f); vm.regionEnd = (line.end + 0.15).toFloat().coerceAtMost(dur)
                            vm.seekSec(line.start)
                        }.padding(vertical = 2.dp))
                }
            }
            Text(tr("karaoke_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        }
        // region for Magic Replace
        Text(tr("region", sec(vm.regionStart.toDouble()), sec(vm.regionEnd.toDouble())), color = Gold, modifier = Modifier.testTag("singer_region"))
        RangeSlider(value = vm.regionStart..vm.regionEnd, onValueChange = { r -> vm.regionStart = r.start; vm.regionEnd = r.endInclusive },
            valueRange = 0f..dur, enabled = !busy)
        Row {
            TextButton(onClick = { vm.regionStart = (vm.positionMs / 1000f).coerceAtMost(vm.regionEnd - 0.5f).coerceAtLeast(0f) }) { Text(tr("mark_start")) }
            TextButton(onClick = { vm.regionEnd = (vm.positionMs / 1000f).coerceIn(vm.regionStart + 0.5f, dur) }) { Text(tr("mark_end")) }
        }
    }
}

@Composable
private fun ChangeCard(hasVoice: Boolean, busy: Boolean, ready: Boolean, vm: SingerViewModel, onMagic: () -> Unit, onRecordTake: () -> Unit, onOpenRemix: () -> Unit) {
    val context = LocalContext.current
    PremiumCard {
        SectionTitle(tr("change"))
        val en = !busy && ready
        if (hasVoice) {
            GoldButton(tr("do_replace"), Modifier.testTag("singer_replace"), enabled = en) { vm.stop(); SingerWorker.replace(context) }
            Text(tr("do_replace_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
            GoldButton(tr("do_magic"), Modifier.testTag("singer_magic"), enabled = en) { onMagic() }
            OutlinedButton(onClick = { vm.stop(); SingerWorker.singer(context) }, enabled = en, modifier = Modifier.fillMaxWidth().testTag("singer_change_singer")) { Text(tr("do_singer")) }
            OutlinedButton(onClick = { vm.stop(); SingerWorker.restyle(context) }, enabled = en, modifier = Modifier.fillMaxWidth()) { Text(tr("do_style")) }
        }
        OutlinedButton(onClick = { vm.stop(); SingerWorker.singOver(context, choir = false) }, enabled = en, modifier = Modifier.fillMaxWidth().testTag("singer_sing_over")) { Text(tr("do_over")) }
        OutlinedButton(onClick = onRecordTake, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Mic, null); Spacer(Modifier.width(4.dp)); Text(tr("do_record")) }
        OutlinedButton(onClick = {
            vm.stop()
            Thread {
                try {
                    val f = SingerStudio.toRemix(context)
                    com.aimusicmaster.app.remix.RemixWorker.import(context, android.net.Uri.fromFile(f))
                } catch (e: Exception) { SingerStudio.setError(e.message ?: "remix") }
            }.start()
            onOpenRemix()
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(tr("do_remix")) }
    }
}

@Composable
private fun EditorCard(doc: SingerDoc, busy: Boolean, vm: SingerViewModel) {
    val context = LocalContext.current
    val fx = doc.fx
    fun set(f: (VoiceFxSettings) -> VoiceFxSettings) { SingerStudio.edit { it.copy(fx = f(it.fx)) }; vm.invalidate() }
    PremiumCard {
        SectionTitle(tr("editor"))
        Text(tr("tracks"), style = MaterialTheme.typography.labelMedium, color = Gold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("track_voice"), modifier = Modifier.weight(1f))
            Switch(checked = !doc.voiceMuted, onCheckedChange = { c -> SingerStudio.edit { it.copy(voiceMuted = !c) }; vm.invalidate() })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("track_music"), modifier = Modifier.weight(1f))
            Switch(checked = !doc.musicMuted, onCheckedChange = { c -> SingerStudio.edit { it.copy(musicMuted = !c) }; vm.invalidate() })
        }
        FxSlider(tr("music_volume"), doc.musicGain, 0f..2f) { g -> SingerStudio.edit { it.copy(musicGain = g) }; vm.invalidate() }
        FxSlider(tr("fx_volume"), fx.volume, 0f..2f) { x -> set { it.copy(volume = x) } }
        FxSlider(tr("fx_pitch", "%+.1f".format(fx.pitch)), fx.pitch, -4f..4f, steps = 15) { x -> set { it.copy(pitch = (x * 2).toInt() / 2f) } }
        Text(tr("fx_pitch_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        FxSlider(tr("fx_vibrato"), fx.vibrato, 0f..1f) { x -> set { it.copy(vibrato = x) } }
        FxSlider(tr("fx_doubling"), fx.doubling, 0f..1f) { x -> set { it.copy(doubling = x) } }
        FxSlider(tr("fx_choir"), fx.choir, 0f..1f) { x -> set { it.copy(choir = x) } }
        FxSlider(tr("fx_echo"), fx.echo, 0f..1f) { x -> set { it.copy(echo = x) } }
        FxSlider(tr("fx_reverb"), fx.reverb, 0f..1f) { x -> set { it.copy(reverb = x) } }
        FxSlider(tr("fx_offset", fx.offsetMs), fx.offsetMs.toFloat(), -300f..300f) { x -> set { it.copy(offsetMs = x.toInt()) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("fx_clean"), modifier = Modifier.weight(1f))
            Switch(checked = fx.clean, onCheckedChange = { c -> set { it.copy(clean = c) } })
        }
        Text(tr("speed"), style = MaterialTheme.typography.labelMedium, color = Gold)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (f in listOf(0.9, 0.95, 1.05, 1.1)) OutlinedButton(onClick = { vm.stop(); SingerWorker.tempo(context, f) }, enabled = !busy) { Text("×%.2f".format(f)) }
        }
    }
}

@Composable
private fun FxSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onSet: (Float) -> Unit) {
    var x by remember(value) { mutableStateOf(value) }
    Text(label, style = MaterialTheme.typography.bodySmall)
    Slider(value = x, onValueChange = { x = it }, onValueChangeFinished = { onSet(x) }, valueRange = range, steps = steps)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MasterCard(doc: SingerDoc, vm: SingerViewModel) {
    val m = doc.master
    PremiumCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(tr("mastering"), Modifier.weight(1f))
            Switch(checked = m.enabled, onCheckedChange = { c -> SingerStudio.edit { it.copy(master = it.master.copy(enabled = c)) }; vm.invalidate() })
        }
        Text(tr("mastering_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
        if (m.enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in listOf("balanced", "warm", "bright", "loud")) FilterChip(selected = m.preset == p,
                    onClick = { SingerStudio.edit { it.copy(master = it.master.copy(preset = p)) }; vm.invalidate() }, label = { Text(tr("m_$p")) }, colors = goldChip)
            }
            Text(tr("lufs"), style = MaterialTheme.typography.labelMedium, color = Gold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (l in listOf(-16.0, -14.0, -11.0, -9.0)) FilterChip(selected = m.targetLufs == l,
                    onClick = { SingerStudio.edit { it.copy(master = it.master.copy(targetLufs = l)) }; vm.invalidate() }, label = { Text("%.0f LUFS".format(l)) }, colors = purpleChip)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MagicDialog(p: SingerProject, vm: SingerViewModel, onDismiss: () -> Unit, onGo: (String, String) -> Unit) {
    val v = p.version ?: return
    var target by remember { mutableStateOf("lyrics") }
    val inside = v.timing.filter { it.start >= vm.regionStart - 0.3 && it.end <= vm.regionEnd + 0.3 }
    var newLines by remember { mutableStateOf(inside.joinToString("\n") { it.text }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("magic_title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("region", sec(vm.regionStart.toDouble()), sec(vm.regionEnd.toDouble())), color = Gold)
                Text(tr("magic_what"), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in listOf("lyrics", "voice", "music")) FilterChip(selected = target == t, onClick = { target = t },
                        label = { Text(tr("magic_$t")) }, colors = goldChip, modifier = Modifier.testTag("magic_$t"))
                }
                if (target == "lyrics") OutlinedTextField(value = newLines, onValueChange = { newLines = it }, label = { Text(tr("magic_new_lines")) },
                    modifier = Modifier.fillMaxWidth().testTag("magic_text"))
                Text(tr("magic_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // the whole song's lyrics with the region's lines replaced
                val full = v.lyrics.ifBlank { p.doc.lyrics }
                val text = if (target != "lyrics") full else replaceLines(full, inside.map { it.text }, newLines.lines().filter { it.isNotBlank() })
                onGo(target, text)
            }, modifier = Modifier.testTag("magic_go")) { Text(tr("magic_go")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("cancel")) } },
    )
}

/** Replaces the run of [old] lines inside [lyrics] with [new] (appends when they cannot be found). */
internal fun replaceLines(lyrics: String, old: List<String>, new: List<String>): String {
    if (old.isEmpty()) return lyrics
    val ls = lyrics.lines().toMutableList()
    val first = ls.indexOfFirst { it.trim() == old.first() }
    if (first < 0) return lyrics
    var last = first
    var k = 1
    for (i in first + 1 until ls.size) {
        if (k >= old.size) break
        if (ls[i].trim() == old[k]) { last = i; k++ } else if (ls[i].isNotBlank() && !ls[i].trim().startsWith("[")) break
    }
    val out = ls.subList(0, first) + new + ls.subList(last + 1, ls.size)
    return out.joinToString("\n")
}

@Composable
private fun VoiceDialog(recordMode: Boolean, vm: SingerViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<android.net.Uri?>(null) }
    val consentText = tr(if (recordMode) "consent_own" else "consent_import")
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> picked = uri }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.startRecording(false) }
    AlertDialog(
        onDismissRequest = { vm.stopRecording(); onDismiss() },
        title = { Text(tr("consent_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text(tr("voice_name")) }, singleLine = true)
                if (recordMode) {
                    Text(tr("rec_help"), color = TextDim, style = MaterialTheme.typography.bodySmall)
                    if (vm.recorder == null) OutlinedButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startRecording(false)
                        else perm.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Icon(Icons.Filled.Mic, null); Text(tr("rec_start")) }
                    else {
                        LinearProgressIndicator(progress = { vm.recLevel.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Gold)
                        Text("%.0f s".format(vm.recSeconds))
                        OutlinedButton(onClick = { vm.stopRecording() }) { Text(tr("rec_stop")) }
                    }
                    vm.recordedFile?.let { Text("✓ %.0f s".format(vm.recSeconds), color = Gold) }
                } else {
                    OutlinedButton(onClick = { pick.launch(arrayOf("audio/*")) }) { Text(tr("import_voice")) }
                    picked?.let { Text("✓ " + (it.lastPathSegment?.substringAfterLast('/') ?: ""), color = Gold) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { consent = !consent }) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it }, modifier = Modifier.testTag("voice_consent"))
                    Text(consentText, style = MaterialTheme.typography.bodySmall)
                }
                Text(tr("consent_rule"), color = ErrorRed, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            val ready = consent && (if (recordMode) vm.recordedFile != null && vm.recorder == null else picked != null)
            TextButton(onClick = {
                SingerWorker.addVoice(context, if (recordMode) null else picked, if (recordMode) vm.recordedFile else null, name, consentText)
                onDismiss()
            }, enabled = ready, modifier = Modifier.testTag("voice_save")) { Text(tr("save")) }
        },
        dismissButton = { TextButton(onClick = { vm.stopRecording(); onDismiss() }) { Text(tr("cancel")) } },
    )
}

@Composable
private fun TakeDialog(vm: SingerViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.startRecording(true) }
    AlertDialog(
        onDismissRequest = { vm.stopRecording(); onDismiss() },
        title = { Text(tr("do_record")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("rec_take_help"), color = TextDim)
                if (vm.recorder == null) OutlinedButton(onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startRecording(true)
                    else perm.launch(Manifest.permission.RECORD_AUDIO)
                }) { Icon(Icons.Filled.Mic, null); Text(tr("rec_start")) }
                else {
                    LinearProgressIndicator(progress = { vm.recLevel.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Gold)
                    Text("%.0f s".format(vm.recSeconds))
                    OutlinedButton(onClick = { vm.stopRecording() }) { Text(tr("rec_stop")) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.recordedFile?.let { f -> Thread { try { SingerStudio.addRecordedTake(f, vm.takeStart()) } catch (e: Exception) { SingerStudio.setError(e.message ?: "record") } }.start() }
                onDismiss()
            }, enabled = vm.recordedFile != null && vm.recorder == null) { Text(tr("save")) }
        },
        dismissButton = { TextButton(onClick = { vm.stopRecording(); onDismiss() }) { Text(tr("cancel")) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportDialog(onDismiss: () -> Unit, onExport: (String, Int) -> Unit) {
    var kind by remember { mutableStateOf("final") }
    var kbps by remember { mutableStateOf(320) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("export")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("export_what"), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (k in listOf("final", "voice", "music")) FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(tr("export_$k")) }, colors = purpleChip)
                }
                Text(tr("export_format"), color = TextDim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (b in listOf(128, 192, 256, 320, 0)) FilterChip(selected = kbps == b, onClick = { kbps = b },
                        label = { Text(if (b == 0) "WAV" else "MP3 $b kbps") }, colors = goldChip)
                }
                Text(tr("export_where"), color = TextDim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onExport(kind, kbps) }, modifier = Modifier.testTag("singer_export_go")) { Text(tr("export")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("cancel")) } },
    )
}
