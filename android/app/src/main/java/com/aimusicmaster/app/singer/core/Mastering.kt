package com.aimusicmaster.app.singer.core

import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Automatic mastering of the final mix: rumble filter, tonal balance (EQ), bus compression, loudness to a target
 * (BS.1770 LUFS, measured on the file), then a look-ahead limiter at -1 dBFS. Two passes: the first measures, the
 * second writes.
 */
@Serializable
data class MasterSettings(
    val enabled: Boolean = true,
    val preset: String = "balanced",   // balanced | warm | bright | loud
    val targetLufs: Double = -14.0,     // streaming loudness
)

object Mastering {
    private class Tone(val lowDb: Double, val midDb: Double, val highDb: Double, val ratio: Double, val thresholdDb: Double)

    private fun tone(p: String) = when (p) {
        "warm" -> Tone(2.0, -1.0, -0.5, 2.0, -20.0)
        "bright" -> Tone(0.5, 1.0, 2.5, 2.0, -20.0)
        "loud" -> Tone(1.5, 0.5, 1.5, 3.5, -22.0)
        else -> Tone(1.0, 0.0, 1.5, 2.5, -20.0)
    }

    /** Masters [src] into [out]. Returns (loudness before, loudness after) in LUFS. */
    fun master(src: File, out: File, s: MasterSettings, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): Pair<Double, Double> {
        val before = Loudness.lufs(src)
        if (!s.enabled) {
            src.copyTo(out, overwrite = true)
            return before to before
        }
        val t = tone(s.preset)
        // pass 1: EQ + compression into a temporary file, to measure the loudness the limiter will see
        val shaped = File(out.path + ".shaped.wav")
        try {
            WavReader(src).use { r ->
                WavWriter(shaped, r.sampleRate, 2, float32 = true).use { w -> shape(r, w, t, { progress(it * 0.45f) }, cancelled) }
            }
            val lufs = Loudness.lufs(shaped)
            val gainDb = (s.targetLufs - lufs).coerceIn(-12.0, 18.0)
            progress(0.5f)
            // pass 2: gain to the target loudness, then the limiter
            WavReader(shaped).use { r ->
                val tmp = File(out.path + ".tmp")
                WavWriter(tmp, r.sampleRate, 2).use { w -> limit(r, w, dbToGain(gainDb), { progress(0.5f + it * 0.5f) }, cancelled) }
                if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
            }
        } finally {
            shaped.delete()
        }
        return before to Loudness.lufs(out)
    }

    private fun shape(r: WavReader, w: WavWriter, t: Tone, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val sr = r.sampleRate
        val chain = Array(2) {
            listOf(Eq.highPass(28.0, sr), Eq.lowShelf(110.0, t.lowDb, sr), Eq.peak(800.0, t.midDb, 0.8, sr),
                Eq.peak(3200.0, 1.0, 1.0, sr), Eq.highShelf(9000.0, t.highDb, sr))
        }
        val comp = Compressor(sr, t.thresholdDb, t.ratio, 15.0, 180.0)
        val block = 16384
        val buf = FloatArray(block * r.channels)
        val outB = FloatArray(block * 2)
        var pos = 0L
        while (pos < r.frames) {
            if (cancelled()) throw InterruptedException()
            val n = minOf(block.toLong(), r.frames - pos).toInt()
            r.read(pos, n, buf)
            for (i in 0 until n) {
                var l = buf[i * r.channels]; var rr = if (r.channels > 1) buf[i * r.channels + 1] else l
                for (e in chain[0]) l = e.process(l)
                for (e in chain[1]) rr = e.process(rr)
                val g = comp.gain(max(abs(l), abs(rr)))
                outB[2 * i] = l * g; outB[2 * i + 1] = rr * g
            }
            w.write(outB, n)
            pos += n
            progress(pos.toFloat() / r.frames)
        }
    }

    private fun limit(r: WavReader, w: WavWriter, gain: Float, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val lim = Limiter(r.sampleRate, -1.0, 2)
        val block = 16384
        val buf = FloatArray(block * 2)
        val frame = FloatArray(2)
        var pos = 0L
        var skip = lim.latency
        val total = r.frames + lim.latency
        val outB = FloatArray(block * 2)
        while (pos < total) {
            if (cancelled()) throw InterruptedException()
            val n = minOf(block.toLong(), total - pos).toInt()
            r.read(pos, n, buf)   // past the end reads zeros: flushes the look-ahead
            var o = 0
            for (i in 0 until n) {
                frame[0] = buf[2 * i] * gain; frame[1] = buf[2 * i + 1] * gain
                lim.process(frame)
                if (skip > 0) { skip--; continue }
                outB[2 * o] = frame[0]; outB[2 * o + 1] = frame[1]; o++
            }
            w.write(outB, o)
            pos += n
            progress((pos.toFloat() / total).coerceAtMost(1f))
        }
    }
}
