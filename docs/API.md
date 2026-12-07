# AI Music Master – API

Base URL: the address of your server (for example `https://music.example.com`).
All `/v1` endpoints except `catalog`, `auth/*` and `crash` need the header `Authorization: Bearer <token>`.
Errors come back as `{"detail": "<code>"}` with an HTTP status. The app translates each code into a message.

Interactive docs (Swagger) are served by the backend itself at `/docs`.

## Health and catalog

| Method | Path | Description |
|---|---|---|
| GET | `/health` | `{status, music_provider, lyrics_engine_configured, music_engine_configured}` |
| GET | `/v1/catalog` | Styles (region, names ar/fr/en, BPM range, production descriptor), instruments, languages, song types, moods, keys/maqams, vocal types |

## Account

| Method | Path | Body | Response |
|---|---|---|---|
| POST | `/v1/auth/register` | `{email, password (8+), display_name?, ui_language: ar\|fr\|en}` | `{token, user}` · 409 `email_taken` |
| POST | `/v1/auth/login` | `{email, password}` | `{token, user}` · 401 `bad_credentials` |
| GET | `/v1/me` | | user |
| PATCH | `/v1/me` | `{ui_language?, display_name?}` | user |
| DELETE | `/v1/me` | | 204: deletes the account, songs, audio and drafts |

Tokens are HS256 JWTs valid `JWT_TTL_DAYS` (30) days. Passwords are hashed with scrypt.

## AI songwriter and prompt assistant (Claude)

`POST /v1/lyrics` and `POST /v1/assistant` (same body; `assistant` forces `action = "assistant"`):

```json
{
  "action": "write | rewrite | alternative | assistant",
  "idea": "نحب أغنية تونسية حزينة على الفراق، مزود تونسي مع قصبة وساكسفون، صوت رجالي قوي",
  "language": "tn | dz | ma | eg | lb | msa | fr | en | es | it | tr",
  "song_type": "complete | story | romantic | sad | social | protest | comedy | wedding | children | patriotic | rap | freestyle | anthem_chorus | family_names | religious | motivational",
  "mood": "sad",
  "names": ["سارة", "أمين"],
  "existing_lyrics": "(for rewrite / alternative)",
  "settings": { "...MusicSettings, optional" }
}
```

Response (also saved as a draft):

```json
{
  "id": "…", "title": "…", "language": "tn",
  "lyrics": "[Intro]\n…\n[Verse 1]\n…\n[Pre-Chorus]\n…\n[Chorus]\n…\n[Verse 2]\n…\n[Bridge]\n…\n[Final Chorus]\n…\n[Outro]\n…",
  "music_style": "Tunisian mezoued, gasba, saxophone, modern drums, 104 BPM, powerful heartbroken male vocal",
  "rhythm_instructions": "…", "instruments": ["mezoued", "gasba", "saxophone"],
  "vocal_direction": "…", "production_notes": "…",
  "generation_prompt": "complete English prompt for the music model",
  "rhyme_scheme": "…", "pronunciation_notes": "…",
  "suggested_settings": {"styles": [...], "instruments": [...], "bpm": 104, "vocals": "male", "vocal_emotion": "…",
                          "key": "A minor", "mood": "sad", "music_intensity": 70, "vocal_intensity": 85}
}
```

`GET /v1/lyrics` lists saved drafts, `DELETE /v1/lyrics/{id}` deletes one.
Errors: 503 `lyrics_engine_not_configured`, 429 `lyrics_rate_limited` / `daily_limit_reached`, 422 `lyrics_request_declined`.

## Music settings object (`MusicSettings`)

| Field | Range / values | Default |
|---|---|---|
| `styles` | up to 6 style ids (mixed = fusion) | `[]` |
| `custom_style` | free text, 400 chars | `""` |
| `instruments` | up to 12 instrument ids | `[]` |
| `bpm` | 60–200, `null` = automatic | `null` |
| `groove` | free text | `""` |
| `vocals` | `male, female, duet, group, male_with_female_backing, female_with_male_backing, none` | `male` |
| `vocal_emotion` | free text | `""` |
| `vocal_intensity`, `music_intensity` | 0–100 | 60 |
| `harmonies` | bool | false |
| `duration_seconds` | 30–480 | 150 |
| `intro_seconds`, `outro_seconds` | 0–30 | 8 |
| `chorus_repeats` | 1–4 | 2 |
| `instrumental_breaks` | 0–3 | 0 |
| `key` | `auto`, `C major` … `B minor`, `Maqam Bayati/Hijaz/Rast/Saba/Kurd/Nahawand` | `auto` |
| `mood`, `arrangement` | free text | `""` |
| `quality` | `high` (stereo, 48 kHz / 192 kbps with ElevenLabs, 256 kbps with MiniMax) or `standard` | `high` |

With ElevenLabs the lyrics are converted into a composition plan: one section per lyric block with its own duration, so the
intro length, chorus repetitions and instrumental breaks are really applied. MiniMax receives the expanded tagged lyrics
and a style prompt (it decides section durations itself).

## Generation jobs

| Method | Path | Body | Response |
|---|---|---|---|
| POST | `/v1/generate` | `{mode: simple\|custom\|lyrics\|instrumental\|advanced, title, description, lyrics, language, instrumental, settings, seed?}` | 202 job |
| POST | `/v1/rhythm` | `{styles (1–4), instruments, bpm, groove, duration_seconds (15–240), intensity, key, notes}` | 202 job |
| POST | `/v1/songs/{id}/regenerate` | | 202 job: same lyrics and settings, new seed (alternative version) |
| POST | `/v1/songs/{id}/extend` | `{extra_seconds (20–180), extra_lyrics?}` | 202 job: generates a continuation and crossfades it onto the song |
| GET | `/v1/jobs?active=true` | | jobs |
| GET | `/v1/jobs/{id}` | | job |
| POST | `/v1/jobs/{id}/cancel` | | job (also cancels the provider prediction when possible) |

Job object: `{id, kind, status: queued|running|succeeded|failed|cancelled, stage, progress (0–1), error, song_id}`.
Stages: `queued → writing_lyrics (simple mode) → composing → (queued_at_provider, downloading) → (merging) → processing → done`.
`progress` inside `composing` is a time estimate for ElevenLabs (its API answers in one request) and a poll counter for
Replicate; stage changes are always real.

Simple mode with no lyrics: the songwriter first writes lyrics and a production brief, then the music is generated.

## Songs

| Method | Path | Description |
|---|---|---|
| GET | `/v1/songs?favorites=true` | list |
| GET | `/v1/songs/{id}` | song: lyrics, style, prompt, duration, sample rate, channels, bitrate, waveform (160 peaks), `audio_url`, `cover_url` |
| PATCH | `/v1/songs/{id}` | `{title?, favorite?}` |
| DELETE | `/v1/songs/{id}` | 204 |
| GET | `/v1/songs/{id}/audio?format=mp3\|wav` | streams the audio (HTTP Range supported for MP3; WAV is converted on the fly, 44.1 kHz 16-bit stereo). With S3 storage, MP3 answers 307 to a signed URL. |
| GET | `/v1/songs/{id}/cover` | 1024×1024 JPEG cover generated from the song's waveform |

## Crash reports

`POST /v1/crash` `{app_version, device, android_sdk, stacktrace, occurred_at_ms}` stores a crash from the app
(table `crash_reports`). Query them with SQL, e.g. `SELECT * FROM crash_reports ORDER BY received_at DESC;`.
