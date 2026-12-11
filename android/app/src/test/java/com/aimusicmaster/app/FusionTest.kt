package com.aimusicmaster.app

import com.aimusicmaster.app.synth.Composer
import com.aimusicmaster.app.synth.Fusion
import com.aimusicmaster.app.synth.Harmony
import com.aimusicmaster.app.synth.Inst
import com.aimusicmaster.app.synth.Renderer
import com.aimusicmaster.app.synth.STYLES
import com.aimusicmaster.app.synth.SectionSpec
import com.aimusicmaster.app.synth.SongSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FusionTest {
    @Test fun regridKeepsHitsOnTheNearestStep() {
        assertEquals("X..x....", Fusion.regrid("X..x....", 8))
        // 2 beats of 3 steps (gasba) on 2 beats of 4 steps (mezoued): hits at 0 and 3 -> 0 and 4
        assertEquals("X...x...", Fusion.regrid("X..x..", 3, 2, 4))
        // a 4-beat pop kick/snare on a 2-beat bar keeps its first two beats at the same tempo
        assertEquals("X.......", Fusion.regrid("X.......X.X.....", 4, 2, 4))
        assertEquals("....X...", Fusion.regrid("....X.......X...", 4, 2, 4))
        // a 2-beat pattern on a 4-beat bar repeats
        assertEquals("X..xX..x", Fusion.regrid("X..x", 2, 4, 2))
        // stronger hit wins when two land on the same step
        assertEquals("X", Fusion.regrid("oX..", 1))
        assertEquals(16, Fusion.regrid("x.x.x.", 16).length)
    }

    @Test fun singleStyleIsUnchanged() = assertEquals(STYLES.getValue("mezoued"), Fusion.merge(listOf("mezoued")))

    @Test fun fusionReallyChangesTheGroove() {
        val mez = STYLES.getValue("mezoued")
        val f = Fusion.merge(listOf("mezoued", "pop"))
        assertEquals(mez.beats, f.beats); assertEquals(mez.bass, f.bass); assertEquals(mez.lead, f.lead)
        assertTrue("pop drums join the mezoued", f.drums.keys.size > mez.drums.keys.size)
        assertTrue(f.drums.values.all { it.length == mez.stepsPerBar })
        assertEquals("modern chords over the drone", Harmony.CHORDS, f.harmony)
        assertEquals("mezoued+pop", f.id)

        val tri = Fusion.merge(listOf("rkrouki", "gasba", "mezoued"))
        val rk = STYLES.getValue("rkrouki")
        assertTrue(tri.drums.size >= rk.drums.size)
        assertTrue(tri.drums.values.all { it.length == rk.stepsPerBar })

        val rai = Fusion.merge(listOf("rai", "gnawa"))
        assertTrue("gnawa shaker in the rai", Inst.SHAKER in rai.drums)
    }

    @Test fun fusedSongSoundsDifferentAndClean() {
        val secs = listOf(SectionSpec("Intro", "intro", 4000), SectionSpec("Verse 1", "verse", 8000, 4), SectionSpec("Chorus", "chorus", 8000, 4))
        fun comp(styles: List<String>) = Composer(SongSpec(secs, styles, bpm = 110, seed = 5)).compose()
        val one = comp(listOf("mezoued"))
        val two = comp(listOf("mezoued", "pop"))
        val insts1 = one.events.map { it.inst }.toSet(); val insts2 = two.events.map { it.inst }.toSet()
        assertFalse("the fusion plays other instruments", insts1 == insts2)
        assertTrue(Inst.KICK in insts2 && Inst.KICK !in insts1)
        val four = comp(listOf("rai", "gnawa", "reggae", "tunisian_pop"))
        val out = ArrayList<Short>()
        Renderer(four).render({ b, n -> for (i in 0 until n * 2) out += b[i] })
        val a = out.toShortArray()
        val rms = kotlin.math.sqrt(a.fold(0.0) { acc, s -> acc + s.toDouble() * s } / a.size)
        assertTrue("not silent: $rms", rms > 1000)
        assertTrue("no hard clipping", a.count { abs(it.toInt()) >= 32767 } < a.size / 1000)
    }
}
