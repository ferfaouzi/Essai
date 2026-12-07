package com.aimusicmaster.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Process
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.RhythmIn
import com.aimusicmaster.app.local.AudioTools
import com.aimusicmaster.app.local.offline.OfflineSongWriter
import com.aimusicmaster.app.local.offline.PhraseLyricist
import com.aimusicmaster.app.local.offline.SynthRenderer
import com.aimusicmaster.app.ui.MainActivity
import com.aimusicmaster.app.util.LocalAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Offline edition, end to end on the emulator in airplane mode, with the real bundled AI model (Qwen3 1.7B GGUF)
 * and the real local music engine. Nothing is mocked. CI runs it, reboots the emulator, then runs AfterRebootTest.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OfflineFlowTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun s(id: Int, vararg args: Any): String = if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    /**
     * Polls for a text. On Android 16 the test framework sometimes trips over "multithreaded access to
     * SnapshotStateObserver" while the screen updates many times a second (live AI text): that read is retried.
     */
    private fun waitText(text: String, timeoutMs: Long = 30_000) = waitFor(hasText(text, substring = true), timeoutMs)

    private fun waitFor(matcher: androidx.compose.ui.test.SemanticsMatcher, timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val found = try {
                rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            } catch (e: RuntimeException) {
                Log.w("OfflineTest", "semantics read retried: ${e.message?.take(120)}")
                false
            }
            if (found) return
            if (System.currentTimeMillis() > end) throw AssertionError("not found in ${timeoutMs / 1000}s: ${matcher.description}")
            Thread.sleep(500)
        }
    }

    private fun tap(text: String) {
        var last: Throwable? = null
        repeat(4) {
            try {
                val node = rule.onAllNodesWithText(text).onFirst()
                try { node.performScrollTo() } catch (_: AssertionError) { /* not in a scrollable list (bottom tabs) */ }
                node.performClick()
                return
            } catch (e: AssertionError) {
                last = e; Thread.sleep(1000); rule.waitForIdle()
            }
        }
        throw last!!
    }

    private fun waitJob(id: String, timeoutMs: Long): String {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val j = runBlocking { App.instance.repo.job(id) }.getOrThrow()
            if (!j.isActive) return j.status + (j.error?.let { ":$it" } ?: "")
            Thread.sleep(1000)
        }
        error("job $id still running")
    }

    private fun arabicRatio(text: String): Double {
        val letters = text.lines().filterNot { it.trim().startsWith("[") }.joinToString("").filter { it.isLetter() }
        return letters.count { it in '؀'..'ۿ' }.toDouble() / letters.length
    }

    private suspend fun hasOfflineVoice(locale: java.util.Locale): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val tts = android.speech.tts.TextToSpeech(ctx) { ok = it == android.speech.tts.TextToSpeech.SUCCESS; latch.countDown() }
        latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
        try { ok && com.aimusicmaster.app.local.offline.LyricVoice.pickVoice(tts, locale) != null } finally { tts.shutdown() }
    }

    /**
     * Espresso needs the window to have focus; on a busy emulator a system dialog (or a slow Google Play services
     * popup) can hold it for a while. Compose taps work through semantics, so a keyboard left open is harmless.
     */
    private fun hideKeyboard() {
        repeat(3) {
            try {
                Espresso.closeSoftKeyboard()
                return
            } catch (e: RuntimeException) {
                Log.w("OfflineFlowTest", "closeSoftKeyboard: ${e.javaClass.simpleName}, closing system dialogs")
                InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS").close()
                Thread.sleep(3000)
            }
        }
    }

    private fun report(tag: String, msg: String) {
        Log.i("OfflineTest", "[$tag] $msg")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "[$tag] $msg\n") })
    }

    @Test
    fun offlineEditionWorksWithoutInternet() {
        val app = App.instance
        val repo = app.repo
        val uid = Process.myUid()
        val txBefore = TrafficStats.getUidTxBytes(uid)
        val rxBefore = TrafficStats.getUidRxBytes(uid)

        // ---- the app cannot use the network at all ----
        assertTrue(BuildConfig.OFFLINE)
        assertEquals(PackageManager.PERMISSION_DENIED, ctx.checkSelfPermission(Manifest.permission.INTERNET))
        val blocked = try {
            Socket().use { it.connect(InetSocketAddress("1.1.1.1", 443), 3000) }; false
        } catch (e: Exception) { true }
        assertTrue("a socket must be impossible", blocked)
        report("network", "INTERNET permission absent, socket refused")

        // ---- first start: straight into the studio, no account, no key ----
        waitText(s(R.string.mode_simple), 60_000)
        assertTrue(app.session.isLocal)
        rule.onAllNodesWithText(s(R.string.offline_studio_note)).onFirst().performScrollTo()

        // ---- settings: the AI model is installed in the APK and usable on this device ----
        tap(s(R.string.tab_settings))
        waitText(s(R.string.offline_no_internet))
        val llm = com.aimusicmaster.app.flavor.Flavor.localLlm(ctx)!!
        waitText(s(R.string.offline_ai_ready, llm.modelName), 30_000)
        report("model", "ready: ${llm.modelName}")

        // ---- AI lyrics + style from the Assistant screen (real model, live text) ----
        tap(s(R.string.tab_assistant))
        waitText(s(R.string.assistant_request))
        rule.onAllNodesWithText(s(R.string.assistant_request)).onFirst().performScrollTo()
            .performTextReplacement("نحب أغنية تونسية فرحانة على عرس أختي سلمى، مزود و دربوكة")
        hideKeyboard()
        val t0 = System.currentTimeMillis()
        tap(s(R.string.create_prompt))
        waitFor(hasTestTag("live_ai_text"), 180_000)
        report("assistant", "live text visible after ${(System.currentTimeMillis() - t0) / 1000}s")
        waitText(s(R.string.music_style), 900_000)
        report("assistant", "draft ready in ${(System.currentTimeMillis() - t0) / 1000}s, engine=${app.local.writer.lastEngine}")
        val draft = runBlocking { repo.drafts() }.getOrThrow().first()
        report("assistant-lyrics", draft.title + "\n" + draft.lyrics + "\nSTYLE: " + draft.suggestedSettings.styles + " " + draft.musicStyle)
        assertEquals("ai", app.local.writer.lastEngine)
        assertTrue("Tunisian lyrics in Arabic script", arabicRatio(draft.lyrics) > 0.8)
        assertTrue(draft.lyrics.contains("[Chorus]") && draft.lyrics.contains("[Verse 2]"))
        assertTrue(draft.suggestedSettings.styles.isNotEmpty())

        // ---- other languages through the AI (French) and the phrase-bank lyricist (all languages) ----
        val fr = runBlocking { repo.writeLyrics(LyricsIn(idea = "une chanson pleine d'espoir sur les jeunes du quartier", language = "fr")) }.getOrThrow()
        report("ai-fr", "engine=${app.local.writer.lastEngine}\n" + fr.lyrics)
        assertTrue(fr.lyrics.contains("[Chorus]"))
        val bank = PhraseLyricist.parse(ctx.assets.open("lyricbank.json").bufferedReader().readText())
        val noAi = OfflineSongWriter(app.local.catalog, bank) { null }
        for (lang in listOf("tn", "msa", "fr", "en")) {
            val d = noAi.write(LyricsIn(idea = "love", language = lang))
            assertTrue(lang, d.lyrics.contains("[Final Chorus]"))
        }
        report("phrasebank", "tn/msa/fr/en ok")

        // ---- a full song from the Studio (simple mode): AI lyrics, then music rendered on the phone ----
        tap(s(R.string.tab_studio))
        waitText(s(R.string.mode_simple))
        tap(s(R.string.mode_simple))
        rule.onAllNodesWithText(s(R.string.song_idea)).onFirst().performScrollTo().performTextReplacement("أغنية حب تونسية على البحر")
        hideKeyboard()
        val t1 = System.currentTimeMillis()
        tap(s(R.string.generate))
        waitText(s(R.string.open_song), 1_200_000)
        report("song", "generated in ${(System.currentTimeMillis() - t1) / 1000}s")
        val song = runBlocking { repo.songs() }.getOrThrow().first()
        assertEquals(SynthRenderer.PROVIDER, song.provider)
        val file = LocalAudio.fileOf(song.audioUrl)
        assertTrue(file.exists() && file.extension == "m4a")
        val info = AudioTools.info(file)
        report("song", "${song.title} ${info.durationMs / 1000}s ${info.sampleRate}Hz ${file.length() / 1024}KB style=${song.style}")
        assertTrue("song length", info.durationMs > 60_000)
        assertTrue("waveform not flat", song.waveform.maxOrNull()!! > 0.2f)
        assertTrue(song.lyrics.contains("[Chorus]"))
        report("voice", "studio song voice='${song.voice}'")
        assertTrue("voice recorded", song.voice.isNotEmpty())
        tap(s(R.string.open_song))
        waitFor(if (song.voice.startsWith("!")) hasTestTag("song_no_voice") else hasTestTag("song_voice"), 30_000)
        Espresso.pressBack()

        // ---- the phone voice reads the lyrics: same song with and without voice must differ ----
        val frVoice = runBlocking { hasOfflineVoice(java.util.Locale.FRANCE) }
        val frLyrics = "[Verse 1]\nJe marche seul au bord de la mer\nLe vent du soir me parle de toi\n\n" +
            "[Chorus]\nReviens vers moi quand la nuit tombe\nNotre amour danse sous les étoiles"
        fun frSong(vocals: String) = runBlocking {
            repo.generate(GenerateIn(mode = "custom", title = "Voix $vocals", lyrics = frLyrics, language = "fr", seed = 4242,
                settings = MusicSettingsDto(styles = listOf("pop"), vocals = vocals, durationSeconds = 40)))
        }.getOrThrow()
        val voiced = frSong("male")
        assertEquals("succeeded", waitJob(voiced.id, 600_000))
        val v = runBlocking { repo.song(runBlocking { repo.job(voiced.id) }.getOrThrow().songId!!) }.getOrThrow()
        report("voice", "fr voice installed=$frVoice, song voice='${v.voice}'")
        if (frVoice) {
            assertTrue("fr voice used: ${v.voice}", v.voice.startsWith("fr"))
            val plain = frSong("none")
            assertEquals("succeeded", waitJob(plain.id, 600_000))
            val p = runBlocking { repo.song(runBlocking { repo.job(plain.id) }.getOrThrow().songId!!) }.getOrThrow()
            assertEquals("", p.voice)
            val diff = v.waveform.zip(p.waveform).sumOf { (a, b) -> Math.abs(a - b).toDouble() } / maxOf(1, v.waveform.size)
            report("voice", "waveform difference with/without voice = ${"%.3f".format(diff)}")
            assertTrue("voice audible in the mix", diff > 0.01)
        } else {
            assertTrue(v.voice.startsWith("!"))
        }

        // ---- rhythm track, instrumental, extension, WAV export ----
        val rhythm = runBlocking { repo.rhythm(RhythmIn(styles = listOf("stambali"), bpm = 112, durationSeconds = 30)) }.getOrThrow()
        assertEquals("succeeded", waitJob(rhythm.id, 300_000))
        val inst = runBlocking {
            repo.generate(GenerateIn(mode = "instrumental", title = "Gasba", instrumental = true,
                settings = MusicSettingsDto(styles = listOf("gasba"), vocals = "none", durationSeconds = 45)))
        }.getOrThrow()
        assertEquals("succeeded", waitJob(inst.id, 300_000))
        val ext = runBlocking { repo.extend(song.id, 30, "") }.getOrThrow()
        assertEquals("succeeded", waitJob(ext.id, 1_200_000))
        val extended = runBlocking { repo.song(runBlocking { repo.job(ext.id) }.getOrThrow().songId!!) }.getOrThrow()
        assertTrue(extended.durationMs > song.durationMs + 20_000)
        val wav = LocalAudio.export(ctx, extended.audioUrl, "wav").first
        assertTrue(wav.length() > 1_000_000)
        report("library", "rhythm, instrumental, extension, WAV export ok; songs=${runBlocking { repo.songs() }.getOrThrow().size}")

        // ---- still no traffic ----
        val tx = TrafficStats.getUidTxBytes(uid)
        val rx = TrafficStats.getUidRxBytes(uid)
        report("traffic", "tx $txBefore -> $tx, rx $rxBefore -> $rx")
        assertTrue(tx == TrafficStats.UNSUPPORTED.toLong() || tx - maxOf(txBefore, 0) == 0L)
        assertFalse(File(ctx.filesDir, "studio").listFiles().isNullOrEmpty())
    }
}
