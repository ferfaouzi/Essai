package com.aimusicmaster.app.remix.core

import java.io.Closeable
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/** Basic Pitch network (Spotify, Apache 2.0): one 2 s window of 22.05 kHz mono audio in, note/onset/contour out. */
interface NoteNetwork : Closeable {
    class Output(val note: Array<FloatArray>, val onset: Array<FloatArray>, val contour: Array<FloatArray>)
    fun run(window: FloatArray): Output
}

/** One transcribed note: times in seconds, MIDI pitch (fractional: quarter tones of maqam survive), velocity 0..1. */
data class Note(val start: Double, val end: Double, val pitch: Float, val velocity: Float)

/**
 * Polyphonic note transcription, a port of basic_pitch.inference + note_creation (same windows, overlaps,
 * thresholds, inferred onsets and "melodia trick"), plus the pitch contour of each note reduced to its median
 * bend so maqam quarter tones are kept.
 */
class NoteTranscriber(private val net: NoteNetwork) {
    companion object {
        const val SR = 22_050
        const val FFT_HOP = 256
        const val WINDOW = SR * 2 - FFT_HOP            // 43 844
        const val OVERLAP_FRAMES = 30
        const val OVERLAP_LEN = OVERLAP_FRAMES * FFT_HOP
        const val HOP = WINDOW - OVERLAP_LEN
        const val ANNOT_FPS = SR / FFT_HOP             // 86
        const val ANNOT_N_FRAMES = ANNOT_FPS * 2       // 172
        const val MIDI_OFFSET = 21
        const val N_PITCH = 88
        const val MAGIC_ALIGNMENT_OFFSET = 0.0018
    }

    class Activations(val note: Array<FloatArray>, val onset: Array<FloatArray>, val contour: Array<FloatArray>)

    /** Runs the network over the whole signal ([audio]: 22.05 kHz mono) and unwraps the overlapping windows. */
    fun activations(audio: FloatArray, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): Activations {
        val padded = FloatArray(OVERLAP_LEN / 2 + audio.size)
        System.arraycopy(audio, 0, padded, OVERLAP_LEN / 2, audio.size)
        val starts = (0 until padded.size step HOP).toList()
        val note = ArrayList<FloatArray>(); val onset = ArrayList<FloatArray>(); val contour = ArrayList<FloatArray>()
        val win = FloatArray(WINDOW)
        val olap = OVERLAP_FRAMES / 2
        for ((k, i) in starts.withIndex()) {
            if (cancelled()) throw SeparationCancelled()
            java.util.Arrays.fill(win, 0f)
            System.arraycopy(padded, i, win, 0, minOf(WINDOW, padded.size - i))
            val out = net.run(win)
            for (t in olap until out.note.size - olap) {
                note += out.note[t]; onset += out.onset[t]; contour += out.contour[t]
            }
            progress((k + 1f) / starts.size)
        }
        val keep = (audio.size.toDouble() / HOP * (ANNOT_N_FRAMES - OVERLAP_FRAMES)).toInt().coerceAtMost(note.size)
        return Activations(
            note.subList(0, keep).toTypedArray(), onset.subList(0, keep).toTypedArray(), contour.subList(0, keep).toTypedArray(),
        )
    }

    fun frameTime(i: Int): Double {
        val original = i.toDouble() * FFT_HOP / SR
        val windowNumber = floor(i.toDouble() / ANNOT_N_FRAMES)
        val windowOffset = FFT_HOP.toDouble() / SR * (ANNOT_N_FRAMES - WINDOW.toDouble() / FFT_HOP) + MAGIC_ALIGNMENT_OFFSET
        return original - windowOffset * windowNumber
    }

    fun transcribe(
        audio: FloatArray,
        onsetThresh: Float = 0.5f,
        frameThresh: Float = 0.3f,
        minNoteMs: Double = 127.7,
        minMidi: Int = 0,
        maxMidi: Int = 127,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): List<Note> {
        val act = activations(audio, progress, cancelled)
        val minLen = (minNoteMs / 1000 * (SR.toDouble() / FFT_HOP)).roundToInt()
        val events = notes(act.note, act.onset, onsetThresh, frameThresh, minLen, minMidi, maxMidi)
        return events.map { (s, e, p, a) ->
            // bends of ±1 contour bin (a third of a semitone) become quarter tones, the steps of maqam scales
            Note(frameTime(s), frameTime(e), p + Math.round(medianBend(act.contour, s, e, p) * 2f / 3f) / 2f, a)
        }.sortedBy { it.start }
    }

    private data class Ev(val start: Int, val end: Int, val pitch: Int, val amp: Float)

