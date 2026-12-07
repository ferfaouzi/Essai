import asyncio
import logging
import tempfile
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path

from fastapi import BackgroundTasks, Depends, FastAPI, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, RedirectResponse, Response
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from . import audio, jobs
from .auth import create_token, current_user, hash_password, optional_user, verify_password
from .config import get_settings
from .db import CrashReport, Job, LyricsDraft, Song, User, get_db, init_db, utcnow
from .lyrics import SongDraftOut, write_song
from .schemas import (CrashIn, ExtendIn, GenerateIn, LoginIn, LyricsIn, RegisterIn, RhythmIn, SongPatch, TokenOut)
from .storage import LocalStorage, get_storage
from .styles import catalog

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")


@asynccontextmanager
async def lifespan(app: FastAPI):
    s = get_settings()
    if s.environment == "production" and s.jwt_secret == "CHANGE-ME":
        raise RuntimeError("Set JWT_SECRET before running in production")
    init_db()
    jobs.recover_on_startup()
    yield


app = FastAPI(title="AI Music Master API", version="1.0.0", lifespan=lifespan)
app.add_middleware(CORSMiddleware, allow_origins=get_settings().cors_origins.split(","), allow_methods=["*"],
                   allow_headers=["*"])


# ---------------------------------------------------------------- helpers
def user_out(u: User) -> dict:
    return {"id": u.id, "email": u.email, "display_name": u.display_name, "ui_language": u.ui_language}


def job_out(j: Job) -> dict:
    return {"id": j.id, "kind": j.kind, "status": j.status, "stage": j.stage, "progress": j.progress,
            "error": j.error, "song_id": j.song_id, "created_at": j.created_at.isoformat(),
            "updated_at": j.updated_at.isoformat() if j.updated_at else None}


def song_out(s: Song) -> dict:
    base = get_settings().public_base_url.rstrip("/")
    return {"id": s.id, "parent_id": s.parent_id, "title": s.title, "lyrics": s.lyrics, "style": s.style,
            "generation_prompt": s.generation_prompt, "language": s.language, "instrumental": s.instrumental,
            "settings": s.settings, "duration_ms": s.duration_ms, "sample_rate": s.sample_rate,
            "channels": s.channels, "bitrate": s.bitrate, "waveform": s.waveform, "provider": s.provider,
            "favorite": s.favorite, "created_at": s.created_at.isoformat(),
            "audio_url": f"{base}/v1/songs/{s.id}/audio", "cover_url": f"{base}/v1/songs/{s.id}/cover"}


def own_song(db: Session, song_id: str, user: User) -> Song:
    s = db.get(Song, song_id)
    if s is None or s.user_id != user.id:
        raise HTTPException(404, "song_not_found")
    return s


def check_quota(user: User) -> None:
    if jobs.jobs_today(user.id) >= get_settings().daily_generation_limit:
        raise HTTPException(429, "daily_limit_reached")


# ---------------------------------------------------------------- public
@app.get("/health")
def health():
    s = get_settings()
    return {"status": "ok", "music_provider": s.music_provider,
            "lyrics_engine_configured": bool(s.anthropic_api_key),
            "music_engine_configured": bool(s.elevenlabs_api_key if s.music_provider == "elevenlabs"
                                            else s.replicate_api_token if s.music_provider == "replicate_minimax"
                                            else s.environment == "test")}


@app.get("/v1/catalog")
def get_catalog():
    return catalog()


# ---------------------------------------------------------------- auth
@app.post("/v1/auth/register", response_model=TokenOut)
def register(body: RegisterIn, db: Session = Depends(get_db)):
    u = User(email=body.email.lower(), display_name=body.display_name, password_hash=hash_password(body.password),
             ui_language=body.ui_language)
    db.add(u)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "email_taken")
    return {"token": create_token(u.id), "user": user_out(u)}


@app.post("/v1/auth/login", response_model=TokenOut)
def login(body: LoginIn, db: Session = Depends(get_db)):
    u = db.query(User).filter(User.email == body.email.lower()).first()
    if u is None or not verify_password(body.password, u.password_hash):
        raise HTTPException(401, "bad_credentials")
    return {"token": create_token(u.id), "user": user_out(u)}


@app.get("/v1/me")
def me(user: User = Depends(current_user)):
    return user_out(user)


