package com.aimusicmaster.app.daw.core

import com.aimusicmaster.app.remix.core.Fft
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time effects of the studio. Each one processes blocks of stereo audio in place, on the audio thread for
 * playback and on a worker for exports (same code, so what you hear is what you export). [update] is called when
 * the slot's parameters change; [latency] (frames) is compensated by the mixer so tracks stay aligned.
 */
interface FxProcessor {
    val latency: Int get() = 0
    fun update(s: FxSlot, bpm: Float)
    fun process(l: FloatArray, r: FloatArray, n: Int)
    fun reset() {}
}

fun createFx(type: FxType, sr: Int = SR): FxProcessor = when (type) {
    FxType.EQ10 -> Eq10Fx(sr)
    FxType.COMPRESSOR -> CompressorFx(sr)
    FxType.REVERB -> ReverbFx(sr)
    FxType.DELAY -> DelayFx(sr)
    FxType.CHORUS -> ChorusFx(sr)
    FxType.DISTORTION -> DistortionFx(sr)
    FxType.PITCH_SHIFT -> PitchShiftFx(sr)
    FxType.PITCH_CORRECT, FxType.AUTOTUNE -> AutoTuneFx(sr)
    FxType.NOISE_REDUCTION -> NoiseReductionFx(sr)
    FxType.VOCAL_ENHANCER -> VocalEnhancerFx(sr)
    FxType.BASS_BOOST -> BassBoostFx(sr)
    FxType.STEREO_WIDTH -> WidthFx(sr)
    FxType.LIMITER -> LimiterFx(sr)
    FxType.MASTERING -> MasteringFx(sr)
}

internal fun db(x: Float) = 10f.pow(x / 20f)
internal fun toDb(x: Float) = if (x <= 1e-9f) -180f else 20f * log10(x)
internal fun fastTanh(x: Float): Float {
    val c = x.coerceIn(-3f, 3f)
    return c * (27f + c * c) / (27f + 9f * c * c)
}

/** RBJ-cookbook biquad with separate state for left and right (transposed direct form II). */
class Biquad2 {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f; private var a1 = 0f; private var a2 = 0f
    private var l1 = 0f; private var l2 = 0f; private var r1 = 0f; private var r2 = 0f
    var bypass = false

    private fun set(nb0: Double, nb1: Double, nb2: Double, a0: Double, na1: Double, na2: Double) {
        b0 = (nb0 / a0).toFloat(); b1 = (nb1 / a0).toFloat(); b2 = (nb2 / a0).toFloat()
        a1 = (na1 / a0).toFloat(); a2 = (na2 / a0).toFloat()
    }

    private fun w(f: Float, sr: Int) = 2 * PI * f.coerceIn(10f, sr * 0.45f) / sr

    fun peak(f: Float, gDb: Float, q: Float, sr: Int): Biquad2 {
        bypass = abs(gDb) < 0.01f
        val a = 10.0.pow(gDb / 40.0); val w0 = w(f, sr); val al = sin(w0) / (2 * q)
        set(1 + al * a, -2 * cos(w0), 1 - al * a, 1 + al / a, -2 * cos(w0), 1 - al / a); return this
    }

