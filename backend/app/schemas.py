from typing import Literal

from pydantic import BaseModel, EmailStr, Field, field_validator


class RegisterIn(BaseModel):
    email: EmailStr
    password: str = Field(min_length=8, max_length=128)
    display_name: str = Field(default="", max_length=120)
    ui_language: Literal["ar", "fr", "en"] = "ar"


class LoginIn(BaseModel):
    email: EmailStr
    password: str


class TokenOut(BaseModel):
    token: str
    user: dict


class MusicSettings(BaseModel):
    """Every studio control the app exposes. All optional: the AI fills in what the user leaves empty."""
    styles: list[str] = Field(default_factory=list, max_length=6)
    custom_style: str = Field(default="", max_length=400)
    instruments: list[str] = Field(default_factory=list, max_length=12)
    bpm: int | None = Field(default=None, ge=60, le=200)
    groove: str = Field(default="", max_length=120)
    vocals: Literal["male", "female", "duet", "group", "male_with_female_backing",
                    "female_with_male_backing", "none"] = "male"
    vocal_emotion: str = Field(default="", max_length=80)
    vocal_intensity: int = Field(default=60, ge=0, le=100)
    music_intensity: int = Field(default=60, ge=0, le=100)
    harmonies: bool = False
    duration_seconds: int = Field(default=150, ge=30, le=480)
    intro_seconds: int = Field(default=8, ge=0, le=30)
    outro_seconds: int = Field(default=8, ge=0, le=30)
    chorus_repeats: int = Field(default=2, ge=1, le=4)
    instrumental_breaks: int = Field(default=0, ge=0, le=3)
    key: str = Field(default="auto", max_length=40)
    mood: str = Field(default="", max_length=40)
    arrangement: str = Field(default="", max_length=300)
    quality: Literal["standard", "high"] = "high"


LyricsAction = Literal["write", "rewrite", "alternative", "assistant"]


class LyricsIn(BaseModel):
    action: LyricsAction = "write"
    idea: str = Field(min_length=2, max_length=4000)
    language: str = "tn"
    song_type: str = "complete"
    mood: str = ""
    names: list[str] = Field(default_factory=list, max_length=12)
    existing_lyrics: str = Field(default="", max_length=8000)
    settings: MusicSettings | None = None


class GenerateIn(BaseModel):
    mode: Literal["simple", "custom", "lyrics", "instrumental", "advanced"] = "custom"
    title: str = Field(default="", max_length=200)
    description: str = Field(default="", max_length=3000)  # simple mode idea
    lyrics: str = Field(default="", max_length=8000)
    language: str = "tn"
    instrumental: bool = False
    settings: MusicSettings = Field(default_factory=MusicSettings)
    seed: int | None = None

    @field_validator("lyrics")
    @classmethod
    def strip_lyrics(cls, v: str) -> str:
        return v.strip()


class ExtendIn(BaseModel):
    extra_seconds: int = Field(default=60, ge=20, le=180)
    extra_lyrics: str = Field(default="", max_length=4000)


class RhythmIn(BaseModel):
    styles: list[str] = Field(min_length=1, max_length=4)
    instruments: list[str] = Field(default_factory=list, max_length=10)
    bpm: int = Field(default=110, ge=60, le=200)
    groove: str = Field(default="", max_length=120)
    duration_seconds: int = Field(default=60, ge=15, le=240)
    intensity: int = Field(default=70, ge=0, le=100)
    key: str = "auto"
    notes: str = Field(default="", max_length=500)


class SongPatch(BaseModel):
    title: str | None = Field(default=None, max_length=200)
    favorite: bool | None = None


class CrashIn(BaseModel):
    app_version: str = Field(max_length=40)
    device: str = Field(max_length=200)
    android_sdk: int
    stacktrace: str = Field(max_length=60000)
    occurred_at_ms: int
