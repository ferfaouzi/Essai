package com.aimusicmaster.app.local.offline

import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.Section
import com.aimusicmaster.app.synth.Composer
import com.aimusicmaster.app.synth.Renderer
import com.aimusicmaster.app.synth.SR
import com.aimusicmaster.app.synth.SectionSpec
import com.aimusicmaster.app.synth.SongSpec
import java.io.File

/**
 * Local music engine: composes an arrangement for the song's sections (style, tempo, key/maqam, instruments) and
 * renders it to an AAC/M4A file on the phone. Real synthesis, no samples, no network. No sung vocals: the melody
 * is played by the lead instrument, and [LyricVoice] can add the phone's spoken voice reading the lyrics.
 */
object SynthRenderer {
    const val PROVIDER = "on-device-synth"
    const val EXT = "m4a"

    fun spec(plan: List<Section>, s: MusicSettingsDto, seed: Int, melody: Boolean, defaultBpm: Int): SongSpec = SongSpec(
        sections = plan.map { SectionSpec(it.name, it.kind, it.durationMs, it.lines.size) },
        styles = s.styles,
        instruments = s.instruments,
        bpm = (s.bpm ?: defaultBpm).coerceIn(60, 200),
        key = s.key,
        mood = s.mood,
        intensity = s.musicIntensity,
        seed = seed,
        melody = melody,
    )

    /** Blocking. [progress] gets 0..1, [cancelled] is polled between blocks. */
    fun render(
        spec: SongSpec, dest: File, progress: (Float) -> Unit, cancelled: () -> Boolean,
        voice: ((com.aimusicmaster.app.synth.Composition) -> FloatArray?)? = null,
    ) {
        val comp = Composer(spec).compose()
        val vocal = voice?.invoke(comp)
        dest.parentFile?.mkdirs()
        var ok = false
        try {
            AudioTools.AacWriter(dest, SR, 2, 192_000).use { w ->
                Renderer(comp, vocal).render({ buf, n -> w.writeInterleaved(buf, n * 2) }, progress, cancelled)
            }
            ok = true
        } finally {
            if (!ok) dest.delete()
        }
    }
}
