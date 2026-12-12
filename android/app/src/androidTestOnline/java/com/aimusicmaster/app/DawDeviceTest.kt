package com.aimusicmaster.app

import android.Manifest
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Debug
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.daw.DawSession
import com.aimusicmaster.app.daw.DawStore
import com.aimusicmaster.app.daw.ExportFormat
import com.aimusicmaster.app.daw.core.Edit
import com.aimusicmaster.app.daw.core.FxType
import com.aimusicmaster.app.daw.core.Render
import com.aimusicmaster.app.daw.core.SR
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.ui.daw.DawEditor
import com.aimusicmaster.app.ui.daw.DawProjects
import com.aimusicmaster.app.ui.theme.AIMusicTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * The multitrack studio on a real Android device: imports (MP3 + MP4 video), editing with undo / redo, every effect,
 * real-time playback, microphone recording, track merging, tempo / key changes, voice / instrument separation (when the
 * APK has the separator) and every export format, decoded back by Android; then the screens themselves.
 * Measurements go to logcat (tag DawTest) and to files/daw-device-report.txt.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DawDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) {
        Log.i("DawTest", s)
        File(ctx.getExternalFilesDir(null), "daw-device-report.txt").appendText(s + "\n")
    }
    private fun secs(t0: Long) = "%.2f s".format((System.nanoTime() - t0) / 1e9)
    private fun mem() = "Java ${Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576 }} MB, native " +
        "${Debug.getNativeHeapAllocatedSize() / 1048576} MB"

    private fun asset(name: String): File {
        val f = File(ctx.cacheDir, name)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    private fun await() = runBlocking { DawSession.awaitJob() }
    private fun p() = DawSession.project!!

    private fun tracks(f: File): Pair<Int, Int> {
        val ex = MediaExtractor(); ex.setDataSource(f.absolutePath)
        var a = 0; var v = 0
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) a++ else if (m.startsWith("video/")) v++
        }
        ex.release()
        return a to v
    }

    @Test
    fun a_engineFlow() {
        File(ctx.getExternalFilesDir(null), "daw-device-report.txt").delete()
        log("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}, " +
            "${Runtime.getRuntime().availableProcessors()} cores")
        DawSession.init(ctx)
        val proj = DawStore.create(ctx, "Test multipiste")
        DawSession.open(proj.id)

        // ---- import MP3
        var t0 = System.nanoTime()
        DawSession.import(Uri.fromFile(asset("song20s.mp3")))
        await()
        assertEquals(1, p().tracks.size)
        val songClip = p().tracks[0].clips.single()
        assertEquals(20.0, songClip.length.toDouble() / SR, 0.1)
        log("import MP3 20 s: ${secs(t0)}")

        // ---- import MP4 video (its sound becomes a track, the video is kept)
        t0 = System.nanoTime()
        DawSession.seek(0)
        DawSession.import(Uri.fromFile(asset("clip8s.mp4")))
        await()
        assertEquals(2, p().tracks.size)
        assertNotNull(p().videoFile)
        assertTrue(File(p().videoFile!!).exists())
        assertEquals(8.0, p().tracks[1].clips.single().length.toDouble() / SR, 0.15)
        log("import MP4 8 s (audio extracted, video kept): ${secs(t0)}")

        // ---- editing + undo / redo
        DawSession.seek(5L * SR)
        DawSession.select(songClip.id)
        DawSession.splitAtPlayhead()
        assertEquals(2, p().tracks[0].clips.size)
        val right = DawSession.ui.value.selectedClip!!
        DawSession.moveClip(right, 6L * SR, null)
        assertEquals(6L * SR, p().clip(right)!!.second.start)
        DawSession.copy(); DawSession.select(null, p().tracks[1].id); DawSession.seek(10L * SR); DawSession.paste()
        assertEquals(2, p().tracks[1].clips.size)
        DawSession.undo(); assertEquals(1, p().tracks[1].clips.size)
        DawSession.redo(); assertEquals(2, p().tracks[1].clips.size)
        DawSession.undo(); DawSession.undo(); DawSession.undo()
        assertEquals(1, p().tracks[0].clips.size)                         // back to the uncut song
        DawSession.redo(); DawSession.redo()
        assertEquals(2, p().tracks[0].clips.size)
        DawSession.select(p().tracks[0].clips[1].id)
        DawSession.cut(); assertEquals(1, p().tracks[0].clips.size)
        DawSession.paste(); assertEquals(2, p().tracks[0].clips.size)
        DawSession.duplicateSelected(); assertEquals(3, p().tracks[0].clips.size)
        DawSession.deleteSelected(); assertEquals(2, p().tracks[0].clips.size)
        DawSession.setClip(p().tracks[0].clips[0].id, "fade") { it.copy(fadeIn = SR.toLong(), gainDb = -3f) }
        log("split / move / copy / paste / cut / duplicate / delete / undo / redo: OK")

        // ---- mixer + every effect (track) + mastering (master)
        val t1 = p().tracks[0].id
        DawSession.setTrack(t1, "vol") { it.copy(volumeDb = -2f, pan = -0.3f) }
        for (type in FxType.MENU) DawSession.addFx(t1, type)
        DawSession.addFx(p().tracks[1].id, FxType.AUTOTUNE)
        DawSession.addFx(null, FxType.MASTERING)
        assertEquals(FxType.MENU.size, p().tracks[0].fx.size)

        // ---- real-time playback (all effects running)
        DawSession.seek(0)
        DawSession.play()
        Thread.sleep(3000)
        val heard = DawSession.position.value
        val meters = DawSession.meters.value
        DawSession.pause()
        log("playback 3 s with ${FxType.MENU.size + 2} effects: playhead at ${"%.2f".format(heard.toDouble() / SR)} s, meters $meters")
        assertTrue("playhead did not move ($heard)", heard > SR)
        assertTrue("no level on the master", (meters["master"]?.first ?: 0f) > 0.001f)

        // offline render speed of this heavy mix (every effect on one track)
        t0 = System.nanoTime()
        val frames = Render.mixdown(p(), { DawSession.cache.get(it) }, { _, _ -> })
        val sec = (System.nanoTime() - t0) / 1e9
        log("render ${"%.1f".format(frames.toDouble() / SR)} s with every effect: ${"%.2f".format(sec)} s (" +
            "${"%.1f".format(frames.toDouble() / SR / sec)}x real time), ${mem()}")

        // remove the heavy chain again (one undo per effect is not needed: remove directly)
        for (s in p().tracks[0].fx.toList()) if (s.type !in setOf(FxType.EQ10, FxType.COMPRESSOR, FxType.REVERB)) DawSession.removeFx(t1, s.id)
        assertEquals(3, p().tracks[0].fx.size)

        // ---- microphone recording (emulator: virtual microphone)
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx.packageName, Manifest.permission.RECORD_AUDIO)
        val before = p().tracks.size
        DawSession.seek(2L * SR)
        DawSession.record("Voix")
        Thread.sleep(2500)
        assertTrue(DawSession.ui.value.recording)
        DawSession.stop()
        await()
        val voice = p().tracks.firstOrNull { it.name == "Voix" }
        assertNotNull("no voice track", voice)
        assertEquals(before + 1, p().tracks.size)
        val take = voice!!.clips.single()
        log("recording: take of ${"%.2f".format(take.length.toDouble() / SR)} s placed at ${"%.2f".format(take.start.toDouble() / SR)} s")
        assertTrue(take.length > SR)

        // ---- tempo and key (clip), then merge two tracks
        t0 = System.nanoTime()
        DawSession.select(p().tracks[1].clips[0].id)
        val len0 = p().tracks[1].clips[0].length
        DawSession.process(false, 1.25, 0.0); await()
        assertEquals(len0 / 1.25, p().tracks[1].clips[0].length.toDouble(), SR * 0.02)
        DawSession.process(false, 1.0, 2.0); await()
        log("tempo x1.25 and key +2 on a clip: ${secs(t0)}")
        t0 = System.nanoTime()
        DawSession.merge(listOf(p().tracks[1].id, voice.id), "Fusion"); await()
        assertTrue(p().tracks.any { it.name == "Fusion" })
        log("merge 2 tracks: ${secs(t0)}")

        // ---- separation (when the APK carries the separator)
        if (RemixStudio.available(ctx)) {
            t0 = System.nanoTime()
            val n = p().tracks.size
            DawSession.select(p().tracks[0].clips[0].id)          // first 5 s of the song
            DawSession.separate(mapOf("vocals" to "Voix IA", "drums" to "Batterie", "bass" to "Basse", "guitar" to "Guitare",
                "piano" to "Piano", "other" to "Autres"))
            await()
            log("separation of a 5 s clip: ${secs(t0)}, ${p().tracks.size - n} new tracks, ${mem()}")
            assertTrue(p().tracks.size - n >= 2)
            assertTrue(p().tracks[0].mute)
        } else log("separation: skipped (no separator in this APK)")

        // ---- exports, decoded back by Android
        val formats = ExportFormat.entries.filter { it != ExportFormat.MP3 || RemixStudio.mp3Encoder(ctx).exists() }
        val len = p().length.toDouble() / SR
        for (f in formats) {
            t0 = System.nanoTime()
            DawSession.export(f, 192, toLibrary = f == ExportFormat.MP3)
            await()
            val e = DawSession.ui.value.lastExport
            assertNotNull("export $f", e)
            assertTrue(e!!.name.endsWith(f.ext))
            val info = AudioTools.info(e.file)
            val (a, v) = tracks(e.file)
            log("export $f: ${e.file.length() / 1024} KB, ${"%.2f".format(info.durationMs / 1000.0)} s, ${info.sampleRate} Hz, " +
                "$a audio + $v video tracks, saved ${e.uri != null}, ${secs(t0)}")
            assertEquals(1, a)
            if (f == ExportFormat.MP4) {
                assertEquals(1, v)
                assertEquals(8.0, info.durationMs / 1000.0, 0.6)
            } else assertTrue("duration ${info.durationMs} vs $len", info.durationMs / 1000.0 >= len - 0.3)
            File(ctx.getExternalFilesDir(null), "daw-export.${f.ext}").let { e.file.copyTo(it, overwrite = true) }
            if (f == ExportFormat.MP3) assertNotNull("not in the Library", e.libraryId)
        }

        // ---- saved and reloaded
        val id = p().id
        DawSession.close()
        val back = DawStore.load(ctx, id)
        assertTrue(back.tracks.size >= if (RemixStudio.available(ctx)) 4 else 2)
        assertTrue(Edit.unusedSources(back).isEmpty())
        log("project saved and reloaded: ${back.tracks.size} tracks, ${back.sources.size} sources")
    }

    @Test
    fun b_screens() {
        DawSession.init(ctx)
        DawStore.list(ctx).filter { it.name == "Écran" || it.name == "Screen" }.forEach { DawStore.delete(ctx, it.id) }
        val opened = mutableStateOf<String?>(null)
        val editing = mutableStateOf(false)
        compose.setContent {
            AIMusicTheme {
                val id = opened.value
                if (id != null && editing.value) DawEditor(projectId = id, onBack = {}) else DawProjects(onOpen = { opened.value = it })
            }
        }
        compose.onNodeWithTag("daw_new").performClick()
        compose.onNodeWithTag("new_project_name").performTextReplacement("Écran")
        compose.onNodeWithTag("new_project_ok").performClick()
        compose.waitUntil(10_000) { opened.value != null }
        // a track with the song, then the editor
        DawSession.import(Uri.fromFile(asset("song20s.mp3"))); await()
        compose.runOnIdle { editing.value = true }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("lanes")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("play").performClick()
        Thread.sleep(1500)
        compose.onNodeWithTag("play").performClick()
        assertTrue(DawSession.position.value > SR / 2)
        compose.onNodeWithTag("stop").performClick()
        compose.onNodeWithTag("stop").performClick()
        compose.waitForIdle()
        assertEquals(0L, DawSession.position.value)
        compose.onNodeWithTag("tool_add_track").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(2, p().tracks.size)
        compose.onNodeWithTag("undo").performClick(); compose.waitForIdle()
        assertEquals(1, p().tracks.size)
        compose.onNodeWithTag("redo").performClick(); compose.waitForIdle()
        assertEquals(2, p().tracks.size)
        // split the song at 4 s with the tool
        DawSession.seek(4L * SR); DawSession.select(p().tracks[0].clips[0].id)
        compose.onNodeWithTag("tool_split").performScrollTo().performClick(); compose.waitForIdle()
        assertEquals(2, p().tracks[0].clips.size)
        compose.onNodeWithTag("tool_zoom_in").performScrollTo().performClick()
        compose.onNodeWithTag("tool_taller").performScrollTo().performClick()
        // effects panel from the track header: add an EQ and a reverb
        compose.onNodeWithTag("fx_${p().tracks[0].name}").performClick()
        compose.onNodeWithTag("add_fx_EQ10").performClick()
        compose.onNodeWithTag("fx_add").performScrollTo().performClick()
        compose.onNodeWithTag("add_fx_REVERB").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(FxType.EQ10, FxType.REVERB), p().tracks[0].fx.map { it.type })
        compose.onNodeWithTag("fx_on_REVERB").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(!p().tracks[0].fx[1].enabled)
        compose.onNodeWithTag("panel_close").performClick()
        // mixer: mute, solo
        compose.onNodeWithTag("tab_mixer").performClick()
        compose.onNodeWithTag("mix_mute_${p().tracks[0].name}").performClick(); compose.waitForIdle()
        assertTrue(p().tracks[0].mute)
        compose.onNodeWithTag("mix_mute_${p().tracks[0].name}").performClick()
        compose.onNodeWithTag("mix_fx_master").performClick()
        compose.onNodeWithTag("add_fx_MASTERING").performClick(); compose.waitForIdle()
        assertEquals(1, p().masterFx.size)
        compose.onNodeWithTag("panel_close").performClick()
        compose.onNodeWithTag("tab_tracks").performClick()
        // export WAV from the screen
        compose.onNodeWithTag("export").performClick()
        compose.onNodeWithTag("format_WAV").performClick()
        compose.onNodeWithTag("export_go").performClick()
        compose.waitUntil(60_000) { compose.onAllNodes(hasTestTag("export_done")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(DawSession.ui.value.lastExport!!.file.length() > 1_000_000)
        log("screens: new project, play / stop, add track, undo / redo, split, zoom, effects, mixer, export WAV: OK")
        DawSession.close()
    }
}
