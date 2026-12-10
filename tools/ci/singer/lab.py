#!/usr/bin/env python3
"""Singer lab: checks on a real ACE-Step 1.5 engine (the app's build, the app's models) how well each AI Singer
feature works before it is wired into the app.

  sing      lyrics -> sung song (female / male caption, fixed BPM)
  voice     same lyrics, the voice of another song as timbre reference (Voice identity)
  over      the user's own instrumental kept exactly, a voice singing the lyrics laid on top
  replace   same song, new lyrics, same music and same voice (Replace lyrics - keep original voice)
  magic     one phrase changed, the rest of the song untouched (Magic Replace)

Measured (no listening needed): words heard by Whisper vs the lyrics, singer pitch (male/female), tempo, how close
the accompaniment stays to the original, how much of the audio outside an edited region changed, time per step.
Usage: lab.py --bin DIR --models DIR --out DIR [--threads N] [--only name,...]
"""
import argparse, json, os, re, subprocess, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import lyrics as L  # noqa: E402

SR = 44100


class Lab:
    def __init__(self, a):
        self.bin = Path(a.bin)
        self.models = a.models
        self.out = Path(a.out).resolve()
        self.threads = a.threads
        self.out.mkdir(parents=True, exist_ok=True)
        self.results = []
        self._whisper = None
        self._demucs = None

    # ---------------- engine ----------------
    def run(self, cmd, cwd):
        env = dict(os.environ, ACE_THREADS=str(self.threads))
        t0 = time.monotonic()
        with open(cwd / "run.log", "a") as log:
            log.write("$ " + " ".join(map(str, cmd)) + "\n")
            log.flush()
            rc = subprocess.call([str(c) for c in cmd], cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)
        if rc != 0:
            print(open(cwd / "run.log").read()[-3000:])
            raise RuntimeError(f"{cmd[0]} exit {rc}")
        return time.monotonic() - t0

    def song(self, name, caption, lyrics, secs=40, bpm=100, seed=7, ref=None, lang="fr", extra=None):
        """text2music exactly like the app: ace-lm plans, ace-synth sings. Returns (mp3, seconds)."""
        w = self.out / name
        w.mkdir(parents=True, exist_ok=True)
        req = {"caption": caption, "lyrics": lyrics, "duration": secs, "vocal_language": lang, "seed": seed,
               "inference_steps": 8, "lm_model": "acestep-5Hz-lm-0.6B-Q8_0.gguf",
               "synth_model": "acestep-v15-turbo-Q4_K_M.gguf", "output_format": "mp3", "mp3_bitrate": 192}
        if bpm:
            req["bpm"] = bpm
        req.update(extra or {})
        (w / "song.json").write_text(json.dumps(req, ensure_ascii=False, indent=1))
        t = self.run([self.bin / "ace-lm", "--models", self.models, "--request", "song.json"], w)
        cmd = [self.bin / "ace-synth", "--models", self.models, "--request", "song0.json", "--vae-chunk", "256",
               "--vae-overlap", "8"]
        if ref:
            cmd += ["--ref-audio", str(Path(ref).resolve())]
        t += self.run(cmd, w)
        return w / "song00.mp3", t

    def edit(self, name, task, src, caption, lyrics, ref=None, lang="fr", seed=7, extra=None):
        """cover / cover-nofsq / repaint straight on the synthesizer (no plan needed). Returns (mp3, seconds)."""
        w = self.out / name
        w.mkdir(parents=True, exist_ok=True)
        req = {"task_type": task, "caption": caption, "lyrics": lyrics, "vocal_language": lang, "seed": seed,
               "inference_steps": 8, "synth_model": "acestep-v15-turbo-Q4_K_M.gguf", "output_format": "mp3",
               "mp3_bitrate": 192}
        req.update(extra or {})
        (w / "edit.json").write_text(json.dumps(req, ensure_ascii=False, indent=1))
        cmd = [self.bin / "ace-synth", "--models", self.models, "--request", "edit.json", "--src-audio",
               str(Path(src).resolve()), "--vae-chunk", "256", "--vae-overlap", "8"]
        if ref:
            cmd += ["--ref-audio", str(Path(ref).resolve())]
        t = self.run(cmd, w)
        return w / "edit0.mp3", t

    # ---------------- analysis ----------------
    def load(self, path, sr=SR):
        import librosa
        y, _ = librosa.load(str(path), sr=sr, mono=False)
        if y.ndim == 1:
            y = __import__("numpy").stack([y, y])
        return y

    def separate(self, path):
        """Demucs (htdemucs) vocals / accompaniment, cached next to the file."""
        import numpy as np, soundfile as sf, torch
        p = Path(path)
        voc, acc = p.with_suffix(".vocals.wav"), p.with_suffix(".music.wav")
        if voc.exists() and acc.exists():
            return voc, acc
        if self._demucs is None:
            from demucs.pretrained import get_model
            self._demucs = get_model("htdemucs")
            self._demucs.eval()
        from demucs.apply import apply_model
        m = self._demucs
        y = self.load(p, m.samplerate)
        wav = torch.tensor(y, dtype=torch.float32)
        ref = wav.mean(0)
        wav = (wav - ref.mean()) / (ref.std() + 1e-8)
        with torch.no_grad():
            src = apply_model(m, wav[None], device="cpu", progress=False, num_workers=0)[0]
        src = src * (ref.std() + 1e-8) + ref.mean()
        names = m.sources
        v = src[names.index("vocals")].numpy()
        a = sum(src[i] for i, n in enumerate(names) if n != "vocals").numpy()
        sf.write(voc, v.T, m.samplerate)
        sf.write(acc, a.T, m.samplerate)
        return voc, acc

    def whisper(self, path, lang, clip=None):
        """Words Whisper hears (with timestamps)."""
        if self._whisper is None:
            from faster_whisper import WhisperModel
            self._whisper = WhisperModel(os.environ.get("WHISPER_MODEL", "small"), device="cpu", compute_type="int8",
                                         cpu_threads=4)
        segs, _ = self._whisper.transcribe(str(path), language=lang, word_timestamps=True, vad_filter=False,
                                           beam_size=5, condition_on_previous_text=False)
        out = []
        for s in segs:
            for w in s.words or []:
                if clip and not (clip[0] - 0.5 <= w.start <= clip[1] + 0.5):
                    continue
                out.append((w.start, w.end, w.word.strip()))
        return out

    @staticmethod
    def norm(ws):
        return [re.sub(r"[^\w']", "", w.lower()) for w in ws if re.sub(r"[^\w']", "", w)]

    def word_score(self, heard, expected_text):
        """Share of the expected words heard (order-free, fuzzy on 1 letter) - a rough 'are these words sung' check."""
        import difflib
        exp = L.words(expected_text)
        got = self.norm([w for _, _, w in heard])
        hit = sum(1 for e in exp if any(difflib.SequenceMatcher(None, e, g).ratio() >= 0.8 for g in got))
        return round(hit / max(1, len(exp)), 2)

    def pitch(self, vocals):
        """Median sung pitch in Hz (pYIN on the separated voice)."""
        import librosa, numpy as np
        y, sr = librosa.load(str(vocals), sr=16000, mono=True)
        f0, vf, _ = librosa.pyin(y, fmin=70, fmax=800, sr=sr, frame_length=1024)
        f = f0[vf & ~np.isnan(f0)]
        return round(float(np.median(f)), 1) if len(f) > 20 else None

    def tempo(self, path):
        import librosa, numpy as np
        y, sr = librosa.load(str(path), sr=22050, mono=True)
        t, _ = librosa.beat.beat_track(y=y, sr=sr)
        return round(float(np.atleast_1d(t)[0]), 1)

    def similarity(self, a, b):
        """Accompaniment closeness: correlation of chroma (harmony) and of onset strength (rhythm)."""
        import librosa, numpy as np
        ya, sr = librosa.load(str(a), sr=22050, mono=True)
        yb, _ = librosa.load(str(b), sr=22050, mono=True)
        n = min(len(ya), len(yb))
        ya, yb = ya[:n], yb[:n]
        ca, cb = librosa.feature.chroma_cqt(y=ya, sr=sr), librosa.feature.chroma_cqt(y=yb, sr=sr)
        oa, ob = librosa.onset.onset_strength(y=ya, sr=sr), librosa.onset.onset_strength(y=yb, sr=sr)
        chroma = float(np.mean([np.corrcoef(ca[:, i], cb[:, i])[0, 1] for i in range(ca.shape[1])
                                if ca[:, i].std() > 0 and cb[:, i].std() > 0]))
        onset = float(np.corrcoef(oa, ob)[0, 1])
        return round(chroma, 2), round(onset, 2)

    def key_fit(self, vocals, music):
        """How well the voice's notes sit in the music's harmony: correlation of their whole-song chroma."""
        import librosa, numpy as np
        yv, sr = librosa.load(str(vocals), sr=22050, mono=True)
        ym, _ = librosa.load(str(music), sr=22050, mono=True)
        cv = librosa.feature.chroma_cqt(y=yv, sr=sr).mean(axis=1)
        cm = librosa.feature.chroma_cqt(y=ym, sr=sr).mean(axis=1)
        return round(float(np.corrcoef(cv, cm)[0, 1]), 2)

    def region_change(self, orig, new, t0, t1):
        """Relative difference (dB of residual) inside and outside [t0, t1]."""
        import numpy as np
        a, b = self.load(orig), self.load(new)
        n = min(a.shape[1], b.shape[1])
        a, b = a[:, :n], b[:, :n]
        i0, i1 = int(t0 * SR), int(t1 * SR)
        mask = np.zeros(n, bool)
        mask[i0:i1] = True

        def snr(m):
            d = a[:, m] - b[:, m]
            return round(float(10 * np.log10((a[:, m] ** 2).sum() / max(1e-12, (d ** 2).sum()))), 1)
        return snr(mask), snr(~mask)

    def mix(self, vocals, music, out, vgain=1.0):
        """Separated new voice laid on the ORIGINAL accompaniment (same samples), peak-safe."""
        import numpy as np, soundfile as sf
        v, m = self.load(vocals), self.load(music)
        n = max(v.shape[1], m.shape[1])
        o = np.zeros((2, n), np.float32)
        o[:, :m.shape[1]] += m
        o[:, :v.shape[1]] += vgain * v
        o /= max(1.0, float(np.abs(o).max()) / 0.98)
        sf.write(str(out), o.T, SR)
        subprocess.check_call(["ffmpeg", "-loglevel", "error", "-y", "-i", str(out), "-b:a", "192k",
                               str(Path(out).with_suffix(".mp3"))])
        return Path(out).with_suffix(".mp3")

    def record(self, **kw):
        print(json.dumps(kw, ensure_ascii=False), flush=True)
        self.results.append(kw)
        with open(self.out / "results.jsonl", "a") as f:
            f.write(json.dumps(kw, ensure_ascii=False) + "\n")


