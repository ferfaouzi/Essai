"""Background generation jobs. Each job's status/stage/progress lives in the database, so the app shows the real
state of the backend, survives app restarts, and keeps generating while the phone is locked."""
import asyncio
import logging
import random
import tempfile
import uuid
from datetime import timedelta
from pathlib import Path

from . import audio
from .config import get_settings
from .covers import make_cover
from .db import Job, SessionLocal, Song, utcnow
from .lyrics import write_song
from .music import MusicProviderError, MusicRequest, get_provider
from .prompt_builder import (build_generation_prompt, build_style_line, lyrics_with_structure, section_plan)
from .schemas import ExtendIn, GenerateIn, LyricsIn, MusicSettings, RhythmIn
from .storage import get_storage
from .styles import STYLE_BY_ID

log = logging.getLogger("jobs")
_tasks: dict[str, asyncio.Task] = {}
_sem: asyncio.Semaphore | None = None


class JobCancelled(Exception):
    pass


def _semaphore() -> asyncio.Semaphore:
    global _sem
    if _sem is None:
        _sem = asyncio.Semaphore(get_settings().max_concurrent_jobs)
    return _sem


def jobs_today(user_id: int) -> int:
    with SessionLocal() as db:
        since = utcnow() - timedelta(days=1)
        return db.query(Job).filter(Job.user_id == user_id, Job.created_at >= since).count()


def create_job(user_id: int, kind: str, request: dict) -> Job:
    job = Job(id=str(uuid.uuid4()), user_id=user_id, kind=kind, request=request,
              provider=get_settings().music_provider)
    with SessionLocal() as db:
        db.add(job)
        db.commit()
    _tasks[job.id] = asyncio.create_task(_run(job.id))
    return job


async def _update(job_id: str, **fields) -> None:
    with SessionLocal() as db:
        job = db.get(Job, job_id)
        if job is None:
            return
        if job.status == "cancelled" and fields.get("status") != "cancelled":
            raise JobCancelled()
        for k, v in fields.items():
            setattr(job, k, v)
        job.updated_at = utcnow()
        db.commit()


async def cancel_job(job: Job) -> None:
    with SessionLocal() as db:
        j = db.get(Job, job.id)
        if j and j.status in ("queued", "running"):
            j.status, j.stage, j.updated_at = "cancelled", "cancelled", utcnow()
            db.commit()
    task = _tasks.get(job.id)
    if task and not task.done():
        task.cancel()
    if job.provider_ref:
        try:
            await get_provider(job.provider).cancel(job.provider_ref)
        except MusicProviderError:
            pass


def recover_on_startup() -> None:
    """Jobs interrupted by a server restart: queued ones are restarted, running ones are marked failed."""
    with SessionLocal() as db:
        for j in db.query(Job).filter(Job.status == "running").all():
            j.status, j.stage, j.error = "failed", "failed", "server_restarted"
        queued = [j.id for j in db.query(Job).filter(Job.status == "queued").all()]
        db.commit()
    for jid in queued:
        _tasks[jid] = asyncio.create_task(_run(jid))


async def _run(job_id: str) -> None:
    try:
        async with _semaphore():
            with SessionLocal() as db:
                job = db.get(Job, job_id)
                if job is None or job.status != "queued":
                    return
                kind, req, user_id = job.kind, dict(job.request), job.user_id
            await _update(job_id, status="running", stage="starting", progress=0.02)
            timeout = get_settings().job_timeout_seconds + 120
            song_id = await asyncio.wait_for(_execute(job_id, kind, req, user_id), timeout=timeout)
            await _update(job_id, status="succeeded", stage="done", progress=1.0, song_id=song_id)
    except (asyncio.CancelledError, JobCancelled):
        log.info("job %s cancelled", job_id)
    except asyncio.TimeoutError:
        await _safe_fail(job_id, "timeout")
    except MusicProviderError as e:
        log.warning("job %s provider error %s: %s", job_id, e.code, e)
        await _safe_fail(job_id, e.code)
    except Exception as e:  # noqa: BLE001 - every failure must reach the app as a readable status
        log.exception("job %s crashed", job_id)
        detail = getattr(e, "detail", None)
        await _safe_fail(job_id, str(detail) if detail else "internal_error")
    finally:
        _tasks.pop(job_id, None)


async def _safe_fail(job_id: str, code: str) -> None:
    try:
        await _update(job_id, status="failed", stage="failed", error=code)
    except JobCancelled:
        pass


