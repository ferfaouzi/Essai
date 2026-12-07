"""Writes golden prompt-builder outputs used by the app's unit tests, so standalone mode (Kotlin port) and the
backend send exactly the same instructions to the music model. Output: android/app/src/test/resources/prompt_golden.json"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from app.music.base import MusicRequest  # noqa: E402
from app.music.elevenlabs import build_body  # noqa: E402
from app.prompt_builder import (build_generation_prompt, build_style_line, lyrics_with_structure,  # noqa: E402
                                section_plan)
from app.schemas import MusicSettings  # noqa: E402

LYRICS = """[Intro]
(آه يا ليل)

[Verse 1]
مشيت للبحر نستنى فيك
الموج يحكي و القلب يناديك
الحومة فرغت من غير ضحكتك
و الليل طويل كي نتفكرك

[Pre-Chorus]
قلي علاش، قلي كيفاش

[Chorus]
يا حبيبي ارجع للبلاد
الغربة حرقة و الفرح بعاد
يا حبيبي ارجع للدار
نستنى فيك ليل و نهار

[Verse 2]
بعثتلك رسالة مع الريح
و الريح رجعت و القلب جريح

[Bridge]
و الله ما ننساك

[Final Chorus]
يا حبيبي ارجع للبلاد
الغربة حرقة و الفرح بعاد

[Outro]
(نستنى فيك)
"""

CASES = [
    {"name": "full_song", "lyrics": LYRICS, "language": "tn", "instrumental": False, "title": "الغربة",
     "description": "a sad song about emigration",
     "settings": {"styles": ["mezoued", "rkrouki"], "custom_style": "modern trap drums", "instruments": ["darbouka", "gasba"],
                  "bpm": 110, "groove": "6/8", "vocals": "duet", "vocal_emotion": "heartbroken", "vocal_intensity": 80,
                  "music_intensity": 25, "harmonies": True, "duration_seconds": 180, "intro_seconds": 8,
                  "outro_seconds": 10, "chorus_repeats": 3, "instrumental_breaks": 2, "key": "A minor", "mood": "sad",
                  "arrangement": "solo gasba first", "quality": "high"}},
    {"name": "instrumental", "lyrics": "", "language": "", "instrumental": True, "title": "", "description": "",
     "settings": {"styles": ["gasba"], "instruments": [], "bpm": None, "vocals": "none", "duration_seconds": 90,
                  "instrumental_breaks": 1, "music_intensity": 50}},
    {"name": "untagged", "lyrics": "line one\nline two\nline three", "language": "fr", "instrumental": False,
     "title": "Test", "description": "",
     "settings": {"styles": [], "vocals": "female", "duration_seconds": 60, "intro_seconds": 0, "outro_seconds": 0,
                  "chorus_repeats": 1, "quality": "standard"}},
]


def build() -> list[dict]:
    out = []
    for c in CASES:
        s = MusicSettings(**c["settings"])
        inst = c["instrumental"]
        plan = section_plan(c["lyrics"], s, inst)
        style = build_style_line(s, inst)
        prompt = build_generation_prompt(s, c["language"], inst, c["title"], c["description"])
        req = MusicRequest(style_line=style, prompt=prompt, lyrics=lyrics_with_structure(plan) if c["lyrics"] else "",
                           plan=plan, instrumental=inst, duration_ms=s.duration_seconds * 1000, seed=42,
                           quality=s.quality, language=c["language"])
        out.append({**c, "settings": s.model_dump(), "style_line": style, "prompt": prompt,
                    "plan": [{"name": p.name, "lines": p.lines, "duration_ms": p.duration_ms} for p in plan],
                    "tagged_lyrics": lyrics_with_structure(plan),
                    "elevenlabs_body": build_body(req, "music_v2")})
    return out


if __name__ == "__main__":
    dest = Path(__file__).parent.parent / "android/app/src/test/resources/prompt_golden.json"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(build(), ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"wrote {dest}")
