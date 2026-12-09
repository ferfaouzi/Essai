package com.aimusicmaster.app.remix

import com.aimusicmaster.app.remix.core.DrumTranscriber
import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.Mixer
import com.aimusicmaster.app.remix.core.NoteTranscriber
import com.aimusicmaster.app.remix.core.OrtBasicPitch
import com.aimusicmaster.app.remix.core.RemixEngine
import com.aimusicmaster.app.remix.core.RemixProject
import com.aimusicmaster.app.remix.core.Tempo
import com.aimusicmaster.app.remix.core.Timbre
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The whole studio on a real song (20 s of a sung Tunisian song with drums, bass and instruments): import,
 * separation, instrument changes, mixes and exports, with measurements that prove the music kept its identity.
 * Results (and the audio files, for listening) go to build/remix-test-out/studio.
 */
class RemixStudioTest {
    private val report = StringBuilder()
    private fun log(s: String) { println(s); report.appendLine(s) }

    @Test
    fun importSeparateChangeInstrumentsAndExport() {
        val models = TestFiles.models
        val out = File(TestFiles.out, "studio").apply { deleteRecursively(); mkdirs() }
        val engine = RemixEngine(File(models, "htdemucs_6s.onnx"), File(models, "nmp.onnx"), File(models, "GeneralUser-GS.sf2"), 4)
        val project = RemixProject(File(out, "project"))
        project.title = "song20s"

        // 1. import (the test WAV is 44.1 kHz float; a 48 kHz copy checks the resampling path too)
        val src = File(models, "song20s.wav")
        val src48 = File(out, "song20s-48k.wav")
        WavReader(src).use { r -> WavWriter(src48, 48_000, 2).use { w ->
            com.aimusicmaster.app.remix.core.Resampler(44_100, 48_000).process(r, w) } }
        var t0 = System.nanoTime()
        engine.importWav(src48, project)
        val frames = WavReader(project.original).use { it.frames }
        log("import: ${"%.2f".format(project.durationSec)} s, tempo ${"%.1f".format(project.bpm)} BPM (${secs(t0)})")
        assertEquals(20.0, project.durationSec, 0.01)
        assertTrue("no tempo found", project.bpm in 60.0..200.0)

        // 2. separation
        t0 = System.nanoTime()
        engine.separate(project)
        log("separation into ${RemixProject.SOURCES.size} tracks: ${secs(t0)}")
        val rms = RemixProject.SOURCES.associateWith { Mixer.activeRms(project.stem(it)) }
        for ((s, v) in rms) log("  $s: level ${"%.1f".format(20 * log10(v + 1e-9))} dBFS")
        for (s in RemixProject.SOURCES) assertEquals("stem $s length", frames, WavReader(project.stem(s)).use { it.frames })
        // the tracks add up to the song
        val unchanged = File(out, "mix-unchanged.wav")
        WavWriter(unchanged, 44_100, 2).use { Mixer.mix(project, MixKind.FINAL, it) }
        val sumSnr = snr(project.original, unchanged)
        log("sum of the 6 tracks vs original: ${"%.1f".format(sumSnr)} dB")
        assertTrue("tracks do not add up to the song", sumSnr > 15)

        // 3. instrument changes on the melodic tracks that really play in this song
        val melodic = listOf("guitar", "piano", "other").filter { rms.getValue(it) > 0.01 }.ifEmpty { listOf("other") }
        val targets = listOf(Timbre.OUD, Timbre.ALTO_SAX, Timbre.FLUTE)
        for ((i, stem) in melodic.withIndex()) {
            val timbre = targets[i % targets.size]
            t0 = System.nanoTime()
            val alt = engine.replace(project, stem, timbre)
            val notes = engine.notes(project, stem)
            log("$stem -> ${timbre.id}: ${notes.size} notes, ${secs(t0)}, level matched x${"%.2f".format(project.tracks.getValue(stem).replacementGain)}")
            assertEquals("replacement length", frames, WavReader(alt).use { it.frames })
            assertTrue("no notes found on $stem", notes.size >= 5)
            // the new instrument plays the same notes at the same times: transcribe it again and compare
            val again = OrtBasicPitch(File(models, "nmp.onnx"), 4).use { NoteTranscriber(it).transcribe(RemixEngine.mono22k(alt)) }
            log("  ref: " + notes.take(8).joinToString { "%.2f/%.1f".format(it.start, timbreFold(it.pitch, timbre)) })
            log("  est: " + again.take(8).joinToString { "%.2f/%.1f".format(it.start, it.pitch) })
            val f = noteMatch(notes.map { it.start to engine.let { _ -> timbreFold(it.pitch, timbre) } }, again.map { it.start to it.pitch })
            log("  notes heard again in the ${timbre.id} track: ${"%.0f".format(f * 100)} % match (onset ±70 ms, same pitch class)")
            assertTrue("the ${timbre.id} track does not play the original notes", f > 0.5)
        }
        // 4. drums -> darbouka at the same moments
        t0 = System.nanoTime()
        val darb = engine.replace(project, "drums", Timbre.DARBOUKA)
        val hits = engine.drumHits(project, "drums")
        val envOrig = Tempo.envelope(RemixEngine.mono22k(project.stem("drums")))
        val envNew = Tempo.envelope(RemixEngine.mono22k(darb))
        val (corr, shift) = Tempo.alignment(envOrig, envNew)
        log("drums -> darbouka: ${hits.size} hits (${hits.groupingBy { it.kind }.eachCount()}), rhythm correlation " +
            "${"%.2f".format(corr)} at ${"%.0f".format(shift * 1000)} ms shift, ${secs(t0)}")
        assertTrue("darbouka does not follow the drums", corr > 0.5 && abs(shift) <= 0.012)

        // 5. mixes: final remix, instrumental, vocals only
        val fin = File(out, "remix-final.wav"); val inst = File(out, "remix-instrumental.wav"); val voc = File(out, "remix-vocals.wav")
        WavWriter(fin, 44_100, 2).use { Mixer.mix(project, MixKind.FINAL, it) }
        WavWriter(inst, 44_100, 2).use { Mixer.mix(project, MixKind.INSTRUMENTAL, it) }
        WavWriter(voc, 44_100, 2).use { Mixer.mix(project, MixKind.VOCALS, it) }
        for (f in listOf(fin, inst, voc)) assertEquals("${f.name} length", frames, WavReader(f).use { it.frames })
        // the voice is the original one, untouched
        assertTrue("vocals export is not the separated voice", snr(project.stem("vocals"), voc) > 60)
        val bpmFinal = Tempo.bpm(Tempo.envelope(RemixEngine.mono22k(fin)))
        log("tempo: original ${"%.1f".format(project.bpm)} BPM, remix ${"%.1f".format(bpmFinal)} BPM")
        assertTrue("tempo changed", Tempo.sameTempo(project.bpm, bpmFinal))
        val (mixCorr, mixShift) = Tempo.alignment(Tempo.envelope(RemixEngine.mono22k(project.original)), Tempo.envelope(RemixEngine.mono22k(fin)))
        log("rhythm of the whole song: correlation ${"%.2f".format(mixCorr)}, shift ${"%.0f".format(mixShift * 1000)} ms")
        assertTrue(abs(mixShift) <= 0.012)
        // the remix really changed the instruments (not just an effect on the original)
        val diff = snr(project.original, fin)
        log("remix vs original: ${"%.1f".format(diff)} dB (low = the instruments really changed)")
        assertTrue("the remix is almost the original", diff < 10)
        val vocalsInInstrumental = correlation(voc, inst)
        log("voice left in the instrumental: correlation ${"%.3f".format(vocalsInInstrumental)}")
        assertTrue(vocalsInInstrumental < 0.2)

        // 6. MP3 export at every bitrate (native encoder of the app, when built for this machine)
        val codec = System.getProperty("remix.mp3codec") ?: System.getenv("REMIX_MP3CODEC")
        if (codec != null && File(codec).canExecute()) {
            for (kbps in listOf(128, 192, 256, 320)) {
                val mp3 = File(out, "remix-final-$kbps.mp3")
                val p = ProcessBuilder(codec, "-i", fin.path, "-o", mp3.path, "-b", "$kbps").redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                assertEquals(text, 0, p.waitFor())
                val back = File(out, "decoded-$kbps.wav")
                val d = ProcessBuilder(codec, "-i", mp3.path, "-o", back.path).redirectErrorStream(true).start()
                d.inputStream.readBytes(); assertEquals(0, d.waitFor())
                val dur = WavReader(back).use { it.durationSec }
                val rate = mp3.length() * 8 / 1000.0 / dur
                log("MP3 $kbps kbps: ${mp3.length() / 1024} KB, ${"%.2f".format(dur)} s, measured ${"%.0f".format(rate)} kbps")
                assertEquals(20.0, dur, 0.06)
                assertEquals(kbps.toDouble(), rate, kbps * 0.05)
            }
        } else log("MP3 encoder not given (REMIX_MP3CODEC): MP3 export not checked here")
        File(out, "report.txt").writeText(report.toString())
    }

