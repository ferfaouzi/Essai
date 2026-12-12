package com.aimusicmaster.app.music.core

import com.aimusicmaster.app.synth.Inst
import com.aimusicmaster.app.synth.Reverb
import com.aimusicmaster.app.synth.SR
import com.aimusicmaster.app.synth.Voice
import com.aimusicmaster.app.synth.makeVoice
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Renders a sequence to stereo audio with the app's own instruments (offline, quarter tones exact). */
object SeqRender {
    fun inst(name: String): Inst = runCatching { Inst.valueOf(name) }.getOrDefault(Inst.PIANO).let { if (it.isDrum) Inst.PIANO else it }

    /** Melodic instruments offered in the editor. */
    val INSTRUMENTS: List<Inst> = Inst.values().filter { !it.isDrum }

    /**
     * Interleaved stereo float samples at 44.1 kHz for [loops] passes of the loop, plus a short release tail.
     * Peak-normalised to at most 0.9.
     */
    fun render(s: Sequence, loops: Int = 1, cancelled: () -> Boolean = { false }): FloatArray {
        val spb = 60f / s.bpm
        val loopSec = s.lengthBeats * spb
        val total = ((loopSec * loops + 2f) * SR).toInt()
        val out = FloatArray(total * 2)
        val rev = FloatArray(total * 2)
        var seed = 7
        for (k in 0 until loops) for (n in s.notes) {
            if (cancelled()) throw InterruptedException()
            if (n.start >= s.lengthBeats) continue
            val i = if (n.voice == 0) inst(s.instrument) else inst(s.chordInstrument)
            val len = minOf(n.length, s.lengthBeats - n.start) * spb
            val v = makeVoice(i, n.pitch, len, n.velocity, if (n.voice == 0) 0f else 0.15f, seed++)
            val at = (((k * s.lengthBeats + n.start) * spb) * SR).roundToInt()
            mix(v, at, out, rev, i)
        }
        // reverb send
        val r = Reverb(); val o = FloatArray(2)
        for (t in 0 until total) {
            r.process(rev[2 * t], rev[2 * t + 1], o)
            out[2 * t] += o[0]; out[2 * t + 1] += o[1]
        }
        var peak = 0f
        for (x in out) peak = max(peak, abs(x))
        if (peak > 0.9f) { val g = 0.9f / peak; for (j in out.indices) out[j] *= g }
        return out
    }

    /**
     * One loop of exactly [Sequence.lengthBeats] for seamless looped playback: the release tails that ring past the
     * end are folded onto the beginning, as they would sound on the next pass.
     */
    fun renderLoop(s: Sequence, cancelled: () -> Boolean = { false }): FloatArray {
        val full = render(s, 1, cancelled)
        val frames = ((s.lengthBeats * 60f / s.bpm) * SR).roundToInt().coerceAtLeast(1)
        val out = FloatArray(frames * 2)
        for (i in full.indices) out[i % out.size] += full[i]
        var peak = 0f
        for (x in out) peak = max(peak, abs(x))
        if (peak > 0.95f) { val g = 0.95f / peak; for (j in out.indices) out[j] *= g }
        return out
    }

    private fun mix(v: Voice, at: Int, out: FloatArray, rev: FloatArray, i: Inst) {
        val frames = out.size / 2
        val gl = i.gain * (1f - max(0f, v.pan)) ; val gr = i.gain * (1f + minOf(0f, v.pan))
        var t = at
        while (!v.done && t < frames) {
            val x = v.next()
            if (t >= 0) {
                out[2 * t] += x * gl; out[2 * t + 1] += x * gr
                rev[2 * t] += x * gl * i.reverb; rev[2 * t + 1] += x * gr * i.reverb
            }
            t++
        }
    }

    /** One note alone (keyboard preview), mono → stereo interleaved. */
    fun note(instrument: String, pitch: Float, seconds: Float = 0.8f, velocity: Float = 0.8f): FloatArray {
        val i = inst(instrument)
        val v = makeVoice(i, pitch, seconds, velocity, 0f, (pitch * 10).toInt())
        val n = v.length
        val out = FloatArray(n * 2)
        for (t in 0 until n) { val x = v.next() * i.gain; out[2 * t] = x; out[2 * t + 1] = x }
        return out
    }
}
