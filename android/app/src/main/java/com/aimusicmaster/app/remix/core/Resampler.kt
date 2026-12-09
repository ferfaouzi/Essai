package com.aimusicmaster.app.remix.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Band-limited resampling (Kaiser-windowed sinc, 32 zero crossings, table-interpolated), any rate to any rate.
 * Works on whole planar channels or streams through a WAV file in blocks.
 */
class Resampler(val inRate: Int, val outRate: Int) {
    private val ratio = outRate.toDouble() / inRate
    private val cutoff = 0.95 * minOf(1.0, ratio)       // relative to the input Nyquist
    private val zeros = 32
    private val half = (zeros / cutoff).toInt() + 1    // taps on each side (input samples)
    private val phases = 512
    private val table: FloatArray

    init {
        val beta = 8.6
        val len = half * phases + 1
        table = FloatArray(len) { i ->
            val x = i.toDouble() / phases                 // distance in input samples
            val sx = x * cutoff
            val sinc = if (sx == 0.0) 1.0 else sin(PI * sx) / (PI * sx)
            val r = x / half
            val w = if (r >= 1.0) 0.0 else bessel0(beta * sqrt(1 - r * r)) / bessel0(beta)
            (cutoff * sinc * w).toFloat()
        }
    }

    private fun bessel0(x: Double): Double {
        var sum = 1.0; var term = 1.0; var k = 1
        while (term > 1e-12 * sum) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k++ }
        return sum
    }

    private fun kernel(d: Double): Float {
        val a = abs(d) * phases
        val i = a.toInt()
        if (i >= table.size - 1) return 0f
        val f = (a - i).toFloat()
        return table[i] + (table[i + 1] - table[i]) * f
    }

    fun outLength(inLength: Long): Long = floor(inLength * ratio).toLong()

    /** Resamples one channel [x] completely. */
    fun process(x: FloatArray): FloatArray {
        if (inRate == outRate) return x.copyOf()
        val n = outLength(x.size.toLong()).toInt()
        val y = FloatArray(n)
        for (j in 0 until n) {
            val t = j / ratio
            val c = floor(t).toInt()
            var acc = 0f
            for (i in c - half + 1..c + half) {
                if (i < 0 || i >= x.size) continue
                acc += x[i] * kernel(t - i)
            }
            y[j] = acc
        }
        return y
    }

    /**
     * Streams [src] (any rate, any channel count) to [dst] at [outRate]; [mono] mixes channels down, otherwise
     * the channel count is kept (mono files become stereo when [stereo] is set).
     */
    fun process(src: WavReader, dst: WavWriter, mono: Boolean = false, stereo: Boolean = false, progress: (Float) -> Unit = {}) {
        val inCh = src.channels
        val outCh = dst.channels
        val total = outLength(src.frames)
        val block = 16384
        val ctx = half + 2
        val inBlock = FloatArray((block / ratio).toInt() * inCh + (2 * ctx + 4) * inCh + 64)
        val out = FloatArray(block * outCh)
        var j0 = 0L
        while (j0 < total) {
            val n = minOf(block.toLong(), total - j0).toInt()
            val first = floor(j0 / ratio).toLong() - ctx
            val count = (floor((j0 + n) / ratio).toLong() + ctx) - first + 1
            val buf = if (count * inCh <= inBlock.size) inBlock else FloatArray((count * inCh).toInt())
            src.read(first, count.toInt(), buf)
            for (jj in 0 until n) {
                val j = j0 + jj
                val t = if (inRate == outRate) j.toDouble() else j / ratio
                val c = floor(t).toLong()
                var l = 0f; var r = 0f
                if (inRate == outRate) {
                    val o = ((c - first) * inCh).toInt()
                    l = buf[o]; r = if (inCh > 1) buf[o + 1] else l
                } else {
                    for (i in c - half + 1..c + half) {
                        val k = kernel(t - i)
                        val o = ((i - first) * inCh).toInt()
                        l += buf[o] * k
                        r += (if (inCh > 1) buf[o + 1] else buf[o]) * k
                    }
                }
                if (mono || outCh == 1) {
                    out[jj] = if (inCh > 1) (l + r) * 0.5f else l
                } else {
                    out[2 * jj] = l; out[2 * jj + 1] = r
                }
            }
            dst.write(out, n)
            j0 += n
            progress(j0.toFloat() / total)
        }
    }
}
