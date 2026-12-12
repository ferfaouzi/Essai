package com.aimusicmaster.app

import android.util.Log
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.daw.DawStore
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.music.MusicPlayer
import com.aimusicmaster.app.music.MusicStore
import com.aimusicmaster.app.music.core.MNote
import com.aimusicmaster.app.music.core.Melody
import com.aimusicmaster.app.music.core.Midi
import com.aimusicmaster.app.music.core.MusicScale
import com.aimusicmaster.app.music.core.SeqRender
import com.aimusicmaster.app.music.core.Sequence
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.ui.music.MusicEditor
import com.aimusicmaster.app.ui.music.MusicScreen
import com.aimusicmaster.app.ui.theme.AIMusicTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * The scale & melody editor on a real Android device: scales saved locally, creations with their original version,
 * MIDI export / import with quarter tones, audio render speed, live sound, sending a melody to the multitrack
 * studio (as a new track) and the MP3 export; then the five screens. Measurements in logcat (tag MusicTest).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class MusicDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) = Log.i("MusicTest", s)
    private fun secs(t0: Long) = "%.2f s".format((System.nanoTime() - t0) / 1e9)
    private val rast = MusicScale.BUILT_IN.first { it.name == "Maqâm Rast" }

    private fun melody(): Sequence {
        var s = Sequence(name = "Test Rast", bpm = 96f, bars = 4, scale = rast, instrument = "OUD", chordInstrument = "STRINGS")
        val degrees = listOf(0, 1, 2, 3, 4, 3, 2, 1, 2, 4, 5, 4, 2, 1, 0, 0)
        degrees.forEachIndexed { i, d -> s = Melody.add(s, MNote(start = i.toFloat(), length = 1f, pitch = rast.pitch(d, 4))) }
        return Melody.harmonize(s)
    }

    @Test
    fun a_engine() {
        log("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}")
        // ---- scales: a custom maqam with a moved quarter tone is saved and read back
        val mine = MusicStore.saveScale(ctx, rast.moveNote(6, 0.5f).withName("Rast test"))
        val back = MusicStore.customScales(ctx).first { it.id == mine.id }
        assertEquals(11f, back.steps[6], 0f)
        assertTrue(MusicStore.allScales(ctx).size >= MusicScale.BUILT_IN.size + 1)
        MusicStore.deleteScale(ctx, mine.id)
        assertTrue(MusicStore.customScales(ctx).none { it.id == mine.id })
        log("custom scale saved / read / deleted: OK")

        // ---- creation: autosave keeps the first version as the original
        val s = melody()
        MusicStore.save(ctx, s)
        val changed = Melody.changeScale(s, MusicScale.BUILT_IN.first { it.name == "Maqâm Hijaz" })
        MusicStore.save(ctx, changed)
        assertEquals(changed.notes.map { it.pitch }, MusicStore.load(ctx, s.id)!!.notes.map { it.pitch })
        assertEquals(s.notes.map { it.pitch }, MusicStore.original(ctx, s.id)!!.notes.map { it.pitch })
        log("creation saved, scale changed, original version kept: OK (${s.notes.size} notes)")

        // ---- MIDI export (Downloads) and import, quarter tones included
        var t0 = System.nanoTime()
        val (mid, uri) = MusicStore.exportMidi(ctx, s)
        val imported = Midi.read(mid.readBytes(), "back", rast)
        assertEquals(s.notes.map { it.pitch }.sorted(), imported.notes.map { it.pitch }.sorted())
        log("MIDI export ${mid.length()} bytes (in Downloads: ${uri != null}) and import with quarter tones: ${secs(t0)}")

        // ---- render speed
        t0 = System.nanoTime()
        val loop = SeqRender.renderLoop(s)
        val sec = loop.size / 2f / SR
        log("render of a ${"%.1f".format(sec)} s loop (oud + strings chords): ${secs(t0)}")
        assertTrue(loop.any { kotlin.math.abs(it) > 0.05f })

        // ---- live sound: keyboard note and the loop really play
        val k = MusicPlayer.noteOn("PIANO", 63.5f)
        Thread.sleep(300); MusicPlayer.noteOff(k)
        MusicPlayer.playLoop(s)
        val until = System.currentTimeMillis() + 8000
        while (MusicPlayer.beat.value < 1f && System.currentTimeMillis() < until) Thread.sleep(50)
        val b = MusicPlayer.beat.value
        MusicPlayer.release()
        assertTrue("loop playhead $b", b >= 1f)
        log("live keyboard note + loop playback: playhead reached beat ${"%.2f".format(b)}")

        // ---- to the multitrack studio: new project with the melody as a track
        t0 = System.nanoTime()
        val pid = MusicStore.sendToProject(ctx, s, null, 2)
        val p = DawStore.load(ctx, pid)
        assertEquals(1, p.tracks.size)
        val frames = p.sources.values.first().frames
        assertTrue("frames $frames", kotlin.math.abs(frames - 2 * s.lengthBeats * 60f / s.bpm * SR - 2 * SR) < SR / 10)
        assertEquals(96f, p.bpm, 0f)
        log("sent to a new multitrack project (2 loops = ${"%.1f".format(frames.toFloat() / SR)} s track): ${secs(t0)}")
        DawStore.delete(ctx, pid)

        // ---- MP3 export to Music + Library
        if (RemixStudio.mp3Encoder(ctx).exists()) {
            t0 = System.nanoTime()
            val (lib, mp3Uri) = MusicStore.exportAudio(ctx, s, 1)
            assertNotNull(lib)
            log("MP3 export (Music: ${mp3Uri != null}, Library id ${lib.take(8)}): ${secs(t0)}")
        } else log("MP3 export skipped: no MP3 encoder in this APK")
        MusicStore.delete(ctx, s.id)
        assertTrue(MusicStore.load(ctx, s.id) == null)
    }

    @Test
    fun b_screens() {
        MusicStore.list(ctx).filter { it.name.startsWith("Écran") }.forEach { MusicStore.delete(ctx, it.id) }
        MusicEditor.init(ctx)
        compose.runOnIdle {
            MusicEditor.selectScale(MusicScale.BUILT_IN[0])
            MusicEditor.newCreation("Écran gammes")
            MusicEditor.tab = 0
        }
        var opened: String? = null
        compose.setContent { AIMusicTheme { MusicScreen(onOpenDaw = { opened = it }) } }
        // Gammes: pick Hijaz, listen, edit (moves a note: becomes a custom scale), compare
        compose.onNodeWithTag("family_maqam").performClick()
        compose.onNodeWithTag("scale_Maqâm Hijaz").performClick()
        compose.waitForIdle()
        assertEquals("Maqâm Hijaz", MusicEditor.scale.name)
        compose.onNodeWithTag("listen_scale").performClick()
        compose.onNodeWithTag("edit_scale").performClick()
        compose.waitForIdle()
        if (!MusicEditor.scaleEditing.value) { log("edit panel did not open on the first tap"); compose.onNodeWithTag("edit_scale").performClick(); compose.waitForIdle() }
        assertTrue("edit panel", MusicEditor.scaleEditing.value)
        compose.onNodeWithTag("note_2").performClick()
        compose.waitForIdle()
        try {
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("note_down_q")).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) { compose.onRoot().printToLog("MusicTest"); throw e }
        compose.onNodeWithTag("note_down_q").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(!MusicEditor.scale.builtIn && MusicEditor.scale.steps[2] == 3.5f)
        val custom = MusicEditor.scale
        compose.onNodeWithTag("compare_pick").performScrollTo().performClick()
        compose.onNodeWithTag("compare_Maqâm Rast").performClick()
        compose.onNodeWithTag("compare_common").performScrollTo()
        MusicStore.deleteScale(ctx, custom.id)
        compose.runOnIdle { MusicEditor.reloadScales(); MusicEditor.selectScale(MusicScale.BUILT_IN[0]) }
        // Clavier: press a key and a pad, record two notes
        compose.onNodeWithTag("music_tab_keyboard").performClick()
        compose.onNodeWithTag("kb_record").performClick()
        compose.onNodeWithTag("piano_keyboard").performTouchInput { down(center); advanceEventTime(300); up() }
        compose.onNodeWithTag("pad_2").performScrollTo().performTouchInput { down(center); advanceEventTime(300); up() }
        compose.waitForIdle()
        compose.onNodeWithTag("kb_record").performClick()
        compose.waitForIdle()
        assertTrue("recorded ${MusicEditor.seq.notes.size}", MusicEditor.seq.notes.size >= 2)
        // Piano roll: tap the grid to add notes, undo / redo, quantize, BPM
        compose.onNodeWithTag("music_tab_roll").performClick()
        val before = MusicEditor.seq.notes.size
        compose.onNodeWithTag("piano_roll").performTouchInput { click(androidx.compose.ui.geometry.Offset(1000f, 40f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("piano_roll").performTouchInput { click(androidx.compose.ui.geometry.Offset(1300f, 200f)) }
        compose.waitForIdle()
        assertTrue("notes ${MusicEditor.seq.notes.size} vs $before", MusicEditor.seq.notes.size >= before + 1)
        val n = MusicEditor.seq.notes.size
        compose.onNodeWithTag("roll_undo").performClick(); compose.waitForIdle()
        assertEquals(n - 1, MusicEditor.seq.notes.size)
        compose.onNodeWithTag("roll_redo").performClick(); compose.waitForIdle()
        assertEquals(n, MusicEditor.seq.notes.size)
        compose.onNodeWithTag("roll_quantize").performScrollTo().performClick()
        compose.onNodeWithTag("bpm_up").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(105f, MusicEditor.seq.bpm, 0f)
        compose.onNodeWithTag("loop_play").performClick()
        Thread.sleep(1500)
        compose.onNodeWithTag("loop_play").performClick()
        // Accords: harmonize, then Hijaz colour, back to the original
        compose.onNodeWithTag("music_tab_chords").performClick()
        compose.onNodeWithTag("chord_0").performClick()
        compose.onNodeWithTag("harmonize").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(MusicEditor.seq.notes.any { it.voice == 1 })
        compose.onNodeWithTag("colour_oriental").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Maqâm Hijaz", MusicEditor.seq.scale.name)
        // Mes créations: listed, back to the original, send to a new multitrack project
        compose.onNodeWithTag("music_tab_creations").performClick()
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("creation_Écran gammes")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("creation_restore").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("send_to_daw").performScrollTo().performClick()
        compose.onNodeWithTag("send_new").performClick()
        compose.waitUntil(60_000) { opened != null }
        val p = DawStore.load(ctx, opened!!)
        assertEquals(1, p.tracks.size)
        DawStore.delete(ctx, p.id)
        MusicStore.delete(ctx, MusicEditor.seq.id)
        log("screens: scales, edit, compare, keyboard + recording, piano roll, chords, harmony, colour, creations, send to multitrack: OK")
    }

}
