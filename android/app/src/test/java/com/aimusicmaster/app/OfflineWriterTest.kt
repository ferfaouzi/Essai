package com.aimusicmaster.app

import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.local.LocalCatalog
import com.aimusicmaster.app.local.PromptBuilder
import com.aimusicmaster.app.local.offline.LocalLlm
import com.aimusicmaster.app.local.offline.OfflineSongWriter
import com.aimusicmaster.app.local.offline.PhraseLyricist
import com.aimusicmaster.app.local.offline.Theme
import com.aimusicmaster.app.synth.Composer
import com.aimusicmaster.app.synth.Renderer
import com.aimusicmaster.app.synth.SR
import com.aimusicmaster.app.synth.STYLES
import com.aimusicmaster.app.synth.SectionSpec
import com.aimusicmaster.app.synth.SongSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Offline edition logic that runs without a phone: local lyricist, style suggestions, AI output parsing, synth. */
class OfflineWriterTest {
    private val catalog = LocalCatalog.parse(File("src/main/assets/catalog.json").readText())
    private val bank = PhraseLyricist.parse(File("src/main/assets/lyricbank.json").readText())
    private val builder = PromptBuilder(catalog)
    private val noAi = OfflineSongWriter(catalog, bank) { null }

    /** Share of Arabic letters in the lyric lines (section tags like [Chorus] are not counted). */
    private fun arabicRatio(s: String): Double {
        val letters = s.lines().filterNot { it.trim().startsWith("[") }.joinToString("").filter { it.isLetter() }
        return letters.count { it in '؀'..'ۿ' }.toDouble() / letters.length
    }

    @Test
    fun phraseBankWritesFullSongsInEveryLanguageAndTheme() {
        for (lang in listOf("tn", "dz", "ma", "eg", "lb", "msa", "fr", "en", "es")) {
            for (type in listOf("romantic", "sad", "wedding", "motivational")) {
                val d = noAi.write(LyricsIn(idea = "une chanson / song / أغنية", language = lang, songType = type), seed = 7)
                val kinds = builder.parseSections(d.lyrics).map { it.kind }
                assertEquals("$lang/$type", listOf("intro", "verse", "pre-chorus", "chorus", "verse", "pre-chorus", "chorus", "bridge", "chorus", "outro"), kinds)
                val lines = builder.parseSections(d.lyrics).filter { it.kind == "verse" }.flatMap { it.lines }
                assertEquals("verse lines must not repeat ($lang/$type)", lines.size, lines.distinct().size)
                if (lang in setOf("tn", "dz", "ma", "eg", "lb", "msa")) assertTrue(arabicRatio(d.lyrics) > 0.9) else assertTrue(arabicRatio(d.lyrics) < 0.01)
                assertTrue(d.title.isNotBlank())
                assertTrue(d.suggestedSettings.styles.all { it in catalog.styleById })
                assertTrue(d.productionNotes.isNotBlank())
                assertTrue(noAi.lastEngine.startsWith("phrasebank"))
            }
        }
    }

    @Test
    fun namesAreWovenIntoTheLyrics() {
        val d = noAi.write(LyricsIn(idea = "عرس", language = "tn", songType = "wedding", names = listOf("سلمى", "أمين", "ريم")), seed = 3)
        for (n in listOf("سلمى", "أمين", "ريم")) assertTrue(n, d.lyrics.contains(n))
    }

    @Test
    fun differentSeedsGiveDifferentSongs() {
        val a = noAi.write(LyricsIn(idea = "love", language = "en"), seed = 1).lyrics
        val b = noAi.write(LyricsIn(idea = "love", language = "en"), seed = 2).lyrics
        assertFalse(a == b)
    }

