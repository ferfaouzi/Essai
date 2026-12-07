package com.aimusicmaster.app

import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.ui.MainActivity
import com.aimusicmaster.app.util.LocalAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs after OfflineFlowTest and a phone reboot (still in airplane mode): data is restored and the AI still works. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AfterRebootTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun songsDraftsAndAiSurviveAReboot() {
        rule.waitUntilAtLeastOneExists(hasText(ctx.getString(R.string.mode_simple), substring = true), 60_000)
        val repo = App.instance.repo
        val songs = runBlocking { repo.songs() }.getOrThrow()
        assertTrue("songs restored: ${songs.size}", songs.size >= 4)
        for (s in songs) {
            val f = LocalAudio.fileOf(s.audioUrl)
            assertTrue(f.exists())
            assertTrue(AudioTools.info(f).durationMs > 10_000)
        }
        assertTrue(runBlocking { repo.drafts() }.getOrThrow().size >= 2)
        val d = runBlocking { repo.writeLyrics(LyricsIn(idea = "a hopeful song about tomorrow", language = "en")) }.getOrThrow()
        assertEquals("ai", App.instance.local.writer.lastEngine)
        assertTrue(d.lyrics.contains("[Chorus]"))
        Log.i("OfflineTest", "[after-reboot] songs=${songs.size}\n${d.lyrics}")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("stream", "[after-reboot] songs=${songs.size} drafts ok, AI ok\n${d.lyrics}\n")
        })
    }
}
