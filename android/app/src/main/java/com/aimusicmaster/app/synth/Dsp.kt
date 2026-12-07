package com.aimusicmaster.app.synth

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** Small DSP toolkit for the on-device music engine. Pure Kotlin (runs on the phone and in JVM unit tests). */
const val SR = 44_100
const val TWO_PI = (2 * PI).toFloat()

fun midiToHz(m: Float): Float = (440.0 * 2.0.pow((m - 69.0) / 12.0)).toFloat()

/** Deterministic fast noise (xorshift), so a seed always renders the same song. */
class Noise(seed: Int) {
    private var s = (seed.toLong() xor 0x9E3779B97F4A7C15uL.toLong()) or 1L
    fun next(): Float {
        s = s xor (s shl 13); s = s xor (s ushr 7); s = s xor (s shl 17)
        return ((s ushr 40).toInt() and 0xFFFFFF) / 8388608f - 1f
    }
}

/** RBJ biquad. */
class Biquad {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f; private var a1 = 0f; private var a2 = 0f
    private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f

    fun lowpass(f: Float, q: Float = 0.707f) = set(f, q, 0)
    fun highpass(f: Float, q: Float = 0.707f) = set(f, q, 1)
    fun bandpass(f: Float, q: Float = 1f) = set(f, q, 2)

    private fun set(freq: Float, q: Float, type: Int): Biquad {
        val f = freq.coerceIn(20f, SR * 0.45f)
        val w0 = TWO_PI * f / SR
        val cw = kotlin.math.cos(w0); val sw = sin(w0)
        val alpha = sw / (2 * q)
        val a0: Float
        when (type) {
            0 -> { b0 = (1 - cw) / 2; b1 = 1 - cw; b2 = (1 - cw) / 2 }
            1 -> { b0 = (1 + cw) / 2; b1 = -(1 + cw); b2 = (1 + cw) / 2 }
            else -> { b0 = alpha; b1 = 0f; b2 = -alpha }
        }
        a0 = 1 + alpha
        a1 = -2 * cw / a0; a2 = (1 - alpha) / a0
        b0 /= a0; b1 /= a0; b2 /= a0
        return this
    }

    fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
}

/** Cheap state-variable lowpass whose cutoff can move every sample (filter envelopes). */
class SvfLowpass {
    private var low = 0f; private var band = 0f
    private var f = 0.1f; private var q = 0.8f
    /** Call at control rate (every few samples), not per sample. */
    fun set(cutoff: Float, res: Float = 0.2f) {
        f = 2f * sin(PI.toFloat() * (cutoff.coerceIn(20f, SR * 0.2f)) / SR)
        q = 1f - res.coerceIn(0f, 0.95f)
    }
    fun process(x: Float): Float {
        low += f * band
        val high = x - low - q * band
        band += f * high
        return low
    }
}

class Adsr(private val a: Float, private val d: Float, private val s: Float, private val r: Float) {
    /** Envelope value at time t (seconds) for a note held for [hold] seconds. */
    fun at(t: Float, hold: Float): Float {
        val held = when {
            t < a -> t / a
            t < a + d -> 1f - (1f - s) * (t - a) / d
            else -> s
        }
        if (t <= hold) return held
        val atRelease = at(hold, hold)
        val rt = t - hold
        return if (rt >= r) 0f else atRelease * (1f - rt / r)
    }
}

fun expDecay(t: Float, tau: Float) = exp(-t / tau)

/** Freeverb-style stereo reverb (4 combs + 2 allpasses per side), enough for a natural room on a phone CPU. */
class Reverb(size: Float = 0.82f, private val damp: Float = 0.35f) {
    private val combL = intArrayOf(1116, 1188, 1277, 1356).map { Comb(it, size, damp) }
    private val combR = intArrayOf(1139, 1211, 1300, 1379).map { Comb(it, size, damp) }
    private val apL = intArrayOf(556, 441).map { AllPass(it) }
    private val apR = intArrayOf(579, 464).map { AllPass(it) }

    fun process(inL: Float, inR: Float, out: FloatArray) {
        val x = (inL + inR) * 0.015f
        var l = 0f; var r = 0f
        for (c in combL) l += c.process(x)
        for (c in combR) r += c.process(x)
        for (a in apL) l = a.process(l)
        for (a in apR) r = a.process(r)
        out[0] = l; out[1] = r
    }

    private class Comb(len: Int, val fb: Float, val damp: Float) {
        val buf = FloatArray(len); var i = 0; var store = 0f
        fun process(x: Float): Float {
            val y = buf[i]
            store = y * (1 - damp) + store * damp
            buf[i] = x + store * fb
            if (++i >= buf.size) i = 0
            return y
        }
    }

    private class AllPass(len: Int) {
        val buf = FloatArray(len); var i = 0
        fun process(x: Float): Float {
            val b = buf[i]
            val y = -x + b
            buf[i] = x + b * 0.5f
            if (++i >= buf.size) i = 0
            return y
        }
    }
}

fun softClip(x: Float): Float = if (x > 1.5f) 1f else if (x < -1.5f) -1f else x - x * x * x * 0.148f