    @Test
    fun drumHitsOnAClickTrack() {
        // 120 BPM: kick on every beat, hi-hat on the off-beats -> the hits must come out at those times
        val sr = 22_050
        val audio = FloatArray(sr * 8)
        val rnd = java.util.Random(1)
        for (beat in 0 until 16) {
            val k = (beat * 0.5 * sr).toInt()
            for (i in 0 until 4000) audio[k + i] += (kotlin.math.sin(2 * Math.PI * 60 * i / sr) * Math.exp(-i / 1500.0)).toFloat() * 0.8f
            val h = k + sr / 4
            for (i in 0 until 800) audio[h + i] += ((rnd.nextFloat() * 2 - 1) * Math.exp(-i / 200.0)).toFloat() * 0.3f
        }
        val hits = DrumTranscriber.hits(audio, sr)
        val lows = hits.filter { it.kind.name == "LOW" }.map { it.time }
        val highs = hits.filter { it.kind.name != "LOW" }.map { it.time }
        assertTrue("kicks found: $lows", lows.size >= 15)
        assertTrue("hats found: $highs", highs.size >= 15)
        for (t in lows) assertTrue("kick at $t", abs(t - Math.round(t * 2) / 2.0) < 0.015)
        val bpm = Tempo.bpm(Tempo.envelope(audio))
        assertTrue("tempo $bpm", Tempo.sameTempo(120.0, bpm))
    }

