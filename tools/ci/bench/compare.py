"""Same request, engine before vs after: how close is the audio? Prints SNR (dB) of after vs before per case."""
import subprocess, sys
from pathlib import Path
import numpy as np

def pcm(p):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", str(p), "-f", "f32le", "-ac", "2", "-ar", "48000", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.float32)

def snr(a, b):
    x, y = pcm(a), pcm(b)
    n = min(len(x), len(y)); x, y = x[:n], y[:n]
    return 10 * np.log10(np.sum(x * x) / max(np.sum((x - y) ** 2), 1e-20)), np.corrcoef(x, y)[0, 1]

if sys.argv[1] == "--pair":
    s, c = snr(sys.argv[2], sys.argv[3])
    print(f"| {sys.argv[4]} | {s:.1f} | {c:.4f} |")
    sys.exit(0)

out = Path(sys.argv[1])
print("| case | SNR after vs before (dB) | correlation |\n|---|---|---|")
for b in sorted(out.glob("base-t4-*/song00.mp3")):
    case = b.parent.name[len("base-t4-"):]
    o = out / f"opt-t4-{case}" / "song00.mp3"
    if not o.exists():
        continue
    x, y = pcm(b), pcm(o)
    n = min(len(x), len(y)); x, y = x[:n], y[:n]
    snr = 10 * np.log10(np.sum(x * x) / max(np.sum((x - y) ** 2), 1e-20))
    print(f"| {case} | {snr:.1f} | {np.corrcoef(x, y)[0, 1]:.4f} |")
