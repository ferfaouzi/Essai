package com.aimusicmaster.app.daw

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.aimusicmaster.app.daw.core.MixEngine
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.remix.core.WavWriter
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Real-time playback: a high-priority thread pulls blocks from the [MixEngine] and streams them to an AudioTrack
 * (float, stereo, 44.1 kHz, low-latency mode). [heardPosition] is the timeline frame coming out of the speaker now.
 */
class DawPlayer(private val engine: MixEngine) {
    @Volatile var playing = false; private set
    @Volatile private var renderPos = 0L
    @Volatile private var startPos = 0L
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null
    /** Called on the audio thread when the playhead passes [stopAt] (end of the song) — unless recording. */
    @Volatile var stopAt = Long.MAX_VALUE
    @Volatile var onEnd: (() -> Unit)? = null

    val heardPosition: Long
        get() {
            val t = track ?: return renderPos
            return try { max(0L, startPos + (t.playbackHeadPosition.toLong() and 0xffffffffL) - engine.latency) } catch (_: Exception) { renderPos }
        }

    @Synchronized
    fun play(from: Long) {
        stop()
        engine.reset()
        startPos = from; renderPos = from
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val bytes = max(minBuf * 2, 2048 * 8)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SR).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = t
        playing = true
        t.play()
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val block = 1024
            val l = FloatArray(MixEngine.MAX_BLOCK); val r = FloatArray(MixEngine.MAX_BLOCK)
            val inter = FloatArray(block * 2)
            try {
                while (playing) {
                    engine.render(renderPos, block, l, r)
                    for (i in 0 until block) {
                        // never send overs to the speaker (exports keep the true values)
                        inter[2 * i] = l[i].coerceIn(-1f, 1f); inter[2 * i + 1] = r[i].coerceIn(-1f, 1f)
                    }
                    var off = 0
                    while (off < inter.size && playing) {
                        val n = t.write(inter, off, inter.size - off, AudioTrack.WRITE_BLOCKING)
                        if (n < 0) throw IllegalStateException("AudioTrack write $n")
                        off += n
                    }
                    renderPos += block
                    if (heardPosition >= stopAt) { onEnd?.invoke(); break }
                }
            } catch (e: Exception) {
                Log.e("DawPlayer", "playback stopped", e)
                onEnd?.invoke()
            }
        }, "daw-audio").apply { start() }
    }

    @Synchronized
    fun stop() {
        playing = false
        val th = thread; thread = null
        val t = track
        try { t?.pause(); t?.flush() } catch (_: Exception) {}
        if (th != null && th !== Thread.currentThread()) th.join(1500)
        try { t?.stop() } catch (_: Exception) {}
        t?.release()
        track = null
    }
}

/**
 * Microphone recording (44.1 kHz mono 16-bit) to a WAV file while the song plays. [level] = input peak for the meter.
 */
class DawRecorder {
    @Volatile var recording = false; private set
    @Volatile var level = 0f
    @Volatile var frames = 0L; private set
    private var thread: Thread? = null
    private var rec: AudioRecord? = null
    var file: File? = null; private set
    /** Input latency estimate (frames): the recorder's buffer, subtracted when the take is placed. */
    var inputLatency = 0; private set

    @SuppressLint("MissingPermission") // checked by the screen before calling
    fun start(out: File): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 2, 8192))
        } catch (e: Exception) { Log.e("DawRecorder", "AudioRecord", e); return false }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        inputLatency = minBuf / 2 / 2
        rec = r; file = out; frames = 0; level = 0f
        out.parentFile?.mkdirs()
        recording = true
        r.startRecording()
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ShortArray(2048); val f = FloatArray(2048)
            try {
                WavWriter(out, SR, 1).use { w ->
                    while (recording) {
                        val n = r.read(buf, 0, buf.size)
                        if (n <= 0) { if (n < 0) break else continue }
                        var pk = 0f
                        for (i in 0 until n) { val v = buf[i] / 32768f; f[i] = v; pk = max(pk, abs(v)) }
                        level = max(pk, level * 0.85f)
                        w.write(f, n)
                        frames += n
                    }
                }
            } catch (e: Exception) { Log.e("DawRecorder", "recording failed", e) }
        }, "daw-record").apply { start() }
        return true
    }

    /** Stops and returns the WAV (null if nothing was recorded). */
    fun stop(): File? {
        if (!recording && thread == null) return null
        recording = false
        try { rec?.stop() } catch (_: Exception) {}
        thread?.join(3000); thread = null
        rec?.release(); rec = null
        level = 0f
        return file?.takeIf { frames > SR / 10 }
    }
}
