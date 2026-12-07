"""Audio utilities on top of ffmpeg/ffprobe: probe, waveform peaks, WAV export, crossfaded extension."""
import json
import struct
import subprocess
import tempfile
from dataclasses import dataclass
from pathlib import Path


class AudioError(Exception):
    pass


@dataclass
class AudioInfo:
    duration_ms: int
    sample_rate: int
    channels: int
    bitrate: int


def _run(args: list[str], data: bytes | None = None) -> bytes:
    p = subprocess.run(args, input=data, capture_output=True, timeout=300)
    if p.returncode != 0:
        raise AudioError(p.stderr.decode(errors="ignore")[-500:])
    return p.stdout


def probe(path: Path) -> AudioInfo:
    out = _run(["ffprobe", "-v", "error", "-print_format", "json", "-show_format", "-show_streams", str(path)])
    meta = json.loads(out)
    stream = next((s for s in meta.get("streams", []) if s.get("codec_type") == "audio"), None)
    if stream is None:
        raise AudioError("no audio stream")
    fmt = meta.get("format", {})
    return AudioInfo(
        duration_ms=int(float(fmt.get("duration", stream.get("duration", 0))) * 1000),
        sample_rate=int(stream.get("sample_rate", 0)),
        channels=int(stream.get("channels", 0)),
        bitrate=int(fmt.get("bit_rate", stream.get("bit_rate", 0)) or 0),
    )


def waveform(path: Path, points: int = 160) -> list[float]:
    raw = _run(["ffmpeg", "-v", "error", "-i", str(path), "-ac", "1", "-ar", "4000", "-f", "s16le", "pipe:1"])
    n = len(raw) // 2
    if n == 0:
        return [0.0] * points
    samples = struct.unpack(f"<{n}h", raw[: n * 2])
    step = max(1, n // points)
    peaks = []
    for i in range(points):
        chunk = samples[i * step:(i + 1) * step]
        peaks.append(max((abs(x) for x in chunk), default=0) / 32768.0)
    top = max(peaks) or 1.0
    return [round(p / top, 3) for p in peaks]


def to_wav(src: Path, dst: Path) -> None:
    _run(["ffmpeg", "-v", "error", "-y", "-i", str(src), "-ar", "44100", "-ac", "2", "-c:a", "pcm_s16le", str(dst)])


def to_mp3(src: Path, dst: Path, bitrate: str = "320k") -> None:
    _run(["ffmpeg", "-v", "error", "-y", "-i", str(src), "-ar", "44100", "-ac", "2", "-b:a", bitrate, str(dst)])


def crossfade_concat(first: Path, second: Path, dst: Path, fade_s: float = 3.0) -> None:
    _run(["ffmpeg", "-v", "error", "-y", "-i", str(first), "-i", str(second), "-filter_complex",
          f"[0:a][1:a]acrossfade=d={fade_s}:c1=tri:c2=tri", "-ar", "44100", "-ac", "2", "-b:a", "320k", str(dst)])


def normalize_to_mp3(data: bytes, ext: str) -> tuple[bytes, AudioInfo, list[float]]:
    """Stores everything as MP3 (stereo, 44.1/48 kHz kept); returns bytes, info and waveform."""
    with tempfile.TemporaryDirectory() as d:
        src = Path(d) / f"in.{ext}"
        src.write_bytes(data)
        if ext != "mp3":
            dst = Path(d) / "out.mp3"
            to_mp3(src, dst)
            src = dst
        info = probe(src)
        return src.read_bytes(), info, waveform(src)