    @Test
    fun styleSuggestionsFollowTheIdea() {
        assertEquals("mezoued", noAi.suggest(LyricsIn(idea = "أغنية عرس في الحومة", language = "tn")).styles.first())
        assertEquals("rai", noAi.suggest(LyricsIn(idea = "chanson triste style raï", language = "fr")).styles.first())
        assertEquals("tunisian_rap", noAi.suggest(LyricsIn(idea = "على الحومة", language = "tn", songType = "rap")).styles.first())
        val sad = noAi.suggest(LyricsIn(idea = "الغربة و الفراق", language = "tn"))
        assertEquals("melancholic", sad.mood)
        assertTrue(sad.key.startsWith("Maqam"))
        val fixed = noAi.suggest(LyricsIn(idea = "x", language = "en", settings = MusicSettingsDto(styles = listOf("jazz"), bpm = 140)))
        assertEquals(listOf("jazz"), fixed.styles)
        assertEquals(140, fixed.bpm)
        assertEquals("fr", noAi.ideas.detectLanguage("une chanson d'amour pour ma femme"))
        assertEquals("en", noAi.ideas.detectLanguage("a love song for my wife"))
        assertEquals("tn", noAi.ideas.detectLanguage("نحب أغنية برشا فرحانة"))
        assertEquals(Theme.SAD, noAi.ideas.theme(LyricsIn(idea = "الغربة و الدموع")))
    }

    @Test
    fun rewriteWithoutAiKeepsTheUsersLines() {
        val mine = "Je marche seul dans la rue\nLa nuit tombe sur moi\nJe pense à toi encore\nEt mon cœur ne sait pas\nReviens reviens\nJe t'attends ici"
        val d = noAi.write(LyricsIn(action = "rewrite", idea = "ma chanson", language = "fr", existingLyrics = mine), seed = 1)
        mine.lines().forEach { assertTrue(it, d.lyrics.contains(it)) }
        assertTrue(builder.parseSections(d.lyrics).count { it.kind == "chorus" } >= 2)
    }

    private val aiText = """STYLE: mezoued
MOOD: festive
TITLE: ليلة سلمى
[Intro]
هيا يا جماعة صفقو معانا الليلة
[Verse 1]
سلمى العروسة كيف القمرة في الليلة
و أمين فرحان واقف قدّام الشلّة
الحنّة في يدّيها و الفرحة متهلّلة
و الدار عامرة بالزغاريد و الطبلة
[Pre-Chorus]
زغرطي يا لميمة و فرّحي الحومة
الليلة ليلتنا و الفرحة مضمومة
[Chorus]
مبروك يا سلمى مبروك يا أمين
الفرحة في قلوبنا ليوم الدين
نرقصو للصباح و احنا فرحانين
يا ربّي دوّمها علينا سنين
[Verse 2]
جيناكم من بعيد و جبنا الهدية
و الطبّال يضرب و الزكرة مخفية
أمّ العريس تغنّي بصوت حنيّة
و الكل يصفّق يا ليلة بهيّة
[Bridge]
يا ليلة العمر ما تخلّصيش
خلّي الفرحة معانا و ما تمشيش
[Outro]
مبروك مبروك يا حبابنا
"""

    private class FakeLlm(val out: String) : LocalLlm {
        var prompts = mutableListOf<String>()
        override val modelName = "Fake"
        override fun unavailableReason(): String? = null
        override fun complete(prompt: String, grammar: String, maxTokens: Int, temperature: Float, seed: Int, onText: (String) -> Unit): String {
            prompts += prompt
            onText(out.take(20))
            return out
        }
        override fun cancel() {}
        override fun release() {}
    }

