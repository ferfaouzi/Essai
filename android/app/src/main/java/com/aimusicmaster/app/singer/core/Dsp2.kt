package com.aimusicmaster.app.singer.core

import com.aimusicmaster.app.remix.core.Resampler
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** RBJ biquad (cookbook): low/high shelf, peaking EQ, high-pass. One instance per channel. */
class Eq private constructor(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
    private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f

    fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun copy() = Eq(b0, b1, b2, a1, a2)

    companion object {
        private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            Eq((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())

        fun highPass(f: Double, sr: Int, q: Double = 0.707): Eq {
            val w = 2 * PI * f / sr; val c = cos(w); val al = sin(w) / (2 * q)
            return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
        }

        fun lowPass(f: Double, sr: Int, q: Double = 0.707): Eq {
            val w = 2 * PI * f / sr; val c = cos(w); val al = sin(w) / (2 * q)
            return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
        }

        fun peak(f: Double, gainDb: Double, q: Double, sr: Int): Eq {
            val a = 10.0.pow(gainDb / 40); val w = 2 * PI * f / sr; val c = cos(w); val al = sin(w) / (2 * q)
            return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }

        fun lowShelf(f: Double, gainDb: Double, sr: Int): Eq {
            val a = 10.0.pow(gainDb / 40); val w = 2 * PI * f / sr; val c = cos(w); val s = sin(w)
            val al = s / 2 * sqrt(2.0); val sa = 2 * sqrt(a) * al
            return make(a * ((a + 1) - (a - 1) * c + sa), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - sa),
                (a + 1) + (a - 1) * c + sa, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - sa)
        }

        fun highShelf(f: Double, gainDb: Double, sr: Int): Eq {
            val a = 10.0.pow(gainDb / 40); val w = 2 * PI * f / sr; val c = cos(w); val s = sin(w)
            val al = s / 2 * sqrt(2.0); val sa = 2 * sqrt(a) * al
            return make(a * ((a + 1) + (a - 1) * c + sa), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - sa),
                (a + 1) - (a - 1) * c + sa, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - sa)
        }
    }
}

fun dbToGain(db: Double) = 10.0.pow(db / 20).toFloat()
fun gainToDb(g: Double) = if (g <= 1e-9) -180.0 else 20 * log10(g)

/** Whole WAV in memory as planar channels (used on bounded pieces only). */
fun readPlanar(r: WavReader, start: Long, count: Int): Array<FloatArray> {
    val inter = FloatArray(count * r.channels)
    r.read(start, count, inter)
    return Array(r.channels) { c -> FloatArray(count) { inter[it * r.channels + c] } }
}

fun writePlanar(w: WavWriter, ch: Array<FloatArray>, from: Int = 0, count: Int = ch[0].size - from) {
    val n = ch.size
    val inter = FloatArray(count * n)
    for (i in 0 until count) for (c in 0 until n) inter[i * n + c] = ch[c][from + i]
    w.write(inter, count)
}

/**
 * Pitch change that keeps the length: the audio is resampled (pitch and speed change together), then WSOLA puts the
 * duration back by repeating / skipping waveform-aligned grains. Grain positions are chosen on the mid channel and
 * applied to both channels, so the stereo image stays intact. Good for small corrections (a few semitones); like
 * every pitch change without formant correction, large shifts make the voice sound smaller / bigger.
 */
