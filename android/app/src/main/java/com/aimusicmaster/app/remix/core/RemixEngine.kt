package com.aimusicmaster.app.remix.core

import java.io.File

/**
 * The remix studio's work, without Android: import, stem separation, instrument replacement and mixing.
 * Model files: htdemucs_6s.onnx (separation), nmp.onnx (notes), GeneralUser-GS.sf2 (instrument samples).
 */
class RemixEngine(
    private val demucsModel: File,
    private val notesModel: File,
    private val soundFont: File,
    private val threads: Int,
) {
    private val sf: SoundFont by lazy { SoundFont(soundFont) }

    /** Converts any WAV (rate, channels) into the project's 44.1 kHz stereo original and measures its tempo. */
    fun importWav(src: File, project: RemixProject, progress: (Float) -> Unit = {}) {
        project.dir.mkdirs()
        WavReader(src).use { r ->
            WavWriter(project.original, 44_100, 2).use { w ->
                Resampler(r.sampleRate, 44_100).process(r, w, stereo = true, progress = { progress(it * 0.8f) })
            }
        }
        WavReader(project.original).use { project.durationSec = it.durationSec }
        project.bpm = Tempo.bpm(Tempo.envelope(mono22k(project.original)))
        progress(1f)
        project.save()
    }

    /** Splits the song into vocals, drums, bass, guitar, piano and other instruments. */
    fun separate(project: RemixProject, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        val tmp = File(project.dir, "stems.tmp")
        tmp.deleteRecursively()
        OrtDemucs(demucsModel, threads).use { net ->
            WavReader(project.original).use { src -> DemucsSeparator(net).separate(src, tmp, progress, cancelled) }
        }
        project.stemsDir.deleteRecursively()
        if (!tmp.renameTo(project.stemsDir)) throw java.io.IOException("cannot store the separated tracks")
        File(project.dir, "notes").deleteRecursively()
        File(project.dir, "alt").deleteRecursively()
        for (t in project.tracks.values) {
            val rms = Mixer.activeRms(project.stem(t.name))
            t.levelDb = if (rms > 0) (20 * kotlin.math.log10(rms)).toFloat() else -100f
            t.replacement = null; t.muted = false; t.gain = 1f
        }
        project.save()
    }

    /**
     * Replays track [stem] with [timbre]: its notes (or drum hits) are found once, then played by the new
     * instrument at the same times, pitches and strengths, over exactly the song's length. The new track is
     * matched in loudness to the original one.
     */
    fun replace(project: RemixProject, stem: String, timbre: Timbre,
                progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): File {
        val stemFile = project.stem(stem)
        val frames = WavReader(stemFile).use { it.frames }
        val out = project.altFile(stem, timbre)
        out.parentFile?.mkdirs()
        val renderer = NoteRenderer(if (timbre.usesSoundFont) sf else null)
        val tmp = File(out.path + ".tmp")
        if (timbre.drums) {
            val hits = drumHits(project, stem, progress = { progress(it * 0.5f) })
            WavWriter(tmp, 44_100, 2).use { w ->
                renderer.renderHits(hits, timbre, frames, w, { progress(0.5f + it * 0.45f) }, cancelled)
            }
        } else {
            val notes = notes(project, stem, progress = { progress(it * 0.6f) }, cancelled = cancelled)
            WavWriter(tmp, 44_100, 2).use { w ->
                renderer.renderNotes(notes, timbre, frames, w, { progress(0.6f + it * 0.35f) }, cancelled)
            }
        }
        tmp.renameTo(out)
        val orig = Mixer.activeRms(stemFile)
        val now = Mixer.activeRms(out)
        val t = project.tracks.getValue(stem)
        t.replacement = timbre
        t.replacementGain = if (now > 0 && orig > 0) (orig / now).toFloat().coerceIn(0.05f, 8f) else 1f
        project.save()
        progress(1f)
        return out
    }

    /** The notes of a separated track (cached in notes/<stem>.txt). */
    fun notes(project: RemixProject, stem: String, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }): List<Note> {
        val cache = project.notesFile(stem)
        if (cache.exists()) return cache.readLines().filter { it.isNotBlank() }.map {
            val p = it.split('\t'); Note(p[0].toDouble(), p[1].toDouble(), p[2].toFloat(), p[3].toFloat())
        }
        val audio = mono22k(project.stem(stem))
        progress(0.1f)
        val (lo, hi) = if (stem == "bass") 24 to 67 else 28 to 108
        val notes = OrtBasicPitch(notesModel, threads).use { net ->
            NoteTranscriber(net).transcribe(audio, minMidi = lo, maxMidi = hi, progress = { progress(0.1f + it * 0.9f) },
                cancelled = cancelled)
        }
        cache.parentFile?.mkdirs()
        cache.writeText(notes.joinToString("\n") { "${it.start}\t${it.end}\t${it.pitch}\t${it.velocity}" })
        return notes
    }

    fun drumHits(project: RemixProject, stem: String, progress: (Float) -> Unit = {}): List<DrumHit> {
        val cache = project.notesFile("$stem-hits")
        if (cache.exists()) return cache.readLines().filter { it.isNotBlank() }.map {
            val p = it.split('\t'); DrumHit(p[0].toDouble(), DrumHit.Kind.valueOf(p[1]), p[2].toFloat())
        }
        val hits = DrumTranscriber.hits(mono22k(project.stem(stem)))
        cache.parentFile?.mkdirs()
        cache.writeText(hits.joinToString("\n") { "${it.time}\t${it.kind}\t${it.strength}" })
        progress(1f)
        return hits
    }

    /** One tap "oriental": every audible track except the voice is replayed with an oriental instrument. */
    fun orientalize(project: RemixProject, progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        val todo = Timbre.ORIENTAL_PRESET.filter { (stem, _) -> project.tracks.getValue(stem).audible }
        for ((i, e) in todo.entries.withIndex()) {
            replace(project, e.key, e.value, { progress((i + it) / todo.size) }, cancelled)
        }
    }

    companion object {
        /** A WAV as 22.05 kHz mono floats (what the note and tempo analyses use). */
        fun mono22k(file: File): FloatArray {
            val tmp = File(file.path + ".22k.tmp")
            try {
                WavReader(file).use { r -> WavWriter(tmp, 22_050, 1, float32 = true).use { w -> Resampler(r.sampleRate, 22_050).process(r, w, mono = true) } }
                return WavReader(tmp).use { r -> FloatArray(r.frames.toInt()).also { r.read(0, r.frames.toInt(), it) } }
            } finally {
                tmp.delete()
            }
        }
    }
}
