#!/usr/bin/env python3
"""Listens (Whisper) to the songs the app made on the emulator and checks the words are the ones written:
1 = lyrics A sung, 2 = Magic Replace (the chorus' first line changed), 3 = all-new lyrics B over the same music.
Usage: check_device.py <dir with singer-*.mp3>"""
import sys, re, difflib
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import lyrics as L  # noqa: E402
from faster_whisper import WhisperModel

d = Path(sys.argv[1])
m = WhisperModel("small", device="cpu", compute_type="int8")


def heard(f):
    segs, _ = m.transcribe(str(f), language="fr", beam_size=5, condition_on_previous_text=False)
    return " ".join(s.text for s in segs)


def score(text, expected):
    got = [re.sub(r"[^\w']", "", w.lower()) for w in text.split()]
    exp = L.words(expected)
    hit = sum(1 for e in exp if any(difflib.SequenceMatcher(None, e, g).ratio() >= 0.8 for g in got))
    return round(hit / max(1, len(exp)), 2)


rows = []
for name, new, old in (("singer-1-chanson.mp3", L.FR_A, None), ("singer-2-magic-replace.mp3", L.MAGIC_NEW, L.MAGIC_OLD),
                       ("singer-3-nouvelles-paroles.mp3", L.FR_B, L.FR_A)):
    f = d / name
    if not f.exists():
        continue
    t = heard(f)
    rows.append(f"| {name} | {score(t, new)} | {score(t, old) if old else '-'} | {t[:300]} |")
out = "| file | expected words heard | previous words heard | Whisper heard |\n|---|---|---|---|\n" + "\n".join(rows) + "\n"
print(out)
with open(d / "singer-device-report.txt", "a") as fh:
    fh.write("\n" + out)
