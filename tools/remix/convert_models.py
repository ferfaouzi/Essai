#!/usr/bin/env python3
"""Exports the Demucs v4 separation models to ONNX for the phone and writes reference outputs for the app's tests.

Demucs (MIT, Meta) computes its STFT / iSTFT inside the network, which ONNX cannot express. demucs.onnx (MIT,
sevagh) moves them out of the network; the app does them in Kotlin (remix/DemucsSeparator.kt) and calls the core
network with ONNX Runtime. This script:
  1. exports htdemucs_6s (vocals, drums, bass, other, guitar, piano) to ONNX and checks ONNX Runtime == PyTorch;
  2. separates the test song with the reference PyTorch pipeline (shifts=0, overlap 0.25, like the app) and writes
     the stems, plus the first segment's intermediate tensors, so the Kotlin port can be compared number for number.

Usage: convert_models.py <out dir> <test wav 44.1 kHz stereo>
"""
import json
import sys
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
import soundfile as sf
import torch
from torch.nn import functional as F
from demucs.apply import apply_model
from demucs.htdemucs import standalone_magnitude, standalone_spec
from demucs.pretrained import get_model

out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
test_wav = Path(sys.argv[2])
torch.set_num_threads(4)
report = {}

for name in ["htdemucs_6s"]:
    bag = get_model(name)
    core = bag.models[0] if hasattr(bag, "models") else bag
    core.eval()
    seg = int(core.segment * core.samplerate)
    print(name, "sources", core.sources, "segment", seg, "samplerate", core.samplerate)
    wav = torch.randn(1, 2, seg) * 0.1
    spec = standalone_magnitude(standalone_spec(wav))
    path = out / f"{name}.onnx"
    kwargs = dict(export_params=True, opset_version=17, do_constant_folding=True,
                  input_names=["mix", "spec"], output_names=["out_spec", "out_wave"])
    try:
        torch.onnx.export(core, (wav, spec), str(path), dynamo=False, **kwargs)
    except TypeError:
        torch.onnx.export(core, (wav, spec), str(path), **kwargs)
    with torch.no_grad():
        ref_x, ref_xt = core(wav, spec)
    so = ort.SessionOptions(); so.intra_op_num_threads = 4
    sess = ort.InferenceSession(str(path), so, providers=["CPUExecutionProvider"])
    t = time.time()
    ox, oxt = sess.run(None, {"mix": wav.numpy(), "spec": spec.numpy()})
    dt = time.time() - t
    ex = float(np.abs(ox - ref_x.numpy()).max()); ext = float(np.abs(oxt - ref_xt.numpy()).max())
    print(f"{name}: onnx vs torch max |diff| spec {ex:.2e} wave {ext:.2e}; one 7.8 s segment {dt:.2f} s on 4 threads")
    assert ex < 1e-2 and ext < 1e-3, "ONNX export differs from PyTorch"
    report[name] = {"sources": list(core.sources), "segment": seg, "onnx_bytes": path.stat().st_size,
                    "max_diff_spec": ex, "max_diff_wave": ext, "segment_seconds_x86_4t": dt,
                    "input_shapes": {"mix": list(wav.shape), "spec": list(spec.shape)},
                    "output_shapes": {"out_spec": list(ox.shape), "out_wave": list(oxt.shape)}}

    # reference separation of the test song (same normalisation as demucs.separate)
    mix, sr = sf.read(str(test_wav), dtype="float32", always_2d=True)
    assert sr == 44100 and mix.shape[1] == 2
    mix_t = torch.from_numpy(mix.T.copy())
    ref = mix_t.mean(0)
    norm = (mix_t - ref.mean()) / ref.std()
    with torch.no_grad():
        t = time.time()
        stems = apply_model(core, norm[None], shifts=0, split=True, overlap=0.25, progress=False)[0]
        report[name]["reference_separation_seconds"] = time.time() - t
    stems = stems * ref.std() + ref.mean()
    ref_dir = out / f"ref-{name}"; ref_dir.mkdir(exist_ok=True)
    for i, s in enumerate(core.sources):
        sf.write(str(ref_dir / f"{s}.wav"), stems[i].numpy().T, 44100, subtype="FLOAT")
    # first segment intermediates: the normalised padded input and the spectrogram the network sees
    first = norm[None, :, :seg]
    first = F.pad(first, (0, seg - first.shape[-1]))
    mag = standalone_magnitude(standalone_spec(first))
    mag.numpy().astype("<f4").tofile(ref_dir / "seg0_spec.f32")
    report[name]["seg0_spec_shape"] = list(mag.shape)
    report[name]["norm_mean"] = float(ref.mean()); report[name]["norm_std"] = float(ref.std())

(out / "report.json").write_text(json.dumps(report, indent=2))
print(json.dumps(report, indent=2))
