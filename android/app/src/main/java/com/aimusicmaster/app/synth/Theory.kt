package com.aimusicmaster.app.synth

/** Scales in cents above the tonic. Arabic maqamat use real quarter tones (150, 350, 1050 cents...). */
enum class Scale(val cents: IntArray, val minorFeel: Boolean) {
    MAJOR(intArrayOf(0, 200, 400, 500, 700, 900, 1100), false),
    MINOR(intArrayOf(0, 200, 300, 500, 700, 800, 1000), true),
    HARMONIC_MINOR(intArrayOf(0, 200, 300, 500, 700, 800, 1100), true),
    RAST(intArrayOf(0, 200, 350, 500, 700, 900, 1050), false),
    BAYATI(intArrayOf(0, 150, 300, 500, 700, 800, 1000), true),
    HIJAZ(intArrayOf(0, 100, 400, 500, 700, 800, 1000), true),
    SABA(intArrayOf(0, 150, 300, 400, 700, 800, 1000), true),
    KURD(intArrayOf(0, 100, 300, 500, 700, 800, 1000), true),
    NAHAWAND(intArrayOf(0, 200, 300, 500, 700, 800, 1100), true),
    MINOR_PENTA(intArrayOf(0, 300, 500, 700, 1000), true),
    BLUES(intArrayOf(0, 300, 500, 600, 700, 1000), true);

    val size get() = cents.size

    /** Pitch (fractional MIDI) of a scale degree, degrees may be negative or above one octave. */
    fun pitch(tonic: Int, degree: Int): Float {
        val oct = Math.floorDiv(degree, size)
        val d = Math.floorMod(degree, size)
        return tonic + oct * 12 + cents[d] / 100f
    }
}

data class Tonality(val tonicPc: Int, val scale: Scale)

private val NOTE_PC = mapOf("C" to 0, "C#" to 1, "Db" to 1, "D" to 2, "Eb" to 3, "D#" to 3, "E" to 4, "F" to 5, "F#" to 6,
    "Gb" to 6, "G" to 7, "Ab" to 8, "G#" to 8, "A" to 9, "Bb" to 10, "A#" to 10, "B" to 11)

/** Parses the studio's key setting ("A minor", "Maqam Hijaz", "auto") with sensible defaults per style and mood. */
fun resolveTonality(key: String, style: StyleProfile, mood: String, rnd: kotlin.random.Random): Tonality {
    val k = key.trim()
    if (k.startsWith("Maqam", ignoreCase = true)) {
        val name = k.removePrefix("Maqam").trim().uppercase()
        val scale = Scale.entries.firstOrNull { it.name == name } ?: Scale.BAYATI
        return Tonality(if (scale == Scale.RAST || scale == Scale.NAHAWAND) 0 else 2, scale)
    }
    val parts = k.split(" ")
    if (parts.size == 2 && NOTE_PC.containsKey(parts[0])) {
        val minor = parts[1].equals("minor", true)
        val scale = when {
            !minor -> Scale.MAJOR
            style.arabic -> Scale.HARMONIC_MINOR
            else -> Scale.MINOR
        }
        return Tonality(NOTE_PC.getValue(parts[0]), scale)
    }
    // auto: the style's usual modes, darker ones for sad moods
    val sad = mood in setOf("sad", "melancholic", "nostalgic", "dark", "romantic")
    val happy = mood in setOf("happy", "festive", "playful", "hopeful")
    val choices = when {
        sad -> style.sadScales
        happy -> style.happyScales
        else -> style.sadScales + style.happyScales
    }
    val scale = choices[rnd.nextInt(choices.size)]
    val tonic = if (style.arabic) listOf(2, 7, 9, 0)[rnd.nextInt(4)] else rnd.nextInt(12)
    return Tonality(tonic, scale)
}