CAP_F = "French pop ballad, piano, acoustic guitar, soft drums, warm female vocals, emotional, clear diction"
CAP_M = "French pop ballad, piano, acoustic guitar, soft drums, warm male vocals, emotional, clear diction"
CAP_INSTR = "French pop ballad instrumental, piano, acoustic guitar, soft drums, bass"
CAP_TN = "Tunisian mezoued, darbuka, mezoued bagpipe, festive male vocals, Tunisian dialect, Arabic pop"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bin", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--strengths", default="1.0,0.6")
    ap.add_argument("--only", default="", help="comma list: sing,voice,over,replace,magic,tunisian,lego")
    ap.add_argument("--base-model", default="", help="base DiT file name for the lego case (optional)")
    a = ap.parse_args()
    lab = Lab(a)
    strengths = [float(s) for s in a.strengths.split(",")]

    only = set(filter(None, a.only.split(",")))

    def safe(fn):
        if only and fn.__name__ not in only:
            return
        try:
            fn()
        except Exception as e:  # one failing experiment must not hide the others
            import traceback
            traceback.print_exc()
            lab.record(case=fn.__name__, error=str(e))

    st = {}

    # 1. lyrics -> singing, female and male voice
    def sing():
        for tag, cap in ((("f", CAP_F),) if only else (("f", CAP_F), ("m", CAP_M))):
            mp3, t = lab.song(f"sing-{tag}", cap, L.FR_A)
            voc, acc = lab.separate(mp3)
            st[tag] = (mp3, voc, acc)
            lab.record(case=f"sing-{tag}", seconds=round(t), words=lab.word_score(lab.whisper(voc, "fr"), L.FR_A),
                       pitch_hz=lab.pitch(voc), tempo=lab.tempo(mp3), file=str(mp3))
    safe(sing)

    # 2. voice identity: female caption, the male song's voice as timbre reference
    def voice():
        if "m" not in st:
            return
        mp3, t = lab.song("voice-ref-m", CAP_F.replace("warm female vocals", "vocals"), L.FR_B, ref=str(st["m"][1]))
        voc, _ = lab.separate(mp3)
        lab.record(case="voice-ref-m", seconds=round(t), words=lab.word_score(lab.whisper(voc, "fr"), L.FR_B),
                   pitch_hz=lab.pitch(voc), ref_pitch_hz=lab.pitch(st["m"][1]), file=str(mp3))
    safe(voice)

    # 3. sing over the user's own instrumental (kept exactly)
    def over():
        instr, t0 = lab.song("instrumental", CAP_INSTR, "[Instrumental]", lang="unknown")
        st["instr"] = instr
        lab.record(case="instrumental", seconds=round(t0), tempo=lab.tempo(instr), file=str(instr))
        for task in (("cover-nofsq",) if only else ("cover-nofsq", "cover")):
            for s in strengths:
                name = f"over-{task}-{s}"
                mp3, t = lab.edit(name, task, instr, CAP_F, L.FR_A, ref=str(st["f"][1]) if "f" in st else None,
                                  extra={"audio_cover_strength": s})
                voc, acc = lab.separate(mp3)
                final = lab.mix(voc, instr, lab.out / name / "final.wav")
                ch, on = lab.similarity(acc, instr)
                lab.record(case=name, seconds=round(t), words=lab.word_score(lab.whisper(voc, "fr"), L.FR_A),
                           key_fit=lab.key_fit(voc, instr),
                           pitch_hz=lab.pitch(voc), accomp_chroma=ch, accomp_onset=on, tempo=lab.tempo(final),
                           instr_tempo=lab.tempo(instr), file=str(final))
    safe(over)

    # 4. replace lyrics, keep music and voice
    def replace():
        if "f" not in st:
            return
        orig, ovoc, oacc = st["f"]
        for task in (("cover-nofsq",) if only else ("cover-nofsq", "cover")):
            for s in strengths:
                name = f"replace-{task}-{s}"
                mp3, t = lab.edit(name, task, orig, CAP_F, L.FR_B, ref=str(orig), extra={"audio_cover_strength": s})
                voc, acc = lab.separate(mp3)
                final = lab.mix(voc, oacc, lab.out / name / "final.wav")
                ch, on = lab.similarity(acc, oacc)
                heard = lab.whisper(voc, "fr")
                lab.record(case=name, seconds=round(t), words_new=lab.word_score(heard, L.FR_B),
                           words_old=lab.word_score(heard, L.FR_A), key_fit=lab.key_fit(voc, oacc),
                           orig_key_fit=lab.key_fit(ovoc, oacc), pitch_hz=lab.pitch(voc), orig_pitch_hz=lab.pitch(ovoc),
                           accomp_chroma=ch, accomp_onset=on, tempo=lab.tempo(final), orig_tempo=lab.tempo(orig),
                           file=str(final))
    safe(replace)

    # 4b. replace exactly like the app does it: which reference (full mix / vocals stem / none), with or without
    # the planned key + bpm, two seeds; plus a repaint of the whole song as an alternative route
    def appreplace():
        if "f" not in st:
            return
        orig, ovoc, oacc = st["f"]
        plan = json.loads((Path(orig).parent / "song0.json").read_text())
        meta = {k: plan[k] for k in ("keyscale", "bpm") if plan.get(k)}
        s = strengths[0]
        # a key a detector can confuse with the planned one (the relative major's dominant / fifth)
        wrong = {**meta, "keyscale": "E major" if meta.get("keyscale") != "E major" else "B major"}
        variants = [("vocref-meta", str(ovoc), meta, 7), ("vocref-wrongkey", str(ovoc), wrong, 7),
                    ("vocref-bpm-only", str(ovoc), {k: v for k, v in meta.items() if k == "bpm"}, 7)]
        if os.environ.get("LAB_FULL"):
            variants += [("mixref", str(orig), {}, 7), ("vocref", str(ovoc), {}, 7), ("mixref-meta", str(orig), meta, 7),
                         ("noref", None, {}, 7), ("vocref-meta-s11", str(ovoc), meta, 11), ("mixref-s11", str(orig), {}, 11)]
        # the emulator test: a 30 s song, then the same replace
        s30, _ = lab.song("sing-f30", CAP_F, L.FR_A, secs=30)
        v30, a30 = lab.separate(s30)
        p30 = json.loads((Path(s30).parent / "song0.json").read_text())
        m30 = {k: p30[k] for k in ("keyscale", "bpm") if p30.get(k)}
        w30 = {**m30, "keyscale": "E major" if m30.get("keyscale") != "E major" else "B major"}
        lab.record(case="sing-f30", words=lab.word_score(lab.whisper(v30, "fr"), L.FR_A), meta=m30, file=str(s30))
        jobs = [(t, r, e, sd, orig, oacc) for t, r, e, sd in variants]
        jobs += [("30s-vocref-meta", str(v30), m30, 7, s30, a30), ("30s-vocref-wrongkey", str(v30), w30, 7, s30, a30)]
        for tag, ref, extra, seed, orig, oacc in jobs:
            name = f"app-{tag}"
            mp3, t = lab.edit(name, "cover-nofsq", orig, CAP_F, L.FR_B, ref=ref, seed=seed,
                              extra={"audio_cover_strength": s, **extra})
            voc, acc = lab.separate(mp3)
            heard = lab.whisper(voc, "fr")
            lab.record(case=name, seconds=round(t), words_new=lab.word_score(heard, L.FR_B),
                       words_old=lab.word_score(heard, L.FR_A), key_fit=lab.key_fit(voc, oacc),
                       accomp_chroma=lab.similarity(acc, oacc)[0], meta=extra, file=str(lab.mix(voc, oacc, lab.out / name / "final.wav")))
        orig, ovoc, oacc = st["f"]
        for tag, ref in ((("repaint-mixref", str(orig)), ("repaint-vocref", str(ovoc))) if os.environ.get("LAB_FULL") else ()):
            name = f"app-{tag}"
            mp3, t = lab.edit(name, "repaint", orig, CAP_F, L.FR_B, ref=ref,
                              extra={"repainting_start": 0.0, "repainting_end": -1, **meta})
            voc, acc = lab.separate(mp3)
            heard = lab.whisper(voc, "fr")
            lab.record(case=name, seconds=round(t), words_new=lab.word_score(heard, L.FR_B),
                       words_old=lab.word_score(heard, L.FR_A), key_fit=lab.key_fit(voc, oacc),
                       accomp_chroma=lab.similarity(acc, oacc)[0], file=str(lab.mix(voc, oacc, lab.out / name / "final.wav")))
    safe(appreplace)

    # 5. Magic Replace: one phrase, located by Whisper in the original voice
    def magic():
        if "f" not in st:
            return
        orig, ovoc, _ = st["f"]
        heard = lab.whisper(ovoc, "fr")
        target = lab.norm(L.MAGIC_OLD.split())
        got = lab.norm([w for _, _, w in heard])
        best = None
        for i in range(len(got)):
            k = sum(1 for j, tw in enumerate(target) if i + j < len(got) and got[i + j] == tw)
            if best is None or k > best[0]:
                best = (k, i)
        if best and best[0] >= 2:
            i = best[1]
            t0 = max(0.0, heard[i][0] - 0.4)
            t1 = heard[min(len(heard) - 1, i + len(target) - 1)][1] + 0.4
        else:
            # the chorus' first line sits just before the first "on danse"
            k = next((j for j in range(len(got) - 1) if got[j] == "on" and got[j + 1].startswith("dans")), None)
            if k is None:
                lab.record(case="magic", error="phrase not found by whisper", heard=" ".join(got))
                return
            t1 = heard[k][0] - 0.1
            t0 = max(0.0, t1 - 3.2)
        mp3, t = lab.edit("magic", "repaint", orig, CAP_F, L.FR_A_MAGIC, ref=str(orig),
                          extra={"repainting_start": round(t0, 2), "repainting_end": round(t1, 2)})
        voc, _ = lab.separate(mp3)
        inside, outside = lab.region_change(orig, mp3, t0, t1)
        lab.record(case="magic", seconds=round(t), region=[round(t0, 2), round(t1, 2)],
                   words_new_in_region=lab.word_score(lab.whisper(voc, "fr", clip=(t0, t1)), L.MAGIC_NEW),
                   snr_inside_db=inside, snr_outside_db=outside, file=str(mp3))
    safe(magic)

    # 5b. lego: a vocals track generated over the instrumental by the base model (needs acestep-v15-base)
    def lego():
        if not a.base_model or "instr" not in st:
            return
        instr = st["instr"]
        mp3, t = lab.edit("lego-vocals", "lego", instr, CAP_F, L.FR_A, ref=str(st["f"][1]) if "f" in st else None,
                          extra={"synth_model": a.base_model, "track": "vocals", "inference_steps": 30, "guidance_scale": 1.0, "shift": 1.0})
        voc, acc = lab.separate(mp3)
        final = lab.mix(voc, instr, lab.out / "lego-vocals" / "final.wav")
        ch, on = lab.similarity(acc, instr)
        lab.record(case="lego-vocals", seconds=round(t), words=lab.word_score(lab.whisper(voc, "fr"), L.FR_A),
                   key_fit=lab.key_fit(voc, instr), accomp_chroma=ch, accomp_onset=on, pitch_hz=lab.pitch(voc), file=str(final))
    safe(lego)

    # 6. Tunisian: sing, then replace the lyrics (Whisper is weak on the dialect: listen to the files)
    def tunisian():
        mp3, t = lab.song("tn-sing", CAP_TN, L.TN_A, lang="ar", bpm=110)
        voc, acc = lab.separate(mp3)
        lab.record(case="tn-sing", seconds=round(t), words=lab.word_score(lab.whisper(voc, "ar"), L.TN_A),
                   pitch_hz=lab.pitch(voc), file=str(mp3))
        name = "tn-replace"
        new, t = lab.edit(name, "cover-nofsq", mp3, CAP_TN, L.TN_B, ref=str(mp3), lang="ar",
                          extra={"audio_cover_strength": strengths[0]})
        nvoc, nacc = lab.separate(new)
        final = lab.mix(nvoc, acc, lab.out / name / "final.wav")
        heard = lab.whisper(nvoc, "ar")
        lab.record(case=name, seconds=round(t), words_new=lab.word_score(heard, L.TN_B),
                   words_old=lab.word_score(heard, L.TN_A), pitch_hz=lab.pitch(nvoc), orig_pitch_hz=lab.pitch(voc),
                   accomp_chroma=lab.similarity(nacc, acc)[0], file=str(final))
    safe(tunisian)

    with open(lab.out / "report.md", "w") as f:
        f.write("| case | result |\n|---|---|\n")
        for r in lab.results:
            f.write(f"| {r.get('case')} | " + ", ".join(f"{k}={v}" for k, v in r.items() if k not in ("case", "file")) + " |\n")
    print(open(lab.out / "report.md").read())


if __name__ == "__main__":
    main()
