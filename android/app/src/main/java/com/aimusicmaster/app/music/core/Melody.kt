package com.aimusicmaster.app.music.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/** One note of the piano roll: start and length in beats, fractional MIDI pitch (quarter tones), velocity 0..1. */
@Serializable
data class MNote(
    val id: String = UUID.randomUUID().toString().take(10),
    val start: Float,
    val length: Float,
    val pitch: Float,
    val velocity: Float = 0.8f,
    /** 0 = melody, 1 = chords / harmony (played by [Sequence.chordInstrument]). */
    val voice: Int = 0,
) {
    val end get() = start + length
}

/** A melody (with optional chords) in a scale, at a tempo, played by an instrument: one "creation". */
@Serializable
data class Sequence(
    val id: String = UUID.randomUUID().toString().take(12),
    val name: String,
    val bpm: Float = 100f,
    val beatsPerBar: Int = 4,
    /** Loop length in bars. */
    val bars: Int = 4,
    val instrument: String = "PIANO",
    val chordInstrument: String = "PAD",
    val scale: MusicScale = MusicScale.BUILT_IN[0],
    val notes: List<MNote> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val lengthBeats get() = bars * beatsPerBar.toFloat()
    val secondsPerBeat get() = 60f / bpm
    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun fromJson(s: String): Sequence = JSON.decodeFromString(serializer(), s)
    }
}

/** A chord built on a scale degree. */
data class ScaleChord(val degree: Int, val pitches: List<Float>, val name: String, val quality: String)

/** Piano-roll editing and the musical transformations (scale change, harmony, chords, variants). */
object Melody {
    private fun Sequence.touch(notes: List<MNote>) = copy(notes = notes.sortedWith(compareBy({ it.start }, { it.pitch })), updatedAt = System.currentTimeMillis())

    fun add(s: Sequence, n: MNote) = s.touch(s.notes + n)
    fun remove(s: Sequence, ids: Set<String>) = s.touch(s.notes.filter { it.id !in ids })
    fun update(s: Sequence, id: String, f: (MNote) -> MNote) = s.touch(s.notes.map { if (it.id == id) f(it).let { n ->
        n.copy(start = max(0f, n.start), length = max(1f / 16, n.length), velocity = n.velocity.coerceIn(0.05f, 1f), pitch = n.pitch.coerceIn(12f, 120f))
    } else it })

    /** Copies of [notes] moved so the first starts at [at]; returns the new sequence and the new ids. */
    fun paste(s: Sequence, notes: List<MNote>, at: Float): Pair<Sequence, Set<String>> {
        if (notes.isEmpty()) return s to emptySet()
        val first = notes.minOf { it.start }
        val copies = notes.map { it.copy(id = UUID.randomUUID().toString().take(10), start = at + it.start - first) }
        return s.touch(s.notes + copies) to copies.map { it.id }.toSet()
    }

    /** Snaps starts (and lengths, at least one grid step) to [grid] beats (0.25 = sixteenth notes in 4/4). */
    fun quantize(s: Sequence, grid: Float, ids: Set<String>? = null) = s.touch(s.notes.map { n ->
        if (ids != null && n.id !in ids) n else n.copy(start = (n.start / grid).roundToInt() * grid,
            length = max(grid, (n.length / grid).roundToInt() * grid))
    })

    /** Snaps every pitch to the nearest note of the sequence's scale. */
    fun snapToScale(s: Sequence) = s.touch(s.notes.map { it.copy(pitch = s.scale.pitch(s.scale.degreeOf(it.pitch))) })

    /** Moves notes by [steps] degrees of the scale (diatonic transposition). */
    fun transposeDegrees(s: Sequence, steps: Int, ids: Set<String>? = null) = s.touch(s.notes.map { n ->
        if (ids != null && n.id !in ids) n else n.copy(pitch = s.scale.pitch(s.scale.degreeOf(n.pitch) + steps))
    })

    /** Moves notes by [semitones] (chromatic, quarter tones allowed). */
    fun transpose(s: Sequence, semitones: Float, ids: Set<String>? = null) = s.touch(s.notes.map { n ->
        if (ids != null && n.id !in ids) n else n.copy(pitch = n.pitch + semitones)
    })

