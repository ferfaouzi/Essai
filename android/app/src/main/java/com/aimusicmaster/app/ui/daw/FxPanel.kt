package com.aimusicmaster.app.ui.daw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.core.AutoTuneFx
import com.aimusicmaster.app.daw.core.CompressorFx
import com.aimusicmaster.app.daw.core.EQ_FREQS
import com.aimusicmaster.app.daw.core.Eq10Fx
import com.aimusicmaster.app.daw.core.FxSlot
import com.aimusicmaster.app.daw.core.FxType
import com.aimusicmaster.app.daw.core.ParamSpec
import com.aimusicmaster.app.ui.theme.Black
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Purple
import com.aimusicmaster.app.ui.theme.Surface1
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.delay
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Effect chain of a track (or the master, [trackId] null): add, bypass, reorder, remove, adjust. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FxChainPanel(trackId: String?, slots: List<FxSlot>) {
    var adding by remember { mutableStateOf(slots.isEmpty()) }
    Column(Modifier.fillMaxWidth()) {
        if (slots.isEmpty() && !adding) Text(tr("fx_empty"), color = TextDim)
        for ((i, s) in slots.withIndex()) FxCard(trackId, s, i, slots.size)
        Spacer(Modifier.height(8.dp))
        if (adding) {
            Text(tr("fx_add_title"), fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (type in FxType.MENU) {
                    OutlinedButton(onClick = { DawSession.addFx(trackId, type); adding = false },
                        modifier = Modifier.padding(vertical = 2.dp).testTag("add_fx_${type.name}")) {
                        Text(tr("fx_" + type.name.lowercase()), fontSize = 12.sp)
                    }
                }
            }
        } else {
            Button(onClick = { adding = true }, modifier = Modifier.testTag("fx_add"),
                colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text(tr("fx_add"))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FxCard(trackId: String?, s: FxSlot, index: Int, count: Int) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("fx_card_${s.type.name}"),
        colors = CardDefaults.cardColors(containerColor = Surface2)) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("fx_" + s.type.name.lowercase()), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                    color = if (s.enabled) Color.White else TextDim)
                Switch(checked = s.enabled, onCheckedChange = { DawSession.toggleFx(trackId, s.id) }, modifier = Modifier.testTag("fx_on_${s.type.name}"))
                IconButton(onClick = { DawSession.moveFx(trackId, s.id, -1) }, enabled = index > 0) { Icon(Icons.Filled.ArrowUpward, tr("up")) }
                IconButton(onClick = { DawSession.moveFx(trackId, s.id, 1) }, enabled = index < count - 1) { Icon(Icons.Filled.ArrowDownward, tr("down")) }
                IconButton(onClick = { DawSession.resetFx(trackId, s.id) }) { Icon(Icons.Filled.Refresh, tr("reset")) }
                IconButton(onClick = { DawSession.removeFx(trackId, s.id) }, modifier = Modifier.testTag("fx_remove_${s.type.name}")) { Icon(Icons.Filled.Delete, tr("delete")) }
            }
            Text(tr("fxd_" + s.type.name.lowercase()), fontSize = 12.sp, color = TextDim)
            if (s.type == FxType.EQ10) EqCurve(s)
            if (s.type == FxType.AUTOTUNE || s.type == FxType.PITCH_CORRECT) LivePitch(trackId, s.id)
            if (s.type == FxType.COMPRESSOR) LiveReduction(trackId, s.id)
            for (spec in s.type.params) {
                if (spec.choices > 0) {
                    Text(tr("p_" + spec.key), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (c in 0 until spec.choices) {
                            FilterChip(selected = s.p(spec.key).roundToInt() == c, onClick = { DawSession.setParam(trackId, s.id, spec.key, c.toFloat()) },
                                label = { Text(choiceLabel(spec.key, c), fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Gold, selectedLabelColor = Black))
                        }
                    }
                } else ParamSlider(trackId, s, spec)
            }
        }
    }
}

private val NOTES = listOf("Do", "Do#", "Ré", "Mi♭", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "Si♭", "Si")

@Composable
private fun choiceLabel(key: String, i: Int): String = when (key) {
    "key" -> NOTES[i]
    else -> tr("c_${key}_$i")
}

