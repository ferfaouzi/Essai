package com.aimusicmaster.app.singer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.aimusicmaster.app.remix.core.WavWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/**
 * "My voices": voices the singing model may imitate (timbre reference). Only two ways in, both with consent:
 * the user records their own voice, or imports a clip and confirms they are the singer or have the singer's
 * permission. Nothing leaves the phone.
 */
object VoiceLibrary {
    @Serializable
    data class Voice(
        val id: String,
        val name: String,
        val origin: String,          // recorded | imported
        val consentAt: Long,         // when the user confirmed the right to use this voice
        val consentText: String,
        val seconds: Double,
    )

    private fun dir(ctx: Context) = File(ctx.filesDir, "voices").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "voices.json")
    fun file(ctx: Context, id: String) = File(dir(ctx), "$id.wav")

    fun list(ctx: Context): List<Voice> = try {
        com.aimusicmaster.app.singer.core.SingerProject.JSON.decodeFromString(ListSerializer(Voice.serializer()), index(ctx).readText())
            .filter { file(ctx, it.id).exists() }
    } catch (_: Exception) { emptyList() }

    private fun save(ctx: Context, l: List<Voice>) {
        val tmp = File(dir(ctx), "voices.json.tmp")
        tmp.writeText(com.aimusicmaster.app.singer.core.SingerProject.JSON.encodeToString(ListSerializer(Voice.serializer()), l))
        tmp.renameTo(index(ctx))
    }

    /** Stores [wav44] (44.1 kHz) as a new voice. [consentText] is the exact sentence the user confirmed. */
    fun add(ctx: Context, wav44: File, name: String, origin: String, consentText: String, seconds: Double): Voice {
        val v = Voice("v" + System.currentTimeMillis(), name.ifBlank { "Voix" }.take(40), origin, System.currentTimeMillis(), consentText, seconds)
        wav44.copyTo(file(ctx, v.id), overwrite = true)
        save(ctx, list(ctx) + v)
        return v
    }

    fun delete(ctx: Context, id: String) {
        file(ctx, id).delete()
        save(ctx, list(ctx).filter { it.id != id })
    }
}

/**
 * Microphone recording to a 44.1 kHz mono WAV (own voice for "My voices", or a sung take over the music).
 * Runs on its own thread until [stop]; [level] gives the input level for the meter.
 */
class MicRecorder(private val out: File) {
    private val running = AtomicBoolean(false)
    @Volatile var level = 0f
        private set
    @Volatile var seconds = 0.0
        private set
    private var thread: Thread? = null
    @Volatile var error: String? = null
        private set

    @SuppressLint("MissingPermission")  // the screen asks for RECORD_AUDIO first
    fun start() {
        val sr = 44_100
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, 8192) * 2)
        if (rec.state != AudioRecord.STATE_INITIALIZED) { error = "mic"; rec.release(); return }
        running.set(true)
        thread = Thread {
            try {
                WavWriter(out, sr, 1).use { w ->
                    val buf = ShortArray(2048)
                    val f = FloatArray(2048)
                    rec.startRecording()
                    var frames = 0L
                    while (running.get()) {
                        val n = rec.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        var pk = 0f
                        for (i in 0 until n) { f[i] = buf[i] / 32768f; pk = max(pk, abs(f[i])) }
                        w.write(f, n)
                        frames += n
                        level = pk; seconds = frames / sr.toDouble()
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "mic"
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }.apply { name = "mic-recorder"; start() }
    }

    fun stop() {
        running.set(false)
        thread?.join(3000)
    }
}
