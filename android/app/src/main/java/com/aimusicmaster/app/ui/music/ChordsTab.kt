package com.aimusicmaster.app.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.ui.theme.Gold
import com.aimusicmaster.app.ui.theme.Surface2
import com.aimusicmaster.app.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ROMAN = arrayOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII")

@Composable
fun ChordsTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sc = MusicEditor.scale
    val s = MusicEditor.seq
    var sevenths by remember { mutableStateOf(false) }
    var progression by remember { mutableStateOf<List<Int>>(emptyList()) }
    var targetMenu by remember { mutableStateOf(false) }
    val chords = remember(sc, sevenths) { Melody.chords(sc, 3, sevenths) }
    val hasMelody = s.notes.any { it.voice == 0 }
    val variantNames = Melody.VARIANTS.map { mt(it) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Section(mt("chords_of", sc.name)) {
            Pills {
                Pill(mt("triads"), "chords_triads", selected = !sevenths) { sevenths = false }
                Pill(mt("sevenths"), "chords_sevenths", selected = sevenths) { sevenths = true }
                InstrumentPicker(s.chordInstrument, "chord_instrument") { MusicEditor.edit { x -> x.copy(chordInstrument = it) } }
            }
            Spacer(Modifier.height(8.dp))
            if (chords.isEmpty()) Text(mt("no_chords"), color = TextDim, fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in chords) {
                    Column(Modifier.width(92.dp).clip(RoundedCornerShape(10.dp)).background(Surface2)
                        .clickable { MusicPlayer.preview(s.chordInstrument, c.pitches, 1.2f); progression = (progression + c.degree).takeLast(16) }
                        .padding(8.dp).testTag("chord_${c.degree}"), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(ROMAN.getOrElse(c.degree) { "${c.degree + 1}" }, color = TextDim, fontSize = 11.sp)
                        Text(c.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Gold)
                        Text(c.pitches.joinToString(" ") { noteLabel(it) }, fontSize = 10.sp, color = TextDim)
                        Text(mt("q_${c.quality}"), fontSize = 10.sp)
                    }
                }
            }
            Text(mt("chords_hint"), color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }

        Section(mt("progression")) {
            Text(if (progression.isEmpty()) mt("progression_empty") else progression.joinToString(" – ") { d -> chords.getOrNull(d)?.name ?: "?" },
                fontSize = 14.sp, modifier = Modifier.testTag("progression_text"))
            Spacer(Modifier.height(6.dp))
            Text(mt("presets"), color = TextDim, fontSize = 12.sp)
            Pills {
                for ((label, p) in listOf("I–IV–V–I" to listOf(0, 3, 4, 0), "I–V–VI–IV" to listOf(0, 4, 5, 3), "I–VI–IV–V" to listOf(0, 5, 3, 4),
                    "I–VII–VI–V" to listOf(0, 6, 5, 4), "I–II–I" to listOf(0, 1, 0, 0))) {
                    if (p.all { it < chords.size }) Pill(label, "preset_$label") { progression = p }
                }
            }
            Spacer(Modifier.height(6.dp))
            Pills {
                Pill(mt("place_progression"), "place_progression", enabled = progression.isNotEmpty() && chords.isNotEmpty(), selected = true) {
                    MusicEditor.edit { Melody.addProgression(it.copy(scale = sc), progression) }
                    MusicEditor.message = "chords_added"
                }
                Pill(mt("clear_progression"), "clear_progression", enabled = progression.isNotEmpty()) { progression = emptyList() }
                Pill(mt("remove_chords"), "remove_chords", enabled = s.notes.any { it.voice == 1 }) {
                    MusicEditor.edit { x -> Melody.remove(x, x.notes.filter { it.voice == 1 }.map { it.id }.toSet()) }
                }
            }
        }

        Section(mt("harmony")) {
            Pills {
                Pill(mt("harmonize"), "harmonize", enabled = hasMelody, selected = true) {
                    MusicEditor.edit { Melody.harmonize(it.copy(scale = sc)) }; MusicEditor.message = "harmonized"
                }
                Pill(mt("third_below"), "third_below", enabled = hasMelody) { MusicEditor.edit { Melody.addThirds(it.copy(scale = sc), true) } }
                Pill(mt("third_above"), "third_above", enabled = hasMelody) { MusicEditor.edit { Melody.addThirds(it.copy(scale = sc), false) } }
            }
            if (!hasMelody) Text(mt("need_melody"), color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }

        Section(mt("transform")) {
            Text(mt("change_scale_hint", s.scale.name), color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Box {
                Pill(mt("change_scale"), "change_scale", enabled = hasMelody) { targetMenu = true }
                DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                    for (t in MusicEditor.scales) DropdownMenuItem(text = { Text(t.name) }, modifier = Modifier.testTag("target_${t.name}"), onClick = {
                        targetMenu = false
                        MusicEditor.edit { Melody.changeScale(it, t) }; MusicEditor.selectScale(t); MusicEditor.message = "melody_rescaled"
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(mt("colour"), color = TextDim, fontSize = 12.sp)
            Pills {
                for ((k, name) in listOf("colour_bright" to "Majeur", "colour_dark" to "Mineur naturel", "colour_oriental" to "Maqâm Hijaz",
                    "colour_rast" to "Maqâm Rast", "colour_bayati" to "Maqâm Bayati", "colour_dreamy" to "Lydien")) {
                    val t = MusicScale.BUILT_IN.first { it.name == name }
                    Pill(mt(k), k, enabled = hasMelody) {
                        val target = t.withTonic(s.scale.tonic)
                        MusicEditor.edit { Melody.recolor(it, t) }; MusicEditor.selectScale(target); MusicEditor.message = "melody_rescaled"
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(mt("variants_hint"), color = TextDim, fontSize = 12.sp)
            Pills {
                variantNames.forEachIndexed { i, label ->
                    Pill(label, Melody.VARIANTS[i], enabled = hasMelody) {
                        scope.musicJob("working") {
                            val v = Melody.variant(s, i, (System.currentTimeMillis() % 1000).toInt())
                                .copy(name = s.name + " – " + label)
                            withContext(Dispatchers.IO) { MusicStore.save(ctx, v) }
                            MusicEditor.open(v); MusicEditor.message = "variant_created"
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Pills {
                InstrumentPicker(s.instrument, "transform_instrument") { MusicEditor.instrument = it; MusicEditor.edit { x -> x.copy(instrument = it) } }
                Pill(mt("listen_melody"), "listen_melody", enabled = s.notes.isNotEmpty(), selected = true) { MusicPlayer.playLoop(MusicEditor.seq) }
                Pill(mt("restore_original"), "transform_restore") { MusicEditor.message = if (MusicEditor.restoreOriginal()) "restored" else "no_original" }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
