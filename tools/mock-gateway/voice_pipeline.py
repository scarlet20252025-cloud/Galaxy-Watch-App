#!/usr/bin/env python3
"""Server-side voice pipeline helpers for the mock gateway.

Pipeline: optional Vosk ASR -> simple local reply generator -> TTS -> PCM16 16k.
TTS backends: Windows SAPI (default) or the local coopanion-soft-voice Qwen3-TTS
runtime.  This is still an MVP: there is no real LLM here (canned reply), and
Vosk is optional.
"""
import array
import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import wave

_vosk_model = None
_vosk_model_dir = None

_qwen_proc = None
_qwen_stderr = None
_qwen_lock = threading.Lock()
_qwen_runtime = None
_QWEN_HELPER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "coopanion_tts.py")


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


def _synth_sapi_pcm(text, voice="Microsoft Huihui Desktop"):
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


def _qwen_start(runtime):
    """Start the persistent portable Qwen3-TTS helper and wait for its ready line."""
    global _qwen_proc, _qwen_stderr, _qwen_runtime
    runtime = os.path.abspath(runtime)
    py = os.path.join(runtime, "python", "python.exe")
    if not os.path.isfile(py):
        raise RuntimeError("coopanion runtime python.exe not found: " + py)
    if not os.path.isfile(_QWEN_HELPER):
        raise RuntimeError("coopanion helper not found: " + _QWEN_HELPER)
    env = os.environ.copy()
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    log_path = os.path.join(tempfile.gettempdir(), "watchagent_qwen_tts_stderr.log")
    stderr = open(log_path, "w", encoding="utf-8", errors="replace")
    proc = subprocess.Popen(
        [py, _QWEN_HELPER, "--runtime", runtime, "--serve"],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=stderr,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
        cwd=runtime,
        env=env,
        creationflags=getattr(subprocess, "HIGH_PRIORITY_CLASS", 0) if os.name == "nt" else 0,
    )
    # Wait for the ready line.  The helper writes stages to stderr, so stdout
    # only contains JSON.  If it dies early, include the stderr tail in the error.
    ready = None
    try:
        deadline = time.time() + 180
        while time.time() < deadline:
            line = proc.stdout.readline()
            if not line:
                raise RuntimeError("coopanion helper exited before ready")
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                obj = json.loads(line)
            except ValueError:
                continue
            if obj.get("event") == "ready":
                ready = obj
                break
        if ready is None:
            raise RuntimeError("coopanion helper timed out waiting for ready")
    except Exception:
        try:
            proc.kill()
        except OSError:
            pass
        stderr.close()
        tail = ""
        try:
            with open(log_path, encoding="utf-8", errors="replace") as f:
                tail = f.read()[-800:]
        except OSError:
            pass
        raise RuntimeError("coopanion helper failed: " + tail)
    _qwen_proc = proc
    _qwen_stderr = stderr
    _qwen_runtime = runtime


def _qwen_ensure(runtime):
    global _qwen_proc, _qwen_stderr, _qwen_runtime
    if _qwen_proc is not None and _qwen_proc.poll() is None and _qwen_runtime == os.path.abspath(runtime):
        return _qwen_proc
    if _qwen_proc is not None:
        try:
            _qwen_proc.kill()
        except OSError:
            pass
        _qwen_proc = None
    if _qwen_stderr is not None:
        try:
            _qwen_stderr.close()
        except OSError:
            pass
    _qwen_start(runtime)
    return _qwen_proc


