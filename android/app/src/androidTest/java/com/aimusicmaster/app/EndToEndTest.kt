package com.aimusicmaster.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs against a real backend started by CI on the host (http://10.0.2.2:8000) in test mode, where audio comes from
 * the test tone provider. Covers: register, studio modes, instrumental generation with real job polling, opening the
 * song, playback, rhythm studio, assistant error handling, library and settings screens.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    /** Every test starts logged out, whatever the previous test left behind. */
    private val logout = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                runBlocking { App.instance.session.logout() }
                base.evaluate()
            }
        }
    }

    val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(logout).around(rule)

    private fun s(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun waitText(text: String, timeoutMs: Long = 30_000) =
        rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeoutMs)

    @Test
    fun fullFlow() {
        // ---- register ----
        waitText(s(R.string.no_account))
        rule.onNodeWithText(s(R.string.no_account)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.email)).performTextReplacement("e2e${System.currentTimeMillis()}@example.com")
        rule.onNodeWithText(s(R.string.password)).performTextReplacement("secret123")
        rule.onNodeWithText(s(R.string.create_account)).performScrollTo().performClick()

        // ---- studio: every mode renders ----
        waitText(s(R.string.mode_instrumental))
        Espresso.closeSoftKeyboard()
        rule.waitForIdle()
        for (mode in listOf(R.string.mode_custom, R.string.mode_lyrics, R.string.mode_advanced, R.string.mode_simple)) {
            rule.onAllNodesWithText(s(mode)).onFirst().performScrollTo().performClick()
            rule.waitForIdle()
            waitText(s(R.string.generate).take(4))
        }

        // ---- instrumental generation through the real backend job queue ----
        rule.onAllNodesWithText(s(R.string.mode_instrumental)).onFirst().performScrollTo().performClick()
        waitText("Mezoued")
        rule.onAllNodesWithText("Mezoued").onFirst().performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.generate)).performScrollTo().performClick()
        waitText(s(R.string.open_song), 90_000)
        rule.onAllNodesWithText(s(R.string.open_song)).onFirst().performScrollTo().performClick()

        // ---- song screen + playback ----
        waitText(s(R.string.regenerate))
        rule.onAllNodesWithContentDescription(s(R.string.play)).onFirst().performClick()
        rule.waitUntil(20_000) {
            rule.onAllNodesWithContentDescription(s(R.string.pause)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodesWithContentDescription(s(R.string.pause)).onFirst().performClick()
    }

    @Test
    fun rhythmAssistantLibrarySettingsScreens() {
        waitText(s(R.string.no_account))
        rule.onNodeWithText(s(R.string.no_account)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.email)).performTextReplacement("e2e2${System.currentTimeMillis()}@example.com")
        rule.onNodeWithText(s(R.string.password)).performTextReplacement("secret123")
        rule.onNodeWithText(s(R.string.create_account)).performScrollTo().performClick()
        waitText(s(R.string.tab_rhythm))
        Espresso.closeSoftKeyboard()
        rule.waitForIdle()

        rule.onNodeWithText(s(R.string.tab_rhythm)).performClick()
        waitText(s(R.string.generate_rhythm))
        rule.onNodeWithText("Rkrouki + Gasba + E-Bass").performClick()
        rule.onNodeWithText(s(R.string.generate_rhythm)).performScrollTo().performClick()
        waitText(s(R.string.open_song), 90_000)

        // Lyrics AI is not configured in CI: the app must show a readable error, not crash.
        rule.onNodeWithText(s(R.string.tab_assistant)).performClick()
        rule.onNodeWithText(s(R.string.assistant_request)).performTextInput("أغنية حب تونسية")
        rule.onNodeWithText(s(R.string.create_prompt)).performScrollTo().performClick()
        waitText(s(R.string.err_lyrics_not_configured).take(20), 30_000)

        rule.onNodeWithText(s(R.string.tab_library)).performClick()
        waitText("BPM")
        rule.onNodeWithText(s(R.string.tab_settings)).performClick()
        waitText(s(R.string.app_language))
        rule.onNodeWithText(s(R.string.logout)).performScrollTo().performClick()
        waitText(s(R.string.no_account))
    }
}