    fun lowShelf(f: Float, gDb: Float, sr: Int): Biquad2 {
        bypass = abs(gDb) < 0.01f
        val a = 10.0.pow(gDb / 40.0); val w0 = w(f, sr); val al = sin(w0) / 2 * sqrt(2.0); val c = cos(w0); val sa = 2 * sqrt(a) * al
        set(a * ((a + 1) - (a - 1) * c + sa), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - sa),
            (a + 1) + (a - 1) * c + sa, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - sa); return this
    }

    fun highShelf(f: Float, gDb: Float, sr: Int): Biquad2 {
        bypass = abs(gDb) < 0.01f
        val a = 10.0.pow(gDb / 40.0); val w0 = w(f, sr); val al = sin(w0) / 2 * sqrt(2.0); val c = cos(w0); val sa = 2 * sqrt(a) * al
        set(a * ((a + 1) + (a - 1) * c + sa), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - sa),
            (a + 1) - (a - 1) * c + sa, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - sa); return this
    }

    fun lowPass(f: Float, q: Float, sr: Int): Biquad2 {
        bypass = false
        val w0 = w(f, sr); val al = sin(w0) / (2 * q); val c = cos(w0)
        set((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al); return this
    }

    fun highPass(f: Float, q: Float, sr: Int): Biquad2 {
        bypass = false
        val w0 = w(f, sr); val al = sin(w0) / (2 * q); val c = cos(w0)
        set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al); return this
    }

    fun bandPass(f: Float, q: Float, sr: Int): Biquad2 {
        bypass = false
        val w0 = w(f, sr); val al = sin(w0) / (2 * q); val c = cos(w0)
        set(al, 0.0, -al, 1 + al, -2 * c, 1 - al); return this
    }

    fun l(x: Float): Float {
        val y = b0 * x + l1
        l1 = b1 * x - a1 * y + l2; l2 = b2 * x - a2 * y
        return y
    }

    fun r(x: Float): Float {
        val y = b0 * x + r1
        r1 = b1 * x - a1 * y + r2; r2 = b2 * x - a2 * y
        return y
    }

    fun process(l: FloatArray, r: FloatArray, n: Int) {
        if (bypass) return
        for (i in 0 until n) { l[i] = l(l[i]); r[i] = r(r[i]) }
    }

    fun reset() { l1 = 0f; l2 = 0f; r1 = 0f; r2 = 0f }

    /** Gain (dB) of the filter at [f] Hz — for drawing the EQ curve. */
    fun responseDb(f: Float, sr: Int): Float {
        if (bypass) return 0f
        val wv = 2 * PI * f / sr
        val c1 = cos(wv); val s1 = sin(wv); val c2 = cos(2 * wv); val s2 = sin(2 * wv)
        val nr = b0 + b1 * c1 + b2 * c2; val ni = -(b1 * s1 + b2 * s2)
        val dr = 1 + a1 * c1 + a2 * c2; val di = -(a1 * s1 + a2 * s2)
        val mag = sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
        return (20 * log10(mag.coerceAtLeast(1e-9))).toFloat()
    }
}

// ---------------------------------------------------------------- EQ / dynamics

class Eq10Fx(private val sr: Int) : FxProcessor {
    val bands = Array(EQ_FREQS.size) { Biquad2() }
    private var out = 1f
    override fun update(s: FxSlot, bpm: Float) {
        for (i in bands.indices) bands[i].peak(EQ_FREQS[i], s.p("b$i"), 1.41f, sr)
        out = db(s.p("out"))
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (b in bands) b.process(l, r, n)
        if (out != 1f) for (i in 0 until n) { l[i] *= out; r[i] *= out }
    }
    override fun reset() = bands.forEach { it.reset() }

    companion object {
        /** EQ curve (dB) at [freqs] for the slot's settings. */
        fun curve(s: FxSlot, freqs: FloatArray, sr: Int = SR): FloatArray {
            val fx = Eq10Fx(sr).apply { update(s, 120f) }
            return FloatArray(freqs.size) { i -> fx.bands.sumOf { it.responseDb(freqs[i], sr).toDouble() }.toFloat() + s.p("out") }
        }
    }
}

/** Feed-forward compressor, stereo-linked, soft knee. [grDb] = current gain reduction (for the meter). */
class CompressorFx(private val sr: Int) : FxProcessor {
    private var thr = -18f; private var ratio = 4f; private var att = 0f; private var rel = 0f; private var makeup = 1f
    private var env = 0f
    var grDb = 0f; private set
    override fun update(s: FxSlot, bpm: Float) {
        set(s.p("thr"), s.p("ratio"), s.p("att"), s.p("rel"), s.p("makeup"))
    }
    fun set(thrDb: Float, r: Float, attMs: Float, relMs: Float, makeupDb: Float) {
        thr = thrDb; ratio = r.coerceAtLeast(1f)
        att = exp(-1.0 / (attMs.coerceAtLeast(0.05f) * 0.001 * sr)).toFloat()
        rel = exp(-1.0 / (relMs.coerceAtLeast(1f) * 0.001 * sr)).toFloat()
        makeup = db(makeupDb)
    }
    private fun gainDb(levelDb: Float): Float {
        val knee = 6f
        val over = levelDb - thr
        val slope = 1f - 1f / ratio
        return when {
            over <= -knee / 2 -> 0f
            over >= knee / 2 -> -over * slope
            else -> { val x = over + knee / 2; -slope * x * x / (2 * knee) }
        }
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        var g = 0f
        for (i in 0 until n) {
            val x = max(abs(l[i]), abs(r[i]))
            env = if (x > env) att * env + (1 - att) * x else rel * env + (1 - rel) * x
            g = gainDb(toDb(env))
            val k = db(g) * makeup
            l[i] *= k; r[i] *= k
        }
        grDb = -g
    }
    override fun reset() { env = 0f }
}

