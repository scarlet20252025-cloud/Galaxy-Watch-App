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
import base64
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



def _stream_resampler(in_rate, out_rate=16000):
    """Stateful float32 -> PCM16 linear resampler; 24k -> 16k with no big buffer."""
    step = float(in_rate) / float(out_rate)
    state = {"buf": np.empty(0, dtype=np.float32), "pos": 0.0}

    def feed(audio):
        x = np.asarray(audio, dtype=np.float32).reshape(-1)
        if x.size == 0:
            return b""
        buf = np.concatenate((state["buf"], x)) if state["buf"].size else x
        pos = state["pos"]
        n = len(buf)
        if pos + 1.0 >= n:
            state["buf"] = buf.copy()
            return b""
        count = int((n - 1 - pos) / step) + 1
        idx = pos + np.arange(count, dtype=np.float64) * step
        i0 = idx.astype(np.int32)
        frac = (idx - i0).astype(np.float32)
        out = buf[i0] * (1.0 - frac) + buf[i0 + 1] * frac
        new_pos = pos + count * step
        consumed = int(new_pos)
        state["buf"] = buf[consumed:].copy()
        state["pos"] = new_pos - consumed
        return (np.clip(out, -1.0, 1.0) * 32767.0).astype("<i2").tobytes()

    def flush():
        if state["buf"].size == 0:
            return b""
        tail = np.clip(state["buf"][:1], -1.0, 1.0)
        state["buf"] = np.empty(0, dtype=np.float32)
        state["pos"] = 0.0
        return (tail * 32767.0).astype("<i2").tobytes()

    return feed, flush


def synth_stream(engine, text, request_id, emit):
    """Synthesize *text* and emit 16 kHz PCM16 chunks as they become ready."""
    from coopanion_soft_voice.speech_text import model_speech_pieces

    text = (text or "").strip()
    if not text:
        raise ValueError("empty text")
    pieces = model_speech_pieces(engine, text)
    rate = int(getattr(engine, "sample_rate", 24000))
    feed, flush = _stream_resampler(rate, 16000)
    started = time.perf_counter()
    state = {"bytes": 0, "chunks": 0, "first_ms": None}

    def send_pcm(pcm):
        if not pcm:
            return
        if state["first_ms"] is None:
            state["first_ms"] = round((time.perf_counter() - started) * 1000)
        state["bytes"] += len(pcm)
        state["chunks"] += 1
        emit({"ok": True, "event": "chunk", "id": request_id,
              "pcm": base64.b64encode(pcm).decode("ascii")})

    for piece in pieces:
        def on_audio(audio, *rest, _piece=piece):
            send_pcm(feed(audio))
        engine.synthesize_stream(piece, "accepted", on_audio)
    send_pcm(flush())
    emit({"ok": True, "event": "done", "id": request_id,
          "seconds": round(state["bytes"] / 32000.0, 3),
          "bytes": state["bytes"], "chunks": state["chunks"],
          "firstMs": state["first_ms"],
          "elapsedMs": round((time.perf_counter() - started) * 1000),
          "pieces": len(pieces)})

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
                if req.get("language"):
                    engine.language = req["language"]
                if req.get("stream"):
                    try:
                        synth_stream(
                            engine, text, str(req.get("id") or ""),
                            lambda obj: print(json.dumps(obj, ensure_ascii=False),
                                              file=protocol, flush=True),
                        )
                    except Exception as e:
                        print(json.dumps({"ok": False, "event": "error",
                                          "id": str(req.get("id") or ""),
                                          "error": "%s: %s" % (type(e).__name__, e)},
                                         ensure_ascii=False), file=protocol, flush=True)
                    continue
                out = req.get("output") or os.path.join(
                    tempfile.gettempdir(), "coopanion_tts_%d.wav" % int(time.time() * 1000))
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
