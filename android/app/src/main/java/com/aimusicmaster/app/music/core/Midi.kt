package com.aimusicmaster.app.music.core

import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Standard MIDI File (SMF) import and export. Quarter tones are written with pitch bend (range ±2 semitones,
 * the General MIDI default): notes that need a different bend go to their own channel, so chords that mix
 * quarter tones and normal notes stay exact in any MIDI player.
 */
object Midi {
    const val PPQ = 480

    /** General MIDI program for each app instrument (approximate for the oriental ones). */
    val GM = mapOf(
        "PIANO" to 0, "ORGAN" to 19, "ACCORDION" to 21, "GUITAR" to 24, "EGUITAR" to 29, "BASS" to 33, "SYNTH_BASS" to 38,
        "SUB808" to 38, "VIOLIN" to 40, "STRINGS" to 48, "CHOIR" to 52, "SAX" to 65, "NAY" to 73, "GASBA" to 73,
        "MEZOUED" to 109, "SYNTH_LEAD" to 80, "PAD" to 89, "OUD" to 105, "QANUN" to 107, "MANDOLE" to 105, "GUMBRI" to 32,
    )

    class BadMidi(msg: String) : Exception(msg)

    // ---------------------------------------------------------------- export

    fun write(s: Sequence): ByteArray {
        val tracks = ArrayList<ByteArray>()
        // tempo / meta track
        tracks += Track().apply {
            meta(0, 0x03, s.name.toByteArray(Charsets.UTF_8))
            val us = (60_000_000 / s.bpm).roundToInt()
            meta(0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
            meta(0, 0x58, byteArrayOf(s.beatsPerBar.toByte(), 2, 24, 8))
        }.bytes()
        // channel plan: (voice, bend in quarter tones) -> channel, skipping 9 (drums)
        val plan = LinkedHashMap<Pair<Int, Int>, Int>()
        val free = (0..15).filter { it != 9 }.iterator()
        fun bendOf(p: Float): Int { val q = (p * 2).roundToInt(); return Math.floorMod(q, 2) }   // 0 or 1 quarter tone up
        for (v in listOf(0, 1)) for (n in s.notes.filter { it.voice == v }) {
            val key = v to bendOf(n.pitch)
            if (key !in plan && free.hasNext()) plan[key] = free.next()
        }
        for (v in listOf(0, 1)) {
            val notes = s.notes.filter { it.voice == v }
            if (notes.isEmpty()) continue
            val program = GM[if (v == 0) s.instrument else s.chordInstrument] ?: 0
            val t = Track()
            t.meta(0, 0x03, (if (v == 0) "Melody" else "Chords").toByteArray())
            for ((key, ch) in plan) if (key.first == v) {
                t.event(0, 0xC0 or ch, program)
                // pitch-bend range = 2 semitones (RPN 0), then the bend itself
                t.event(0, 0xB0 or ch, 101, 0); t.event(0, 0xB0 or ch, 100, 0); t.event(0, 0xB0 or ch, 6, 2); t.event(0, 0xB0 or ch, 38, 0)
                val bend = 8192 + key.second * 2048
                t.event(0, 0xE0 or ch, bend and 0x7F, bend shr 7)
            }
            class Ev(val tick: Long, val on: Boolean, val ch: Int, val key: Int, val vel: Int)
            val evs = ArrayList<Ev>()
            for (n in notes) {
                val ch = plan[v to bendOf(n.pitch)] ?: 0
                val key = Math.floorDiv((n.pitch * 2).roundToInt(), 2).coerceIn(0, 127)
                val a = (n.start * PPQ).roundToInt().toLong(); val b = maxOf(a + 1, (n.end * PPQ).roundToInt().toLong())
                val vel = (n.velocity * 127).roundToInt().coerceIn(1, 127)
                evs += Ev(a, true, ch, key, vel); evs += Ev(b, false, ch, key, 0)
            }
            evs.sortWith(compareBy({ it.tick }, { it.on }))     // note-offs first at the same tick
            var last = 0L
            for (e in evs) {
                t.event((e.tick - last).toInt(), (if (e.on) 0x90 else 0x80) or e.ch, e.key, e.vel)
                last = e.tick
            }
            tracks += t.bytes()
        }
        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray()); be32(out, 6); be16(out, 1); be16(out, tracks.size); be16(out, PPQ)
        for (t in tracks) { out.write("MTrk".toByteArray()); be32(out, t.size); out.write(t) }
        return out.toByteArray()
    }

    private class Track {
        private val b = ByteArrayOutputStream()
        fun meta(delta: Int, type: Int, data: ByteArray) { vlq(b, delta); b.write(0xFF); b.write(type); vlq(b, data.size); b.write(data) }
        fun event(delta: Int, status: Int, vararg data: Int) { vlq(b, delta); b.write(status); for (d in data) b.write(d and 0x7F) }
        fun bytes(): ByteArray { vlq(b, 0); b.write(0xFF); b.write(0x2F); b.write(0); return b.toByteArray() }
    }

    private fun be32(o: ByteArrayOutputStream, v: Int) { for (s in intArrayOf(24, 16, 8, 0)) o.write((v shr s) and 0xFF) }
    private fun be16(o: ByteArrayOutputStream, v: Int) { o.write((v shr 8) and 0xFF); o.write(v and 0xFF) }
    private fun vlq(o: ByteArrayOutputStream, value: Int) {
        var v = value.coerceAtLeast(0)
        val stack = ArrayList<Int>(); stack += v and 0x7F; v = v shr 7
        while (v > 0) { stack += (v and 0x7F) or 0x80; v = v shr 7 }
        for (i in stack.indices.reversed()) o.write(stack[i])
    }

