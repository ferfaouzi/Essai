from dataclasses import dataclass, field
from typing import Awaitable, Callable

from ..prompt_builder import Section

ProgressFn = Callable[[float, str], Awaitable[None]]


class MusicProviderError(Exception):
    def __init__(self, code: str, message: str = ""):
        super().__init__(message or code)
        self.code = code


@dataclass
class MusicRequest:
    style_line: str
    prompt: str
    lyrics: str                      # tagged lyrics, already expanded with repeats/breaks
    plan: list[Section] = field(default_factory=list)
    instrumental: bool = False
    duration_ms: int = 150_000
    seed: int | None = None
    quality: str = "high"
    language: str = "tn"


@dataclass
class MusicResult:
    audio: bytes
    extension: str            # mp3 | wav
    provider_ref: str | None = None


class MusicProvider:
    name = "base"

    async def generate(self, req: MusicRequest, progress: ProgressFn,
                       set_ref: Callable[[str], Awaitable[None]]) -> MusicResult:
        raise NotImplementedError

    async def cancel(self, provider_ref: str) -> None:
        return None
