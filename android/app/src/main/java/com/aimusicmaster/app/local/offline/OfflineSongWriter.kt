package com.aimusicmaster.app.local.offline

import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.data.SuggestedSettingsDto
import com.aimusicmaster.app.local.LocalCatalog
import com.aimusicmaster.app.local.PromptBuilder
import com.aimusicmaster.app.local.Section
import kotlin.random.Random

/**
 * Songwriter of the offline edition. Uses the on-device AI model (Qwen3 through llama.cpp) when the phone can run it,
 * and the phrase-bank lyricist otherwise. Never touches the network.
 */
class OfflineSongWriter(
    private val catalog: LocalCatalog,
    private val phrases: PhraseLyricist,
    private val llm: () -> LocalLlm?,
) {
    val ideas = SongIdeas(catalog)
    private val builder = PromptBuilder(catalog)

    /** How the last draft was written: "ai" or "phrasebank" (+ reason when the AI was not used). */
    @Volatile var lastEngine: String = ""
        private set

    fun cancel() { llm()?.cancel() }

    fun write(req: LyricsIn, seed: Int = Random.nextInt(1, Int.MAX_VALUE)): SongDraftDto {
        val idea = ideas.analyze(req, seed)
        val model = llm()
        val reason = model?.unavailableReason() ?: if (model == null) "model_missing" else null
        var ai: AiSong? = null
        var aiError: String? = reason
        if (model != null && reason == null) {
            LiveWriting.start()
            try {
                for (attempt in 0 until 2) {
                    val r = aiWrite(model, req, idea, seed + attempt * 7919)
                    if (r != null) { ai = r; break }
                    aiError = "ai_output_rejected:$lastReject"
                }
            } catch (e: ApiException) {
                throw e
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                aiError = e.message ?: "ai_failed"
            } finally {
                LiveWriting.stop()
            }
        }
        val s0 = idea.settings
        val draftSettings = if (ai != null && idea.explicitStyles.isEmpty() && ai.style != null) {
            val st = catalog.styleById.getValue(ai.style)
            val bpm = req.settings?.bpm ?: s0.bpm.coerceIn(st.bpm.getOrElse(0) { 60 }, st.bpm.getOrElse(1) { 200 })
            s0.copy(styles = listOf(ai.style), bpm = bpm, mood = req.mood.ifBlank { ai.mood ?: s0.mood })
        } else s0
        val (title, lyrics, scheme) = if (ai != null) {
            lastEngine = "ai"
            Triple(ai.title, ai.lyrics, "AABB / ABAB")
        } else {
            lastEngine = "phrasebank" + (aiError?.let { ":$it" } ?: "")
            phraseSong(req, idea, seed)
        }
        val settings = MusicSettingsDto(styles = draftSettings.styles, instruments = draftSettings.instruments, bpm = draftSettings.bpm,
            vocals = draftSettings.vocals, vocalEmotion = draftSettings.vocalEmotion, key = draftSettings.key, mood = draftSettings.mood,
            musicIntensity = draftSettings.musicIntensity, vocalIntensity = draftSettings.vocalIntensity)
        val st = draftSettings.styles.mapNotNull { catalog.styleById[it] }
        return SongDraftDto(
            title = title,
            language = idea.language,
            lyrics = lyrics,
            musicStyle = builder.buildStyleLine(settings, false),
            rhythmInstructions = "${draftSettings.bpm} BPM" + (st.firstOrNull()?.descriptor?.let { ", $it" } ?: ""),
            instruments = draftSettings.instruments.mapNotNull { catalog.instrumentNames[it] },
            vocalDirection = "${draftSettings.vocalEmotion} ${PromptBuilder.VOCAL_TEXT[draftSettings.vocals] ?: ""}".trim(),
            productionNotes = engineNote(idea, ai != null, aiError),
            generationPrompt = builder.buildGenerationPrompt(settings, idea.language, false, title, req.idea),
            rhymeScheme = scheme,
            pronunciationNotes = "",
            suggestedSettings = draftSettings,
        )
    }

    /** Settings suggestion only (styles, tempo, mood, key) for a short idea: instant, no AI needed. */
    fun suggest(req: LyricsIn, seed: Int = 1): SuggestedSettingsDto = ideas.analyze(req, seed).settings

    private fun phraseSong(req: LyricsIn, idea: SongIdea, seed: Int): Triple<String, String, String> {
        // A short idea that is not a description ("Ya lmima") is a title; a description gets a title from the bank.
        val words = req.idea.trim().split(Regex("\\s+"))
        val hint = req.idea.trim().takeIf { req.action != "assistant" && words.size <= 4 && it.length <= 30 } ?: ""
        if (req.action == "rewrite" && req.existingLyrics.isNotBlank()) {
            return Triple(hint.ifBlank { req.idea.take(40) }, restructure(req.existingLyrics, idea, seed), "kept from the original")
        }
        val r = phrases.write(idea.bankLanguage, idea.theme, req.names, hint, seed)
        return Triple(r.title, r.lyrics, r.rhymeScheme)
    }

    /** Without AI a rewrite keeps the user's own lines and puts them into a full song structure. */
    fun restructure(existing: String, idea: SongIdea, seed: Int): String {
        val secs = builder.parseSections(existing)
        val out = mutableListOf<Section>()
        if (secs.size <= 1) {
            val lines = secs.firstOrNull()?.lines.orEmpty()
            val chunks = lines.chunked(4)
            val names = listOf("Verse 1", "Chorus", "Verse 2", "Bridge")
            chunks.forEachIndexed { i, c -> out += Section(names.getOrElse(i) { "Verse ${i - 1}" }, c.toMutableList()) }
        } else out += secs
        val chorus = out.firstOrNull { it.kind == "chorus" } ?: run {
            val hook = phrases.write(idea.bankLanguage, idea.theme, emptyList(), "", seed).lyrics
            builder.parseSections(hook).first { it.kind == "chorus" }.also { c -> out.add(minOf(1, out.size), Section("Chorus", c.lines)) }
        }
        if (out.count { it.kind == "chorus" } < 2) {
            val v2 = out.indexOfFirst { it.name.startsWith("Verse 2") }
            if (v2 >= 0) out.add(v2 + 1, Section("Chorus", chorus.lines.toMutableList()))
            out += Section("Final Chorus", chorus.lines.toMutableList())
        }
        return out.joinToString("\n\n") { s -> "[${s.name}]\n" + s.lines.joinToString("\n") }
    }

    private fun engineNote(idea: SongIdea, ai: Boolean, err: String?): String {
        val m = llm()?.modelName ?: "AI"
        return when (idea.bankLanguage) {
            "tn", "msa" -> if (ai) "كتبها الذكاء الاصطناعي المحلي ($m) على هاتفك، بدون إنترنت." else "كتبها كاتب الكلمات المحلي (بنك جمل، بدون ذكاء اصطناعي)" + reasonAr(err)
            "fr" -> if (ai) "Écrit par l'IA locale ($m) sur votre téléphone, sans Internet." else "Écrit par le parolier local (banque de phrases, sans IA)" + reasonFr(err)
            else -> if (ai) "Written by the on-device AI ($m) on your phone, no Internet." else "Written by the local lyricist (phrase bank, no AI)" + reasonEn(err)
        } + if (!ai && idea.language !in setOf("tn", "msa", "fr", "en")) " [${idea.language} → ${idea.bankLanguage}]" else ""
    }

    private fun reasonFr(e: String?) = when (e) { "not_enough_ram" -> " : mémoire du téléphone insuffisante pour l'IA."; null, "model_missing" -> "."; else -> " : l'IA n'a pas donné un texte valable." }
    private fun reasonEn(e: String?) = when (e) { "not_enough_ram" -> ": not enough memory for the AI on this phone."; null, "model_missing" -> "."; else -> ": the AI did not produce valid lyrics." }
    private fun reasonAr(e: String?) = when (e) { "not_enough_ram" -> "، ذاكرة الهاتف لا تكفي للذكاء الاصطناعي."; else -> "." }

    // ------------------------------------------------------------------ AI path

    class AiSong(val title: String, val lyrics: String, val style: String?, val mood: String?)

    fun prompt(req: LyricsIn, idea: SongIdea, seed: Int): String {
        val langName = catalog.languagePromptNames[idea.language] ?: idea.language
        val rules = buildList {
            add("Write every lyric line in $langName. Never switch to another language and never translate.")
            if (idea.language == "tn") add("Use natural everyday Tunisian Derja as people speak it, not Standard Arabic.")
            if (idea.language in setOf("dz", "ma", "eg", "lb")) add("Use the real everyday words and negation of this dialect, not Standard Arabic.")
            if (idea.language == "msa") add("Use correct, elegant Modern Standard Arabic.")
            add("Each section rhymes: lines end with the same sound. Short lines of 4 to 9 words, similar length, so they fit one melody.")
            add("Use concrete images and a story. Verse 2 moves the story forward. The chorus is a short, catchy hook.")
            add("No explanations, no translations, no emojis, no stage directions.")
        }
        val user = buildList {
            add(when (req.action) {
                "rewrite" -> "Rewrite and improve these lyrics (better rhymes, meter and chorus), keep their meaning and language."
                "alternative" -> "Write a clearly different new version of this song idea (new angle, new chorus)."
                else -> "Write a complete original song."
            })
            add("Song idea: ${req.idea.take(1200)}")
            if (req.songType.isNotBlank() && req.songType != "complete") add("Song type: ${req.songType.replace('_', ' ')}")
            add("Mood: ${req.mood.ifBlank { idea.settings.mood }}")
            if (req.names.isNotEmpty()) add("These names must appear in the lyrics: " + req.names.joinToString(", "))
            if (req.existingLyrics.isNotBlank()) add("Existing lyrics:\n" + req.existingLyrics.take(3000))
            if (idea.language == idea.bankLanguage) {
                val ex = phrases.sample(idea.bankLanguage, idea.theme, if (idea.language == "tn") 8 else 4, seed)
                if (ex.isNotEmpty()) add("Example lines in this language, only to show the dialect (do not copy them):\n" + ex.joinToString("\n") { "- $it" })
            }
            add("Answer in exactly this format:\nTITLE: <short title>\n[Intro] 1 line\n[Verse 1] 4 lines\n[Pre-Chorus] 2 lines\n" +
                "[Chorus] 4 lines\n[Verse 2] 4 lines\n[Bridge] 2 lines\n[Outro] 1 line")
        }
        return "<|im_start|>system\nYou are an award-winning songwriter.\n" + rules.joinToString("\n") { "- $it" } +
            "<|im_end|>\n<|im_start|>user\n" + user.joinToString("\n\n") + " /no_think<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    /**
     * GBNF grammar: the exact song structure, and lines written only with the letters of the song's script
     * (Arabic letters for Arabic dialects, Latin letters otherwise), so the model cannot switch language,
     * write emojis or empty lines. Styles, tempo and mood come from [SongIdeas], which is more reliable than a small model.
     */
    fun grammar(idea: SongIdea): String {
        val arabic = idea.language in ARABIC_LANGS
        val letters = if (arabic) "\\u0621-\\u064A\\u066E-\\u06D3" else "a-zA-Z\\u00C0-\\u024F"
        val marks = if (arabic) "\\u064B-\\u065F\\u0670\\u0640\\u060C\\u061B\\u061F" else "'\\u2019"
        return """
root ::= "TITLE: " title "[Intro]\n" ln "[Verse 1]\n" ln ln ln ln "[Pre-Chorus]\n" ln ln "[Chorus]\n" ln ln ln ln "[Verse 2]\n" ln ln ln ln "[Bridge]\n" ln ln "[Outro]\n" ln
title ::= lc lb{1,40} "\n"
ln ::= lc lb{6,70} "\n"
lc ::= [$letters]
lb ::= [$letters$marks ,.!?()\u2026\u00AB\u00BB-]
""".trim()
    }

    private val sectionOrder = listOf("Intro", "Verse 1", "Pre-Chorus", "Chorus", "Verse 2", "Bridge", "Outro")

    fun aiWrite(model: LocalLlm, req: LyricsIn, idea: SongIdea, seed: Int): AiSong? {
        val text = model.complete(prompt(req, idea, seed), grammar(idea), 1100, 0.7f, seed) { LiveWriting.update(it) }
        return parseAi(text, idea)
    }

    /** Why the last AI text was refused (for the engine note and the test logs). */
    @Volatile var lastReject: String = ""

    fun parseAi(text: String, idea: SongIdea): AiSong? {
        var style: String? = null
        var mood: String? = null
        var title = ""
        val sections = linkedMapOf<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("STYLE:") -> style = line.removePrefix("STYLE:").trim().takeIf { it in catalog.styleById }
                line.startsWith("MOOD:") -> mood = line.removePrefix("MOOD:").trim()
                line.startsWith("TITLE:") -> title = line.removePrefix("TITLE:").trim()
                line.startsWith("[") && line.endsWith("]") -> cur = mutableListOf<String>().also { sections[line.trim('[', ']')] = it }
                line.isNotEmpty() -> cur?.add(clean(line))
            }
        }
        fun reject(why: String): AiSong? { lastReject = why; return null }
        if (sectionOrder.any { sections[it].isNullOrEmpty() }) return reject("missing_section")
        if (title.isBlank()) return reject("no_title")
        val all = sections.values.flatten()
        // songs repeat lines (the chorus above all): only a text that is mostly the same few lines is refused
        if (all.distinct().size < all.size * 0.5) return reject("repetitive")
        val letters = all.joinToString("").filter { it.isLetter() }
        if (letters.isEmpty()) return reject("empty")
        val arabic = letters.count { it in '\u0600'..'\u06FF' }.toDouble() / letters.length
        val wantArabic = idea.language in setOf("tn", "dz", "ma", "eg", "lb", "msa")
        if (wantArabic && arabic < 0.8) return reject("not_arabic")
        if (!wantArabic && arabic > 0.05) return reject("arabic_in_latin_song")
        if (idea.language == "fr" && detect(all) != "fr") return reject("not_french")
        val chorus = sections.getValue("Chorus")
        val order = listOf("Intro" to "Intro", "Verse 1" to "Verse 1", "Pre-Chorus" to "Pre-Chorus", "Chorus" to "Chorus",
            "Verse 2" to "Verse 2", "Pre-Chorus" to "Pre-Chorus", "Chorus" to "Chorus", "Bridge" to "Bridge", "Final Chorus" to "Chorus", "Outro" to "Outro")
        val lyrics = order.joinToString("\n\n") { (tag, src) -> "[$tag]\n" + (if (src == "Chorus") chorus else sections.getValue(src)).joinToString("\n") }
        return AiSong(title.take(80), lyrics, style, mood?.takeIf { it in catalog.dto.moods })
    }

    /** Removes the small model's tics: runs of the same punctuation ("’’’’", "!!!!") and stray spaces. */
    private fun clean(line: String): String =
        line.replace(Regex("([\\p{P}])\\1{1,}"), "$1").replace(Regex("\\s{2,}"), " ").trim().trimEnd(',', '’', '\'')

    private fun detect(lines: List<String>) = ideas.detectLanguage(lines.joinToString(" "))

    companion object {
        val ARABIC_LANGS = setOf("tn", "dz", "ma", "eg", "lb", "msa")
    }
}
