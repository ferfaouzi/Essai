package com.aimusicmaster.app.synth

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

/** Every sound the engine can play. Melodic instruments take a (fractional) MIDI pitch, so maqam quarter tones work. */
enum class Inst(val gain: Float, val reverb: Float) {
    OUD(0.9f, 0.25f), QANUN(0.7f, 0.3f), MANDOLE(0.75f, 0.22f), GUITAR(0.75f, 0.2f), EGUITAR(0.55f, 0.2f),
    GUMBRI(1.0f, 0.1f), PIANO(0.6f, 0.25f),
    VIOLIN(0.45f, 0.35f), STRINGS(0.32f, 0.45f), NAY(0.55f, 0.4f), GASBA(0.55f, 0.35f), MEZOUED(0.38f, 0.25f),
    ACCORDION(0.35f, 0.25f), SAX(0.42f, 0.3f), SYNTH_LEAD(0.3f, 0.3f), PAD(0.26f, 0.5f), ORGAN(0.28f, 0.25f),
    CHOIR(0.3f, 0.5f), BASS(0.75f, 0.05f), SYNTH_BASS(0.55f, 0.05f), SUB808(0.9f, 0.05f),
    // percussion (pitch ignored)
    DOUM(1.0f, 0.12f), TEK(0.65f, 0.12f), KA(0.45f, 0.12f), BENDIR(0.85f, 0.15f), CLAP(0.5f, 0.2f),
    SHAKER(0.3f, 0.1f), RIQ(0.3f, 0.15f), KICK(1.0f, 0.03f), SNARE(0.7f, 0.15f), HAT(0.25f, 0.05f),
    OPENHAT(0.22f, 0.08f), TOM(0.8f, 0.25f), CRASH(0.25f, 0.2f);

    val isDrum get() = ordinal >= DOUM.ordinal
}

/** One sounding note. [next] returns the next mono sample; the voice is finished after [length] samples. */
abstract class Voice(val inst: Inst, val velocity: Float, val pan: Float) {
    abstract val length: Int
    var pos = 0
    abstract fun sample(t: Int): Float
    fun next(): Float = sample(pos++)
    val done get() = pos >= length
}

fun makeVoice(inst: Inst, pitch: Float, durSec: Float, velocity: Float, pan: Float, seed: Int): Voice = when (inst) {
    Inst.OUD -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.55f, decay = 1.6f, body = 0.5f)
    Inst.QANUN -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.85f, decay = 1.8f, body = 0.2f, octaveDouble = true)
    Inst.MANDOLE -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.75f, decay = 1.3f, body = 0.3f, octaveDouble = true)
    Inst.GUITAR -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.6f, decay = 2.2f, body = 0.3f)
    Inst.EGUITAR -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.7f, decay = 2.5f, body = 0f, drive = 3.5f, hold = durSec)
    Inst.GUMBRI -> PluckVoice(inst, pitch, velocity, pan, seed, brightness = 0.35f, decay = 0.9f, body = 0.9f)
    Inst.PIANO -> PianoVoice(pitch, velocity, pan, durSec)
    Inst.VIOLIN -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 3200f, a = 0.08f, r = 0.18f,
        vibRate = 5.8f, vibDepth = 0.18f, formant = 2500f, unison = 2, detune = 0.06f)
    Inst.STRINGS -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 2200f, a = 0.35f, r = 0.6f,
        vibRate = 5f, vibDepth = 0.08f, unison = 3, detune = 0.12f)
    Inst.NAY -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SINE, cutoff = 5000f, a = 0.09f, r = 0.2f,
        vibRate = 5.2f, vibDepth = 0.15f, breath = 0.22f, harm2 = 0.12f)
    Inst.GASBA -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.TRI, cutoff = 4000f, a = 0.06f, r = 0.15f,
        vibRate = 6f, vibDepth = 0.2f, breath = 0.35f, harm2 = 0.2f)
    Inst.MEZOUED -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.PULSE, cutoff = 2600f, a = 0.02f, r = 0.08f,
        vibRate = 6.5f, vibDepth = 0.06f, formant = 1300f, unison = 2, detune = 0.1f, drive = 1.6f)
    Inst.ACCORDION -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.PULSE, cutoff = 3000f, a = 0.04f, r = 0.1f,
        vibRate = 6f, vibDepth = 0.04f, unison = 2, detune = 0.15f)
    Inst.SAX -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 2400f, a = 0.05f, r = 0.15f,
        vibRate = 5.5f, vibDepth = 0.14f, formant = 1100f, breath = 0.08f, drive = 1.4f)
    Inst.SYNTH_LEAD -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 4200f, a = 0.01f, r = 0.15f,
        vibRate = 5.5f, vibDepth = 0.1f, unison = 2, detune = 0.09f, filterEnv = 2.5f)
    Inst.PAD -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 1500f, a = 0.6f, r = 1.0f,
        unison = 3, detune = 0.15f)
    Inst.ORGAN -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SQUARE, cutoff = 3500f, a = 0.01f, r = 0.08f,
        vibRate = 6.2f, vibDepth = 0.12f)
    Inst.CHOIR -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 2500f, a = 0.4f, r = 0.7f,
        vibRate = 5f, vibDepth = 0.1f, formant = 800f, unison = 3, detune = 0.1f)
    Inst.BASS -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.TRI, cutoff = 900f, a = 0.005f, r = 0.08f, harm2 = 0.3f)
    Inst.SYNTH_BASS -> OscVoice(inst, pitch, durSec, velocity, pan, seed, Wave.SAW, cutoff = 700f, a = 0.005f, r = 0.06f,
        filterEnv = 3f)
    Inst.SUB808 -> Sub808Voice(pitch, durSec, velocity, pan)
    else -> DrumVoice(inst, velocity, pan, seed)
}

