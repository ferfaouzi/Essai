#!/usr/bin/env python3
"""Times the remix studio networks with ONNX Runtime on this machine (CI: ARM runner, to estimate the phone).
Usage: bench_ort.py <models dir>"""
import os
import sys
import time

import numpy as np
import onnxruntime as ort

d = sys.argv[1]
print("cpu:", os.cpu_count(), "cores")
for threads in (1, 2, 4):
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    so.enable_cpu_mem_arena = False   # as in the app (OrtModels.kt): 2.2 GB peak instead of 4.7 GB
    so.enable_mem_pattern = False
    sess = ort.InferenceSession(os.path.join(d, "htdemucs_6s.onnx"), so, providers=["CPUExecutionProvider"])
    feeds = {i.name: (np.random.randn(*i.shape) * 0.1).astype(np.float32) for i in sess.get_inputs()}
    sess.run(None, feeds)
    t = time.time(); n = 2
    for _ in range(n):
        sess.run(None, feeds)
    seg = (time.time() - t) / n
    # a song is cut in 7.8 s segments with 25 % overlap: one segment per 5.85 s of music
    print(f"htdemucs_6s {threads} thread(s): {seg:.2f} s per segment -> {seg / 5.85:.2f} s per second of music, "
          f"3 min song ~ {seg / 5.85 * 180 / 60:.1f} min")
    bp = ort.InferenceSession(os.path.join(d, "nmp.onnx"), so, providers=["CPUExecutionProvider"])
    x = np.random.randn(1, 43844, 1).astype(np.float32) * 0.1
    name = bp.get_inputs()[0].name
    bp.run(None, {name: x})
    t = time.time()
    for _ in range(5):
        bp.run(None, {name: x})
    w = (time.time() - t) / 5
    print(f"basic-pitch {threads} thread(s): {w * 1000:.0f} ms per 2 s window -> 3 min stem ~ {w * 105:.0f} s")
