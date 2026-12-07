package com.aimusicmaster.app

import com.aimusicmaster.app.data.AppJson
import com.aimusicmaster.app.data.GenerateIn
import com.aimusicmaster.app.data.JobDto
import com.aimusicmaster.app.data.MusicSettingsDto
import com.aimusicmaster.app.data.SessionStore
import com.aimusicmaster.app.data.SongDraftDto
import com.aimusicmaster.app.data.SongDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test
    fun generateRequestUsesSnakeCaseAndOmitsNullBpm() {
        val json = AppJson.encodeToString(GenerateIn.serializer(), GenerateIn(mode = "custom", lyrics = "[Chorus]\nيا حبيبي",
            settings = MusicSettingsDto(styles = listOf("mezoued"), durationSeconds = 120)))
        assertTrue(json.contains("\"duration_seconds\":120"))
        assertTrue(json.contains("\"chorus_repeats\":2"))
        assertTrue(json.contains("يا حبيبي"))
        assertFalse(json.contains("\"bpm\""))
    }

    @Test
    fun parsesBackendSongAndIgnoresUnknownFields() {
        val raw = """{"id":"s1","parent_id":null,"title":"ارجع للبلاد","lyrics":"x","style":"Mezoued","generation_prompt":"p",
            "language":"tn","instrumental":false,"settings":{"generate":{}},"duration_ms":61000,"sample_rate":48000,"channels":2,
            "bitrate":192000,"waveform":[0.1,1.0],"provider":"elevenlabs","favorite":true,"created_at":"2026-01-01",
            "audio_url":"https://x/v1/songs/s1/audio","cover_url":"https://x/v1/songs/s1/cover","new_field":1}"""
        val song = AppJson.decodeFromString(SongDto.serializer(), raw)
        assertEquals(61000L, song.durationMs)
        assertEquals(2, song.channels)
        assertTrue(song.favorite)
        assertEquals("https://x/v1/songs/s1/audio", song.audioUrl)
    }

    @Test
    fun parsesJobAndDraft() {
        val job = AppJson.decodeFromString(JobDto.serializer(),
            """{"id":"j","kind":"song","status":"running","stage":"composing","progress":0.42,"error":null,"song_id":null,"created_at":"t"}""")
        assertTrue(job.isActive)
        val draft = AppJson.decodeFromString(SongDraftDto.serializer(),
            """{"id":"d","title":"t","language":"tn","lyrics":"[Verse 1]","music_style":"s","generation_prompt":"g",
               "suggested_settings":{"styles":["mezoued"],"bpm":104,"vocals":"male"}}""")
        assertEquals("s", draft.musicStyle)
        assertEquals(104, draft.suggestedSettings.bpm)
    }

    @Test
    fun normalizesServerUrl() {
        assertEquals("https://music.example.com", SessionStore.normalizeUrl(" music.example.com/ "))
        assertEquals("http://192.168.1.10:8000", SessionStore.normalizeUrl("http://192.168.1.10:8000/"))
    }
}