enum class Wave { SINE, TRI, SAW, SQUARE, PULSE }

private fun osc(w: Wave, ph: Float): Float = when (w) {
    Wave.SINE -> sin(TWO_PI * ph)
    Wave.TRI -> 4f * abs(ph - 0.5f) - 1f
    Wave.SAW -> 2f * ph - 1f
    Wave.SQUARE -> if (ph < 0.5f) 1f else -1f
    Wave.PULSE -> if (ph < 0.3f) 1f else -1f
}

/** Subtractive voice: oscillators (with unison), filter (with optional envelope), vibrato, breath noise, formant. */
class OscVoice(
    inst: Inst, private val pitch: Float, private val dur: Float, velocity: Float, pan: Float, seed: Int,
    private val wave: Wave, private val cutoff: Float, a: Float, r: Float,
    private val vibRate: Float = 0f, private val vibDepth: Float = 0f, private val breath: Float = 0f,
    private val harm2: Float = 0f, private val formant: Float = 0f, private val unison: Int = 1,
    private val detune: Float = 0f, private val drive: Float = 1f, private val filterEnv: Float = 0f,
) : Voice(inst, velocity, pan) {
    private val env = Adsr(a, 0.15f, 0.85f, r)
    override val length = ((dur + r) * SR).toInt() + 1
    private val freq = midiToHz(pitch)
    private val phases = FloatArray(unison) { (seed * 0.37f + it * 0.29f) % 1f }
    private val ratios = FloatArray(unison) { i -> if (unison == 1) 1f else midiToHz(pitch + detune * (i - (unison - 1) / 2f)) / freq }
    private val lp = SvfLowpass()
    private val bp = if (formant > 0f) Biquad().bandpass(formant, 1.2f) else null
    private val noise = Noise(seed)
    private val breathFilter = Biquad().bandpass(freq * 2f, 2f)
    private var ph2 = 0f

    private var e = 0f
    private var f = freq

    override fun sample(t: Int): Float {
        if (t and 15 == 0) {   // control rate: envelope, vibrato and filter every 16 samples
            val ts = t.toFloat() / SR
            e = env.at(ts, dur)
            val vib = if (vibDepth > 0f && ts > 0.15f) vibDepth * sin(TWO_PI * vibRate * ts) * minOf(1f, (ts - 0.15f) * 3f) else 0f
            f = if (vib != 0f) freq * (1f + vib * 0.0578f) else freq   // depth in semitones
            val cut = if (filterEnv > 0f) cutoff * (1f + filterEnv * expDecay(ts, 0.18f)) else cutoff
            lp.set(cut * (0.6f + 0.4f * velocity), 0.15f)
        }
        var s = 0f
        for (i in 0 until unison) {
            var ph = phases[i] + f * ratios[i] / SR
            if (ph >= 1f) ph -= 1f
            phases[i] = ph
            s += osc(wave, ph)
        }
        s /= unison
        if (harm2 > 0f) { ph2 += 2f * f / SR; if (ph2 >= 1f) ph2 -= 1f; s += harm2 * sin(TWO_PI * ph2) }
        if (breath > 0f) s += breath * breathFilter.process(noise.next()) * 3f
        s = lp.process(s)
        if (bp != null) s = s * 0.55f + bp.process(s) * 1.6f
        if (drive > 1f) s = softClip(s * drive) / drive * 1.3f
        return s * e * velocity
    }
}

