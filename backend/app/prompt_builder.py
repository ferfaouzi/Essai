"""Turns studio settings + lyrics into concrete instructions for the music model.

Produces:
  * a compact style string (Suno-style "music style" line the user can copy),
  * a full English generation prompt,
  * a section plan with durations (used by providers that accept per-section control).
"""
import re
from dataclasses import dataclass, field

from .schemas import MusicSettings
from .styles import INSTRUMENT_BY_ID, LANGUAGE_PROMPT_NAMES, STYLE_BY_ID

SECTION_RE = re.compile(r"^\s*\[([^\]]{1,60})\]\s*$")

VOCAL_TEXT = {
    "male": "powerful male lead vocal",
    "female": "expressive female lead vocal",
    "duet": "male and female duet, alternating verses and singing the chorus together",
    "group": "group vocals, chorus sung by many voices",
    "male_with_female_backing": "male lead vocal with female backing vocals",
    "female_with_male_backing": "female lead vocal with male backing vocals",
    "none": "no vocals",
}


@dataclass
class Section:
    name: str
    lines: list[str] = field(default_factory=list)
    duration_ms: int = 0

    @property
    def kind(self) -> str:
        n = self.name.lower()
        for k in ("pre-chorus", "chorus", "verse", "bridge", "intro", "outro", "break", "hook", "solo"):
            if k in n:
                return k
        return "verse"


def parse_sections(lyrics: str) -> list[Section]:
    sections: list[Section] = []
    current: Section | None = None
    for raw in lyrics.splitlines():
        line = raw.strip()
        m = SECTION_RE.match(line)
        if m:
            current = Section(m.group(1).strip())
            sections.append(current)
        elif line:
            if current is None:
                current = Section("Verse 1")
                sections.append(current)
            current.lines.append(line[:200])
    return sections


def _intensity_word(v: int) -> str:
    return "soft and intimate" if v < 30 else "balanced" if v < 65 else "high-energy and powerful"


def style_names(settings: MusicSettings) -> list[str]:
    return [STYLE_BY_ID[s]["names"]["en"] for s in settings.styles if s in STYLE_BY_ID]


def build_style_line(settings: MusicSettings, instrumental: bool) -> str:
    parts: list[str] = []
    parts += style_names(settings)
    if settings.custom_style:
        parts.append(settings.custom_style)
    parts += [INSTRUMENT_BY_ID[i]["names"]["en"] for i in settings.instruments if i in INSTRUMENT_BY_ID]
    if settings.bpm:
        parts.append(f"{settings.bpm} BPM")
    if settings.key and settings.key != "auto":
        parts.append(settings.key)
    if settings.mood:
        parts.append(settings.mood)
    if not instrumental and settings.vocals != "none":
        v = VOCAL_TEXT[settings.vocals]
        if settings.vocal_emotion:
            v = f"{settings.vocal_emotion} {v}"
        parts.append(v)
        if settings.harmonies:
            parts.append("vocal harmonies")
    else:
        parts.append("instrumental")
    return ", ".join(dict.fromkeys(p.strip() for p in parts if p.strip()))


def build_generation_prompt(settings: MusicSettings, language: str, instrumental: bool, title: str = "",
                            description: str = "") -> str:
    lines: list[str] = []
    styles = [STYLE_BY_ID[s] for s in settings.styles if s in STYLE_BY_ID]
    if styles:
        lines.append("Genre fusion: " + " + ".join(s["descriptor"] for s in styles) + ".")
    if settings.custom_style:
        lines.append(f"Additional style: {settings.custom_style}.")
    if description:
        lines.append(f"Song concept: {description}")
    inst = [INSTRUMENT_BY_ID[i]["names"]["en"] for i in settings.instruments if i in INSTRUMENT_BY_ID]
    if inst:
        lines.append("Featured instruments: " + ", ".join(inst) + ".")
    bpm = settings.bpm
    if bpm is None and styles:
        lo, hi = styles[0]["bpm"]
        bpm = (lo + hi) // 2
    if bpm:
        lines.append(f"Tempo {bpm} BPM" + (f", {settings.groove} groove" if settings.groove else "") + ".")
    if settings.key and settings.key != "auto":
        lines.append(f"Key / mode: {settings.key}.")
    if settings.mood:
        lines.append(f"Mood: {settings.mood}.")
    lines.append(f"Arrangement energy: {_intensity_word(settings.music_intensity)}.")
    if settings.arrangement:
        lines.append(f"Arrangement notes: {settings.arrangement}.")
    if instrumental or settings.vocals == "none":
        lines.append("Instrumental only, no vocals.")
    else:
        v = VOCAL_TEXT[settings.vocals]
        if settings.vocal_emotion:
            v = f"{settings.vocal_emotion}, {v}"
        lines.append(f"Vocals: {v}, {_intensity_word(settings.vocal_intensity)} delivery"
                     + (", with backing harmonies" if settings.harmonies else "") + ".")
        lines.append(f"Sung in {LANGUAGE_PROMPT_NAMES.get(language, language)} with natural native pronunciation.")
    if settings.intro_seconds:
        lines.append(f"Intro about {settings.intro_seconds} seconds.")
    if settings.instrumental_breaks:
        lines.append(f"Include {settings.instrumental_breaks} instrumental break(s).")
    lines.append(f"Total length about {settings.duration_seconds} seconds. "
                 "Professional mix and master, wide stereo image, radio-ready.")
    if title:
        lines.append(f"Title: {title}.")
    return "\n".join(lines)


