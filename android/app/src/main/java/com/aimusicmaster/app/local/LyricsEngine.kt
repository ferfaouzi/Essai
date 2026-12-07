package com.aimusicmaster.app.local

import com.aimusicmaster.app.data.ApiException
import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.LyricsIn
import com.aimusicmaster.app.data.SongDraftDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * AI songwriter for standalone mode: calls the Claude Messages API directly from the phone with the key the user
 * typed in Settings (stored encrypted, never in the APK). Same prompt and output schema as the backend.
 *
 * Raw HTTP is used on purpose: the official Java SDK pulls in ~50 MB of dependencies, too heavy for a phone app.
 */
class LyricsEngine(private val http: OkHttpClient, private val catalog: LocalCatalog, private val apiKey: () -> String?) {

    fun systemPrompt(): String = SYSTEM_PROMPT_HEAD + """
- suggested_settings.styles must use only these ids: ${catalog.dto.styles.joinToString(", ") { it.id }}.
- suggested_settings.instruments must use only these ids: ${catalog.dto.instruments.joinToString(", ") { it.id }}.
- suggested_settings.vocals must be one of: ${catalog.dto.vocals.joinToString(", ")}.
- suggested_settings.key must be one of: ${catalog.dto.keys.joinToString(", ")}.
"""

    fun userMessage(req: LyricsIn): String {
        val parts = mutableListOf(ACTION_TEXT[req.action] ?: ACTION_TEXT.getValue("write"), "", "Idea / request: ${req.idea}")
        if (req.action != "assistant" || req.language.isNotBlank()) {
            parts += "Language: ${catalog.languagePromptNames[req.language] ?: req.language}"
        }
        if (req.songType.isNotBlank()) parts += "Song type: ${req.songType}"
        if (req.mood.isNotBlank()) parts += "Mood: ${req.mood}"
        if (req.names.isNotEmpty()) parts += "Names to include: " + req.names.joinToString(", ")
        req.settings?.let { s ->
            if (s.styles.isNotEmpty() || s.customStyle.isNotBlank()) {
                parts += "Requested styles: " + (s.styles + listOfNotNull(s.customStyle.ifBlank { null })).joinToString(", ")
            }
            if (s.instruments.isNotEmpty()) parts += "Requested instruments: " + s.instruments.joinToString(", ")
            s.bpm?.let { parts += "Tempo: $it BPM" }
            parts += "Vocals: ${s.vocals}"
        }
        if (req.existingLyrics.isNotBlank()) parts += listOf("", "Existing lyrics:", req.existingLyrics)
        return parts.joinToString("\n")
    }

    fun requestBody(req: LyricsIn): JsonObject = buildJsonObject {
        put("model", MODEL)
        put("max_tokens", 16000)
        put("fallbacks", "default")
        putJsonObject("thinking") { put("type", "adaptive") }
        putJsonObject("output_config") {
            put("effort", "high")
            putJsonObject("format") {
                put("type", "json_schema")
                put("schema", SCHEMA)
            }
        }
        put("system", systemPrompt())
        putJsonArray("messages") {
            add(buildJsonObject { put("role", "user"); put("content", userMessage(req)) })
        }
    }

    /** Blocking call, run it on Dispatchers.IO. Throws ApiException with the same codes as the backend. */
    fun writeSong(req: LyricsIn): SongDraftDto {
        val key = apiKey() ?: throw ApiException("local_anthropic_key_missing", 503)
        val request = Request.Builder()
            .url(LocalEndpoints.anthropic + "/v1/messages")
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .header("anthropic-beta", "server-side-fallback-2026-07-01")
            .post(AppJson.encodeToString(JsonObject.serializer(), requestBody(req)).toRequestBody(JSON))
            .build()
        val text = try {
            http.newCall(request).execute().use { r ->
                val body = r.body?.string().orEmpty()
                when {
                    r.code == 401 || r.code == 403 -> throw ApiException("lyrics_engine_auth_failed", 503)
                    r.code == 429 -> throw ApiException("lyrics_rate_limited", 429)
                    r.code == 529 -> throw ApiException("lyrics_engine_error_529", 502)
                    !r.isSuccessful -> throw ApiException("lyrics_engine_error_${r.code}", 502)
                }
                body
            }
        } catch (e: IOException) {
            throw ApiException("lyrics_engine_unreachable", 504)
        }
        return parseResponse(text)
    }

