"""Test-suite-only provider: renders a short tone with ffmpeg so the pipeline (storage, waveform, export,
extend) can be tested without spending API credits. get_provider() refuses it outside ENVIRONMENT=test."""
import asyncio

from .base import MusicProvider, MusicResult


class TestToneProvider(MusicProvider):
    name = "test"

    async def generate(self, req, progress, set_ref) -> MusicResult:
        await set_ref("test-ref")
        await progress(0.5, "composing")
        secs = max(3, min(20, req.duration_ms // 1000))
        proc = await asyncio.create_subprocess_exec(
            "ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", f"sine=frequency=440:duration={secs}",
            "-ac", "2", "-f", "mp3", "pipe:1", stdout=asyncio.subprocess.PIPE)
        out, _ = await proc.communicate()
        return MusicResult(audio=out, extension="mp3", provider_ref="test-ref")