async def _execute(job_id: str, kind: str, req: dict, user_id: int) -> str:
    if kind in ("song", "instrumental", "version"):
        return await _generate_song(job_id, GenerateIn(**req["generate"]), user_id, parent_id=req.get("parent_id"))
    if kind == "rhythm":
        return await _generate_rhythm(job_id, RhythmIn(**req["rhythm"]), user_id)
    if kind == "extend":
        return await _extend(job_id, req["parent_id"], ExtendIn(**req["extend"]), user_id)
    raise ValueError(f"unknown job kind {kind}")


async def _progress_cb(job_id: str):
    async def cb(p: float, stage: str):
        await _update(job_id, progress=round(p, 3), stage=stage)
    return cb


async def _ref_cb(job_id: str):
    async def cb(ref: str):
        await _update(job_id, provider_ref=ref)
    return cb


async def _render(job_id: str, mreq: MusicRequest):
    provider = get_provider()
    return await provider.generate(mreq, await _progress_cb(job_id), await _ref_cb(job_id)), provider.name


async def _generate_song(job_id: str, g: GenerateIn, user_id: int, parent_id: str | None = None) -> str:
    instrumental = g.instrumental or g.mode == "instrumental" or g.settings.vocals == "none"
    lyrics, title, style_extra, prompt_extra = g.lyrics, g.title, "", ""
    if not instrumental and not lyrics:
        # Simple mode: the AI songwriter writes the lyrics and production brief first.
        await _update(job_id, stage="writing_lyrics", progress=0.05)
        draft = await write_song(LyricsIn(action="assistant" if g.mode == "simple" else "write",
                                          idea=g.description or g.title or "a song", language=g.language,
                                          settings=g.settings))
        lyrics, title = draft.lyrics, title or draft.title
        if g.mode == "simple":
            ss = draft.suggested_settings
            merged = g.settings.model_dump()
            merged["styles"] = merged["styles"] or [s for s in ss.styles if s in STYLE_BY_ID][:3]
            merged["bpm"] = merged["bpm"] or max(60, min(200, ss.bpm))
            merged["mood"] = merged["mood"] or ss.mood
            merged["vocal_emotion"] = merged["vocal_emotion"] or ss.vocal_emotion
            g = g.model_copy(update={"settings": MusicSettings(**merged)})
        style_extra, prompt_extra = draft.music_style, draft.generation_prompt
        await _update(job_id, progress=0.12)
    title = title or (g.description[:60] if g.description else "Untitled")
    style_line = build_style_line(g.settings, instrumental)
    if style_extra:
        style_line = style_line + ", " + style_extra if style_line else style_extra
    prompt = build_generation_prompt(g.settings, g.language, instrumental, title, g.description)
    if prompt_extra:
        prompt = prompt_extra + "\n" + prompt
    plan = section_plan(lyrics, g.settings, instrumental)
    seed = g.seed if g.seed is not None else random.randint(0, 2**31 - 1)
    mreq = MusicRequest(style_line=style_line, prompt=prompt, lyrics=lyrics_with_structure(plan) if lyrics else "",
                        plan=plan, instrumental=instrumental, duration_ms=g.settings.duration_seconds * 1000,
                        seed=seed, quality=g.settings.quality, language=g.language)
    await _update(job_id, stage="composing", progress=0.15)
    result, provider_name = await _render(job_id, mreq)
    stored_req = g.model_copy(update={"lyrics": lyrics, "title": title, "seed": seed}).model_dump()
    return await _store_song(job_id, user_id, result.audio, result.extension, title=title, lyrics=lyrics,
                             style=style_line, prompt=prompt, language=g.language, instrumental=instrumental,
                             settings={"generate": stored_req}, provider=provider_name, parent_id=parent_id)


async def _generate_rhythm(job_id: str, r: RhythmIn, user_id: int) -> str:
    s = MusicSettings(styles=r.styles, instruments=r.instruments, bpm=r.bpm, groove=r.groove, vocals="none",
                      music_intensity=r.intensity, duration_seconds=max(30, r.duration_seconds), key=r.key,
                      intro_seconds=0, outro_seconds=0, custom_style="rhythm track, percussion-forward groove loop")
    style_line = build_style_line(s, True)
    prompt = ("Rhythm / beat track. Percussion and groove are the focus, with bass and light harmonic support. "
              "Keep the tempo steady and loop-friendly.\n" + build_generation_prompt(s, "", True)
              + (f"\nNotes: {r.notes}" if r.notes else ""))
    mreq = MusicRequest(style_line=style_line, prompt=prompt, lyrics="", plan=[], instrumental=True,
                        duration_ms=r.duration_seconds * 1000, quality="high")
    await _update(job_id, stage="composing", progress=0.15)
    result, provider_name = await _render(job_id, mreq)
    names = " + ".join(STYLE_BY_ID[x]["names"]["en"] for x in r.styles if x in STYLE_BY_ID)
    return await _store_song(job_id, user_id, result.audio, result.extension, title=f"{names} {r.bpm} BPM",
                             lyrics="", style=style_line, prompt=prompt, language="", instrumental=True,
                             settings={"rhythm": r.model_dump()}, provider=provider_name)


