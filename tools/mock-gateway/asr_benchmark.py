#!/usr/bin/env python3
"""Offline CER / latency benchmark for the gateway ASR wrapper.

Uses the same code path as the gateway (``sherpa_asr.SenseVoiceAsr``, including
model auto-detection, hotwords and ``normalize_transcript``) so numbers match
production.  Run it with the Python environment that has ``sherpa_onnx``:

    python tools/mock-gateway/asr_benchmark.py \
        --model-dir C:/Users/PCserver/watch-gateway/models/x-asr-zh-en \
        --wav-dir wavs --refs tools/mock-gateway/asr-eval-zh.json --threads 2

Reference JSON: [{"id": "01_weather", "ref": "今天天气怎么样？"}, ...] where
``<id>.wav`` lives in ``--wav-dir`` (16 kHz mono PCM16).  CER is computed on
text normalised for punctuation/case and for the common ITN forms (Chinese
numerals vs digits, 百分之X vs X%) so formatting differences are not counted as
recognition errors.
"""
import argparse
import json
import os
import sys
import time
import wave

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from sherpa_asr import SenseVoiceAsr  # noqa: E402

PUNCT = " \t\r\n。，、？！；：,.!?;:…~～“”‘’\"'（）()[]【】-—《》<>·%"
ITN_REPS = (
    ("百分之六十", "60%"),
    ("二零二六年十二月三十号", "2026年12月30号"),
    ("早上七点", "早上7点"),
    ("下午三点十五分", "下午3点15分"),
    ("下午三点", "下午3点"),
    ("五分钟", "5分钟"),
    ("晚上八点", "晚上8点"),
    ("十分钟", "10分钟"),
)


def norm_text(s):
    s = (s or "").lower()
    for a, b in ITN_REPS:
        s = s.replace(a, b)
    return "".join(ch for ch in s if ch not in PUNCT)


def cer(ref, hyp):
    r, h = norm_text(ref), norm_text(hyp)
    if not r:
        return 0.0
    d = list(range(len(h) + 1))
    for i in range(1, len(r) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(h) + 1):
            cur = d[j]
            d[j] = min(d[j] + 1, d[j - 1] + 1, prev + (r[i - 1] != h[j - 1]))
            prev = cur
    return d[len(h)] / len(r)


def read_wav(path):
    with wave.open(path, "rb") as w:
        if w.getsampwidth() != 2 or w.getnchannels() != 1 or w.getframerate() != 16000:
            raise SystemExit("need 16 kHz mono PCM16 WAV: %s" % path)
        return w.readframes(w.getnframes())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", required=True)
    ap.add_argument("--wav-dir", required=True)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--threads", type=int, default=2)
    args = ap.parse_args()

    refs = [(it["id"], it["ref"]) for it in json.load(open(args.refs, encoding="utf-8"))]
    items = []
    for item_id, ref in refs:
        path = os.path.join(args.wav_dir, item_id + ".wav")
        if os.path.exists(path):
            items.append((item_id, ref, path))
    t0 = time.time()
    asr = SenseVoiceAsr(args.model_dir, num_threads=args.threads)
    load_s = time.time() - t0
    asr.transcribe(read_wav(items[0][2]))  # warmup
    times = []
    edits = chars = 0
    rows = []
    for item_id, ref, path in items:
        t = time.time()
        text, _engine = asr.transcribe(read_wav(path))
        dt = time.time() - t
        times.append(dt)
        c = cer(ref, text)
        edits += round(c * len(norm_text(ref)))
        chars += len(norm_text(ref))
        rows.append((item_id, c, dt, text))

    print(json.dumps({
        "engine": asr.engine, "decoding": asr.decoding_method, "hotwords": bool(asr.hotwords_file),
        "threads": args.threads, "n": len(items), "load_s": round(load_s, 2),
        "cer": round(edits / max(1, chars), 4),
        "asr_mean": round(float(np.mean(times)), 3),
        "asr_max": round(float(np.max(times)), 3),
    }, ensure_ascii=False))
    for item_id, c, dt, text in rows:
        print("%-20s cer=%.3f asr=%.2fs  %s" % (item_id, c, dt, text))


if __name__ == "__main__":
    main()
