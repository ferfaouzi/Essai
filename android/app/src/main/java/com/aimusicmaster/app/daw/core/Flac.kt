package com.aimusicmaster.app.daw.core

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Lossless FLAC encoder (16-bit, 1-2 channels), pure Kotlin: fixed linear predictors (order 0-4), partitioned Rice
 * coding and the best stereo mode per block (independent, left/side, right/side, mid/side). Files play everywhere
 * (Android, PC, phones) and are about half the size of a WAV.
 */
class FlacWriter(private val file: File, private val sampleRate: Int, private val channels: Int) : Closeable {
    companion object { const val BLOCK = 4096 }

    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private val pending = Array(channels) { IntArray(BLOCK) }
    private var fill = 0
    private var frameNo = 0L
    private var total = 0L
    private var minFrame = Int.MAX_VALUE; private var maxFrame = 0

    init {
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x80.toByte(), 0, 0, 34)) // last metadata block: STREAMINFO, 34 bytes
        out.write(ByteArray(34))                       // filled in by close()
    }

    /** Interleaved float frames (-1..1). */
    fun write(src: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            for (c in 0 until channels) {
                val v = src[i * channels + c]
                pending[c][fill] = if (v >= 1f) 32767 else if (v <= -1f) -32768 else Math.round(v * 32767f)
            }
            if (++fill == BLOCK) flushBlock()
        }
    }

    private fun flushBlock() {
        if (fill == 0) return
        val bytes = encodeFrame(fill)
        out.write(bytes)
        minFrame = minOf(minFrame, bytes.size); maxFrame = maxOf(maxFrame, bytes.size)
        total += fill; frameNo++; fill = 0
    }

    override fun close() {
        flushBlock()
        out.close()
        val si = BitWriter()
        si.write(BLOCK, 16); si.write(BLOCK, 16)
        si.write(if (minFrame == Int.MAX_VALUE) 0 else minFrame, 24); si.write(maxFrame, 24)
        si.write(sampleRate, 20); si.write(channels - 1, 3); si.write(15, 5)
        si.write((total ushr 32).toInt(), 4); si.write((total and 0xffffffffL).toInt(), 32)
        for (i in 0 until 16) si.write(0, 8)   // MD5 unknown (allowed by the format)
        RandomAccessFile(file, "rw").use { it.seek(8); it.write(si.toBytes()) }
    }

    // ------------------------------------------------------------ frame

    private fun encodeFrame(n: Int): ByteArray {
        val w = BitWriter()
        // choose the stereo mode
        var assign = channels - 1
        var subs: List<Pair<IntArray, Int>> = (0 until channels).map { pending[it] to 16 }
        if (channels == 2) {
            val l = pending[0]; val r = pending[1]
            val side = IntArray(n) { l[it] - r[it] }
            val mid = IntArray(n) { (l[it] + r[it]) shr 1 }
            val cl = bestCost(l, n, 16); val cr = bestCost(r, n, 16); val cs = bestCost(side, n, 17); val cm = bestCost(mid, n, 16)
            val options = listOf(cl + cr to 1, cl + cs to 8, cr + cs to 9, cm + cs to 10)
            val best = options.minBy { it.first }.second
            assign = best
            subs = when (best) {
                8 -> listOf(l to 16, side to 17)
                9 -> listOf(side to 17, r to 16)
                10 -> listOf(mid to 16, side to 17)
                else -> listOf(l to 16, r to 16)
            }
        }
        // header
        w.write(0xFFF8, 16)
        val bsCode = if (n == BLOCK) 12 else 7
        val srCode = when (sampleRate) { 44100 -> 9; 48000 -> 10; 32000 -> 8; 22050 -> 6; 16000 -> 5; else -> 0 }
        w.write(bsCode, 4); w.write(srCode, 4)
        w.write(assign, 4); w.write(4, 3); w.write(0, 1)  // 16 bits per sample
        utf8(w, frameNo)
        if (bsCode == 7) w.write(n - 1, 16)
        w.write(crc8(w.toBytes()), 8)
        for ((x, bps) in subs) subframe(w, x, n, bps)
        w.alignToByte()
        val body = w.toBytes()
        val crc = crc16(body)
        return body + byteArrayOf((crc shr 8).toByte(), crc.toByte())
    }

    private fun utf8(w: BitWriter, v: Long) {
        when {
            v < 0x80 -> w.write(v.toInt(), 8)
            v < 0x800 -> { w.write(0xC0 or (v shr 6).toInt(), 8); w.write(0x80 or (v and 0x3F).toInt(), 8) }
            v < 0x10000 -> { w.write(0xE0 or (v shr 12).toInt(), 8); w.write(0x80 or ((v shr 6) and 0x3F).toInt(), 8); w.write(0x80 or (v and 0x3F).toInt(), 8) }
            else -> {
                w.write(0xF0 or (v shr 18).toInt(), 8); w.write(0x80 or ((v shr 12) and 0x3F).toInt(), 8)
                w.write(0x80 or ((v shr 6) and 0x3F).toInt(), 8); w.write(0x80 or (v and 0x3F).toInt(), 8)
            }
        }
    }

    private fun residual(x: IntArray, n: Int, order: Int): IntArray {
        val r = IntArray(n - order)
        for (i in order until n) {
            r[i - order] = when (order) {
                0 -> x[i]
                1 -> x[i] - x[i - 1]
                2 -> x[i] - 2 * x[i - 1] + x[i - 2]
                3 -> x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
                else -> x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
            }
        }
        return r
    }

    private fun zig(v: Int) = (v shl 1) xor (v shr 31)

    /** Bits of a Rice partition of [r] from [a] to [b] with the best parameter; returns (bits, param). */
    private fun riceCost(r: IntArray, a: Int, b: Int): Pair<Long, Int> {
        var sum = 0L
        for (i in a until b) sum += zig(r[i]).toLong() and 0xffffffffL
        val cnt = (b - a).coerceAtLeast(1)
        var k = 0
        while (k < 14 && (cnt.toLong() shl (k + 1)) < sum) k++
        var bits = 0L
        for (i in a until b) bits += ((zig(r[i]).toLong() and 0xffffffffL) ushr k) + 1 + k
        return bits to k
    }

    private class Plan(val order: Int, val porder: Int, val params: IntArray, val bits: Long)

    private fun plan(x: IntArray, n: Int, bps: Int): Plan {
        var best: Plan? = null
        for (order in 0..minOf(4, n - 1)) {
            val r = residual(x, n, order)
            for (po in 0..6) {
                if (n % (1 shl po) != 0) break
                val part = n shr po
                if (part <= order) break
                val params = IntArray(1 shl po)
                var bits = 6L + order * bps + 2 + 4
                for (p in 0 until (1 shl po)) {
                    val a = if (p == 0) 0 else p * part - order
                    val b = (p + 1) * part - order
                    val (c, k) = riceCost(r, a, b)
                    params[p] = k; bits += 4 + c
                }
                if (best == null || bits < best.bits) best = Plan(order, po, params, bits)
            }
        }
        return best!!
    }

    private fun bestCost(x: IntArray, n: Int, bps: Int) = plan(x, n, bps).bits

    private fun subframe(w: BitWriter, x: IntArray, n: Int, bps: Int) {
        val pl = plan(x, n, bps)
        w.write(0, 1); w.write(8 or pl.order, 6); w.write(0, 1)   // FIXED predictor, no wasted bits
        for (i in 0 until pl.order) w.writeSigned(x[i], bps)
        val r = residual(x, n, pl.order)
        w.write(0, 2); w.write(pl.porder, 4)
        val part = n shr pl.porder
        for (p in 0 until (1 shl pl.porder)) {
            val k = pl.params[p]
            w.write(k, 4)
            val a = if (p == 0) 0 else p * part - pl.order
            val b = (p + 1) * part - pl.order
            for (i in a until b) w.writeRice(zig(r[i]), k)
        }
    }

    // ------------------------------------------------------------ bits and CRCs

    private class BitWriter {
        private var buf = ByteArray(1 shl 14); private var len = 0
        private var acc = 0L; private var nb = 0
        private fun put(b: Int) { if (len == buf.size) buf = buf.copyOf(buf.size * 2); buf[len++] = b.toByte() }
        fun write(v: Int, bits: Int) {
            if (bits == 0) return
            acc = (acc shl bits) or (v.toLong() and ((1L shl bits) - 1)); nb += bits
            while (nb >= 8) { nb -= 8; put((acc ushr nb).toInt() and 0xff) }
            acc = acc and ((1L shl nb) - 1)
        }
        fun writeSigned(v: Int, bits: Int) = write(v and ((1 shl bits) - 1), bits)
        fun writeRice(u: Int, k: Int) {
            var q = u ushr k
            while (q >= 31) { write(0, 31); q -= 31 }
            write(1, q + 1)                 // q zeros then a one
            if (k > 0) write(u and ((1 shl k) - 1), k)
        }
        fun alignToByte() { if (nb > 0) write(0, 8 - nb) }
        fun toBytes(): ByteArray { val c = buf.copyOf(len); return if (nb > 0) c + byteArrayOf((acc shl (8 - nb)).toByte()) else c }
    }

    private fun crc8(b: ByteArray): Int {
        var c = 0
        for (x in b) {
            c = c xor (x.toInt() and 0xff)
            repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xff else (c shl 1) and 0xff }
        }
        return c
    }

    private fun crc16(b: ByteArray): Int {
        var c = 0
        for (x in b) {
            c = c xor ((x.toInt() and 0xff) shl 8)
            repeat(8) { c = if (c and 0x8000 != 0) ((c shl 1) xor 0x8005) and 0xffff else (c shl 1) and 0xffff }
        }
        return c
    }
}
