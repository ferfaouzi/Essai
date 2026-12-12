package com.aimusicmaster.app.ui.daw

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.ExportFormat
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.ErrorRed
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlin.math.roundToInt

private enum class Panel { NONE, FX, CLIP, EXPORT, TRACK, TEMPO, MERGE, RENAME }

fun timeText(frames: Long): String {
    val cs = (frames * 100 / SR).coerceAtLeast(0)
    return "%02d:%02d.%02d".format(cs / 6000, (cs / 100) % 60, cs % 100)
}

fun barText(p: DawProject, frames: Long): String {
    val beats = frames / p.framesPerBeat
    val bar = (beats / p.beatsPerBar).toInt() + 1
    val beat = (beats % p.beatsPerBar).toInt() + 1
    return "$bar.$beat"
}

/** The multitrack editor: transport, timeline / mixer, editing tools and the panels (effects, clip, export...). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawEditor(projectId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(projectId) { DawSession.init(ctx); DawSession.open(projectId) }
    val ui by DawSession.ui.collectAsState()
    val p = ui.project
    if (p == null || p.id != projectId) {
        Box(Modifier.fillMaxSize().background(Black), contentAlignment = Alignment.Center) { Text(tr("loading"), color = TextDim) }
        return
    }
    val pos by DawSession.position.collectAsState()
    val view = remember(projectId) { TimelineView() }
    var mixer by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var panelTrack by remember { mutableStateOf<String?>(null) }   // for FX (null = master) and track menu
    var menu by remember { mutableStateOf(false) }

    // keep the screen on while playing, recording or working
    val v = LocalView.current
    DisposableEffect(ui.playing, ui.recording, ui.job) {
        v.keepScreenOn = ui.playing || ui.recording || ui.job != null
        onDispose { v.keepScreenOn = false }
    }
    BackHandler(enabled = panel != Panel.NONE) { panel = Panel.NONE }

    // one-shot messages
    val errText = ui.error?.let { tr(it) }; val infoText = ui.info?.let { tr(it) }
    LaunchedEffect(ui.error, ui.info) {
        (errText ?: infoText)?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
        if (ui.error != null || ui.info != null) DawSession.consumeMessages()
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) DawSession.import(uri) }
    val voiceName = tr("voice_track")
    val micDenied = tr("err_mic_permission"); val selectClip = tr("msg_select_clip"); val trackWord = tr("track")
    val stems = stemNames()
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) DawSession.record(voiceName) else Toast.makeText(ctx, micDenied, Toast.LENGTH_LONG).show()
    }
    fun record() {
        if (ui.recording) { DawSession.stop(); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) DawSession.record(voiceName)
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun openImport() = importer.launch(arrayOf("audio/*", "video/mp4", "video/*"))

    Box(Modifier.fillMaxSize().background(Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // ---------------- top bar
            Row(Modifier.fillMaxWidth().background(Surface1).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { DawSession.close(); onBack() }, modifier = Modifier.testTag("daw_back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("back")) }
                Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clickable { panel = Panel.RENAME })
                IconButton(onClick = { DawSession.undo() }, enabled = ui.canUndo, modifier = Modifier.testTag("undo")) { Icon(Icons.AutoMirrored.Filled.Undo, tr("undo")) }
                IconButton(onClick = { DawSession.redo() }, enabled = ui.canRedo, modifier = Modifier.testTag("redo")) { Icon(Icons.AutoMirrored.Filled.Redo, tr("redo")) }
                IconButton(onClick = { panel = Panel.EXPORT }, modifier = Modifier.testTag("export")) { Icon(Icons.Filled.IosShare, tr("export"), tint = Gold) }
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.testTag("daw_menu")) { Icon(Icons.Filled.MoreVert, tr("more")) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(tr("menu_tempo_key")) }, onClick = { menu = false; panel = Panel.TEMPO })
                        DropdownMenuItem(text = { Text(tr("menu_merge")) }, onClick = { menu = false; panel = Panel.MERGE })
                        DropdownMenuItem(text = { Text(tr("menu_master_fx")) }, onClick = { menu = false; panelTrack = null; panel = Panel.FX })
                        DropdownMenuItem(text = { Text(tr("menu_rename")) }, onClick = { menu = false; panel = Panel.RENAME })
                        DropdownMenuItem(text = { Text(tr(if (ui.snap) "menu_snap_off" else "menu_snap_on")) }, onClick = { menu = false; DawSession.toggleSnap() })
                    }
                }
            }
            // ---------------- transport
            Row(Modifier.fillMaxWidth().background(Surface2).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(96.dp)) {
                    Text(timeText(pos), fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = if (ui.recording) ErrorRed else Gold,
                        modifier = Modifier.testTag("time"))
                    Text(tr("bar") + " " + barText(p, pos) + " · " + "${p.bpm.roundToInt()} BPM", fontSize = 10.sp, color = TextDim,
                        modifier = Modifier.clickable { panel = Panel.TEMPO })
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { DawSession.seek(0) }) { Icon(Icons.Filled.SkipPrevious, tr("to_start")) }
                    IconButton(onClick = { DawSession.nudge(-5.0) }) { Icon(Icons.Filled.FastRewind, "-5 s") }
                    IconButton(onClick = { DawSession.togglePlay() }, enabled = !ui.recording, modifier = Modifier.testTag("play")) {
                        Icon(if (ui.playing && !ui.recording) Icons.Filled.Pause else Icons.Filled.PlayArrow, tr("play"), tint = Gold, modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { DawSession.stop() }, modifier = Modifier.testTag("stop")) { Icon(Icons.Filled.Stop, tr("stop")) }
                    IconButton(onClick = { record() }, modifier = Modifier.testTag("record")) {
                        Icon(Icons.Filled.FiberManualRecord, tr("record"), tint = ErrorRed, modifier = Modifier.size(if (ui.recording) 32.dp else 26.dp))
                    }
                    IconButton(onClick = { DawSession.nudge(5.0) }) { Icon(Icons.Filled.FastForward, "+5 s") }
                }
                Text("♩", fontSize = 20.sp, color = if (ui.metronome) Gold else TextDim,
                    modifier = Modifier.clip(CircleShape).clickable { DawSession.toggleMetronome() }.padding(8.dp).testTag("metronome"))
            }
            if (ui.recording) {
                val lvl by DawSession.recordLevel.collectAsState()
                LinearProgressIndicator(progress = { lvl.coerceIn(0f, 1f) }, color = ErrorRed, trackColor = Surface2, modifier = Modifier.fillMaxWidth().height(4.dp))
            }
            TabRow(selectedTabIndex = if (mixer) 1 else 0, containerColor = Surface1, contentColor = Gold) {
                Tab(selected = !mixer, onClick = { mixer = false }, text = { Text(tr("tab_tracks")) }, modifier = Modifier.testTag("tab_tracks"))
                Tab(selected = mixer, onClick = { mixer = true }, text = { Text(tr("tab_mixer")) }, modifier = Modifier.testTag("tab_mixer"))
            }
            // ---------------- content
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val widthPx = with(LocalDensity.current) { (maxWidth - 118.dp).toPx() }
                LaunchedEffect(pos, ui.playing) { if (ui.playing) followPlayhead(view, pos, widthPx) }
                if (p.tracks.isEmpty()) {
                    EmptyProject(onImport = { openImport() }, onRecord = { record() }, onTrack = { DawSession.addEmptyTrack("$trackWord 1") })
                } else if (mixer) {
                    MixerView(p, onFx = { panelTrack = it; panel = Panel.FX }, onTrackMenu = { panelTrack = it; panel = Panel.TRACK })
                } else {
                    Timeline(p, view, ui.selectedClip, ui.selectedTrack, ui.recording,
                        onTrackMenu = { panelTrack = it; panel = Panel.TRACK }, onFx = { panelTrack = it; panel = Panel.FX })
                }
            }
            // ---------------- tools
            if (!mixer && p.tracks.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().background(Surface1).horizontalScroll(rememberScrollState()).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Tool("tool_split", "split") { DawSession.splitAtPlayhead() }
                    Tool("tool_cut", "cut") { DawSession.cut() }
                    Tool("tool_copy", "copy") { DawSession.copy() }
                    Tool("tool_paste", "paste") { DawSession.paste() }
                    Tool("tool_delete", "delete") { DawSession.deleteSelected() }
                    Tool("tool_duplicate", "duplicate") { DawSession.duplicateSelected() }
                    Tool("tool_clip", "clip") { if (ui.selectedClip != null) panel = Panel.CLIP else Toast.makeText(ctx, selectClip, Toast.LENGTH_SHORT).show() }
                    Tool("tool_separate", "separate") {
                        if (ui.selectedClip != null) DawSession.separate(stems) else Toast.makeText(ctx, selectClip, Toast.LENGTH_SHORT).show()
                    }
                    Tool("tool_add_track", "add_track") { DawSession.addEmptyTrack("$trackWord ${p.tracks.size + 1}") }
                    Tool("tool_import", "import") { openImport() }
                    Tool("tool_zoom_in", "zoom_in") { view.zoomBy(1.6f) }
                    Tool("tool_zoom_out", "zoom_out") { view.zoomBy(1 / 1.6f) }
                    Tool("tool_taller", "taller") { view.heightBy(16.dp) }
                    Tool("tool_shorter", "shorter") { view.heightBy((-16).dp) }
                    Tool(if (ui.snap) "tool_snap_on" else "tool_snap_off", "snap") { DawSession.toggleSnap() }
                }
            }
        }

        // ---------------- job overlay
        ui.job?.let { job ->
            Box(Modifier.fillMaxSize().background(Black.copy(alpha = 0.6f)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(Modifier.padding(32.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).padding(20.dp).testTag("job")) {
                    Text(tr(job.label), fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { job.progress }, color = Gold, trackColor = Surface1, modifier = Modifier.fillMaxWidth())
                    Text("${(job.progress * 100).roundToInt()} %", color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    TextButton(onClick = { DawSession.cancelJob() }) { Text(tr("cancel")) }
                }
            }
        }

        // ---------------- panels
        if (panel != Panel.NONE) {
            Column(Modifier.fillMaxSize().background(Black.copy(alpha = 0.97f)).statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().background(Surface1).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val title = when (panel) {
                        Panel.FX -> tr("fx_title") + " · " + (panelTrack?.let { p.track(it)?.name } ?: tr("master"))
                        Panel.CLIP -> tr("clip_title")
                        Panel.EXPORT -> tr("export_title")
                        Panel.TRACK -> panelTrack?.let { p.track(it)?.name } ?: ""
                        Panel.TEMPO -> tr("tempo_title")
                        Panel.MERGE -> tr("merge_title")
                        Panel.RENAME -> tr("menu_rename")
                        Panel.NONE -> ""
                    }
                    Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { panel = Panel.NONE }, modifier = Modifier.testTag("panel_close")) { Icon(Icons.Filled.Close, tr("close")) }
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                    when (panel) {
                        Panel.FX -> {
                            val slots = if (panelTrack == null) p.masterFx else p.track(panelTrack!!)?.fx
                            if (slots == null) panel = Panel.NONE else FxChainPanel(panelTrack, slots)
                        }
                        Panel.CLIP -> ClipPanel(p, ui.selectedClip) { panel = Panel.NONE }
                        Panel.EXPORT -> ExportPanel(p)
                        Panel.TRACK -> TrackPanel(p, panelTrack, onFx = { panel = Panel.FX }, onDone = { panel = Panel.NONE })
                        Panel.TEMPO -> TempoPanel(p) { panel = Panel.NONE }
                        Panel.MERGE -> MergePanel(p) { panel = Panel.NONE }
                        Panel.RENAME -> RenamePanel(p.name, { DawSession.rename(it) }) { panel = Panel.NONE }
                        Panel.NONE -> {}
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }
}

@Composable
private fun stemNames(): Map<String, String> = listOf("vocals", "drums", "bass", "guitar", "piano", "other").associateWith { tr("stem_$it") }

@Composable
private fun Tool(key: String, tag: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.height(38.dp).testTag("tool_$tag"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
        Text(tr(key), fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun EmptyProject(onImport: () -> Unit, onRecord: () -> Unit, onTrack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(tr("empty_title"), fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        Text(tr("empty_text"), color = TextDim, modifier = Modifier.padding(vertical = 10.dp))
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth().testTag("empty_import"), colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
            Icon(Icons.Filled.FileUpload, null); Spacer(Modifier.width(8.dp)); Text(tr("import_file"))
        }
        OutlinedButton(onClick = onRecord, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("empty_record")) {
            Icon(Icons.Filled.FiberManualRecord, null, tint = ErrorRed); Spacer(Modifier.width(8.dp)); Text(tr("record_voice"))
        }
        OutlinedButton(onClick = onTrack, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("empty_track")) { Text(tr("add_empty_track")) }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, tag: String, onChange: (Float) -> Unit) {
    Text("$label : $text", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, modifier = Modifier.testTag(tag),
        colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
}

/** Selected clip: gain, fades, name, and tempo / key change of this clip. */
@Composable
private fun ClipPanel(p: DawProject, clipId: String?, onDone: () -> Unit) {
    val (_, c) = clipId?.let { p.clip(it) } ?: run { Text(tr("msg_select_clip")); return }
    Text((c.name.ifBlank { p.sources[c.sourceId]?.name ?: "" }) + " · " + timeText(c.length), color = TextDim)
    LabeledSlider(tr("clip_gain"), c.gainDb, -24f..12f, "%+.1f dB".format(c.gainDb), "clip_gain") { v -> DawSession.setClip(c.id, "gain") { it.copy(gainDb = (v * 2).roundToInt() / 2f) } }
    val maxFade = (c.length / 2).coerceAtMost(10L * SR).toFloat() / SR
    LabeledSlider(tr("fade_in"), c.fadeIn.toFloat() / SR, 0f..maxFade, "%.2f s".format(c.fadeIn.toFloat() / SR), "fade_in") { v ->
        DawSession.setClip(c.id, "fin") { it.copy(fadeIn = (v * SR).toLong()) } }
    LabeledSlider(tr("fade_out"), c.fadeOut.toFloat() / SR, 0f..maxFade, "%.2f s".format(c.fadeOut.toFloat() / SR), "fade_out") { v ->
        DawSession.setClip(c.id, "fout") { it.copy(fadeOut = (v * SR).toLong()) } }
    Spacer(Modifier.height(16.dp))
    TempoKeyControls(all = false, onDone = onDone)
}

