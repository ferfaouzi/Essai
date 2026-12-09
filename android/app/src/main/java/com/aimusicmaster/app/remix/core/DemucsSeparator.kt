package com.aimusicmaster.app.remix.core

import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The core Demucs v4 network (htdemucs_6s) without its STFT / iSTFT, as exported by tools/remix/convert_models.py.
 * Inputs: mix (1, 2, segment) and spec (1, 4, 2048, 336). Outputs: out_spec (1, S, 4, 2048, 336), out_wave (1, S, 2, segment).
 * All buffers are direct (native memory), so a segment does not weigh on the Java heap.
 */
interface SeparationNetwork : Closeable {
    val sources: List<String>
    fun run(mix: FloatBuffer, spec: FloatBuffer, outSpec: FloatBuffer, outWave: FloatBuffer)
}

class SeparationCancelled : Exception("cancelled")

/**
 * Hybrid Transformer Demucs source separation, ported from demucs/apply.py + demucs.onnx: the song is normalised,
 * cut in 7.8 s segments with 25 % overlap, each segment goes through STFT -> network -> iSTFT + time branch, and
 * the segments are cross-faded with the same triangular weights as the reference. The whole song is never in memory:
 * segments are read from the WAV on disk and finished audio is streamed to one 16-bit WAV per stem.
 */
