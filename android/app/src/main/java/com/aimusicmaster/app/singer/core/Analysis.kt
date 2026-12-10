package com.aimusicmaster.app.singer.core

import com.aimusicmaster.app.remix.core.Fft
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Key detection: chroma from the spectrum, matched against the Krumhansl-Kessler major / minor key profiles. */
object KeyDetect {
    val NOTES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    data class Key(val tonic: Int, val minor: Boolean, val confidence: Double) {
        /** ACE-Step's keyscale text, e.g. "A minor". */
        val label get() = NOTES[tonic] + if (minor) " minor" else " major"
    }

    /** [mono] at [sr] (22.05 kHz is plenty). */
    fun chroma(mono: FloatArray, sr: Int): DoubleArray {
        val n = 8192
        val fft = Fft(n)
        val win = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
        val re = FloatArray(n); val im = FloatArray(n)
        val chroma = DoubleArray(12)
        val binNote = IntArray(n / 2) { k ->
            val f = k.toDouble() * sr / n
            if (f < 55 || f > 2000) -1 else (((12 * ln(f / 440.0) / ln(2.0)).roundToInt() + 69 + 1200) % 12)
        }
        var p = 0
        while (p + n <= mono.size) {
            for (i in 0 until n) { re[i] = mono[p + i] * win[i]; im[i] = 0f }
            fft.transform(re, im)
            for (k in 1 until n / 2) {
                val c = binNote[k]
                if (c >= 0) chroma[c] += sqrt((re[k] * re[k] + im[k] * im[k]).toDouble())
            }
            p += n / 2
        }
        return chroma
    }

    fun detect(mono: FloatArray, sr: Int): Key? {
        val c = chroma(mono, sr)
        if (c.sum() <= 0) return null
        var best: Key? = null; var bestR = -2.0; var second = -2.0
        for (t in 0 until 12) for (minor in listOf(false, true)) {
            val prof = if (minor) MINOR else MAJOR
            val r = corr(c, DoubleArray(12) { prof[(it - t + 12) % 12] })
            if (r > bestR) { second = bestR; bestR = r; best = Key(t, minor, 0.0) } else if (r > second) second = r
        }
        return best?.copy(confidence = ((bestR - second) * 5).coerceIn(0.0, 1.0))
    }

    private fun corr(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average(); val mb = b.average()
        var s = 0.0; var sa = 0.0; var sb = 0.0
        for (i in a.indices) { s += (a[i] - ma) * (b[i] - mb); sa += (a[i] - ma) * (a[i] - ma); sb += (b[i] - mb) * (b[i] - mb) }
        return s / sqrt(sa * sb + 1e-12)
    }
}

/** One lyric line and when it is sung (seconds). */
@Serializable
data class TimedLine(val text: String, val start: Double, val end: Double)

/**
 * Karaoke timing without a speech model: the sung phrases are found on the separated voice (level above the
 * song's vocal floor, short gaps bridged), then given to the lyric lines in order. Phrases are merged or split until
 * there is one per line. Approximate by nature; the editor lets the user move any region by hand.
 */
object LyricTiming {
    private const val HOP = 0.02

    fun lines(lyrics: String): List<String> = lyrics.lines().map { it.trim() }
        .filter { it.isNotEmpty() && !(it.startsWith("[") && it.endsWith("]")) }

    /** Voice level per 20 ms frame (dB). */
    fun envelope(mono: FloatArray, sr: Int): DoubleArray {
        val hop = (HOP * sr).toInt()
        val n = mono.size / hop
        return DoubleArray(n) { f ->
            var s = 0.0
            for (i in f * hop until (f + 1) * hop) s += mono[i] * mono[i]
            10 * log10(s / hop + 1e-12)
        }
    }

