package com.aimusicmaster.app.local

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PcmFormat(val sampleRate: Int, val channels: Int)
data class AudioInfo(val durationMs: Long, val sampleRate: Int, val channels: Int, val bitrate: Int)

class AudioToolsException(msg: String) : IOException(msg)

/**
 * On-device replacement for the backend's ffmpeg tools, built only on Android's MediaCodec:
 * probe, waveform peaks, WAV export and crossfaded song extension (encoded to AAC/M4A).
 * All PCM is 16-bit little-endian interleaved.
 */
object AudioTools {

    fun info(file: File): AudioInfo {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            val (_, fmt) = audioTrack(ex)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val ms = durUs / 1000
            return AudioInfo(
                durationMs = ms,
                sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                bitrate = if (ms > 0) (file.length() * 8 * 1000 / ms).toInt() else 0,
            )
        } finally {
            ex.release()
        }
    }

    private fun audioTrack(ex: MediaExtractor): Pair<Int, MediaFormat> {
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) return i to f
        }
        throw AudioToolsException("no audio track")
    }

    /** Decodes [src] and streams PCM chunks to [sink]. Returns the decoded PCM format. */
    fun decode(src: File, sink: (ByteArray, Int) -> Unit): PcmFormat {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(src.absolutePath)
            val (track, fmt) = audioTrack(ex)
            ex.selectTrack(track)
            var out = PcmFormat(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var chunk = ByteArray(0)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (!inputDone) {
                    val inIdx = c.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = c.getInputBuffer(inIdx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = c.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    out = PcmFormat(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                } else if (outIdx >= 0) {
                    if (info.size > 0) {
                        val buf = c.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        if (chunk.size < info.size) chunk = ByteArray(info.size)
                        buf.get(chunk, 0, info.size)
                        sink(chunk, info.size)
                    }
                    c.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            return out
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            ex.release()
        }
    }

    /** Normalized peak per bucket, like the backend's waveform(): [points] values in 0..1. */
    fun waveform(src: File, points: Int = 160): List<Float> {
        val inf = info(src)
        val totalFrames = max(1L, inf.durationMs * inf.sampleRate / 1000)
        val peaks = FloatArray(points)
        var frame = 0L
        val ch = max(1, inf.channels)
        decode(src) { bytes, size ->
            var i = 0
            while (i + 1 < size) {
                val s = abs(((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xff)).toShort().toInt()) / 32768f
                val bucket = min(points - 1, (frame * points / totalFrames).toInt())
                if (s > peaks[bucket]) peaks[bucket] = s
                i += 2
                if ((i / 2) % ch == 0) frame++
            }
        }
        val top = peaks.maxOrNull()?.takeIf { it > 0f } ?: 1f
        return peaks.map { Math.round(it / top * 1000f) / 1000f }
    }

    fun toWav(src: File, dst: File) {
        RandomAccessFile(dst, "rw").use { raf ->
            raf.setLength(0)
            raf.write(ByteArray(44))
            val fmt = decode(src) { bytes, size -> raf.write(bytes, 0, size) }
            val dataLen = raf.length() - 44
            raf.seek(0)
            raf.write(wavHeader(dataLen, fmt))
        }
    }

    fun wavHeader(dataLen: Long, fmt: PcmFormat): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((36 + dataLen).toInt()).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(fmt.channels.toShort())
        b.putInt(fmt.sampleRate).putInt(fmt.sampleRate * fmt.channels * 2).putShort((fmt.channels * 2).toShort()).putShort(16)
        b.put("data".toByteArray()).putInt(dataLen.toInt())
        return b.array()
    }

    private fun decodeToRaw(src: File, raw: File): PcmFormat =
        BufferedOutputStream(FileOutputStream(raw), 1 shl 16).use { o -> decode(src) { b, n -> o.write(b, 0, n) } }

    /** Reads frames from a raw PCM file, converting channel count and (linearly) sample rate on the fly. */
    private class FrameReader(raw: File, private val src: PcmFormat, private val outRate: Int, private val outCh: Int) {
        private val input = DataInputStream(BufferedInputStream(FileInputStream(raw), 1 shl 16))
        private val step = src.sampleRate.toDouble() / outRate
        private var pos = 0.0
        private var idxA = -1L
        private var a = FloatArray(src.channels)
        private var b = FloatArray(src.channels)
        private var bValid = false
        private var eof = false

        private fun readFrame(into: FloatArray): Boolean {
            try {
                for (c in 0 until src.channels) {
                    val lo = input.readUnsignedByte()
                    val hi = input.readByte().toInt()
                    into[c] = ((hi shl 8) or lo).toShort().toFloat()
                }
                return true
            } catch (e: EOFException) {
                return false
            }
        }

        /** Next output frame (outCh floats), or null at the end. */
        fun next(): FloatArray? {
            val need = pos.toLong()
            if (idxA < 0) {
                if (!readFrame(a)) return null
                idxA = 0
                bValid = readFrame(b)
            }
            while (idxA < need) {
                if (!bValid) { eof = true; break }
                val tmp = a; a = b; b = tmp
                idxA++
                bValid = readFrame(b)
            }
            if (eof) return null
            val t = (pos - idxA).toFloat()
            pos += step
            val frame = FloatArray(src.channels) { c -> if (bValid) a[c] + (b[c] - a[c]) * t else a[c] }
            return when {
                outCh == src.channels -> frame
                outCh == 1 -> floatArrayOf(frame.average().toFloat())
                else -> FloatArray(outCh) { c -> frame[min(c, src.channels - 1)] }
            }
        }

        fun close() = input.close()
    }

    /**
     * Joins [first] and [second] with a [fadeS]-second triangular crossfade and encodes the result to AAC in an
     * M4A container (Android has no MP3 encoder). Equivalent of the backend's ffmpeg acrossfade.
     */
    fun crossfadeConcat(first: File, second: File, dst: File, workDir: File, fadeS: Double = 3.0) {
        val rawA = File(workDir, "a.pcm")
        val rawB = File(workDir, "b.pcm")
        try {
            val fa = decodeToRaw(first, rawA)
            val fb = decodeToRaw(second, rawB)
            val rate = fa.sampleRate
            val ch = min(2, max(1, fa.channels))
            val framesA = rawA.length() / (2 * fa.channels)
            val fade = min((fadeS * rate).toLong(), framesA / 2)
            val ra = FrameReader(rawA, fa, rate, ch)
            val rb = FrameReader(rawB, fb, rate, ch)
            AacWriter(dst, rate, ch).use { w ->
                var i = 0L
                while (i < framesA - fade) { w.write(ra.next() ?: break); i++ }
                for (k in 0 until fade) {
                    val x = ra.next()
                    val y = rb.next()
                    if (x == null && y == null) break
                    val g = (k + 0.5f) / fade
                    w.write(FloatArray(ch) { c -> (x?.get(c) ?: 0f) * (1 - g) + (y?.get(c) ?: 0f) * g })
                }
                while (true) w.write(rb.next() ?: break)
            }
            ra.close(); rb.close()
        } finally {
            rawA.delete(); rawB.delete()
        }
    }

    /** Streaming AAC-LC encoder into an MP4/M4A file. */
    class AacWriter(dst: File, private val rate: Int, private val ch: Int, bitrate: Int = 256_000) : AutoCloseable {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var track = -1
        private var started = false
        private val pending = ByteBuffer.allocate(8192 * ch).order(ByteOrder.LITTLE_ENDIAN)
        private var framesQueued = 0L
        private val info = MediaCodec.BufferInfo()

        init {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384 * ch)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        }

        fun write(frame: FloatArray) {
            for (s in frame) pending.putShort(s.coerceIn(-32768f, 32767f).toInt().toShort())
            if (pending.remaining() < ch * 2) flush(false)
        }

        /** Interleaved 16-bit samples, [n] values (frames * channels). */
        fun writeInterleaved(samples: ShortArray, n: Int) {
            for (i in 0 until n) {
                pending.putShort(samples[i])
                if (pending.remaining() < 2) flush(false)
            }
        }

        private fun flush(eos: Boolean) {
            pending.flip()
            while (pending.hasRemaining() || eos) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    buf.clear()
                    val n = min(buf.remaining() / (2 * ch) * (2 * ch), pending.remaining())
                    val slice = pending.duplicate()
                    slice.limit(pending.position() + n)
                    buf.put(slice)
                    pending.position(pending.position() + n)
                    val pts = framesQueued * 1_000_000L / rate
                    framesQueued += n / (2 * ch)
                    val last = eos && !pending.hasRemaining()
                    codec.queueInputBuffer(inIdx, 0, n, pts, if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (last) break
                }
                drain(false)
            }
            pending.clear()
            if (eos) drain(true)
        }

        private fun drain(untilEos: Boolean) {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEos) return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && started) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        override fun close() {
            try {
                flush(true)
            } finally {
                try { codec.stop() } catch (_: Exception) {}
                codec.release()
                try { if (started) muxer.stop() } catch (_: Exception) {}
                muxer.release()
            }
        }
    }
}