    companion object {
        const val MODEL = "claude-opus-5-5"
        private val JSON = "application/json".toMediaType()

        fun parseResponse(text: String): SongDraftDto {
            val root = try { AppJson.parseToJsonElement(text).jsonObject } catch (e: Exception) {
                throw ApiException("lyrics_engine_empty", 502)
            }
            if (root["stop_reason"]?.jsonPrimitive?.content == "refusal") throw ApiException("lyrics_request_declined", 422)
            val json = root["content"]?.jsonArray
                ?.map { it.jsonObject }
                ?.lastOrNull { it["type"]?.jsonPrimitive?.content == "text" }
                ?.get("text")?.jsonPrimitive?.content
                ?: throw ApiException("lyrics_engine_empty", 502)
            return try {
                AppJson.decodeFromString(SongDraftDto.serializer(), json)
            } catch (e: Exception) {
                throw ApiException("lyrics_engine_empty", 502)
            }
        }

        private fun str() = buildJsonObject { put("type", "string") }
        private fun int() = buildJsonObject { put("type", "integer") }
        private fun strList() = buildJsonObject { put("type", "array"); put("items", str()) }
        private fun obj(vararg fields: Pair<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(fields.toMap()))
            put("required", buildJsonArray { fields.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.first)) } })
            put("additionalProperties", false)
        }

        val SCHEMA: JsonObject = obj(
            "title" to str(),
            "language" to str(),
            "lyrics" to str(),
            "music_style" to str(),
            "rhythm_instructions" to str(),
            "instruments" to strList(),
            "vocal_direction" to str(),
            "production_notes" to str(),
            "generation_prompt" to str(),
            "rhyme_scheme" to str(),
            "pronunciation_notes" to str(),
            "suggested_settings" to obj(
                "styles" to strList(),
                "instruments" to strList(),
                "bpm" to int(),
                "vocals" to str(),
                "vocal_emotion" to str(),
                "key" to str(),
                "mood" to str(),
                "music_intensity" to int(),
                "vocal_intensity" to int(),
            ),
        )

        val ACTION_TEXT = mapOf(
            "write" to "Write a complete, original song from this idea.",
            "rewrite" to "Rewrite and improve the existing lyrics below: fix meter, rhyme and structure, strengthen the images " +
                "and the chorus, keep the original meaning, language and the best lines.",
            "alternative" to "Write a clearly different alternative version of this song (new angle, new chorus hook, " +
                "same language and theme).",
            "assistant" to "The user describes the song they want in their own words. Infer the language/dialect, genre fusion, " +
                "instruments, tempo, vocals and mood from the request, then write the complete song and a complete, " +
                "optimized generation prompt for an AI music model.",
        )

        private val SYSTEM_PROMPT_HEAD = """You are a professional songwriter, lyricist and music producer with deep knowledge of
Maghrebi, Arabic and international music. You write lyrics that real artists would record.

Craft rules:
- Every song follows this structure, each tag on its own line:
  [Intro] [Verse 1] [Pre-Chorus] [Chorus] [Verse 2] [Pre-Chorus] [Chorus] [Bridge] [Final Chorus] [Outro]
  Intro and Outro may be short spoken/hummed lines or a single ad-lib. Rap songs may use [Hook] for the chorus.
- Verses: 4-8 lines, concrete images and story progression; verse 2 must move the story forward, never repeat verse 1.
- Chorus: 4 lines, memorable hook, the emotional core, singable on a melody; the Final Chorus may vary one line.
- Consistent meter: lines in the same section have similar syllable counts so they fit one melody.
- Real rhymes in the target language (end rhyme, and internal rhyme for rap). State the scheme in rhyme_scheme.
- Avoid clichés, filler words, generic AI phrasing, nonsense, and repeating the same word to force a rhyme.
- Lines max 120 characters. Never write stage directions inside lyric lines except short ad-libs in parentheses.
- Respect the requested emotion, song type and any names the user gives (weave names in naturally, e.g. family and wedding songs).

Dialects (write natively, never translate word-for-word from Standard Arabic):
- Tunisian Derja (top priority): use authentic everyday Tunisian vocabulary and grammar, e.g. برشا، ياسر، توّا، شنوّة،
  علاش، كيفاش، باهي، يزّي، نحبّك، نستنّى، مشيت، ريت، خويا، يا لميمة، الحومة، البلاد، الزوالي، الغربة، الحرقة، عرس، الفرح،
  زغرطة، "و الله"، "يعيّشك". Use Tunisian verb forms (نِحْكي، نْحِب، ما نْحِبِّش، ماهوش، مانيش) and the negation ما...ش.
  Reference Tunisian culture when relevant (mezoued nights, the souk, the medina, the sea, Sidi Bou Said, harga/emigration,
  unemployment, the neighbourhood, wedding traditions like the outia and the henna). Rhymes must work in Tunisian pronunciation.
- Algerian and Moroccan Darija, Egyptian and Lebanese Arabic: use each dialect's own vocabulary, negation and pronunciation.
- Arabic dialects are written in Arabic script with shadda/sukun only where they help pronunciation.
- French, English, Spanish, Italian, Turkish: native idiomatic writing, never translated.

Music fields:
- music_style: one line, max 200 chars, comma separated: genres, instruments, tempo, vocal type, mood.
- generation_prompt: complete prompt for an AI music model, max 1800 chars.
- lyrics: full lyrics with [Section] tags on their own lines.
- pronunciation_notes: hints on dialect pronunciation for the singer (Latin transliteration of tricky words), or empty.
- music_style and generation_prompt are always in English (music models understand English best) but must name the
  regional genres and instruments explicitly.
"""
    }
}
