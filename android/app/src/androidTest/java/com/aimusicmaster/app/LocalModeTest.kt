package com.aimusicmaster.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.LocalEndpoints
import com.aimusicmaster.app.local.SecureKeys
import com.aimusicmaster.app.ui.MainActivity
import com.aimusicmaster.app.util.LocalAudio
import com.aimusicmaster.app.work.DownloadWorker
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Standalone mode ("server inside the app") end to end on the emulator. Claude and ElevenLabs are replaced by a local
 * mock server that answers with a real structured-output message and a real MP3 file; everything else is the
 * production code: encrypted keys, UI, background worker, MP3 decoding, waveform, cover, library, playback,
 * crossfaded extension (AAC encoding), WAV export, saving to the Music folder and cancellation.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LocalModeTest {
    private val server = MockWebServer()
    private val claudeRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val claudeBodies = CopyOnWriteArrayList<String>()
    private val musicBodies = CopyOnWriteArrayList<String>()
    @Volatile private var slowMusic = false
    private val mp3: ByteArray by lazy {
        InstrumentationRegistry.getInstrumentation().context.assets.open("fixture.mp3").use { it.readBytes() }
    }

    private val draft = """{"title":"الغربة","language":"tn","lyrics":"[Verse 1]\nمشيت للبحر نستنى فيك\nالموج يحكي و القلب يناديك\n\n[Chorus]\nيا حبيبي ارجع للبلاد\nالغربة حرقة و الفرح بعاد",
        "music_style":"Tunisian mezoued, darbouka","rhythm_instructions":"6/8","instruments":["darbouka"],"vocal_direction":"raw",
        "production_notes":"","generation_prompt":"Tunisian mezoued ballad","rhyme_scheme":"AABB","pronunciation_notes":"",
        "suggested_settings":{"styles":["mezoued"],"instruments":["darbouka"],"bpm":104,"vocals":"male","vocal_emotion":"sad",
        "key":"auto","mood":"sad","music_intensity":60,"vocal_intensity":70}}"""

    private val dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path ?: ""
            return when {
                path.startsWith("/v1/messages") -> {
                    claudeRequests += request
                    claudeBodies += request.body.readUtf8()
                    val text = com.aimusicmaster.app.data.AppJson.encodeToString(
                        kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(draft))
                    MockResponse().setHeader("Content-Type", "application/json").setBody(
                        """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5","stop_reason":"end_turn",
                        "content":[{"type":"thinking","thinking":"","signature":"x"},{"type":"text","text":$text}]}"""
                    )
                }
                path.startsWith("/v1/music") -> {
                    musicBodies += request.body.readUtf8()
                    val r = MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(mp3))
                    if (slowMusic) r.setHeadersDelay(8, TimeUnit.SECONDS) else r
                }
                path.startsWith("/v1/models") ->
                    if (request.getHeader("x-api-key") == "sk-ant-test") MockResponse().setBody("{\"data\":[]}") else MockResponse().setResponseCode(401)
                path.startsWith("/v1/user") -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private val setup = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                server.dispatcher = dispatcher
                server.start()
                val url = server.url("/").toString().trimEnd('/')
                LocalEndpoints.anthropic = url
                LocalEndpoints.elevenlabs = url
                val app = App.instance
                runBlocking { app.session.logout() }
                app.local.store.wipe()
                app.local.keys.put(SecureKeys.ANTHROPIC, "")
                app.local.keys.put(SecureKeys.ELEVENLABS, "")
                try {
                    base.evaluate()
                } finally {
                    server.shutdown()
                    runBlocking { app.session.logout() }
                }
            }
        }
    }

    val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(setup).around(rule)

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)
    private fun waitText(text: String, timeoutMs: Long = 30_000) =
        rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeoutMs)

    /** The emulator sometimes drops a tap right after long background work; retry a few times. */
    private fun tapWithRetry(text: String, scroll: Boolean = false) {
        var last: Throwable? = null
        repeat(4) {
            try {
                val node = rule.onAllNodesWithText(text).onFirst()
                (if (scroll) node.performScrollTo() else node).performClick()
                return
            } catch (e: AssertionError) {
                last = e
                Thread.sleep(1000)
                rule.waitForIdle()
            }
        }
        throw last!!
    }

    private fun waitJob(id: String, timeoutMs: Long = 90_000): String {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val j = runBlocking { App.instance.repo.job(id) }.getOrThrow()
            if (!j.isActive) return j.status
            Thread.sleep(500)
        }
        error("job $id still running")
    }

    @Test
    fun standaloneModeFullFlow() {
        val app = App.instance
        val repo = app.repo

        // ---- enter standalone mode from the login screen ----
        waitText(s(R.string.use_standalone))
        rule.onNodeWithText(s(R.string.use_standalone)).performScrollTo().performClick()
        waitText(s(R.string.mode_simple))
        Espresso.closeSoftKeyboard()
        rule.waitForIdle()
        assertTrue(app.session.isLocal)

        // ---- without keys: readable error, no job ----
        val noKey = runBlocking { repo.generate(GenerateIn(mode = "simple", description = "test")) }
        assertEquals("local_elevenlabs_key_missing", (noKey.exceptionOrNull() as ApiException).code)

        // ---- save and test the keys in Settings (stored encrypted) ----
        rule.onNodeWithText(s(R.string.tab_settings)).performClick()
        waitText(s(R.string.standalone_mode))
        rule.onNodeWithTag("anthropic_key").performScrollTo().performTextReplacement("sk-ant-test")
        rule.onNodeWithTag("elevenlabs_key").performScrollTo().performTextReplacement("el-test")
        Espresso.closeSoftKeyboard()
        rule.onNodeWithText(s(R.string.save_keys)).performScrollTo().performClick()
        waitText(s(R.string.keys_saved))
        assertEquals("sk-ant-test", app.local.keys.get(SecureKeys.ANTHROPIC))
        val raw = ctx.getSharedPreferences("secure_keys", 0).getString(SecureKeys.ANTHROPIC, "")!!
        assertTrue("key must be encrypted at rest", !raw.contains("sk-ant-test"))
        rule.onNodeWithText(s(R.string.test_keys)).performScrollTo().performClick()
        waitText(s(R.string.key_ok, "Claude"))
        waitText(s(R.string.key_ok, "ElevenLabs"))

        // ---- simple mode: AI writes the lyrics, then the music is rendered, all from the phone ----
        rule.onNodeWithText(s(R.string.tab_studio)).performClick()
        waitText(s(R.string.mode_simple))
        rule.onAllNodesWithText(s(R.string.mode_simple)).onFirst().performScrollTo().performClick()
        rule.onAllNodesWithText(s(R.string.song_idea)).onFirst().performScrollTo().performTextReplacement("أغنية على الغربة")
        Espresso.closeSoftKeyboard()
        rule.onNodeWithText(s(R.string.generate)).performScrollTo().performClick()
        waitText(s(R.string.open_song), 120_000)

        assertEquals("sk-ant-test", claudeRequests.first().getHeader("x-api-key"))
        assertTrue(claudeBodies.first().contains("\"model\":\"claude-opus-5-5\""))
        assertTrue(claudeBodies.first().contains("json_schema"))
        assertTrue("lyrics reach the music model", musicBodies.first().contains("composition_plan") &&
            musicBodies.first().contains("يا حبيبي ارجع للبلاد"))

        val song = runBlocking { repo.songs() }.getOrThrow().single()
        assertEquals("الغربة", song.title)
        assertTrue("duration ${song.durationMs}", song.durationMs in 11_000..13_000)
        assertEquals(160, song.waveform.size)
        assertEquals(1.0f, song.waveform.max(), 0.001f)
        assertTrue(File(song.coverUrl.removePrefix("file://")).length() > 10_000)

        // ---- song screen + playback of the local file ----
        rule.onAllNodesWithText(s(R.string.open_song)).onFirst().performScrollTo().performClick()
        waitText(s(R.string.regenerate))
        rule.onAllNodesWithContentDescription(s(R.string.play)).onFirst().performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription(s(R.string.pause)).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithContentDescription(s(R.string.pause)).onFirst().performClick()

        // ---- extend: new part crossfaded onto the song and encoded to AAC on the phone ----
        val ext = runBlocking { repo.extend(song.id, 20, "") }.getOrThrow()
        assertEquals("succeeded", waitJob(ext.id))
        val extended = runBlocking { repo.song(runBlocking { repo.job(ext.id) }.getOrThrow().songId!!) }.getOrThrow()
        assertTrue(extended.audioUrl.endsWith(".m4a"))
        assertTrue("extended ${extended.durationMs}", extended.durationMs in 19_000..23_000)
        assertEquals(song.id, extended.parentId)

        // ---- WAV export ----
        val (wav, extName, mime) = LocalAudio.export(ctx, extended.audioUrl, "wav")
        assertEquals("wav", extName)
        assertEquals("audio/wav", mime)
        assertEquals("RIFF", String(wav.readBytes().copyOfRange(0, 4)))
        val info = AudioTools.info(wav)
        assertTrue("wav ${info.durationMs}", info.durationMs in 19_000..23_000)

        // ---- save the MP3 into Music/AI Music Master ----
        DownloadWorker.enqueue(ctx, song.audioUrl, "e2e-local-${System.currentTimeMillis()}", "mp3")
        val wm = WorkManager.getInstance(ctx)
        val end = System.currentTimeMillis() + 30_000
        var state: WorkInfo.State? = null
        while (System.currentTimeMillis() < end) {
            state = wm.getWorkInfosForUniqueWork("dl-${song.audioUrl}").get().firstOrNull()?.state
            if (state?.isFinished == true) break
            Thread.sleep(300)
        }
        assertEquals(WorkInfo.State.SUCCEEDED, state)

        // ---- regenerate (alternative version) uses stored lyrics, no new Claude call ----
        val calls = claudeRequests.size
        val ver = runBlocking { repo.regenerate(song.id) }.getOrThrow()
        assertEquals("succeeded", waitJob(ver.id))
        assertEquals(calls, claudeRequests.size)

        // ---- cancel a running generation ----
        slowMusic = true
        val slow = runBlocking {
            repo.generate(GenerateIn(mode = "instrumental", instrumental = true,
                settings = MusicSettingsDto(styles = listOf("gasba"), durationSeconds = 30)))
        }.getOrThrow()
        val until = System.currentTimeMillis() + 20_000
        while (runBlocking { repo.job(slow.id) }.getOrThrow().stage != "composing" && System.currentTimeMillis() < until) Thread.sleep(200)
        assertEquals("cancelled", runBlocking { repo.cancelJob(slow.id) }.getOrThrow().status)
        Thread.sleep(9_000)
        assertEquals("cancelled", runBlocking { repo.job(slow.id) }.getOrThrow().status)
        assertEquals(3, runBlocking { repo.songs() }.getOrThrow().size)

        // ---- leave standalone mode ----
        Espresso.pressBack()
        rule.waitForIdle()
        tapWithRetry(s(R.string.tab_settings))
        waitText(s(R.string.switch_to_server))
        tapWithRetry(s(R.string.switch_to_server), scroll = true)
        waitText(s(R.string.use_standalone))
        assertTrue(!app.session.isLocal)
    }
}
