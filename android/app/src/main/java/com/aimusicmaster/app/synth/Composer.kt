package com.aimusicmaster.app.synth

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

data class SectionSpec(val name: String, val kind: String, val durationMs: Int, val lines: Int = 0)

data class SongSpec(
    val sections: List<SectionSpec>,
    val styles: List<String>,
    val instruments: List<String> = emptyList(),
    val bpm: Int,
    val key: String = "auto",
    val mood: String = "",
    val intensity: Int = 60,
    val seed: Int = 1,
    /** false = rhythm track: percussion, bass and light harmony, no lead melody. */
    val melody: Boolean = true,
)

data class NoteEvent(val start: Int, val inst: Inst, val pitch: Float, val dur: Float, val vel: Float, val pan: Float)

data class Composition(
    val events: List<NoteEvent>,
    val totalSamples: Int,
    val bpm: Int,
    val tonality: Tonality,
    val style: StyleProfile,
    val roles: Map<String, Inst>,
    val fadeOutSec: Float,
    /** Start sample of each section of [SongSpec.sections], plus the end of the last one. */
    val sectionBounds: List<Int> = emptyList(),
    /** Length of one bar in samples (lines of lyrics are placed on bar lines). */
    val barSamples: Int = 0,
)

/** One melodic note inside a phrase: offset and length in grid steps, scale degree. */
private data class MNote(val step: Int, val len: Int, val degree: Int)

/**
 * Algorithmic composer: turns the song structure (sections from the lyrics), style, tempo, key/maqam, mood and
 * instrument choices into note events. Deterministic for a given seed; a new seed gives a new version of the song.
 */
class Composer(private val spec: SongSpec) {
    private val rnd = Random(spec.seed)
    // several styles: one fused profile (drums, chorus hits, harmony and pad of every style; see Fusion)
    private val style: StyleProfile = Fusion.merge(spec.styles.filter { it in STYLES })
    private val secondary = spec.styles.drop(1).mapNotNull { STYLES[it] }
    private val tonality = resolveTonality(spec.key, style, spec.mood, rnd)
    private val scale = tonality.scale
    private val harmonyScale = if (scale == Scale.MINOR_PENTA || scale == Scale.BLUES) Scale.MINOR else scale
    private val beatSec = 60f / spec.bpm.coerceIn(50, 220)
    private val stepSec = beatSec / style.steps
    private val barSteps = style.stepsPerBar
    private val leadTonic: Int = 60 + Math.floorMod(tonality.tonicPc - 60, 12).let { if (it > 7) it - 12 else it }
    private val bassTonic = leadTonic - 24
    private val energyScale = 0.55f + spec.intensity.coerceIn(0, 100) / 100f * 0.55f
    private val events = ArrayList<NoteEvent>(8000)

    private val userInsts = spec.instruments.mapNotNull { CATALOG_INSTRUMENTS[it] }
    private val userLeads = userInsts.filter { it in LEAD_CAPABLE }
    val lead: Inst = userLeads.getOrNull(0) ?: style.lead
    val answer: Inst? = (userLeads.getOrNull(1) ?: secondary.firstOrNull()?.lead?.takeIf { it != lead } ?: style.answer)
        .takeIf { !it.isDrum && it != lead } ?: style.solo.takeIf { it != lead && !it.isDrum }
    val solo: Inst = userLeads.getOrNull(2) ?: secondary.firstOrNull()?.solo ?: style.solo.takeIf { !it.isDrum } ?: lead
    val bassInst: Inst = userInsts.firstOrNull { it == Inst.GUMBRI || it == Inst.SUB808 || it == Inst.SYNTH_BASS } ?: style.bassInst
    val pad: Inst? = userInsts.firstOrNull { it == Inst.STRINGS || it == Inst.CHOIR } ?: style.pad

    private fun t(stepIndex: Double): Int = (stepIndex * stepSec * SR).roundToInt()

    fun compose(): Composition {
        var bar = 0
        val n = spec.sections.size
        val bounds = ArrayList<Int>(n + 1)
        for ((i, sec) in spec.sections.withIndex()) {
            bounds += t((bar * barSteps).toDouble())
            val bars = barsFor(sec)
            composeSection(sec, bar, bars, i == 0, i == n - 1)
            bar += bars
        }
        bounds += t((bar * barSteps).toDouble())
        val total = t((bar * barSteps).toDouble()) + (2.5f * SR).toInt()
        events.sortBy { it.start }
        val lastKind = spec.sections.lastOrNull()?.kind
        return Composition(events, total, spec.bpm, tonality, style,
            listOfNotNull("lead" to lead, answer?.let { "answer" to it }, "solo" to solo, "bass" to bassInst, pad?.let { "pad" to it }).toMap(),
            fadeOutSec = if (lastKind == "outro") 4f else 2f, sectionBounds = bounds, barSamples = t(barSteps.toDouble()))
    }