class DemucsSeparator(private val net: SeparationNetwork) {
    companion object {
        const val SR = 44_100
        const val SEGMENT = 343_980          // int(7.8 s * 44100)
        const val NFFT = 4096
        const val HOP = 1024
        const val BINS = 2048
        const val FRAMES = 336               // ceil(SEGMENT / HOP)
        const val OVERLAP = 0.25
        val STRIDE = ((1 - OVERLAP) * SEGMENT).toInt()

        fun direct(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    private val fft = Fft(NFFT)
    private val window = FloatArray(NFFT) { (0.5 - 0.5 * cos(2.0 * PI * it / NFFT)).toFloat() } // periodic Hann
    private val norm = (1.0 / sqrt(NFFT.toDouble())).toFloat()
    private val re = FloatArray(NFFT)
    private val im = FloatArray(NFFT)
    private val S get() = net.sources.size

    /** Mean and (unbiased) standard deviation of the mono mix, like demucs.separate. */
    fun stats(src: WavReader): Pair<Float, Float> {
        val block = 65536
        val buf = FloatArray(block * 2)
        var sum = 0.0; var sum2 = 0.0
        var pos = 0L
        while (pos < src.frames) {
            val n = minOf(block.toLong(), src.frames - pos).toInt()
            src.read(pos, n, buf)
            for (i in 0 until n) { val m = (buf[2 * i] + buf[2 * i + 1]) * 0.5; sum += m; sum2 += m * m }
            pos += n
        }
        val n = src.frames.toDouble().coerceAtLeast(2.0)
        val mean = sum / n
        val variance = ((sum2 - n * mean * mean) / (n - 1)).coerceAtLeast(1e-12)
        return mean.toFloat() to sqrt(variance).toFloat()
    }

    /**
     * Separates [src] (44.1 kHz stereo WAV) into one WAV per source in [outDir] (named after the sources).
     * [progress] gets 0..1 after each segment. Returns the stem files by source name.
     */
    fun separate(
        src: WavReader,
        outDir: File,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Map<String, File> {
        require(src.sampleRate == SR && src.channels == 2) { "the separator needs 44.1 kHz stereo" }
        outDir.mkdirs()
        val (mean, std) = stats(src)
        val length = src.frames
        val S = S
        val offsets = generateSequence(0L) { it + STRIDE }.takeWhile { it < length }.toList()
        val weight = FloatArray(SEGMENT) { i ->
            val half = SEGMENT / 2
            (if (i < half) (i + 1) else (SEGMENT - i)).toFloat() / half
        }
        val mixIn = direct(2 * SEGMENT)
        val specIn = direct(4 * BINS * FRAMES)
        val outSpec = direct(S * 4 * BINS * FRAMES)
        val outWave = direct(S * 2 * SEGMENT)
        val raw = FloatArray(2 * SEGMENT)
        val planar = Array(2) { FloatArray(SEGMENT) }
        val chunkOut = Array(S) { Array(2) { FloatArray(SEGMENT) } }
        // accumulators for the window that starts at the current offset
        val acc = Array(S) { Array(2) { FloatArray(SEGMENT) } }
        val accW = FloatArray(SEGMENT)
        val files = net.sources.associateWith { File(outDir, "$it.wav") }
        val writers = net.sources.map { WavWriter(files.getValue(it), SR, 2) }
        val inter = FloatArray(2 * STRIDE.coerceAtLeast(SEGMENT))
        try {
            for ((k, offset) in offsets.withIndex()) {
                if (cancelled()) throw SeparationCancelled()
                val chunkLen = minOf(SEGMENT.toLong(), length - offset).toInt()
                val delta = SEGMENT - chunkLen
                val start = offset - delta / 2
                src.read(start, SEGMENT, raw)
                for (i in 0 until SEGMENT) {
                    val f = start + i
                    val inside = f in 0 until length
                    planar[0][i] = if (inside) (raw[2 * i] - mean) / std else 0f
                    planar[1][i] = if (inside) (raw[2 * i + 1] - mean) / std else 0f
                }
                mixIn.clear(); mixIn.put(planar[0]); mixIn.put(planar[1]); mixIn.rewind()
                stft(planar, specIn)
                net.run(mixIn, specIn, outSpec, outWave)
                istft(outSpec, outWave, chunkOut)
                // centre trim (a short last chunk was padded on both sides) and cross-fade into the accumulators
                val trim = delta / 2
                for (s in 0 until S) for (c in 0 until 2) {
                    val a = acc[s][c]; val o = chunkOut[s][c]
                    for (i in 0 until chunkLen) a[i] += weight[i] * o[trim + i]
                }
                for (i in 0 until chunkLen) accW[i] += weight[i]
                // everything before the next offset is final
                val last = k == offsets.lastIndex
                val done = if (last) chunkLen else STRIDE
                for (s in 0 until S) {
                    for (i in 0 until done) {
                        val w = accW[i]
                        inter[2 * i] = acc[s][0][i] / w * std + mean
                        inter[2 * i + 1] = acc[s][1][i] / w * std + mean
                    }
                    writers[s].write(inter, done)
                    if (!last) for (c in 0 until 2) {
                        val a = acc[s][c]
                        System.arraycopy(a, STRIDE, a, 0, SEGMENT - STRIDE)
                        java.util.Arrays.fill(a, SEGMENT - STRIDE, SEGMENT, 0f)
                    }
                }
                if (!last) {
                    System.arraycopy(accW, STRIDE, accW, 0, SEGMENT - STRIDE)
                    java.util.Arrays.fill(accW, SEGMENT - STRIDE, SEGMENT, 0f)
                }
                progress((k + 1).toFloat() / offsets.size)
            }
        } finally {
            writers.forEach { it.close() }
        }
        return files
    }

    /** Reflect padding like torch's F.pad(mode="reflect") (the edge sample is not repeated). */
    private fun reflect(x: FloatArray, left: Int, right: Int): FloatArray {
        val n = x.size
        val out = FloatArray(n + left + right)
        System.arraycopy(x, 0, out, left, n)
        for (i in 0 until left) out[left - 1 - i] = x[i + 1]
        for (i in 0 until right) out[left + n + i] = x[n - 2 - i]
        return out
    }

    /** standalone_spec + standalone_magnitude (complex as channels) for both channels of a segment. */
    internal fun stft(planar: Array<FloatArray>, spec: FloatBuffer) {
        val pad = HOP / 2 * 3
        val p2 = Array(2) { c ->
            val p1 = reflect(planar[c], pad, pad + FRAMES * HOP - SEGMENT)
            reflect(p1, NFFT / 2, NFFT / 2)
        }
        for (t in 0 until FRAMES) {
            val base = (t + 2) * HOP
            // both channels in one complex FFT: z = L + iR
            for (n in 0 until NFFT) {
                val w = window[n]
                re[n] = p2[0][base + n] * w
                im[n] = p2[1][base + n] * w
            }
            fft.transform(re, im)
            for (f in 0 until BINS) {
                val g = (NFFT - f) and (NFFT - 1)
                val lr = (re[f] + re[g]) * 0.5f * norm
                val li = (im[f] - im[g]) * 0.5f * norm
                val rr = (im[f] + im[g]) * 0.5f * norm
                val ri = -(re[f] - re[g]) * 0.5f * norm
                spec.put((0 * BINS + f) * FRAMES + t, lr)
                spec.put((1 * BINS + f) * FRAMES + t, li)
                spec.put((2 * BINS + f) * FRAMES + t, rr)
                spec.put((3 * BINS + f) * FRAMES + t, ri)
            }
        }
    }

    private val env: FloatArray by lazy {
        // window² overlap-add envelope of torch.istft over the 340 padded frames
        val total = NFFT + HOP * (FRAMES + 3)
        val e = FloatArray(total)
        for (t in 0 until FRAMES + 4) for (n in 0 until NFFT) e[t * HOP + n] += window[n] * window[n]
        e
    }

    /** standalone_mask + standalone_ispec, plus the time branch: one waveform per source and channel. */
    internal fun istft(outSpec: FloatBuffer, outWave: FloatBuffer, dst: Array<Array<FloatArray>>) {
        val S = dst.size
        val total = NFFT + HOP * (FRAMES + 3)
        val y = Array(2) { FloatArray(total) }
        val scale = 1f / sqrt(NFFT.toFloat()) // irfft (1/N) * sqrt(N) of the "normalized" inverse
        val first = NFFT / 2 + HOP / 2 * 3    // center=True trim + the ispec pad
        for (s in 0 until S) {
            java.util.Arrays.fill(y[0], 0f); java.util.Arrays.fill(y[1], 0f)
            for (t in 0 until FRAMES) {
                // C = L + iR (both Hermitian): one inverse FFT gives the left frame (real) and the right frame (imag)
                for (f in 0 until BINS + 1) {
                    val lr: Float; val li: Float; val rr: Float; val ri: Float
                    if (f < BINS) {
                        lr = outSpec.get(((s * 4 + 0) * BINS + f) * FRAMES + t)
                        li = outSpec.get(((s * 4 + 1) * BINS + f) * FRAMES + t)
                        rr = outSpec.get(((s * 4 + 2) * BINS + f) * FRAMES + t)
                        ri = outSpec.get(((s * 4 + 3) * BINS + f) * FRAMES + t)
                    } else { lr = 0f; li = 0f; rr = 0f; ri = 0f }
                    // irfft ignores the imaginary part of the DC and Nyquist bins
                    val liF = if (f == 0 || f == BINS) 0f else li
                    val riF = if (f == 0 || f == BINS) 0f else ri
                    re[f] = lr - riF; im[f] = liF + rr
                    if (f in 1 until BINS) {
                        val g = NFFT - f
                        // conj(L) + i conj(R)
                        re[g] = lr + riF; im[g] = -liF + rr
                    }
                }
                fft.transform(re, im, inverse = true)
                val base = (t + 2) * HOP
                for (n in 0 until NFFT) {
                    val w = window[n] * scale
                    y[0][base + n] += re[n] * w
                    y[1][base + n] += im[n] * w
                }
            }
            for (c in 0 until 2) {
                val d = dst[s][c]
                val waveBase = (s * 2 + c) * SEGMENT
                for (m in 0 until SEGMENT) {
                    val p = m + first
                    d[m] = y[c][p] / env[p] + outWave.get(waveBase + m)
                }
            }
        }
    }
}
