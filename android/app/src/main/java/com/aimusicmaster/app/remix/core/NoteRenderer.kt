package com.aimusicmaster.app.remix.core

import com.aimusicmaster.app.synth.Inst
import com.aimusicmaster.app.synth.Reverb
import com.aimusicmaster.app.synth.makeVoice
import com.aimusicmaster.app.synth.softClip

/**
 * Plays transcribed notes (or drum hits) with a new [Timbre] and streams the result as a 44.1 kHz stereo WAV of
 * exactly [lengthFrames] frames, so it lines up sample for sample with the other tracks of the song.
 * Rendering is done in 10 s blocks with a carried-over tail (a long song never sits in memory).
 */
class NoteRenderer(private val sf: SoundFont?) {
    companion object {
        const val SR = 44_100
        private const val BLOCK = 10 * SR
        private const val MAX_NOTE_SEC = 8.0
        private const val TAIL = (MAX_NOTE_SEC + 2).toInt() * SR
    }

    private class Event(val start: Long, val dur: Double, val pitch: Float, val vel: Float, val drum: Inst?, val gmKey: Int)

    fun renderNotes(notes: List<Note>, timbre: Timbre, lengthFrames: Long, out: WavWriter,
                    progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        val events = notes.map { n ->
            Event((n.start * SR).toLong().coerceAtLeast(0), (n.end - n.start).coerceIn(0.05, MAX_NOTE_SEC),
                fold(n.pitch, timbre), (0.35f + 0.75f * n.velocity).coerceIn(0.2f, 1f), null, 0)
        }
        render(events, timbre, lengthFrames, out, progress, cancelled)
    }

    fun renderHits(hits: List<DrumHit>, timbre: Timbre, lengthFrames: Long, out: WavWriter,
                   progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        val events = hits.map { h ->
            val vel = (0.45f + 0.55f * h.strength).coerceIn(0.3f, 1f)
            val start = (h.time * SR).toLong().coerceAtLeast(0)
            when (timbre) {
                Timbre.DARBOUKA -> Event(start, 0.3, 60f, vel, when (h.kind) {
                    DrumHit.Kind.LOW -> Inst.DOUM; DrumHit.Kind.MID -> Inst.TEK; DrumHit.Kind.HIGH -> Inst.KA }, 0)
                Timbre.BENDIR -> Event(start, 0.4, 60f, vel, when (h.kind) {
                    DrumHit.Kind.LOW -> Inst.BENDIR; DrumHit.Kind.MID -> Inst.CLAP; DrumHit.Kind.HIGH -> Inst.RIQ }, 0)
                // General MIDI drum keys: 36 kick, 38 snare, 42 closed hi-hat
                else -> Event(start, 0.3, 0f, vel, null, when (h.kind) {
                    DrumHit.Kind.LOW -> 36; DrumHit.Kind.MID -> 38; DrumHit.Kind.HIGH -> 42 })
            }
        }
        render(events, timbre, lengthFrames, out, progress, cancelled)
    }

    /** Moves a pitch by whole octaves into the instrument's range (the melody keeps its notes and contour). */
    fun fold(pitch: Float, t: Timbre): Float {
        var p = pitch
        while (p < t.low && p + 12 <= 127) p += 12f
        while (p > t.high && p - 12 >= 0) p -= 12f
        return p
    }

    private fun render(events: List<Event>, timbre: Timbre, lengthFrames: Long, out: WavWriter,
                       progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val sorted = events.sortedBy { it.start }
        val left = FloatArray(BLOCK + TAIL); val right = FloatArray(BLOCK + TAIL)
        val inter = FloatArray(BLOCK * 2)
        val reverb = Reverb()
        val rv = FloatArray(2)
        val send = (timbre.synth?.reverb ?: 0.2f) * 0.8f
        var next = 0
        var blockStart = 0L
        var seed = 7
        while (blockStart < lengthFrames) {
            if (cancelled()) throw SeparationCancelled()
            val blockEnd = blockStart + BLOCK
            while (next < sorted.size && sorted[next].start < blockEnd) {
                val e = sorted[next++]
                if (e.start >= lengthFrames) continue
                val off = (e.start - blockStart).toInt()
                val inst = e.drum ?: timbre.synth
                if (inst != null) {
                    val v = makeVoice(inst, e.pitch, e.dur.toFloat(), e.vel, 0f, seed++)
                    val g = inst.gain * (if (e.drum != null) 0.55f else 0.9f)
                    var i = off
                    val end = minOf(left.size, off + v.length)
                    while (i < end && !v.done) { val s = v.next() * g; left[i] += s; right[i] += s; i++ }
                } else if (sf != null) {
                    if (timbre.drums) {
                        sf.renderNote(timbre.bank, timbre.program, e.gmKey.toFloat(), e.vel, e.dur, SR, left, right, off, 0.9f)
                    } else {
                        sf.renderNote(timbre.bank, timbre.program, e.pitch, e.vel, e.dur, SR, left, right, off, 0.9f)
                    }
                }
            }
            val n = minOf(BLOCK.toLong(), lengthFrames - blockStart).toInt()
            for (i in 0 until n) {
                reverb.process(left[i] * send, right[i] * send, rv)
                inter[2 * i] = softClip(left[i] + rv[0])
                inter[2 * i + 1] = softClip(right[i] + rv[1])
            }
            out.write(inter, n)
            System.arraycopy(left, BLOCK, left, 0, TAIL); java.util.Arrays.fill(left, TAIL, left.size, 0f)
            System.arraycopy(right, BLOCK, right, 0, TAIL); java.util.Arrays.fill(right, TAIL, right.size, 0f)
            blockStart = blockEnd
            progress((blockStart.toFloat() / lengthFrames).coerceAtMost(1f))
        }
    }
}
