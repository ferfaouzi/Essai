package com.aimusicmaster.app.remix.core

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * WAV files of the remix studio (pure Kotlin, no Android): 16-bit PCM or 32-bit float, any channel count.
 * Long songs never sit in memory: [WavReader] reads any frame range from disk, [WavWriter] streams to disk.
 */
class WavReader(val file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val sampleRate: Int
    val channels: Int
    val bits: Int
    val isFloat: Boolean
    private val dataStart: Long
    val frames: Long

    init {
        val head = ByteArray(12)
        raf.readFully(head)
        if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IOException("not a WAV file: ${file.name}")
        }
        var sr = 0; var ch = 0; var b = 0; var fmtTag = 0
        var start = -1L; var len = 0L
        val chunk = ByteArray(8)
        while (raf.filePointer + 8 <= raf.length()) {
            raf.readFully(chunk)
            val id = String(chunk, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (id == "fmt ") {
                val f = ByteArray(size.toInt().coerceAtMost(64))
                raf.readFully(f)
                val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                fmtTag = bb.getShort(0).toInt() and 0xffff
                ch = bb.getShort(2).toInt()
                sr = bb.getInt(4)
                b = bb.getShort(14).toInt()
                if (fmtTag == 0xfffe && f.size >= 26) fmtTag = bb.getShort(24).toInt() and 0xffff
                raf.seek(raf.filePointer - f.size + size + (size and 1))
            } else if (id == "data") {
                start = raf.filePointer
                // streaming writers may leave 0 or 0xffffffff as size: then the data runs to the end of the file
                len = if (size == 0L || size == 0xffffffffL || start + size > raf.length()) raf.length() - start else size
                break
            } else {
                raf.seek(raf.filePointer + size + (size and 1))
            }
        }
        if (start < 0 || sr <= 0 || ch <= 0) throw IOException("bad WAV header: ${file.name}")
        if (!((fmtTag == 1 && b == 16) || (fmtTag == 3 && b == 32))) throw IOException("unsupported WAV ($fmtTag/$b bit)")
        sampleRate = sr; channels = ch; bits = b; isFloat = fmtTag == 3
        dataStart = start
        frames = len / (ch * (b / 8))
    }

    val durationSec get() = frames.toDouble() / sampleRate

    private var buf = ByteArray(0)

    /**
     * Reads [count] frames starting at [start] (may be negative or past the end: those frames are 0) into [dst]
     * as interleaved floats in -1..1, from [dstOffset] (in samples).
     */
    @Synchronized
    fun read(start: Long, count: Int, dst: FloatArray, dstOffset: Int = 0) {
        java.util.Arrays.fill(dst, dstOffset, dstOffset + count * channels, 0f)
        val from = maxOf(0L, start)
        val to = minOf(frames, start + count)
        if (to <= from) return
        val n = (to - from).toInt()
        val bps = bits / 8
        val bytes = n * channels * bps
        if (buf.size < bytes) buf = ByteArray(bytes)
        raf.seek(dataStart + from * channels * bps)
        raf.readFully(buf, 0, bytes)
        val bb = ByteBuffer.wrap(buf, 0, bytes).order(ByteOrder.LITTLE_ENDIAN)
        var o = dstOffset + ((from - start) * channels).toInt()
        if (isFloat) {
            for (i in 0 until n * channels) dst[o++] = bb.getFloat(i * 4)
        } else {
            for (i in 0 until n * channels) dst[o++] = bb.getShort(i * 2) / 32768f
        }
    }

    override fun close() = raf.close()
}

class WavWriter(val file: File, val sampleRate: Int, val channels: Int, val float32: Boolean = false) : Closeable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var dataBytes = 0L
    private var bb = ByteBuffer.allocate(0)
    var framesWritten = 0L
        private set

    init {
        out.write(ByteArray(44))
    }

    /** Writes [frames] interleaved frames from [src]; 16-bit output is clipped to -1..1. */
    fun write(src: FloatArray, frames: Int, srcOffset: Int = 0) {
        val n = frames * channels
        val bps = if (float32) 4 else 2
        if (bb.capacity() < n * bps) bb = ByteBuffer.allocate(n * bps).order(ByteOrder.LITTLE_ENDIAN)
        bb.clear()
        if (float32) {
            for (i in 0 until n) bb.putFloat(src[srcOffset + i])
        } else {
            for (i in 0 until n) {
                val v = src[srcOffset + i]
                val s = if (v >= 1f) 32767 else if (v <= -1f) -32768 else Math.round(v * 32767f)
                bb.putShort(s.toShort())
            }
        }
        out.write(bb.array(), 0, n * bps)
        dataBytes += n * bps
        framesWritten += frames
    }

    override fun close() {
        out.close()
        RandomAccessFile(file, "rw").use { it.write(header(dataBytes, sampleRate, channels, float32)) }
    }

    companion object {
        fun header(dataLen: Long, sr: Int, ch: Int, float32: Boolean): ByteArray {
            val bps = if (float32) 4 else 2
            val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt((36 + dataLen).toInt()); b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(if (float32) 3 else 1); b.putShort(ch.toShort())
            b.putInt(sr); b.putInt(sr * ch * bps); b.putShort((ch * bps).toShort()); b.putShort((bps * 8).toShort())
            b.put("data".toByteArray()); b.putInt(dataLen.toInt())
            return b.array()
        }
    }
}
