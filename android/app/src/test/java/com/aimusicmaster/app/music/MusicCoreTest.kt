package com.aimusicmaster.app.music

import com.aimusicmaster.app.music.core.MNote
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.Midi
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.music.core.SeqRender
import com.aimusicmaster.app.music.core.Sequence
import com.aimusicmaster.app.music.core.compareScales
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class MusicCoreTest {
    private fun scale(name: String) = MusicScale.BUILT_IN.first { it.name == name }
    private val major = scale("Majeur")
    private val hijaz = scale("Maqâm Hijaz")
    private val rast = scale("Maqâm Rast")

    @Test fun builtInsAreValid() {
        assertTrue(MusicScale.BUILT_IN.size >= 30)
        assertEquals(MusicScale.BUILT_IN.size, MusicScale.BUILT_IN.map { it.id }.toSet().size)
        for (s in MusicScale.BUILT_IN) {
            assertEquals(s.name, 0f, s.steps[0])
            assertTrue(s.name, s.steps.zipWithNext().all { (a, b) -> b > a } && s.steps.last() < 12f)
            assertEquals(s.name, 12f, s.intervals.sum(), 1e-4f)
        }
        assertEquals(listOf(2f, 2f, 1f, 2f, 2f, 2f, 1f), major.intervals)
        assertEquals(listOf(2f, 1.5f, 1.5f, 2f, 2f, 1.5f, 1.5f), rast.intervals)  // Rast: three-quarter tones
    }

    @Test fun pitchesAndNames() {
        assertEquals(60f, major.pitch(0), 0f)
        assertEquals(72f, major.pitch(7), 0f)
        assertEquals(59f, major.pitch(-1), 0f)
        assertEquals(63.5f, rast.pitch(2), 0f)
        assertEquals(2, rast.degreeOf(63.5f))
        assertTrue(rast.contains(75.5f)); assertFalse(major.contains(61f))
        assertEquals("C4", MusicScale.noteName(60f, octave = true))
        assertEquals("Do", MusicScale.noteName(60f, solfege = true))
        assertEquals("E½♭", MusicScale.noteName(63.5f))
        assertEquals("Mi½♭", MusicScale.noteName(63.5f, solfege = true))
        assertEquals("B½♭", MusicScale.noteName(70.5f))
        assertEquals(440.0, MusicScale.frequency(69f), 1e-9)
        assertEquals(261.63, MusicScale.frequency(60f), 0.01)
        assertEquals("¾", MusicScale.intervalText(1.5f))
        assertEquals("1½", MusicScale.intervalText(3f))
    }

    @Test fun editingScales() {
        var s = major.copy(builtIn = false)
        s = s.addNote(3f); assertEquals(8, s.size); assertEquals(3f, s.steps[2])
        s = s.removeNote(2); assertEquals(major.steps, s.steps)
        s = s.removeNote(0); assertEquals(major.steps, s.steps)       // tonic stays
        s = s.moveNote(2, -0.5f); assertEquals(3.5f, s.steps[2])       // E half-flat
        s = s.moveNote(2, -5f); assertEquals(2.25f, s.steps[2])        // bounded by D
        s = major.setInterval(0, 1f); assertEquals(listOf(0f, 1f, 3f, 4f, 6f, 8f, 10f), s.steps)
        assertEquals(2f, major.transpose(14f).tonic)
        assertEquals(10f, major.transpose(-2f).tonic)
        val c = compareScales(major.withTonic(2f), hijaz)  // D major vs Hijaz on D
        assertTrue(c.common.containsAll(listOf(2f, 7f, 9f)))
        assertTrue(c.onlyB.contains(3f) && c.onlyA.contains(4f))
    }

    @Test fun changeScaleKeepsShape() {
        // C D E F G in C major -> same degrees in Hijaz on C: C Db E F G
        var seq = Sequence(name = "t", scale = major)
        listOf(60f, 62f, 64f, 65f, 67f).forEachIndexed { i, p -> seq = Melody.add(seq, MNote(start = i.toFloat(), length = 1f, pitch = p)) }
        val h = Melody.changeScale(seq, hijaz.withTonic(0f))
        assertEquals(listOf(60f, 61f, 64f, 65f, 67f), h.notes.map { it.pitch })
        assertEquals(seq.notes.map { it.start }, h.notes.map { it.start })
        val r = Melody.changeScale(seq, rast.withTonic(0f))
        assertEquals(listOf(60f, 62f, 63.5f, 65f, 67f), r.notes.map { it.pitch })
        // back to the original scale: identical melody (non-destructive round trip)
        assertEquals(seq.notes.map { it.pitch }, Melody.changeScale(h, major).notes.map { it.pitch })
        // diatonic transposition and quantize
        assertEquals(listOf(64f, 65f, 67f, 69f, 71f), Melody.transposeDegrees(seq, 2).notes.map { it.pitch })
        val q = Melody.quantize(Melody.update(seq, seq.notes[1].id) { it.copy(start = 1.1f, length = 0.3f) }, 0.25f)
        assertEquals(1f, q.notes[1].start); assertEquals(0.25f, q.notes[1].length)
    }

    @Test fun chordsAndHarmony() {
        val ch = Melody.chords(major)
        assertEquals(listOf("C", "Dm", "Em", "F", "G", "Am", "Bdim"), ch.map { it.name })
        assertEquals(listOf(48f, 52f, 55f), ch[0].pitches)
        assertEquals("G7", Melody.chords(major, sevenths = true)[4].name)
        assertEquals("neutral", Melody.chords(rast)[0].quality)            // C E½♭ G
        var seq = Sequence(name = "t", scale = major, bars = 2)
        listOf(64f, 67f, 72f, 67f).forEachIndexed { i, p -> seq = Melody.add(seq, MNote(start = i.toFloat(), length = 1f, pitch = p)) }
        listOf(65f, 69f, 72f, 69f).forEachIndexed { i, p -> seq = Melody.add(seq, MNote(start = 4f + i, length = 1f, pitch = p)) }
        val h = Melody.harmonize(seq)
        val bars = h.notes.filter { it.voice == 1 }.groupBy { it.start }
        assertEquals(listOf(48f, 52f, 55f), bars[0f]!!.map { it.pitch }.sorted())   // C major under C E G
        assertEquals(listOf(53f, 57f, 60f), bars[4f]!!.map { it.pitch }.sorted())   // F major under F A C
        val p = Melody.addProgression(seq, listOf(0, 4))
        assertEquals(6, p.notes.count { it.voice == 1 })
        for (k in Melody.VARIANTS.indices) {
            val v = Melody.variant(seq, k, 3)
            assertTrue(Melody.VARIANTS[k], v.notes.isNotEmpty() && v.notes.all { major.contains(it.pitch) })
        }
    }

    @Test fun midiRoundTripWithQuarterTones() {
        var seq = Sequence(name = "Rast", bpm = 90f, scale = rast, instrument = "OUD", chordInstrument = "STRINGS", bars = 2)
        listOf(60f, 62f, 63.5f, 65f, 67f, 70.5f).forEachIndexed { i, p -> seq = Melody.add(seq, MNote(start = i * 0.5f, length = 0.5f, pitch = p, velocity = 0.7f)) }
        seq = Melody.addProgression(seq, listOf(0, 3))
        val bytes = Midi.write(seq)
        assertEquals("MThd", String(bytes, 0, 4))
        val back = Midi.read(bytes, "x", rast)
        assertEquals(90f, back.bpm, 0.1f)
        val a = seq.notes.map { Triple(it.start, it.pitch, it.voice) }.sortedWith(compareBy({ it.first }, { it.second }))
        val b = back.notes.map { Triple(it.start, it.pitch, it.voice) }.sortedWith(compareBy({ it.first }, { it.second }))
        assertEquals(a, b)
        assertEquals("OUD", back.instrument)
        assertEquals(0.7f, back.notes.first { it.voice == 0 }.velocity, 0.01f)
        try { Midi.read(byteArrayOf(1, 2, 3, 4), "x", rast); throw AssertionError() } catch (e: Midi.BadMidi) {}
    }

    private fun goertzel(x: FloatArray, from: Int, n: Int, hz: Double): Double {
        val w = 2 * PI * hz / 44100; val c = 2 * cos(w)
        var s1 = 0.0; var s2 = 0.0
        for (i in 0 until n) { val s = x[2 * (from + i)] + c * s1 - s2; s2 = s1; s1 = s }
        return sqrt(s1 * s1 + s2 * s2 - c * s1 * s2) / n
    }

    @Test fun renderPlaysQuarterTones() {
        for (inst in listOf("PIANO", "OUD", "NAY", "VIOLIN")) {
            var seq = Sequence(name = "t", bpm = 60f, bars = 1, beatsPerBar = 2, instrument = inst, scale = rast)
            seq = Melody.add(seq, MNote(start = 0f, length = 2f, pitch = 63.5f))  // E half-flat 4
            val a = SeqRender.render(seq)
            assertTrue(a.size >= 2 * 44100 * 2)
            val f = 440.0 * 2.0.pow((63.5 - 69) / 12)
            val at = goertzel(a, 4410, 32768, f)
            val semiDown = goertzel(a, 4410, 32768, 440.0 * 2.0.pow((63 - 69) / 12.0))
            val semiUp = goertzel(a, 4410, 32768, 440.0 * 2.0.pow((64 - 69) / 12.0))
            assertTrue("$inst $at $semiDown $semiUp", at > 2 * semiDown && at > 2 * semiUp)
            assertTrue(a.all { abs(it) <= 0.901f })
        }
        assertTrue(SeqRender.note("PIANO", 60f).isNotEmpty())
        val loop = Sequence(name = "l", bpm = 120f, bars = 1, notes = listOf(MNote(start = 3.5f, length = 0.5f, pitch = 60f)))
        val l = SeqRender.renderLoop(loop)
        assertEquals(2 * 88200, l.size)                    // 4 beats at 120 BPM = 2 s
        assertTrue(l.take(2000).any { abs(it) > 1e-3f })   // the tail of the last note continues at the loop start
    }
}
