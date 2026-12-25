#!/usr/bin/env python3
"""Server-side voice pipeline helpers for the mock gateway.

Pipeline: optional Vosk ASR -> simple local reply generator -> TTS -> PCM16 16k.
TTS backends: Windows SAPI (default) or the local coopanion-soft-voice Qwen3-TTS
runtime.  This is still an MVP: there is no real LLM here (canned reply), and
Vosk is optional.
"""
import array
import json
import os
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


def synth_tts_pcm(text, voice="Microsoft Huihui Desktop", backend="sapi", coopanion_runtime=""):
    """Synthesize speech and return PCM16 16k mono bytes.

    backend="sapi" uses Windows SAPI; backend="qwen" uses the local
    coopanion-soft-voice runtime (fixed soft-child-design-2 voice in 0.5.10).
    """
    if backend == "qwen":
        return synth_coopanion_pcm(text, coopanion_runtime)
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
