package com.aimusicmaster.app.remix.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * A small SoundFont 2 player (pure Kotlin): presets, instrument zones, looped 16-bit samples, the volume envelope,
 * the modulation envelope on a resonant low-pass filter, attenuation, tuning and pan. The sample data stays in the
 * memory-mapped file (no 32 MB copy on the Java heap).
 */
class SoundFont(file: File) {
    private val samples: ShortBuffer
    private val sampleHeaders = ArrayList<SampleHeader>()
    private val presets = HashMap<Int, List<Region>>()        // bank shl 8 or program
    val presetNames = HashMap<Int, String>()

    class SampleHeader(val name: String, val start: Int, val end: Int, val loopStart: Int, val loopEnd: Int,
                       val rate: Int, val rootKey: Int, val correction: Int)

    /** One playable zone: a sample with every generator already combined (instrument + preset levels). */
    class Region(val sample: SampleHeader, val gen: IntArray, val keyLo: Int, val keyHi: Int, val velLo: Int, val velHi: Int)

    init {
        val raf = RandomAccessFile(file, "r")
        val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
        raf.close()
        fun id(at: Int) = String(ByteArray(4) { map.get(at + it) }, Charsets.US_ASCII)
        if (id(0) != "RIFF" || id(8) != "sfbk") throw IOException("not a SoundFont")
        val chunks = HashMap<String, Pair<Int, Int>>()
        var smpl: Pair<Int, Int>? = null
        var p = 12
        while (p + 8 <= map.limit()) {
            val cid = id(p); val size = map.getInt(p + 4)
            if (cid == "LIST") {
                var q = p + 12
                val end = p + 8 + size
                while (q + 8 <= end) {
                    val sid = id(q); val ssize = map.getInt(q + 4)
                    if (sid == "smpl") smpl = (q + 8) to ssize else chunks[sid] = (q + 8) to ssize
                    q += 8 + ssize + (ssize and 1)
                }
            }
            p += 8 + size + (size and 1)
        }
        val (sOff, sLen) = smpl ?: throw IOException("no sample data")
        samples = (map.duplicate().position(sOff).limit(sOff + sLen) as ByteBuffer).slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

        fun records(name: String, size: Int): List<Int> {
            val (o, l) = chunks[name] ?: throw IOException("missing $name")
            return (0 until l / size).map { o + it * size }
        }
        fun str(at: Int) = String(ByteArray(20) { map.get(at + it) }, Charsets.ISO_8859_1).substringBefore('\u0000').trim()
        for (r in records("shdr", 46)) {
            sampleHeaders += SampleHeader(str(r), map.getInt(r + 20), map.getInt(r + 24), map.getInt(r + 28), map.getInt(r + 32),
                map.getInt(r + 36), map.get(r + 40).toInt() and 0xff, map.get(r + 41).toInt())
        }
        class Gen(val oper: Int, val amount: Short)
        fun gens(name: String) = records(name, 4).map { Gen(map.getShort(it).toInt() and 0xffff, map.getShort(it + 2)) }
        fun bags(name: String) = records(name, 4).map { map.getShort(it).toInt() and 0xffff }
        val igen = gens("igen"); val ibag = bags("ibag"); val pgen = gens("pgen"); val pbag = bags("pbag")
        val inst = records("inst", 22).map { str(it) to (map.getShort(it + 20).toInt() and 0xffff) }
        val phdr = records("phdr", 38).map { r ->
            Triple(str(r), (map.getShort(r + 22).toInt() and 0xffff) shl 8 or (map.getShort(r + 20).toInt() and 0xffff),
                map.getShort(r + 24).toInt() and 0xffff)
        }

        fun zoneGens(gl: List<Gen>, from: Int, to: Int): List<Gen> = (from until to).map { gl[it] }

        // instrument zones -> regions (absolute generators), cached per instrument
        val instRegions = HashMap<Int, List<Pair<IntArray, IntArray>>>() // (gens, ranges[klo,khi,vlo,vhi])
        fun instrument(i: Int): List<Pair<IntArray, IntArray>> = instRegions.getOrPut(i) {
            val out = ArrayList<Pair<IntArray, IntArray>>()
            val first = inst[i].second; val last = inst[i + 1].second
            var global: IntArray? = null; var globalRange: IntArray? = null
            for (b in first until last) {
                val g = defaults(); val range = intArrayOf(0, 127, 0, 127)
                global?.copyInto(g); globalRange?.copyInto(range)
                var sample = -1
                for (gen in zoneGens(igen, ibag[b], ibag[b + 1])) {
                    when (gen.oper) {
                        GEN_KEYRANGE -> { range[0] = gen.amount.toInt() and 0xff; range[1] = (gen.amount.toInt() shr 8) and 0xff }
                        GEN_VELRANGE -> { range[2] = gen.amount.toInt() and 0xff; range[3] = (gen.amount.toInt() shr 8) and 0xff }
                        GEN_SAMPLEID -> sample = gen.amount.toInt() and 0xffff
                        else -> if (gen.oper < N_GEN) g[gen.oper] = gen.amount.toInt()
                    }
                }
                if (sample < 0) { if (b == first) { global = g; globalRange = range }; continue }
                g[GEN_SAMPLEID] = sample
                out += g to range
            }
            out
        }

        for (h in 0 until phdr.size - 1) {
            val (name, key, bagStart) = phdr[h]
            val bagEnd = phdr[h + 1].third
            presetNames[key] = name
            val regions = ArrayList<Region>()
            var global = IntArray(N_GEN); var globalRange = intArrayOf(0, 127, 0, 127)
            for (b in bagStart until bagEnd) {
                val add = global.copyOf(); val range = globalRange.copyOf()
                var instrumentIdx = -1
                for (gen in zoneGens(pgen, pbag[b], pbag[b + 1])) {
                    when (gen.oper) {
                        GEN_KEYRANGE -> { range[0] = gen.amount.toInt() and 0xff; range[1] = (gen.amount.toInt() shr 8) and 0xff }
                        GEN_VELRANGE -> { range[2] = gen.amount.toInt() and 0xff; range[3] = (gen.amount.toInt() shr 8) and 0xff }
                        GEN_INSTRUMENT -> instrumentIdx = gen.amount.toInt() and 0xffff
                        else -> if (gen.oper < N_GEN) add[gen.oper] = gen.amount.toInt()
                    }
                }
                if (instrumentIdx < 0) { if (b == bagStart) { global = add; globalRange = range }; continue }
                for ((ig, ir) in instrument(instrumentIdx)) {
                    val klo = maxOf(range[0], ir[0]); val khi = minOf(range[1], ir[1])
                    val vlo = maxOf(range[2], ir[2]); val vhi = minOf(range[3], ir[3])
                    if (klo > khi || vlo > vhi) continue
                    val g = ig.copyOf()
                    // preset generators are relative (added), except the ones that only exist at instrument level
                    for (k in 0 until N_GEN) if (k !in INSTRUMENT_ONLY) g[k] += add[k]
                    regions += Region(sampleHeaders[g[GEN_SAMPLEID]], g, klo, khi, vlo, vhi)
                }
            }
            presets[key] = regions
        }
    }

