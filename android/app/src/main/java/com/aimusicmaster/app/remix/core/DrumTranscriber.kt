package com.aimusicmaster.app.remix.core

import kotlin.math.sqrt

/** A drum hit found on the separated drum track. */
data class DrumHit(val time: Double, val kind: Kind, val strength: Float) {
    enum class Kind { LOW, MID, HIGH }    // kick / snare / hi-hat, or doum / tek / ka on a darbouka
}

/**
 * Finds the hits of a drum track (22.05 kHz mono): spectral flux in three bands, adaptive-threshold peak picking,
 * then each hit is labelled by the band that rose most. Times are exact to ~6 ms (128-sample hop), so the new
 * percussion falls exactly where the original hits were.
 */
object DrumTranscriber {
    private const val N = 1024
    private const val HOP = 128

    fun hits(audio: FloatArray, sr: Int = 22_050): List<DrumHit> {
        val fft = Fft(N)
        val win = FloatArray(N) { (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / N)).toFloat() }
        val frames = audio.size / HOP
        if (frames < 4) return emptyList()
        val bandOf = IntArray(N / 2 + 1) { f ->
            val hz = f.toDouble() * sr / N
            when { hz < 150 -> 0; hz < 2500 -> 1; else -> 2 }
        }
        val flux = Array(3) { FloatArray(frames) }
        val re = FloatArray(N); val im = FloatArray(N)
        var prev = FloatArray(N / 2 + 1); var cur = FloatArray(N / 2 + 1)
        for (t in 0 until frames) {
            val c = t * HOP - N / 2
            for (n in 0 until N) { val i = c + n; re[n] = if (i in audio.indices) audio[i] * win[n] else 0f; im[n] = 0f }
            fft.transform(re, im)
            for (f in 0..N / 2) {
                val m = sqrt(re[f] * re[f] + im[f] * im[f])
                cur[f] = m
                if (t > 0) { val d = m - prev[f]; if (d > 0) flux[bandOf[f]][t] += d }
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        // normalise each band by its own loud level so quiet hi-hats are not lost under the kick
        for (b in 0 until 3) {
            val sorted = flux[b].sorted()
            val ref = sorted[(sorted.size * 0.98).toInt().coerceAtMost(sorted.size - 1)].coerceAtLeast(1e-6f)
            for (t in 0 until frames) flux[b][t] /= ref
        }
        val total = FloatArray(frames) { flux[0][it] * 1.2f + flux[1][it] + flux[2][it] * 0.8f }
        val out = ArrayList<DrumHit>()
        val fps = sr.toDouble() / HOP
        val minGap = (0.06 * fps).toInt()
        val w = (0.1 * fps).toInt()
        var last = -minGap
        for (t in 1 until frames - 1) {
            val v = total[t]
            if (v <= total[t - 1] || v < total[t + 1]) continue
            var mean = 0f; var n = 0
            for (k in maxOf(0, t - 4 * w)..minOf(frames - 1, t + w)) { mean += total[k]; n++ }
            mean /= n
            if (v < 0.25f || v < mean * 1.6f + 0.08f || t - last < minGap) continue
            last = t
            val kind = when {
                flux[0][t] * 1.3f >= flux[1][t] && flux[0][t] >= flux[2][t] -> DrumHit.Kind.LOW
                flux[1][t] >= flux[2][t] * 0.9f -> DrumHit.Kind.MID
                else -> DrumHit.Kind.HIGH
            }
            out += DrumHit(t / fps, kind, v.coerceAtMost(2f) / 2f)
        }
        return out
    }
}
