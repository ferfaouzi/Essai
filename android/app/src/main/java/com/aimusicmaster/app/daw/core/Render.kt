package com.aimusicmaster.app.daw.core

import com.aimusicmaster.app.remix.core.WavWriter
import com.aimusicmaster.app.singer.core.PitchShift
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

class RenderCancelled : Exception("cancelled")

/** Offline work of the studio: mixdowns (exports, track merging) and clip processing (tempo, key). */
object Render {
    /** Effect tail added after the last clip (reverb, echo), trimmed if it is silent. */
    private const val TAIL_SEC = 3.0

    /**
     * Mixes [p] from 0 to its end (+ effect tail) into [sink] (interleaved stereo float frames), exactly like the
     * player. Returns the frame count.
     */
    fun mixdown(
        p: DawProject,
        sources: (String) -> AudioSource?,
        sink: (FloatArray, Int) -> Unit,
        onlyTracks: Set<String>? = null,
        applyMaster: Boolean = true,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Long {
        val eng = MixEngine(sources)
        eng.onlyTracks = onlyTracks; eng.applyMaster = applyMaster
        eng.setProject(p)
        eng.reset()
        val lat = eng.latency.toLong()
        val songEnd = (if (onlyTracks == null) p.tracks else p.tracks.filter { it.id in onlyTracks }).maxOfOrNull { it.end } ?: 0L
        if (songEnd <= 0) throw IOException("empty")
        val hasTail = (p.tracks.flatMap { it.fx } + p.masterFx).any { it.enabled && it.type in setOf(FxType.REVERB, FxType.DELAY) }
        val tail = if (hasTail) (TAIL_SEC * p.sampleRate).toLong() else 0L
        val total = songEnd + tail
        val block = MixEngine.MAX_BLOCK
        val l = FloatArray(block); val r = FloatArray(block); val inter = FloatArray(block * 2)
        // render the tail into memory first so silent tail blocks can be dropped at the end
        var pos = 0L
        var written = 0L
        var silentRun = ArrayList<FloatArray>()
        while (pos < total + lat) {
            if (cancelled()) throw RenderCancelled()
            val n = min(block.toLong(), total + lat - pos).toInt()
            eng.render(pos, n, l, r)
            // skip the effects' delay at the start
            val skip = if (pos < lat) min(n.toLong(), lat - pos).toInt() else 0
            val k = n - skip
            if (k > 0) {
                var peak = 0f
                for (i in 0 until k) {
                    val a = l[skip + i]; val b = r[skip + i]
                    inter[2 * i] = a; inter[2 * i + 1] = b
                    peak = max(peak, max(abs(a), abs(b)))
                }
                val outPos = pos + skip - lat
                if (outPos >= songEnd && peak < 1e-4f) {
                    silentRun.add(inter.copyOf(k * 2))
                } else {
                    for (s in silentRun) { sink(s, s.size / 2); written += s.size / 2 }
                    silentRun = ArrayList()
                    sink(inter, k); written += k
                }
            }
            pos += n
            progress((pos.toFloat() / (total + lat)).coerceIn(0f, 1f))
        }
        return written
    }

    /** Mixdown to a WAV file (16-bit or float). */
    fun mixdownToWav(p: DawProject, sources: (String) -> AudioSource?, out: File, float32: Boolean = false,
                     onlyTracks: Set<String>? = null, applyMaster: Boolean = true,
                     progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): Long =
        WavWriter(out, p.sampleRate, 2, float32).use { w ->
            mixdown(p, sources, { b, n -> w.write(b, n) }, onlyTracks, applyMaster, progress, cancelled)
        }

    /** Longest clip a tempo / key change may process (in memory). */
    const val MAX_PROCESS_SEC = 12 * 60

    /**
     * New source = the clip's audio with its tempo multiplied by [tempo] (1.1 = 10 % faster, same pitch) and its key
     * moved by [semitones] (same tempo). The original source is untouched.
     */
    fun processClip(src: AudioSource, clip: Clip, tempo: Double, semitones: Double, out: File,
                    progress: (Float) -> Unit = {}): Long {
        if (clip.length > MAX_PROCESS_SEC.toLong() * SR) throw IOException("too_long")
        val n = clip.length.toInt()
        val l = FloatArray(n); val r = FloatArray(n)
        src.read(clip.offset, n, l, r)
        progress(0.1f)
        var ch = arrayOf(l, r)
        if (abs(semitones) > 0.001) ch = PitchShift.shift(ch, semitones, SR)
        progress(0.55f)
        if (abs(tempo - 1.0) > 0.001) ch = PitchShift.stretch(ch, (n / tempo).roundToLong().toInt().coerceAtLeast(1))
        progress(0.9f)
        val len = ch[0].size
        WavWriter(out, SR, 2).use { w ->
            val block = 8192; val buf = FloatArray(block * 2)
            var i = 0
            while (i < len) {
                val k = min(block, len - i)
                for (j in 0 until k) { buf[2 * j] = ch[0][i + j]; buf[2 * j + 1] = ch[1][i + j] }
                w.write(buf, k); i += k
            }
        }
        progress(1f)
        return len.toLong()
    }
}
