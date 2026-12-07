"""ElevenLabs Eleven Music API (POST /v1/music). Licensed for commercial use on paid plans.

With lyrics we send a v2 composition plan: one chunk per section with its own duration, so intro length,
chorus repetitions and instrumental breaks chosen in the app are really applied.
"""
import asyncio
import time

import httpx

from ..config import get_settings
from .base import MusicProvider, MusicProviderError, MusicRequest, MusicResult

API = "https://api.elevenlabs.io/v1/music"
MAX_TOTAL_MS = 600_000


def _styles(style_line: str) -> list[str]:
    items = [p.strip() for p in style_line.split(",") if p.strip()]
    return items[:12] or ["professional production"]


def build_body(req: MusicRequest, model_id: str) -> dict:
    if not req.plan or (req.instrumental and not req.lyrics):
        body = {
            "prompt": (req.prompt or req.style_line)[:4000],
            "music_length_ms": max(3000, min(MAX_TOTAL_MS, req.duration_ms)),
            "model_id": model_id,
            "force_instrumental": req.instrumental,
        }
        return body
    chunks = []
    total = 0
    styles = _styles(req.style_line)
    for i, sec in enumerate(req.plan):
        dur = max(3000, min(120_000, sec.duration_ms or 10_000))
        if total + dur > MAX_TOTAL_MS:
            break
        total += dur
        if sec.lines and not req.instrumental:
            text = f"[{sec.name}]\n" + "\n".join(l[:200] for l in sec.lines[:30])
        else:
            text = f"[{sec.name}]\n{{instrumental}}"
        local = list(styles) if i == 0 else []
        n = sec.kind
        if n == "intro":
            local.append("intro, build anticipation")
        elif n in ("chorus",):
            local.append("full energy chorus, memorable hook")
        elif n == "bridge":
            local.append("contrasting bridge")
        elif n == "break":
            local.append("instrumental solo break, no vocals")
        elif n == "outro":
            local.append("outro, fade out")
        chunk = {"text": text, "duration_ms": dur, "positive_styles": local or styles[:4]}
        if req.instrumental or not sec.lines:
            chunk["negative_styles"] = ["vocals", "singing"]
        chunks.append(chunk)
    body: dict = {"composition_plan": {"chunks": chunks}, "model_id": model_id}
    if req.seed is not None:
        body["seed"] = req.seed
    return body


class ElevenLabsMusic(MusicProvider):
    name = "elevenlabs"

    async def generate(self, req, progress, set_ref) -> MusicResult:
        s = get_settings()
        if not s.elevenlabs_api_key:
            raise MusicProviderError("provider_not_configured", "ELEVENLABS_API_KEY missing")
        fmt = s.elevenlabs_output_format if req.quality == "high" else "mp3_44100_128"
        body = build_body(req, s.elevenlabs_music_model)
        expected = max(30.0, req.duration_ms / 1000 * 0.6)  # observed render time ~0.5x real time

        async def ticker():
            start = time.monotonic()
            while True:
                await asyncio.sleep(2)
                frac = min(0.95, (time.monotonic() - start) / expected)
                await progress(0.15 + 0.7 * frac, "composing")

        tick = asyncio.create_task(ticker())
        try:
            async with httpx.AsyncClient(timeout=httpx.Timeout(s.job_timeout_seconds, connect=20)) as http:
                r = await http.post(API, params={"output_format": fmt}, json=body,
                                    headers={"xi-api-key": s.elevenlabs_api_key})
        except httpx.TimeoutException:
            raise MusicProviderError("provider_timeout")
        except httpx.HTTPError as e:
            raise MusicProviderError("provider_unreachable", str(e))
        finally:
            tick.cancel()
        if r.status_code == 401:
            raise MusicProviderError("provider_auth_failed")
        if r.status_code == 429:
            raise MusicProviderError("provider_rate_limited")
        if r.status_code == 422 or r.status_code == 400:
            raise MusicProviderError("provider_rejected_request", r.text[:500])
        if r.status_code >= 300:
            raise MusicProviderError(f"provider_error_{r.status_code}", r.text[:500])
        ref = next((v for k, v in r.headers.items() if "song" in k.lower() and "id" in k.lower()), None)
        if ref:
            await set_ref(ref)
        ext = "mp3" if fmt.startswith("mp3") else "wav"
        return MusicResult(audio=r.content, extension=ext, provider_ref=ref)
