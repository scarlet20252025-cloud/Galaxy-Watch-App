#!/usr/bin/env python3
"""Server-side voice pipeline helpers for the mock gateway.

Pipeline: optional Vosk ASR -> simple local reply generator -> Windows SAPI TTS -> PCM16 16k.
This is still an MVP: there is no real LLM here (canned reply), and Vosk is optional.
"""
import array
import json
import os
import subprocess
import sys
import tempfile
import time
import wave

_vosk_model = None
_vosk_model_dir = None


def wav_to_pcm16k(wav_path):
    """Read a 16-bit PCM WAV and return little-endian PCM16 mono 16 kHz bytes."""
    with wave.open(wav_path, "rb") as w:
        nch = w.getnchannels()
        width = w.getsampwidth()
        sr = w.getframerate()
        frames = w.readframes(w.getnframes())
    if width != 2 or not frames:
        return b""
    samples = array.array("h")
    samples.frombytes(frames)
    if sys.byteorder != "little":
        samples.byteswap()
    if nch > 1:
        mono = array.array("h", [0]) * (len(samples) // nch)
        for i in range(len(mono)):
            total = 0
            for c in range(nch):
                total += samples[i * nch + c]
            mono[i] = total // nch
        samples = mono
    if sr != 16000 and sr > 0 and len(samples) > 1:
        ratio = 16000.0 / sr
        n = int(len(samples) * ratio)
        out = array.array("h", [0]) * n
        last = len(samples) - 1
        for i in range(n):
            pos = i / ratio
            i0 = int(pos)
            if i0 >= last:
                out[i] = samples[last]
            else:
                frac = pos - i0
                out[i] = int(samples[i0] + (samples[i0 + 1] - samples[i0]) * frac)
        samples = out
    if sys.byteorder != "little":
        samples.byteswap()
    return samples.tobytes()


SAPI_PS = r"""
Add-Type -AssemblyName System.Speech
$s = New-Object System.Speech.Synthesis.SpeechSynthesizer
if ($env:TTS_VOICE) {
  try { $s.SelectVoice($env:TTS_VOICE) } catch {}
}
$s.SetOutputToWaveFile($env:OUT_WAV)
$s.Speak($env:TTS_TEXT)
$s.Dispose()
"""


def synth_tts_pcm(text, voice="Microsoft Huihui Desktop"):
    """Synthesize Chinese speech with Windows SAPI and return PCM16 16k mono bytes."""
    wav_path = os.path.join(tempfile.gettempdir(), "agent_tts_%d_%d.wav" % (os.getpid(), int(time.time() * 1000)))
    env = os.environ.copy()
    env["OUT_WAV"] = wav_path
    env["TTS_TEXT"] = text
    env["TTS_VOICE"] = voice
    try:
        r = subprocess.run(
            ["powershell.exe", "-NoProfile", "-Command", SAPI_PS],
            env=env,
            capture_output=True,
            text=True,
            timeout=45,
        )
        if r.returncode != 0 or not os.path.exists(wav_path):
            raise RuntimeError("SAPI failed: %s" % (r.stderr or r.stdout)[:300])
        return wav_to_pcm16k(wav_path)
    finally:
        try:
            if os.path.exists(wav_path):
                os.remove(wav_path)
        except OSError:
            pass


def transcribe(pcm16k, vosk_model_dir):
    """Return (text, engine). Vosk is used only when a model directory is configured."""
    global _vosk_model, _vosk_model_dir
    if vosk_model_dir and os.path.isdir(vosk_model_dir):
        try:
            import vosk
            if _vosk_model is None or _vosk_model_dir != vosk_model_dir:
                _vosk_model = vosk.Model(vosk_model_dir)
                _vosk_model_dir = vosk_model_dir
            rec = vosk.KaldiRecognizer(_vosk_model, 16000)
            rec.AcceptWaveform(pcm16k)
            res = json.loads(rec.FinalResult())
            text = (res.get("text") or "").strip()
            return (text if text else "（Vosk 未识别到有效语音）", "vosk")
        except Exception as e:
            return ("（ASR 失败：%s）" % e, "error")
    return ("（未配置 ASR，收到 %.1f 秒音频）" % (len(pcm16k) / 32000.0), "fallback")


def make_reply(transcript):
    """Placeholder for the LLM step: generate a short server-side reply from the transcript."""
    t = (transcript or "").strip()
    if t and not t.startswith("（"):
        return "我听到你说：" + t[:60] + "。这是本地服务器生成的回复。"
    return "我已收到你的语音。这是本地服务器合成的语音回复。"


if __name__ == "__main__":
    text = sys.argv[1] if len(sys.argv) > 1 else "你好，我是手表助理，语音链路已经打通。"
    pcm = synth_tts_pcm(text)
    print("tts pcm bytes:", len(pcm), "seconds:", len(pcm) / 32000.0)
