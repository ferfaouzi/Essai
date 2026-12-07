package com.aimusicmaster.app

import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.local.ElevenLabs
import com.aimusicmaster.app.local.LocalCatalog
import com.aimusicmaster.app.local.LyricsEngine
import com.aimusicmaster.app.local.MusicJob
import com.aimusicmaster.app.local.PromptBuilder
import com.aimusicmaster.app.data.LyricsIn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Standalone mode re-implements the backend's prompt builder in Kotlin. These tests compare it with golden outputs
 * produced by the Python backend (backend/export_golden.py), so both modes send the same instructions to the models.
 */
class PromptParityTest {
    private val catalog = LocalCatalog.parse(File("src/main/assets/catalog.json").readText())
    private val builder = PromptBuilder(catalog)
    private val golden = AppJson.parseToJsonElement(
        javaClass.classLoader!!.getResource("prompt_golden.json")!!.readText()
    ).jsonArray.map { it.jsonObject }

    @Test
    fun goldenCasesMatchBackend() {
        assertEquals(3, golden.size)
        for (case in golden) {
            val name = case["name"]!!.jsonPrimitive.content
            val s = AppJson.decodeFromJsonElement(MusicSettingsDto.serializer(), case["settings"]!!)
            val lyrics = case["lyrics"]!!.jsonPrimitive.content
            val language = case["language"]!!.jsonPrimitive.content
            val inst = case["instrumental"]!!.jsonPrimitive.boolean
            val style = builder.buildStyleLine(s, inst)
            assertEquals(name, case["style_line"]!!.jsonPrimitive.content, style)
            val prompt = builder.buildGenerationPrompt(s, language, inst, case["title"]!!.jsonPrimitive.content,
                case["description"]!!.jsonPrimitive.content)
            assertEquals(name, case["prompt"]!!.jsonPrimitive.content, prompt)
            val plan = builder.sectionPlan(lyrics, s, inst)
            val expected = case["plan"]!!.jsonArray.map { it.jsonObject }
            assertEquals(name, expected.map { it["name"]!!.jsonPrimitive.content }, plan.map { it.name })
            assertEquals(name, expected.map { it["duration_ms"]!!.jsonPrimitive.int }, plan.map { it.durationMs })
            assertEquals(name, expected.map { o -> o["lines"]!!.jsonArray.map { it.jsonPrimitive.content } }, plan.map { it.lines.toList() })
            assertEquals(name, case["tagged_lyrics"]!!.jsonPrimitive.content, builder.lyricsWithStructure(plan))
            val body = ElevenLabs.buildBody(MusicJob(style, prompt, plan, lyrics.isNotBlank(), inst, s.durationSeconds * 1000, 42, s.quality))
            assertEquals(name, case["elevenlabs_body"]!!.jsonObject, body)
        }
    }

    @Test
    fun claudeRequestUsesStructuredOutputAndCatalogIds() {
        val engine = LyricsEngine(okhttp3.OkHttpClient(), catalog) { "k" }
        val body = engine.requestBody(LyricsIn(idea = "حب", language = "tn"))
        assertEquals("claude-opus-5-5", body["model"]!!.jsonPrimitive.content)
        assertEquals("adaptive", body["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val oc = body["output_config"]!!.jsonObject
        assertEquals("json_schema", oc["format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val schema = oc["format"]!!.jsonObject["schema"] as JsonObject
        assertEquals(12, schema["required"]!!.jsonArray.size)
        val system = body["system"]!!.jsonPrimitive.content
        assertTrue(system.contains("mezoued") && system.contains("darbouka") && system.contains("Tunisian Derja"))
        val user = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(user.contains("Language: Tunisian"))
    }

    @Test
    fun claudeResponseParsing() {
        val draft = """{"title":"T","language":"tn","lyrics":"[Chorus]\nx","music_style":"m","rhythm_instructions":"r",
            "instruments":["darbouka"],"vocal_direction":"v","production_notes":"p","generation_prompt":"g","rhyme_scheme":"AABB",
            "pronunciation_notes":"","suggested_settings":{"styles":["mezoued"],"instruments":[],"bpm":100,"vocals":"male",
            "vocal_emotion":"","key":"auto","mood":"sad","music_intensity":50,"vocal_intensity":60}}"""
        val resp = AppJson.encodeToString(JsonObject.serializer(), JsonObject(mapOf(
            "stop_reason" to kotlinx.serialization.json.JsonPrimitive("end_turn"),
            "content" to kotlinx.serialization.json.JsonArray(listOf(
                JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("thinking"))),
                JsonObject(mapOf("type" to kotlinx.serialization.json.JsonPrimitive("text"),
                    "text" to kotlinx.serialization.json.JsonPrimitive(draft))),
            )),
        )))
        val d = LyricsEngine.parseResponse(resp)
        assertEquals("T", d.title)
        assertEquals(listOf("mezoued"), d.suggestedSettings.styles)
        val refused = """{"stop_reason":"refusal","content":[]}"""
        val code = runCatching { LyricsEngine.parseResponse(refused) }.exceptionOrNull() as com.aimusicmaster.app.data.ApiException
        assertEquals("lyrics_request_declined", code.code)
    }
}
