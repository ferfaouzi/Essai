"""End-to-end API tests. Music audio comes from the test-only tone provider; the lyrics engine is replaced by a
canned draft unless ANTHROPIC_API_KEY is set (then test_live_tunisian_lyrics calls the real model)."""
import os
import time

import pytest
from fastapi.testclient import TestClient

from app import jobs, lyrics, main
from app.lyrics import SongDraftOut, SuggestedSettings
from app.music import MusicProviderError, get_provider
from app.prompt_builder import parse_sections, section_plan
from app.schemas import MusicSettings

TN_LYRICS = """[Intro]
(آه يا ليل)

[Verse 1]
مشيت و خليتني نستنّى في الحومة
و القلب ما نساش ريحة الياسمين
كل ليلة نحكي للبحر على اللومة
و نسأل الموج علاش البعد حزين

[Pre-Chorus]
يزّي من الغربة يزّي
قلبي تعب و ما عادش يحمل

[Chorus]
يا حبيبي ارجع للبلاد
البيت فارغ و الشوق زاد
نحبّك برشا و الله ما نعاود
يا حبيبي ارجع للبلاد

[Verse 2]
توّا الشتاء جا و البرد في الدار
و صورتك في التلفون نشوفها
نكتبلك ميساج و نفسخ الأفكار
الكلمة في قلبي و ما نجمش نقولها

[Bridge]
البحر بيناتنا موش حاجز
الحب أقوى من كل الحدود

[Final Chorus]
يا حبيبي ارجع للبلاد
البيت فارغ و الشوق زاد
نحبّك برشا و الله ما نعاود
يا حبيبي ارجع للبلاد

[Outro]
ارجع... ارجع للبلاد
"""


def fake_draft() -> SongDraftOut:
    return SongDraftOut(
        title="ارجع للبلاد", language="tn", lyrics=TN_LYRICS,
        music_style="Tunisian mezoued, gasba, saxophone, modern drums, 104 BPM, powerful sad male vocal",
        rhythm_instructions="2/4 mezoued groove with modern kick", instruments=["mezoued", "gasba", "saxophone"],
        vocal_direction="powerful male, melismatic", production_notes="wide stereo",
        generation_prompt="Sad Tunisian mezoued song about separation...", rhyme_scheme="ABAB / AAAA",
        pronunciation_notes="barsha, tawa",
        suggested_settings=SuggestedSettings(styles=["mezoued", "gasba"], instruments=["mezoued", "saxophone"],
                                             bpm=104, vocals="male", vocal_emotion="heartbroken", key="A minor",
                                             mood="sad", music_intensity=70, vocal_intensity=80))


@pytest.fixture(scope="module")
def client():
    with TestClient(main.app) as c:
        yield c


@pytest.fixture
def fake_lyrics(monkeypatch):
    if os.environ.get("ANTHROPIC_API_KEY"):
        return

    async def _fake(req):
        import asyncio
        await asyncio.sleep(0.6)  # long enough for the poller to observe the writing_lyrics stage
        return fake_draft()
    monkeypatch.setattr(lyrics, "write_song", _fake)
    monkeypatch.setattr(main, "write_song", _fake)
    monkeypatch.setattr(jobs, "write_song", _fake)


@pytest.fixture(scope="module")
def auth(client):
    r = client.post("/v1/auth/register", json={"email": "faouzi@example.com", "password": "secret123",
                                               "ui_language": "ar"})
    assert r.status_code == 200, r.text
    return {"Authorization": f"Bearer {r.json()['token']}"}


def wait_job(client, auth, job_id, timeout=60):
    end = time.time() + timeout
    seen = set()
    while time.time() < end:
        j = client.get(f"/v1/jobs/{job_id}", headers=auth).json()
        seen.add(j["stage"])
        if j["status"] in ("succeeded", "failed", "cancelled"):
            j["_stages"] = seen
            return j
        time.sleep(0.2)
    raise AssertionError("job timeout")