@Composable
private fun TempoKeyControls(all: Boolean, onDone: () -> Unit) {
    var tempo by remember { mutableFloatStateOf(100f) }
    var semis by remember { mutableIntStateOf(0) }
    Text(tr(if (all) "tempo_all_title" else "tempo_clip_title"), fontWeight = FontWeight.SemiBold)
    Text(tr("tempo_help"), fontSize = 12.sp, color = TextDim)
    LabeledSlider(tr("speed"), tempo, 50f..200f, "${tempo.roundToInt()} %", if (all) "tempo_all" else "tempo_clip") { tempo = (it / 5).roundToInt() * 5f }
    LabeledSlider(tr("key"), semis.toFloat(), -12f..12f, (if (semis > 0) "+" else "") + "$semis " + tr("semitones"), if (all) "key_all" else "key_clip") { semis = it.roundToInt() }
    Button(onClick = { DawSession.process(all, tempo / 100.0, semis.toDouble()); onDone() }, enabled = tempo != 100f || semis != 0,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(if (all) "apply_all" else "apply_clip"),
        colors = ButtonDefaults.buttonColors(containerColor = Purple)) { Text(tr("apply")) }
}

@Composable
private fun TempoPanel(p: DawProject, onDone: () -> Unit) {
    Text(tr("bpm_title"), fontWeight = FontWeight.SemiBold)
    Text(tr("bpm_help"), fontSize = 12.sp, color = TextDim)
    LabeledSlider("BPM", p.bpm, 40f..240f, "${p.bpm.roundToInt()}", "bpm") { DawSession.setBpm(it.roundToInt().toFloat()) }
    Spacer(Modifier.height(20.dp))
    TempoKeyControls(all = true, onDone = onDone)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackPanel(p: DawProject, trackId: String?, onFx: () -> Unit, onDone: () -> Unit) {
    val t = trackId?.let { p.track(it) } ?: run { Text(""); return }
    var name by remember(t.id) { mutableStateOf(t.name) }
    OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text(tr("track_name")) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("track_rename"))
    Button(onClick = { DawSession.setTrack(t.id) { it.copy(name = name.trim().ifEmpty { it.name }) } }, modifier = Modifier.padding(top = 4.dp)) { Text(tr("save_name")) }
    Text(tr("color"), modifier = Modifier.padding(top = 12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (c in DawProject.COLORS) {
            Box(Modifier.padding(vertical = 3.dp).size(32.dp).clip(CircleShape).background(Color(c))
                .clickable { DawSession.setTrack(t.id) { it.copy(color = c) } }) {
                if (c == t.color) Text("✓", color = Black, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
    LabeledSlider(tr("volume"), t.volumeDb, -60f..12f, "%+.1f dB".format(t.volumeDb), "track_volume") { v -> DawSession.setTrack(t.id, "vol") { it.copy(volumeDb = (v * 2).roundToInt() / 2f) } }
    LabeledSlider(tr("pan"), t.pan, -1f..1f, "${(t.pan * 100).roundToInt()}", "track_pan") { v -> DawSession.setTrack(t.id, "pan") { it.copy(pan = (v * 20).roundToInt() / 20f) } }
    Spacer(Modifier.height(12.dp))
    val sfx = tr("copy_suffix")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = onFx) { Text(tr("fx_title")) }
        OutlinedButton(onClick = { DawSession.duplicateTrack(t.id, sfx) }) { Text(tr("duplicate_track")) }
        OutlinedButton(onClick = { DawSession.moveTrack(t.id, -1) }) { Text(tr("move_up")) }
        OutlinedButton(onClick = { DawSession.moveTrack(t.id, 1) }) { Text(tr("move_down")) }
    }
    var confirm by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { confirm = true }, modifier = Modifier.padding(top = 12.dp).testTag("delete_track")) { Text(tr("delete_track"), color = ErrorRed) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(tr("delete_track_q")) }, text = { Text(tr("undo_hint")) },
        confirmButton = { TextButton(onClick = { confirm = false; DawSession.removeTrack(t.id); onDone() }, modifier = Modifier.testTag("confirm_delete_track")) { Text(tr("delete")) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("cancel")) } })
}

