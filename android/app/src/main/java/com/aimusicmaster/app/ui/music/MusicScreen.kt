package com.aimusicmaster.app.ui.music

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.daw.DawStore
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.Midi
import com.aimusicmaster.app.music.core.SeqRender
import com.aimusicmaster.app.music.core.Sequence
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Busy state of a long action (render, export, send to the studio). */
object MusicBusy { var job by mutableStateOf<String?>(null) }

/** Runs [work] in the background with the busy overlay; errors become a message. */
fun CoroutineScope.musicJob(label: String, work: suspend () -> Unit) {
    if (MusicBusy.job != null) return
    MusicBusy.job = label
    launch {
        try { work() } catch (e: Exception) {
            android.util.Log.w("MusicScreen", "job $label", e)
            MusicEditor.message = when (e) { is Midi.BadMidi -> "bad_midi"; else -> e.message?.takeIf { MusicText.has(it) } ?: "failed" }
        } finally { MusicBusy.job = null }
    }
}

/** The "Gammes" sub-tab of Studio IA: scales, keyboard, piano roll, chords and the saved creations. */
@Composable
fun MusicScreen(onOpenDaw: (String) -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { MusicEditor.init(ctx) } }
    DisposableEffect(Unit) { onDispose { MusicPlayer.release() } }
    val tabs = listOf("tab_scales", "tab_keyboard", "tab_roll", "tab_chords", "tab_creations")
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = MusicEditor.tab, containerColor = Surface1, contentColor = Gold, edgePadding = 8.dp) {
                tabs.forEachIndexed { i, k ->
                    Tab(selected = MusicEditor.tab == i, onClick = { MusicEditor.tab = i }, text = { Text(mt(k)) },
                        modifier = Modifier.testTag("music_$k"))
                }
            }
            CurrentBar()
            MusicEditor.message?.let { m ->
                Row(Modifier.fillMaxWidth().background(Surface2).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(mt(m), Modifier.weight(1f).testTag("music_message"), fontSize = 13.sp)
                    TextButton(onClick = { MusicEditor.message = null }) { Text("OK") }
                }
            }
            Box(Modifier.weight(1f)) {
                when (MusicEditor.tab) {
                    0 -> ScalesTab()
                    1 -> KeyboardTab()
                    2 -> PianoRollTab()
                    3 -> ChordsTab()
                    else -> CreationsTab(onOpenDaw)
                }
            }
        }
        MusicBusy.job?.let { j ->
            Box(Modifier.fillMaxSize().background(Color(0xAA000000)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Gold)
                    Spacer(Modifier.height(12.dp))
                    Text(mt(j), Modifier.testTag("music_busy"))
                }
            }
        }
    }
}

/** One line under the tabs: the creation and the scale being used, with play / stop of the loop. */
@Composable
private fun CurrentBar() {
    val looping by MusicPlayer.looping.collectAsStateCompat()
    val s = MusicEditor.seq
    Row(Modifier.fillMaxWidth().background(Surface1).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("current_creation"))
            Text(mt("current_info", MusicEditor.scale.name, s.bpm.toInt(), s.notes.size), color = TextDim, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("current_scale"))
        }
        Pill(if (looping) mt("stop") else mt("play"), "loop_play", selected = looping) {
            if (looping) MusicPlayer.stopLoop() else if (s.notes.isNotEmpty()) MusicPlayer.playLoop(s) else MusicEditor.message = "empty_melody"
        }
    }
}

@Composable
fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateCompat() = collectAsState()

// ------------------------------------------------------------------ small shared widgets

@Composable
fun Pill(text: String, tag: String, selected: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier
        .clip(RoundedCornerShape(18.dp))
        .background(if (selected) Gold.copy(alpha = 0.25f) else Surface2)
        .border(1.dp, if (selected) Gold else Color(0x33FFFFFF), RoundedCornerShape(18.dp))
        .clickable(enabled = enabled) { android.util.Log.d("MusicUi", "tap $tag"); onClick() }
        .padding(horizontal = 12.dp, vertical = 8.dp)
        .testTag(tag), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 13.sp, color = if (!enabled) TextDim.copy(alpha = 0.5f) else if (selected) Gold else Color.White, maxLines = 1)
    }
}