@app.patch("/v1/me")
def patch_me(body: dict, user: User = Depends(current_user), db: Session = Depends(get_db)):
    u = db.get(User, user.id)
    if body.get("ui_language") in ("ar", "fr", "en"):
        u.ui_language = body["ui_language"]
    if isinstance(body.get("display_name"), str):
        u.display_name = body["display_name"][:120]
    db.commit()
    return user_out(u)


@app.delete("/v1/me", status_code=204)
def delete_me(user: User = Depends(current_user), db: Session = Depends(get_db)):
    storage = get_storage()
    for s in db.query(Song).filter(Song.user_id == user.id).all():
        for key in (s.audio_key, s.cover_key):
            try:
                storage.delete(key)
            except Exception:  # noqa: BLE001
                pass
        db.delete(s)
    db.query(LyricsDraft).filter(LyricsDraft.user_id == user.id).delete()
    db.query(Job).filter(Job.user_id == user.id).delete()
    db.delete(db.get(User, user.id))
    db.commit()
    return Response(status_code=204)


# ---------------------------------------------------------------- lyrics & prompt assistant
async def _lyrics(body: LyricsIn, user: User, db: Session) -> dict:
    since = utcnow() - timedelta(days=1)
    if db.query(LyricsDraft).filter(LyricsDraft.user_id == user.id, LyricsDraft.created_at >= since).count() >= 150:
        raise HTTPException(429, "daily_limit_reached")
    draft: SongDraftOut = await write_song(body)
    d = LyricsDraft(id=str(uuid.uuid4()), user_id=user.id, title=draft.title, language=body.language,
                    lyrics=draft.lyrics, style=draft.music_style, generation_prompt=draft.generation_prompt,
                    meta=draft.model_dump())
    db.add(d)
    db.commit()
    return {"id": d.id, **draft.model_dump()}


