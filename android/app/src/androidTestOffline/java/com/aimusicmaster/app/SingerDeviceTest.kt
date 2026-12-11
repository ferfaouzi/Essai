package com.aimusicmaster.app

import android.os.Bundle
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.remix.core.Mixer
import com.aimusicmaster.app.remix.core.WavReader
import com.aimusicmaster.app.singer.SingerStudio
import com.aimusicmaster.app.singer.core.SingerMix
import com.aimusicmaster.app.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * AI Singer on the device with the real engines (ACE-Step singing model, Demucs split), airplane mode:
 * lyrics -> sung song, Magic Replace of one line, replace all lyrics keeping the music, undo / redo, exports.
 * Files and the report go to the app's external files folder (pulled by tools/ci/singer-e2e.sh).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SingerDeviceTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val report = StringBuilder()

    private fun log(s: String) {
        Log.i("SingerTest", s); report.appendLine(s)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "[singer] $s\n") })
    }

    private fun backupExists(base: String): Boolean {
        val uri = android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
        ctx.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
            "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$base.%"), null)?.use { c ->
            val names = generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
            log("backup files: $names")
            return names.any { it.endsWith(".json") } && names.any { it.endsWith(".mp3") }
        }
        return false
    }

    private fun out(name: String) = File(ctx.getExternalFilesDir(null), name)

    private fun timed(what: String, block: () -> Unit): Long {
        val t0 = System.currentTimeMillis()
        var last = -1
        val watcher = Thread {
            try {
                while (true) {
                    Thread.sleep(15_000)
                    val j = SingerStudio.state.value.job ?: continue
                    val pct = (j.progress * 100).toInt()
                    if (pct != last) { last = pct; log("  $what ${pct}% ${j.stage} eta=${j.etaSec}") }
                }
            } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        try {
            SingerStudio.setJob(SingerStudio.Job(SingerStudio.Op.CREATE))
            block()
        } finally {
            watcher.interrupt()
            SingerStudio.setJob(null)
        }
        val s = (System.currentTimeMillis() - t0) / 1000
        log("$what: ${s}s")
        return s
    }

    private fun maxDiff(a: File, b: File, from: Double, to: Double): Float {
        val (x, sr) = SingerMix.mono(a, from, to - from)
        val (y, _) = SingerMix.mono(b, from, to - from)
        var m = 0f
        for (i in 0 until minOf(x.size, y.size)) m = maxOf(m, abs(x[i] - y[i]))
        assertTrue(sr == 44_100)
        return m
    }

    @Test
    fun lyricsToSongMagicReplaceReplaceLyricsExport() {
        SingerStudio.init(ctx)
        assertNull("engine ready", SingerStudio.unavailableReason(ctx))
        val never = { false }

        // the screen is there, next to the remix studio
        val studio = ctx.getString(R.string.tab_remix)
        rule.waitUntil(30_000) { rule.onAllNodesWithText(studio).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(studio).onFirst().performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tab_singer")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tab_singer").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("singer_screen")).fetchSemanticsNodes().isNotEmpty() }

        val lyrics = "[Verse]\nSous la lumière du soir qui tombe\nJe marche seul au bord de l'eau\n" +
            "Ton nom résonne comme une onde\nEt le vent chante tout là-haut\n\n[Chorus]\nReste avec moi jusqu'à l'aurore\nOn danse encore, on danse encore\n"
        SingerStudio.newProject(keepSettings = false)
        SingerStudio.edit { it.copy(title = "Test chant IA", lyrics = lyrics, styles = listOf("pop"), durationSec = 30, language = "fr", bpm = 100) }

        // 1) lyrics -> sung song
        timed("create (30 s song)") { SingerStudio.create(false, never) }
        val p = SingerStudio.state.value.project!!
        val v1 = p.version!!
        log("version 1: ${v1.op} ${"%.1f".format(v1.durationSec)}s bpm=${p.doc.detectedBpm} key=${p.doc.detectedKey}")
        val voiceDb = 20 * kotlin.math.log10(Mixer.activeRms(p.file(v1.vocals!!)))
        log("voice level ${"%.1f".format(voiceDb)} dBFS, karaoke lines=${v1.timing.size}: " + v1.timing.joinToString { "%.1f-%.1f".format(it.start, it.end) })
        assertTrue("a voice was sung", voiceDb > -40)
        assertEquals(6, v1.timing.size)
        SingerStudio.export(ctx, "final", 320, never).file.copyTo(out("singer-1-chanson.mp3"), true)

        // 1b) the song is saved in the Library (MP3 + safety copy in Documents) exactly as the worker does it
        val store = App.instance.local.store
        val singerSongsBefore = store.songs().count { it.source == "singer" }
        SingerStudio.saveToLibrary(ctx)
        val libId = SingerStudio.state.value.project!!.doc.libraryId
        assertTrue("library id stored in the project", libId != null)
        val entry = store.song(libId!!)!!
        log("library entry ${entry.title} ${entry.durationMs} ms ${entry.audioFile} backup=${entry.backupName}")
        assertEquals("singer", entry.source)
        assertTrue(entry.audioFile.endsWith(".mp3") && File(entry.audioFile).length() > 50_000)
        assertEquals(v1.durationSec * 1000, entry.durationMs.toDouble(), 1500.0)
        assertTrue("safety copy in Documents", entry.backupName != null && backupExists(entry.backupName!!))
        assertEquals(singerSongsBefore + 1, store.songs().count { it.source == "singer" })

        // 1c) full backup (.zip) and restore bring the song back exactly; storage figures are real
        val zip = java.io.ByteArrayOutputStream()
        val nSongs = com.aimusicmaster.app.library.DataManager.backup(ctx, zip)
        assertTrue(nSongs >= 1 && zip.size() > 50_000)
        store.deleteSong(libId)
        assertNull(store.song(libId))
        val rr = com.aimusicmaster.app.library.DataManager.restore(ctx, java.io.ByteArrayInputStream(zip.toByteArray()))
        log("backup zip ${zip.size()} bytes, restore: $rr")
        assertTrue(rr.added >= 1)
        val back = store.song(libId)!!
        assertEquals(entry.title, back.title); assertEquals(entry.durationMs, back.durationMs)
        assertEquals(File(entry.audioFile).name, File(back.audioFile).name); assertTrue(File(back.audioFile).length() > 50_000)
        val usage = com.aimusicmaster.app.library.DataManager.usage(ctx)
        log("storage: $usage")
        assertTrue(usage.songs > 50_000 && usage.singingEngine > 1_000_000_000L)

        // 2) Magic Replace: the chorus' first line gets new words, the rest stays
        val line = v1.timing[4]
        val t0 = (line.start - 0.15).coerceAtLeast(0.0); val t1 = line.end + 0.15
        val newLyrics = lyrics.replace("Reste avec moi jusqu'à l'aurore", "Chante avec moi sous les étoiles")
        timed("magic replace %.1f-%.1f s".format(t0, t1)) { SingerStudio.magic("lyrics", t0, t1, newLyrics, never) }
        val v2 = p.version!!
        assertEquals("magic_lyrics", v2.op)
        // a new version updates the same Library song (no duplicate), with the new audio
        SingerStudio.saveToLibrary(ctx)
        assertEquals(libId, SingerStudio.state.value.project!!.doc.libraryId)
        assertEquals(singerSongsBefore + 1, store.songs().count { it.source == "singer" })
        val entry2 = store.song(libId)!!
        assertTrue("audio replaced", entry2.audioFile != entry.audioFile && File(entry2.audioFile).exists() && !File(entry.audioFile).exists())
        assertTrue(backupExists(entry2.backupName!!))
        assertEquals("music untouched", v1.music, v2.music)
        val before = maxDiff(p.file(v1.vocals), p.file(v2.vocals!!), 0.0, (t0 - 0.2).coerceAtLeast(0.01))
        val after = maxDiff(p.file(v1.vocals), p.file(v2.vocals), t1 + 0.2, v1.durationSec)
        log("voice change outside the region: before=$before after=$after")
        assertTrue(before <= 2f / 32768 && after <= 2f / 32768)
        SingerStudio.export(ctx, "final", 320, never).file.copyTo(out("singer-2-magic-replace.mp3"), true)

        // 3) undo / redo
        SingerStudio.undo(); assertEquals(v1.id, p.version!!.id)
        SingerStudio.redo(); assertEquals(v2.id, p.version!!.id)

        // 4) all-new lyrics, same voice (identity lock), same music
        val other = "[Verse]\nDans les ruelles de Sidi Bou Saïd\nLe ciel est bleu comme ton regard\nLa mer murmure une mélodie\n" +
            "Je t'attendrai même s'il est tard\n\n[Chorus]\nViens danser jusqu'au matin\nPrends ma main, prends ma main\n"
        SingerStudio.edit { it.copy(lyrics = other, voice = it.voice.copy(keepCurrent = true)) }
        timed("replace lyrics") { SingerStudio.replace(false, never) }
        val v3 = p.version!!
        assertEquals("replace", v3.op); assertEquals(v1.music, v3.music)
        val v3db = 20 * kotlin.math.log10(Mixer.activeRms(p.file(v3.vocals!!)))
        log("new voice level ${"%.1f".format(v3db)} dBFS")
        assertTrue(v3db > -40)
        SingerStudio.export(ctx, "final", 320, never).file.copyTo(out("singer-3-nouvelles-paroles.mp3"), true)
        SingerStudio.export(ctx, "voice", 0, never).file.copyTo(out("singer-3-voix.wav"), true)

        // 5) vocal editor + mastering render (no crash, same length)
        SingerStudio.edit { it.copy(fx = it.fx.copy(pitch = 1f, vibrato = 0.4f, doubling = 0.5f, echo = 0.3f, reverb = 0.3f)) }
        timed("effects + mastering") { SingerStudio.preview(ctx, mastered = true) }
        val m = SingerStudio.preview(ctx, mastered = true)!!
        WavReader(m).use { r -> log("mastered preview ${"%.1f".format(r.durationSec)}s"); assertEquals(v3.durationSec, r.durationSec, 0.2) }
        // 6) lyric video (MP4 with H.264 + AAC, the song's length)
        timed("lyric video") { SingerStudio.exportVideo(ctx, never).file.copyTo(out("singer-4-video.mp4"), true) }
        val ex = android.media.MediaExtractor().apply { setDataSource(out("singer-4-video.mp4").absolutePath) }
        val mimes = (0 until ex.trackCount).map { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
        val vdur = (0 until ex.trackCount).maxOf { ex.getTrackFormat(it).getLong(android.media.MediaFormat.KEY_DURATION) } / 1e6
        ex.release()
        log("video tracks=$mimes duration=${"%.1f".format(vdur)}s size=${out("singer-4-video.mp4").length() / 1024} KB")
        assertTrue(mimes.any { it == "video/avc" } && mimes.any { it?.startsWith("audio/") == true })
        assertEquals(v3.durationSec, vdur, 1.0)
        log("ALL SINGER STEPS PASSED")
        out("singer-device-report.txt").writeText(report.toString())
    }
}
