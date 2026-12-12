package com.aimusicmaster.app.daw

import com.aimusicmaster.app.daw.core.AudioSource
import com.aimusicmaster.app.daw.core.CompressorFx
import com.aimusicmaster.app.daw.core.DawProject
import com.aimusicmaster.app.daw.core.Edit
import com.aimusicmaster.app.daw.core.FlacWriter
import com.aimusicmaster.app.daw.core.FxSlot
import com.aimusicmaster.app.daw.core.FxType
import com.aimusicmaster.app.daw.core.History
import com.aimusicmaster.app.daw.core.MemorySource
import com.aimusicmaster.app.daw.core.MixEngine
import com.aimusicmaster.app.daw.core.PcmFile
import com.aimusicmaster.app.daw.core.Peaks
import com.aimusicmaster.app.daw.core.Render
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.daw.core.SourceInfo
import com.aimusicmaster.app.daw.core.createFx
import com.aimusicmaster.app.remix.core.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class DawCoreTest {
    private fun sine(hz: Double, sec: Double, amp: Float = 0.5f) = FloatArray((sec * SR).toInt()) { (amp * sin(2 * PI * hz * it / SR)).toFloat() }
    private fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
        var s = 0.0; for (i in from until to) s += x[i] * x[i].toDouble(); return sqrt(s / (to - from).coerceAtLeast(1))
    }
    private fun dbOf(x: Double) = 20 * log10(x.coerceAtLeast(1e-12))

    /** Strongest frequency (Goertzel scan, 1 Hz steps, 100-1000 Hz) over [from, to). */
    private fun freq(x: FloatArray, from: Int, to: Int): Double {
        var best = 0.0; var bestP = -1.0
        for (hz in 100..1000) {
            val w = 2 * PI * hz / SR; val c = 2 * kotlin.math.cos(w)
            var s1 = 0.0; var s2 = 0.0
            for (i in from until to) { val s0 = x[i] + c * s1 - s2; s2 = s1; s1 = s0 }
            val pw = s1 * s1 + s2 * s2 - c * s1 * s2
            if (pw > bestP) { bestP = pw; best = hz.toDouble() }
        }
        return best
    }

    private fun project(vararg srcs: Pair<String, AudioSource>): DawProject {
        var p = DawProject(name = "test")
        for ((id, s) in srcs) p = Edit.addSourceTrack(p, SourceInfo(id, id, s.frames), id).first
        return p
    }

    private fun renderAll(p: DawProject, srcs: Map<String, AudioSource>, frames: Int): Pair<FloatArray, FloatArray> {
        val e = MixEngine { srcs[it] }
        e.setProject(p); e.reset()
        val l = FloatArray(frames); val r = FloatArray(frames)
        val bl = FloatArray(MixEngine.MAX_BLOCK); val br = FloatArray(MixEngine.MAX_BLOCK)
        var pos = 0
        while (pos < frames) {
            val n = minOf(MixEngine.MAX_BLOCK, frames - pos)
            e.render(pos.toLong(), n, bl, br)
            System.arraycopy(bl, 0, l, pos, n); System.arraycopy(br, 0, r, pos, n)
            pos += n
        }
        return l to r
    }

    // ------------------------------------------------------------ editing

    @Test fun splitTrimMoveUndo() {
        val s = MemorySource(sine(440.0, 4.0))
        var p = project("a" to s)
        val clip = p.tracks[0].clips[0]
        val h = History()
        h.push(p)
        val (p2, right) = Edit.split(p, clip.id, SR * 1L)
        assertNotNull(right)
        assertEquals(2, p2.tracks[0].clips.size)
        val r = p2.clip(right!!)!!.second
        assertEquals(SR.toLong(), r.start); assertEquals(SR.toLong(), r.offset); assertEquals(3L * SR, r.length)
        p = p2
        h.push(p); p = Edit.moveClip(p, right, 5L * SR)
        assertEquals(5L * SR, p.clip(right)!!.second.start)
        h.push(p); p = Edit.trimEnd(p, right, 100L * SR)                // limited by the source
        assertEquals(8L * SR, p.clip(right)!!.second.end)
        h.push(p); p = Edit.trimStart(p, right, 0)                      // cannot reveal audio before the source
        assertEquals(4L * SR, p.clip(right)!!.second.start); assertEquals(0L, p.clip(right)!!.second.offset)
        // undo everything back to one clip, then redo
        while (h.canUndo) p = h.undo(p)!!
        assertEquals(1, p.tracks[0].clips.size)
        p = h.redo(p)!!
        assertEquals(2, p.tracks[0].clips.size)
        // paste / duplicate / delete
        val (p3, dup) = Edit.duplicateClip(p, right)
        assertEquals(3, p3.tracks[0].clips.size)
        assertEquals(p3.clip(right)!!.second.end, p3.clip(dup!!)!!.second.start)
        val p4 = Edit.deleteClip(p3, dup)
        assertEquals(2, p4.tracks[0].clips.size)
        assertNull(p4.clip(dup))
        // moving to another track
        val (p5, t2) = Edit.addTrack(p4, "B")
        val p6 = Edit.moveClip(p5, right, 0, t2.id)
        assertEquals(1, p6.track(t2.id)!!.clips.size)
        assertEquals(1, p6.tracks[0].clips.size)
        // json round trip
        val back = DawProject.fromJson(p6.toJson())
        assertEquals(p6, back)
    }

    @Test fun effectsChainEditing() {
        var p = project("a" to MemorySource(sine(440.0, 1.0)))
        val t = p.tracks[0].id
        val (p1, eq) = Edit.addFx(p, t, FxType.EQ10)
        val (p2, rv) = Edit.addFx(p1, t, FxType.REVERB)
        p = Edit.moveFx(p2, t, rv.id, -1)
        assertEquals(listOf(FxType.REVERB, FxType.EQ10), p.tracks[0].fx.map { it.type })
        p = Edit.setParam(p, t, eq.id, "b5", 40f)
        assertEquals(12f, p.tracks[0].fx[1].p("b5"))   // clamped to the range
        p = Edit.removeFx(p, t, rv.id)
        assertEquals(1, p.tracks[0].fx.size)
        val (pm, _) = Edit.addFx(p, null, FxType.MASTERING)
        assertEquals(1, pm.masterFx.size)
    }

    // ------------------------------------------------------------ mixing

    @Test fun mixVolumePanMuteSolo() {
        val a = MemorySource(FloatArray(SR) { 0.25f }); val b = MemorySource(FloatArray(SR) { 0.5f })
        val srcs = mapOf("a" to a, "b" to b)
        var p = project("a" to a, "b" to b)
        val (l, r) = renderAll(p, srcs, 1000)
        assertEquals(0.75f, l[500], 1e-5f); assertEquals(0.75f, r[500], 1e-5f)
        val ta = p.tracks[0].id; val tb = p.tracks[1].id
        p = Edit.updateTrack(p, tb) { it.copy(mute = true) }
        assertEquals(0.25f, renderAll(p, srcs, 1000).first[500], 1e-5f)
        p = Edit.updateTrack(p, tb) { it.copy(mute = false, solo = true) }
        assertEquals(0.5f, renderAll(p, srcs, 1000).first[500], 1e-5f)
        p = Edit.updateTrack(p, tb) { it.copy(solo = false, pan = 1f) }
        p = Edit.updateTrack(p, ta) { it.copy(volumeDb = -6.0206f) }
        val (l2, r2) = renderAll(p, srcs, 1000)
        assertEquals(0.125f, l2[500], 1e-4f)          // b is panned hard right
        assertEquals(0.625f, r2[500], 1e-4f)
        p = p.copy(masterDb = 6.0206f)
        assertEquals(0.25f, renderAll(p, srcs, 1000).first[500], 1e-3f)
    }

    @Test fun clipsAreSampleAccurateWithFades() {
        val ramp = MemorySource(FloatArray(SR) { it / SR.toFloat() })
        var p = project("a" to ramp)
        val c = p.tracks[0].clips[0]
        p = Edit.updateClip(p, c.id) { it.copy(start = 1000, offset = 500, length = 2000, fadeIn = 100) }
        val (l, _) = renderAll(p, mapOf("a" to ramp), 4000)
        assertEquals(0f, l[999], 0f)
        assertEquals(0f, l[1000], 1e-6f)                              // fade starts at 0
        assertEquals(600f / SR, l[1100], 1e-6f)                       // after the fade: source frame 500+100
        assertEquals(2499f / SR, l[2999], 1e-6f)                      // last frame of the clip
        assertEquals(0f, l[3000], 0f)
    }

    @Test fun latencyIsCompensatedBetweenTracks() {
        val click = FloatArray(SR) { if (it == 10_000) 0.5f else 0f }
        val a = MemorySource(click); val b = MemorySource(click.copyOf())
        var p = project("a" to a, "b" to b)
        p = Edit.addFx(p, p.tracks[0].id, FxType.NOISE_REDUCTION).first   // 1024 frames of delay on track a only
        p = Edit.updateTrack(p, p.tracks[0].id) { it.copy(pan = -1f) }
        p = Edit.updateTrack(p, p.tracks[1].id) { it.copy(pan = 1f) }
        val (l, r) = renderAll(p, mapOf("a" to a, "b" to b), SR)
        val il = l.indices.maxBy { abs(l[it]) }; val ir = r.indices.maxBy { abs(r[it]) }
        assertEquals(il, ir)
        assertEquals(10_000 + 1024, ir)
    }

    // ------------------------------------------------------------ effects

    @Test fun everyEffectStaysFiniteAndBounded() {
        val rnd = Random(7)
        val noise = FloatArray(SR * 3) { (rnd.nextGaussian() * 0.3).toFloat() }
        val tone = sine(220.0, 3.0, 0.8f)
        for (type in FxType.entries) {
            for (variant in 0..2) {
                val params = when (variant) {
                    0 -> emptyMap()
                    1 -> type.params.associate { it.key to it.max }
                    else -> type.params.associate { it.key to it.min }
                }
                val fx = createFx(type); fx.update(FxSlot(type = type, params = params), 128f)
                for (input in listOf(noise, tone, FloatArray(SR))) {
                    val l = input.copyOf(); val r = input.copyOf()
                    var i = 0
                    while (i < l.size) {
                        val n = minOf(512, l.size - i)
                        val bl = l.copyOfRange(i, i + n); val br = r.copyOfRange(i, i + n)
                        fx.process(bl, br, n)
                        System.arraycopy(bl, 0, l, i, n); System.arraycopy(br, 0, r, i, n)
                        i += n
                    }
                    val bad = l.indexOfFirst { it.isNaN() || it.isInfinite() || abs(it) > 30f }
                    assertTrue("$type variant $variant produced ${if (bad >= 0) l[bad] else 0f}", bad < 0)
                }
            }
        }
    }

    private fun run(type: FxType, params: Map<String, Float>, input: FloatArray): FloatArray {
        val fx = createFx(type); fx.update(FxSlot(type = type, params = params), 120f)
        val l = input.copyOf(); val r = input.copyOf()
        var i = 0
        while (i < l.size) {
            val n = minOf(256, l.size - i)
            val bl = l.copyOfRange(i, i + n); val br = r.copyOfRange(i, i + n)
            fx.process(bl, br, n); System.arraycopy(bl, 0, l, i, n); i += n
        }
        return l
    }

    @Test fun eqBandBoostsItsFrequency() {
        val x = sine(1000.0, 1.0, 0.1f)
        val y = run(FxType.EQ10, mapOf("b5" to 12f), x)
        assertEquals(12.0, dbOf(rms(y, SR / 2)) - dbOf(rms(x, SR / 2)), 0.5)
        val far = sine(62.0, 1.0, 0.1f)
        assertEquals(0.0, dbOf(rms(run(FxType.EQ10, mapOf("b5" to 12f), far), SR / 2)) - dbOf(rms(far, SR / 2)), 0.6)
    }

    @Test fun compressorReducesLoudParts() {
        val loud = sine(200.0, 1.0, 0.9f)
        val y = run(FxType.COMPRESSOR, mapOf("thr" to -20f, "ratio" to 8f, "makeup" to 0f), loud)
        val red = dbOf(rms(loud, SR / 2)) - dbOf(rms(y, SR / 2))
        assertTrue("reduction $red", red > 10)
        val c = CompressorFx(SR); c.set(-20f, 8f, 1f, 50f, 0f)
        val q = sine(200.0, 0.5, 0.01f); val qr = q.copyOf()
        c.process(q, qr, q.size)
        assertEquals(0.0, dbOf(rms(q, SR / 4)) - dbOf(rms(sine(200.0, 0.5, 0.01f), SR / 4)), 0.2)  // quiet = untouched
    }

    @Test fun pitchShiftMovesAnOctave() {
        val y = run(FxType.PITCH_SHIFT, mapOf("semi" to 12f), sine(220.0, 2.0))
        val f = freq(y, SR / 2, SR * 2)
        assertEquals(440.0, f, 15.0)
        val down = run(FxType.PITCH_SHIFT, mapOf("semi" to -12f), sine(440.0, 2.0))
        assertEquals(220.0, freq(down, SR / 2, SR * 2), 10.0)
    }

    @Test fun autoTuneSnapsToTheScale() {
        // 452 Hz is 47 cents above A4 (440): chromatic correction brings it to 440
        val y = run(FxType.AUTOTUNE, mapOf("scale" to 0f), sine(452.0, 2.0, 0.5f))
        assertEquals(440.0, freq(y, SR, SR * 2), 6.0)
        // C major: 466 Hz (A#4) is not in the scale -> A4 (440) or B4 (494)
        val z = run(FxType.PITCH_CORRECT, mapOf("scale" to 1f, "key" to 0f, "speed" to 0.2f), sine(462.0, 2.0, 0.5f))
        val fz = freq(z, SR, SR * 2)
        assertTrue("got $fz", abs(fz - 440) < 8 || abs(fz - 494) < 8)
    }

    @Test fun noiseReductionLowersTheNoiseFloor() {
        val rnd = Random(3)
        val n = SR * 4
        val x = FloatArray(n) { (rnd.nextGaussian() * 0.01).toFloat() }
        // a tone from 2 s
        for (i in 2 * SR until n) x[i] += (0.3 * sin(2 * PI * 600 * i / SR)).toFloat()
        val y = run(FxType.NOISE_REDUCTION, mapOf("amount" to 20f, "sens" to 0.5f), x)
        val lat = 1024
        val noiseIn = rms(x, SR, 2 * SR - 2048); val noiseOut = rms(y, SR + lat, 2 * SR - 2048 + lat)
        assertTrue("noise ${dbOf(noiseIn)} -> ${dbOf(noiseOut)}", dbOf(noiseIn) - dbOf(noiseOut) > 10)
        val toneIn = rms(x, 3 * SR, 4 * SR - 2048); val toneOut = rms(y, 3 * SR + lat, 4 * SR - 2048 + lat)
        assertEquals(0.0, dbOf(toneOut) - dbOf(toneIn), 1.5)
    }

    @Test fun limiterHoldsTheCeiling() {
        val y = run(FxType.LIMITER, mapOf("gain" to 12f, "ceil" to -1f), sine(100.0, 1.0, 0.9f))
        assertTrue(y.maxOf { abs(it) } <= 0.8913f + 1e-4f)
        val m = run(FxType.MASTERING, mapOf("loud" to 10f, "ceil" to -1f), sine(100.0, 1.0, 0.9f))
        assertTrue(m.maxOf { abs(it) } <= 0.8913f + 1e-3f)
    }

    // ------------------------------------------------------------ files

    private val tmp = File(System.getProperty("java.io.tmpdir"), "daw-test").apply { mkdirs() }

    @Test fun pcmFilePeaksAndMixdown() {
        val wav = File(tmp, "in.wav")
        WavWriter(wav, SR, 1).use { it.write(sine(440.0, 2.0), 2 * SR) }
        val src = File(tmp, "src.wav")
        assertEquals(2L * SR, PcmFile.fromWav(wav, src))
        val pcm = PcmFile(src)
        val l = FloatArray(10); val r = FloatArray(10)
        pcm.read(-5, 10, l, r)
        assertEquals(0f, l[0], 0f); assertEquals(0f, l[5], 1e-4f); assertEquals(l[6], r[6], 0f)
        val pk = Peaks.build(pcm)
        assertEquals(0.5f, Peaks.peak(pk, 0, SR.toLong()), 0.01f)
        var p = project("s" to pcm)
        p = Edit.addFx(p, p.tracks[0].id, FxType.REVERB).first
        val out = File(tmp, "mix.wav")
        val frames = Render.mixdownToWav(p, { pcm }, out)
        assertTrue(frames >= 2L * SR && frames <= 5L * SR)
        val t = File(tmp, "fast.wav")
        val c = p.tracks[0].clips[0]
        assertEquals(SR.toLong(), Render.processClip(pcm, c, 2.0, 0.0, t))
        assertEquals(2L * SR, Render.processClip(pcm, c, 1.0, 3.0, t))
    }

    @Test fun flacIsLosslessAndValid() {
        val rnd = Random(1)
        val n = SR * 2 + 777
        val inter = FloatArray(n * 2) { i -> ((0.4 * sin(2 * PI * 330 * (i / 2) / SR)) + rnd.nextGaussian() * 0.02 * (i % 2)).toFloat() }
        val f = File(tmp, "t.flac")
        FlacWriter(f, SR, 2).use { it.write(inter, n) }
        val head = f.readBytes()
        assertEquals("fLaC", String(head, 0, 4))
        assertTrue("compressed ${f.length()}", f.length() < n * 4L)
        // decode with ffmpeg when available and compare sample for sample
        val ff = listOf("/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg").map(::File).firstOrNull { it.exists() } ?: return
        val raw = File(tmp, "t.raw")
        val proc = ProcessBuilder(ff.path, "-v", "error", "-y", "-i", f.path, "-f", "s16le", raw.path).redirectErrorStream(true).start()
        val log = proc.inputStream.bufferedReader().readText()
        assertEquals(log, 0, proc.waitFor())
        assertFalse(log, log.contains("error", true))
        val b = raw.readBytes()
        assertEquals(n * 4, b.size)
        for (i in 0 until n * 2) {
            val v = inter[i]; val want = if (v >= 1f) 32767 else if (v <= -1f) -32768 else Math.round(v * 32767f)
            val got = ((b[2 * i + 1].toInt() shl 8) or (b[2 * i].toInt() and 0xff)).toShort().toInt()
            if (want != got) throw AssertionError("sample $i: $want != $got")
        }
    }
}

