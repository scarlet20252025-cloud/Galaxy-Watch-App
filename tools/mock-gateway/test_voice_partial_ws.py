"""End-to-end regression for live partial transcripts on /ws/voice.

Starts a mock gateway on a local port (SenseVoice + no TTS PCM), streams a
16 kHz mono PCM WAV like the watch does, and asserts:
  - voice.partial arrives while audio is still being streamed
  - partial texts are non-empty and change as more audio arrives
  - final voice.transcript is authoritative and no partial arrives after it

Run with the sherpa venv Python:
  E:/肥鱼不乐园/tts-train/venv-sherpa/Scripts/python.exe tools/mock-gateway/test_voice_partial_ws.py
"""
import asyncio
import json
import os
import subprocess
import sys
import time

import numpy as np
import soundfile as sf
import websockets

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
WAV = os.environ.get("VOICE_TEST_WAV", r"E:/肥鱼不乐园/cmd_only.wav")
ASR_DIR = os.environ.get(
    "VOICE_SHERPA_ASR_MODEL",
    r"E:/肥鱼不乐园/voice-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17",
)
PORT = 8766


async def recv_json(ws):
    msg = await ws.recv()
    if isinstance(msg, bytes):
        return {"type": "_binary", "bytes": len(msg)}
    return json.loads(msg)


async def run_client():
    data, sr = sf.read(WAV, dtype="float32")
    if data.ndim > 1:
        data = data[:, 0]
    if sr != 16000:
        n = max(1, int(round(len(data) * 16000 / sr)))
        data = np.interp(np.linspace(0, len(data) - 1, n), np.arange(len(data)), data).astype("float32")
    data = np.clip(data, -1.0, 1.0)
    pcm = (data * 32767.0).astype("<i2").tobytes()

    partials, after_end_partials, transcript, reply = [], [], None, None
    ended = False

    async with websockets.connect(f"ws://127.0.0.1:{PORT}/ws/voice") as ws:
        await ws.send(json.dumps({"v": 1, "type": "voice.start", "turn_id": "t1", "session_id": "s1"}))
        ready = await recv_json(ws)
        assert ready.get("type") == "voice.ready", ready

        async def reader():
            nonlocal transcript, reply, ended
            while True:
                obj = await recv_json(ws)
                typ = obj.get("type")
                if typ == "voice.partial":
                    text = obj.get("text", "")
                    assert text.strip(), "empty partial"
                    partials.append(text)
                    if ended:
                        after_end_partials.append(text)
                elif typ == "voice.transcript":
                    transcript = obj.get("text", "")
                elif typ == "voice.reply":
                    reply = obj.get("text", "")
                elif typ == "voice.done":
                    return
                elif typ == "_binary":
                    continue

        task = asyncio.create_task(reader())
        chunk = 3200  # 100 ms @ 16 kHz PCM16
        for i in range(0, len(pcm), chunk):
            await ws.send(pcm[i:i + chunk])
            await asyncio.sleep(0.08)
        await asyncio.sleep(0.20)
        await ws.send(json.dumps({"v": 1, "type": "voice.end", "turn_id": "t1"}))
        ended = True
        await asyncio.wait_for(task, timeout=15)

    assert len(partials) >= 1, f"no partials received, transcript={transcript!r}"
    assert len(set(partials)) >= 2, f"partial text never changed: {partials}"
    assert transcript, "no final transcript"
    assert not after_end_partials, f"partial arrived after voice.end: {after_end_partials}"
    print("PASS partials:", partials)
    print("PASS final:", transcript, "| reply:", (reply or "")[:80])


def main():
    torch_off = dict(os.environ)
    torch_off["PYTHONIOENCODING"] = "utf-8"
    cmd = [
        sys.executable, os.path.join(HERE, "server.py"),
        "--port", str(PORT), "--voice-mode", "tts",
        "--sherpa-asr-model", ASR_DIR, "--tts-backend", "none",
    ]
    server = subprocess.Popen(cmd, cwd=REPO, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True,
                              encoding="utf-8", errors="replace", env=torch_off)
    try:
        deadline = time.time() + 60
        ready = False
        while time.time() < deadline:
            line = server.stdout.readline()
            if not line:
                break
            print("[server]", line.rstrip()[:160])
            if "listening" in line:
                ready = True
                break
        if not ready:
            raise RuntimeError("server did not start")
        asyncio.run(run_client())
    finally:
        server.terminate()
        try:
            server.wait(timeout=5)
        except Exception:
            server.kill()


if __name__ == "__main__":
    main()
