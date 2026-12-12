package com.aimusicmaster.app.daw.core

import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Audio the mixer can read: stereo frames at the project rate. */
interface AudioSource : Closeable {
    val frames: Long
    /** Reads [n] frames from [frame] into [l]/[r] at [off]; frames outside the source are 0. */
    fun read(frame: Long, n: Int, l: FloatArray, r: FloatArray, off: Int = 0)
    override fun close() {}
}

/**
 * A project source file: 16-bit stereo WAV at 44.1 kHz (the format every import is converted to), memory-mapped so
 * the audio thread reads it without system calls or allocations.
 */
class PcmFile(val file: File) : AudioSource {
    private val buf: ShortBuffer
    override val frames: Long

    init {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(12); raf.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF") throw IOException("not a WAV: ${file.name}")
            var start = -1L; var len = 0L; var ch = 0; var bits = 0
            val c = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(c)
                val id = String(c, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(c, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val f = ByteArray(16); raf.readFully(f)
                    val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                    ch = bb.getShort(2).toInt(); bits = bb.getShort(14).toInt()
                    raf.seek(raf.filePointer - 16 + size + (size and 1))
                } else if (id == "data") {
                    start = raf.filePointer
                    len = if (size == 0L || start + size > raf.length()) raf.length() - start else size
                    break
                } else raf.seek(raf.filePointer + size + (size and 1))
            }
            if (start < 0 || ch != 2 || bits != 16) throw IOException("source must be 16-bit stereo: ${file.name}")
            frames = len / 4
            buf = raf.channel.map(FileChannel.MapMode.READ_ONLY, start, frames * 4).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        }
    }

    override fun read(frame: Long, n: Int, l: FloatArray, r: FloatArray, off: Int) {
        val from = max(0L, frame); val to = min(frames, frame + n)
        if (to <= from) { l.fill(0f, off, off + n); r.fill(0f, off, off + n); return }
        val lead = (from - frame).toInt()
        if (lead > 0) { l.fill(0f, off, off + lead); r.fill(0f, off, off + lead) }
        var o = off + lead
        var idx = (from * 2).toInt()
        val k = 1f / 32768f
        for (f in from until to) {
            l[o] = buf.get(idx) * k; r[o] = buf.get(idx + 1) * k
            o++; idx += 2
        }
        if (o < off + n) { l.fill(0f, o, off + n); r.fill(0f, o, off + n) }
    }

    companion object {
        /** Converts any 16-bit / float WAV at 44.1 kHz into a project source (mono becomes stereo). */
        fun fromWav(src: File, dst: File): Long {
            WavReader(src).use { r ->
                require(r.sampleRate == SR) { "source must be at $SR Hz" }
                WavWriter(dst, SR, 2).use { w ->
                    val block = 8192
                    val inBuf = FloatArray(block * r.channels); val out = FloatArray(block * 2)
                    var pos = 0L
                    while (pos < r.frames) {
                        val n = min(block.toLong(), r.frames - pos).toInt()
                        r.read(pos, n, inBuf)
                        for (i in 0 until n) {
                            val a = inBuf[i * r.channels]; val b = if (r.channels > 1) inBuf[i * r.channels + 1] else a
                            out[2 * i] = a; out[2 * i + 1] = b
                        }
                        w.write(out, n); pos += n
                    }
                }
                return r.frames
            }
        }
    }
}

/** Audio held in memory (tests, short generated material). */
class MemorySource(val l: FloatArray, val r: FloatArray = l) : AudioSource {
    override val frames: Long get() = l.size.toLong()
    override fun read(frame: Long, n: Int, l: FloatArray, r: FloatArray, off: Int) {
        for (i in 0 until n) {
            val f = frame + i
            val inside = f >= 0 && f < this.l.size
            l[off + i] = if (inside) this.l[f.toInt()] else 0f
            r[off + i] = if (inside) this.r[f.toInt()] else 0f
        }
    }
}

/**
 * Waveform overview of a source: the peak of every [BLOCK] frames as a byte (0..255), stored next to the source
 * (<id>.pk). The timeline draws from it at any zoom without touching the audio.
 */
object Peaks {
    const val BLOCK = 256

    fun build(src: AudioSource): ByteArray {
        val blocks = ((src.frames + BLOCK - 1) / BLOCK).toInt()
        val out = ByteArray(blocks)
        val l = FloatArray(BLOCK); val r = FloatArray(BLOCK)
        for (b in 0 until blocks) {
            src.read(b.toLong() * BLOCK, BLOCK, l, r)
            var m = 0f
            for (i in 0 until BLOCK) { val v = max(abs(l[i]), abs(r[i])); if (v > m) m = v }
            out[b] = (min(1f, m) * 255f).toInt().toByte()
        }
        return out
    }

    fun load(file: File): ByteArray = if (file.exists()) file.readBytes() else ByteArray(0)

    /** Peak (0..1) over source frames [from, to). */
    fun peak(pk: ByteArray, from: Long, to: Long): Float {
        if (pk.isEmpty()) return 0f
        val a = (from / BLOCK).toInt().coerceIn(0, pk.size - 1)
        val b = ((to + BLOCK - 1) / BLOCK).toInt().coerceIn(a + 1, pk.size)
        var m = 0
        for (i in a until b) { val v = pk[i].toInt() and 0xff; if (v > m) m = v }
        return m / 255f
    }
}
