"""MiniMax Music on Replicate (async prediction API): sung lyrics with [Verse]/[Chorus] tags, or instrumentals."""
import asyncio

import httpx

from ..config import get_settings
from .base import MusicProvider, MusicProviderError, MusicRequest, MusicResult

API = "https://api.replicate.com/v1"


def build_input(req: MusicRequest) -> dict:
    prompt = (req.style_line + ". " + req.prompt).strip()[:2000]
    if req.instrumental or not req.lyrics.strip():
        return {"prompt": prompt, "is_instrumental": True, "sample_rate": 44100,
                "bitrate": 256000 if req.quality == "high" else 128000, "audio_format": "mp3"}
    return {"prompt": prompt, "lyrics": req.lyrics[:3500], "is_instrumental": False, "sample_rate": 44100,
            "bitrate": 256000 if req.quality == "high" else 128000, "audio_format": "mp3"}


class ReplicateMiniMax(MusicProvider):
    name = "replicate_minimax"

    def _headers(self) -> dict:
        s = get_settings()
        if not s.replicate_api_token:
            raise MusicProviderError("provider_not_configured", "REPLICATE_API_TOKEN missing")
        return {"Authorization": f"Bearer {s.replicate_api_token}"}

    async def generate(self, req, progress, set_ref) -> MusicResult:
        s = get_settings()
        headers = self._headers()
        async with httpx.AsyncClient(timeout=60) as http:
            try:
                r = await http.post(f"{API}/models/{s.replicate_music_model}/predictions",
                                    json={"input": build_input(req)}, headers=headers)
            except httpx.HTTPError as e:
                raise MusicProviderError("provider_unreachable", str(e))
            if r.status_code == 401:
                raise MusicProviderError("provider_auth_failed")
            if r.status_code >= 300:
                raise MusicProviderError(f"provider_error_{r.status_code}", r.text[:500])
            pred = r.json()
            await set_ref(pred["id"])
            loop = asyncio.get_running_loop()
            deadline = loop.time() + s.job_timeout_seconds
            polls = 0
            while pred["status"] not in ("succeeded", "failed", "canceled"):
                if loop.time() > deadline:
                    await self.cancel(pred["id"])
                    raise MusicProviderError("provider_timeout")
                await asyncio.sleep(3)
                polls += 1
                try:
                    pr = await http.get(f"{API}/predictions/{pred['id']}", headers=headers)
                    pr.raise_for_status()
                    pred = pr.json()
                except httpx.HTTPError:
                    continue  # transient, retry on next poll
                stage = "queued_at_provider" if pred["status"] == "starting" else "composing"
                await progress(min(0.85, 0.15 + polls * 0.02), stage)
            if pred["status"] != "succeeded":
                raise MusicProviderError("provider_failed", str(pred.get("error") or pred["status"])[:500])
            out = pred["output"]
            url = out[0] if isinstance(out, list) else out
            await progress(0.88, "downloading")
            try:
                a = await http.get(url, timeout=120, follow_redirects=True)
                a.raise_for_status()
            except httpx.HTTPError as e:
                raise MusicProviderError("provider_download_failed", str(e))
            return MusicResult(audio=a.content, extension="mp3", provider_ref=pred["id"])

    async def cancel(self, provider_ref: str) -> None:
        try:
            async with httpx.AsyncClient(timeout=20) as http:
                await http.post(f"{API}/predictions/{provider_ref}/cancel", headers=self._headers())
        except (httpx.HTTPError, MusicProviderError):
            pass