@app.post("/v1/lyrics")
async def lyrics(body: LyricsIn, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return await _lyrics(body, user, db)


@app.post("/v1/assistant")
async def assistant(body: LyricsIn, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return await _lyrics(body.model_copy(update={"action": "assistant"}), user, db)


@app.get("/v1/lyrics")
def list_lyrics(user: User = Depends(current_user), db: Session = Depends(get_db)):
    rows = db.query(LyricsDraft).filter(LyricsDraft.user_id == user.id).order_by(LyricsDraft.created_at.desc()).limit(200)
    return [{"id": r.id, "created_at": r.created_at.isoformat(), **r.meta} for r in rows]


@app.delete("/v1/lyrics/{draft_id}", status_code=204)
def delete_lyrics(draft_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    d = db.get(LyricsDraft, draft_id)
    if d is None or d.user_id != user.id:
        raise HTTPException(404, "draft_not_found")
    db.delete(d)
    db.commit()
    return Response(status_code=204)


# ---------------------------------------------------------------- generation jobs
@app.post("/v1/generate", status_code=202)
async def generate(body: GenerateIn, user: User = Depends(current_user)):
    if body.mode != "instrumental" and not body.instrumental and not body.lyrics and not body.description:
        raise HTTPException(422, "lyrics_or_description_required")
    check_quota(user)
    kind = "instrumental" if (body.instrumental or body.mode == "instrumental") else "song"
    return job_out(jobs.create_job(user.id, kind, {"generate": body.model_dump()}))


@app.post("/v1/rhythm", status_code=202)
async def rhythm(body: RhythmIn, user: User = Depends(current_user)):
    check_quota(user)
    return job_out(jobs.create_job(user.id, "rhythm", {"rhythm": body.model_dump()}))


@app.get("/v1/jobs")
def list_jobs(active: bool = False, user: User = Depends(current_user), db: Session = Depends(get_db)):
    q = db.query(Job).filter(Job.user_id == user.id)
    if active:
        q = q.filter(Job.status.in_(["queued", "running"]))
    return [job_out(j) for j in q.order_by(Job.created_at.desc()).limit(50)]


@app.get("/v1/jobs/{job_id}")
def get_job(job_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    j = db.get(Job, job_id)
    if j is None or j.user_id != user.id:
        raise HTTPException(404, "job_not_found")
    return job_out(j)


@app.post("/v1/jobs/{job_id}/cancel")
async def cancel(job_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    j = db.get(Job, job_id)
    if j is None or j.user_id != user.id:
        raise HTTPException(404, "job_not_found")
    await jobs.cancel_job(j)
    db.refresh(j)
    return job_out(j)


# ---------------------------------------------------------------- songs
@app.get("/v1/songs")
def list_songs(user: User = Depends(current_user), db: Session = Depends(get_db), favorites: bool = False):
    q = db.query(Song).filter(Song.user_id == user.id)
    if favorites:
        q = q.filter(Song.favorite.is_(True))
    return [song_out(s) for s in q.order_by(Song.created_at.desc()).limit(500)]


@app.get("/v1/songs/{song_id}")
def get_song(song_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    return song_out(own_song(db, song_id, user))


@app.patch("/v1/songs/{song_id}")
def patch_song(song_id: str, body: SongPatch, user: User = Depends(current_user), db: Session = Depends(get_db)):
    s = own_song(db, song_id, user)
    if body.title is not None:
        s.title = body.title.strip() or s.title
    if body.favorite is not None:
        s.favorite = body.favorite
    db.commit()
    return song_out(s)


@app.delete("/v1/songs/{song_id}", status_code=204)
def delete_song(song_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    s = own_song(db, song_id, user)
    storage = get_storage()
    for key in (s.audio_key, s.cover_key):
        try:
            storage.delete(key)
        except Exception:  # noqa: BLE001
            pass
    db.delete(s)
    db.commit()
    return Response(status_code=204)


@app.post("/v1/songs/{song_id}/regenerate", status_code=202)
async def regenerate(song_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    """Same lyrics and settings, new seed: an alternative version of the song."""
    s = own_song(db, song_id, user)
    check_quota(user)
    if "generate" in s.settings:
        g = dict(s.settings["generate"])
        g["seed"] = None
        return job_out(jobs.create_job(user.id, "version", {"generate": g, "parent_id": s.id}))
    if "rhythm" in s.settings:
        return job_out(jobs.create_job(user.id, "rhythm", {"rhythm": s.settings["rhythm"]}))
    raise HTTPException(409, "song_not_regenerable")


@app.post("/v1/songs/{song_id}/extend", status_code=202)
async def extend(song_id: str, body: ExtendIn, user: User = Depends(current_user), db: Session = Depends(get_db)):
    s = own_song(db, song_id, user)
    check_quota(user)
    if s.duration_ms + body.extra_seconds * 1000 > 600_000:
        raise HTTPException(422, "max_length_reached")
    return job_out(jobs.create_job(user.id, "extend", {"parent_id": s.id, "extend": body.model_dump()}))


@app.get("/v1/songs/{song_id}/audio")
async def song_audio(song_id: str, background: BackgroundTasks, format: str = Query("mp3", pattern="^(mp3|wav)$"),
                     user: User = Depends(current_user), db: Session = Depends(get_db)):
    s = own_song(db, song_id, user)
    storage = get_storage()
    safe = "".join(c for c in s.title if c.isalnum() or c in " -_")[:60].strip() or "song"
    if format == "mp3":
        if isinstance(storage, LocalStorage):
            return FileResponse(storage.local_path(s.audio_key), media_type="audio/mpeg", filename=f"{safe}.mp3")
        url = storage.presigned_url(s.audio_key)
        return RedirectResponse(url, status_code=307)
    tmp = Path(tempfile.mkdtemp())
    src, dst = tmp / "in.mp3", tmp / "out.wav"
    src.write_bytes(storage.get(s.audio_key))
    await asyncio.to_thread(audio.to_wav, src, dst)

    def cleanup():
        for p in (src, dst):
            p.unlink(missing_ok=True)
        tmp.rmdir()
    background.add_task(cleanup)
    return FileResponse(dst, media_type="audio/wav", filename=f"{safe}.wav")


@app.get("/v1/songs/{song_id}/cover")
def song_cover(song_id: str, user: User = Depends(current_user), db: Session = Depends(get_db)):
    s = own_song(db, song_id, user)
    storage = get_storage()
    if isinstance(storage, LocalStorage):
        return FileResponse(storage.local_path(s.cover_key), media_type="image/jpeg")
    return RedirectResponse(storage.presigned_url(s.cover_key), status_code=307)


# ---------------------------------------------------------------- crash reporting
@app.post("/v1/crash", status_code=202)
def crash(body: CrashIn, user: User | None = Depends(optional_user), db: Session = Depends(get_db)):
    db.add(CrashReport(user_id=user.id if user else None, app_version=body.app_version, device=body.device,
                       android_sdk=body.android_sdk, stacktrace=body.stacktrace,
                       occurred_at=datetime.fromtimestamp(body.occurred_at_ms / 1000, tz=timezone.utc)))
    db.commit()
    return {"ok": True}