    /** output_to_notes_polyphonic with infer_onsets and the melodia trick (energy_tol 11). */
    private fun notes(
        framesIn: Array<FloatArray>, onsetsIn: Array<FloatArray>, onsetThresh: Float, frameThresh: Float,
        minLen: Int, minMidi: Int, maxMidi: Int,
    ): List<Ev> {
        val n = framesIn.size
        if (n < 3) return emptyList()
        val energyTol = 11
        val frames = Array(n) { framesIn[it].copyOf() }
        val onsets = Array(n) { onsetsIn[it].copyOf() }
        val lo = (minMidi - MIDI_OFFSET).coerceIn(0, N_PITCH)
        val hi = (maxMidi - MIDI_OFFSET + 1).coerceIn(0, N_PITCH)
        for (t in 0 until n) for (f in 0 until N_PITCH) if (f < lo || f >= hi) { frames[t][f] = 0f; onsets[t][f] = 0f }
        // inferred onsets: min over 1- and 2-frame differences, rescaled to the onset maximum
        val diff = Array(n) { FloatArray(N_PITCH) }
        var maxDiff = 0f; var maxOnset = 0f
        for (t in 0 until n) for (f in 0 until N_PITCH) {
            val d1 = frames[t][f] - (if (t >= 1) frames[t - 1][f] else 0f)
            val d2 = frames[t][f] - (if (t >= 2) frames[t - 2][f] else 0f)
            var d = minOf(d1, d2)
            if (d < 0f || t < 2) d = 0f
            diff[t][f] = d
            if (d > maxDiff) maxDiff = d
            if (onsets[t][f] > maxOnset) maxOnset = onsets[t][f]
        }
        if (maxDiff > 0f) for (t in 0 until n) for (f in 0 until N_PITCH) {
            onsets[t][f] = maxOf(onsets[t][f], maxOnset * diff[t][f] / maxDiff)
        }
        // onset peaks over time (scipy argrelmax: strictly greater than both neighbours)
        val peaks = ArrayList<IntArray>()
        for (t in 1 until n - 1) for (f in 0 until N_PITCH) {
            val v = onsets[t][f]
            if (v >= onsetThresh && v > onsets[t - 1][f] && v > onsets[t + 1][f]) peaks += intArrayOf(t, f)
        }
        // backwards in time, as in the reference (np.where order reversed)
        peaks.sortWith(compareBy<IntArray>({ -it[0] }, { -it[1] }))
        val remaining = Array(n) { frames[it].copyOf() }
        val out = ArrayList<Ev>()
        fun clear(t: Int, f: Int) {
            remaining[t][f] = 0f
            if (f < N_PITCH - 1) remaining[t][f + 1] = 0f
            if (f > 0) remaining[t][f - 1] = 0f
        }
        for (p in peaks) {
            val start = p[0]; val f = p[1]
            if (start >= n - 1) continue
            var i = start + 1; var k = 0
            while (i < n - 1 && k < energyTol) {
                if (remaining[i][f] < frameThresh) k++ else k = 0
                i++
            }
            i -= k
            if (i - start <= minLen) continue
            for (t in start until i) clear(t, f)
            var sum = 0.0
            for (t in start until i) sum += frames[t][f]
            out += Ev(start, i, f + MIDI_OFFSET, (sum / (i - start)).toFloat())
        }
        // melodia trick: follow the strongest remaining energy forwards and backwards. Values only ever drop to 0,
        // so visiting cells in descending order and skipping cleared ones equals repeated argmax.
        val cand = ArrayList<Long>()
        for (t in 0 until n) for (f in 0 until N_PITCH) if (remaining[t][f] > frameThresh) cand += (t.toLong() shl 8) or f.toLong()
        val order = cand.sortedByDescending { remaining[(it shr 8).toInt()][(it and 0xff).toInt()] }
        for (c in order) {
            val iMid = (c shr 8).toInt(); val f = (c and 0xff).toInt()
            if (remaining[iMid][f] <= frameThresh) continue
            remaining[iMid][f] = 0f
            var i = iMid + 1; var k = 0
            while (i < n - 1 && k < energyTol) {
                if (remaining[i][f] < frameThresh) k++ else k = 0
                clear(i, f)
                i++
            }
            val iEnd = i - 1 - k
            i = iMid - 1; k = 0
            while (i > 0 && k < energyTol) {
                if (remaining[i][f] < frameThresh) k++ else k = 0
                clear(i, f)
                i--
            }
            val iStart = i + 1 + k
            if (iEnd - iStart <= minLen) continue
            var sum = 0.0
            for (t in iStart until iEnd) sum += frames[t][f]
            out += Ev(iStart, iEnd, f + MIDI_OFFSET, (sum / (iEnd - iStart)).toFloat())
        }
        return out
    }

    private val gauss = FloatArray(51) { val x = (it - 25) / 5.0; exp(-0.5 * x * x).toFloat() }

    /** Median pitch bend of a note in 1/3 semitones (get_pitch_bends, reduced to one value per note). */
    private fun medianBend(contour: Array<FloatArray>, start: Int, end: Int, pitch: Int): Int {
        val tol = 25
        val nBins = N_PITCH * 3
        // the contour has 3 bins per semitone and the in-tune note is the middle one (measured: a synthesised
        // A3 peaks at 3 * (57 - 21) + 1)
        val center = 3 * (pitch - MIDI_OFFSET) + 1
        val bends = ArrayList<Int>()
        for (t in start until minOf(end, contour.size)) {
            var best = -1f; var bestBin = center
            for (b in maxOf(0, center - tol)..minOf(nBins - 1, center + tol)) {
                val v = contour[t][b] * gauss[b - center + tol]
                if (v > best) { best = v; bestBin = b }
            }
            bends += bestBin - center
        }
        if (bends.isEmpty()) return 0
        bends.sort()
        // only keep bends of up to a semitone: larger ones are neighbouring notes, not intonation
        return bends[bends.size / 2].coerceIn(-3, 3)
    }
}
