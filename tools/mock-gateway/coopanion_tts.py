#!/usr/bin/env python3
"""Render text with the local coopanion-soft-voice Qwen3-TTS runtime.

Run this script with the portable runtime's python.exe, because only that
interpreter has coopanion_soft_voice + numpy + native onnx/dll setup:

  python.exe coopanion_tts.py --runtime <portable-runtime-dir> --text "你好" --output out.wav
  python.exe coopanion_tts.py --runtime <portable-runtime-dir> --serve

In --serve mode stdin/stdout use one JSON request/response per line.  Each
response names a 24 kHz mono PCM16 WAV file, which the gateway resamples to
16 kHz PCM for the watch.

The portable 0.5.10 package is a speech-only runtime locked to the
soft-child-design-2 reference voice.  The full CUDA/PyTorch runtime is needed
for arbitrary voice packs.
"""
import argparse
import json
import os
import sys
import tempfile
import time
import wave
from pathlib import Path

import numpy as np


def synth_to_wav(engine, text, out_path):
    """Synthesize *text* (any length) at 24 kHz and write a mono PCM16 WAV."""
    from coopanion_soft_voice.speech_text import model_speech_pieces

    text = (text or "").strip()
    if not text:
        raise ValueError("empty text")
    pieces = model_speech_pieces(engine, text)
    chunks = []
    started = time.perf_counter()
    for piece in pieces:
        engine.synthesize_stream(
            piece,
            "accepted",
            lambda audio, rate, _chunks=chunks: _chunks.append(np.asarray(audio, dtype=np.float32).copy()),
        )
    if not chunks:
        raise RuntimeError("native engine returned no audio")
    audio = np.concatenate(chunks)
    pcm = np.clip(audio, -1.0, 1.0)
    pcm16 = (pcm * 32767.0).astype("<i2")
    with wave.open(str(out_path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(int(getattr(engine, "sample_rate", 24000)))
        w.writeframes(pcm16.tobytes())
    return {
        "ok": True,
        "wav": str(out_path),
        "seconds": round(len(audio) / float(getattr(engine, "sample_rate", 24000)), 3),
        "elapsedMs": round((time.perf_counter() - started) * 1000),
        "pieces": len(pieces),
    }


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--runtime", required=True)
    ap.add_argument("--text")
    ap.add_argument("--output")
    ap.add_argument("--serve", action="store_true")
    ap.add_argument("--language", default="Chinese")
    args = ap.parse_args(argv)

    if not os.path.isdir(args.runtime):
        ap.error("--runtime must be the extracted portable runtime directory")

    protocol = sys.stdout
    if args.serve:
        # Native / library diagnostics must never corrupt the JSON protocol.
        sys.stdout = sys.stderr

    from coopanion_soft_voice.native_engine import NativeEngine

    engine = NativeEngine(args.runtime, on_stage=lambda name, detail: print(
        json.dumps({"event": "stage", "stage": name, "detail": detail}, ensure_ascii=False),
        file=sys.stderr, flush=True) if args.serve else None)
    try:
        # Server has plenty of RAM: keep a much larger exact-phrase PCM cache
        # (default in the runtime is only 4 MiB) so repeated short replies
        # such as fast-command confirmations are served in a few milliseconds.
        try:
            cache_mb = int(os.environ.get("COOPANION_PCM_CACHE_MB", "128"))
            engine.pcm_cache.maximum = max(4, cache_mb) * 1024 * 1024
            engine.cache_repeated = True
        except Exception:
            pass
        engine.language = args.language
        if args.text:
            if not args.output:
                ap.error("--output is required with --text")
            print(json.dumps(synth_to_wav(engine, args.text, args.output), ensure_ascii=False), flush=True)
            return
        print(json.dumps({"ok": True, "event": "ready", "sampleRate": getattr(engine, "sample_rate", 24000),
                          "device": getattr(engine, "device_name", None)}, ensure_ascii=False),
              file=protocol, flush=True)
        for line in sys.stdin:
            line = line.strip()
            if not line:
                continue
            try:
                req = json.loads(line)
                if req.get("type") == "quit":
                    break
                text = req.get("text", "")
                if not text.strip():
                    raise ValueError("empty text")
                out = req.get("output") or os.path.join(
                    tempfile.gettempdir(), "coopanion_tts_%d.wav" % int(time.time() * 1000))
                if req.get("language"):
                    engine.language = req["language"]
                result = synth_to_wav(engine, text, out)
            except Exception as e:
                result = {"ok": False, "error": "%s: %s" % (type(e).__name__, e)}
            print(json.dumps(result, ensure_ascii=False), file=protocol, flush=True)
    finally:
        try:
            engine.close()
        except Exception:
            pass


if __name__ == "__main__":
    main()