    private fun timbreFold(p: Float, t: Timbre): Float {
        var q = p
        while (q < t.low && q + 12 <= 127) q += 12f
        while (q > t.high && q - 12 >= 0) q -= 12f
        return q
    }

    /** F-measure of note onsets (±70 ms) with the same pitch class. */
    private fun noteMatch(ref: List<Pair<Double, Float>>, est: List<Pair<Double, Float>>): Double {
        if (ref.isEmpty() || est.isEmpty()) return 0.0
        val used = BooleanArray(est.size)
        var hit = 0
        for ((t, p) in ref) {
            fun samePitchClass(q: Float): Boolean { val d = (q - p).mod(12f); return d <= 0.5f || d >= 11.5f }
            val j = est.indices.firstOrNull { !used[it] && abs(est[it].first - t) <= 0.07 && samePitchClass(est[it].second) }
            if (j != null) { used[j] = true; hit++ }
        }
        val precision = hit.toDouble() / est.size; val recall = hit.toDouble() / ref.size
        return if (hit == 0) 0.0 else 2 * precision * recall / (precision + recall)
    }

    private fun snr(refFile: File, gotFile: File): Double = WavReader(refFile).use { r -> WavReader(gotFile).use { g ->
        val n = minOf(r.frames, g.frames).toInt()
        val a = FloatArray(n * 2); val b = FloatArray(n * 2)
        r.read(0, n, a); g.read(0, n, b)
        var s = 0.0; var e = 0.0
        for (i in a.indices) { s += a[i] * a[i]; val d = a[i] - b[i]; e += d * d }
        10 * log10((s + 1e-12) / (e + 1e-12))
    } }

    private fun correlation(aFile: File, bFile: File): Double = WavReader(aFile).use { r -> WavReader(bFile).use { g ->
        val n = minOf(r.frames, g.frames).toInt()
        val a = FloatArray(n * 2); val b = FloatArray(n * 2)
        r.read(0, n, a); g.read(0, n, b)
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        abs(ab) / sqrt(aa * bb + 1e-12)
    } }

    private fun secs(t0: Long) = "%.1f s".format((System.nanoTime() - t0) / 1e9)
}
