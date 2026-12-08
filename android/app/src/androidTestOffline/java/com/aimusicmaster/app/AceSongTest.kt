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

    private fun waitJob(id: String, timeoutMs: Long): String {
        val repo = App.instance.repo
        val end = System.currentTimeMillis() + timeoutMs
        val stages = linkedSetOf<String>()
        var lastPct = -10
        while (System.currentTimeMillis() < end) {
            val j = runBlocking { repo.job(id) }.getOrThrow()
            stages += j.stage
            val pct = (j.progress * 100).toInt()
            if (pct >= lastPct + 10) { lastPct = pct; Log.i("AceSongTest", "job ${j.stage} $pct%") }
            if (j.status == "succeeded" || j.status == "failed" || j.status == "cancelled") {
                report("job", "${j.status} ${j.error ?: ""} stages=$stages")
                return j.status
            }
            Thread.sleep(3000)
        }
        return "timeout"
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
        var t = System.currentTimeMillis()
        val sung = runBlocking {
            repo.generate(GenerateIn(mode = "custom", title = "Ya bhar", lyrics = lyrics, language = "tn", seed = 7,
                settings = MusicSettingsDto(styles = listOf("tunisian_pop"), vocals = "male", durationSeconds = 30)))
        }.getOrThrow()
        assertEquals("succeeded", waitJob(sung.id, 75 * 60_000L))
        val song = runBlocking { repo.song(runBlocking { repo.job(sung.id) }.getOrThrow().songId!!) }.getOrThrow()
        val f = LocalAudio.fileOf(song.audioUrl)
        val info = AudioTools.info(f)
        report("ace-song", "made in ${(System.currentTimeMillis() - t) / 1000}s: ${info.durationMs / 1000}s ${info.sampleRate}Hz " +
            "${f.length() / 1024}KB provider=${song.provider} file=${f.name}")
        assertEquals(AceStep.PROVIDER, song.provider)
        assertEquals("mp3", f.extension)
        assertTrue("duration ${info.durationMs}", info.durationMs in 24_000..40_000)
        assertTrue("not silent", song.waveform.maxOrNull()!! > 0.2f)

        t = System.currentTimeMillis()
        val inst = runBlocking {
            repo.generate(GenerateIn(mode = "instrumental", title = "Gasba", instrumental = true, seed = 3,
                settings = MusicSettingsDto(styles = listOf("gasba"), vocals = "none", durationSeconds = 30)))
        }.getOrThrow()
        assertEquals("succeeded", waitJob(inst.id, 60 * 60_000L))
        val isong = runBlocking { repo.song(runBlocking { repo.job(inst.id) }.getOrThrow().songId!!) }.getOrThrow()
        val iinfo = AudioTools.info(LocalAudio.fileOf(isong.audioUrl))
        report("ace-instrumental", "made in ${(System.currentTimeMillis() - t) / 1000}s: ${iinfo.durationMs / 1000}s provider=${isong.provider}")
        assertEquals(AceStep.PROVIDER, isong.provider)
        assertTrue("duration ${iinfo.durationMs}", iinfo.durationMs in 24_000..40_000)

        val tx = TrafficStats.getUidTxBytes(uid) - tx0; val rx = TrafficStats.getUidRxBytes(uid) - rx0
        report("traffic", "during ACE-Step generation: tx $tx, rx $rx bytes")
        assertTrue(tx <= 0 && rx <= 0)
    }
}
