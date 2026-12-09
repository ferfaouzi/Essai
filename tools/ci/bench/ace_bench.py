#!/usr/bin/env python3
"""Times the ACE-Step song pipeline exactly as the app runs it (ace-lm then ace-synth, same request JSON),
stage by stage, and checks that the MP3 is playable.

Usage: ace_bench.py --bin DIR --models DIR --out DIR --label NAME --threads N CASE [CASE...]
A CASE is name:lang:seconds (lang = ar, fr or instrumental). Results are appended to OUT/results.jsonl.
"""
import argparse, json, os, re, subprocess, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
CAPTION = {
    "ar": "Tunisian mezoued, darbuka, mezoued bagpipe, warm male vocals, festive. Arabic pop, oriental strings",
    "fr": "French pop ballad, piano, soft drums, warm female vocals, emotional",
    "instrumental": "Oriental lounge instrumental, oud, qanun, darbuka, warm pads",
}


def run(cmd, env, cwd, log):
    """Runs cmd, stamps every output line with seconds since start, returns (wall, peak_rss_mb, lines)."""
    t0 = time.monotonic()
    rss_file = Path(cwd) / ".rss"
    p = subprocess.Popen(["/usr/bin/time", "-f", "%M", "-o", str(rss_file)] + cmd, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                         errors="replace")
    lines = []
    with open(log, "a") as f:
        f.write("$ " + " ".join(cmd) + "\n")
        for line in p.stdout:
            t = time.monotonic() - t0
            lines.append((t, line.rstrip("\n")))
            f.write(f"{t:8.2f} {line}")
    rc = p.wait()
    wall = time.monotonic() - t0
    rss = int(rss_file.read_text().split()[-1]) / 1024
    if rc != 0:
        raise SystemExit(f"{cmd[0]} exit {rc}, see {log}")
    return wall, rss, lines


def first(lines, pattern):
    for t, l in lines:
        if re.search(pattern, l):
            return t
    return None


def last(lines, pattern):
    r = None
    for t, l in lines:
        if re.search(pattern, l):
            r = t
    return r


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bin", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--label", required=True)
    ap.add_argument("--threads", type=int, required=True)
    ap.add_argument("--synth-args", default="")
    ap.add_argument("--request-extra", default="{}", help="JSON merged into the request")
    ap.add_argument("cases", nargs="+")
    a = ap.parse_args()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    extra = json.loads(a.request_extra)
    for case in a.cases:
        name, lang, secs = case.split(":")
        secs = int(secs)
        work = out / f"{a.label}-{name}"
        work.mkdir(parents=True, exist_ok=True)
        log = work / "run.log"
        log.write_text("")
        instrumental = lang == "instrumental"
        req = {
            "caption": CAPTION[lang],
            "lyrics": "[Instrumental]" if instrumental else (HERE / f"{lang}.txt").read_text(),
            "bpm": 100,
            "duration": secs,
            "vocal_language": "unknown" if instrumental else lang,
            "seed": 1234,
            "inference_steps": 8,
            "lm_model": "acestep-5Hz-lm-0.6B-Q8_0.gguf",
            "synth_model": "acestep-v15-turbo-Q4_K_M.gguf",
            "output_format": "mp3",
            "mp3_bitrate": 192,
        }
        req.update(extra)
        (work / "song.json").write_text(json.dumps(req, ensure_ascii=False))
        env = dict(os.environ, ACE_THREADS=str(a.threads))
        lm_wall, lm_rss, lm_lines = run([f"{a.bin}/ace-lm", "--models", a.models, "--request", "song.json"],
                                        env, work, log)
        synth_cmd = [f"{a.bin}/ace-synth", "--models", a.models, "--request", "song0.json"] + a.synth_args.split()
        s_wall, s_rss, s_lines = run(synth_cmd, env, work, log)
        dit_start = first(s_lines, r"^\[DiT\] Step 1/")
        dit_end = first(s_lines, r"^\[DiT-Generate\] Total")
        vae_end = last(s_lines, r"^\[VAE-Decode")
        load_end = first(s_lines, r"Synth-Load\] Ready") or 0
        def ms(pattern):
            for _, l in lm_lines:
                m = re.search(pattern, l)
                if m:
                    return round(float(m.group(1)) / 1000, 1)
            return None
        mp3 = work / "song00.mp3"
        # playable: ffmpeg decodes the whole file without error and the duration is right
        probe = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(mp3)],
                               capture_output=True, text=True)
        dec = subprocess.run(["ffmpeg", "-v", "error", "-i", str(mp3), "-f", "null", "-"], capture_output=True, text=True)
        dur = float(probe.stdout.strip() or 0)
        r = {
            "label": a.label, "case": name, "lang": lang, "seconds": secs, "threads": a.threads,
            "lm_s": round(lm_wall, 1), "lm_cot_s": ms(r"\[LM-Phase1\] Decode (\d+)ms"),
            "lm_codes_s": ms(r"\[LM-Phase2\] Decode (\d+)ms"), "lm_rss_mb": round(lm_rss),
            "synth_load_s": round(load_end, 1),
            "text_enc_s": round((dit_start or 0) - load_end, 1),
            "dit_s": round((dit_end or 0) - (dit_start or 0), 1),
            "vae_s": round((vae_end or 0) - (dit_end or 0), 1),
            "mp3_write_s": round(s_wall - (vae_end or s_wall), 1),
            "synth_s": round(s_wall, 1), "synth_rss_mb": round(s_rss),
            "total_s": round(lm_wall + s_wall, 1),
            "mp3_duration": round(dur, 2), "mp3_ok": dec.returncode == 0 and not dec.stderr.strip() and abs(dur - secs) < 2,
        }
        print(json.dumps(r), flush=True)
        with open(out / "results.jsonl", "a") as f:
            f.write(json.dumps(r) + "\n")


if __name__ == "__main__":
    main()
