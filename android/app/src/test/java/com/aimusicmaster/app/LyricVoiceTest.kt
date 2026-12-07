package com.aimusicmaster.app

import com.aimusicmaster.app.local.offline.LyricVoice
import com.aimusicmaster.app.synth.Composer
import com.aimusicmaster.app.synth.Renderer
import com.aimusicmaster.app.synth.SR
import com.aimusicmaster.app.synth.SectionSpec
import com.aimusicmaster.app.synth.SongSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class LyricVoiceTest {
    /** 16-bit mono WAV like the TTS engines write: 0.2 s silence, 1 s tone, 0.3 s silence. */
    private fun wav(rate: Int): File {
        val n = (rate * 1.5).toInt()
        val pcm = ShortArray(n) { i ->
            val t = i.toDouble() / rate
            if (t in 0.2..1.2) (sin(2 * PI * 220 * t) * 12000).toInt().toShort() else 0
        }
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        pcm.forEach { bb.putShort(it) }
        return File.createTempFile("tts", ".wav").apply { writeBytes(bb.array()); deleteOnExit() }
    }

    @Test
    fun readsResamplesAndTrimsTtsOutput() {
        for (rate in listOf(16_000, 22_050, 24_000, 44_100)) {
            val x = LyricVoice.readWav(wav(rate))
            val sec = x.size.toDouble() / SR
            assertTrue("rate $rate: $sec s", sec in 0.95..1.1)
            assertTrue(x.maxOf { abs(it) } > 0.3f)
        }
    }

    @Test
    fun linesArePlacedInsideTheirSlot() {
        val track = FloatArray(SR * 4)
        val clip = FloatArray(SR * 2) { 0.5f }
        LyricVoice.mix(track, clip, SR, SR)          // clip longer than the slot: cut with a fade
        assertEquals(0f, track[SR - 1])
        assertEquals(0.5f, track[SR + SR / 2], 1e-6f)
        assertEquals(0f, track[2 * SR + 10])
        assertTrue(track[2 * SR - 1] < 0.05f)
    }

    @Test
    fun sectionBoundsCoverTheSongAndVoiceIsMixedIn() {
        val spec = SongSpec(
            sections = listOf(SectionSpec("Intro", "intro", 6000), SectionSpec("Verse 1", "verse", 12000, 2),
                SectionSpec("Chorus", "chorus", 12000, 2)),
            styles = listOf("pop"), bpm = 100, seed = 7,
        )
        val comp = Composer(spec).compose()
        assertEquals(4, comp.sectionBounds.size)
        assertEquals(0, comp.sectionBounds.first())
        assertTrue(comp.sectionBounds.zipWithNext().all { (a, b) -> b > a })
        assertTrue(comp.barSamples > 0)
        assertTrue(comp.sectionBounds.last() <= comp.totalSamples)

        fun rms(vocal: FloatArray?): Double {
            var sum = 0.0; var n = 0
            Renderer(comp, vocal).render({ buf, k -> for (i in 0 until k * 2) { sum += buf[i].toDouble() * buf[i]; n++ } })
            return sum / n
        }
        val voice = FloatArray(comp.totalSamples) { i -> if (i in comp.sectionBounds[1] until comp.sectionBounds[3]) (sin(i * 0.05) * 0.8).toFloat() else 0f }
        assertTrue(rms(voice) != rms(null))
    }
}
