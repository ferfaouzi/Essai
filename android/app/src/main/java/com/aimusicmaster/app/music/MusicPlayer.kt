package com.aimusicmaster.app.music

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.aimusicmaster.app.music.core.SeqRender
import com.aimusicmaster.app.music.core.Sequence
import com.aimusicmaster.app.synth.SR
import com.aimusicmaster.app.synth.Voice
import com.aimusicmaster.app.synth.makeVoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Real-time sound of the scale editor: keyboard notes (polyphonic, instant) mixed with an optional looped
 * render of the current sequence. One low-latency AudioTrack, started on first use and stopped by [release].
 */
object MusicPlayer {
    private class Held(val voice: Voice, val gain: Float, var release: Int = -1)

    private val incoming = ConcurrentLinkedQueue<Pair<Int, Held>>()
    private val releases = ConcurrentLinkedQueue<Int>()
    @Volatile private var loop: FloatArray? = null
    @Volatile private var loopPos = 0
    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null
    private val renderer = Executors.newSingleThreadExecutor()
    @Volatile private var renderGen = 0

    private val _looping = MutableStateFlow(false)
    val looping: StateFlow<Boolean> = _looping
    /** Loop playhead in beats (while looping). */
    private val _beat = MutableStateFlow(0f)
    val beat: StateFlow<Float> = _beat
    @Volatile private var loopBeats = 4f
    private var nextKey = 1
    @Volatile private var threadGen = 0

    @Synchronized
    private fun ensure() {
        if (running) return
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SR).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(max(minBuf, 512 * 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = t; running = true
        val my = ++threadGen
        t.play()
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val block = 256
            val buf = FloatArray(block * 2)
            val voices = HashMap<Int, Held>()
            var idle = 0
            try {
                while (running && threadGen == my) {
                    while (true) { val (k, h) = incoming.poll() ?: break; voices[k] = h }
                    while (true) { val k = releases.poll() ?: break; voices[k]?.let { if (it.release < 0) it.release = 0 } }
                    java.util.Arrays.fill(buf, 0f)
                    val l = loop
                    if (l != null) {
                        var p = loopPos
                        for (i in 0 until block) { buf[2 * i] = l[p]; buf[2 * i + 1] = l[p + 1]; p += 2; if (p >= l.size) p = 0 }
                        loopPos = p
                        _beat.value = p.toFloat() / l.size * loopBeats
                    }
                    val it = voices.entries.iterator()
                    while (it.hasNext()) {
                        val h = it.next().value
                        for (i in 0 until block) {
                            if (h.voice.done) break
                            var x = h.voice.next() * h.gain
                            if (h.release >= 0) { x *= max(0f, 1f - h.release / (0.25f * SR)); h.release++ }
                            buf[2 * i] += x; buf[2 * i + 1] += x
                        }
                        if (h.voice.done || h.release > 0.25f * SR) it.remove()
                    }
                    for (i in buf.indices) buf[i] = buf[i].coerceIn(-1f, 1f)
                    var off = 0
                    while (off < buf.size && running) { val n = t.write(buf, off, buf.size - off, AudioTrack.WRITE_BLOCKING); if (n < 0) throw IllegalStateException("write $n"); off += n }
                    // close the stream after ~20 s of silence to save battery
                    idle = if (voices.isEmpty() && l == null) idle + 1 else 0
                    if (idle > 20 * SR / block) break
                }
            } catch (e: Exception) { Log.e("MusicPlayer", "audio stopped", e) }
            synchronized(this) { if (threadGen == my) running = false; try { t.stop() } catch (_: Exception) {}; t.release(); if (track === t) track = null }
        }, "music-audio").apply { start() }
    }

    /** Starts a keyboard note; returns a key for [noteOff]. Sustained instruments ring until [noteOff]. */
    fun noteOn(instrument: String, pitch: Float, velocity: Float = 0.8f, maxSeconds: Float = 4f): Int {
        val inst = SeqRender.inst(instrument)
        val v = makeVoice(inst, pitch, maxSeconds, velocity, 0f, (pitch * 7).toInt())
        val k = synchronized(this) { nextKey++ }
        incoming.add(k to Held(v, inst.gain))
        ensure()
        return k
    }

    fun noteOff(key: Int) { releases.add(key) }

    /** Plays a short note (scale and chord previews). */
    fun preview(instrument: String, pitches: List<Float>, seconds: Float = 1f, stagger: Float = 0f) {
        if (stagger <= 0f) { pitches.forEach { p -> val k = noteOn(instrument, p, 0.7f, seconds); scheduleOff(k, seconds) }; return }
        renderer.execute {
            for (p in pitches) { val k = noteOn(instrument, p, 0.75f, stagger * 1.4f); scheduleOff(k, stagger * 1.2f); Thread.sleep((stagger * 1000).toLong()) }
        }
    }

    private val timer = Executors.newSingleThreadScheduledExecutor()
    private fun scheduleOff(k: Int, s: Float) { timer.schedule(Runnable { noteOff(k) }, (s * 1000).toLong(), java.util.concurrent.TimeUnit.MILLISECONDS) }

    /** Loops [s] (rendered in the background; called again when the sequence changes, keeps the playhead). */
    fun playLoop(s: Sequence) {
        val gen = ++renderGen
        _looping.value = true
        renderer.execute {
            if (gen != renderGen) return@execute
            val buf = try { SeqRender.renderLoop(s) { gen != renderGen } } catch (_: InterruptedException) { return@execute }
            if (gen != renderGen) return@execute
            val old = loop
            val frac = if (old != null && old.isNotEmpty()) loopPos.toFloat() / old.size else 0f
            loopBeats = s.lengthBeats
            loopPos = ((frac * buf.size / 2).toInt() * 2).coerceIn(0, buf.size - 2)
            loop = buf
            ensure()
        }
    }

    /** Re-renders the running loop after an edit. */
    fun update(s: Sequence) { if (_looping.value) playLoop(s) }

    fun stopLoop() { renderGen++; loop = null; loopPos = 0; _looping.value = false; _beat.value = 0f }

    fun release() { stopLoop(); running = false }
}