/** Look-ahead peak limiter with adjustable release. */
class LimiterFx(private val sr: Int) : FxProcessor {
    private val la = (0.003 * sr).toInt()
    private val bl = FloatArray(la); private val br = FloatArray(la); private val peaks = FloatArray(la)
    private var pos = 0; private var g = 1f
    private var ceil = 0.89f; private var inGain = 1f; private var rel = 0.999f
    override val latency get() = la
    override fun update(s: FxSlot, bpm: Float) = set(s.p("gain"), s.p("ceil"), s.p("rel"))
    fun set(gainDb: Float, ceilDb: Float, relMs: Float) {
        inGain = db(gainDb); ceil = db(ceilDb)
        rel = exp(-1.0 / (relMs.coerceAtLeast(1f) * 0.001 * sr)).toFloat()
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val xl = l[i] * inGain; val xr = r[i] * inGain
            peaks[pos] = max(abs(xl), abs(xr))
            var m = 0f
            for (p in peaks) if (p > m) m = p
            val target = if (m > ceil) ceil / m else 1f
            g = if (target < g) target else rel * g + (1 - rel) * target
            val dl = bl[pos]; val dr = br[pos]
            bl[pos] = xl; br[pos] = xr
            l[i] = (dl * g).coerceIn(-ceil, ceil); r[i] = (dr * g).coerceIn(-ceil, ceil)
            if (++pos >= la) pos = 0
        }
    }
    override fun reset() { bl.fill(0f); br.fill(0f); peaks.fill(0f); g = 1f }
}

// ---------------------------------------------------------------- time based

/** Freeverb-style stereo reverb with room size, damping and pre-delay. */
class ReverbFx(private val sr: Int) : FxProcessor {
    private val scale = sr / 44100.0
    private val combL = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617).map { Comb((it * scale).toInt()) }
    private val combR = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617).map { Comb(((it + 23) * scale).toInt()) }
    private val apL = intArrayOf(556, 441, 341, 225).map { AllPass((it * scale).toInt()) }
    private val apR = intArrayOf(556, 441, 341, 225).map { AllPass(((it + 23) * scale).toInt()) }
    private val pre = FloatArray((0.11 * sr).toInt()); private var pw = 0; private var preLen = 1
    private var mix = 0.25f
    override fun update(s: FxSlot, bpm: Float) {
        val fb = 0.7f + s.p("size") * 0.28f; val d = s.p("damp") * 0.4f + 0.05f
        (combL + combR).forEach { it.fb = fb; it.damp = d }
        mix = s.p("mix")
        preLen = ((s.p("pre") / 1000f) * sr).toInt().coerceIn(1, pre.size - 1)
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            pre[pw] = (l[i] + r[i]) * 0.015f
            var rd = pw - preLen; if (rd < 0) rd += pre.size
            val x = pre[rd]
            if (++pw >= pre.size) pw = 0
            var wl = 0f; var wr = 0f
            for (c in combL) wl += c.process(x)
            for (c in combR) wr += c.process(x)
            for (a in apL) wl = a.process(wl)
            for (a in apR) wr = a.process(wr)
            l[i] = l[i] * (1 - mix * 0.5f) + wl * 3f * mix
            r[i] = r[i] * (1 - mix * 0.5f) + wr * 3f * mix
        }
    }
    override fun reset() { (combL + combR).forEach { it.buf.fill(0f); it.store = 0f }; (apL + apR).forEach { it.buf.fill(0f) }; pre.fill(0f) }

    private class Comb(len: Int) {
        val buf = FloatArray(len.coerceAtLeast(1)); var i = 0; var store = 0f; var fb = 0.84f; var damp = 0.2f
        fun process(x: Float): Float {
            val y = buf[i]
            store = y * (1 - damp) + store * damp
            buf[i] = x + store * fb
            if (++i >= buf.size) i = 0
            return y
        }
    }
    private class AllPass(len: Int) {
        val buf = FloatArray(len.coerceAtLeast(1)); var i = 0
        fun process(x: Float): Float {
            val b = buf[i]; val y = -x + b
            buf[i] = x + b * 0.5f
            if (++i >= buf.size) i = 0
            return y
        }
    }
}