    fun has(bank: Int, program: Int) = presets.containsKey(bank shl 8 or program)

    fun regions(bank: Int, program: Int, key: Int, vel: Int): List<Region> =
        (presets[bank shl 8 or program] ?: presets[program] ?: emptyList())
            .filter { key in it.keyLo..it.keyHi && vel in it.velLo..it.velHi }

    /** Renders one note (mono regions are panned) and adds it to [left]/[right] from [offset]. */
    fun renderNote(
        bank: Int, program: Int, pitch: Float, velocity: Float, durSec: Double, sr: Int,
        left: FloatArray, right: FloatArray, offset: Int, gain: Float = 1f,
    ) {
        val key = Math.round(pitch).coerceIn(0, 127)
        val vel = (velocity * 127).toInt().coerceIn(1, 127)
        for (r in regions(bank, program, key, vel)) renderRegion(r, pitch, vel, durSec, sr, left, right, offset, gain)
    }

    private fun tc(v: Int) = 2.0.pow(v / 1200.0)          // timecents -> seconds

    private fun renderRegion(
        r: Region, pitch: Float, vel: Int, durSec: Double, sr: Int,
        left: FloatArray, right: FloatArray, offset: Int, gain: Float,
    ) {
        val g = r.gen
        val s = r.sample
        val start = s.start + g[0] + g[4] * 32768
        val end = s.end + g[1] + g[12] * 32768
        val loopStart = s.loopStart + g[2] + g[45] * 32768
        val loopEnd = s.loopEnd + g[3] + g[50] * 32768
        val mode = g[GEN_SAMPLEMODES] and 3
        val looping = (mode == 1 || mode == 3) && loopEnd > loopStart + 1
        val root = if (g[GEN_ROOTKEY] in 0..127) g[GEN_ROOTKEY] else s.rootKey
        val scale = g[56] / 100.0
        val cents = (pitch - root) * 100.0 * scale + g[51] * 100.0 + g[52] + s.correction
        val step = 2.0.pow(cents / 1200.0) * s.rate / sr

        // envelopes (volume in centibels of attenuation, modulation 0..1)
        val keyF = (60 - pitch).toDouble()
        val vDelay = tc(g[33]); val vAttack = tc(g[34]); val vHold = tc(g[35] + (g[39] * keyF).toInt())
        val vDecay = tc(g[36] + (g[40] * keyF).toInt()); val vSustainCb = g[37].coerceIn(0, 1440).toDouble()
        val vRelease = tc(g[38]).coerceAtMost(4.0)
        val mDelay = tc(g[25]); val mAttack = tc(g[26]); val mHold = tc(g[27]); val mDecay = tc(g[28])
        val mSustain = 1.0 - g[29].coerceIn(0, 1000) / 1000.0; val mRelease = tc(g[30]).coerceAtMost(4.0)
        val modToPitch = g[7]; val modToFc = g[11]
        // default velocity modulators: velocity -> attenuation (concave, 96 dB span) and -> filter cutoff
        val velCb = 960.0 * concave(1.0 - vel / 127.0)
        val atten = 0.4 * g[48] + velCb            // EMU-style scaling of initialAttenuation, as in FluidSynth
        val baseFc = g[8] - 2400.0 * (1.0 - vel / 127.0) * (if (g[8] < 13500) 1.0 else 0.0)
        val q = g[9] / 10.0
        val pan = (g[17] / 500.0).coerceIn(-1.0, 1.0)
        val angle = (pan + 1) * PI / 4
        val gl = (cos(angle) * gain * 1.41).toFloat(); val gr = (sin(angle) * gain * 1.41).toFloat()

        val noteOff = (durSec * sr).toLong()
        val releaseSamples = (vRelease * sr).toLong()
        val maxLen = minOf(noteOff + releaseSamples, (left.size - offset).toLong())
        if (maxLen <= 0) return
        val filter = Biquad()
        var pos = start.toDouble()
        var t = 0L
        var releaseFromCb = Double.NaN
        var modAtRelease = 0.0
        var amp = 0f; var target = 0f
        var curStep = step
        val limit = samples.limit() - 1
        while (t < maxLen) {
            if (t % BLOCK == 0L) {
                val sec = t.toDouble() / sr
                var envCb = when {
                    sec < vDelay -> 1440.0
                    sec < vDelay + vAttack -> { val x = (sec - vDelay) / vAttack; if (x <= 1e-5) 1000.0 else -200 * kotlin.math.log10(x) }
                    sec < vDelay + vAttack + vHold -> 0.0
                    else -> minOf(vSustainCb, (sec - vDelay - vAttack - vHold) / vDecay * 1440.0)
                }
                var mod = when {
                    sec < mDelay -> 0.0
                    sec < mDelay + mAttack -> (sec - mDelay) / mAttack
                    sec < mDelay + mAttack + mHold -> 1.0
                    else -> maxOf(mSustain, 1.0 - (sec - mDelay - mAttack - mHold) / mDecay)
                }
                if (t >= noteOff) {
                    if (releaseFromCb.isNaN()) { releaseFromCb = envCb; modAtRelease = mod }
                    val rs = (t - noteOff).toDouble() / sr
                    envCb = releaseFromCb + rs / vRelease * 1440.0
                    mod = modAtRelease * (1.0 - rs / mRelease).coerceAtLeast(0.0)
                    if (envCb >= 960) break
                }
                target = 10.0.pow(-(envCb + atten) / 200.0).toFloat()
                if (t == 0L) amp = if (vAttack > 0.002 || vDelay > 0) 0f else target
                curStep = if (modToPitch != 0) step * 2.0.pow(modToPitch * mod / 1200.0) else step
                val fcCents = (baseFc + modToFc * mod).coerceIn(1500.0, 13500.0)
                if (fcCents < 13499) filter.lowpass(8.176 * 2.0.pow(fcCents / 1200.0), q, sr) else filter.off()
            }
            amp += (target - amp) * 0.2f
            val inLoop = looping && !(mode == 3 && t >= noteOff)
            val ip = pos.toInt()
            if (!inLoop && ip + 1 >= end) break
            val fr = (pos - ip).toFloat()
            val a = samples.get(ip.coerceIn(0, limit)) / 32768f
            val nextIdx = if (inLoop && ip + 1 >= loopEnd) loopStart else ip + 1
            val b = samples.get(nextIdx.coerceIn(0, limit)) / 32768f
            val v = filter.process((a + (b - a) * fr) * amp)
            val o = offset + t.toInt()
            left[o] += v * gl
            right[o] += v * gr
            pos += curStep
            if (inLoop && pos >= loopEnd) pos -= (loopEnd - loopStart)
            t++
        }
    }

