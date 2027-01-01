#!/usr/bin/env python3
"""Offline Chinese ASR wrapper for the voice gateway (sherpa-onnx).

The public surface is unchanged: ``SenseVoiceAsr(model_dir, num_threads=2)`` and
``transcribe(pcm16k_bytes) -> (text, engine)`` so ``server.py`` keeps calling it
with only the model directory.

Two model layouts are recognised automatically from the files in ``model_dir``:

* **X-ASR zipformer transducer** (``encoder-*.onnx`` + ``decoder-*.onnx`` +
  ``joiner-*.onnx`` + ``tokens.txt``).  When ``hotwords.txt`` and/or
  ``bpe.vocab`` sit next to the model files, decoding switches to
  ``modified_beam_search`` with contextual biasing for the watch vocabulary
  (``hotwords.txt`` uses the sherpa ``<space separated chars> :score`` format).
* **SenseVoice** (``model.int8.onnx`` or ``model.onnx`` + ``tokens.txt``) —
  the previous default, kept as-is for rollback.

Output passes through ``normalize_transcript`` for a small, deterministic set
of domain fixes (brand/name variants, watch command nouns).  It does not call
any network service and adds no measurable latency.
"""
from __future__ import annotations

import glob
import os
import re
import threading

# Whisper-style model kinds exposed via the ``engine`` field of transcribe().
ENGINE_SENSEVOICE = "sensevoice"
ENGINE_X_ASR = "x-asr"

HOTWORDS_FILENAME = "hotwords.txt"
BPE_VOCAB_FILENAME = "bpe.vocab"


def detect_model_kind(model_dir):
    """Return ``"x-asr"`` or ``"sensevoice"`` for a model directory.

    X-ASR wins when a complete transducer trio is present; otherwise a
    SenseVoice model file is required.  Raises FileNotFoundError when neither
    layout is usable so server.py can fall back to Vosk cleanly.
    """
    enc = sorted(glob.glob(os.path.join(model_dir, "encoder-*.int8.onnx"))) + sorted(
        glob.glob(os.path.join(model_dir, "encoder-*.onnx"))
    )
    dec = sorted(glob.glob(os.path.join(model_dir, "decoder-*.onnx")))
    joi = sorted(glob.glob(os.path.join(model_dir, "joiner-*.int8.onnx"))) + sorted(
        glob.glob(os.path.join(model_dir, "joiner-*.onnx"))
    )
    if enc and dec and joi and os.path.exists(os.path.join(model_dir, "tokens.txt")):
        return ENGINE_X_ASR
    for name in ("model.int8.onnx", "model.onnx"):
        if os.path.exists(os.path.join(model_dir, name)):
            return ENGINE_SENSEVOICE
    raise FileNotFoundError(
        "No sherpa-onnx ASR model found in %s (need X-ASR encoder/decoder/joiner or SenseVoice model*.onnx)"
        % model_dir
    )


# ---------------------------------------------------------------------------
# Deterministic transcript cleanup
# ---------------------------------------------------------------------------
# Only forms observed in real gateway logs / evaluation runs are listed.  Every
# rule is context-guarded where the misspelling is also a valid everyday word
# (e.g. 绘画, 猫粮, 小万, "deep learning").
_DEEPSEEK_RE = re.compile(
    r"(?i)(?<![A-Za-z])deep(?:[\s\-_]*)"
    r"(?:sick|seek|seak|sec|sea|seat|sik|sic|spsy|ipsy|psy|eek|eap|c|s|t|k|p)"
    r"(?![A-Za-z])"
)
_WAN_RE = re.compile(r"小[万婉晚](?=[，,、。.!！?？\s]|发|帮|给|在|呀|啊|呢|吧|$)")
_VITRUM_RE = re.compile(r"(?:韦特罗姆|韦特鲁姆|维特罗姆|维特如姆|维特鲁母|韦特鲁母|维德鲁姆|维特露姆)")
_ATOM_RE = re.compile(r"智囊原子|智能原字|智障原子")
_DND_RE = re.compile(r"(?:污染|误扰|误导|雾扰|物扰|勿饶)模式")
_SESSION_LIST_RE = re.compile(r"(?:绘画|绘话|会外|混外|婚外|回画|会话)(列表)")
_SESSION_NEW_RE = re.compile(r"新建(一个|个)?(?:绘画|绘话|会外|混外|婚外)")
_CATGIRL_RE = re.compile(r"(一只|变成|变成一只)猫[鸟粮]")
_INVINCIBLE_RE = re.compile(r"(?:[5五](?:敌|迪)|无迪|无笛|无敌)少[侠霞]")
_TIAN_RE = re.compile(r"(?:全|天|甜|田)小班")
_STARFIELD_RE = re.compile(r"(?:心际|星迹|星际)拓荒|星际拓慌|星纪拓荒")
_PLAY_RE = re.compile(r"拓荒丸(?=什么)")
_TIMER_RE = re.compile(r"(?<!规)定时期|定时汽")
_TIMERQI_RE = re.compile(r"计时气(?=器|$)")
_WETLAND_RE = re.compile(r"实地公园|失地公园|湿的公园")
_OPEN_RE = re.compile(r"^(来开|那开)(?=勿扰|手电|蓝牙|设置|闹钟|计时器|亮|音量|消息|会话)")