private fun label(spec: ParamSpec, v: Float, eq: Boolean): String {
    val num = when {
        spec.unit == "Hz" && v >= 1000 -> "%.1f k".format(v / 1000)
        spec.unit == "ms" || spec.unit == "Hz" -> "%.0f ".format(v)
        spec.unit == ":1" -> "%.1f".format(v)
        spec.unit.isEmpty() && spec.max <= 2f -> "${(v * 100).roundToInt()} %"
        else -> "%.1f ".format(v)
    }
    return if (eq) num + "dB" else num + spec.unit
}

@Composable
private fun ParamSlider(trackId: String?, s: FxSlot, spec: ParamSpec) {
    val v = s.p(spec.key)
    // sliders move in 0..1; logarithmic parameters (frequencies, times) are spread evenly in octaves
    fun toPos(x: Float) = if (spec.log) (ln(x / spec.min) / ln(spec.max / spec.min)) else (x - spec.min) / (spec.max - spec.min)
    fun fromPos(p: Float) = if (spec.log) spec.min * (spec.max / spec.min).pow(p) else spec.min + p * (spec.max - spec.min)
    val name = if (s.type == FxType.EQ10 && spec.key.startsWith("b")) {
        val f = EQ_FREQS[spec.key.drop(1).toInt()]; if (f >= 1000) "${(f / 1000).toInt()} kHz" else "${f.toInt()} Hz"
    } else tr("p_" + spec.key)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, fontSize = 12.sp, modifier = Modifier.width(92.dp))
        Slider(value = toPos(v).coerceIn(0f, 1f), onValueChange = { DawSession.setParam(trackId, s.id, spec.key, fromPos(it)) },
            modifier = Modifier.weight(1f).height(32.dp).testTag("param_${s.type.name}_${spec.key}"),
            colors = SliderDefaults.colors(thumbColor = Gold, activeTrackColor = Gold))
        Text(label(spec, v, s.type == FxType.EQ10), fontSize = 11.sp, color = TextDim, modifier = Modifier.width(64.dp).padding(start = 4.dp))
    }
}

@Composable
private fun EqCurve(s: FxSlot) {
    val freqs = remember { FloatArray(120) { 20f * 1000f.pow(it / 119f) } }
    val curve = remember(s) { Eq10Fx.curve(s, freqs) }
    Canvas(Modifier.fillMaxWidth().height(90.dp).padding(vertical = 6.dp).background(Black, RoundedCornerShape(6.dp))) {
        val mid = size.height / 2
        for (db in listOf(-12f, -6f, 6f, 12f)) {
            val y = mid - db / 15f * mid
            drawLine(Surface1, Offset(0f, y), Offset(size.width, y), 1f)
        }
        drawLine(TextDim.copy(alpha = 0.5f), Offset(0f, mid), Offset(size.width, mid), 1f)
        for (f in EQ_FREQS) {
            val x = (log10(f / 20f) / 3f) * size.width
            drawLine(Surface1, Offset(x, 0f), Offset(x, size.height), 1f)
        }
        val path = Path()
        curve.forEachIndexed { i, db ->
            val x = i / 119f * size.width; val y = mid - db.coerceIn(-15f, 15f) / 15f * mid
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Gold, style = Stroke(3f))
    }
}

/** Pitch heard by the Auto-Tune right now (while playing). */
@Composable
private fun LivePitch(trackId: String?, slot: String) {
    var hz by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(slot) {
        while (true) { hz = (DawSession.processor(trackId, slot) as? AutoTuneFx)?.detectedHz ?: 0f; delay(120) }
    }
    val txt = if (hz <= 0f) tr("pitch_none") else {
        val midi = 69 + 12 * ln(hz / 440f) / ln(2f)
        val n = midi.roundToInt()
        "%s%d  (%.0f Hz, %+d ct)".format(NOTES[((n % 12) + 12) % 12], n / 12 - 1, hz, ((midi - n) * 100).roundToInt())
    }
    Text(tr("pitch_live") + " " + txt, fontSize = 12.sp, color = Gold, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun LiveReduction(trackId: String?, slot: String) {
    var gr by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(slot) {
        while (true) { gr = (DawSession.processor(trackId, slot) as? CompressorFx)?.grDb ?: 0f; delay(100) }
    }
    Text(tr("gain_reduction") + " %.1f dB".format(gr), fontSize = 12.sp, color = Gold, modifier = Modifier.padding(vertical = 4.dp))
}
