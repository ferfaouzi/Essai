package com.aimusicmaster.app.remix.core

import java.io.File
import java.util.Properties
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One imported song in the remix studio, kept in its own folder:
 *   original.wav           the song at 44.1 kHz stereo (what "Before" plays)
 *   stems/<source>.wav     the six separated tracks
 *   notes/<source>.txt     notes (or drum hits) found on a track, computed once
 *   alt/<source>-<id>.wav  the track replayed with another instrument
 *   project.properties     title, file info, tempo and the mixer settings
 */
class RemixProject(val dir: File) {
    val original get() = File(dir, "original.wav")
    val stemsDir get() = File(dir, "stems")
    fun stem(name: String) = File(stemsDir, "$name.wav")
    fun notesFile(name: String) = File(dir, "notes/$name.txt")
    fun altFile(name: String, t: Timbre) = File(dir, "alt/$name-${t.id}.wav")
    val hasStems get() = SOURCES.all { stem(it).exists() }

    var title = ""
    var sourceName = ""
    var sourceBytes = 0L
    var durationSec = 0.0
    var bpm = 0.0
    val tracks = SOURCES.associateWith { Track(it) }.toMutableMap()

    class Track(val name: String) {
        var gain = 1f
        var muted = false
        var replacement: Timbre? = null
        var replacementGain = 1f
        /** Loudness of the separated track in dBFS (-100 = silent: nothing of that kind in the song). */
        var levelDb = -100f
        val audible get() = levelDb > -45f
        val changed get() = muted || replacement != null || gain != 1f
    }

    fun load(): RemixProject {
        val f = File(dir, "project.properties")
        if (!f.exists()) return this
        val p = Properties().apply { f.inputStream().use { load(it) } }
        title = p.getProperty("title", ""); sourceName = p.getProperty("source", "")
        sourceBytes = p.getProperty("bytes", "0").toLong(); durationSec = p.getProperty("duration", "0").toDouble()
        bpm = p.getProperty("bpm", "0").toDouble()
        for (t in tracks.values) {
            t.gain = p.getProperty("${t.name}.gain", "1").toFloat()
            t.muted = p.getProperty("${t.name}.muted", "false").toBoolean()
            t.replacement = p.getProperty("${t.name}.replacement")?.let { Timbre.byId(it) }
            t.replacementGain = p.getProperty("${t.name}.replacementGain", "1").toFloat()
            t.levelDb = p.getProperty("${t.name}.level", "-100").toFloat()
        }
        return this
    }

    fun save() {
        dir.mkdirs()
        val p = Properties()
        p["title"] = title; p["source"] = sourceName; p["bytes"] = sourceBytes.toString()
        p["duration"] = durationSec.toString(); p["bpm"] = bpm.toString()
        for (t in tracks.values) {
            p["${t.name}.gain"] = t.gain.toString(); p["${t.name}.muted"] = t.muted.toString()
            t.replacement?.let { p["${t.name}.replacement"] = it.id }
            p["${t.name}.replacementGain"] = t.replacementGain.toString()
            p["${t.name}.level"] = t.levelDb.toString()
        }
        val tmp = File(dir, "project.properties.tmp")
        tmp.outputStream().use { p.store(it, "remix project") }
        tmp.renameTo(File(dir, "project.properties"))
    }

    companion object {
        val SOURCES = OrtDemucs.SOURCES
    }
}

/** What to put in an export. */
enum class MixKind { FINAL, INSTRUMENTAL, VOCALS, ORIGINAL }

object Mixer {
    /**
     * Mixes the project's tracks into [out] (44.1 kHz stereo): each track is its separated stem, or its replacement
     * when one is chosen, times its gain. Every file has exactly the song's length, so all tracks stay in sync.
     * A gentle peak limiter keeps the sum from clipping.
     */
    fun mix(project: RemixProject, kind: MixKind, out: WavWriter, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        if (kind == MixKind.ORIGINAL) {
            WavReader(project.original).use { copy(it, out, progress) }
            return
        }
        val parts = ArrayList<Pair<WavReader, Float>>()
        try {
            for (t in project.tracks.values) {
                val vocal = t.name == "vocals"
                val use = when (kind) {
                    MixKind.FINAL -> !t.muted
                    MixKind.INSTRUMENTAL -> !vocal && !t.muted
                    MixKind.VOCALS -> vocal
                    MixKind.ORIGINAL -> false
                }
                if (!use) continue
                val r = t.replacement
                if (kind != MixKind.VOCALS && r != null && project.altFile(t.name, r).exists()) {
                    parts += WavReader(project.altFile(t.name, r)) to t.gain * t.replacementGain
                } else {
                    parts += WavReader(project.stem(t.name)) to (if (kind == MixKind.VOCALS) 1f else t.gain)
                }
            }
            val frames = WavReader(project.original).use { it.frames }
            val block = 44_100
            val acc = FloatArray(block * 2); val buf = FloatArray(block * 2)
            var pos = 0L
            var env = 0f
            while (pos < frames) {
                if (cancelled()) throw SeparationCancelled()
                val n = minOf(block.toLong(), frames - pos).toInt()
                java.util.Arrays.fill(acc, 0f)
                for ((r, g) in parts) {
                    r.read(pos, n, buf)
                    for (i in 0 until n * 2) acc[i] += buf[i] * g
                }
                if (kind != MixKind.VOCALS) for (i in 0 until n) {
                    val peak = maxOf(abs(acc[2 * i]), abs(acc[2 * i + 1]))
                    env = if (peak > env) peak else env * 0.99995f
                    if (env > 0.98f) { val g = 0.98f / env; acc[2 * i] *= g; acc[2 * i + 1] *= g }
                }
                out.write(acc, n)
                pos += n
                progress(pos.toFloat() / frames)
            }
        } finally {
            parts.forEach { it.first.close() }
        }
    }

    private fun copy(src: WavReader, out: WavWriter, progress: (Float) -> Unit) {
        val block = 44_100
        val buf = FloatArray(block * src.channels)
        var pos = 0L
        while (pos < src.frames) {
            val n = minOf(block.toLong(), src.frames - pos).toInt()
            src.read(pos, n, buf); out.write(buf, n); pos += n
            progress(pos.toFloat() / src.frames)
        }
    }

    /** RMS of a WAV (all channels), skipping near-silent blocks so sparse tracks are compared on their sound. */
    fun activeRms(file: File): Double = WavReader(file).use { r ->
        val block = 4410
        val buf = FloatArray(block * r.channels)
        var sum = 0.0; var count = 0L
        var pos = 0L
        while (pos < r.frames) {
            val n = minOf(block.toLong(), r.frames - pos).toInt()
            r.read(pos, n, buf)
            var s = 0.0
            for (i in 0 until n * r.channels) s += buf[i] * buf[i]
            val rms = sqrt(s / (n * r.channels))
            if (rms > 0.003) { sum += s; count += n.toLong() * r.channels }
            pos += n
        }
        if (count == 0L) 0.0 else sqrt(sum / count)
    }
}