def normalize_transcript(text):
    """Apply deterministic, low-risk domain fixes to ASR output.

    The rules only rewrite forms that are (a) not valid words or (b) valid words
    only in contexts that mean something else in the watch assistant.  They do
    not attempt general homophone correction.
    """
    t = text or ""
    if not t:
        return t
    t = _DEEPSEEK_RE.sub("DeepSeek", t)
    t = _VITRUM_RE.sub("维特鲁姆", t)
    t = _ATOM_RE.sub("智能原子", t)
    t = _DND_RE.sub("勿扰模式", t)
    t = _SESSION_LIST_RE.sub(r"会话\1", t)
    t = _SESSION_NEW_RE.sub(r"新建\1会话", t)
    t = _CATGIRL_RE.sub(r"\1猫娘", t)
    t = _INVINCIBLE_RE.sub("无敌少侠", t)
    t = _TIAN_RE.sub("田小班", t)
    t = _STARFIELD_RE.sub("星际拓荒", t)
    t = _PLAY_RE.sub("拓荒玩", t)
    t = _TIMER_RE.sub("定时器", t)
    t = _TIMERQI_RE.sub("计时器", t)
    t = _WETLAND_RE.sub("湿地公园", t)
    t = _OPEN_RE.sub("打开", t)
    t = _WAN_RE.sub("小腕", t)
    return t


class SenseVoiceAsr:
    def __init__(
        self,
        model_dir: str,
        num_threads: int = 2,
        language: str = "zh",
        hotwords_file: str | None = None,
        hotwords_score: float = 2.0,
    ):
        import sherpa_onnx

        self._lock = threading.Lock()
        self.model_dir = model_dir
        self.language = language or "zh"
        self.engine = detect_model_kind(model_dir)
        self.model_kind = self.engine
        tokens = os.path.join(model_dir, "tokens.txt")
        if not os.path.exists(tokens):
            raise FileNotFoundError("ASR tokens.txt not found in %s" % model_dir)
        self.hotwords_file = ""
        self.hotwords_score = float(hotwords_score)
        self.decoding_method = "greedy_search"
        self.model_path = ""

        if self.engine == ENGINE_X_ASR:
            enc = sorted(glob.glob(os.path.join(model_dir, "encoder-*.int8.onnx"))) or sorted(
                glob.glob(os.path.join(model_dir, "encoder-*.onnx"))
            )
            dec = sorted(glob.glob(os.path.join(model_dir, "decoder-*.onnx")))
            joi = sorted(glob.glob(os.path.join(model_dir, "joiner-*.int8.onnx"))) or sorted(
                glob.glob(os.path.join(model_dir, "joiner-*.onnx"))
            )
            self.model_path = enc[0]
            hw = hotwords_file if hotwords_file is not None else os.path.join(model_dir, HOTWORDS_FILENAME)
            if hw and os.path.exists(hw):
                self.hotwords_file = hw
                self.decoding_method = "modified_beam_search"
            else:
                self.hotwords_file = ""
            bpe = os.path.join(model_dir, BPE_VOCAB_FILENAME)
            kwargs = dict(
                num_threads=max(1, int(num_threads)),
                sample_rate=16000,
                feature_dim=80,
                decoding_method=self.decoding_method,
                max_active_paths=4,
                blank_penalty=0.0,
                debug=False,
            )
            if self.hotwords_file:
                kwargs.update(
                    hotwords_file=self.hotwords_file,
                    hotwords_score=self.hotwords_score,
                )
                if os.path.exists(bpe):
                    kwargs.update(modeling_unit="bpe", bpe_vocab=bpe)
                else:
                    kwargs.update(modeling_unit="cjkchar")
            # The BPE vocab loader on Windows needs an ASCII/relative path, so
            # construct the recogniser from inside the (possibly non-ASCII)
            # model directory.  This runs once during gateway startup.
            cwd = os.getcwd()
            try:
                os.chdir(model_dir)
                try:
                    self.recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
                        encoder=os.path.basename(enc[0]),
                        decoder=os.path.basename(dec[0]),
                        joiner=os.path.basename(joi[0]),
                        tokens="tokens.txt",
                        **{k: (os.path.basename(v) if isinstance(v, str) and os.path.isabs(v) else v)
                           for k, v in kwargs.items()},
                    )
                except Exception as exc:  # hotwords are an optimisation, never a hard failure
                    if not self.hotwords_file:
                        raise
                    print("ASR: hotwords disabled (%s); retrying greedy decoding" % str(exc)[:160], flush=True)
                    self.hotwords_file = ""
                    self.decoding_method = "greedy_search"
                    self.recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
                        encoder=os.path.basename(enc[0]),
                        decoder=os.path.basename(dec[0]),
                        joiner=os.path.basename(joi[0]),
                        tokens="tokens.txt",
                        num_threads=max(1, int(num_threads)),
                        sample_rate=16000,
                        feature_dim=80,
                        decoding_method="greedy_search",
                        debug=False,
                    )
            finally:
                os.chdir(cwd)
        else:
            model_path = next(
                (p for p in (os.path.join(model_dir, "model.int8.onnx"), os.path.join(model_dir, "model.onnx"))
                 if os.path.exists(p)),
                None,
            )
            if not model_path:
                raise FileNotFoundError("SenseVoice model not found in %s" % model_dir)
            self.model_path = model_path
            self.recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
                model=model_path,
                tokens=tokens,
                num_threads=max(1, int(num_threads)),
                use_itn=True,
                language=self.language,
                debug=False,
            )

    def transcribe(self, pcm16k: bytes):
        """Return (text, engine). Input: 16 kHz mono PCM16 bytes."""
        import numpy as np

        if not pcm16k or len(pcm16k) < 2:
            return "", self.engine
        samples = np.frombuffer(pcm16k, dtype=np.int16).astype(np.float32) / 32768.0
        with self._lock:
            stream = self.recognizer.create_stream()
            stream.accept_waveform(16000, samples)
            self.recognizer.decode_stream(stream)
            text = stream.result.text.strip()
        return normalize_transcript(text), self.engine