    /**
     * Plays the melody in [target] instead of the current scale, keeping its shape: every note keeps its degree
     * (and octave) — degree 3 of Major becomes degree 3 of Hijaz. Scales of different sizes are mapped
     * proportionally. Rhythm, velocity and chords' structure are kept.
     */
    fun changeScale(s: Sequence, target: MusicScale): Sequence {
        val from = s.scale
        return s.copy(scale = target).touch(s.notes.map { n ->
            val d = from.degreeOf(n.pitch)
            val n1 = from.size; val n2 = target.size
            val oct = Math.floorDiv(d, n1); val idx = Math.floorMod(d, n1)
            val idx2 = if (n1 == n2) idx else (idx * n2.toFloat() / n1).roundToInt().coerceIn(0, n2 - 1)
            var p = target.pitch(oct * n2 + idx2)
            // keep the same register (the target tonic may be far)
            while (p - n.pitch > 6f) p -= 12f
            while (n.pitch - p > 6f) p += 12f
            n.copy(pitch = p)
        })
    }

    // ---------------- chords

    private fun quality(iv: List<Float>): Pair<String, String> {
        fun near(a: Float, b: Float) = abs(a - b) < 0.3f
        val third = iv.getOrNull(0) ?: 0f; val fifth = iv.getOrNull(1) ?: 0f
        return when {
            near(third, 4f) && near(fifth, 7f) -> "" to "maj"
            near(third, 3f) && near(fifth, 7f) -> "m" to "min"
            near(third, 3f) && near(fifth, 6f) -> "dim" to "dim"
            near(third, 4f) && near(fifth, 8f) -> "aug" to "aug"
            near(third, 3.5f) -> "n" to "neutral"            // neutral third (maqam)
            near(third, 2f) || near(third, 5f) -> "sus" to "sus"
            else -> "?" to "other"
        }
    }

    /** Triads (or seventh chords with [sevenths]) on every degree of [scale], root in octave [octave]. */
    fun chords(scale: MusicScale, octave: Int = 3, sevenths: Boolean = false): List<ScaleChord> {
        val n = scale.size
        if (n < 3) return emptyList()
        return (0 until n).map { d ->
            val ps = listOfNotNull(scale.pitch(d, octave), scale.pitch(d + 2, octave), scale.pitch(d + 4, octave),
                if (sevenths) scale.pitch(d + 6, octave) else null)
            val (suffix, q) = quality(ps.drop(1).map { it - ps[0] })
            val seventh = if (sevenths) { val s7 = ps[3] - ps[0]; if (abs(s7 - 10f) < 0.3f) "7" else if (abs(s7 - 11f) < 0.3f) "maj7" else "7?" } else ""
            ScaleChord(d, ps, MusicScale.noteName(ps[0]) + suffix + seventh, q)
        }
    }

    /** Adds the chords of [degrees] (one per bar, in order, looping) on voice 1, replacing earlier chords. */
    fun addProgression(s: Sequence, degrees: List<Int>, octave: Int = 3): Sequence {
        val all = chords(s.scale, octave)
        if (all.isEmpty() || degrees.isEmpty()) return s
        val bar = s.beatsPerBar.toFloat()
        val notes = s.notes.filter { it.voice == 0 }.toMutableList()
        for (b in 0 until s.bars) {
            val c = all[Math.floorMod(degrees[b % degrees.size], all.size)]
            for (p in c.pitches) notes += MNote(start = b * bar, length = bar, pitch = p, velocity = 0.55f, voice = 1)
        }
        return s.touch(notes)
    }

    /**
     * Harmonises the melody: for every bar, the scale chord that contains the most melody (weighted by duration,
     * strong beats count double) is played under it on voice 1. Replaces earlier chords.
     */
    fun harmonize(s: Sequence, octave: Int = 3): Sequence {
        val all = chords(s.scale, octave)
        val mel = s.notes.filter { it.voice == 0 }
        if (all.isEmpty() || mel.isEmpty()) return s
        val bar = s.beatsPerBar.toFloat()
        val out = mel.toMutableList()
        val bars = max(s.bars, (mel.maxOf { it.end } / bar).toInt() + 1)
        var prev = 0
        for (b in 0 until bars) {
            val inBar = mel.filter { it.start < (b + 1) * bar && it.end > b * bar }
            if (inBar.isEmpty()) continue
            val best = all.maxBy { c ->
                var score = 0f
                for (n in inBar) {
                    val pcN = ((n.pitch % 12f) + 12f) % 12f
                    val hit = c.pitches.any { val pc = ((it % 12f) + 12f) % 12f; abs(pc - pcN) < 0.3f || abs(abs(pc - pcN) - 12f) < 0.3f }
                    val w = n.length * (if (((n.start - b * bar) % 2f) < 0.01f) 2f else 1f)
                    if (hit) score += w
                }
                // small preference for the tonic, the 4th and 5th degrees, and for moving
                score + (if (c.degree == 0) 0.3f else if (c.degree == 3 || c.degree == 4) 0.2f else 0f) - (if (c.degree == prev) 0.05f else 0f)
            }
            prev = best.degree
            for (p in best.pitches) out += MNote(start = b * bar, length = bar, pitch = p, velocity = 0.5f, voice = 1)
        }
        return s.touch(out)
    }

