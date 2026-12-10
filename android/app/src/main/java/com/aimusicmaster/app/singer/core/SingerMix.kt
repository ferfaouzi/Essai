package com.aimusicmaster.app.singer.core

import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.remix.core.WavWriter
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** Music style chip -> words the singing model understands (ACE-Step captions are English tags). */
object SingerStyles {
    data class Style(val id: String, val caption: String, val defaultBpm: Int)

    val ALL = listOf(
        Style("tunisian", "Tunisian pop, oud, qanun, darbuka, Tunisian dialect vocals, Maghreb", 105),
        Style("mezoued", "Tunisian mezoued, mezoued bagpipe, darbuka, bendir, festive popular Tunisian music", 115),
        Style("malouf", "Tunisian malouf, Andalusian classical Arabic music, oud, violin, qanun, nay", 90),
        Style("rai", "Algerian rai, synthesizer, darbuka, accordion, rai vocals, Maghreb dance", 110),
        Style("moroccan", "Moroccan chaabi, violin, loutar, bendir, festive Moroccan music", 120),
        Style("chaabi", "Algerian chaabi, mandole, banjo, qanun, darbuka", 105),
        Style("gnawa", "Gnawa, guembri bass, qraqeb castanets, hypnotic trance groove", 100),
        Style("egyptian", "Egyptian Arabic pop, Arabic strings, darbuka, qanun, maqam", 100),
        Style("khaliji", "Khaliji, Gulf Arabic pop, oud, hand claps, Arabic percussion", 100),
        Style("pop", "pop, catchy melody, modern polished production", 110),
        Style("ballad", "pop ballad, piano, strings, slow, heartfelt", 75),
        Style("rap", "hip hop, rap vocals, trap drums, 808 bass", 90),
        Style("rnb", "R&B, smooth groove, soulful vocals", 85),
        Style("dance", "dance pop, electronic, four on the floor, synth bass", 124),
        Style("rock", "rock, electric guitars, live drums", 120),
        Style("acoustic", "acoustic, guitar, intimate, warm", 95),
    )
    val byId = ALL.associateBy { it.id }

    val EMOTIONS = mapOf(
        "emotional" to "emotional", "powerful" to "powerful belting", "soft" to "soft gentle singing",
        "breathy" to "breathy intimate voice", "joyful" to "joyful", "sad" to "melancholic sad",
        "romantic" to "romantic", "energetic" to "energetic",
    )

    /** Caption for the singing model: styles, voice, mood; [choir] asks for backing vocals and answers. */
    fun caption(styles: List<String>, voice: VoiceChoice, choir: Boolean, instrumental: Boolean = false): String {
        val parts = ArrayList<String>()
        styles.mapNotNull { byId[it]?.caption }.ifEmpty { listOf(byId.getValue("pop").caption) }.forEach { parts += it }
        if (instrumental) {
            parts += "instrumental"
        } else {
            parts += if (voice.gender == "male") "male lead vocals" else "female lead vocals"
            voice.emotions.mapNotNull { EMOTIONS[it] }.forEach { parts += it }
            parts += "clear diction"
            if (choir || "choir" in voice.emotions) parts += "backing vocal harmonies, call and response choir"
        }
        return parts.joinToString(", ")
    }

    fun defaultBpm(styles: List<String>) = styles.firstNotNullOfOrNull { byId[it]?.defaultBpm } ?: 100
}

object SingerMix {
    /**
     * Music + voice into one 44.1 kHz stereo WAV (the longer of the two decides the length), with a gentle peak
     * catch so the sum never clips. Either part may be null or muted.
     */
    fun mix(music: File?, voice: File?, out: File, musicGain: Float, voiceGain: Float, progress: (Float) -> Unit = {},
            cancelled: () -> Boolean = { false }) {
        val parts = listOfNotNull(music?.takeIf { it.exists() && musicGain > 0f }?.let { WavReader(it) to musicGain },
            voice?.takeIf { it.exists() && voiceGain > 0f }?.let { WavReader(it) to voiceGain })
        try {
            val frames = parts.maxOfOrNull { it.first.frames } ?: 0L
            val tmp = File(out.path + ".tmp")
            WavWriter(tmp, 44_100, 2).use { w ->
                val block = 16384
                val acc = FloatArray(block * 2)
                val bufs = parts.map { FloatArray(block * it.first.channels) }
                var env = 0f
                var pos = 0L
                while (pos < frames) {
                    if (cancelled()) throw InterruptedException()
                    val n = minOf(block.toLong(), frames - pos).toInt()
                    java.util.Arrays.fill(acc, 0f)
                    for ((k, p) in parts.withIndex()) {
                        val (r, g) = p
                        val b = bufs[k]
                        r.read(pos, n, b)
                        val ch = r.channels
                        for (i in 0 until n) {
                            acc[2 * i] += b[i * ch] * g
                            acc[2 * i + 1] += b[i * ch + (if (ch > 1) 1 else 0)] * g
                        }
                    }
                    for (i in 0 until n) {
                        val pk = max(abs(acc[2 * i]), abs(acc[2 * i + 1]))
                        env = if (pk > env) pk else env * 0.99995f
                        if (env > 0.98f) { val g = 0.98f / env; acc[2 * i] *= g; acc[2 * i + 1] *= g }
                    }
                    w.write(acc, n)
                    pos += n
                    progress(pos.toFloat() / frames)
                }
            }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
        } finally {
            parts.forEach { it.first.close() }
        }
    }

    /** Sum of several WAVs (all 44.1 kHz) into one: used to rebuild the accompaniment from separated stems. */
    fun sum(files: List<File>, out: File) {
        val readers = files.map { WavReader(it) }
        try {
            val frames = readers.maxOf { it.frames }
            WavWriter(out, 44_100, 2).use { w ->
                val block = 16384
                val acc = FloatArray(block * 2)
                val bufs = readers.map { FloatArray(block * it.channels) }
                var pos = 0L
                while (pos < frames) {
                    val n = minOf(block.toLong(), frames - pos).toInt()
                    java.util.Arrays.fill(acc, 0f)
                    for ((k, r) in readers.withIndex()) {
                        r.read(pos, n, bufs[k])
                        val ch = r.channels
                        for (i in 0 until n) { acc[2 * i] += bufs[k][i * ch]; acc[2 * i + 1] += bufs[k][i * ch + (if (ch > 1) 1 else 0)] }
                    }
                    w.write(acc, n)
                    pos += n
                }
            }
        } finally {
            readers.forEach { it.close() }
        }
    }

    /** A WAV as mono floats at its own rate, or at most [maxSec] from [fromSec]. */
    fun mono(file: File, fromSec: Double = 0.0, maxSec: Double = 1e9): Pair<FloatArray, Int> = WavReader(file).use { r ->
        val start = (fromSec * r.sampleRate).toLong().coerceIn(0, r.frames)
        val n = minOf(r.frames - start, (maxSec * r.sampleRate).toLong()).toInt()
        val buf = FloatArray(n * r.channels)
        r.read(start, n, buf)
        FloatArray(n) { i -> var s = 0f; for (c in 0 until r.channels) s += buf[i * r.channels + c]; s / r.channels } to r.sampleRate
    }
}