@Composable
private fun MergePanel(p: DawProject, onDone: () -> Unit) {
    val chosen = remember { mutableStateOf(setOf<String>()) }
    Text(tr("merge_help"), color = TextDim, fontSize = 13.sp)
    for (t in p.tracks) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable {
            chosen.value = if (t.id in chosen.value) chosen.value - t.id else chosen.value + t.id
        }) {
            Checkbox(checked = t.id in chosen.value, onCheckedChange = { chosen.value = if (it) chosen.value + t.id else chosen.value - t.id },
                modifier = Modifier.testTag("merge_${t.name}"))
            Box(Modifier.size(12.dp).background(Color(t.color), CircleShape)); Spacer(Modifier.width(8.dp)); Text(t.name)
        }
    }
    val name = tr("merged_track")
    Button(onClick = { DawSession.merge(p.tracks.map { it.id }.filter { it in chosen.value }, name); onDone() },
        enabled = chosen.value.size >= 2, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("merge_go"),
        colors = ButtonDefaults.buttonColors(containerColor = Purple)) { Text(tr("merge_go")) }
}

@Composable
private fun RenamePanel(current: String, onSave: (String) -> Unit, onDone: () -> Unit) {
    var name by remember { mutableStateOf(current) }
    OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, singleLine = true, label = { Text(tr("project_name")) },
        modifier = Modifier.fillMaxWidth().testTag("rename_field"))
    Button(onClick = { onSave(name); onDone() }, modifier = Modifier.padding(top = 8.dp).testTag("rename_save")) { Text(tr("save_name")) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportPanel(p: DawProject) {
    val ctx = LocalContext.current
    val ui by DawSession.ui.collectAsState()
    var format by remember { mutableStateOf(ExportFormat.MP3) }
    var kbps by remember { mutableIntStateOf(320) }
    var toLibrary by remember { mutableStateOf(true) }
    val shareTitle = tr("share"); val noPlayer = tr("no_player_app")
    Text(tr("export_help"), color = TextDim, fontSize = 13.sp)
    Text(tr("format"), modifier = Modifier.padding(top = 10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in ExportFormat.entries) {
            val enabled = f != ExportFormat.MP4 || p.videoFile != null
            FilterChip(selected = format == f, enabled = enabled, onClick = { format = f }, label = { Text(f.name) },
                modifier = Modifier.testTag("format_${f.name}"),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Black))
        }
    }
    if (p.videoFile == null) Text(tr("mp4_needs_video"), fontSize = 11.sp, color = TextDim)
    else Text(tr("mp4_video") + " " + (p.videoName ?: ""), fontSize = 11.sp, color = TextDim)
    if (format == ExportFormat.MP3 || format == ExportFormat.M4A || format == ExportFormat.MP4) {
        Text(tr("quality"), modifier = Modifier.padding(top = 10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in listOf(128, 192, 256, 320)) FilterChip(selected = kbps == k, onClick = { kbps = k }, label = { Text("$k kbps") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Black))
        }
    } else Text(tr("lossless"), fontSize = 12.sp, color = TextDim, modifier = Modifier.padding(top = 8.dp))
    if (format != ExportFormat.MP4) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Checkbox(checked = toLibrary, onCheckedChange = { toLibrary = it }); Text(tr("add_to_library"))
    }
    Button(onClick = { DawSession.export(format, kbps, toLibrary) }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("export_go"),
        colors = ButtonDefaults.buttonColors(containerColor = Purple)) { Text(tr("export_go")) }
    ui.lastExport?.let { e ->
        Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).padding(12.dp).testTag("export_done")) {
            Text(tr("export_done"), fontWeight = FontWeight.SemiBold, color = Gold)
            Text(e.name, fontSize = 13.sp)
            Text(tr(if (e.mime.startsWith("video")) "saved_in_movies" else "saved_in_music") + if (e.libraryId != null) " " + tr("and_library") else "",
                fontSize = 12.sp, color = TextDim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = {
                    try {
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", e.file)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = e.mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(send, shareTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }) { Text(tr("share")) }
                OutlinedButton(onClick = {
                    try {
                        val uri = e.uri ?: FileProvider.getUriForFile(ctx, ctx.packageName + ".files", e.file)
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, e.mime)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) { Toast.makeText(ctx, noPlayer, Toast.LENGTH_SHORT).show() }
                }) { Text(tr("open")) }
            }
        }
    }
}
