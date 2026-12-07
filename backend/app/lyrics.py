"""AI songwriter built on Claude (Anthropic API). The API key lives only on the server."""
import logging

import anthropic
from fastapi import HTTPException
from pydantic import BaseModel, Field

from .config import get_settings
from .schemas import LyricsIn
from .styles import LANGUAGE_PROMPT_NAMES, STYLES, VOCALS, INSTRUMENTS, KEYS

log = logging.getLogger("lyrics")


class SuggestedSettings(BaseModel):
    styles: list[str] = Field(description="Style ids from the catalog, most important first (1-3).")
    instruments: list[str] = Field(description="Instrument ids from the catalog.")
    bpm: int = Field(description="Tempo between 60 and 200.")
    vocals: str = Field(description="One of the vocal ids.")
    vocal_emotion: str
    key: str = Field(description="A key from the catalog, or 'auto'.")
    mood: str
    music_intensity: int = Field(description="0-100")
    vocal_intensity: int = Field(description="0-100")


class SongDraftOut(BaseModel):
    title: str
    language: str
    lyrics: str = Field(description="Full lyrics with [Section] tags on their own lines.")
    music_style: str = Field(description="One line, max 200 chars, comma separated: genres, instruments, tempo, vocal type, mood. English.")
    rhythm_instructions: str
    instruments: list[str]
    vocal_direction: str
    production_notes: str
    generation_prompt: str = Field(description="Complete English prompt for an AI music model, max 1800 chars.")
    rhyme_scheme: str
    pronunciation_notes: str = Field(description="Hints on dialect pronunciation for the singer (Latin transliteration of tricky words), or empty.")
    suggested_settings: SuggestedSettings


SYSTEM_PROMPT = f"""You are a professional songwriter, lyricist and music producer with deep knowledge of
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
- music_style and generation_prompt are always in English (music models understand English best) but must name the
  regional genres and instruments explicitly.
- suggested_settings.styles must use only these ids: {', '.join(s['id'] for s in STYLES)}.
- suggested_settings.instruments must use only these ids: {', '.join(i['id'] for i in INSTRUMENTS)}.
- suggested_settings.vocals must be one of: {', '.join(VOCALS)}.
- suggested_settings.key must be one of: {', '.join(KEYS)}.
"""

ACTION_TEXT = {
    "write": "Write a complete, original song from this idea.",
    "rewrite": "Rewrite and improve the existing lyrics below: fix meter, rhyme and structure, strengthen the images "
               "and the chorus, keep the original meaning, language and the best lines.",
    "alternative": "Write a clearly different alternative version of this song (new angle, new chorus hook, "
                   "same language and theme).",
    "assistant": "The user describes the song they want in their own words. Infer the language/dialect, genre fusion, "
                 "instruments, tempo, vocals and mood from the request, then write the complete song and a complete, "
                 "optimized generation prompt for an AI music model.",
}


def build_user_message(req: LyricsIn) -> str:
    parts = [ACTION_TEXT[req.action], "", f"Idea / request: {req.idea}"]
    if req.action != "assistant" or req.language:
        parts.append(f"Language: {LANGUAGE_PROMPT_NAMES.get(req.language, req.language)}")
    if req.song_type:
        parts.append(f"Song type: {req.song_type}")
    if req.mood:
        parts.append(f"Mood: {req.mood}")
    if req.names:
        parts.append("Names to include: " + ", ".join(req.names))
    if req.settings:
        s = req.settings
        if s.styles or s.custom_style:
            parts.append("Requested styles: " + ", ".join(s.styles + ([s.custom_style] if s.custom_style else [])))
        if s.instruments:
            parts.append("Requested instruments: " + ", ".join(s.instruments))
        if s.bpm:
            parts.append(f"Tempo: {s.bpm} BPM")
        parts.append(f"Vocals: {s.vocals}")
    if req.existing_lyrics:
        parts += ["", "Existing lyrics:", req.existing_lyrics]
    return "\n".join(parts)


_client: anthropic.AsyncAnthropic | None = None


def client() -> anthropic.AsyncAnthropic:
    global _client
    s = get_settings()
    if not s.anthropic_api_key:
        raise HTTPException(503, "lyrics_engine_not_configured: set ANTHROPIC_API_KEY on the server")
    if _client is None:
        _client = anthropic.AsyncAnthropic(api_key=s.anthropic_api_key, max_retries=2, timeout=300)
    return _client


async def write_song(req: LyricsIn) -> SongDraftOut:
    s = get_settings()
    try:
        response = await client().beta.messages.parse(
            model=s.lyrics_model,
            max_tokens=16000,
            betas=["server-side-fallback-2026-07-01"],
            fallbacks="default",
            thinking={"type": "adaptive"},
            output_config={"effort": s.lyrics_effort},
            system=SYSTEM_PROMPT,
            messages=[{"role": "user", "content": build_user_message(req)}],
            output_format=SongDraftOut,
        )
    except anthropic.RateLimitError:
        raise HTTPException(429, "lyrics_rate_limited")
    except anthropic.AuthenticationError:
        log.exception("anthropic auth failed")
        raise HTTPException(503, "lyrics_engine_auth_failed")
    except anthropic.APIStatusError as e:
        log.exception("anthropic error")
        raise HTTPException(502, f"lyrics_engine_error_{e.status_code}")
    except anthropic.APIConnectionError:
        raise HTTPException(504, "lyrics_engine_unreachable")
    if response.stop_reason == "refusal":
        raise HTTPException(422, "lyrics_request_declined")
    if response.parsed_output is None:
        raise HTTPException(502, "lyrics_engine_empty")
    return response.parsed_output