    private fun barsFor(sec: SectionSpec): Int {
        val barSec = barSteps * stepSec
        var bars = (sec.durationMs / 1000f / barSec).roundToInt().coerceAtLeast(1)
        if (bars > 2 && bars % 2 == 1) bars += 1
        return bars
    }

    private fun energy(kind: String): Float = energyScale * when (kind) {
        "intro" -> 0.5f; "verse" -> 0.72f; "pre-chorus" -> 0.82f; "chorus", "hook" -> 1f; "bridge" -> 0.66f
        "break", "solo" -> 0.88f; "outro" -> 0.55f; else -> 0.75f
    }

    private fun progression(kind: String): IntArray {
        val arabic = style.arabic && style.harmony == Harmony.DRONE
        val options: List<IntArray> = when {
            style.id.substringBefore('+') == "blues" -> listOf(intArrayOf(0, 0, 0, 0, 3, 3, 0, 0, 4, 3, 0, 4))
            arabic -> if (kind == "chorus") listOf(intArrayOf(0, 6, 0, 0), intArrayOf(0, 3, 6, 0)) else listOf(intArrayOf(0, 0, 0, 0), intArrayOf(0, 0, 3, 0), intArrayOf(0, 6, 0, 0))
            harmonyScale.minorFeel -> if (kind == "chorus") listOf(intArrayOf(5, 6, 0, 0), intArrayOf(0, 5, 2, 6)) else listOf(intArrayOf(0, 5, 2, 6), intArrayOf(0, 3, 6, 2), intArrayOf(0, 0, 5, 6))
            else -> if (kind == "chorus") listOf(intArrayOf(0, 4, 5, 3), intArrayOf(3, 4, 0, 0)) else listOf(intArrayOf(0, 4, 5, 3), intArrayOf(0, 3, 4, 0), intArrayOf(5, 3, 0, 4))
        }
        return options[Math.floorMod((spec.seed + kind.hashCode()), options.size)]
    }

    private fun composeSection(sec: SectionSpec, bar0: Int, bars: Int, first: Boolean, last: Boolean) {
        val kind = sec.kind
        val e = energy(kind)
        val prog = progression(kind)
        val startStep = bar0 * barSteps
        // ---------------- percussion ----------------
        for (b in 0 until bars) {
            val introQuiet = kind == "intro" && (b < bars / 2 || style.arabic && b < bars - 1)
            val outroQuiet = kind == "outro" && b >= bars / 2 + 1
            if (introQuiet || outroQuiet) continue
            val lanes = HashMap(style.drums)
            if (kind == "chorus" || kind == "hook" || kind == "break") lanes.putAll(style.chorusExtra)
            addUserPercussion(lanes)
            val isFillBar = b == bars - 1 && !last && style.fill != null && bars >= 2
            for ((inst, pattern) in lanes) {
                for (s in pattern.indices) {
                    if (isFillBar && s >= barSteps - style.steps) continue
                    val v = when (pattern[s]) { 'X' -> 1f; 'x' -> 0.72f; 'o' -> 0.42f; else -> continue }
                    if (v < 0.5f && e < 0.55f) continue
                    if (kind == "bridge" && inst == Inst.KICK && s % (style.steps * 2) != 0) continue
                    drum(inst, startStep + b * barSteps + s, v * (0.55f + 0.45f * e))
                }
            }
            if (isFillBar) {
                val f = style.fill!!
                for (k in 0 until style.steps * 2) {
                    val s = barSteps - style.steps + k / 2.0
                    drum(f, startStep + b * barSteps, (0.45f + 0.5f * k / (style.steps * 2)) * (0.6f + 0.4f * e), s)
                }
            }
        }
        // ---------------- bass ----------------
        val bassActive = !(kind == "intro" && bars > 1) || style.harmony == Harmony.NONE
        if (bassActive) for (b in 0 until bars) {
            val deg = prog[b % prog.size]
            val hits = style.bass.indices.filter { style.bass[it] != '.' }
            for ((hi, s) in hits.withIndex()) {
                val next = hits.getOrNull(hi + 1) ?: barSteps
                val d = when (style.bass[s]) { 'F' -> deg + 4; 'O' -> deg + harmonyScale.size; else -> deg }
                val pitch = harmonyScale.pitch(bassTonic, d).let { if (it < bassTonic - 5) it + 12 else it }
                val len = ((next - s) * stepSec * 0.92f).coerceAtMost(beatSec * 2)
                note(bassInst, pitch, startStep + b * barSteps + s, len, 0.85f * (0.7f + 0.3f * e), 0f)
            }
        }
        // ---------------- harmony ----------------
        harmony(kind, startStep, bars, prog, e)
        // ---------------- melody ----------------
        if (spec.melody) melody(sec, startStep, bars, e, first)
    }