async def _extend(job_id: str, parent_id: str, e: ExtendIn, user_id: int) -> str:
    with SessionLocal() as db:
        parent = db.get(Song, parent_id)
        if parent is None or parent.user_id != user_id:
            raise ValueError("parent_not_found")
    from .prompt_builder import parse_sections
    lyrics = e.extra_lyrics.strip()
    if not lyrics and not parent.instrumental:
        chorus = next((s for s in parse_sections(parent.lyrics) if s.kind == "chorus"), None)
        if chorus:
            lyrics = "[Chorus]\n" + "\n".join(chorus.lines) + "\n\n[Outro]"
    settings = MusicSettings(**(parent.settings.get("generate", {}).get("settings") or {}))
    settings = settings.model_copy(update={"duration_seconds": max(30, e.extra_seconds), "intro_seconds": 0,
                                           "chorus_repeats": 1, "instrumental_breaks": 0})
    plan = section_plan(lyrics, settings, parent.instrumental or not lyrics)
    mreq = MusicRequest(style_line=parent.style, lyrics=lyrics_with_structure(plan) if lyrics else "", plan=plan,
                        prompt="Seamless continuation of an existing song: same key, tempo, instrumentation, mix "
                               "and singer. Starts mid-song, no intro.\n" + parent.generation_prompt,
                        instrumental=parent.instrumental or not lyrics, duration_ms=e.extra_seconds * 1000,
                        quality="high", language=parent.language)
    await _update(job_id, stage="composing", progress=0.15)
    result, provider_name = await _render(job_id, mreq)
    await _update(job_id, stage="merging", progress=0.9)
    storage = get_storage()
    with tempfile.TemporaryDirectory() as d:
        a = Path(d) / "a.mp3"
        b = Path(d) / f"b.{result.extension}"
        out = Path(d) / "out.mp3"
        a.write_bytes(storage.get(parent.audio_key))
        b.write_bytes(result.audio)
        await asyncio.to_thread(audio.crossfade_concat, a, b, out)
        merged = out.read_bytes()
    full_lyrics = parent.lyrics + ("\n\n" + lyrics if lyrics else "")
    return await _store_song(job_id, user_id, merged, "mp3", title=parent.title + " (Extended)", lyrics=full_lyrics,
                             style=parent.style, prompt=parent.generation_prompt, language=parent.language,
                             instrumental=parent.instrumental, settings=parent.settings, provider=provider_name,
                             parent_id=parent.id)


async def _store_song(job_id: str, user_id: int, data: bytes, ext: str, *, title: str, lyrics: str, style: str,
                      prompt: str, language: str, instrumental: bool, settings: dict, provider: str,
                      parent_id: str | None = None) -> str:
    await _update(job_id, stage="processing", progress=0.92)
    mp3, info, wf = await asyncio.to_thread(audio.normalize_to_mp3, data, ext)
    if info.duration_ms < 1000:
        raise MusicProviderError("provider_returned_empty_audio")
    song_id = str(uuid.uuid4())
    storage = get_storage()
    audio_key, cover_key = f"songs/{user_id}/{song_id}.mp3", f"covers/{user_id}/{song_id}.jpg"
    storage.put(audio_key, mp3, "audio/mpeg")
    cover = await asyncio.to_thread(make_cover, song_id, wf)
    storage.put(cover_key, cover, "image/jpeg")
    with SessionLocal() as db:
        db.add(Song(id=song_id, user_id=user_id, parent_id=parent_id, title=title[:200], lyrics=lyrics, style=style,
                    generation_prompt=prompt, language=language, instrumental=instrumental, settings=settings,
                    audio_key=audio_key, cover_key=cover_key, duration_ms=info.duration_ms,
                    sample_rate=info.sample_rate, channels=info.channels, bitrate=info.bitrate, waveform=wf,
                    provider=provider))
        db.commit()
    return song_id
