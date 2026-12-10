package com.aimusicmaster.app.singer.core

import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import com.aimusicmaster.app.synth.Reverb
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Settings of the vocal editor, applied to the separated voice track (the music is never touched). */
@Serializable
data class VoiceFxSettings(
    val volume: Float = 1f,          // 0..2
    val pitch: Float = 0f,           // semitones, -4..+4
    val vibrato: Float = 0f,         // 0..1 (0 = none, 1 = deep, 5.5 Hz)
    val doubling: Float = 0f,        // 0..1 double-tracked voice (two copies, slightly late and detuned, left/right)
    val choir: Float = 0f,           // 0..1 unison choir (four voices spread across the stereo field)
    val echo: Float = 0f,            // 0..1 echo synced to the tempo (dotted eighth)
    val reverb: Float = 0.15f,       // 0..1 room
    val clean: Boolean = true,       // lower breaths / hiss / bleed between phrases
    val offsetMs: Int = 0,           // move the voice later (+) or earlier (-) against the music
) {
    val neutral get() = this == VoiceFxSettings(reverb = 0f, clean = false)
}

object VoiceFx {
    private const val SR = 44_100
    private const val CHUNK = 15 * SR
    private const val MARGIN = SR            // context around each chunk for the pitch change
    private const val FADE = (0.02 * SR).toInt()

    /**
     * Renders [src] (the voice) with [s] into [out] (44.1 kHz stereo WAV, same length as [src]).
     * Streams in 15 s pieces, so a long song never sits in memory.
     */
    fun render(src: File, out: File, s: VoiceFxSettings, bpm: Double, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        WavReader(src).use { r ->
            require(r.sampleRate == SR) { "voice must be 44.1 kHz" }
            val frames = r.frames
            val offset = (s.offsetMs * SR / 1000L)
            val chain = Chain(s, bpm)
            val tmp = File(out.path + ".tmp")
            WavWriter(tmp, SR, 2).use { w ->
                var pos = 0L
                var carry: Array<FloatArray>? = null     // FADE frames rendered past the previous piece's end
                while (pos < frames) {
                    if (cancelled()) throw InterruptedException()
                    val n = minOf(CHUNK.toLong(), frames - pos).toInt()
                    val from = pos - offset - MARGIN
                    val piece = stereo(readPlanar(r, from, n + 2 * MARGIN), r.channels)
                    val shifted = if (abs(s.pitch) >= 0.01f) PitchShift.shift(piece, s.pitch.toDouble(), SR) else piece
                    val outL = FloatArray(n); val outR = FloatArray(n)
                    for (i in 0 until n) {
                        var l = shifted[0][MARGIN + i]; var rr = shifted[1][MARGIN + i]
                        val c = carry
                        if (c != null && i < FADE) {
                            val t = i.toFloat() / FADE
                            l = c[0][i] * (1 - t) + l * t; rr = c[1][i] * (1 - t) + rr * t
                        }
                        outL[i] = l; outR[i] = rr
                    }
                    carry = arrayOf(FloatArray(FADE) { shifted[0].getOrElse(MARGIN + n + it) { 0f } },
                        FloatArray(FADE) { shifted[1].getOrElse(MARGIN + n + it) { 0f } })
                    chain.process(outL, outR)
                    writePlanar(w, arrayOf(outL, outR))
                    pos += n
                    progress(pos.toFloat() / frames)
                }
            }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
        }
    }

    private fun stereo(p: Array<FloatArray>, ch: Int) = if (ch >= 2) arrayOf(p[0], p[1]) else arrayOf(p[0], p[0].copyOf())

    /** Sample-by-sample effects after the pitch change; keeps its state across pieces. */
    private class Chain(val s: VoiceFxSettings, bpm: Double) {
        val gate = Gate(SR, -42.0)
        val vib = DelayLine(SR / 20)
        val dl = DelayLine(SR / 10)
        val dr = DelayLine(SR / 10)
        val echoDelay = ((60.0 / (if (bpm in 40.0..240.0) bpm else 100.0)) * 0.75 * SR).toFloat().coerceAtMost(1.4f * SR)
        val el = DelayLine(SR * 3 / 2); val er = DelayLine(SR * 3 / 2)
        var efl = 0f; var efr = 0f
        val rev = Reverb(0.80f, 0.4f)
        val rbuf = FloatArray(2)
        // vibrato: depth in cents -> delay swing (seconds) = (2^(cents/1200) - 1) / (2 pi f)
        val vibF = 5.5
        val vibAmp = ((2.0.pow((s.vibrato * 45) / 1200.0) - 1) / (2 * PI * vibF) * SR).toFloat()
        val vibBase = vibAmp + 2f
        val hpL = Eq.highPass(90.0, SR); val hpR = Eq.highPass(90.0, SR)
        var t = 0L

        fun process(l: FloatArray, r: FloatArray) {
            for (i in l.indices) {
                var x = l[i]; var y = r[i]
                // rumble below the voice
                x = hpL.process(x); y = hpR.process(y)
                if (s.clean) {
                    val g = gate.gain(max(abs(x), abs(y)))
                    x *= g; y *= g
                }
                x *= s.volume; y *= s.volume
                val sec = t.toDouble() / SR
                // vibrato on the mid signal (a sung vibrato moves the whole voice)
                if (s.vibrato > 0f) {
                    val m = (x + y) * 0.5f; val side = (x - y) * 0.5f
                    vib.push(m)
                    val d = vibBase + vibAmp * sin(2 * PI * vibF * sec).toFloat()
                    val mv = vib.tap(d)
                    x = mv + side; y = mv - side
                }
                val mono = (x + y) * 0.5f
                dl.push(mono); dr.push(mono)
                var outL = x; var outR = y
                if (s.doubling > 0f) {
                    // two late copies with a slow pitch drift (a few cents), one each side
                    val a = dl.tap((0.017 * SR + 0.0012 * SR * sin(2 * PI * 0.31 * sec)).toFloat())
                    val b = dr.tap((0.026 * SR + 0.0012 * SR * sin(2 * PI * 0.23 * sec + 1.3)).toFloat())
                    outL += a * 0.55f * s.doubling; outR += b * 0.55f * s.doubling
                }
                if (s.choir > 0f) {
                    var cl = 0f; var cr = 0f
                    for (k in 0 until 4) {
                        val base = (0.012 + 0.009 * k) * SR
                        val v = dl.tap((base + 0.002 * SR * sin(2 * PI * (0.17 + 0.07 * k) * sec + k)).toFloat())
                        val pan = -0.8f + k * 0.533f
                        cl += v * (1 - pan) * 0.5f; cr += v * (1 + pan) * 0.5f
                    }
                    outL += cl * 0.45f * s.choir; outR += cr * 0.45f * s.choir
                }
                if (s.echo > 0f) {
                    val a = el.tap(echoDelay); val b = er.tap(echoDelay)
                    // ping-pong, darker on every repeat
                    efl = efl * 0.6f + b * 0.4f; efr = efr * 0.6f + a * 0.4f
                    el.push(outL * 0.5f + efl * 0.45f * s.echo); er.push(outR * 0.5f + efr * 0.45f * s.echo)
                    outL += a * 0.6f * s.echo; outR += b * 0.6f * s.echo
                }
                if (s.reverb > 0f) {
                    rev.process(outL, outR, rbuf)
                    outL += rbuf[0] * 1.6f * s.reverb; outR += rbuf[1] * 1.6f * s.reverb
                }
                l[i] = outL; r[i] = outR
                t++
            }
        }
    }
}