    private fun addUserPercussion(lanes: MutableMap<Inst, String>) {
        val is44 = style.beats == 4 && style.steps == 4
        if (Inst.TEK in userInsts && Inst.TEK !in lanes) {
            lanes[Inst.DOUM] = lanes[Inst.DOUM] ?: if (is44) "X.......X......." else "X".padEnd(barSteps, '.')
            lanes[Inst.TEK] = if (is44) "..x...x.....x..." else ".".repeat(barSteps / 2) + "x".padEnd(barSteps / 2, '.')
        }
        if (Inst.BENDIR in userInsts && Inst.BENDIR !in lanes) lanes[Inst.BENDIR] = "X".padEnd(barSteps / 2, '.').repeat(2)
        if (Inst.CLAP in userInsts && Inst.CLAP !in lanes) lanes[Inst.CLAP] = ".".repeat(barSteps).replaceRange(barSteps / 2, barSteps / 2 + 1, "X")
        if (Inst.KICK in userInsts && Inst.KICK !in lanes) {
            lanes[Inst.KICK] = if (is44) "X.......X.X....." else "X".padEnd(barSteps, '.')
            lanes[Inst.SNARE] = if (is44) "....X.......X..." else ".".repeat(barSteps / 2) + "X".padEnd(barSteps / 2, '.')
        }
    }

    private fun drum(inst: Inst, step: Int, vel: Float, exactStep: Double? = null) {
        var st = exactStep?.let { step + it } ?: step.toDouble()
        val inBeat = Math.floorMod(step, style.steps)
        if (exactStep == null && style.swing > 0f && style.steps == 4 && inBeat == 2) st += style.swing * 2
        var start = t(st)
        var v = vel
        if (style.humanize) {
            start += ((rnd.nextFloat() - 0.5f) * 0.008f * SR).toInt()
            v *= 0.9f + rnd.nextFloat() * 0.2f
        }
        events += NoteEvent(start.coerceAtLeast(0), inst, 0f, 0.1f, v.coerceIn(0f, 1.2f), DRUM_PAN[inst] ?: 0f)
    }

    private fun note(inst: Inst, pitch: Float, step: Int, durSec: Float, vel: Float, pan: Float, offsetSec: Float = 0f) {
        var start = t(step.toDouble()) + (offsetSec * SR).toInt()
        if (style.humanize) start += ((rnd.nextFloat() - 0.5f) * 0.01f * SR).toInt()
        events += NoteEvent(start.coerceAtLeast(0), inst, pitch, durSec.coerceAtLeast(0.03f), vel, pan)
    }

    private fun chordPitches(deg: Int, base: Int): List<Float> =
        listOf(deg, deg + 2, deg + 4).map { harmonyScale.pitch(base, it) }

    private fun harmony(kind: String, startStep: Int, bars: Int, prog: IntArray, e: Float) {
        val p = pad ?: return
        val padBase = leadTonic - 12
        val v = 0.5f * (0.6f + 0.4f * e)
        when (style.harmony) {
            Harmony.DRONE -> {
                var b = 0
                while (b < bars) {
                    val len = minOf(2, bars - b)
                    val dur = len * barSteps * stepSec
                    note(p, harmonyScale.pitch(padBase, 0), startStep + b * barSteps, dur * 0.98f, v * 0.8f, -0.25f)
                    note(p, harmonyScale.pitch(padBase, 4), startStep + b * barSteps, dur * 0.98f, v * 0.6f, 0.25f)
                    b += len
                }
            }
            Harmony.CHORDS -> for (b in 0 until bars) {
                val dur = barSteps * stepSec * 0.98f
                chordPitches(prog[b % prog.size], padBase).forEachIndexed { i, pc ->
                    note(p, pc, startStep + b * barSteps, dur, v * 0.7f, (i - 1) * 0.3f)
                }
            }
            Harmony.STABS -> for (b in 0 until bars) {
                for (s in 0 until barSteps) {
                    if (Math.floorMod(s, style.steps) != style.steps / 2 || (s / style.steps) % 2 == 0) continue
                    chordPitches(prog[b % prog.size], padBase).forEach {
                        note(p, it, startStep + b * barSteps + s, stepSec * 1.5f, v * 0.8f, 0.1f)
                    }
                }
            }
            Harmony.SKANK -> for (b in 0 until bars) {
                for (beat in 0 until style.beats) {
                    val s = beat * style.steps + style.steps / 2
                    chordPitches(prog[b % prog.size], padBase).forEach {
                        note(p, it, startStep + b * barSteps + s, stepSec * 0.9f, v * 0.75f, 0.2f)
                    }
                }
            }
            Harmony.ARP -> for (b in 0 until bars) {
                val tones = chordPitches(prog[b % prog.size], padBase).let { it + it.map { x -> x + 12 } }
                for (s in 0 until barSteps) {
                    note(p, tones[s % tones.size], startStep + b * barSteps + s, stepSec * 0.8f, v * 0.5f, if (s % 2 == 0) -0.3f else 0.3f)
                }
                note(Inst.PAD, chordPitches(prog[b % prog.size], padBase - 12).first(), startStep + b * barSteps, barSteps * stepSec, v * 0.5f, 0f)
            }
            Harmony.NONE -> {}
        }
    }

