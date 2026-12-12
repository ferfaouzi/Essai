package com.aimusicmaster.app.music.core

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A musical scale: a tonic (pitch class, 0 = C … 11 = B, may be fractional: 4.5 = E half-flat) and its notes as
 * offsets in semitones from the tonic inside one octave (0 first, ascending, < 12). Offsets may be fractional:
 * 1.5 = three-quarter tone, so Arabic maqamat and micro-intervals are exact (the synth plays fractional pitches).
 */
@Serializable
data class MusicScale(
    val id: String = UUID.randomUUID().toString().take(12),
    val name: String,
    val tonic: Float = 0f,
    val steps: List<Float>,
    /** Built-in family key ("western", "modes", "maqam", "maghreb", "custom"). */
    val family: String = "custom",
    val builtIn: Boolean = false,
) {
    val size get() = steps.size

    /** Intervals between consecutive notes (the last one closes the octave). */
    val intervals: List<Float> get() = steps.indices.map { i -> (if (i + 1 < steps.size) steps[i + 1] else 12f) - steps[i] }

    /** MIDI pitch of [degree] (any integer: negative or ≥ size wraps into other octaves) with the tonic in [octave]. */
    fun pitch(degree: Int, octave: Int = 4): Float {
        val n = steps.size
        val o = Math.floorDiv(degree, n); val d = Math.floorMod(degree, n)
        return 12f * (octave + 1 + o) + tonic + steps[d]
    }

    /** True if [pitch] (any octave) is a note of the scale (± 10 cents). */
    fun contains(pitch: Float): Boolean {
        val pc = ((pitch - tonic) % 12f + 12f) % 12f
        return steps.any { abs(it - pc) < 0.1f || abs(it - pc - 12f) < 0.1f || abs(it - pc + 12f) < 0.1f }
    }

    /** Nearest scale degree of [pitch] (degree counted from the tonic of octave [octave], may be negative). */
    fun degreeOf(pitch: Float, octave: Int = 4): Int {
        val base = 12f * (octave + 1) + tonic
        var best = 0; var dist = Float.MAX_VALUE
        val approx = floor((pitch - base) / 12f).toInt() * steps.size
        for (d in approx - steps.size..approx + 2 * steps.size) {
            val dd = abs(pitch(d, octave) - pitch)
            if (dd < dist) { dist = dd; best = d }
        }
        return best
    }

    /** Notes of the scale between two MIDI pitches (inclusive), ascending — the rows of the piano roll. */
    fun pitchesBetween(lo: Float, hi: Float): List<Float> {
        val out = ArrayList<Float>()
        var d = degreeOf(lo) - 1
        while (true) {
            val p = pitch(d)
            if (p > hi + 1e-3f) break
            if (p >= lo - 1e-3f) out += p
            d++
        }
        return out
    }

    // ---------------- editing (each returns a new scale; the tonic note itself is always kept at 0)

    fun withName(n: String) = copy(name = n.trim().ifEmpty { name }.take(60))
    fun transpose(semitones: Float) = copy(tonic = ((tonic + semitones) % 12f + 12f) % 12f)
    fun withTonic(pc: Float) = copy(tonic = ((pc % 12f) + 12f) % 12f)

    fun addNote(offset: Float): MusicScale {
        val o = ((offset % 12f) + 12f) % 12f
        if (steps.any { abs(it - o) < 0.05f }) return this
        return copy(steps = (steps + o).sorted())
    }

    fun removeNote(index: Int): MusicScale = if (index <= 0 || steps.size <= 2 || index >= steps.size) this
        else copy(steps = steps.filterIndexed { i, _ -> i != index })

    /** Moves note [index] by [delta] semitones (0.5 = a quarter tone), staying between its neighbours. */
    fun moveNote(index: Int, delta: Float): MusicScale {
        if (index <= 0 || index >= steps.size) return this
        val lo = steps[index - 1] + 0.25f
        val hi = (if (index + 1 < steps.size) steps[index + 1] else 12f) - 0.25f
        val v = (steps[index] + delta).coerceIn(lo, hi)
        return copy(steps = steps.toMutableList().also { it[index] = v })
    }

    /** Sets interval [index] (between note index and index+1) to [size]; the following notes move with it. */
    fun setInterval(index: Int, size: Float): MusicScale {
        if (index < 0 || index >= steps.size - 1) return this
        val d = size.coerceAtLeast(0.25f) - (steps[index + 1] - steps[index])
        val moved = steps.mapIndexed { i, s -> if (i > index) s + d else s }
        if (moved.last() >= 12f - 0.2f) return this
        return copy(steps = moved)
    }

    companion object {
        private fun s(name: String, family: String, tonic: Float, vararg steps: Float) =
            MusicScale(id = "builtin-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-"), name = name, tonic = tonic,
                steps = steps.toList(), family = family, builtIn = true)

        /** The built-in scales: western scales and modes, Arabic maqamat (with quarter tones), Maghreb modes. */
        val BUILT_IN: List<MusicScale> = listOf(
            s("Majeur", "western", 0f, 0f, 2f, 4f, 5f, 7f, 9f, 11f),
            s("Mineur naturel", "western", 9f, 0f, 2f, 3f, 5f, 7f, 8f, 10f),
            s("Mineur harmonique", "western", 9f, 0f, 2f, 3f, 5f, 7f, 8f, 11f),
            s("Mineur mélodique", "western", 9f, 0f, 2f, 3f, 5f, 7f, 9f, 11f),
            s("Pentatonique majeure", "western", 0f, 0f, 2f, 4f, 7f, 9f),
            s("Pentatonique mineure", "western", 9f, 0f, 3f, 5f, 7f, 10f),
            s("Blues", "western", 9f, 0f, 3f, 5f, 6f, 7f, 10f),
            s("Chromatique", "western", 0f, 0f, 1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f, 11f),
            s("Dorien", "modes", 2f, 0f, 2f, 3f, 5f, 7f, 9f, 10f),
            s("Phrygien", "modes", 4f, 0f, 1f, 3f, 5f, 7f, 8f, 10f),
            s("Lydien", "modes", 5f, 0f, 2f, 4f, 6f, 7f, 9f, 11f),
            s("Mixolydien", "modes", 7f, 0f, 2f, 4f, 5f, 7f, 9f, 10f),
            s("Locrien", "modes", 11f, 0f, 1f, 3f, 5f, 6f, 8f, 10f),
            s("Maqâm Rast", "maqam", 0f, 0f, 2f, 3.5f, 5f, 7f, 9f, 10.5f),
            s("Maqâm Bayati", "maqam", 2f, 0f, 1.5f, 3f, 5f, 7f, 8f, 10f),
            s("Maqâm Hijaz", "maqam", 2f, 0f, 1f, 4f, 5f, 7f, 8f, 10f),
            s("Maqâm Nahawand", "maqam", 0f, 0f, 2f, 3f, 5f, 7f, 8f, 11f),
            s("Maqâm Saba", "maqam", 2f, 0f, 1.5f, 3f, 4f, 7f, 8f, 10f),
            s("Maqâm Kurd", "maqam", 2f, 0f, 1f, 3f, 5f, 7f, 8f, 10f),
            s("Maqâm Sikah", "maqam", 3.5f, 0f, 1.5f, 3.5f, 5f, 7f, 8.5f, 10.5f),
            s("Maqâm Ajam", "maqam", 10f, 0f, 2f, 4f, 5f, 7f, 9f, 11f),
            s("Maqâm Husseini", "maqam", 2f, 0f, 1.5f, 3f, 5f, 7f, 8.5f, 10f),
            s("Maqâm Hijazkar", "maqam", 0f, 0f, 1f, 4f, 5f, 7f, 8f, 11f),
            s("Maqâm Nikriz", "maqam", 0f, 0f, 2f, 3f, 6f, 7f, 9f, 10f),
            // Tunisian / Maghreb modes (tbu'): usual approximations, editable like any scale
            s("Tbaâ Hsine (Tunisie)", "maghreb", 2f, 0f, 1.5f, 3f, 5f, 7f, 8f, 10f),
            s("Tbaâ Mezmoum (Tunisie)", "maghreb", 5f, 0f, 2f, 4f, 5f, 7f, 8f, 11f),
            s("Tbaâ Raml el Maya (Tunisie)", "maghreb", 2f, 0f, 2f, 3f, 5f, 7f, 9f, 10f),
            s("Tbaâ Sika (Tunisie)", "maghreb", 3.5f, 0f, 1.5f, 3.5f, 5f, 7f, 8.5f, 10.5f),
            s("Tbaâ Dhil (Tunisie)", "maghreb", 7f, 0f, 2f, 3.5f, 5f, 7f, 9f, 10f),
            s("Raï / Chaâbi (Hijaz sur Ré)", "maghreb", 2f, 0f, 1f, 4f, 5f, 7f, 8f, 10f),
        )

        val NAMES_INT = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
        val NAMES_SOLFEGE = arrayOf("Do", "Do#", "Ré", "Mi♭", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "Si♭", "Si")
        private val NATURAL = arrayOf("C", "D", "E", "F", "G", "A", "B")
        private val NATURAL_SOL = arrayOf("Do", "Ré", "Mi", "Fa", "Sol", "La", "Si")
        private val NATURAL_PC = intArrayOf(0, 2, 4, 5, 7, 9, 11)

        /**
         * Name of a pitch (any octave): "E", "Eb", "E½♭" (quarter tone below E) or with [solfege] "Mi", "Mi♭",
         * "Mi½♭"; [octave] adds the number (C4 = middle C). Cents that are not a quarter tone are shown (+12 ct).
         */
        fun noteName(pitch: Float, solfege: Boolean = false, octave: Boolean = false): String {
            val q = (pitch * 2).roundToInt()           // quarter tones
            val cents = ((pitch * 2 - q) * 50).roundToInt()
            val semi = Math.floorDiv(q, 2); val half = Math.floorMod(q, 2) == 1
            fun nat(x: Int) = NATURAL_PC.indexOf(Math.floorMod(x, 12))
            fun plain(x: Int) = Math.floorMod(x, 12).let { if (solfege) NAMES_SOLFEGE[it] else NAMES_INT[it] }
            fun natName(i: Int) = if (solfege) NATURAL_SOL[i] else NATURAL[i]
            // a quarter tone is shown as the next natural note half-flat (E½♭), else the natural below half-sharp
            val (base, ref) = when {
                !half -> plain(semi) to semi
                nat(semi + 1) >= 0 -> natName(nat(semi + 1)) + "½♭" to semi + 1
                else -> natName(nat(semi)) + "½#" to semi
            }
            val o = if (octave) "${Math.floorDiv(ref, 12) - 1}" else ""
            return base + o + if (cents != 0) " %+d ct".format(cents) else ""
        }

        fun frequency(pitch: Float): Double = 440.0 * 2.0.pow((pitch - 69.0) / 12.0)

        /** Interval size in words-free notation: "1", "½", "1½", "¾"… (in tones). */
        fun intervalText(semitones: Float): String {
            val q = (semitones * 2).roundToInt()     // quarter tones of a tone = semitones*2/4… keep in quarters of tone
            val tones = q / 4; val rest = q % 4
            val frac = when (rest) { 1 -> "¼"; 2 -> "½"; 3 -> "¾"; else -> "" }
            return when { tones == 0 && frac.isEmpty() -> "0"; tones == 0 -> frac; else -> "$tones$frac" }
        }
    }
}

/** Notes two scales share and the notes only one of them has (as pitch classes from C, fractional). */
data class ScaleComparison(val common: List<Float>, val onlyA: List<Float>, val onlyB: List<Float>)

fun compareScales(a: MusicScale, b: MusicScale): ScaleComparison {
    fun pcs(s: MusicScale) = s.steps.map { ((s.tonic + it) % 12f + 12f) % 12f }.sorted()
    val pa = pcs(a); val pb = pcs(b)
    fun inList(x: Float, l: List<Float>) = l.any { abs(it - x) < 0.1f }
    return ScaleComparison(pa.filter { inList(it, pb) }, pa.filter { !inList(it, pb) }, pb.filter { !inList(it, pa) })
}