object PitchShift {
    private const val N = 2048            // grain (46 ms at 44.1 kHz)
    private const val HS = N / 2          // synthesis hop
    private const val TOL = 512           // search range for the best aligned grain
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }

    fun shift(ch: Array<FloatArray>, semitones: Double, sr: Int): Array<FloatArray> {
        if (abs(semitones) < 0.01) return ch.map { it.copyOf() }.toTypedArray()
        val r = 2.0.pow(semitones / 12)
        val len = ch[0].size
        // 1) faster/slower playback: pitch x r, length / r
        val inRate = (sr * r).roundToInt()
        val res = Resampler(inRate, sr)
        val fast = ch.map { res.process(it) }.toTypedArray()
        // 2) WSOLA back to the original length
        return stretch(fast, len)
    }

    /** WSOLA: makes [x] exactly [outLen] samples long without changing its pitch. */
    fun stretch(x: Array<FloatArray>, outLen: Int): Array<FloatArray> {
        val inLen = x[0].size
        val out = Array(x.size) { FloatArray(outLen + N) }
        val norm = FloatArray(outLen + N)
        val mid = FloatArray(inLen) { i -> var s = 0f; for (c in x) s += c[i]; s / x.size }
        val ha = HS.toDouble() * inLen / outLen.coerceAtLeast(1)
        var prev = 0
        var k = 0
        while (true) {
            val o = k * HS
            if (o >= outLen) break
            val nominal = (k * ha).roundToInt()
            val pos = if (k == 0) 0 else best(mid, prev + HS, nominal, inLen)
            for (c in x.indices) {
                val src = x[c]; val dst = out[c]
                for (i in 0 until N) {
                    val si = pos + i
                    if (si >= inLen) break
                    dst[o + i] += src[si] * window[i]
                }
            }
            for (i in 0 until N) norm[o + i] += window[i]
            prev = pos
            k++
        }
        return Array(x.size) { c -> FloatArray(outLen) { i -> val n = norm[i]; if (n > 1e-3f) out[c][i] / n else out[c][i] } }
    }

    /** Grain start near [nominal] whose waveform best continues the natural continuation at [natural]. */
    private fun best(mid: FloatArray, natural: Int, nominal: Int, len: Int): Int {
        val lo = (nominal - TOL).coerceAtLeast(0)
        val hi = (nominal + TOL).coerceAtMost(len - N - 1)
        if (hi <= lo || natural + N >= len) return nominal.coerceIn(0, (len - 1).coerceAtLeast(0))
        var bestPos = nominal.coerceIn(lo, hi); var bestScore = Double.NEGATIVE_INFINITY
        // coarse search on every 4th sample over a 512-sample window, then refine around the winner
        fun score(p: Int, step: Int): Double {
            var s = 0.0; var e = 0.0
            var i = 0
            while (i < N / 2) {
                val a = mid[p + i]; s += a * mid[natural + i]; e += a * a; i += step
            }
            return if (e > 0) s / sqrt(e) else 0.0
        }
        var p = lo
        while (p <= hi) { val s = score(p, 4); if (s > bestScore) { bestScore = s; bestPos = p }; p += 4 }
        val c = bestPos; bestScore = Double.NEGATIVE_INFINITY
        for (q in (c - 3).coerceAtLeast(lo)..(c + 3).coerceAtMost(hi)) { val s = score(q, 2); if (s > bestScore) { bestScore = s; bestPos = q } }
        return bestPos
    }
}

/** Fractional delay line (linear interpolation). */
class DelayLine(maxSamples: Int) {
    private val buf = FloatArray(maxSamples + 2)
    private var w = 0
    fun push(x: Float) { buf[w] = x; w = (w + 1) % buf.size }
    /** Sample written [d] samples ago (d >= 1). */
    fun tap(d: Float): Float {
        val p = w - d
        var i = kotlin.math.floor(p).toInt()
        val f = p - i
        i = ((i % buf.size) + buf.size) % buf.size
        val j = (i + 1) % buf.size
        return buf[i] * (1 - f) + buf[j] * f
    }
}

/** Downward expander: lowers what stays well below the voice level (breaths, hiss and bleed between phrases). */
class Gate(sr: Int, private val thresholdDb: Double, private val rangeDb: Double = 18.0) {
    private val att = exp(-1.0 / (0.002 * sr)).toFloat()
    private val rel = exp(-1.0 / (0.120 * sr)).toFloat()
    private var env = 0f
    private var g = 1f
    private val floor = dbToGain(-rangeDb)
    private val thr = dbToGain(thresholdDb)

    fun gain(level: Float): Float {
        env = if (level > env) level else env * 0.9995f + level * 0.0005f
        val target = if (env >= thr) 1f else max(floor, (env / thr).pow(2))
        g = if (target > g) att * g + (1 - att) * target else rel * g + (1 - rel) * target
        return g
    }
}

