package com.aimusicmaster.app.remix

import com.aimusicmaster.app.remix.core.DemucsSeparator
import com.aimusicmaster.app.remix.core.OrtDemucs
import com.aimusicmaster.app.remix.core.WavReader
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10

/**
 * The Kotlin separation (STFT, segments, cross-fades, iSTFT around the ONNX network) must give the same stems as
 * the PyTorch reference pipeline of Demucs (tools/remix/convert_models.py) on the same song.
 */
class DemucsReferenceTest {
    @Test
    fun spectrogramAndStemsMatchPyTorch() {
        val models = TestFiles.models
        val ref = File(models, "ref-htdemucs_6s")
        val song = File(models, "song20s.wav")
        val out = File(TestFiles.out, "demucs")
        OrtDemucs(File(models, "htdemucs_6s.onnx"), 4).use { net ->
            val sep = DemucsSeparator(net)
            WavReader(song).use { src ->
                // 1. spectrogram of the first (normalised) segment
                val (mean, std) = sep.stats(src)
                val raw = FloatArray(2 * DemucsSeparator.SEGMENT)
                src.read(0, DemucsSeparator.SEGMENT, raw)
                val planar = Array(2) { c -> FloatArray(DemucsSeparator.SEGMENT) { i ->
                    if (i < src.frames) (raw[2 * i + c] - mean) / std else 0f } }
                val spec = DemucsSeparator.direct(4 * DemucsSeparator.BINS * DemucsSeparator.FRAMES)
                sep.stft(planar, spec)
                val bytes = File(ref, "seg0_spec.f32").readBytes()
                val expected = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                var maxDiff = 0f; var maxVal = 0f
                for (i in 0 until expected.limit()) {
                    maxDiff = maxOf(maxDiff, abs(expected.get(i) - spec.get(i)))
                    maxVal = maxOf(maxVal, abs(expected.get(i)))
                }
                println("seg0 spectrogram: max |diff| $maxDiff (max value $maxVal)")
                assertTrue("spectrogram differs", maxDiff < 1e-3f * maxVal)

                // 2. complete separation
                val t0 = System.nanoTime()
                val stems = sep.separate(src, out)
                println("separated ${"%.1f".format(src.durationSec)} s in ${"%.1f".format((System.nanoTime() - t0) / 1e9)} s")
                for ((name, file) in stems) {
                    val snr = snr(WavReader(File(ref, "$name.wav")), WavReader(file))
                    println("stem $name: ${"%.1f".format(snr)} dB SNR against PyTorch")
                    assertTrue("stem $name differs from the reference ($snr dB)", snr > 35)
                }
            }
        }
    }

    private fun snr(ref: WavReader, got: WavReader): Double {
        ref.use { r -> got.use { g ->
            assertTrue("length ${g.frames} vs ${r.frames}", r.frames == g.frames)
            val n = r.frames.toInt()
            val a = FloatArray(n * 2); val b = FloatArray(n * 2)
            r.read(0, n, a); g.read(0, n, b)
            var sig = 0.0; var err = 0.0
            for (i in a.indices) { sig += a[i] * a[i]; val d = a[i] - b[i]; err += d * d }
            return 10 * log10((sig + 1e-12) / (err + 1e-12))
        } }
    }
}