def synth_coopanion_pcm(text, runtime):
    """Synthesize via coopanion-soft-voice Qwen3-TTS and return PCM16 16k mono bytes."""
    global _qwen_proc
    runtime = os.path.abspath(runtime)
    if not os.path.isdir(runtime):
        raise RuntimeError("coopanion runtime dir not found: " + runtime)
    wav_path = os.path.join(tempfile.gettempdir(), "watchagent_qwen_%d_%d.wav" % (os.getpid(), int(time.time() * 1000)))
    with _qwen_lock:
        last_err = None
        for attempt in range(2):
            try:
                proc = _qwen_ensure(runtime)
                proc.stdin.write(json.dumps({"text": text, "output": wav_path}, ensure_ascii=False) + "\n")
                proc.stdin.flush()
                line = proc.stdout.readline()
                if not line:
                    raise RuntimeError("coopanion helper closed stdout")
                resp = json.loads(line)
                if not resp.get("ok"):
                    raise RuntimeError(resp.get("error") or "coopanion helper failed")
                if not os.path.isfile(wav_path):
                    raise RuntimeError("coopanion helper did not write wav")
                pcm = wav_to_pcm16k(wav_path)
                if not pcm:
                    raise RuntimeError("coopanion wav is empty")
                return pcm
            except Exception as e:
                last_err = e
                # drop the failed process; the next attempt starts fresh
                try:
                    if _qwen_proc is not None:
                        _qwen_proc.kill()
                except OSError:
                    pass
                _qwen_proc = None
            finally:
                try:
                    if os.path.exists(wav_path):
                        os.remove(wav_path)
                except OSError:
                    pass
        raise RuntimeError("coopanion TTS failed: %s" % last_err)


def synth_coopanion_stream(text, runtime, on_pcm):
    """Stream Qwen3-TTS 16 kHz PCM chunks via the persistent helper process.

    Calls on_pcm(pcm16k_bytes) for each ~0.4 s chunk as it is synthesized, so the
    gateway can forward audio to the watch while the rest is still generating.
    Returns total bytes.  On error the helper is killed so the next call restarts.
    """
    global _qwen_proc, _qwen_stderr
    runtime = os.path.abspath(runtime)
    if not os.path.isdir(runtime):
        raise RuntimeError("coopanion runtime dir not found: " + runtime)
    with _qwen_lock:
        proc = _qwen_ensure(runtime)
        try:
            proc.stdin.write(json.dumps({"text": text, "stream": True}, ensure_ascii=False) + "\n")
            proc.stdin.flush()
            total = 0
            while True:
                line = proc.stdout.readline()
                if not line:
                    raise RuntimeError("coopanion helper closed stdout")
                line = line.strip()
                if not line.startswith("{"):
                    continue
                resp = json.loads(line)
                if resp.get("ok") is False:
                    raise RuntimeError(resp.get("error") or "coopanion helper failed")
                event = resp.get("event")
                if event == "chunk":
                    pcm = base64.b64decode(resp.get("pcm") or "")
                    if pcm:
                        total += len(pcm)
                        on_pcm(pcm)
                elif event == "done":
                    return total
                elif resp.get("ok") and not event:
                    raise RuntimeError("unexpected non-stream response from coopanion helper")
        except Exception:
            try:
                proc.kill()
            except OSError:
                pass
            _qwen_proc = None
            if _qwen_stderr is not None:
                try:
                    _qwen_stderr.close()
                except OSError:
                    pass
                _qwen_stderr = None
            raise


_sherpa_tts = None
_sherpa_tts_dir = ""
_sherpa_tts_lock = threading.Lock()


def clean_for_tts(text):
    """Strip Markdown/code formatting that should not be read aloud."""
    s = re.sub(r"```[\s\S]*?```", " 代码已显示在屏幕上。", text or "")
    s = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", s)
    s = re.sub(r"[*`#>_~]", "", s)
    s = re.sub(r"(?m)^\s*[-+]\s+", "", s)
    return re.sub(r"\s+", " ", s).strip()


WAKE_PREFIXES = ("你好小智", "小智小智", "你好肥鱼")


def strip_wake_prefix(text):
    """Drop a leading wake word (ASR may insert commas/spaces between chars)."""
    s = (text or "").strip()
    seps = r"[\s，、。,.!！?？:：;；~～]*"
    for w in WAKE_PREFIXES:
        pat = r"^\s*" + seps.join(re.escape(ch) for ch in w) + seps
        new = re.sub(pat, "", s, count=1)
        if new != s:
            s = new.strip()
            break
    return s.strip()