/** Stereo echo, free time or synced to the project tempo, with filtered feedback and ping-pong. */
class DelayFx(private val sr: Int) : FxProcessor {
    private val size = (2.1 * sr).toInt()
    private val bl = FloatArray(size); private val br = FloatArray(size); private var w = 0
    private var d = 1; private var fb = 0.35f; private var mix = 0.25f; private var ping = true
    private var lpA = 0.5f; private var zl = 0f; private var zr = 0f
    override fun update(s: FxSlot, bpm: Float) {
        val beats = DELAY_SYNC_BEATS[s.p("sync").roundToInt().coerceIn(0, DELAY_SYNC_BEATS.size - 1)]
        val ms = if (beats > 0f) beats * 60000f / bpm.coerceAtLeast(20f) else s.p("time")
        d = (ms / 1000f * sr).toInt().coerceIn(1, size - 1)
        fb = s.p("fb"); mix = s.p("mix"); ping = s.p("pingpong") >= 0.5f
        lpA = exp(-2 * PI * s.p("tone") / sr).toFloat()
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            var rd = w - d; if (rd < 0) rd += size
            val el = bl[rd]; val er = br[rd]
            zl = (1 - lpA) * el + lpA * zl; zr = (1 - lpA) * er + lpA * zr
            if (ping) {
                bl[w] = (l[i] + r[i]) * 0.5f + zr * fb
                br[w] = zl * fb
            } else {
                bl[w] = l[i] + zl * fb; br[w] = r[i] + zr * fb
            }
            if (++w >= size) w = 0
            l[i] += el * mix; r[i] += er * mix
        }
    }
    override fun reset() { bl.fill(0f); br.fill(0f); zl = 0f; zr = 0f }
}

/** Two modulated delay voices (left / right a quarter period apart). */
class ChorusFx(private val sr: Int) : FxProcessor {
    private val size = (0.06 * sr).toInt()
    private val bl = FloatArray(size); private val br = FloatArray(size); private var w = 0
    private var ph = 0.0; private var inc = 0.0; private var depth = 0f; private var mix = 0.45f
    private val base = 0.012f * sr
    override fun update(s: FxSlot, bpm: Float) {
        inc = 2 * PI * s.p("rate") / sr; depth = s.p("depth") / 1000f * sr; mix = s.p("mix")
    }
    private fun read(b: FloatArray, delay: Float): Float {
        var p = w - delay; while (p < 0) p += size
        val i = floor(p).toInt(); val f = p - i
        val a = b[i % size]; val c = b[(i + 1) % size]
        return a + (c - a) * f
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            bl[w] = l[i]; br[w] = r[i]
            val dl = base + depth * (0.5f + 0.5f * sin(ph).toFloat())
            val dr = base + depth * (0.5f + 0.5f * cos(ph).toFloat())
            val yl = read(bl, dl); val yr = read(br, dr)
            l[i] = l[i] * (1 - mix * 0.5f) + yl * mix; r[i] = r[i] * (1 - mix * 0.5f) + yr * mix
            ph += inc; if (ph > 2 * PI) ph -= 2 * PI
            if (++w >= size) w = 0
        }
    }
    override fun reset() { bl.fill(0f); br.fill(0f) }
}

class DistortionFx(private val sr: Int) : FxProcessor {
    private val hp = Biquad2().highPass(30f, 0.7f, sr)
    private val lp = Biquad2()
    private var drive = 1f; private var mix = 1f; private var out = 1f
    override fun update(s: FxSlot, bpm: Float) {
        drive = db(s.p("drive")); mix = s.p("mix"); out = db(s.p("out")); lp.lowPass(s.p("tone"), 0.7f, sr)
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val wl = lp.l(fastTanh(hp.l(l[i]) * drive)); val wr = lp.r(fastTanh(hp.r(r[i]) * drive))
            l[i] = (l[i] * (1 - mix) + wl * mix) * out; r[i] = (r[i] * (1 - mix) + wr * mix) * out
        }
    }
    override fun reset() { hp.reset(); lp.reset() }
}

// ---------------------------------------------------------------- pitch

/**
 * Real-time pitch shifter: two read heads move through a delay line at [ratio] times the normal speed (same
 * length, new pitch) and take turns, cross-faded. When a head restarts, its new position is chosen where the
 * waveform best matches the other head (like WSOLA), so the hand-over keeps the phase and the pitch stays clean.
 * Used by Pitch shift and by pitch correction / Auto-Tune.
 */
