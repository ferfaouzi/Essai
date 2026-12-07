package com.aimusicmaster.app.local.offline

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.aimusicmaster.app.synth.SR
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Offline voice for the lyrics: the phone's own text-to-speech engine reads each line, and the lines are placed on
 * the bar lines of their section so the words follow the music. It is spoken, not sung. Only voices that work
 * without a network are used; when the phone has none for the song's language, the song is made without a voice.
 */
class LyricVoice(context: Context) {
    private val app = context.applicationContext

    /** One block of lyrics: its lines and where its section lies on the song's timeline, in samples. */
    class Block(val lines: List<String>, val start: Int, val end: Int)

    class Result(val track: FloatArray?, val voice: String, val reason: String)

    /**
     * Blocking; call off the main thread. [total] is the song length in samples, [barSamples] the bar length.
     * [progress] gets 0..1. Returns a mono track at [SR] or a null track with the reason.
     */
    fun render(
        blocks: List<Block>, language: String, gender: String, total: Int, barSamples: Int,
        progress: (Float) -> Unit, cancelled: () -> Boolean,
    ): Result {
        val lines = blocks.flatMap { it.lines }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return Result(null, "", "no_lyrics")
        val locale = localeFor(language)
        val work = File(app.cacheDir, "voice-" + System.nanoTime()).apply { mkdirs() }
        val found = openWithVoice(locale)
        if (found.first == null) {
            work.deleteRecursively()
            return Result(null, "", found.third)
        }
        val tts = found.first!!
        try {
            val voice = found.second!!
            tts.voice = voice
            tts.setPitch(if (gender == "female") 1.1f else if (gender == "male" || gender == "duet") 0.9f else 1f)
            val done = ConcurrentHashMap<String, Boolean>()
            val latches = ConcurrentHashMap<String, CountDownLatch>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) { done[id] = true; latches[id]?.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) { done[id] = false; latches[id]?.countDown() }
                override fun onError(id: String, code: Int) { done[id] = false; latches[id]?.countDown() }
            })
            var n = 0
            fun speak(text: String, rate: Float): FloatArray? {
                val id = "l${n++}"
                val f = File(work, "$id.wav")
                val latch = CountDownLatch(1)
                latches[id] = latch
                tts.setSpeechRate(rate)
                if (tts.synthesizeToFile(text, Bundle(), f, id) != TextToSpeech.SUCCESS) return null
                if (!latch.await(30, TimeUnit.SECONDS) || done[id] != true) return null
                return try { readWav(f) } catch (e: Exception) { null } finally { f.delete() }
            }

            val track = FloatArray(total)
            val cache = HashMap<String, FloatArray?>()
            var placed = 0
            var spoken = 0
            for (b in blocks) {
                val ls = b.lines.filter { it.isNotBlank() }
                if (ls.isEmpty()) continue
                val len = b.end - b.start
                // each line gets the same number of whole bars when possible
                val bars = max(1, len / max(1, barSamples))
                val perLine = if (bars >= ls.size) (bars / ls.size) * barSamples else len / ls.size
                for ((i, line) in ls.withIndex()) {
                    if (cancelled()) throw com.aimusicmaster.app.synth.RenderCancelled()
                    val slot = perLine - barSamples / 8
                    val key = "$line|$slot"
                    val clip = if (cache.containsKey(key)) cache[key] else {
                        val first = speak(line, 1f)
                        val fitted = if (first != null && first.size > slot && slot > 0) {
                            speak(line, min(1.8f, first.size.toFloat() / slot * 1.05f)) ?: first
                        } else first
                        cache[key] = fitted
                        fitted
                    }
                    spoken++
                    progress(spoken.toFloat() / lines.size)
                    if (clip == null) continue
                    val at = b.start + i * perLine + barSamples / 16
                    mix(track, clip, at, min(clip.size, max(0, min(slot, total - at))))
                    placed++
                }
            }
            if (placed == 0) return Result(null, voice.name, "tts_failed")
            normalize(track, 0.9f)
            return Result(track, voice.locale.toLanguageTag(), "")
        } finally {
            tts.shutdown()
            work.deleteRecursively()
        }
    }

    /** True when some installed engine has an offline voice for [locale]. Blocking. */
    fun hasVoice(locale: Locale): Boolean {
        val (tts, _, _) = openWithVoice(locale)
        tts?.shutdown()
        return tts != null
    }

    /**
     * The default engine first, then every other installed engine (a phone often has the maker's engine and
     * Google's, with different languages). Returns the open engine and its voice, or the reason there is none.
     */
    private fun openWithVoice(locale: Locale): Triple<TextToSpeech?, Voice?, String> {
        val first = open(null) ?: return Triple(null, null, "no_tts_engine")
        pickVoice(first, locale)?.let { return Triple(first, it, "") }
        val default = try { first.defaultEngine } catch (e: Exception) { null }
        val others = try { first.engines.map { it.name } } catch (e: Exception) { emptyList() }
        first.shutdown()
        for (name in others.filter { it != default }) {
            val tts = open(name) ?: continue
            pickVoice(tts, locale)?.let { return Triple(tts, it, "") }
            tts.shutdown()
        }
        return Triple(null, null, "no_offline_voice:${locale.language}")
    }

    private fun open(engine: String?): TextToSpeech? {
        val latch = CountDownLatch(1)
        var ok = false
        val listener = TextToSpeech.OnInitListener { status -> ok = status == TextToSpeech.SUCCESS; latch.countDown() }
        val tts = if (engine == null) TextToSpeech(app, listener) else TextToSpeech(app, listener, engine)
        if (!latch.await(15, TimeUnit.SECONDS) || !ok) {
            tts.shutdown()
            return null
        }
        return tts
    }

    companion object {
        fun localeFor(language: String): Locale = when (language) {
            "tn", "dz", "ma", "msa", "eg", "lb", "ar" -> Locale("ar")
            "fr" -> Locale.FRANCE
            else -> Locale.US
        }

        /** A voice of that language that is installed and needs no network. */
        fun pickVoice(tts: TextToSpeech, locale: Locale): Voice? {
            val all = try { tts.voices } catch (e: Exception) { null } ?: emptySet()
            val usable = all.filter {
                it.locale.language == locale.language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in (it.features ?: emptySet())
            }
            val preferred = if (locale.language == "ar") listOf("TN", "DZ", "MA", "EG", "SA", "") else listOf(locale.country)
            return usable.sortedWith(compareBy<Voice>(
                { v -> preferred.indexOf(v.locale.country).let { if (it < 0) 99 else it } },
                { v -> -v.quality },
                { v -> v.latency },
            )).firstOrNull()
        }

        /** PCM 16-bit or 8-bit WAV → mono float at [SR]. */
        fun readWav(f: File): FloatArray {
            RandomAccessFile(f, "r").use { raf ->
                val bytes = ByteArray(raf.length().toInt()).also { raf.readFully(it) }
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                require(bytes.size > 12 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE")
                var pos = 12
                var rate = 0; var ch = 1; var bits = 16
                var data = -1; var dataLen = 0
                while (pos + 8 <= bytes.size) {
                    val id = String(bytes, pos, 4)
                    val size = bb.getInt(pos + 4)
                    if (id == "fmt ") {
                        ch = bb.getShort(pos + 10).toInt()
                        rate = bb.getInt(pos + 12)
                        bits = bb.getShort(pos + 22).toInt()
                    } else if (id == "data") {
                        data = pos + 8
                        dataLen = if (size <= 0 || data + size > bytes.size) bytes.size - data else size
                        break
                    }
                    pos += 8 + size + (size and 1)
                }
                require(data > 0 && rate > 0 && ch > 0 && (bits == 16 || bits == 8))
                val frame = ch * bits / 8
                val frames = dataLen / frame
                val mono = FloatArray(frames)
                for (i in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        val o = data + i * frame + c * bits / 8
                        sum += if (bits == 16) bb.getShort(o) / 32768f else ((bytes[o].toInt() and 0xFF) - 128) / 128f
                    }
                    mono[i] = sum / ch
                }
                return trim(resample(mono, rate, SR))
            }
        }

        fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
            if (from == to || x.isEmpty()) return x
            val n = (x.size.toLong() * to / from).toInt()
            val out = FloatArray(n)
            val step = from.toDouble() / to
            for (i in 0 until n) {
                val p = i * step
                val j = p.toInt()
                val f = (p - j).toFloat()
                val a = x[min(j, x.size - 1)]
                val b = x[min(j + 1, x.size - 1)]
                out[i] = a + (b - a) * f
            }
            return out
        }

        /** Drops the silence the engine leaves before and after the words. */
        fun trim(x: FloatArray, threshold: Float = 0.01f): FloatArray {
            var a = 0
            while (a < x.size && abs(x[a]) < threshold) a++
            var b = x.size
            while (b > a && abs(x[b - 1]) < threshold) b--
            return if (a >= b) FloatArray(0) else x.copyOfRange(max(0, a - 200), min(x.size, b + 2000))
        }

        /** Adds [n] samples of [clip] at [at], with short fades so a cut line does not click. */
        fun mix(track: FloatArray, clip: FloatArray, at: Int, n: Int) {
            if (at < 0 || n <= 0) return
            val fade = min(SR / 50, n / 4)
            for (i in 0 until n) {
                val idx = at + i
                if (idx >= track.size) break
                val g = when {
                    i < fade -> i.toFloat() / fade
                    i >= n - fade && n < clip.size -> (n - i).toFloat() / fade
                    else -> 1f
                }
                track[idx] += clip[i] * g
            }
        }

        fun normalize(x: FloatArray, peak: Float) {
            var m = 0f
            for (v in x) m = max(m, abs(v))
            if (m < 1e-4f) return
            val g = peak / m
            for (i in x.indices) x[i] *= g
        }
    }
}