    // ---------------- melody generation ----------------

    private val motifCache = HashMap<String, List<MNote>>()

    private fun unit(): Int = when (style.noteRate) { 1 -> style.steps; 2 -> maxOf(1, style.steps / 2); else -> 1 }

    private fun phraseBars(): Int = if (barSteps * stepSec < 2.4f) 2 else 1

    private fun motif(key: String, center: Int, range: Int): List<MNote> = motifCache.getOrPut(key) {
        val r = Random(spec.seed * 31 + key.hashCode())
        val u = unit()
        val total = phraseBars() * barSteps
        val notes = ArrayList<MNote>()
        var step = if (r.nextFloat() < 0.3f) u else 0
        var deg = center + r.nextInt(-1, 2)
        val end = total - (if (r.nextBoolean()) u else 0)  // breathing space at the end of the phrase
        while (step < end) {
            val remaining = end - step
            var len = when (val x = r.nextFloat()) {
                in 0f..0.42f -> u
                in 0.42f..0.77f -> 2 * u
                in 0.77f..0.88f -> 3 * u
                else -> 4 * u
            }.coerceAtMost(remaining)
            val lastNote = step + len >= end || remaining <= 2 * u
            if (lastNote) len = remaining
            notes += MNote(step, len, deg)
            step += len
            // contour: rise in the first half, fall back to a stable degree at the end
            val progress = step.toFloat() / end
            val bias = if (progress < 0.5f) 0.25f else -0.3f
            val x = r.nextFloat() + bias * 0.4f
            val move = when {
                x < 0.18f -> -2; x < 0.5f -> -1; x < 0.6f -> 0; x < 0.88f -> 1; x < 0.96f -> 2; else -> if (r.nextBoolean()) 3 else -3
            }
            deg = (deg + move).coerceIn(center - range, center + range)
        }
        // cadence: last note on a stable degree near the end pitch
        if (notes.isNotEmpty()) {
            val lastN = notes.last()
            val stable = listOf(0, 2, 4, scale.size, scale.size + 2).minBy { abs(it - lastN.degree) }
            notes[notes.lastIndex] = lastN.copy(degree = stable)
        }
        notes
    }

    private fun variation(m: List<MNote>, which: Int): List<MNote> = when (which % 4) {
        1 -> m.mapIndexed { i, n -> if (i >= m.size - 2) n.copy(degree = if (i == m.size - 1) 0 else n.degree - 1) else n }
        3 -> m.mapIndexed { i, n -> if (i == m.size - 1) n.copy(degree = scale.size) else if (i == m.size - 2) n.copy(degree = n.degree + 1) else n }
        else -> m
    }

    private fun playPhrase(inst: Inst, notes: List<MNote>, atStep: Int, vel: Float, pan: Float, transpose: Int = 0, ornament: Boolean = style.arabic) {
        for (n in notes) {
            val pitch = scale.pitch(leadTonic, n.degree) + transpose
            val dur = n.len * stepSec * (if (inst in PLUCKED) 1.4f else 0.95f)
            if (ornament && n.len >= 2 * unit() && rnd.nextFloat() < 0.3f) {
                note(inst, scale.pitch(leadTonic, n.degree + 1) + transpose, atStep + n.step, 0.07f, vel * 0.8f, pan, -0.07f)
            }
            note(inst, pitch, atStep + n.step, dur, vel * (0.9f + rnd.nextFloat() * 0.15f), pan)
            // plucked leads (oud, qanun, mandole) repeat long notes like a tremolo
            if (inst in PLUCKED && n.len >= 3 * unit()) {
                var s = unit()
                while (s < n.len) { note(inst, pitch, atStep + n.step + s, unit() * stepSec * 1.2f, vel * 0.7f, pan); s += unit() }
            }
        }
    }