    private fun concave(x: Double): Double {
        // SF2 concave transform (velocity 64 -> ~12 dB quieter, as in hardware synths)
        val v = 1 - x
        if (v <= 0) return 1.0
        return (-(20.0 / 96.0) * kotlin.math.log10(v * v)).coerceIn(0.0, 1.0)
    }

    private class Biquad {
        private var b0 = 1f; private var b1 = 0f; private var b2 = 0f; private var a1 = 0f; private var a2 = 0f
        private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f
        private var on = false
        fun off() { on = false }
        fun lowpass(fc: Double, qDb: Double, sr: Int) {
            val f = fc.coerceAtMost(sr * 0.45)
            val q = 10.0.pow(qDb / 20.0).coerceAtLeast(0.5)
            val w = 2 * PI * f / sr
            val alpha = sin(w) / (2 * q)
            val cw = cos(w)
            val a0 = 1 + alpha
            b0 = ((1 - cw) / 2 / a0).toFloat(); b1 = ((1 - cw) / a0).toFloat(); b2 = b0
            a1 = (-2 * cw / a0).toFloat(); a2 = ((1 - alpha) / a0).toFloat()
            on = true
        }
        fun process(x: Float): Float {
            if (!on) return x
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = if (abs(y) < 1e-20f) 0f else y
            return y
        }
    }

    companion object {
        const val N_GEN = 61
        private const val BLOCK = 16L
        const val GEN_INSTRUMENT = 41
        const val GEN_KEYRANGE = 43
        const val GEN_VELRANGE = 44
        const val GEN_SAMPLEID = 53
        const val GEN_SAMPLEMODES = 54
        const val GEN_ROOTKEY = 58
        private val INSTRUMENT_ONLY = setOf(0, 1, 2, 3, 4, 12, 45, 50, 46, 47, 53, 54, 57, 58)

        /** SF2 default generator values. */
        fun defaults() = IntArray(N_GEN).also {
            it[8] = 13500; it[21] = -12000; it[23] = -12000
            for (i in intArrayOf(25, 26, 27, 28, 30, 33, 34, 35, 36, 38)) it[i] = -12000
            it[46] = -1; it[47] = -1; it[56] = 100; it[58] = -1
        }
    }
}
