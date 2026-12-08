package com.aimusicmaster.app

import android.os.Bundle
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.local.offline.AceStep
import com.aimusicmaster.app.ui.MainActivity
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Network on: the user taps "Download" in Settings and the singing engine's 4 files arrive, checked by SHA-256. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AceDownloadTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(msg: String) {
        Log.i("AceDownloadTest", msg)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "[ace-download] $msg\n") })
    }

    @Test
    fun downloadFromSettings() {
        rule.waitUntilAtLeastOneExists(hasText(ctx.getString(R.string.mode_simple), substring = true), 60_000)
        val ace = AceStep.get(ctx)
        rule.onAllNodesWithText(ctx.getString(R.string.tab_settings)).onFirst().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("ace_download"), 30_000)
        val t0 = System.currentTimeMillis()
        rule.onNodeWithTag("ace_download").performScrollTo().performClick()
        var last = -1L
        val end = t0 + 45 * 60_000L
        while (!ace.modelsInstalled() && System.currentTimeMillis() < end) {
            Thread.sleep(10_000)
            val s = ace.state.value
            if (s.bytes / 300_000_000 != last) { last = s.bytes / 300_000_000; report("${s.bytes / 1_000_000} MB / ${s.total / 1_000_000} MB error=${s.error}") }
        }
        report("installed=${ace.modelsInstalled()} in ${(System.currentTimeMillis() - t0) / 1000}s, error=${ace.state.value.error}")
        assertTrue("models installed", ace.modelsInstalled())
        for (f in AceStep.FILES) assertTrue(f.name, File(ace.dir, f.name).length() == f.size)
        assertNull(ace.unavailableReason())
        rule.waitUntilAtLeastOneExists(hasTestTag("ace_ready"), 60_000)
    }
}