    private fun melody(sec: SectionSpec, startStep: Int, bars: Int, e: Float, first: Boolean) {
        val pb = phraseBars()
        val phraseSteps = pb * barSteps
        val slots = maxOf(1, bars / pb)
        val vel = 0.75f * (0.7f + 0.3f * e)
        when (sec.kind) {
            "intro" -> {
                // taqsim-like free solo for Arabic styles, chorus motif preview otherwise
                val inst = if (style.arabic) solo else answer ?: lead
                if (style.arabic) taqsim(inst, startStep, bars * barSteps, vel)
                else for (k in 0 until slots) playPhrase(inst, variation(motif("chorus", 4, 4), k), startStep + k * phraseSteps, vel * 0.8f, -0.2f)
            }
            "verse", "pre-chorus", "hook", "chorus", "bridge" -> {
                val (center, range) = when (sec.kind) {
                    "chorus", "hook" -> 5 to 4; "pre-chorus" -> 4 to 3; "bridge" -> 3 to 4; else -> 2 to 3
                }
                val m = motif(sec.kind.replace("hook", "chorus"), center, range)
                val big = sec.kind == "chorus" || sec.kind == "hook"
                for (k in 0 until slots) {
                    val at = startStep + k * phraseSteps
                    val v = variation(m, k)
                    if (big || answer == null || k % 2 == 0) {
                        playPhrase(lead, v, at, vel, 0f)
                        if (big && answer != null) playPhrase(answer, v, at, vel * 0.45f, 0.35f, -12, ornament = false)
                    } else {
                        // call and response: the second instrument answers the singer's line
                        playPhrase(answer, v, at, vel * 0.85f, 0.35f)
                    }
                }
            }
            "break", "solo" -> {
                val m = motif("chorus", 5, 4)
                for (k in 0 until slots) {
                    val busy = m.flatMap { n ->
                        if (n.len >= 2 * unit()) listOf(n.copy(len = n.len / 2), MNote(n.step + n.len / 2, n.len - n.len / 2, n.degree + if (k % 2 == 0) 1 else -1)) else listOf(n)
                    }
                    playPhrase(solo, busy, startStep + k * phraseSteps, vel, -0.1f)
                }
            }
            "outro" -> {
                val m = motif("chorus", 5, 4)
                playPhrase(lead, variation(m, 1), startStep, vel * 0.85f, 0f)
                val endStep = startStep + bars * barSteps
                note(lead, scale.pitch(leadTonic, 0), maxOf(startStep + phraseSteps, endStep - barSteps), barSteps * stepSec * 1.5f, vel * 0.7f, 0f)
            }
            else -> {
                val m = motif("verse", 2, 3)
                for (k in 0 until slots) playPhrase(lead, variation(m, k), startStep + k * phraseSteps, vel, 0f)
            }
        }
    }

    private fun taqsim(inst: Inst, startStep: Int, steps: Int, vel: Float) {
        val r = Random(spec.seed + 99)
        var s = 0
        var deg = 4
        val u = style.steps
        while (s < steps - u) {
            val len = (u * listOf(1, 1, 2, 2, 3, 4)[r.nextInt(6)]).coerceAtMost(steps - s)
            note(inst, scale.pitch(leadTonic, deg), startStep + s, len * stepSec * 0.95f, vel * (0.75f + r.nextFloat() * 0.2f), -0.15f)
            if (len >= 2 * u && r.nextFloat() < 0.5f) note(inst, scale.pitch(leadTonic, deg + 1), startStep + s, 0.08f, vel * 0.6f, -0.15f, -0.08f)
            s += len
            deg = (deg + listOf(-2, -1, -1, 1, 1, 2)[r.nextInt(6)]).coerceIn(-1, 7)
            if (steps - s <= 2 * u) deg = 0
        }
    }

    companion object {
        val PLUCKED = setOf(Inst.OUD, Inst.QANUN, Inst.MANDOLE, Inst.GUITAR, Inst.GUMBRI)
        val DRUM_PAN = mapOf(Inst.TEK to 0.25f, Inst.KA to -0.2f, Inst.BENDIR to -0.1f, Inst.CLAP to 0.15f, Inst.HAT to 0.3f,
            Inst.OPENHAT to 0.3f, Inst.SHAKER to -0.3f, Inst.RIQ to 0.35f, Inst.TOM to -0.15f, Inst.CRASH to 0.25f)
    }
}
