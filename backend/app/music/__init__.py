from ..config import get_settings
from .base import MusicProvider, MusicProviderError, MusicRequest, MusicResult
from .elevenlabs import ElevenLabsMusic
from .replicate_minimax import ReplicateMiniMax


def get_provider(name: str | None = None) -> MusicProvider:
    s = get_settings()
    name = name or s.music_provider
    if name == "elevenlabs":
        return ElevenLabsMusic()
    if name == "replicate_minimax":
        return ReplicateMiniMax()
    if name == "test":
        if s.environment != "test":
            raise MusicProviderError("test_provider_disabled", "the test tone provider only runs in the test suite")
        from .testtone import TestToneProvider
        return TestToneProvider()
    raise MusicProviderError("unknown_provider", name)


__all__ = ["get_provider", "MusicProvider", "MusicProviderError", "MusicRequest", "MusicResult"]