def synth_sherpa_pcm(text, model_dir):
    """Fast server-side TTS via sherpa-onnx VITS (xiao_ya), resampled to 16 kHz.

    Runs on the voice host CPU (Xeon E-2244G on PCSERVER); no watch synthesis.
    The model directory must contain zh_CN-xiao_ya-medium.onnx / lexicon.txt / tokens.txt.
    """
    global _sherpa_tts, _sherpa_tts_dir
    text = clean_for_tts(text)
    import numpy as np
    import sherpa_onnx

    if not model_dir or not os.path.isdir(model_dir):
        raise RuntimeError("sherpa TTS model dir not found: %r" % (model_dir,))
    with _sherpa_tts_lock:
        if _sherpa_tts is None or _sherpa_tts_dir != model_dir:
            model = os.path.join(model_dir, "zh_CN-xiao_ya-medium.onnx")
            lexicon = os.path.join(model_dir, "lexicon.txt")
            tokens = os.path.join(model_dir, "tokens.txt")
            if not os.path.isfile(model):
                # allow a flat model filename fallback for renamed deployments
                cands = [f for f in os.listdir(model_dir) if f.endswith(".onnx")]
                if not cands:
                    raise RuntimeError("no onnx in sherpa TTS model dir")
                model = os.path.join(model_dir, cands[0])
            cfg = sherpa_onnx.OfflineTtsConfig(
                model=sherpa_onnx.OfflineTtsModelConfig(
                    vits=sherpa_onnx.OfflineTtsVitsModelConfig(
                        model=model, lexicon=lexicon, tokens=tokens,
                    ),
                    num_threads=4,
                    provider="cpu",
                ),
                max_num_sentences=1,
            )
            _sherpa_tts = sherpa_onnx.OfflineTts(cfg)
            _sherpa_tts_dir = model_dir
        # Pitch-match xiao_ya (median F0 ~294 Hz) toward the soft-child reference
        # (median F0 ~333 Hz, ratio ~1.13). Slow generation by the same factor,
        # then resample back down by 1/pitch: duration stays the same, pitch and
        # formants move up. Override with VOICE_TTS_PITCH=1.0 to disable.
        try:
            pitch = float(os.environ.get("VOICE_TTS_PITCH", "1.12"))
        except Exception:
            pitch = 1.12
        pitch = max(0.8, min(1.4, pitch))
        audio = _sherpa_tts.generate(text, 0, 1.0 / pitch)
        sr = int(audio.sample_rate) or int(_sherpa_tts.sampleRate())
        x = np.asarray(audio.samples, dtype=np.float32)
        if x.size == 0:
            return b""
        if abs(pitch - 1.0) > 1e-3:
            n = max(1, int(round(x.size / pitch)))
            x = np.interp(np.linspace(0, x.size - 1, n), np.arange(x.size), x).astype(np.float32)
        if sr != 16000:
            n = max(1, int(round(x.size * 16000.0 / sr)))
            x = np.interp(np.linspace(0, x.size - 1, n), np.arange(x.size), x).astype(np.float32)
        x = np.clip(x, -1.0, 1.0)
        return (x * 32767.0).astype("<i2").tobytes()