class RtShifter(sr: Int) {
    private val size = 1 shl 13
    private val mask = size - 1
    private val bl = FloatArray(size); private val br = FloatArray(size)
    private var w = 0
    private val margin = 8
    private val search = (0.007 * sr).toInt()
    private val k = 256
    private val maxLife = (0.05 * sr).toInt()
    private val travelMax = (0.04 * sr).toFloat()
    private val d = floatArrayOf(margin + search.toFloat(), margin + search.toFloat())
    private val life = floatArrayOf(0f, 0.5f)
    private val step = floatArrayOf(1f / maxLife, 1f / maxLife)

    private fun read(b: FloatArray, delay: Float): Float {
        val p = w - 1 - delay
        val i = floor(p).toInt(); val f = p - i
        val a = b[i and mask]; val c = b[(i + 1) and mask]
        return a + (c - a) * f
    }

    private fun mono(i: Int) = bl[i and mask] + br[i and mask]

    private fun restart(i: Int, ratio: Float) {
        val o = 1 - i
        val dev = abs(1f - ratio)
        val lifeLen = if (dev < 1e-4f) maxLife.toFloat() else min(maxLife.toFloat(), travelMax / dev)
        val travel = dev * lifeLen
        val nominal = if (ratio > 1f) margin + search + travel else margin + search.toFloat()
        // best match with the other head over the last k samples
        val pb = w - 1 - d[o].roundToInt()
        var best = 0; var bestScore = Float.NEGATIVE_INFINITY
        var delta = -search
        while (delta <= search) {
            val pa = w - 1 - (nominal + delta).roundToInt()
            var s = 0f; var e = 0f
            var j = 0
            while (j < k) { val a = mono(pa - j); s += a * mono(pb - j); e += a * a; j += 2 }
            val sc = if (e > 1e-9f) s / sqrt(e) else 0f
            if (sc > bestScore) { bestScore = sc; best = delta }
            delta += 2
        }
        d[i] = (nominal + best).coerceIn(1f, size - 2f)
        life[i] = 0f
        step[i] = 1f / lifeLen
    }

    /** Shifts one frame by [ratio] (2 = one octave up); result in [out] (2 floats). */
    fun frame(xl: Float, xr: Float, ratio: Float, out: FloatArray) {
        bl[w] = xl; br[w] = xr
        w = (w + 1) and mask
        var sl = 0f; var sr2 = 0f; var gs = 0f
        for (i in 0..1) {
            life[i] += step[i]
            if (life[i] >= 1f) restart(i, ratio)
            d[i] = (d[i] + (1f - ratio)).coerceIn(1f, size - 2f)
            val s = sin(PI * life[i]).toFloat()
            val g = s * s
            sl += g * read(bl, d[i]); sr2 += g * read(br, d[i]); gs += g
        }
        val norm = 1f / max(gs, 0.5f)
        out[0] = sl * norm; out[1] = sr2 * norm
    }

    fun reset() {
        bl.fill(0f); br.fill(0f)
        d[0] = margin + search.toFloat(); d[1] = d[0]; life[0] = 0f; life[1] = 0.5f
        step[0] = 1f / maxLife; step[1] = step[0]
    }
}

class PitchShiftFx(sr: Int) : FxProcessor {
    private val sh = RtShifter(sr)
    private var ratio = 1f; private var mix = 1f
    private val o = FloatArray(2)
    override fun update(s: FxSlot, bpm: Float) {
        ratio = 2f.pow((s.p("semi") + s.p("cents") / 100f) / 12f); mix = s.p("mix")
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        if (abs(ratio - 1f) < 1e-4f) return
        for (i in 0 until n) {
            sh.frame(l[i], r[i], ratio, o)
            l[i] = l[i] * (1 - mix) + o[0] * mix; r[i] = r[i] * (1 - mix) + o[1] * mix
        }
    }
    override fun reset() = sh.reset()
}

/**
 * Pitch correction / Auto-Tune: the sung pitch is measured (YIN on a 4x decimated signal, every 512 frames),
 * the nearest note of the chosen scale is the target, and the voice is shifted towards it — instantly with speed 0
 * (the robotic "Auto-Tune" effect), smoothly with higher speeds (natural correction).
 */
class AutoTuneFx(private val sr: Int) : FxProcessor {
    private val sh = RtShifter(sr)
    private val aa = Biquad2().lowPass(2500f, 0.7f, sr)
    private val dec = 4
    private val dsr = sr / dec
    private val win = 384
    private val tauMin = dsr / 1000
    private val tauMax = dsr / 60
    private val ring = FloatArray(1024); private var rw = 0; private var decCount = 0; private var sinceDetect = 0
    private val d = FloatArray(tauMax + 2)
    private var key = 0; private var scale = SCALES[0]; private var mix = 1f
    private var smooth = 0f
    private var target = 1f; private var ratio = 1f
    private val o = FloatArray(2)
    /** Last detected pitch in Hz (0 = no voice), for the screen. */
    @Volatile var detectedHz = 0f; private set