    /** Sung phrases (start, end) in seconds. */
    fun phrases(env: DoubleArray): List<Pair<Double, Double>> {
        if (env.isEmpty()) return emptyList()
        val sorted = env.sorted()
        val loud = sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)]
        val thr = maxOf(loud - 28, -60.0)
        // smooth over 100 ms
        val on = BooleanArray(env.size) { i ->
            var s = 0.0; var c = 0
            for (j in (i - 2).coerceAtLeast(0)..(i + 2).coerceAtMost(env.size - 1)) { s += env[j]; c++ }
            s / c > thr
        }
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0
        while (i < on.size) {
            if (!on[i]) { i++; continue }
            var j = i
            while (j < on.size && on[j]) j++
            out += i * HOP to j * HOP
            i = j
        }
        // bridge gaps under 0.3 s, drop blips under 0.25 s
        val merged = ArrayList<Pair<Double, Double>>()
        for (p in out) {
            val last = merged.lastOrNull()
            if (last != null && p.first - last.second < 0.3) merged[merged.size - 1] = last.first to p.second else merged += p
        }
        return merged.filter { it.second - it.first >= 0.25 }
    }

    /** Gives each line a phrase: merges across the smallest gaps or splits the longest phrases until counts match. */
    fun align(lines: List<String>, phrases: List<Pair<Double, Double>>, duration: Double): List<TimedLine> {
        if (lines.isEmpty()) return emptyList()
        val ph = phrases.toMutableList()
        if (ph.isEmpty()) {
            val step = duration / lines.size
            return lines.mapIndexed { i, l -> TimedLine(l, i * step, (i + 1) * step) }
        }
        while (ph.size > lines.size) {
            var bi = 0; var bg = Double.MAX_VALUE
            for (k in 0 until ph.size - 1) { val g = ph[k + 1].first - ph[k].second; if (g < bg) { bg = g; bi = k } }
            ph[bi] = ph[bi].first to ph[bi + 1].second
            ph.removeAt(bi + 1)
        }
        while (ph.size < lines.size) {
            // split the longest phrase in proportion to the syllables of the lines it will carry
            val k = ph.indices.maxBy { ph[it].second - ph[it].first }
            val (a, b) = ph[k]
            val li = k.coerceAtMost(lines.size - 2)
            val sa = Syllables.count(lines[li]).coerceAtLeast(1); val sb = Syllables.count(lines[li + 1]).coerceAtLeast(1)
            val cut = a + (b - a) * sa / (sa + sb)
            ph[k] = a to cut
            ph.add(k + 1, cut to b)
        }
        return lines.mapIndexed { i, l -> TimedLine(l, ph[i].first, ph[i].second) }
    }
}

/** Rough syllable count, shown next to each line to help fit the words to the bars. */
object Syllables {
    private val latinVowels = Regex("[aeiouyàâäéèêëîïôöùûüœæ]+", RegexOption.IGNORE_CASE)

    fun count(line: String): Int {
        var n = 0
        for (w in Regex("[\\p{L}']+").findAll(line).map { it.value }) {
            n += if (w.any { it in '؀'..'ۿ' }) arabic(w) else latin(w)
        }
        return n
    }

    private fun latin(w: String): Int {
        var s = w.lowercase()
        if (s.length > 3 && (s.endsWith("es") || s.endsWith("e")) && !s.endsWith("ée")) s = s.removeSuffix("s").removeSuffix("e")
        return latinVowels.findAll(s).count().coerceAtLeast(1)
    }

    /** Arabic script writes long vowels only: about one syllable per consonant pair, plus long vowels. */
    private fun arabic(w: String): Int {
        val letters = w.count { it in 'ء'..'ي' }
        val long = w.count { it == 'ا' || it == 'و' || it == 'ي' }
        return ((letters - long + 1) / 2 + long / 2).coerceAtLeast(1)
    }
}

/** Puts [replacement] over [base] inside [t0, t1] seconds with short equal-power crossfades; the rest is bit-identical. */
object Splice {
    fun region(base: File, replacement: File, out: File, t0: Double, t1: Double, fadeSec: Double = 0.08) {
        WavReader(base).use { a ->
            WavReader(replacement).use { b ->
                val sr = a.sampleRate
                require(b.sampleRate == sr) { "different sample rates" }
                val ch = a.channels
                val i0 = (t0 * sr).toLong().coerceAtLeast(0); val i1 = (t1 * sr).toLong().coerceAtMost(a.frames)
                val fade = (fadeSec * sr).toLong().coerceAtLeast(1)
                val tmp = File(out.path + ".tmp")
                WavWriter(tmp, sr, ch).use { w ->
                    val block = 16384
                    val ba = FloatArray(block * ch); val bb = FloatArray(block * b.channels); val o = FloatArray(block * ch)
                    var pos = 0L
                    while (pos < a.frames) {
                        val n = minOf(block.toLong(), a.frames - pos).toInt()
                        a.read(pos, n, ba)
                        val touches = pos + n > i0 - fade && pos < i1 + fade
                        if (!touches) { w.write(ba, n); pos += n; continue }
                        b.read(pos, n, bb)
                        for (i in 0 until n) {
                            val f = pos + i
                            // weight of the replacement: 0 outside, 1 inside, cosine ramps across both edges
                            val wgt = when {
                                f < i0 - fade || f >= i1 + fade -> 0.0
                                f < i0 + fade && i0 > 0 -> 0.5 - 0.5 * cos(PI * (f - (i0 - fade)) / (2.0 * fade))
                                f >= i1 - fade && i1 < a.frames -> 0.5 + 0.5 * cos(PI * (f - (i1 - fade)) / (2.0 * fade))
                                else -> 1.0
                            }
                            val wa = sqrt(1 - wgt).toFloat(); val wb = sqrt(wgt).toFloat()
                            for (c in 0 until ch) {
                                val vb = bb[i * b.channels + c.coerceAtMost(b.channels - 1)]
                                o[i * ch + c] = if (wgt <= 0) ba[i * ch + c] else ba[i * ch + c] * wa + vb * wb
                            }
                        }
                        w.write(o, n)
                        pos += n
                    }
                }
                if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
            }
        }
    }
}