# ---------------------------------------------------------------- auth
def test_health_and_catalog(client):
    assert client.get("/health").json()["status"] == "ok"
    cat = client.get("/v1/catalog").json()
    ids = {s["id"] for s in cat["styles"]}
    for required in ["mezoued", "rkrouki", "gasba", "stambali", "tunisian_chaabi", "tunisian_rap", "tunisian_pop", "saliha",
                     "rai", "rai_sentimental", "rai_modern", "chaoui", "kabyle", "algerian_chaabi", "moroccan_chaabi", "gnawa",
                     "aita", "moroccan_pop", "egyptian_pop", "lebanese_pop", "khaliji", "tarab", "pop", "rock", "rap",
                     "rnb", "jazz", "blues", "reggae", "afrobeat", "edm", "house", "techno", "classical", "cinematic"]:
        assert required in ids
    assert len(cat["languages"]) == 11


def test_auth_flow(client, auth):
    assert client.get("/v1/me").status_code == 401
    assert client.get("/v1/me", headers=auth).json()["email"] == "faouzi@example.com"
    assert client.post("/v1/auth/register", json={"email": "faouzi@example.com", "password": "secret123"}).status_code == 409
    assert client.post("/v1/auth/login", json={"email": "faouzi@example.com", "password": "wrong-pass"}).status_code == 401
    assert client.post("/v1/auth/login", json={"email": "FAOUZI@example.com", "password": "secret123"}).status_code == 200
    assert client.get("/v1/me", headers={"Authorization": "Bearer garbage"}).status_code == 401
    assert client.patch("/v1/me", headers=auth, json={"ui_language": "fr"}).json()["ui_language"] == "fr"


# ---------------------------------------------------------------- lyrics
def test_lyrics_and_assistant(client, auth, fake_lyrics):
    r = client.post("/v1/assistant", headers=auth, json={
        "idea": "نحب أغنية تونسية حزينة على الفراق، مزود تونسي مع قصبة وساكسفون، صوت رجالي قوي وإيقاع حديث.",
        "language": "tn"})
    assert r.status_code == 200, r.text
    d = r.json()
    for k in ("lyrics", "music_style", "generation_prompt", "suggested_settings"):
        assert d[k]
    secs = [s.name for s in parse_sections(d["lyrics"])]
    assert any("Chorus" in s for s in secs) and any("Verse" in s for s in secs)
    assert len(client.get("/v1/lyrics", headers=auth).json()) >= 1
    assert client.delete(f"/v1/lyrics/{d['id']}", headers=auth).status_code == 204


def test_lyrics_without_key_is_clean_503(client, auth, monkeypatch):
    if os.environ.get("ANTHROPIC_API_KEY"):
        pytest.skip("key configured")
    lyrics._client = None
    r = client.post("/v1/lyrics", headers=auth, json={"idea": "test", "language": "tn"})
    assert r.status_code == 503


@pytest.mark.skipif(not os.environ.get("ANTHROPIC_API_KEY"), reason="needs ANTHROPIC_API_KEY")
def test_live_tunisian_lyrics(client, auth):
    r = client.post("/v1/lyrics", headers=auth, json={"idea": "أغنية أعراس تونسية للعروسة سارة و العريس أمين",
                                                       "language": "tn", "song_type": "wedding",
                                                       "names": ["سارة", "أمين"]}, timeout=600)
    assert r.status_code == 200, r.text
    d = r.json()
    assert "[Chorus]" in d["lyrics"] and "سارة" in d["lyrics"]


# ---------------------------------------------------------------- generation
def test_generate_custom_song_full_pipeline(client, auth):
    r = client.post("/v1/generate", headers=auth, json={
        "mode": "custom", "title": "ارجع للبلاد", "lyrics": TN_LYRICS, "language": "tn",
        "settings": {"styles": ["mezoued", "rai"], "instruments": ["gasba", "saxophone"], "bpm": 104,
                     "vocals": "male", "duration_seconds": 60, "chorus_repeats": 2, "instrumental_breaks": 1}})
    assert r.status_code == 202, r.text
    j = wait_job(client, auth, r.json()["id"])
    assert j["status"] == "succeeded", j
    assert "composing" in j["_stages"] or "processing" in j["_stages"]
    song = client.get(f"/v1/songs/{j['song_id']}", headers=auth).json()
    assert song["duration_ms"] > 1000 and song["channels"] == 2 and len(song["waveform"]) == 160
    assert "Mezoued" in song["style"] and "104 BPM" in song["style"]
    mp3 = client.get(f"/v1/songs/{song['id']}/audio", headers=auth)
    assert mp3.status_code == 200 and mp3.headers["content-type"] == "audio/mpeg" and len(mp3.content) > 1000
    rng = client.get(f"/v1/songs/{song['id']}/audio", headers={**auth, "Range": "bytes=0-99"})
    assert rng.status_code == 206 and len(rng.content) == 100
    wav = client.get(f"/v1/songs/{song['id']}/audio?format=wav", headers=auth)
    assert wav.status_code == 200 and wav.content[:4] == b"RIFF"
    cover = client.get(f"/v1/songs/{song['id']}/cover", headers=auth)
    assert cover.status_code == 200 and cover.content[:2] == b"\xff\xd8"
    pytest.song_id = song["id"]