    // ---------------------------------------------------------------- import

    /**
     * Reads a MIDI file into a sequence in [scale]. Drums (channel 10) are skipped; tracks or channels named
     * "Chords"/"Accords" or with 3+ simultaneous notes go to the chord voice only when the file came from the app
     * (track name "Chords"); everything else is melody. Pitch bends become fractional pitches.
     */
    fun read(bytes: ByteArray, name: String, scale: MusicScale): Sequence {
        val r = Reader(bytes)
        if (r.str(4) != "MThd") throw BadMidi("not_midi")
        val hl = r.u32(); r.u16(); val ntr = r.u16(); val div = r.u16(); r.skip(hl - 6)
        if (div and 0x8000 != 0) throw BadMidi("smpte")
        val ppq = div.coerceAtLeast(1)
        var tempoUs = 500_000; var tempoSet = false; var beatsPerBar = 4
        val notes = ArrayList<MNote>()
        var program0: Int? = null
        repeat(ntr) {
            if (r.left() < 8) return@repeat
            val id = r.str(4); val len = r.u32()
            val end = r.pos + len
            if (id != "MTrk") { r.pos = end; return@repeat }
            var tick = 0L; var running = 0; var chordTrack = false
            val bend = IntArray(16) { 8192 }; val bendRange = FloatArray(16) { 2f }
            val rpn = IntArray(16) { 0x3FFF }
            val open = HashMap<Int, Triple<Long, Float, Int>>()   // ch*128+key -> (tick, pitch, vel)
            while (r.pos < end) {
                tick += r.vlq()
                var st = r.u8()
                if (st < 0x80) { r.pos--; st = running } else if (st < 0xF0) running = st
                when {
                    st == 0xFF -> {
                        val type = r.u8(); val l = r.vlq(); val data = r.bytes(l)
                        if (type == 0x51 && l == 3 && !tempoSet) { tempoUs = ((data[0].toInt() and 255) shl 16) or ((data[1].toInt() and 255) shl 8) or (data[2].toInt() and 255); tempoSet = true }
                        if (type == 0x58 && l >= 1) beatsPerBar = (data[0].toInt() and 255).coerceIn(1, 16)
                        if (type == 0x03) { val n = String(data, Charsets.UTF_8).lowercase(); chordTrack = n == "chords" || n == "accords" }
                    }
                    st == 0xF0 || st == 0xF7 -> r.skip(r.vlq())
                    else -> {
                        val ch = st and 0x0F
                        when (st and 0xF0) {
                            0x80, 0x90 -> {
                                val key = r.u8(); val vel = r.u8()
                                val k = ch * 128 + key
                                if ((st and 0xF0) == 0x90 && vel > 0) {
                                    val p = key + (bend[ch] - 8192) / 8192f * bendRange[ch]
                                    open[k] = Triple(tick, p, vel)
                                } else open.remove(k)?.let { (t0, p, v) ->
                                    if (ch != 9) notes += MNote(start = t0.toFloat() / ppq, length = maxOf(1f / 32, (tick - t0).toFloat() / ppq),
                                        pitch = (p * 100).roundToInt() / 100f, velocity = v / 127f, voice = if (chordTrack) 1 else 0)
                                }
                            }
                            0xA0 -> r.skip(2)
                            0xB0 -> {
                                val c = r.u8(); val v = r.u8()
                                when (c) {
                                    101 -> rpn[ch] = (rpn[ch] and 0x7F) or (v shl 7)
                                    100 -> rpn[ch] = (rpn[ch] and 0x3F80) or v
                                    6 -> if (rpn[ch] == 0) bendRange[ch] = v.toFloat().coerceIn(0f, 24f)
                                }
                            }
                            0xC0 -> { val p = r.u8(); if (program0 == null && ch != 9) program0 = p }
                            0xD0 -> r.skip(1)
                            0xE0 -> { val lo = r.u8(); val hi = r.u8(); bend[ch] = (hi shl 7) or lo }
                            else -> throw BadMidi("bad_event")
                        }
                    }
                }
            }
            r.pos = end
        }
        if (notes.isEmpty()) throw BadMidi("no_notes")
        val bpm = (60_000_000f / tempoUs).coerceIn(30f, 300f)
        val beats = notes.maxOf { it.end }
        val bars = Math.ceil((beats / beatsPerBar).toDouble()).toInt().coerceIn(1, 256)
        val inst = program0?.let { p -> GM.entries.minByOrNull { kotlin.math.abs(it.value - p) }?.key } ?: "PIANO"
        return Sequence(id = UUID.randomUUID().toString().take(12), name = name, bpm = (bpm * 10).roundToInt() / 10f,
            beatsPerBar = beatsPerBar, bars = bars, instrument = inst, scale = scale, notes = notes.sortedBy { it.start })
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun left() = b.size - pos
        fun u8(): Int { if (pos >= b.size) throw BadMidi("truncated"); return b[pos++].toInt() and 255 }
        fun u16() = (u8() shl 8) or u8()
        fun u32() = (u16() shl 16) or u16()
        fun str(n: Int) = String(bytes(n), Charsets.ISO_8859_1)
        fun bytes(n: Int): ByteArray { if (n < 0 || pos + n > b.size) throw BadMidi("truncated"); return b.copyOfRange(pos, pos + n).also { pos += n } }
        fun skip(n: Int) { if (n < 0 || pos + n > b.size) throw BadMidi("truncated"); pos += n }
        fun vlq(): Int { var v = 0; repeat(4) { val c = u8(); v = (v shl 7) or (c and 0x7F); if (c < 0x80) return v }; throw BadMidi("bad_vlq") }
    }
}
