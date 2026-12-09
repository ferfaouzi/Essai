package com.aimusicmaster.app.remix

import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.Mixer
import com.aimusicmaster.app.remix.core.RemixEngine
import com.aimusicmaster.app.remix.core.RemixProject
import com.aimusicmaster.app.remix.core.Timbre
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * A 5-minute song with a small Java heap (run with -Xmx256m, like a phone app): everything streams from disk,
 * nothing grows with the length of the song. Run only when REMIX_LONG=1 (it takes minutes).
 */
class LongSongTest {
    @Test
    fun fiveMinuteSong() {
        Assume.assumeTrue(System.getenv("REMIX_LONG") == "1")
        val models = TestFiles.models
        val out = File(TestFiles.out, "long").apply { deleteRecursively(); mkdirs() }
        val long = File(out, "long.wav")
        WavReader(File(models, "song20s.wav")).use { r ->
            val buf = FloatArray(r.frames.toInt() * 2); r.read(0, r.frames.toInt(), buf)
            WavWriter(long, 44_100, 2).use { w -> repeat(15) { w.write(buf, r.frames.toInt()) } }
        }
        val engine = RemixEngine(File(models, "htdemucs_6s.onnx"), File(models, "nmp.onnx"), File(models, "GeneralUser-GS.sf2"), 4)
        val p = RemixProject(File(out, "project"))
        fun heap() = Runtime.getRuntime().let { "${(it.totalMemory() - it.freeMemory()) / 1048576} MB used of ${it.maxMemory() / 1048576} MB" }
        var t = System.nanoTime()
        engine.importWav(long, p); println("import ${p.durationSec} s, ${(System.nanoTime() - t) / 1e9} s, heap ${heap()}")
        t = System.nanoTime()
        engine.separate(p); println("separation ${(System.nanoTime() - t) / 1e9} s, heap ${heap()}")
        t = System.nanoTime()
        engine.replace(p, "other", Timbre.OUD); engine.replace(p, "drums", Timbre.DARBOUKA)
        println("2 replacements ${(System.nanoTime() - t) / 1e9} s, heap ${heap()}")
        val fin = File(out, "final.wav")
        WavWriter(fin, 44_100, 2).use { Mixer.mix(p, MixKind.FINAL, it) }
        assertEquals(300.0, WavReader(fin).use { it.durationSec }, 0.01)
        println("done, heap ${heap()}")
    }
}