    @Test
    fun aiOutputIsParsedIntoTheSongStructure() {
        val llm = FakeLlm(aiText)
        val w = OfflineSongWriter(catalog, bank) { llm }
        val d = w.write(LyricsIn(idea = "أغنية عرس لسلمى و أمين", language = "tn", names = listOf("سلمى", "أمين")), seed = 5)
        assertEquals("ai", w.lastEngine)
        assertEquals("ليلة سلمى", d.title)
        assertEquals(listOf("mezoued"), d.suggestedSettings.styles)
        val secs = builder.parseSections(d.lyrics)
        assertEquals(10, secs.size)
        assertEquals(secs[3].lines, secs[8].lines) // final chorus = chorus
        assertTrue(llm.prompts.single().contains("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        assertTrue(llm.prompts.single().contains("سلمى"))
    }

    @Test
    fun wrongLanguageFromTheAiFallsBackToTheLocalLyricist() {
        val english = aiText.lines().joinToString("\n") { l ->
            if (l.startsWith("[") || l.startsWith("STYLE") || l.startsWith("MOOD") || l.startsWith("TITLE")) l else "this is an english line number ${l.length}"
        }
        val llm = FakeLlm(english)
        val w = OfflineSongWriter(catalog, bank) { llm }
        val d = w.write(LyricsIn(idea = "حب", language = "tn"), seed = 5)
        assertEquals(2, llm.prompts.size) // one retry
        assertTrue(w.lastEngine.startsWith("phrasebank"))
        assertTrue(arabicRatio(d.lyrics) > 0.9)
        assertNull(w.parseAi("TITLE: x\n[Intro]\nonly one section\n", w.ideas.analyze(LyricsIn(idea = "x", language = "en"), 1)))
    }

    @Test
    fun grammarLocksTheScriptOfTheSongLanguage() {
        val tn = noAi.grammar(noAi.ideas.analyze(LyricsIn(idea = "x", language = "tn"), 1))
        assertTrue(tn.contains("\\u0621-\\u064A"))
        assertFalse(tn.contains("a-zA-Z"))
        val fr = noAi.grammar(noAi.ideas.analyze(LyricsIn(idea = "x", language = "fr"), 1))
        assertTrue(fr.contains("a-zA-Z"))
        assertFalse(fr.contains("u0621"))
        for (tag in listOf("[Intro]", "[Verse 1]", "[Pre-Chorus]", "[Chorus]", "[Verse 2]", "[Bridge]", "[Outro]")) assertTrue(tn.contains(tag))
    }

    @Test
    fun synthCoversEveryCatalogStyleAndIsDeterministic() {
        catalog.dto.styles.forEach { assertNotNull(it.id, STYLES[it.id]) }
        val secs = listOf(SectionSpec("Intro", "intro", 4000), SectionSpec("Verse 1", "verse", 8000, 4), SectionSpec("Chorus", "chorus", 8000, 4))
        fun render(style: String, seed: Int, melody: Boolean = true): ShortArray {
            val comp = Composer(SongSpec(secs, listOf(style), bpm = 110, seed = seed, melody = melody)).compose()
            val out = ArrayList<Short>()
            Renderer(comp).render({ b, n -> for (i in 0 until n * 2) out += b[i] })
            return out.toShortArray()
        }
        val a = render("mezoued", 3)
        val b = render("mezoued", 3)
        assertTrue(a.contentEquals(b))
        assertTrue("at least 20 s of audio", a.size / 2 >= 20 * SR)
        val rms = kotlin.math.sqrt(a.fold(0.0) { acc, s -> acc + s.toDouble() * s } / a.size)
        assertTrue("not silent: rms=$rms", rms > 1000)
        assertTrue("no hard clipping", a.count { abs(it.toInt()) >= 32767 } < a.size / 1000)
        assertFalse(a.contentEquals(render("mezoued", 4)))
        assertFalse(a.contentEquals(render("mezoued", 3, melody = false)))
    }

    /** Writes the real prompts + grammars for the CI smoke run of the model on Linux (tools/llm-cli). */
    @Test
    fun exportPromptsForModelSmokeRun() {
        val dir = System.getProperty("llmPromptDir") ?: System.getenv("LLM_PROMPT_DIR") ?: return
        val out = File(dir).apply { mkdirs() }
        val cases = listOf(
            "tn_wedding" to LyricsIn(idea = "أغنية عرس لأختي سلمى و خطيبها أمين، مزود و فرحة", language = "tn", names = listOf("سلمى", "أمين")),
            "tn_sad" to LyricsIn(idea = "أغنية حزينة على الغربة و الحرقة و الأم", language = "tn"),
            "msa_love" to LyricsIn(idea = "قصيدة حب لحبيبة بعيدة", language = "msa"),
            "fr_life" to LyricsIn(idea = "une chanson pleine d'espoir sur les jeunes de mon quartier", language = "fr"),
            "en_love" to LyricsIn(idea = "a romantic song about meeting her by the sea", language = "en"),
        )
        for ((name, req) in cases) {
            val idea = noAi.ideas.analyze(req, 11)
            File(out, "$name.prompt.txt").writeText(noAi.prompt(req, idea, 11))
            File(out, "$name.grammar.txt").writeText(noAi.grammar(idea))
        }
    }
}
