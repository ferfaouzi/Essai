package com.aimusicmaster.app.synth

/**
 * Fusion of up to 4 styles into the one profile the composer plays. The first style keeps the meter, bass line and
 * lead; each other style really adds to the groove:
 *  - its percussion instruments that the first style lacks are added, their patterns placed on the first style's
 *    grid (a 6/8 bendir in a 4/4 pop beat lands on the nearest step),
 *  - its chorus hits (claps…) join the chorus,
 *  - a modern style (chords, pads) brings chords and its pad over a traditional drone,
 *  - swing is averaged, Arabic modes are kept when any style uses them.
 */
object Fusion {
    /** At most this many percussion parts are added per extra style (keeps the mix clear). */
    private const val MAX_ADDED_PER_STYLE = 2

    fun merge(ids: List<String>): StyleProfile {
        val profiles = ids.mapNotNull { STYLES[it] }.distinctBy { it.id }.take(4)
        val base = profiles.firstOrNull() ?: return STYLES.getValue("tunisian_pop")
        if (profiles.size == 1) return base
        val drums = LinkedHashMap(base.drums)
        val chorus = LinkedHashMap(base.chorusExtra)
        var harmony = base.harmony
        var pad = base.pad
        for (s in profiles.drop(1)) {
            // the most characteristic parts first: hand percussion before kit pieces
            val added = s.drums.entries.filter { it.key !in drums }.sortedBy { if (it.key in KIT) 1 else 0 }.take(MAX_ADDED_PER_STYLE)
            for ((inst, pat) in added) drums[inst] = soften(regrid(pat, s.steps, base.beats, base.steps))
            for ((inst, pat) in s.chorusExtra) if (inst !in drums && inst !in chorus) chorus[inst] = regrid(pat, s.steps, base.beats, base.steps)
            if (harmony == Harmony.DRONE && s.harmony in listOf(Harmony.CHORDS, Harmony.STABS, Harmony.SKANK, Harmony.ARP)) harmony = s.harmony
            if (pad == null) pad = s.pad
        }
        return base.copy(
            id = profiles.joinToString("+") { it.id },
            drums = drums,
            chorusExtra = chorus,
            harmony = harmony,
            pad = pad,
            arabic = profiles.any { it.arabic },
            swing = profiles.map { it.swing }.average().toFloat(),
            noteRate = maxOf(base.noteRate, profiles.drop(1).maxOf { it.noteRate }.coerceAtMost(base.noteRate + 1)),
        )
    }

    private val KIT = setOf(Inst.KICK, Inst.SNARE, Inst.HAT, Inst.CLAP)

    /**
     * Plays a one-bar pattern ([srcSteps] steps per beat) on another style's bar ([beats] x [steps]) beat by beat, so
     * the tempo stays the same: a 4-beat pop bar on a 2-beat mezoued bar gives its first two beats; a 6/8 beat of 3
     * steps on a 4-step beat puts each hit on the nearest step.
     */
    fun regrid(pat: String, srcSteps: Int, beats: Int, steps: Int): String {
        val srcBeats = (pat.length / srcSteps.coerceAtLeast(1)).coerceAtLeast(1)
        return (0 until beats).joinToString("") { b ->
            val sb = b % srcBeats
            regrid(pat.substring(sb * srcSteps, minOf(pat.length, (sb + 1) * srcSteps)), steps)
        }
    }

    /** Places a pattern on a grid of [len] steps (each hit goes to the nearest step; stronger hit wins). */
    fun regrid(pat: String, len: Int): String {
        if (pat.length == len) return pat
        val out = CharArray(len) { '.' }
        for ((i, c) in pat.withIndex()) {
            if (c == '.') continue
            val j = Math.round(i.toDouble() * len / pat.length).toInt() % len
            if (rank(c) > rank(out[j])) out[j] = c
        }
        return String(out)
    }

    private fun rank(c: Char) = when (c) { 'X' -> 3; 'x' -> 2; 'o' -> 1; else -> 0 }

    /** Added parts sit under the main groove: accents become normal hits. */
    private fun soften(pat: String) = pat.replace('X', 'x')
}