def test_simple_mode_writes_lyrics_first(client, auth, fake_lyrics):
    r = client.post("/v1/generate", headers=auth, json={"mode": "simple", "description": "أغنية حب تونسية",
                                                        "language": "tn", "settings": {"duration_seconds": 30}})
    j = wait_job(client, auth, r.json()["id"])
    assert j["status"] == "succeeded", j
    assert "writing_lyrics" in j["_stages"]
    song = client.get(f"/v1/songs/{j['song_id']}", headers=auth).json()
    assert "[Chorus]" in song["lyrics"]


def test_instrumental_and_rhythm(client, auth):
    r = client.post("/v1/generate", headers=auth, json={"mode": "instrumental", "settings": {
        "styles": ["tarab"], "instruments": ["orchestra", "modern_drums"], "duration_seconds": 30}})
    assert wait_job(client, auth, r.json()["id"])["status"] == "succeeded"
    r = client.post("/v1/rhythm", headers=auth, json={"styles": ["rkrouki", "gasba"], "instruments": ["electronic_bass"],
                                                     "bpm": 128, "duration_seconds": 20})
    j = wait_job(client, auth, r.json()["id"])
    assert j["status"] == "succeeded"
    assert "128 BPM" in client.get(f"/v1/songs/{j['song_id']}", headers=auth).json()["title"]


def test_regenerate_and_extend(client, auth):
    sid = pytest.song_id
    j = wait_job(client, auth, client.post(f"/v1/songs/{sid}/regenerate", headers=auth).json()["id"])
    assert j["status"] == "succeeded"
    assert client.get(f"/v1/songs/{j['song_id']}", headers=auth).json()["parent_id"] == sid
    before = client.get(f"/v1/songs/{sid}", headers=auth).json()["duration_ms"]
    j = wait_job(client, auth, client.post(f"/v1/songs/{sid}/extend", headers=auth, json={"extra_seconds": 30}).json()["id"])
    assert j["status"] == "succeeded", j
    ext = client.get(f"/v1/songs/{j['song_id']}", headers=auth).json()
    assert ext["duration_ms"] > before and ext["title"].endswith("(Extended)")


def test_cancel_job(client, auth, monkeypatch):
    import asyncio
    from app.music.testtone import TestToneProvider
    orig = TestToneProvider.generate

    async def slow(self, req, progress, set_ref):
        await asyncio.sleep(5)
        return await orig(self, req, progress, set_ref)
    monkeypatch.setattr(TestToneProvider, "generate", slow)
    r = client.post("/v1/generate", headers=auth, json={"mode": "instrumental", "settings": {"styles": ["pop"]}})
    time.sleep(0.3)
    c = client.post(f"/v1/jobs/{r.json()['id']}/cancel", headers=auth).json()
    assert c["status"] == "cancelled"
    time.sleep(0.5)
    assert client.get(f"/v1/jobs/{r.json()['id']}", headers=auth).json()["status"] == "cancelled"


def test_provider_failure_surfaces_error(client, auth, monkeypatch):
    from app.music.testtone import TestToneProvider

    async def boom(self, req, progress, set_ref):
        raise MusicProviderError("provider_rate_limited")
    monkeypatch.setattr(TestToneProvider, "generate", boom)
    r = client.post("/v1/generate", headers=auth, json={"mode": "instrumental", "settings": {"styles": ["pop"]}})
    j = wait_job(client, auth, r.json()["id"])
    assert j["status"] == "failed" and j["error"] == "provider_rate_limited"


def test_validation(client, auth):
    assert client.post("/v1/generate", headers=auth, json={"mode": "custom"}).status_code == 422
    assert client.post("/v1/generate", headers=auth, json={"mode": "instrumental",
                                                           "settings": {"bpm": 250}}).status_code == 422
    assert client.post("/v1/rhythm", headers=auth, json={"styles": []}).status_code == 422
    assert client.get("/v1/songs/nope", headers=auth).status_code == 404