    override fun update(s: FxSlot, bpm: Float) {
        key = s.p("key").roundToInt().coerceIn(0, 11)
        scale = SCALES[s.p("scale").roundToInt().coerceIn(0, SCALES.size - 1)]
        mix = s.p("mix")
        val speed = s.p("speed")
        // time constant from 1 ms (robot) to 250 ms (natural)
        val tau = 0.001 + speed * speed * 0.25
        smooth = exp(-1.0 / (tau * sr)).toFloat()
    }

    private fun detect(): Float {
        // last win + tauMax samples of the decimated ring
        val n = win + tauMax
        val start = rw - n
        fun x(i: Int): Float { var k = start + i; while (k < 0) k += ring.size; return ring[k % ring.size] }
        var energy = 0f
        for (i in 0 until win) { val v = x(i); energy += v * v }
        if (energy / win < 1e-5f) return 0f
        d[0] = 1f
        var running = 0f
        var best = -1
        for (tau in 1..tauMax) {
            var s = 0f
            for (i in 0 until win) { val diff = x(i) - x(i + tau); s += diff * diff }
            running += s
            d[tau] = if (running > 0) s * tau / running else 1f
            if (tau >= tauMin && best < 0 && d[tau] < 0.15f) {
                // walk to the local minimum
                best = tau
            } else if (best > 0 && tau == best + 1) {
                if (d[tau] < d[best]) best = tau else break
            }
        }
        if (best < 0) return 0f
        var b = best
        while (b + 1 <= tauMax && d[b + 1] < d[b]) b++
        val t = if (b in 1 until tauMax) {
            val s0 = d[b - 1]; val s1 = d[b]; val s2 = d[b + 1]
            val den = s0 + s2 - 2 * s1
            b + if (abs(den) > 1e-9f) 0.5f * (s0 - s2) / den else 0f
        } else b.toFloat()
        return dsr / t
    }

    private fun targetRatio(hz: Float): Float {
        if (hz <= 0f) return 1f
        val midi = 69f + 12f * (ln(hz / 440f) / ln(2f))
        var bestNote = midi; var bestDist = Float.MAX_VALUE
        val base = floor(midi).toInt()
        for (m in base - 2..base + 2) {
            val pc = ((m - key) % 12 + 12) % 12
            if (pc !in scale) continue
            val dist = abs(m - midi)
            if (dist < bestDist) { bestDist = dist; bestNote = m.toFloat() }
        }
        return 2f.pow((bestNote - midi) / 12f)
    }

    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val mono = aa.l((l[i] + r[i]) * 0.5f)
            if (++decCount >= dec) {
                decCount = 0
                ring[rw] = mono; rw = (rw + 1) % ring.size
                if (++sinceDetect >= 128) {
                    sinceDetect = 0
                    val hz = detect()
                    detectedHz = hz
                    target = targetRatio(hz)
                }
            }
            ratio = smooth * ratio + (1 - smooth) * target
            sh.frame(l[i], r[i], ratio, o)
            l[i] = l[i] * (1 - mix) + o[0] * mix; r[i] = r[i] * (1 - mix) + o[1] * mix
        }
    }

    override fun reset() { sh.reset(); aa.reset(); ring.fill(0f); ratio = 1f; target = 1f }
}

// ---------------------------------------------------------------- restoration / colour

/**
 * Spectral noise reduction: the noise floor of every frequency is learnt from the moments that sound like noise,
 * and frequencies close to it are lowered by [amount] dB; gains are
 * smoothed in time to avoid "musical noise". Hiss and hum between phrases disappear, the voice stays.
 */
