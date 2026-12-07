"""Generates a unique album cover per song (black / gold / purple / electric blue palette), seeded by the song id
and shaped by its waveform, so every track gets distinct artwork without any extra API cost."""
import hashlib
import io
import math
import random

from PIL import Image, ImageDraw, ImageFilter

PALETTES = [
    [(10, 10, 14), (212, 175, 55), (124, 58, 237)],
    [(8, 8, 18), (59, 130, 246), (212, 175, 55)],
    [(12, 6, 20), (168, 85, 247), (34, 211, 238)],
    [(6, 6, 10), (245, 196, 81), (37, 99, 235)],
]


def make_cover(seed: str, waveform: list[float], size: int = 1024) -> bytes:
    rnd = random.Random(int(hashlib.sha256(seed.encode()).hexdigest(), 16))
    bg, a, b = rnd.choice(PALETTES)
    img = Image.new("RGB", (size, size), bg)
    glow = Image.new("RGB", (size, size), bg)
    g = ImageDraw.Draw(glow)
    for _ in range(4):
        cx, cy = rnd.randint(0, size), rnd.randint(0, size)
        r = rnd.randint(size // 4, size // 2)
        g.ellipse([cx - r, cy - r, cx + r, cy + r], fill=rnd.choice([a, b]))
    glow = glow.filter(ImageFilter.GaussianBlur(size // 6))
    img = Image.blend(img, glow, 0.55)
    d = ImageDraw.Draw(img)
    cx = cy = size // 2
    wf = waveform or [rnd.random() for _ in range(160)]
    rings = rnd.randint(3, 6)
    for k in range(rings):
        base = size * (0.16 + 0.06 * k)
        pts = []
        n = len(wf)
        for i in range(n + 1):
            ang = 2 * math.pi * i / n
            amp = wf[i % n] * size * 0.05 * (1 + k * 0.3)
            rr = base + amp
            pts.append((cx + rr * math.cos(ang), cy + rr * math.sin(ang)))
        color = a if k % 2 == 0 else b
        d.line(pts, fill=color, width=max(2, size // 300))
    d.ellipse([cx - size * 0.05, cy - size * 0.05, cx + size * 0.05, cy + size * 0.05], fill=a)
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=90)
    return buf.getvalue()