@Composable
fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(Surface1).padding(12.dp)) {
        Text(title, color = Gold, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Pills(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** Instrument choice (melodic instruments of the app's synth). */
@Composable
fun InstrumentPicker(value: String, tag: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pill(mt("instrument") + " : " + mt("inst_$value"), tag) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (i in SeqRender.INSTRUMENTS) DropdownMenuItem(text = { Text(mt("inst_${i.name}")) }, onClick = { open = false; onChange(i.name) },
                modifier = Modifier.testTag("${tag}_${i.name}"))
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true, modifier = Modifier.testTag("name_field")) },
        confirmButton = { TextButton(onClick = { onDone(name.trim().ifEmpty { initial }) }, modifier = Modifier.testTag("name_ok")) { Text(mt("ok")) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(mt("cancel")) } })
}

// ------------------------------------------------------------------ "Mes créations"

@Composable
fun CreationsTab(onOpenDaw: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf<List<Sequence>>(emptyList()) }
    LaunchedEffect(refresh, MusicEditor.seq.id, MusicBusy.job) { list = withContext(Dispatchers.IO) { MusicStore.list(ctx) } }
    var naming by remember { mutableStateOf<String?>(null) }   // "new", "rename", "copy"
    var sending by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Sequence?>(null) }
    var loops by remember { mutableIntStateOf(2) }
    val s = MusicEditor.seq
    val defaultName = mt("new_creation_name", list.size + 1)
    val copySuffix = mt("copy_suffix")
    val midiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.musicJob("importing") {
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(60) ?: "MIDI"
            val seq = withContext(Dispatchers.IO) { MusicStore.importMidi(ctx, uri, name, MusicEditor.scale).also { MusicStore.save(ctx, it) } }
            MusicEditor.open(seq); MusicEditor.message = "midi_imported"; MusicEditor.tab = 2
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Section(mt("current_creation")) {
            Text(s.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(mt("creation_info", s.scale.name, s.bpm.toInt(), s.bars, s.notes.size), color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Pills {
                Pill(mt("rename"), "creation_rename") { naming = "rename" }
                Pill(mt("save_copy"), "creation_copy") { naming = "copy" }
                Pill(mt("restore_original"), "creation_restore") {
                    MusicEditor.message = if (MusicEditor.restoreOriginal()) "restored" else "no_original"
                }
                Pill(mt("export_midi"), "export_midi") {
                    if (s.notes.isEmpty()) { MusicEditor.message = "empty_melody"; return@Pill }
                    scope.musicJob("exporting") {
                        val (f, uri) = withContext(Dispatchers.IO) { MusicStore.exportMidi(ctx, s) }
                        MusicEditor.message = if (uri != null) "midi_saved" else "midi_saved_app"
                        shareFile(ctx, f, "audio/midi")
                    }
                }
                Pill(mt("export_mp3"), "export_mp3") {
                    if (s.notes.isEmpty()) { MusicEditor.message = "empty_melody"; return@Pill }
                    scope.musicJob("exporting") {
                        withContext(Dispatchers.Default) { MusicStore.exportAudio(ctx, s, loops) }
                        MusicEditor.message = "mp3_saved"
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(mt("loops_label"), color = TextDim, fontSize = 12.sp)
            Pills { for (n in listOf(1, 2, 4, 8)) Pill("×$n", "loops_$n", selected = loops == n) { loops = n } }
            Spacer(Modifier.height(8.dp))
            Pill(mt("send_to_multitrack"), "send_to_daw", selected = true) {
                if (s.notes.isEmpty()) MusicEditor.message = "empty_melody" else sending = true
            }
            Text(mt("send_hint"), color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Section(mt("my_creations")) {
            Pills {
                Pill(mt("new_creation"), "creation_new") { naming = "new" }
                Pill(mt("import_midi"), "import_midi") { midiPicker.launch(arrayOf("audio/midi", "audio/x-midi", "audio/mid", "application/x-midi", "*/*")) }
            }
            Spacer(Modifier.height(8.dp))
            if (list.isEmpty()) Text(mt("no_creations"), color = TextDim, fontSize = 13.sp)
            for (c in list) CreationRow(c, current = c.id == s.id,
                onOpen = { MusicEditor.open(c); MusicEditor.tab = 2 },
                onDuplicate = { scope.launch { withContext(Dispatchers.IO) { MusicStore.duplicate(ctx, c, c.name + copySuffix) }; refresh++ } },
                onDelete = { deleting = c })
        }
        Spacer(Modifier.height(24.dp))
    }
    naming?.let { mode ->
        NameDialog(mt(if (mode == "new") "new_creation" else if (mode == "copy") "save_copy" else "rename"),
            when (mode) { "new" -> defaultName; "copy" -> s.name + copySuffix; else -> s.name }) { name ->
            naming = null
            if (name != null) when (mode) {
                "new" -> { MusicEditor.newCreation(name); MusicEditor.tab = 2 }
                "copy" -> scope.launch { val c = withContext(Dispatchers.IO) { MusicStore.duplicate(ctx, s, name) }; MusicEditor.open(c); refresh++ }
                else -> MusicEditor.edit { it.copy(name = name) }
            }
        }
    }
    deleting?.let { c ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(mt("delete_q")) }, text = { Text(c.name) },
            confirmButton = { TextButton(onClick = {
                deleting = null
                scope.launch {
                    withContext(Dispatchers.IO) { MusicStore.delete(ctx, c.id) }
                    if (c.id == MusicEditor.seq.id) MusicEditor.newCreation(defaultName)
                    refresh++
                }
            }, modifier = Modifier.testTag("delete_ok")) { Text(mt("delete")) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(mt("cancel")) } })
    }
    if (sending) SendDialog(onDismiss = { sending = false }) { projectId ->
        sending = false
        scope.musicJob("sending") {
            val id = withContext(Dispatchers.Default) { MusicStore.sendToProject(ctx, s, projectId, loops) }
            MusicPlayer.stopLoop()
            onOpenDaw(id)
        }
    }
}

@Composable
private fun CreationRow(c: Sequence, current: Boolean, onOpen: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val date = remember(c.updatedAt) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.updatedAt)) }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(if (current) Gold.copy(alpha = 0.12f) else Surface2)
        .clickable(onClick = onOpen).padding(10.dp).testTag("creation_${c.name}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${c.scale.name} · ${c.bpm.toInt()} BPM · ${c.notes.size} · $date", color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            Text("⋮", Modifier.clickable { menu = true }.padding(horizontal = 10.dp, vertical = 4.dp).testTag("creation_menu_${c.name}"), fontSize = 20.sp)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(mt("open")) }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text(mt("duplicate")) }, onClick = { menu = false; onDuplicate() }, modifier = Modifier.testTag("creation_duplicate"))
                DropdownMenuItem(text = { Text(mt("delete")) }, onClick = { menu = false; onDelete() }, modifier = Modifier.testTag("creation_delete"))
            }
        }
    }
}

@Composable
private fun SendDialog(onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val ctx = LocalContext.current
    var projects by remember { mutableStateOf<List<DawProject>?>(null) }
    LaunchedEffect(Unit) { projects = withContext(Dispatchers.IO) { DawStore.list(ctx) } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(mt("send_to_multitrack")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Pill(mt("send_new_project"), "send_new", selected = true, modifier = Modifier.fillMaxWidth()) { onPick(null) }
                Spacer(Modifier.height(8.dp))
                projects?.forEach { p ->
                    Pill(p.name, "send_project_${p.name}", modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) { onPick(p.id) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(mt("cancel")) } })
}

fun shareFile(ctx: android.content.Context, f: java.io.File, mime: String) {
    try {
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) { android.util.Log.w("MusicScreen", "share", e) }
}
