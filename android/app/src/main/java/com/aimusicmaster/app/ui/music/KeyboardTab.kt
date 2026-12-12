package com.aimusicmaster.app.ui.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.core.MNote
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Melody recording from the keyboard: notes get their start and length in beats from the loop playhead when the
 * loop plays, else from the time since recording started (at the creation's tempo).
 */
object KeyRecorder {
    private var t0 = 0L
    private val open = HashMap<Int, Pair<Float, Float>>()   // key -> (start beat, pitch)
    /** Presses and releases seen while recording (shown by the device test when a note is missing). */
    var presses = 0; private set
    var releases = 0; private set

    fun start() { t0 = System.nanoTime(); open.clear(); MusicEditor.recording = true }
    fun stop() { MusicEditor.recording = false; open.clear() }

    private fun nowBeat(): Float {
        val s = MusicEditor.seq
        return if (MusicPlayer.looping.value) MusicPlayer.beat.value
        else (System.nanoTime() - t0) / 1e9f * s.bpm / 60f
    }

    fun down(key: Int, pitch: Float) { if (MusicEditor.recording) { presses++; open[key] = nowBeat() to pitch } }

    fun up(key: Int) {
        val (start, pitch) = open.remove(key) ?: return
        releases++
        var end = nowBeat()
        if (end < start) end += MusicEditor.seq.lengthBeats    // the loop wrapped while the key was held
        val len = max(1f / 16, end - start)
        MusicEditor.edit("rec") { s ->
            val need = ceil((start + len) / s.beatsPerBar).toInt().coerceAtMost(64)
            Melody.add(s.copy(bars = max(s.bars, need)), MNote(start = (start * 1000).toInt() / 1000f, length = len, pitch = pitch, velocity = 0.8f))
        }
    }
}

fun keyOn(pitch: Float): Int {
    val k = MusicPlayer.noteOn(MusicEditor.instrument, pitch)
    KeyRecorder.down(k, pitch)
    return k
}

fun keyOff(k: Int) { MusicPlayer.noteOff(k); KeyRecorder.up(k) }

@Composable
fun KeyboardTab() {
    val sc = MusicEditor.scale
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Section(mt("tab_keyboard")) {
            Pills {
                InstrumentPicker(MusicEditor.instrument, "kb_instrument") { MusicEditor.instrument = it; MusicEditor.edit { s -> s.copy(instrument = it) } }
                Pill("−", "octave_down", enabled = MusicEditor.octave > 1) { MusicEditor.octave-- }
                Text(mt("octave", MusicEditor.octave), Modifier.padding(top = 8.dp).testTag("octave_value"), fontSize = 13.sp)
                Pill("+", "octave_up", enabled = MusicEditor.octave < 6) { MusicEditor.octave++ }
                Pill(if (MusicEditor.solfege) "Do Ré Mi" else "C D E", "kb_notation") { MusicEditor.solfege = !MusicEditor.solfege }
                Pill(if (MusicEditor.recording) "● " + mt("rec_stop") else "● " + mt("rec_start"), "kb_record", selected = MusicEditor.recording) {
                    if (MusicEditor.recording) { KeyRecorder.stop(); MusicEditor.message = "rec_done" } else KeyRecorder.start()
                }
            }
            Text(mt(if (MusicEditor.recording) "rec_hint_on" else "kb_hint"), color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Box(Modifier.padding(horizontal = 6.dp).horizontalScroll(rememberScrollState())) {
            PianoKeyboard(lowest = 12 * (MusicEditor.octave + 1), octaves = 2, scale = sc)
        }
        Section(mt("scale_pads", sc.name)) {
            Text(mt("scale_pads_hint"), color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            ScalePads(sc)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** White and black keys over [octaves] octaves from MIDI [lowest] (a C); notes of [scale] are marked. Multi-touch. */
@Composable
fun PianoKeyboard(lowest: Int, octaves: Int, scale: MusicScale) {
    val pressed = remember { mutableStateMapOf<Int, Int>() }   // midi -> player key
    val whiteW = 46.dp; val h = 190.dp
    val whites = (0 until octaves * 12 + 1).map { lowest + it }.filter { MusicScale.NAMES_INT[it % 12].length == 1 }
    val solfege = MusicEditor.solfege
    Canvas(Modifier.size(whiteW * whites.size, h).testTag("piano_keyboard").pointerInput(lowest, octaves) {
        val ww = whiteW.toPx(); val bw = ww * 0.62f; val bh = size.height * 0.6f
        fun keyAt(o: Offset): Int? {
            val wi = (o.x / ww).toInt().coerceIn(0, whites.size - 1)
            val w = whites[wi]
            if (o.y < bh) {
                // black key to the right or left of this white key?
                val right = w + 1
                if (MusicScale.NAMES_INT[right % 12].length > 1 && o.x > (wi + 1) * ww - bw / 2 && right <= lowest + octaves * 12) return right
                val left = w - 1
                if (left >= lowest && MusicScale.NAMES_INT[left % 12].length > 1 && o.x < wi * ww + bw / 2) return left
            }
            return w
        }
        val held = HashMap<PointerId, Int>()
        awaitPointerEventScope {
            while (true) {
                val ev = awaitPointerEvent()
                for (c in ev.changes) {
                    val now = if (c.pressed) keyAt(c.position) else null
                    val before = held[c.id]
                    if (now != before) {
                        before?.let { m -> pressed.remove(m)?.let { keyOff(it) }; held.remove(c.id) }
                        if (now != null && pressed[now] == null) { pressed[now] = keyOn(now.toFloat()); held[c.id] = now }
                    }
                    c.consume()
                }
            }
        }
    }) {
        val ww = whiteW.toPx(); val bw = ww * 0.62f; val bh = size.height * 0.6f
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER; textSize = 11.sp.toPx() }
        whites.forEachIndexed { i, m ->
            val x = i * ww
            drawRect(if (pressed.containsKey(m)) Gold else Color(0xFFF2F2F2), Offset(x + 1, 0f), Size(ww - 2, size.height))
            if (scale.contains(m.toFloat())) drawCircle(if (abs(((m - scale.tonic) % 12 + 12) % 12) < 0.01f) Color(0xFFB8860B) else Gold.copy(alpha = 0.8f), ww * 0.16f, Offset(x + ww / 2, size.height - ww * 0.95f))
            paint.color = android.graphics.Color.DKGRAY
            drawContext.canvas.nativeCanvas.drawText(MusicScale.noteName(m.toFloat(), solfege), x + ww / 2, size.height - 10.dp.toPx(), paint)
            if (m % 12 == 0) { paint.color = android.graphics.Color.GRAY; drawContext.canvas.nativeCanvas.drawText("${m / 12 - 1}", x + ww / 2, size.height - 26.dp.toPx(), paint) }
        }
        whites.forEachIndexed { i, m ->
            val b = m + 1
            if (MusicScale.NAMES_INT[b % 12].length > 1 && b <= lowest + octaves * 12) {
                val x = (i + 1) * ww - bw / 2
                drawRect(if (pressed.containsKey(b)) Gold else Color(0xFF1B1B22), Offset(x, 0f), Size(bw, bh))
                drawRect(Color(0x55FFFFFF), Offset(x, 0f), Size(bw, bh), style = Stroke(1f))
                if (scale.contains(b.toFloat())) drawCircle(Gold, bw * 0.2f, Offset(x + bw / 2, bh - bw * 0.55f))
            }
        }
        // quarter tones of the scale (not on a piano key): a small mark between the two keys
        for (o in 0 until octaves) for (st in scale.steps) {
            val p = 12 * (lowest / 12 + o) + scale.tonic + st
            if (abs(p - Math.round(p)) < 0.1f) continue
            val lowKey = kotlin.math.floor(p).toInt()
            val wi = whites.indexOfFirst { it >= lowKey }.coerceAtLeast(0)
            drawCircle(Color(0xFF22D3EE), 5.dp.toPx(), Offset(wi * ww, bh + 12.dp.toPx()))
        }
    }
}

/** One pad per note of the scale (exact pitches, quarter tones included) over two octaves. */
@Composable
fun ScalePads(sc: MusicScale) {
    val pressed = remember { mutableStateMapOf<Int, Int>() }
    val degrees = (0..sc.size * 2)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (d in degrees) {
            val p = sc.pitch(d, MusicEditor.octave)
            Column(Modifier.width(58.dp).height(86.dp).clip(RoundedCornerShape(10.dp))
                .background(if (pressed.containsKey(d)) Gold else if (d % sc.size == 0) Gold.copy(alpha = 0.3f) else Surface2)
                .testTag("pad_$d")
                .pointerInput(p) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val down = ev.changes.any { it.pressed }
                            if (down && !pressed.containsKey(d)) pressed[d] = keyOn(p)
                            if (!down) pressed.remove(d)?.let { keyOff(it) }
                            ev.changes.forEach { it.consume() }
                        }
                    }
                }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(MusicScale.noteName(p, MusicEditor.solfege), fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    color = if (pressed.containsKey(d)) Color.Black else Color.White)
                Text("${d % sc.size + 1}", fontSize = 11.sp, color = if (pressed.containsKey(d)) Color.Black else TextDim)
            }
        }
    }
}

