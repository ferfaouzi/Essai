package com.aimusicmaster.app.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.music.core.compareScales
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Name of a pitch in the user's choice of notation. */
fun noteLabel(p: Float, octave: Boolean = false) = MusicScale.noteName(p, MusicEditor.solfege, octave)

/** Changes the current scale; edits of a built-in scale become a new scale of "Mes gammes" (the original stays). */
fun editScale(ctx: android.content.Context, f: (MusicScale) -> MusicScale, suffix: String) {
    val cur = MusicEditor.scale
    val n = f(cur)
    if (n == cur) return
    val base = if (cur.builtIn) n.copy(name = cur.name + suffix) else n
    val saved = try { MusicStore.saveScale(ctx, base) } catch (e: Exception) { MusicEditor.message = "save_failed"; return }
    MusicEditor.reloadScales()
    MusicEditor.selectScale(saved)
}

@Composable
fun ScalesTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sc = MusicEditor.scale
    val families = listOf("all", "western", "modes", "maqam", "maghreb", "custom")
    var family by remember { mutableStateOf("all") }
    var editing by MusicEditor.scaleEditing
    var selNote by remember { mutableStateOf(-1) }
    var selInterval by remember { mutableStateOf(-1) }
    var adding by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var compareWith by remember { mutableStateOf<MusicScale?>(null) }
    var compareMenu by remember { mutableStateOf(false) }
    val suffix = mt("custom_suffix")
    fun edit(f: (MusicScale) -> MusicScale) = editScale(ctx, f, suffix)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Section(mt("choose_scale")) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (f in families) Pill(mt("family_$f"), "family_$f", selected = family == f) { family = f }
            }
            Spacer(Modifier.height(8.dp))
            val shown = MusicEditor.scales.filter { family == "all" || it.family == family }
            if (shown.isEmpty()) Text(mt("no_custom_scales"), color = TextDim, fontSize = 13.sp)
            Pills {
                for (s in shown) Pill(s.name, "scale_${s.name}", selected = s.id == sc.id) { MusicEditor.selectScale(s); selNote = -1; selInterval = -1 }
            }
        }

        Section(sc.name) {
            Text(mt("scale_summary", noteLabel(sc.tonic + 60f), sc.size, mt("family_${sc.family}")), color = TextDim, fontSize = 12.sp,
                modifier = Modifier.testTag("scale_summary"))
            Spacer(Modifier.height(8.dp))
            // the notes: degree, name in both notations, frequency
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0 until sc.size) {
                    val p = sc.pitch(i, 4)
                    Column(Modifier.width(74.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (selNote == i) Gold.copy(alpha = 0.25f) else Surface2)
                        .clickable { selNote = if (selNote == i) -1 else i; MusicPlayer.preview(MusicEditor.instrument, listOf(p), 0.7f) }
                        .padding(6.dp).testTag("note_$i"), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${i + 1}", color = TextDim, fontSize = 11.sp)
                        Text(MusicScale.noteName(p, solfege = true), fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center)
                        Text(MusicScale.noteName(p, solfege = false, octave = true), fontSize = 12.sp, color = Gold)
                        Text(String.format(Locale.US, "%.1f Hz", MusicScale.frequency(p)), fontSize = 10.sp, color = TextDim)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(mt("intervals"), color = TextDim, fontSize = 12.sp)
            Pills {
                sc.intervals.forEachIndexed { i, iv ->
                    Pill(MusicScale.intervalText(iv) + " " + mt("tone_short"), "interval_$i", selected = selInterval == i) { selInterval = if (selInterval == i) -1 else i }
                }
            }
            Spacer(Modifier.height(8.dp))
            Pills {
                Pill(mt("listen_scale"), "listen_scale", selected = true) {
                    val up = (0..sc.size).map { sc.pitch(it, 4) }
                    MusicPlayer.preview(MusicEditor.instrument, up + up.reversed().drop(1), stagger = 0.32f)
                }
                Pill(mt("edit_scale"), "edit_scale", selected = editing) { editing = !editing; android.util.Log.d("MusicUi", "editing=$editing") }
                Pill(mt("use_for_melody"), "use_for_melody") {
                    MusicEditor.edit { Melody.changeScale(it, sc) }
                    MusicEditor.message = "melody_rescaled"
                }
            }
        }

        if (editing) Section(mt("edit_scale")) {
            Text(mt("tonic"), color = TextDim, fontSize = 12.sp)
            Pills { for (pc in 0 until 12) Pill(noteLabel(60f + pc), "tonic_$pc", selected = kotlin.math.abs(sc.tonic - pc) < 0.01f) { edit { it.withTonic(pc.toFloat()) } } }
            Spacer(Modifier.height(8.dp))
            Text(mt("transpose"), color = TextDim, fontSize = 12.sp)
            Pills {
                Pill("−½ " + mt("tone_short"), "transpose_m1") { edit { it.transpose(-1f) } }
                Pill("−¼ " + mt("tone_short"), "transpose_mq") { edit { it.transpose(-0.5f) } }
                Pill("+¼ " + mt("tone_short"), "transpose_pq") { edit { it.transpose(0.5f) } }
                Pill("+½ " + mt("tone_short"), "transpose_p1") { edit { it.transpose(1f) } }
            }
            Spacer(Modifier.height(8.dp))
            if (selNote > 0) {
                Text(mt("selected_note", selNote + 1, noteLabel(sc.pitch(selNote))), color = TextDim, fontSize = 12.sp)
                Pills {
                    Pill("−½", "note_down") { edit { it.moveNote(selNote, -1f) } }
                    Pill("−¼", "note_down_q") { edit { it.moveNote(selNote, -0.5f) } }
                    Pill("+¼", "note_up_q") { edit { it.moveNote(selNote, 0.5f) } }
                    Pill("+½", "note_up") { edit { it.moveNote(selNote, 1f) } }
                    Pill(mt("remove_note"), "note_remove", enabled = sc.size > 2) { edit { it.removeNote(selNote) }; selNote = -1 }
                }
            } else Text(mt(if (selNote == 0) "tonic_fixed" else "pick_note_hint"), color = TextDim, fontSize = 12.sp)
            if (selInterval >= 0 && selInterval < sc.size - 1) {
                Spacer(Modifier.height(8.dp))
                Text(mt("selected_interval", selInterval + 1, MusicScale.intervalText(sc.intervals[selInterval])), color = TextDim, fontSize = 12.sp)
                Pills {
                    val cur = sc.intervals[selInterval]
                    Pill("−¼ " + mt("tone_short"), "interval_down") { edit { it.setInterval(selInterval, cur - 0.5f) } }
                    Pill("+¼ " + mt("tone_short"), "interval_up") { edit { it.setInterval(selInterval, cur + 0.5f) } }
                }
            }
            Spacer(Modifier.height(8.dp))
            Pills {
                Pill(mt("add_note"), "add_note") { adding = true }
                Pill(mt("save_as_mine"), "save_scale") { naming = "save" }
                if (!sc.builtIn) {
                    Pill(mt("rename"), "rename_scale") { naming = "rename" }
                    Pill(mt("delete"), "delete_scale") { deleting = true }
                }
            }
            Text(mt("edit_hint"), color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }

        Section(mt("compare")) {
            androidx.compose.foundation.layout.Box {
                Pill(compareWith?.name ?: mt("compare_pick"), "compare_pick") { compareMenu = true }
                DropdownMenu(expanded = compareMenu, onDismissRequest = { compareMenu = false }) {
                    for (s in MusicEditor.scales) if (s.id != sc.id) DropdownMenuItem(text = { Text(s.name) }, onClick = { compareWith = s; compareMenu = false },
                        modifier = Modifier.testTag("compare_${s.name}"))
                }
            }
            compareWith?.let { b ->
                val c = compareScales(sc, b)
                fun names(l: List<Float>) = if (l.isEmpty()) "—" else l.joinToString("  ") { noteLabel(60f + it) }
                Spacer(Modifier.height(8.dp))
                Text(mt("common_notes") + " : " + names(c.common), fontSize = 13.sp, modifier = Modifier.testTag("compare_common"))
                Text(mt("only_in", sc.name) + " : " + names(c.onlyA), fontSize = 13.sp, color = Gold)
                Text(mt("only_in", b.name) + " : " + names(c.onlyB), fontSize = 13.sp, color = TextDim)
                Spacer(Modifier.height(6.dp))
                Pill(mt("listen_other"), "compare_listen") {
                    val up = (0..b.size).map { b.pitch(it, 4) }
                    MusicPlayer.preview(MusicEditor.instrument, up, stagger = 0.3f)
                }
            }
        }
        Section(mt("notation")) {
            Pills {
                Pill("Do Ré Mi", "notation_solfege", selected = MusicEditor.solfege) { MusicEditor.solfege = true }
                Pill("C D E", "notation_letters", selected = !MusicEditor.solfege) { MusicEditor.solfege = false }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (adding) AlertDialog(onDismissRequest = { adding = false }, title = { Text(mt("add_note")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(mt("add_note_hint"), color = TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Pills {
                    for (q in 1 until 24) {
                        val off = q * 0.5f
                        if (sc.steps.any { kotlin.math.abs(it - off) < 0.05f }) continue
                        Pill(noteLabel(60f + sc.tonic + off), "add_${q}") { edit { it.addNote(off) }; adding = false }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { adding = false }) { Text(mt("cancel")) } })

    naming?.let { mode ->
        NameDialog(mt(if (mode == "save") "save_as_mine" else "rename"), if (mode == "save" && sc.builtIn) sc.name + suffix else sc.name) { name ->
            naming = null
            if (name != null) scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    if (mode == "save") MusicStore.saveScale(ctx, sc.copy(id = java.util.UUID.randomUUID().toString().take(12), builtIn = false, name = name))
                    else MusicStore.saveScale(ctx, sc.withName(name))
                }
                MusicEditor.reloadScales(); MusicEditor.selectScale(saved); MusicEditor.message = "scale_saved"
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(mt("delete_scale_q")) }, text = { Text(sc.name) },
        confirmButton = { TextButton(onClick = {
            deleting = false
            scope.launch {
                withContext(Dispatchers.IO) { MusicStore.deleteScale(ctx, sc.id) }
                MusicEditor.reloadScales(); MusicEditor.selectScale(MusicScale.BUILT_IN[0])
            }
        }, modifier = Modifier.testTag("delete_scale_ok")) { Text(mt("delete")) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(mt("cancel")) } })
}