class NoiseReductionFx(sr: Int) : FxProcessor {
    private val n = 1024; private val hop = 256
    private val fft = Fft(n)
    private val win = FloatArray(n) { sqrt(0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
    private val inL = FloatArray(n); private val inR = FloatArray(n)
    private val outL = FloatArray(n); private val outR = FloatArray(n)
    private val reL = FloatArray(n); private val imL = FloatArray(n); private val reR = FloatArray(n); private val imR = FloatArray(n)
    private val pw = FloatArray(n / 2 + 1)
    private val noise = FloatArray(n / 2 + 1)
    private val gain = FloatArray(n / 2 + 1) { 1f }
    private var fill = 0; private var frames = 0
    private var floorGain = 0.2f; private var thr = 2f
    override val latency get() = n

    override fun update(s: FxSlot, bpm: Float) {
        floorGain = db(-s.p("amount")); thr = 1.5f + s.p("sens") * 3f
    }

    private fun frame() {
        for (i in 0 until n) { reL[i] = inL[i] * win[i]; imL[i] = 0f; reR[i] = inR[i] * win[i]; imR[i] = 0f }
        fft.transform(reL, imL); fft.transform(reR, imR)
        frames++
        for (k in 0..n / 2) {
            // smoothed power; the noise floor follows only the frames that look like noise (a voice or an
            // instrument rises far above it and is ignored), and creeps up if the background gets louder
            val m = max(reL[k] * reL[k] + imL[k] * imL[k], reR[k] * reR[k] + imR[k] * imR[k])
            pw[k] = if (frames == 1) m else pw[k] * 0.85f + m * 0.15f
            if (frames > 4 && pw[k] > 1e-12f) {
                noise[k] = when {
                    noise[k] < 1e-12f -> pw[k]
                    pw[k] < 3f * noise[k] -> noise[k] * 0.95f + pw[k] * 0.05f
                    else -> noise[k] * 1.003f
                }
            }
            val noise = this.noise[k]
            val snr = pw[k] / (noise * thr + 1e-20f)
            val g = if (snr >= 1f) 1f else floorGain + (1f - floorGain) * snr * snr * snr * snr
            gain[k] = gain[k] * 0.6f + g * 0.4f
            val gk = gain[k]
            reL[k] *= gk; imL[k] *= gk; reR[k] *= gk; imR[k] *= gk
            if (k in 1 until n / 2) {
                reL[n - k] = reL[k]; imL[n - k] = -imL[k]; reR[n - k] = reR[k]; imR[n - k] = -imR[k]
            }
        }
        fft.transform(reL, imL, inverse = true); fft.transform(reR, imR, inverse = true)
        // sqrt-Hann in and out with 75 % overlap sums to 2: scale 1/(2n) (the inverse FFT is not scaled)
        val sc = 1f / (2f * n)
        // shift the output accumulator by one hop and add this frame
        System.arraycopy(outL, hop, outL, 0, n - hop); java.util.Arrays.fill(outL, n - hop, n, 0f)
        System.arraycopy(outR, hop, outR, 0, n - hop); java.util.Arrays.fill(outR, n - hop, n, 0f)
        for (i in 0 until n) { outL[i] += reL[i] * win[i] * sc; outR[i] += reR[i] * win[i] * sc }
        System.arraycopy(inL, hop, inL, 0, n - hop); System.arraycopy(inR, hop, inR, 0, n - hop)
    }

    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            inL[this.n - hop + fill] = l[i]; inR[this.n - hop + fill] = r[i]
            // output: samples that are complete (one hop behind the newest frame)
            l[i] = outL[fill]; r[i] = outR[fill]
            if (++fill >= hop) { fill = 0; frame() }
        }
    }

    override fun reset() {
        inL.fill(0f); inR.fill(0f); outL.fill(0f); outR.fill(0f); pw.fill(0f); gain.fill(1f); frames = 0; fill = 0
        noise.fill(0f)
    }
}

/** Voice polish: low cut, less mud, more presence and air, gentle compression and a de-esser. */
class VocalEnhancerFx(private val sr: Int) : FxProcessor {
    private val hp = Biquad2().highPass(90f, 0.7f, sr)
    private val mud = Biquad2(); private val pres = Biquad2(); private val air = Biquad2()
    private val comp = CompressorFx(sr)
    private val side = Biquad2().bandPass(7000f, 1.2f, sr)
    private var deess = 0.4f; private var env = 0f
    private val att = exp(-1.0 / (0.001 * sr)).toFloat(); private val rel = exp(-1.0 / (0.06 * sr)).toFloat()
    override fun update(s: FxSlot, bpm: Float) {
        val a = s.p("amount")
        mud.peak(300f, -3f * a, 1f, sr); pres.peak(3500f, 4.5f * a, 0.9f, sr); air.highShelf(10000f, 6f * s.p("air"), sr)
        comp.set(-22f, 1f + 2.5f * a, 5f, 80f, 3f * a)
        deess = s.p("deess")
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        hp.process(l, r, n); mud.process(l, r, n); pres.process(l, r, n); air.process(l, r, n); comp.process(l, r, n)
        if (deess <= 0.01f) return
        val thr = 0.08f
        for (i in 0 until n) {
            val sl = abs(side.l((l[i] + r[i]) * 0.5f))
            env = if (sl > env) att * env + (1 - att) * sl else rel * env + (1 - rel) * sl
            if (env > thr) {
                val red = (thr / env).pow(deess * 0.8f)
                l[i] *= red; r[i] *= red
            }
        }
    }
    override fun reset() { hp.reset(); mud.reset(); pres.reset(); air.reset(); comp.reset(); side.reset(); env = 0f }
}

