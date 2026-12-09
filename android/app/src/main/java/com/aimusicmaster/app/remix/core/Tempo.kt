package com.aimusicmaster.app.remix.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Tempo and rhythm measurements: an onset-strength envelope (spectral flux, ~86 frames/s), the BPM from its
 * autocorrelation (60-200 BPM, with a mild preference around 120 like librosa), and the similarity of two
 * envelopes, used to prove that a remix keeps the rhythm of the original.
 */
object Tempo {
    const val SR = 22_050
    const val HOP = 256
    const val FPS = SR.toDouble() / HOP
    private const val N = 1024

    /** Onset strength of 22.05 kHz mono audio: positive log-magnitude flux summed over frequencies. */
    fun envelope(audio: FloatArray): FloatArray {
        val fft = Fft(N)
        val win = FloatArray(N) { (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / N)).toFloat() }
        val frames = (audio.size / HOP).coerceAtLeast(1)
        val env = FloatArray(frames)
        val re = FloatArray(N); val im = FloatArray(N)
        var prev = FloatArray(N / 2 + 1)
        var cur = FloatArray(N / 2 + 1)
        for (t in 0 until frames) {
            val c = t * HOP - N / 2
            for (n in 0 until N) {
                val i = c + n
                re[n] = if (i in audio.indices) audio[i] * win[n] else 0f
                im[n] = 0f
            }
            fft.transform(re, im)
            var flux = 0f
            for (f in 0..N / 2) {
                val m = ln(1f + 100f * sqrt(re[f] * re[f] + im[f] * im[f]))
                cur[f] = m
                if (t > 0) { val d = m - prev[f]; if (d > 0) flux += d }
            }
            env[t] = flux
            val tmp = prev; prev = cur; cur = tmp
        }
        // remove the slowly varying part (local mean), keep the hits
        val w = 16
        val out = FloatArray(frames)
        var sum = 0f
        for (t in 0 until frames) {
            sum += env[t]
            if (t >= 2 * w) sum -= env[t - 2 * w]
            val mean = sum / minOf(t + 1, 2 * w)
            out[t] = maxOf(0f, env[t] - mean)
        }
        return out
    }

    /** Tempo in BPM of an onset envelope, or 0 when there is no clear beat. */
    fun bpm(env: FloatArray): Double {
        if (env.size < FPS * 4) return 0.0
        val minLag = (FPS * 60 / 200).toInt()
        val maxLag = (FPS * 60 / 60).toInt()
        val ac = DoubleArray(maxLag + 2)
        val mean = env.average()
        for (lag in minLag - 1..maxLag + 1) {
            var s = 0.0
            for (i in 0 until env.size - lag) s += (env[i] - mean) * (env[i + lag] - mean)
            ac[lag] = s / (env.size - lag)
        }
        var best = -1; var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val bpm = 60 * FPS / lag
            // log-normal prior centred on 120 BPM (1 octave wide), as in librosa.beat.tempo
            val prior = Math.exp(-0.5 * Math.pow(Math.log(bpm / 120) / Math.log(2.0), 2.0))
            val score = ac[lag] * prior
            if (score > bestScore) { bestScore = score; best = lag }
        }
        if (best < 0 || ac[best] <= 0) return 0.0
        // parabolic interpolation of the peak for a sub-frame lag
        val a = ac[best - 1]; val b = ac[best]; val c = ac[best + 1]
        val den = a - 2 * b + c
        val shift = if (den != 0.0) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
        return 60 * FPS / (best + shift)
    }

    /**
     * Best normalised cross-correlation of two onset envelopes within ±[maxShiftSec], and the shift that gives it.
     * 1.0 = the same hits at the same moments.
     */
    fun alignment(a: FloatArray, b: FloatArray, maxShiftSec: Double = 0.1): Pair<Double, Double> {
        val n = minOf(a.size, b.size)
        val maxShift = (maxShiftSec * FPS).toInt()
        val ma = a.take(n).average(); val mb = b.take(n).average()
        var best = -1.0; var bestShift = 0
        for (s in -maxShift..maxShift) {
            var sab = 0.0; var saa = 0.0; var sbb = 0.0
            for (i in 0 until n) {
                val j = i + s
                if (j < 0 || j >= n) continue
                val x = a[i] - ma; val y = b[j] - mb
                sab += x * y; saa += x * x; sbb += y * y
            }
            val r = if (saa > 0 && sbb > 0) sab / sqrt(saa * sbb) else 0.0
            if (r > best) { best = r; bestShift = s }
        }
        return best to bestShift / FPS
    }

    /** Is [b] the same tempo as [a] within [tol] BPM (or a clean double / half of it)? */
    fun sameTempo(a: Double, b: Double, tol: Double = 1.5): Boolean =
        abs(a - b) <= tol || abs(a - 2 * b) <= tol * 2 || abs(2 * a - b) <= tol * 2
}