    /** A second voice a third (two degrees) [below] or above every melody note. */
    fun addThirds(s: Sequence, below: Boolean = true): Sequence {
        val extra = s.notes.filter { it.voice == 0 }.map {
            it.copy(id = UUID.randomUUID().toString().take(10), pitch = s.scale.pitch(s.scale.degreeOf(it.pitch) + if (below) -2 else 2),
                velocity = it.velocity * 0.8f)
        }
        return s.touch(s.notes + extra)
    }

    // ---------------- variants

    /** Names (text keys) of the variants [variant] can make, in order. */
    val VARIANTS = listOf("var_inversion", "var_retrograde", "var_ornament", "var_rhythm", "var_mutation", "var_sequence")

    /** Variant [kind] (index in [VARIANTS]) of the melody; [seed] changes the random ones. Chords are kept. */
    fun variant(s: Sequence, kind: Int, seed: Int = 1): Sequence {
        val mel = s.notes.filter { it.voice == 0 }
        val other = s.notes.filter { it.voice != 0 }
        if (mel.isEmpty()) return s
        val sc = s.scale
        val rnd = Random(seed)
        val end = s.lengthBeats.coerceAtLeast(mel.maxOf { it.end })
        val first = sc.degreeOf(mel.first().pitch)
        fun fresh(n: MNote) = n.copy(id = UUID.randomUUID().toString().take(10))
        val v: List<MNote> = when (kind) {
            0 -> mel.map { fresh(it).copy(pitch = sc.pitch(2 * first - sc.degreeOf(it.pitch))) }            // mirror around the first note
            1 -> mel.map { fresh(it).copy(start = (end - it.end).coerceAtLeast(0f)) }                         // backwards
            2 -> mel.flatMap { n ->                                                                            // neighbour-note ornaments
                if (n.length >= 1f && rnd.nextFloat() < 0.6f) {
                    val d = sc.degreeOf(n.pitch); val k = n.length / 4
                    listOf(fresh(n).copy(length = k), fresh(n).copy(start = n.start + k, length = k, pitch = sc.pitch(d + 1)),
                        fresh(n).copy(start = n.start + 2 * k, length = n.length - 2 * k))
                } else listOf(fresh(n))
            }
            3 -> {                                                                                              // dotted / syncopated rhythm
                mel.mapIndexed { i, n ->
                    val shift = if (i % 2 == 0) 0f else n.length * 0.25f
                    fresh(n).copy(start = n.start + shift, length = n.length * (if (i % 2 == 0) 1.25f else 0.75f))
                }
            }
            4 -> mel.map { n ->                                                                                // small random changes in the scale
                if (rnd.nextFloat() < 0.35f) fresh(n).copy(pitch = sc.pitch(sc.degreeOf(n.pitch) + (if (rnd.nextBoolean()) 1 else -1))) else fresh(n)
            }
            else -> {                                                                                           // repeat the first half one degree higher
                val half = end / 2
                val a = mel.filter { it.start < half }
                a.map { fresh(it) } + a.map { fresh(it).copy(start = it.start + half, pitch = sc.pitch(sc.degreeOf(it.pitch) + 1)) }
            }
        }
        return s.copy(id = UUID.randomUUID().toString().take(12)).touch(v + other)
    }

    /** "Mood" changes: the same melody in a brighter or darker scale with the same tonic. */
    fun recolor(s: Sequence, target: MusicScale): Sequence = changeScale(s, target.withTonic(s.scale.tonic))
}
