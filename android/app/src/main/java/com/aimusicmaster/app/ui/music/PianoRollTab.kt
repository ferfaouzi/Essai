package com.aimusicmaster.app.ui.music

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.MNote
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.PurpleLight
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Piano-roll rows (high to low): the scale's notes, or every semitone plus the scale's quarter tones. */
fun rollRows(sc: MusicScale, all: Boolean): List<Float> {
    val lo = 36f; val hi = 96f
    val rows = if (!all) sc.pitchesBetween(lo, hi) else ((lo.toInt()..hi.toInt()).map { it.toFloat() } + sc.pitchesBetween(lo, hi)).distinctBy { (it * 4).roundToInt() }
    return rows.sortedDescending()
}

@Composable
fun PianoRollTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = MusicEditor.seq
    val sc = MusicEditor.scale
    var allRows by remember { mutableStateOf(false) }
    val rows = remember(sc, allRows) { rollRows(sc, allRows) }
    val sel = MusicEditor.selected
    val midiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.musicJob("importing") {
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(60) ?: "MIDI"
            val seq = withContext(Dispatchers.IO) { MusicStore.importMidi(ctx, uri, name, sc).also { MusicStore.save(ctx, it) } }
            MusicEditor.open(seq); MusicEditor.message = "midi_imported"
        }
    }
    Column(Modifier.fillMaxSize()) {
        // ----- toolbar
        Row(Modifier.fillMaxWidth().background(Surface1).horizontalScroll(rememberScrollState()).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("↶", "roll_undo", enabled = MusicEditor.canUndo) { MusicEditor.undo() }
            Pill("↷", "roll_redo", enabled = MusicEditor.canRedo) { MusicEditor.redo() }
            Pill("−", "bpm_down") { MusicEditor.edit("bpm") { it.copy(bpm = (it.bpm - 5).coerceAtLeast(40f)) } }
            Text("${s.bpm.toInt()} BPM", fontSize = 13.sp, modifier = Modifier.testTag("bpm_value"))
            Pill("+", "bpm_up") { MusicEditor.edit("bpm") { it.copy(bpm = (it.bpm + 5).coerceAtMost(240f)) } }
            Pill("−", "bars_down", enabled = s.bars > 1) { MusicEditor.edit("bars") { it.copy(bars = it.bars - 1) } }
            Text(mt("bars", s.bars), fontSize = 13.sp, modifier = Modifier.testTag("bars_value"))
            Pill("+", "bars_up", enabled = s.bars < 64) { MusicEditor.edit("bars") { it.copy(bars = it.bars + 1) } }
            for ((g, label) in listOf(1f to "1/4", 0.5f to "1/8", 0.25f to "1/16")) Pill(label, "grid_$label".replace("/", "_"), selected = MusicEditor.grid == g) { MusicEditor.grid = g }
            Pill(mt(if (allRows) "rows_all" else "rows_scale"), "rows_toggle") { allRows = !allRows }
            InstrumentPicker(s.instrument, "roll_instrument") { MusicEditor.instrument = it; MusicEditor.edit { x -> x.copy(instrument = it) } }
        }
        Row(Modifier.fillMaxWidth().background(Surface1).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            val has = sel.isNotEmpty()
            Pill(mt("select_all"), "roll_select_all") { MusicEditor.selected = s.notes.map { it.id }.toSet() }
            Pill(mt("copy"), "roll_copy", enabled = has) { MusicEditor.clipboard = s.notes.filter { it.id in sel } }
            Pill(mt("paste"), "roll_paste", enabled = MusicEditor.clipboard.isNotEmpty()) {
                val at = if (has) s.notes.filter { it.id in sel }.maxOf { it.end } else MusicPlayer.beat.value.let { floor(it / MusicEditor.grid) * MusicEditor.grid }
                var ids = emptySet<String>()
                MusicEditor.edit { x -> Melody.paste(x, MusicEditor.clipboard, at).also { ids = it.second }.first }
                MusicEditor.selected = ids
            }
            Pill(mt("duplicate"), "roll_duplicate", enabled = has) {
                val notes = s.notes.filter { it.id in sel }
                var ids = emptySet<String>()
                MusicEditor.edit { x -> Melody.paste(x, notes, notes.maxOf { it.end }).also { ids = it.second }.first }
                MusicEditor.selected = ids
            }
            Pill(mt("delete"), "roll_delete", enabled = has) { MusicEditor.edit { Melody.remove(it, sel) } }
            Pill(mt("quantize"), "roll_quantize", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.quantize(it, MusicEditor.grid, sel.ifEmpty { null }) } }
            Pill(mt("degree_down"), "roll_deg_down", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.transposeDegrees(it.copy(scale = sc), -1, sel.ifEmpty { null }) } }
            Pill(mt("degree_up"), "roll_deg_up", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.transposeDegrees(it.copy(scale = sc), 1, sel.ifEmpty { null }) } }
            Pill(mt("octave_minus"), "roll_oct_down", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.transpose(it, -12f, sel.ifEmpty { null }) } }
            Pill(mt("octave_plus"), "roll_oct_up", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.transpose(it, 12f, sel.ifEmpty { null }) } }
            Pill(mt("snap_scale"), "roll_snap", enabled = s.notes.isNotEmpty()) { MusicEditor.edit { Melody.snapToScale(it.copy(scale = sc)) } }
            Pill(mt("import_midi"), "roll_import") { midiPicker.launch(arrayOf("audio/midi", "audio/x-midi", "audio/mid", "application/x-midi", "*/*")) }
            Pill(mt("export_midi"), "roll_export", enabled = s.notes.isNotEmpty()) {
                scope.musicJob("exporting") {
                    val (f, uri) = withContext(Dispatchers.IO) { MusicStore.exportMidi(ctx, s) }
                    MusicEditor.message = if (uri != null) "midi_saved" else "midi_saved_app"
                    shareFile(ctx, f, "audio/midi")
                }
            }
        }
        if (sel.size == 1) s.notes.firstOrNull { it.id in sel }?.let { n ->
            Row(Modifier.fillMaxWidth().background(Surface1).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(mt("note_info", noteLabel(n.pitch, true), (n.velocity * 127).roundToInt()), fontSize = 12.sp, color = TextDim,
                    modifier = Modifier.width(150.dp).testTag("note_info"))
                Slider(n.velocity, { v -> MusicEditor.edit("vel") { Melody.update(it, n.id) { x -> x.copy(velocity = v) } } }, valueRange = 0.05f..1f,
                    modifier = Modifier.weight(1f).testTag("velocity"), colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
            }
        }
        Text(mt("roll_hint"), color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        RollGrid(rows, Modifier.weight(1f))
    }
}

