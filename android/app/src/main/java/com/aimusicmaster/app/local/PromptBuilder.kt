package com.aimusicmaster.app.local

import android.content.Context
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.CatalogDto
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.StyleDto
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Catalog bundled in assets/catalog.json, exported from the backend (a backend test keeps both in sync). */
class LocalCatalog(val dto: CatalogDto, val languagePromptNames: Map<String, String>) {
    val styleById: Map<String, StyleDto> = dto.styles.associateBy { it.id }
    val instrumentNames: Map<String, String> = dto.instruments.associate { it.id to (it.names["en"] ?: it.id) }

    companion object {
        fun parse(text: String): LocalCatalog {
            val root = AppJson.parseToJsonElement(text).jsonObject
            val dto = AppJson.decodeFromJsonElement(CatalogDto.serializer(), root)
            val names = root["language_prompt_names"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
            return LocalCatalog(dto, names)
        }

        @Volatile private var cached: LocalCatalog? = null
        fun get(context: Context): LocalCatalog = cached ?: synchronized(this) {
            cached ?: parse(context.assets.open("catalog.json").bufferedReader().use { it.readText() }).also { cached = it }
        }
    }
}

class Section(val name: String, val lines: MutableList<String> = mutableListOf(), var durationMs: Int = 0) {
    val kind: String
        get() {
            val n = name.lowercase()
            for (k in listOf("pre-chorus", "chorus", "verse", "bridge", "intro", "outro", "break", "hook", "solo")) {
                if (k in n) return k
            }
            return "verse"
        }
}

/** Kotlin port of backend/app/prompt_builder.py, so standalone mode sends the same instructions as the server. */
class PromptBuilder(private val catalog: LocalCatalog) {

    fun parseSections(lyrics: String): List<Section> {
        val out = mutableListOf<Section>()
        var current: Section? = null
        for (raw in lyrics.lines()) {
            val line = raw.trim()
            val m = SECTION_RE.matchEntire(line)
            if (m != null) {
                current = Section(m.groupValues[1].trim()).also { out.add(it) }
            } else if (line.isNotEmpty()) {
                if (current == null) current = Section("Verse 1").also { out.add(it) }
                current.lines.add(line.take(200))
            }
        }
        return out
    }

    private fun intensityWord(v: Int) = if (v < 30) "soft and intimate" else if (v < 65) "balanced" else "high-energy and powerful"

    fun buildStyleLine(s: MusicSettingsDto, instrumental: Boolean): String {
        val parts = mutableListOf<String>()
        parts += s.styles.mapNotNull { catalog.styleById[it]?.names?.get("en") }
        if (s.customStyle.isNotBlank()) parts += s.customStyle
        parts += s.instruments.mapNotNull { catalog.instrumentNames[it] }
        s.bpm?.let { parts += "$it BPM" }
        if (s.key.isNotBlank() && s.key != "auto") parts += s.key
        if (s.mood.isNotBlank()) parts += s.mood
        if (!instrumental && s.vocals != "none") {
            var v = VOCAL_TEXT[s.vocals] ?: VOCAL_TEXT.getValue("male")
            if (s.vocalEmotion.isNotBlank()) v = "${s.vocalEmotion} $v"
            parts += v
            if (s.harmonies) parts += "vocal harmonies"
        } else parts += "instrumental"
        return parts.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
    }

    fun buildGenerationPrompt(
        s: MusicSettingsDto, language: String, instrumental: Boolean, title: String = "", description: String = "",
    ): String {
        val lines = mutableListOf<String>()
        val styles = s.styles.mapNotNull { catalog.styleById[it] }
        if (styles.isNotEmpty()) lines += "Genre fusion: " + styles.joinToString(" + ") { it.descriptor } + "."
        if (s.customStyle.isNotBlank()) lines += "Additional style: ${s.customStyle}."
        if (description.isNotBlank()) lines += "Song concept: $description"
        val inst = s.instruments.mapNotNull { catalog.instrumentNames[it] }
        if (inst.isNotEmpty()) lines += "Featured instruments: " + inst.joinToString(", ") + "."
        var bpm = s.bpm
        if (bpm == null && styles.isNotEmpty()) bpm = styles[0].bpm.let { (it.getOrElse(0) { 90 } + it.getOrElse(1) { 120 }) / 2 }
        if (bpm != null) lines += "Tempo $bpm BPM" + (if (s.groove.isNotBlank()) ", ${s.groove} groove" else "") + "."
        if (s.key.isNotBlank() && s.key != "auto") lines += "Key / mode: ${s.key}."
        if (s.mood.isNotBlank()) lines += "Mood: ${s.mood}."
        lines += "Arrangement energy: ${intensityWord(s.musicIntensity)}."
        if (s.arrangement.isNotBlank()) lines += "Arrangement notes: ${s.arrangement}."
        if (instrumental || s.vocals == "none") {
            lines += "Instrumental only, no vocals."
        } else {
            var v = VOCAL_TEXT[s.vocals] ?: VOCAL_TEXT.getValue("male")
            if (s.vocalEmotion.isNotBlank()) v = "${s.vocalEmotion}, $v"
            lines += "Vocals: $v, ${intensityWord(s.vocalIntensity)} delivery" +
                (if (s.harmonies) ", with backing harmonies" else "") + "."
            lines += "Sung in ${catalog.languagePromptNames[language] ?: language} with natural native pronunciation."
        }
        if (s.introSeconds > 0) lines += "Intro about ${s.introSeconds} seconds."
        if (s.instrumentalBreaks > 0) lines += "Include ${s.instrumentalBreaks} instrumental break(s)."
        lines += "Total length about ${s.durationSeconds} seconds. Professional mix and master, wide stereo image, radio-ready."
        if (title.isNotBlank()) lines += "Title: $title."
        return lines.joinToString("\n")
    }