def expand_structure(sections: list[Section], settings: MusicSettings) -> list[Section]:
    """Applies chorus repetitions, instrumental breaks, intro and outro to the lyric sections."""
    out: list[Section] = []
    has_intro = any(s.kind == "intro" for s in sections)
    has_outro = any(s.kind == "outro" for s in sections)
    if settings.intro_seconds and not has_intro:
        out.append(Section("Intro"))
    choruses = [s for s in sections if s.kind == "chorus"]
    breaks_left = settings.instrumental_breaks
    for s in sections:
        out.append(s)
        if s.kind == "chorus" and settings.chorus_repeats > 1 and s is choruses[-1]:
            for _ in range(settings.chorus_repeats - 1):
                out.append(Section(s.name + " (repeat)", list(s.lines)))
        if breaks_left and s.kind == "chorus" and s is not choruses[-1]:
            out.append(Section("Instrumental Break"))
            breaks_left -= 1
    for _ in range(breaks_left):
        # place remaining breaks before the final section
        out.insert(max(len(out) - 1, 0), Section("Instrumental Break"))
    if settings.outro_seconds and not has_outro:
        out.append(Section("Outro"))
    return out


def allocate_durations(sections: list[Section], settings: MusicSettings) -> list[Section]:
    """Splits the target duration across sections (3s..120s each, provider limits)."""
    total = settings.duration_seconds * 1000
    fixed = 0
    weights: dict[int, float] = {}
    for idx, s in enumerate(sections):
        if s.kind == "intro" and not s.lines:
            s.duration_ms = max(3000, settings.intro_seconds * 1000)
            fixed += s.duration_ms
        elif s.kind == "outro" and not s.lines:
            s.duration_ms = max(3000, settings.outro_seconds * 1000)
            fixed += s.duration_ms
        elif not s.lines:
            weights[idx] = 3.0  # instrumental break
        else:
            weights[idx] = max(2.0, len(s.lines) * 1.0)
    remaining = max(total - fixed, 3000 * max(len(weights), 1))
    wsum = sum(weights.values()) or 1.0
    for idx, w in weights.items():
        sections[idx].duration_ms = int(min(120_000, max(3000, remaining * w / wsum)))
    return sections


def section_plan(lyrics: str, settings: MusicSettings, instrumental: bool) -> list[Section]:
    if instrumental or not lyrics.strip():
        names = ["Intro", "Main Theme", "Development", "Climax", "Outro"]
        if settings.instrumental_breaks:
            names.insert(3, "Breakdown")
        secs = [Section(n) for n in names]
        weights = {"Intro": 1, "Main Theme": 3, "Development": 3, "Breakdown": 2, "Climax": 3, "Outro": 1}
        total = settings.duration_seconds * 1000
        wsum = sum(weights[n] for n in names)
        for s in secs:
            s.duration_ms = int(min(120_000, max(3000, total * weights[s.name] / wsum)))
        return secs
    secs = expand_structure(parse_sections(lyrics), settings)
    return allocate_durations(secs, settings)


def lyrics_with_structure(plan: list[Section]) -> str:
    """Renders the plan back to tagged lyrics (for providers that take one lyrics string)."""
    blocks = []
    for s in plan:
        tag = "Inst" if (not s.lines and s.kind == "break") else s.name.replace(" (repeat)", "")
        blocks.append(f"[{tag}]" + ("\n" + "\n".join(s.lines) if s.lines else ""))
    return "\n\n".join(blocks)