/** Karplus-Strong plucked string with fractional delay (accurate quarter tones), body resonance and optional drive. */
class PluckVoice(
    inst: Inst, pitch: Float, velocity: Float, pan: Float, seed: Int,
    brightness: Float, decay: Float, private val body: Float, octaveDouble: Boolean = false,
    private val drive: Float = 1f, hold: Float = 0f,
) : Voice(inst, velocity, pan) {
    private val period = SR / midiToHz(pitch)
    private val buf = FloatArray(period.toInt() + 3)
    private var w = 0
    private val fb: Float
    override val length = ((maxOf(decay, hold) + 0.3f) * SR).toInt()
    private val bodyF = Biquad().bandpass(220f, 1.4f)
    private val double = if (octaveDouble) PluckVoice(inst, pitch + 12f, velocity * 0.35f, pan, seed + 7, brightness, decay * 0.7f, 0f) else null
    private var last = 0f
    private val bright = brightness

    init {
        val n = Noise(seed)
        var prev = 0f
        for (i in buf.indices) {
            val x = n.next()
            prev = prev + (x - prev) * (0.25f + 0.75f * brightness)
            buf[i] = prev
        }
        // per-period loss so the note decays to -60 dB in about [decay] seconds
        fb = exp(-6.9f * period / (decay * SR))
    }

    override fun sample(t: Int): Float {
        val size = buf.size
        val readPos = w - period
        val rp = if (readPos < 0) readPos + size else readPos
        val i0 = floor(rp).toInt() % size
        val frac = rp - floor(rp)
        val i1 = (i0 + 1) % size
        val delayed = buf[i0] * (1 - frac) + buf[i1] * frac
        val filtered = (delayed * (0.5f + bright * 0.45f) + last * (0.5f - bright * 0.45f))
        last = delayed
        buf[w] = filtered * fb
        w = (w + 1) % size
        var s = delayed
        if (body > 0f) s += bodyF.process(s) * body * 2f
        if (drive > 1f) s = softClip(s * drive) * 0.6f
        if (double != null) s += double.sample(t)
        val fadeOut = if (t > length - 2000) (length - t) / 2000f else 1f
        return s * velocity * fadeOut
    }
}

/** Additive piano-like voice: inharmonic partials with their own decays plus a hammer click. */
class PianoVoice(pitch: Float, velocity: Float, pan: Float, dur: Float) : Voice(Inst.PIANO, velocity, pan) {
    private val f = midiToHz(pitch)
    override val length = ((minOf(dur, 2.5f) + 0.6f) * SR).toInt()
    private val holdS = minOf(dur, 2.5f)
    private val partials = 6
    private val amps = FloatArray(partials) { 1f / (it + 1).toFloat().let { k -> k * k * 0.6f + 0.4f } }
    override fun sample(t: Int): Float {
        val ts = t.toFloat() / SR
        var s = 0f
        for (k in 1..partials) {
            val fk = f * k * (1f + 0.0004f * k * k)
            if (fk > SR / 2.2f) break
            s += amps[k - 1] * sin(TWO_PI * fk * ts) * expDecay(ts, 1.4f / k)
        }
        val release = if (ts > holdS) expDecay(ts - holdS, 0.12f) else 1f
        val click = if (t < 200) (1f - t / 200f) * 0.2f * sin(TWO_PI * 2500f * ts) else 0f
        return (s * 0.5f + click) * release * velocity
    }
}

/** 808 sub bass: sine with a short pitch drop and soft saturation. */
class Sub808Voice(pitch: Float, private val dur: Float, velocity: Float, pan: Float) : Voice(Inst.SUB808, velocity, pan) {
    private val f = midiToHz(pitch)
    override val length = ((dur + 0.15f) * SR).toInt()
    private var ph = 0f
    override fun sample(t: Int): Float {
        val ts = t.toFloat() / SR
        val fr = f * (1f + 0.9f * expDecay(ts, 0.03f))
        ph = (ph + fr / SR) % 1f
        val env = if (ts < dur) expDecay(ts, maxOf(0.25f, dur)) else expDecay(dur, maxOf(0.25f, dur)) * (1f - (ts - dur) / 0.15f)
        return softClip(sin(TWO_PI * ph) * 1.6f) * env * velocity
    }
}

