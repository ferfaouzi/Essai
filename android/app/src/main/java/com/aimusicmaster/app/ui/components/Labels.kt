package com.aimusicmaster.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.core.os.ConfigurationCompat
import androidx.compose.ui.platform.LocalConfiguration
import com.aimusicmaster.app.R

/** Current UI language code (ar / fr / en) used to pick names from the backend catalog. */
@Composable
fun uiLang(): String {
    val tag = ConfigurationCompat.getLocales(LocalConfiguration.current)[0]?.language ?: "en"
    return when (tag) { "ar", "fr" -> tag; else -> "en" }
}

@Composable
fun vocalLabel(id: String): String = stringResource(
    when (id) {
        "male" -> R.string.vocal_male
        "female" -> R.string.vocal_female
        "duet" -> R.string.vocal_duet
        "group" -> R.string.vocal_group
        "male_with_female_backing" -> R.string.vocal_male_female_backing
        "female_with_male_backing" -> R.string.vocal_female_male_backing
        else -> R.string.vocal_none
    }
)

val VOCAL_IDS = listOf("male", "female", "duet", "group", "male_with_female_backing", "female_with_male_backing", "none")

@Composable
fun songTypeLabel(id: String): String = when (id) {
    "complete" -> stringResource(R.string.type_complete)
    "story" -> stringResource(R.string.type_story)
    "romantic" -> stringResource(R.string.type_romantic)
    "sad" -> stringResource(R.string.type_sad)
    "social" -> stringResource(R.string.type_social)
    "protest" -> stringResource(R.string.type_protest)
    "comedy" -> stringResource(R.string.type_comedy)
    "wedding" -> stringResource(R.string.type_wedding)
    "children" -> stringResource(R.string.type_children)
    "patriotic" -> stringResource(R.string.type_patriotic)
    "rap" -> stringResource(R.string.type_rap)
    "freestyle" -> stringResource(R.string.type_freestyle)
    "anthem_chorus" -> stringResource(R.string.type_anthem)
    "family_names" -> stringResource(R.string.type_family)
    "religious" -> stringResource(R.string.type_religious)
    "motivational" -> stringResource(R.string.type_motivational)
    else -> id
}

@Composable
fun moodLabel(id: String): String = when (id) {
    "" -> stringResource(R.string.auto)
    "happy" -> stringResource(R.string.mood_happy)
    "sad" -> stringResource(R.string.mood_sad)
    "romantic" -> stringResource(R.string.mood_romantic)
    "nostalgic" -> stringResource(R.string.mood_nostalgic)
    "angry" -> stringResource(R.string.mood_angry)
    "hopeful" -> stringResource(R.string.mood_hopeful)
    "festive" -> stringResource(R.string.mood_festive)
    "melancholic" -> stringResource(R.string.mood_melancholic)
    "epic" -> stringResource(R.string.mood_epic)
    "calm" -> stringResource(R.string.mood_calm)
    "dark" -> stringResource(R.string.mood_dark)
    "playful" -> stringResource(R.string.mood_playful)
    else -> id
}

@Composable
fun regionLabel(id: String): String = stringResource(
    when (id) {
        "tunisia" -> R.string.region_tunisia
        "algeria" -> R.string.region_algeria
        "morocco" -> R.string.region_morocco
        "arabic" -> R.string.region_arabic
        else -> R.string.region_international
    }
)

val REGIONS = listOf("tunisia", "algeria", "morocco", "arabic", "international")

@Composable
fun stageLabel(stage: String): String = stringResource(
    when (stage) {
        "queued", "starting" -> R.string.stage_queued
        "writing_lyrics" -> R.string.stage_writing_lyrics
        "queued_at_provider" -> R.string.stage_provider_queue
        "composing" -> R.string.stage_composing
        "voice" -> R.string.stage_voice
        "ace_planning" -> R.string.stage_ace_planning
        "ace_singing" -> R.string.stage_ace_singing
        "ace_mixing" -> R.string.stage_ace_mixing
        "ace_prep" -> R.string.stage_ace_prep
        "ace_music" -> R.string.stage_ace_music
        "ace_voice" -> R.string.stage_ace_voice
        "ace_instruments" -> R.string.stage_ace_instruments
        "ace_render" -> R.string.stage_ace_render
        "ace_master" -> R.string.stage_ace_master
        "ace_export" -> R.string.stage_ace_export
        "waiting" -> R.string.stage_waiting
        "downloading" -> R.string.stage_downloading
        "merging" -> R.string.stage_merging
        "processing" -> R.string.stage_processing
        "done" -> R.string.stage_done
        "failed" -> R.string.stage_failed
        "cancelled" -> R.string.stage_cancelled
        else -> R.string.stage_composing
    }
)