def synth_gptsovits_pcm(text, base_url, timeout=180.0):
    """Synthesize via the GPT-SoVITS HTTP worker on the user's PC (PCM16 16k mono bytes)."""
    text = clean_for_tts(text)
    url = (base_url or "").rstrip("/") + "/tts"
    if not base_url:
        raise RuntimeError("gptsovits url not configured")
    body = json.dumps({"text": text}, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        data = resp.read()
    if not data:
        raise RuntimeError("gptsovits returned empty audio")
    return data


def synth_tts_pcm(text, voice="Microsoft Huihui Desktop", backend="sapi", coopanion_runtime="", sherpa_tts_model="", gptsovits_url=""):
    """Synthesize speech and return PCM16 16k mono bytes.

    backend="sapi" uses Windows SAPI; backend="qwen" uses the local
    coopanion-soft-voice runtime (fixed soft-child-design-2 voice in 0.5.10);
    backend="sherpa" uses sherpa-onnx VITS xiao_ya (fast, on voice host).
    """
    if backend == "qwen":
        try:
            return synth_coopanion_pcm(text, coopanion_runtime)
        except Exception as exc:
            # Keep the watch voice usable if the P106/Vulkan runtime crashes or
            # the model is busy: fall back to the fast sherpa voice if present.
            if sherpa_tts_model:
                print("coopanion TTS failed (%s); falling back to sherpa" % str(exc)[:180],
                      flush=True)
                return synth_sherpa_pcm(text, sherpa_tts_model)
            raise
    if backend == "gptsovits":
        try:
            return synth_gptsovits_pcm(text, gptsovits_url)
        except Exception as exc:
            if sherpa_tts_model:
                print("gptsovits TTS failed (%s); falling back to sherpa" % str(exc)[:180], flush=True)
                return synth_sherpa_pcm(text, sherpa_tts_model)
            raise
    if backend == "sherpa":
        return synth_sherpa_pcm(text, sherpa_tts_model)
    if backend == "none":
        # Text-only reply: the watch will synthesize speech locally.
        return b""
    return _synth_sapi_pcm(text, voice)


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


def is_usable_transcript(transcript, engine):
    """True when ASR produced real text rather than a placeholder/failure string.

    ``transcribe`` returns Chinese parenthesised placeholders for a missing
    model, an ASR failure or silence.  In DSH mode those must never be sent to
    a real conversation.
    """
    text = (transcript or "").strip()
    if not text:
        return False
    if engine in ("fallback", "error"):
        return False
    if text.startswith("（"):
        return False
    # Reject ASR garbage from short noise bursts: punctuation-only strings,
    # one-character results, single-character repeats ("嗯嗯嗯") and pure fillers.
    core = "".join(
        ch for ch in text
        if ch not in " \t\r\n。，、？！；：,.!?;:…~～“”‘’\"'（）()[]【】-—"
    )
    if len(core) < 2:
        return False
    if len(set(core)) == 1 and len(core) <= 3:
        return False
    fillers = set("嗯啊哦呃额唔哈嗨喂呀咦呐")
    if all(ch in fillers for ch in core):
        return False
    return True


def make_reply(transcript, llm_url="", llm_api_key="", llm_model="gpt-4o-mini"):
    """Generate a reply text.

    If llm_url is configured (OpenAI-compatible base URL or full /chat/completions URL),
    call it with urllib; otherwise (or on failure) return a short local placeholder reply.
    """
    t = (transcript or "").strip()
    if llm_url:
        try:
            base = llm_url.rstrip("/")
            url = base if base.endswith("/chat/completions") else base + "/chat/completions"
            payload = {
                "model": llm_model or "gpt-4o-mini",
                "messages": [
                    {"role": "system", "content": "你是一个手表语音助手，请用简短中文回复。"},
                    {"role": "user", "content": t},
                ],
                "temperature": 0.5,
            }
            headers = {"Content-Type": "application/json"}
            if llm_api_key:
                headers["Authorization"] = "Bearer " + llm_api_key
            req = urllib.request.Request(url, data=json.dumps(payload).encode("utf-8"), headers=headers)
            with urllib.request.urlopen(req, timeout=30) as r:
                data = json.loads(r.read().decode("utf-8"))
            content = data["choices"][0]["message"]["content"].strip()
            if content:
                return content
        except Exception as e:
            print("LLM call failed, using placeholder:", e, file=sys.stderr)
    if t and not t.startswith("（"):
        return "我听到你说：" + t[:60] + "。这是本地服务器生成的回复。"
    return "我已收到你的语音。这是本地服务器合成的语音回复。"


if __name__ == "__main__":
    text = sys.argv[1] if len(sys.argv) > 1 else "你好，我是手表助理，语音链路已经打通。"
    pcm = synth_tts_pcm(text)
    print("tts pcm bytes:", len(pcm), "seconds:", len(pcm) / 32000.0)