class BassBoostFx(private val sr: Int) : FxProcessor {
    private val shelf = Biquad2(); private val lp = Biquad2(); private val hp = Biquad2()
    private var harm = 0.3f; private var trim = 1f
    override fun update(s: FxSlot, bpm: Float) {
        val f = s.p("freq")
        shelf.lowShelf(f, s.p("amount"), sr); lp.lowPass(f * 1.5f, 0.7f, sr); hp.highPass(f * 1.2f, 0.7f, sr)
        harm = s.p("harm"); trim = db(-s.p("amount") * 0.25f)
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val low = (lp.l(l[i]) + lp.r(r[i])) * 0.5f
            val h = hp.l(fastTanh(low * 4f)) * harm * 0.5f
            l[i] = shelf.l(l[i]) * trim + h; r[i] = shelf.r(r[i]) * trim + h
        }
    }
    override fun reset() { shelf.reset(); lp.reset(); hp.reset() }
}

/** Mid/side width; the side channel's lows are removed under [bassmono] Hz (keeps the bass centred). */
class WidthFx(private val sr: Int) : FxProcessor {
    private var width = 1.4f
    private val hp = Biquad2(); private var mono = true
    override fun update(s: FxSlot, bpm: Float) {
        width = s.p("width"); val f = s.p("bassmono"); mono = f > 20f
        if (mono) hp.highPass(f, 0.7f, sr)
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val m = (l[i] + r[i]) * 0.5f
            var sd = (l[i] - r[i]) * 0.5f
            if (mono) sd = hp.l(sd)
            sd *= width
            l[i] = m + sd; r[i] = m - sd
        }
    }
    override fun reset() = hp.reset()
}

/** One-touch mastering: tone preset, glue compression, loudness, width and a final limiter. */
class MasteringFx(private val sr: Int) : FxProcessor {
    private val low = Biquad2(); private val mid = Biquad2(); private val high = Biquad2()
    private val comp = CompressorFx(sr)
    private val widthFx = WidthFx(sr)
    private val lim = LimiterFx(sr)
    override val latency get() = lim.latency
    override fun update(s: FxSlot, bpm: Float) {
        // low shelf, mid (1.5 kHz), high shelf, comp threshold, ratio
        val t = when (s.p("preset").roundToInt()) {
            1 -> floatArrayOf(3f, -0.5f, -0.5f, -18f, 2f)      // warm
            2 -> floatArrayOf(0.5f, -1f, 3.5f, -18f, 2f)       // bright
            3 -> floatArrayOf(2.5f, 0f, 2f, -20f, 3f)          // powerful
            4 -> floatArrayOf(1.5f, 1.5f, 2f, -18f, 2.2f)      // oriental (forward mids for oud / voice)
            else -> floatArrayOf(1f, 0f, 1.5f, -16f, 2f)       // balanced
        }
        low.lowShelf(100f, t[0], sr); mid.peak(1500f, t[1], 0.7f, sr); high.highShelf(8000f, t[2], sr)
        comp.set(t[3], t[4], 20f, 200f, 0f)
        widthFx.update(FxSlot(type = FxType.STEREO_WIDTH, params = mapOf("width" to s.p("width"), "bassmono" to 120f)), bpm)
        lim.set(s.p("loud"), s.p("ceil"), 60f)
    }
    override fun process(l: FloatArray, r: FloatArray, n: Int) {
        low.process(l, r, n); mid.process(l, r, n); high.process(l, r, n)
        comp.process(l, r, n); widthFx.process(l, r, n); lim.process(l, r, n)
    }
    override fun reset() { low.reset(); mid.reset(); high.reset(); comp.reset(); widthFx.reset(); lim.reset() }
}

/** Plain fractional helper kept for tests: semitones between two frequencies. */
internal fun semitones(a: Float, b: Float) = 12f * (ln(b / a) / ln(2f))