    fun expandStructure(sections: List<Section>, s: MusicSettingsDto): MutableList<Section> {
        val out = mutableListOf<Section>()
        val hasIntro = sections.any { it.kind == "intro" }
        val hasOutro = sections.any { it.kind == "outro" }
        if (s.introSeconds > 0 && !hasIntro) out += Section("Intro")
        val choruses = sections.filter { it.kind == "chorus" }
        var breaksLeft = s.instrumentalBreaks
        for (sec in sections) {
            out += sec
            if (sec.kind == "chorus" && s.chorusRepeats > 1 && sec === choruses.last()) {
                repeat(s.chorusRepeats - 1) { out += Section(sec.name + " (repeat)", sec.lines.toMutableList()) }
            }
            if (breaksLeft > 0 && sec.kind == "chorus" && sec !== choruses.last()) {
                out += Section("Instrumental Break")
                breaksLeft--
            }
        }
        repeat(breaksLeft) { out.add(maxOf(out.size - 1, 0), Section("Instrumental Break")) }
        if (s.outroSeconds > 0 && !hasOutro) out += Section("Outro")
        return out
    }

    fun allocateDurations(sections: List<Section>, s: MusicSettingsDto): List<Section> {
        val total = s.durationSeconds * 1000
        var fixed = 0
        val weights = linkedMapOf<Int, Double>()
        sections.forEachIndexed { idx, sec ->
            when {
                sec.kind == "intro" && sec.lines.isEmpty() -> { sec.durationMs = maxOf(3000, s.introSeconds * 1000); fixed += sec.durationMs }
                sec.kind == "outro" && sec.lines.isEmpty() -> { sec.durationMs = maxOf(3000, s.outroSeconds * 1000); fixed += sec.durationMs }
                sec.lines.isEmpty() -> weights[idx] = 3.0
                else -> weights[idx] = maxOf(2.0, sec.lines.size.toDouble())
            }
        }
        val remaining = maxOf(total - fixed, 3000 * maxOf(weights.size, 1))
        val wsum = weights.values.sum().takeIf { it > 0 } ?: 1.0
        for ((idx, w) in weights) sections[idx].durationMs = minOf(120_000.0, maxOf(3000.0, remaining * w / wsum)).toInt()
        return sections
    }

    fun sectionPlan(lyrics: String, s: MusicSettingsDto, instrumental: Boolean): List<Section> {
        if (instrumental || lyrics.isBlank()) {
            val names = mutableListOf("Intro", "Main Theme", "Development", "Climax", "Outro")
            if (s.instrumentalBreaks > 0) names.add(3, "Breakdown")
            val w = mapOf("Intro" to 1, "Main Theme" to 3, "Development" to 3, "Breakdown" to 2, "Climax" to 3, "Outro" to 1)
            val total = s.durationSeconds * 1000.0
            val wsum = names.sumOf { w.getValue(it) }
            return names.map { Section(it, durationMs = minOf(120_000.0, maxOf(3000.0, total * w.getValue(it) / wsum)).toInt()) }
        }
        return allocateDurations(expandStructure(parseSections(lyrics), s), s)
    }

    fun lyricsWithStructure(plan: List<Section>): String = plan.joinToString("\n\n") { sec ->
        val tag = if (sec.lines.isEmpty() && sec.kind == "break") "Inst" else sec.name.replace(" (repeat)", "")
        "[$tag]" + if (sec.lines.isNotEmpty()) "\n" + sec.lines.joinToString("\n") else ""
    }

    companion object {
        private val SECTION_RE = Regex("""^\s*\[([^\]]{1,60})\]\s*$""")
        val VOCAL_TEXT = mapOf(
            "male" to "powerful male lead vocal",
            "female" to "expressive female lead vocal",
            "duet" to "male and female duet, alternating verses and singing the chorus together",
            "group" to "group vocals, chorus sung by many voices",
            "male_with_female_backing" to "male lead vocal with female backing vocals",
            "female_with_male_backing" to "female lead vocal with male backing vocals",
            "none" to "no vocals",
        )
    }
}