def test_songs_isolated_between_users(client, auth):
    r = client.post("/v1/auth/register", json={"email": "other@example.com", "password": "secret123"})
    other = {"Authorization": f"Bearer {r.json()['token']}"}
    assert client.get(f"/v1/songs/{pytest.song_id}", headers=other).status_code == 404
    assert client.get(f"/v1/songs/{pytest.song_id}/audio", headers=other).status_code == 404
    assert client.get("/v1/songs", headers=other).json() == []


def test_library_patch_delete(client, auth):
    sid = pytest.song_id
    s = client.patch(f"/v1/songs/{sid}", headers=auth, json={"title": "New title", "favorite": True}).json()
    assert s["title"] == "New title" and s["favorite"]
    assert len(client.get("/v1/songs?favorites=true", headers=auth).json()) == 1
    assert client.delete(f"/v1/songs/{sid}", headers=auth).status_code == 204
    assert client.get(f"/v1/songs/{sid}", headers=auth).status_code == 404


def test_crash_report(client):
    r = client.post("/v1/crash", json={"app_version": "1.0.0", "device": "Pixel", "android_sdk": 29,
                                       "stacktrace": "java.lang.RuntimeException", "occurred_at_ms": 1700000000000})
    assert r.status_code == 202


# ---------------------------------------------------------------- unit: prompt building
def test_section_plan_applies_controls():
    s = MusicSettings(duration_seconds=180, intro_seconds=10, chorus_repeats=3, instrumental_breaks=1)
    plan = section_plan(TN_LYRICS, s, False)
    names = [p.name for p in plan]
    assert names.count("Instrumental Break") == 1
    assert sum(1 for n in names if "repeat" in n) == 2
    assert all(3000 <= p.duration_ms <= 120000 for p in plan)


def test_test_provider_blocked_outside_tests(monkeypatch):
    from app.config import get_settings
    monkeypatch.setattr(get_settings(), "environment", "production")
    with pytest.raises(MusicProviderError):
        get_provider("test")


def test_elevenlabs_body_shape():
    from app.music.base import MusicRequest
    from app.music.elevenlabs import build_body
    s = MusicSettings(duration_seconds=120, intro_seconds=8)
    plan = section_plan(TN_LYRICS, s, False)
    body = build_body(MusicRequest(style_line="Tunisian mezoued, male vocal", prompt="p", lyrics="x", plan=plan,
                                   seed=7), "music_v2")
    chunks = body["composition_plan"]["chunks"]
    assert chunks[0]["positive_styles"][0] == "Tunisian mezoued"
    assert all(3000 <= c["duration_ms"] <= 120000 for c in chunks)
    assert any("يا حبيبي" in c["text"] for c in chunks)
    inst = build_body(MusicRequest(style_line="x", prompt="p", lyrics="", plan=[], instrumental=True,
                                   duration_ms=60000), "music_v2")
    assert inst["force_instrumental"] is True and inst["music_length_ms"] == 60000


def test_replicate_input_shape():
    from app.music.base import MusicRequest
    from app.music.replicate_minimax import build_input
    i = build_input(MusicRequest(style_line="rai", prompt="p", lyrics="[Verse]\nla"))
    assert i["lyrics"].startswith("[Verse]") and i["is_instrumental"] is False and len(i["prompt"]) <= 2000


def test_app_catalog_asset_in_sync():
    """The standalone mode in the app ships a copy of the catalog: it must match the backend."""
    import json
    from pathlib import Path
    from app.styles import LANGUAGE_PROMPT_NAMES, catalog
    asset = Path(__file__).resolve().parents[2] / "android/app/src/main/assets/catalog.json"
    assert json.loads(asset.read_text(encoding="utf-8")) == catalog() | {"language_prompt_names": LANGUAGE_PROMPT_NAMES}


def test_app_prompt_golden_in_sync():
    """The app's Kotlin prompt builder is unit-tested against these golden outputs: keep them current."""
    import json
    from pathlib import Path
    import export_golden
    golden = Path(__file__).resolve().parents[2] / "android/app/src/test/resources/prompt_golden.json"
    assert json.loads(golden.read_text(encoding="utf-8")) == json.loads(json.dumps(export_golden.build()))