/** Synthesized percussion: darbouka (doum/tek/ka), bendir, claps, metal castanets, riq, drum kit. */
class DrumVoice(inst: Inst, velocity: Float, pan: Float, seed: Int) : Voice(inst, velocity, pan) {
    private val noise = Noise(seed)
    private val f1 = Biquad(); private val f2 = Biquad()
    private var ph = 0f
    override val length: Int = (SR * when (inst) {
        Inst.DOUM -> 0.45f; Inst.TEK -> 0.12f; Inst.KA -> 0.1f; Inst.BENDIR -> 0.5f; Inst.CLAP -> 0.25f
        Inst.SHAKER -> 0.1f; Inst.RIQ -> 0.18f; Inst.KICK -> 0.45f; Inst.SNARE -> 0.25f; Inst.HAT -> 0.06f
        Inst.OPENHAT -> 0.3f; Inst.TOM -> 0.7f; Inst.CRASH -> 1.4f; else -> 0.2f
    }).toInt()

    init {
        when (inst) {
            Inst.TEK -> { f1.bandpass(4200f, 1.5f); f2.bandpass(1800f, 4f) }
            Inst.KA -> f1.bandpass(2300f, 1.2f)
            Inst.BENDIR -> f1.lowpass(2800f)
            Inst.CLAP -> f1.bandpass(1400f, 1.1f)
            Inst.SHAKER -> f1.highpass(6500f)
            Inst.RIQ -> { f1.highpass(7000f); f2.bandpass(9000f, 3f) }
            Inst.SNARE -> f1.bandpass(2200f, 0.8f)
            Inst.HAT, Inst.OPENHAT -> f1.highpass(8000f)
            Inst.CRASH -> f1.highpass(5000f)
            Inst.TOM -> f1.lowpass(1500f)
            else -> f1.lowpass(4000f)
        }
    }

    private fun tone(freq: Float): Float { ph = (ph + freq / SR) % 1f; return sin(TWO_PI * ph) }

    override fun sample(t: Int): Float {
        val ts = t.toFloat() / SR
        val s = when (inst) {
            Inst.DOUM -> tone(68f + 55f * expDecay(ts, 0.04f)) * expDecay(ts, 0.16f) + f1.process(noise.next()) * expDecay(ts, 0.008f) * 0.5f
            Inst.TEK -> f1.process(noise.next()) * expDecay(ts, 0.025f) * 1.6f + f2.process(noise.next()) * expDecay(ts, 0.05f) * 0.6f +
                tone(620f) * expDecay(ts, 0.03f) * 0.35f
            Inst.KA -> f1.process(noise.next()) * expDecay(ts, 0.022f) * 1.3f + tone(480f) * expDecay(ts, 0.02f) * 0.25f
            Inst.BENDIR -> tone(62f + 30f * expDecay(ts, 0.05f)) * expDecay(ts, 0.2f) * 0.9f + f1.process(noise.next()) * expDecay(ts, 0.14f) * 0.45f
            Inst.CLAP -> {
                val b = when {
                    ts < 0.011f -> expDecay(ts, 0.003f)
                    ts < 0.022f -> expDecay(ts - 0.011f, 0.003f)
                    ts < 0.033f -> expDecay(ts - 0.022f, 0.004f)
                    else -> expDecay(ts - 0.033f, 0.07f) * 0.8f
                }
                f1.process(noise.next()) * b * 2.2f
            }
            Inst.SHAKER -> {
                val metal = (if ((t / 23) % 2 == 0) 1f else -1f) * 0.3f + (if ((t / 17) % 2 == 0) 1f else -1f) * 0.2f
                f1.process(noise.next() + metal) * expDecay(ts, 0.03f) * 1.6f
            }
            Inst.RIQ -> (f1.process(noise.next()) * 1.2f + f2.process(noise.next()) * 0.8f) * expDecay(ts, 0.06f)
            Inst.KICK -> tone(48f + 110f * expDecay(ts, 0.035f)) * expDecay(ts, 0.18f) * 1.2f + (if (t < 120) noise.next() * 0.3f else 0f)
            Inst.SNARE -> f1.process(noise.next()) * expDecay(ts, 0.07f) * 1.5f + tone(185f) * expDecay(ts, 0.05f) * 0.5f
            Inst.HAT -> f1.process(noise.next()) * expDecay(ts, 0.015f) * 1.4f
            Inst.OPENHAT -> f1.process(noise.next()) * expDecay(ts, 0.09f) * 1.1f
            Inst.TOM -> tone(70f + 40f * expDecay(ts, 0.08f)) * expDecay(ts, 0.3f) * 1.1f + f1.process(noise.next()) * expDecay(ts, 0.05f) * 0.4f
            Inst.CRASH -> f1.process(noise.next()) * expDecay(ts, 0.45f) * 0.9f
            else -> 0f
        }
        return s * velocity
    }
}
