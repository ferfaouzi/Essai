package com.aimusicmaster.app

import android.net.TrafficStats
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.ui.MainActivity
import com.aimusicmaster.app.util.LocalAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ACE-Step singing engine on the device, in airplane mode: a Tunisian song with sung vocals and an instrumental,
 * both made by the real model (programs shipped in the APK, model files installed by the test script).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AceSongTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(tag: String, msg: String) {
        Log.i("AceSongTest", "[$tag] $msg")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "[$tag] $msg\n") })
    }

    /** Stage order, progress never going back, time left shown, 100 % only with the song stored. */
    private data class Watch(val status: String, val stages: List<String>, val etaSeen: Boolean, val stageTimes: String)

    private fun waitJob(id: String, timeoutMs: Long, cancelAt: String? = null): Watch {
        val repo = App.instance.repo
        val end = System.currentTimeMillis() + timeoutMs
        val stages = mutableListOf<String>()
        val times = StringBuilder()
        var stageStart = System.currentTimeMillis()
        var lastP = 0.0
        var etaSeen = false
        var lastPct = -10
        while (System.currentTimeMillis() < end) {
            val j = runBlocking { repo.job(id) }.getOrThrow()
            if (stages.lastOrNull() != j.stage) {
                val now = System.currentTimeMillis()
                stages.lastOrNull()?.let { times.append("$it=${(now - stageStart) / 1000}s ") }
                stageStart = now
                stages += j.stage
            }
            assertTrue("progress went back ${j.progress} < $lastP at ${j.stage}", j.progress >= lastP - 1e-9)
            lastP = j.progress
            if (j.isActive) assertTrue("100 % before the end", j.progress < 1.0)
            if (j.etaSeconds != null && j.etaSeconds!! > 0) etaSeen = true
            val pct = (j.progress * 100).toInt()
            if (pct >= lastPct + 10) { lastPct = pct; Log.i("AceSongTest", "job ${j.stage} $pct% eta=${j.etaSeconds}") }
            if (cancelAt != null && j.stage == cancelAt) {
                runBlocking { repo.cancelJob(id) }.getOrThrow()
            }
            if (j.status == "succeeded" || j.status == "failed" || j.status == "cancelled") {
                times.append("${stages.last()}=${(System.currentTimeMillis() - stageStart) / 1000}s")
                report("job", "${j.status} ${j.error ?: ""} stages=$stages times: $times")
                return Watch(j.status, stages, etaSeen, times.toString())
            }
            Thread.sleep(1000)
        }
        return Watch("timeout", stages, etaSeen, times.toString())
    }

    /** ACE-Step programs of this app still running (they run under the app's user id, /proc shows them). */
    private fun aceProcesses(): Int = java.io.File("/proc").listFiles()?.count { d ->
        d.name.all(Char::isDigit) && runCatching { java.io.File(d, "cmdline").readText().contains("libace_") }.getOrDefault(false)
    } ?: 0

    private fun sing(tag: String, g: GenerateIn, minS: Int, maxS: Int, timeoutMin: Long) {
        val repo = App.instance.repo
        val t = System.currentTimeMillis()
        val job = runBlocking { repo.generate(g) }.getOrThrow()
        val w = waitJob(job.id, timeoutMin * 60_000L)
        assertEquals("succeeded", w.status)
        val expected = if (g.instrumental) listOf("ace_music", "ace_instruments", "ace_render", "ace_master", "ace_export")
            else listOf("ace_music", "ace_voice", "ace_render", "ace_master", "ace_export")
        val seen = w.stages.filter { it.startsWith("ace_") && it != "ace_prep" }
        // every stage seen comes in the expected order (the 1 s poll can miss the sub-second mastering stage)
        assertEquals("stage order $seen", seen.distinct(), expected.filter { it in seen })
        assertTrue("main stages seen $seen", seen.containsAll(expected - "ace_master"))
        assertEquals("stages in order, no going back", seen.distinct(), seen.fold(listOf<String>()) { a, x -> if (a.lastOrNull() == x) a else a + x })
        assertTrue("time left shown", w.etaSeen)
        val song = runBlocking { repo.song(runBlocking { repo.job(job.id) }.getOrThrow().songId!!) }.getOrThrow()
        val f = LocalAudio.fileOf(song.audioUrl)
        val info = AudioTools.info(f)
        report(tag, "made in ${(System.currentTimeMillis() - t) / 1000}s: ${info.durationMs / 1000}s ${info.sampleRate}Hz " +
            "${f.length() / 1024}KB provider=${song.provider} file=${f.name} stages: ${w.stageTimes}")
        assertEquals(AceStep.PROVIDER, song.provider)
        assertEquals("mp3", f.extension)
        assertTrue("duration ${info.durationMs}", info.durationMs in (minS * 1000L)..(maxS * 1000L))
        assertTrue("not silent", song.waveform.maxOrNull()!! > 0.2f)
        assertEquals("engine left running", 0, aceProcesses())
    }

    @Test
    fun singingEngineMakesSungSongsOffline() {
        rule.waitUntilAtLeastOneExists(hasText(ctx.getString(R.string.mode_simple), substring = true), 60_000)
        val repo = App.instance.repo
        val ace = AceStep.get(ctx)
        ace.refreshState()
        report("ace", "reason=${ace.unavailableReason()} threads=${AceStep.threads()} cores=${Runtime.getRuntime().availableProcessors()}")
        assertNull(ace.unavailableReason())

        // the settings card says the engine is installed
        rule.onAllNodesWithText(ctx.getString(R.string.tab_settings)).onFirst().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("ace_ready"), 30_000)
        rule.onAllNodesWithText(ctx.getString(R.string.tab_studio)).onFirst().performClick()

        val uid = Process.myUid()
        val tx0 = TrafficStats.getUidTxBytes(uid); val rx0 = TrafficStats.getUidRxBytes(uid)

        val lyrics = """
            [Verse 1]
            يا بحر قلي وين حبيبي
            مشى وخلّى الدنيا ضيقة عليّا
            [Chorus]
            يا حبيبي ارجع ليّا
            من غيرك ما يحلالي
        """.trimIndent()
        // Tunisian Arabic, sung
        sing("ace-song", GenerateIn(mode = "custom", title = "Ya bhar", lyrics = lyrics, language = "tn", seed = 7,
            settings = MusicSettingsDto(styles = listOf("tunisian_pop"), vocals = "male", durationSeconds = 30)), 24, 40, 75)

        // French, sung
        val fr = """
            [Verse 1]
            Sous la lumière du soir qui tombe
            Je marche seul au bord de l'eau
            [Chorus]
            Reste avec moi jusqu'à l'aurore
            On danse encore, on danse encore
        """.trimIndent()
        sing("ace-song-fr", GenerateIn(mode = "custom", title = "Aurore", lyrics = fr, language = "fr", seed = 11,
            settings = MusicSettingsDto(styles = listOf("pop"), vocals = "female", durationSeconds = 30)), 24, 40, 75)

        // instrumental (no voice)
        sing("ace-instrumental", GenerateIn(mode = "instrumental", title = "Gasba", instrumental = true, seed = 3,
            settings = MusicSettingsDto(styles = listOf("gasba"), vocals = "none", durationSeconds = 30)), 24, 40, 60)

        // a longer song: 90 s, several decoder tiles
        val long = lyrics + "\n[Verse 2]\nيا ليل طول وخلي القمر يسهر\nنغني للبلاد ونفرح أكثر\n[Chorus]\nيا حبيبي ارجع ليّا\nمن غيرك ما يحلالي"
        sing("ace-song-long", GenerateIn(mode = "custom", title = "Ya bhar (long)", lyrics = long, language = "tn", seed = 9,
            settings = MusicSettingsDto(styles = listOf("tunisian_pop"), vocals = "male", durationSeconds = 90)), 80, 100, 150)

        // the stop button during the singing step: job cancelled, engine program stopped, nothing stored
        val songsBefore = runBlocking { repo.songs() }.getOrThrow().size
        val c = runBlocking {
            repo.generate(GenerateIn(mode = "custom", title = "Stop", lyrics = lyrics, language = "tn", seed = 5,
                settings = MusicSettingsDto(styles = listOf("tunisian_pop"), vocals = "male", durationSeconds = 30)))
        }.getOrThrow()
        val cw = waitJob(c.id, 40 * 60_000L, cancelAt = "ace_voice")
        report("ace-cancel", "status=${cw.status} stages=${cw.stages}")
        assertEquals("cancelled", cw.status)
        Thread.sleep(5000)
        assertEquals("engine left running after cancel", 0, aceProcesses())
        assertEquals(songsBefore, runBlocking { repo.songs() }.getOrThrow().size)

        val tx = TrafficStats.getUidTxBytes(uid) - tx0; val rx = TrafficStats.getUidRxBytes(uid) - rx0
        report("traffic", "during ACE-Step generation: tx $tx, rx $rx bytes")
        assertTrue(tx <= 0 && rx <= 0)
    }
}