@Composable
private fun RollGrid(rows: List<Float>, modifier: Modifier) {
    val s = MusicEditor.seq
    val beat by MusicPlayer.beat.collectAsStateCompat()
    val looping by MusicPlayer.looping.collectAsStateCompat()
    val density = LocalDensity.current
    val rowH = 26.dp; val beatW = 72.dp; val labelW = 56.dp
    val vScroll = rememberScrollState(); val hScroll = rememberScrollState()
    // start around the melody (or middle C)
    LaunchedEffect(rows) {
        val target = s.notes.maxByOrNull { it.pitch }?.pitch ?: 72f
        val idx = rows.indexOfFirst { it <= target + 0.01f }.coerceAtLeast(0)
        vScroll.scrollTo(with(density) { (rowH * idx).roundToPx() } - 60)
    }
    val totalBeats = s.lengthBeats
    Row(modifier.fillMaxWidth().background(Color(0xFF0C0C12))) {
        // pitch labels (scroll with the grid)
        Column(Modifier.width(labelW).verticalScroll(vScroll, enabled = false)) {
            for (p in rows) {
                val inScale = MusicEditor.scale.contains(p)
                Box(Modifier.size(labelW, rowH).background(if (abs(p - Math.round(p)) > 0.1f) Color(0xFF0F2A33) else if (isBlack(p)) Color(0xFF15151C) else Surface2)
                    .pointerInput(p) { awaitEachGesture { awaitFirstDown(); val k = keyOn(p); while (true) { val e = awaitPointerEvent(); if (e.changes.none { it.pressed }) break }; keyOff(k) } },
                    contentAlignment = Alignment.CenterStart) {
                    Text(MusicScale.noteName(p, MusicEditor.solfege, true), fontSize = 10.sp, color = if (inScale) Gold else TextDim, modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
        Box(Modifier.weight(1f).verticalScroll(vScroll).horizontalScroll(hScroll)) {
            val w = beatW * totalBeats; val h = rowH * rows.size
            Canvas(Modifier.size(w, h).testTag("piano_roll").pointerInput(rows, s.bpm, s.bars) { rollGestures(rows, rowH.toPx(), beatW.toPx()) }) {
                val rh = rowH.toPx(); val bw = beatW.toPx()
                rows.forEachIndexed { i, p ->
                    val c = if (abs(p - Math.round(p)) > 0.1f) Color(0xFF0E2026) else if (isBlack(p)) Color(0xFF111118) else Color(0xFF181822)
                    drawRect(c, Offset(0f, i * rh), Size(size.width, rh))
                    if (MusicEditor.scale.contains(p) && abs(((p - MusicEditor.scale.tonic) % 12f + 12f) % 12f) < 0.05f) drawRect(Gold.copy(alpha = 0.07f), Offset(0f, i * rh), Size(size.width, rh))
                    drawLine(Color(0x22FFFFFF), Offset(0f, (i + 1) * rh), Offset(size.width, (i + 1) * rh))
                }
                val g = MusicEditor.grid
                var b = 0f
                while (b <= totalBeats + 1e-3f) {
                    val x = b * bw
                    val bar = abs(b / s.beatsPerBar - Math.round(b / s.beatsPerBar)) < 1e-3f
                    val whole = abs(b - Math.round(b)) < 1e-3f
                    drawLine(if (bar) Color(0x88FFFFFF) else if (whole) Color(0x40FFFFFF) else Color(0x18FFFFFF), Offset(x, 0f), Offset(x, size.height), strokeWidth = if (bar) 2f else 1f)
                    b += g
                }
                val paint = android.graphics.Paint().apply { isAntiAlias = true; color = android.graphics.Color.BLACK; textSize = 9.sp.toPx() }
                for (n in s.notes) {
                    val idx = nearestRow(rows, n.pitch)
                    val sel = n.id in MusicEditor.selected
                    val base = if (n.voice == 1) PurpleLight else Gold
                    val col = base.copy(alpha = 0.45f + 0.55f * n.velocity)
                    val x = n.start * bw; val y = idx * rh
                    drawRoundRect(col, Offset(x + 1, y + 2), Size(max(4f, n.length * bw - 2), rh - 4), CornerRadius(5f))
                    if (sel) drawRoundRect(Color.White, Offset(x + 1, y + 2), Size(max(4f, n.length * bw - 2), rh - 4), CornerRadius(5f), style = Stroke(3f))
                    if (n.length * bw > 30) drawContext.canvas.nativeCanvas.drawText(MusicScale.noteName(n.pitch, MusicEditor.solfege), x + 5, y + rh * 0.68f, paint)
                }
                if (looping) { val x = beat * bw; drawLine(Color(0xFF22D3EE), Offset(x, 0f), Offset(x, size.height), strokeWidth = 3f) }
            }
        }
    }
}

private fun isBlack(p: Float) = MusicScale.NAMES_INT[Math.floorMod(Math.round(p), 12)].length > 1
fun nearestRow(rows: List<Float>, p: Float): Int { var best = 0; var d = Float.MAX_VALUE; rows.forEachIndexed { i, r -> val dd = abs(r - p); if (dd < d) { d = dd; best = i } }; return best }

/**
 * Tap on empty space: new note (one grid step long, at least an eighth) and hear it. Tap on a note: select it (tap
 * again: deselect). Drag a note: move it in time and pitch; drag its right end: change its length. Dragging the
 * empty grid scrolls.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.rollGestures(rows: List<Float>, rh: Float, bw: Float) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val s = MusicEditor.seq
        val pos = down.position
        val row = (pos.y / rh).toInt().coerceIn(0, rows.size - 1)
        val beatAt = pos.x / bw
        val hit = s.notes.lastOrNull { n -> nearestRow(rows, n.pitch) == row && beatAt >= n.start && beatAt <= n.end }
        val g = MusicEditor.grid
        val slop = viewConfiguration.touchSlop
        if (hit == null) {
            // a tap adds a note; a drag is left to the scroll containers
            var moved = false
            while (true) {
                val e = awaitPointerEvent()
                val c = e.changes.firstOrNull { it.id == down.id } ?: break
                if ((c.position - pos).getDistance() > slop) moved = true
                if (!c.pressed) break
            }
            if (!moved) {
                if (MusicEditor.selected.isNotEmpty()) { MusicEditor.selected = emptySet(); return@awaitEachGesture }
                val start = floor(beatAt / g) * g
                if (start >= s.lengthBeats) return@awaitEachGesture
                val n = MNote(start = start, length = minOf(max(g, 0.5f), s.lengthBeats - start), pitch = rows[row])
                MusicEditor.edit { Melody.add(it, n) }
                MusicEditor.selected = setOf(n.id)
                MusicPlayer.preview(s.instrument, listOf(n.pitch), 0.4f)
            }
            return@awaitEachGesture
        }
        down.consume()
        val resize = beatAt > hit.end - minOf(hit.length * 0.3f, 0.35f)
        var dragged = false
        var total = Offset.Zero
        while (true) {
            val e = awaitPointerEvent()
            val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if (!c.pressed) break
            total += c.positionChange()
            c.consume()
            if (!dragged && total.getDistance() < slop) continue
            dragged = true
            MusicEditor.edit("drag-${hit.id}") { x ->
                Melody.update(x, hit.id) { n ->
                    if (resize) n.copy(length = max(g, Math.round((hit.length + total.x / bw) / g) * g))
                    else {
                        val nr = (nearestRow(rows, hit.pitch) + (total.y / rh).roundToInt()).coerceIn(0, rows.size - 1)
                        n.copy(start = max(0f, Math.round((hit.start + total.x / bw) / g) * g), pitch = rows[nr])
                    }
                }
            }
        }
        if (!dragged) {
            MusicEditor.selected = if (hit.id in MusicEditor.selected) MusicEditor.selected - hit.id else setOf(hit.id)
            MusicPlayer.preview(s.instrument, listOf(hit.pitch), 0.4f)
        } else MusicEditor.selected = setOf(hit.id)
    }
}
