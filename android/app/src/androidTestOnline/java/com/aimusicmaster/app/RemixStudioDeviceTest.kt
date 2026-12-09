package com.aimusicmaster.app

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Debug
import android.util.Log
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.remix.RemixStudio
import com.aimusicmaster.app.remix.RemixWorker
import com.aimusicmaster.app.remix.core.MixKind
import com.aimusicmaster.app.remix.core.Mixer
import com.aimusicmaster.app.remix.core.RemixEngine
import com.aimusicmaster.app.remix.core.Tempo
import com.aimusicmaster.app.remix.core.Timbre
import com.aimusicmaster.app.ui.remix.RemixScreen
import com.aimusicmaster.app.ui.theme.AIMusicTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.abs

/**
 * The remix studio on a real Android device with the real engine files of the APK: a 20 s sung song (MP3) is
 * imported, separated into 6 tracks, two instruments are changed, the remix is exported as MP3 / WAV into the Music
 * folder and decoded back by Android; then the screen itself (buttons, before / after, instrument dialog).
 * Measurements go to logcat (tag RemixTest) and to files/remix-device-report.txt.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RemixStudioDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val report = StringBuilder()
    private fun log(s: String) { Log.i("RemixTest", s); report.appendLine(s) }
    private fun secs(t0: Long) = "%.1f s".format((System.nanoTime() - t0) / 1e9)
    private fun mem() = "Java ${Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576 }} MB, " +
        "native ${Debug.getNativeHeapAllocatedSize() / 1048576} MB, peak RSS " +
        (File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM") }?.substringAfter(':')?.trim() ?: "?")

    @Test
    fun a_fullStudioFlowOnTheDevice() {
        Assume.assumeTrue("remix engine files not in this APK", RemixStudio.available(ctx))
        RemixStudio.init(ctx)
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val mp3 = File(ctx.cacheDir, "song20s.mp3")
        testCtx.assets.open("song20s.mp3").use { i -> mp3.outputStream().use { i.copyTo(it) } }
        val never = { false }

        var t0 = System.nanoTime()
        RemixStudio.import(ctx, Uri.fromFile(mp3), never)
        val p = RemixStudio.state.value.project!!
        log("import MP3: ${"%.2f".format(p.durationSec)} s, ${p.sourceBytes / 1024} KB, ${"%.1f".format(p.bpm)} BPM, ${secs(t0)}")
        assertEquals("song20s", p.title)
        assertEquals(20.0, p.durationSec, 0.1)
        assertTrue(p.bpm in 60.0..200.0)

        t0 = System.nanoTime()
        RemixStudio.separate(ctx, never)
        log("separation (${RemixStudio.threads()} threads): ${secs(t0)}, ${mem()}")
        assertTrue(p.hasStems)
        for (t in p.tracks.values) log("  ${t.name}: ${"%.1f".format(t.levelDb)} dBFS")
        assertTrue(p.tracks.getValue("vocals").audible && p.tracks.getValue("drums").audible)

        val melodic = listOf("guitar", "other", "piano").first { p.tracks.getValue(it).audible }
        t0 = System.nanoTime()
        RemixStudio.replace(ctx, melodic, Timbre.OUD, never)
        log("$melodic -> oud: ${secs(t0)}")
        t0 = System.nanoTime()
        RemixStudio.replace(ctx, "drums", Timbre.DARBOUKA, never)
        log("drums -> darbouka: ${secs(t0)}")
        t0 = System.nanoTime()
        RemixStudio.replace(ctx, "bass", Timbre.ELECTRIC_BASS, never)
        log("bass -> electric bass: ${secs(t0)}")

        // exports, read back by Android's own decoders
        for ((kind, kbps) in listOf(MixKind.FINAL to 320, MixKind.FINAL to 128, MixKind.INSTRUMENTAL to 192, MixKind.VOCALS to 0)) {
            t0 = System.nanoTime()
            val e = RemixStudio.export(ctx, kind, kbps, never)
            assertNotNull("not saved in the Music folder", e.uri)
            val dur = AudioTools.info(e.file).durationMs
            log("export $kind ${if (kbps == 0) "WAV" else "MP3 $kbps"}: ${e.name}, ${e.file.length() / 1024} KB, $dur ms, ${secs(t0)}")
            assertEquals(20_000.0, dur.toDouble(), 120.0)
            ctx.contentResolver.openInputStream(e.uri!!)!!.use { assertTrue(it.read() >= 0) }
            if (kbps > 0) {
                val ex = MediaExtractor(); ex.setDataSource(e.file.absolutePath)
                val fmt = ex.getTrackFormat(0); ex.release()
                assertEquals("audio/mpeg", fmt.getString(MediaFormat.KEY_MIME))
                val measured = e.file.length() * 8 / dur
                assertEquals(kbps.toDouble(), measured.toDouble(), kbps * 0.06)
            }
            // keep a copy for listening (pulled by CI)
            e.file.copyTo(File(ctx.getExternalFilesDir(null), "remix-${kind.name.lowercase()}-${if (kbps == 0) "wav" else kbps}.${e.file.extension}"), true)
        }
        // the remix keeps the tempo and the length; the decoded MP3 too
        val fin = File(ctx.getExternalFilesDir(null), "remix-final-320.mp3")
        val wav = File(ctx.cacheDir, "decoded.wav")
        AudioTools.toWav(fin, wav)
        val bpm = Tempo.bpm(Tempo.envelope(RemixEngine.mono22k(wav)))
        log("tempo of the exported MP3: ${"%.1f".format(bpm)} BPM (original ${"%.1f".format(p.bpm)})")
        assertTrue(Tempo.sameTempo(p.bpm, bpm))
        File(ctx.getExternalFilesDir(null), "original.wav").let { p.original.copyTo(it, true) }
        log("memory at the end: ${mem()}")
        File(ctx.filesDir, "remix-device-report.txt").writeText(report.toString())
        File(ctx.getExternalFilesDir(null), "remix-device-report.txt").writeText(report.toString())
    }

    @Test
    fun b_backgroundWorkerAndScreen() {
        Assume.assumeTrue(RemixStudio.available(ctx))
        RemixStudio.init(ctx)
        Assume.assumeTrue(RemixStudio.state.value.project?.hasStems == true)
        // the export button's path: foreground worker, progress, result
        RemixWorker.export(ctx, MixKind.FINAL, 192)
        val start = System.currentTimeMillis()
        var sawProgress = false
        while (System.currentTimeMillis() - start < 120_000) {
            val s = RemixStudio.state.value
            if ((s.job?.progress ?: 0f) > 0f) sawProgress = true
            if (s.job == null && s.lastExport?.name?.endsWith("remix.mp3") == true) break
            Thread.sleep(200)
        }
        val e = RemixStudio.state.value.lastExport
        log("worker export: ${e?.name}, progress seen: $sawProgress, error: ${RemixStudio.state.value.error}")
        assertNotNull(e); assertTrue(e!!.file.exists())

        compose.setContent { AIMusicTheme { RemixScreen() } }
        for (tag in listOf("remix_import", "remix_separate", "track_vocals", "track_drums", "remix_change", "remix_before", "remix_after", "remix_export")) {
            compose.onNodeWithTag(tag).performScrollTo().assertExists()
        }
        compose.onNodeWithTag("remix_after").performScrollTo().performClick()
        compose.waitUntil(30_000) { File(ctx.cacheDir, "remix-preview.wav").exists() }
        val preview = File(ctx.cacheDir, "remix-preview.wav")
        assertTrue(abs(AudioTools.info(preview).durationMs - 20_000) < 100)
        compose.onNodeWithTag("remix_change").performScrollTo().performClick()
        compose.onNodeWithTag("timbre_oud").assertExists()
        log("screen: all buttons present, After plays the remix (${preview.length() / 1024} KB preview)")
        Mixer.activeRms(preview).let { assertTrue("silent preview", it > 0.01) }
    }
}
