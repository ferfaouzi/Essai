package com.aimusicmaster.app.singer

import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import com.aimusicmaster.app.singer.core.KeyDetect
import com.aimusicmaster.app.singer.core.Loudness
import com.aimusicmaster.app.singer.core.LyricTiming
import com.aimusicmaster.app.singer.core.MasterSettings
import com.aimusicmaster.app.singer.core.Mastering
import com.aimusicmaster.app.singer.core.PitchShift
import com.aimusicmaster.app.singer.core.SingerMix
import com.aimusicmaster.app.singer.core.SingerProject
import com.aimusicmaster.app.singer.core.SingerStyles
import com.aimusicmaster.app.singer.core.Splice
import com.aimusicmaster.app.singer.core.Syllables
import com.aimusicmaster.app.singer.core.Version
import com.aimusicmaster.app.singer.core.VoiceChoice
import com.aimusicmaster.app.singer.core.VoiceFx
import com.aimusicmaster.app.singer.core.VoiceFxSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The AI Singer's audio core without Android: effects, mastering, key, karaoke timing, splicing, versions. */
class SingerCoreTest {
    private val sr = 44_100
    private val tmp: File = Files.createTempDirectory("singer").toFile()

    private fun tone(freq: (Double) -> Double, sec: Double, amp: Double = 0.3, gate: (Double) -> Boolean = { true }): FloatArray {
        val n = (sec * sr).toInt()
        var ph = 0.0
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            ph += 2 * PI * freq(t) / sr
            if (gate(t)) (amp * (sin(ph) + 0.4 * sin(2 * ph) + 0.2 * sin(3 * ph))).toFloat() else 0f
        }
    }

    private fun wav(name: String, mono: FloatArray, sampleRate: Int = sr): File {
        val f = File(tmp, name)
        WavWriter(f, sampleRate, 2).use { w -> w.write(FloatArray(mono.size * 2) { mono[it / 2] }, mono.size) }
        return f
    }

    /** Fundamental by autocorrelation over the middle of [x]. */
    private fun pitchOf(x: FloatArray, lo: Double = 80.0, hi: Double = 800.0): Double {
        val mid = x.size / 2; val n = 4096
        val lags = (sr / hi).toInt()..(sr / lo).toInt()
        val c = lags.map { lag -> var s = 0.0; for (i in 0 until n) s += x[mid + i] * x[mid + i + lag]; s }
        val top = c.max()
        // first lag close to the best one (multiples of the period score the same)
        var i = c.indexOfFirst { it >= 0.9 * top }
        while (i + 1 < c.size && c[i + 1] > c[i]) i++
        return sr.toDouble() / lags.elementAt(i)
    }

    @Test fun pitchShiftKeepsLengthAndMovesPitch() {
        val x = tone({ 220.0 }, 3.0)
        val y = PitchShift.shift(arrayOf(x, x), 3.0, sr)
        assertEquals(x.size, y[0].size)
        val f = pitchOf(y[0])
        val want = 220 * 2.0.pow(3 / 12.0)
        println("pitch +3: %.1f Hz (want %.1f)".format(f, want))
        assertEquals(want, f, want * 0.02)
        val down = PitchShift.shift(arrayOf(x, x), -2.0, sr)
        assertEquals(220 * 2.0.pow(-2 / 12.0), pitchOf(down[0]), 4.0)
    }

    @Test fun voiceEffectsRenderSameLengthAndMoveTheVoice() {
        val voice = tone({ 300.0 + 20 * sin(2 * PI * 0.5 * it) }, 20.0, gate = { (it % 4) < 3 })
        val src = wav("voice.wav", voice)
        val all = VoiceFxSettings(volume = 1.2f, pitch = 2f, vibrato = 0.6f, doubling = 0.7f, choir = 0.5f, echo = 0.5f, reverb = 0.4f)
        val out = File(tmp, "fx.wav")
        val t0 = System.nanoTime()
        VoiceFx.render(src, out, all, 100.0)
        println("voice fx 20 s: %.2f s".format((System.nanoTime() - t0) / 1e9))
        WavReader(out).use { r ->
            assertEquals(voice.size.toLong(), r.frames)
            val buf = FloatArray(r.frames.toInt() * 2); r.read(0, r.frames.toInt(), buf)
            assertTrue(buf.none { it.isNaN() })
            assertTrue(buf.maxOf { abs(it) } > 0.05f)
        }
        // offset: the first sound moves later by 250 ms
        val click = FloatArray(sr * 2).also { for (i in sr / 2 until sr / 2 + 2000) it[i] = 0.5f * sin(2 * PI * 440 * i / sr).toFloat() }
        val moved = File(tmp, "moved.wav")
        VoiceFx.render(wav("click.wav", click), moved, VoiceFxSettings(reverb = 0f, clean = false, offsetMs = 250), 100.0)
        val m = SingerMix.mono(moved).first
        val first = m.indexOfFirst { abs(it) > 0.05f }
        assertEquals((sr / 2 + sr / 4).toDouble(), first.toDouble(), 300.0)
    }

    @Test fun masteringReachesLoudnessUnderTheCeiling() {
        val quiet = tone({ 110.0 * (1 + (it.toInt() % 4)) }, 12.0, amp = 0.03)
        val src = wav("quiet.wav", quiet)
        val out = File(tmp, "master.wav")
        val (before, after) = Mastering.master(src, out, MasterSettings(targetLufs = -14.0))
        println("mastering: %.1f LUFS -> %.1f LUFS".format(before, after))
        assertEquals(-14.0, after, 1.5)
        WavReader(out).use { r ->
            assertEquals(quiet.size.toLong(), r.frames)
            val buf = FloatArray(r.frames.toInt() * 2); r.read(0, r.frames.toInt(), buf)
            val peakDb = 20 * log10(buf.maxOf { abs(it) }.toDouble())
            println("peak %.2f dBFS".format(peakDb))
            assertTrue(peakDb <= -0.9)
        }
    }

    @Test fun loudnessOfAReferenceSine() {
        // BS.1770: a 997 Hz sine at -20 dBFS on both channels reads about -20 LUFS (+3 dB for two channels, -3.01 sine)
        val x = FloatArray(sr * 5) { (0.1 * sin(2 * PI * 997 * it / sr)).toFloat() }
        assertEquals(-20.0, Loudness.lufs(wav("sine.wav", x)), 0.6)
    }

    @Test fun keyOfChordProgressions() {
        fun chords(roots: List<List<Int>>): FloatArray {
            val out = ArrayList<Float>()
            for (ch in roots) {
                val n = sr / 2 * 2
                for (i in 0 until n) {
                    val t = i.toDouble() / (sr / 2)
                    var s = 0.0
                    for (m in ch) s += sin(2 * PI * 440 * 2.0.pow((m - 69) / 12.0) * t)
                    out += (0.1 * s).toFloat()
                }
            }
            return out.toFloatArray()
        }
        // A minor: Am Dm E Am (MIDI notes), at 22.05 kHz
        val am = chords(listOf(listOf(57, 60, 64), listOf(62, 65, 69), listOf(64, 68, 71), listOf(57, 60, 64), listOf(57, 64, 72)))
        val k1 = KeyDetect.detect(am, sr / 2)!!
        println("A minor progression -> ${k1.label}")
        assertEquals("A minor", k1.label)
        val c = chords(listOf(listOf(60, 64, 67), listOf(65, 69, 72), listOf(67, 71, 74), listOf(60, 64, 67), listOf(48, 60, 67)))
        assertEquals("C major", KeyDetect.detect(c, sr / 2)!!.label)
    }

    @Test fun karaokeLinesFollowThePhrases() {
        // 4 sung phrases of 2.5 s with 1 s rests
        val v = tone({ 250.0 }, 14.0, gate = { t -> t >= 0.5 && ((t - 0.5) % 3.5) < 2.5 })
        val env = LyricTiming.envelope(v, sr)
        val ph = LyricTiming.phrases(env)
        assertEquals(4, ph.size)
        val lyrics = "[Verse]\nligne un\nligne deux\n[Chorus]\nligne trois\nligne quatre\n"
        val lines = LyricTiming.align(LyricTiming.lines(lyrics), ph, 14.0)
        assertEquals(listOf("ligne un", "ligne deux", "ligne trois", "ligne quatre"), lines.map { it.text })
        assertEquals(0.5, lines[0].start, 0.1); assertEquals(4.0, lines[1].start, 0.1)
        // more lines than phrases: the longest phrases are split
        val six = LyricTiming.align((1..6).map { "mot $it" }, ph, 14.0)
        assertEquals(6, six.size)
        assertTrue(six.zipWithNext().all { (a, b) -> b.start >= a.start })
    }

    @Test fun spliceLeavesTheRestUnchanged() {
        val a = tone({ 200.0 }, 6.0); val b = tone({ 500.0 }, 6.0)
        val out = File(tmp, "spliced.wav")
        Splice.region(wav("a.wav", a), wav("b.wav", b), out, 2.0, 3.0)
        val o = SingerMix.mono(out).first
        var maxOut = 0f
        for (i in o.indices) {
            val t = i.toDouble() / sr
            if (t < 1.9 || t > 3.1) maxOut = maxOf(maxOut, abs(o[i] - a[i]))
        }
        println("max change outside the region: $maxOut")
        assertTrue(maxOut <= 2f / 32768)
        assertEquals(500.0, pitchOf(o.copyOfRange((2.2 * sr).toInt(), (2.9 * sr).toInt()), 150.0, 800.0), 10.0)
    }

    @Test fun versionsUndoRedoAndFiles() {
        val p = SingerProject(File(tmp, "proj")).load()
        val m1 = p.newFile("music"); m1.writeText("1")
        p.push(Version(0, "create", music = m1.name, lyrics = "a"))
        val v2 = p.newFile("voice"); v2.writeText("2")
        p.push(Version(0, "replace", music = m1.name, vocals = v2.name, lyrics = "b"))
        assertEquals("b", p.version!!.lyrics)
        p.undo(); assertEquals("a", p.version!!.lyrics); assertTrue(p.canRedo)
        // a new edit after undo drops the redo branch and its files
        val v3 = p.newFile("voice"); v3.writeText("3")
        p.push(Version(0, "magic_lyrics", music = m1.name, vocals = v3.name, lyrics = "c"))
        assertFalse(p.canRedo)
        assertFalse(v2.exists()); assertTrue(v3.exists())
        val again = SingerProject(File(tmp, "proj")).load()
        assertEquals("c", again.version!!.lyrics); assertEquals(2, again.doc.versions.size)
    }

    @Test fun captionsAndSyllables() {
        val c = SingerStyles.caption(listOf("mezoued"), VoiceChoice(gender = "male", emotions = listOf("powerful")), choir = true)
        assertTrue(c.contains("mezoued") && c.contains("male lead vocals") && c.contains("powerful") && c.contains("backing vocal"))
        assertEquals(8, Syllables.count("Sous la lumière du soir qui tombe"))
        assertTrue(Syllables.count("يا ليل طول وخلي القمر يسهر") in 7..14)
    }
}