/** Feed-forward RMS compressor with soft knee. */
class Compressor(sr: Int, private val thresholdDb: Double, private val ratio: Double, attackMs: Double = 10.0, releaseMs: Double = 150.0) {
    private val att = exp(-1.0 / (attackMs / 1000 * sr))
    private val rel = exp(-1.0 / (releaseMs / 1000 * sr))
    private var env = 0.0
    private var grDb = 0.0
    private val knee = 6.0

    /** Gain for the sample whose (stereo-max) level is [x]. */
    fun gain(x: Float): Float {
        val p = x.toDouble() * x
        env = if (p > env) att * env + (1 - att) * p else rel * env + (1 - rel) * p
        val lvl = 10 * log10(env + 1e-12)
        val over = lvl - thresholdDb
        val target = when {
            over <= -knee / 2 -> 0.0
            over >= knee / 2 -> over * (1 - 1 / ratio)
            else -> (1 - 1 / ratio) * (over + knee / 2).pow(2) / (2 * knee)
        }
        grDb = target
        return dbToGain(-grDb)
    }
}

/** Look-ahead brick-wall peak limiter (true peaks are approximated by sample peaks with 1 dB of margin). */
class Limiter(sr: Int, ceilingDb: Double, channels: Int) {
    private val la = (0.005 * sr).toInt().coerceAtLeast(1)
    private val ceil = dbToGain(ceilingDb)
    private val lines = Array(channels) { FloatArray(la) }
    private val peaks = FloatArray(la)
    private var pos = 0
    private var g = 1f
    private val rel = exp(-1.0 / (0.08 * sr)).toFloat()
    val latency get() = la

    /** Processes one frame in place; output is delayed by [latency] frames. */
    fun process(frame: FloatArray) {
        var pk = 0f
        for (c in frame.indices) pk = max(pk, abs(frame[c]))
        peaks[pos] = pk
        var winMax = 0f
        for (p in peaks) if (p > winMax) winMax = p
        val target = if (winMax > ceil) ceil / winMax else 1f
        g = if (target < g) target else rel * g + (1 - rel) * target
        for (c in frame.indices) {
            val d = lines[c][pos]
            lines[c][pos] = frame[c]
            frame[c] = (d * g).coerceIn(-ceil, ceil)
        }
        pos = (pos + 1) % la
    }
}

/** Integrated loudness (ITU-R BS.1770 K-weighting, 400 ms blocks, absolute and relative gates) of a WAV, in LUFS. */
object Loudness {
    fun lufs(file: File): Double = WavReader(file).use { r ->
        val sr = r.sampleRate
        val shelves = Array(r.channels) { Eq.highShelf(1500.0, 4.0, sr) }
        val hps = Array(r.channels) { Eq.highPass(38.0, sr, 0.5) }
        val block = (0.4 * sr).toInt(); val hop = (0.1 * sr).toInt()
        val sq = ArrayList<Double>()
        val buf = FloatArray(hop * r.channels)
        var pos = 0L
        val ring = ArrayDeque<Double>()
        while (pos < r.frames) {
            val n = minOf(hop.toLong(), r.frames - pos).toInt()
            r.read(pos, n, buf)
            var s = 0.0
            for (i in 0 until n) for (c in 0 until r.channels) {
                val y = hps[c].process(shelves[c].process(buf[i * r.channels + c]))
                s += y * y
            }
            ring.addLast(s); if (ring.size > block / hop) ring.removeFirst()
            if (ring.size == block / hop) sq += ring.sum() / block
            pos += n
        }
        fun l(ms: Double) = -0.691 + 10 * log10(ms + 1e-12)
        val abs = sq.filter { l(it) > -70 }
        if (abs.isEmpty()) return -70.0
        val rel = l(abs.average()) - 10
        val gated = abs.filter { l(it) > rel }
        if (gated.isEmpty()) -70.0 else l(gated.average())
    }
}

internal fun clamp01(x: Double) = x.coerceIn(0.0, 1.0)
internal fun lnSafe(x: Double) = ln(max(1e-12, x))
