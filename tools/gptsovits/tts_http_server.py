# -*- coding: utf-8 -*-
r"""泉海参 GPT-SoVITS 本地 HTTP TTS 服务（供 PCSERVER 手表语音网关调用）。

用法（PCSERVER，端口默认 18801）：
  D:\GPT-SoVITS\venv\Scripts\python.exe tts_http_server.py --port 18801

接口：
  GET  /health   -> {"ok": true, "loaded": true, "error": ""}
  POST /tts      -> 请求 JSON {"text": "要合成的中文台词"}，返回 16 kHz 单声道 PCM16 原始字节
                    Content-Type: application/octet-stream；错误返回 JSON + 5xx。
                    可选字段："emotion"/"temp"/"top_p"/"top_k"（默认与 free_try.py 一致）。
                    流式请求 {"stream": true} 在当前构建中默认禁用（ENABLE_STREAMING=False，
                    返回 HTTP 400）：P106 上 decode_streaming 分块实测更慢且易触发显存/OOM 风险。
                    网关通过逐句调用本接口 + 精确文本 PCM 缓存实现重叠。

与旧版 (tts_http_server.py.bak-orig-20261230) 的关系：权重、参考音频、文本改写、C_mid 采样参数、
6dB 高频柔化、16k PCM16 输出格式全部不变。只做了工程层优化：
  1. 参考音频/提示文本特征（SSL+tokenizer 语义、phones/BERT、参考 spectrogram）一次性缓存；
  2. 目标文本 phones/BERT 精确文本缓存；
  3. 精确文本 PCM 缓存（有界 LRU），用于固定回复/预热复用；
  4. 流式代码保留但默认禁用（仅实验用，见上）；
  5. 禁用 P106 上实测严重变慢的 torch_static_cuda_graph（CUDAGraph=0）。
"""
import argparse
import collections
import json
import math
import os
import re
import sys
import threading
import time
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from types import SimpleNamespace

import numpy as np

SRC = r"D:\GPT-SoVITS\src"
if SRC not in sys.path:
    sys.path.insert(0, SRC)
os.chdir(SRC)

# inference_webui imports auto-load whatever weight.json points at; make sure the
# module-level import loads the current default weights instead of a deleted experiment.
os.environ.setdefault("gpt_path", r"D:\GPT-SoVITS\weights\fix2ft_sfxclean-e2.ckpt")
os.environ.setdefault("sovits_path", r"D:\GPT-SoVITS\weights\quanhaishen_cl208_e3_s624.pth")
# P106-090 (6.1) 实测：启用 AR 加速后 decode 0.48s -> 6.8s，必须走普通推理。
os.environ["CUDAGraph"] = "0"
# tqdm 进度条不再刷 tts.log（每条请求数百次 stderr 写入）。
os.environ.setdefault("TQDM_DISABLE", "1")

import torch  # noqa: E402
import soundfile as sf  # noqa: E402
from tools.i18n.i18n import I18nAuto  # noqa: E402
from GPT_SoVITS.inference_webui import change_gpt_weights, change_sovits_weights, get_tts_wav  # noqa: E402
import GPT_SoVITS.inference_webui as iw  # noqa: E402

# tqdm 进度条会把每次 AR 循环的数百次刷新写进 tts.log；纯日志噪音，直接关掉。
try:
    import GPT_SoVITS.AR.models.t2s_model as _t2s_mod  # noqa: E402
    _t2s_mod.tqdm = lambda it=None, *a, **k: it
except Exception:
    pass

i18n = I18nAuto()
CLEAN = r"D:\GPT-SoVITS\refs_clean"
REFS = {
    "neutral": (CLEAN + r"\tone_neutral.wav", "继承了神龙血脉的龙族,也天生就是被选中的战士。"),
    "happy": (CLEAN + r"\tone_happy.wav", "就是因为弄了这个,最近好多人都在问我是不是AI。"),
    "excited": (CLEAN + r"\tone_excited.wav", "好强啊他比载龙还要强"),
    "angry": (CLEAN + r"\tone_angry.wav", "宝宝已经跌到五级了,只用一口喝八千水。"),
    "gentle": (CLEAN + r"\tone_gentle.wav", "吃吧,吃完睡觉去。"),
    "coquettish": (CLEAN + r"\tone_coquettish.wav", "好的,从现在开始我就是一只猫娘喵。"),
    "sad": (CLEAN + r"\tone_sad.wav", "没有人能打了,吃饭已经没有意义了。"),
    "surprised": (CLEAN + r"\tone_surprised.wav", "那它跟复仇有什么关系呢?哦,这是高级的复仇。"),
    "question": (CLEAN + r"\tone_question.wav", "这个性格是根据什么决定的呀?"),
    "tease": (CLEAN + r"\tone_tease.wav", "每周3%是高利贷吧。"),
    # 英文单字母（A B C D E F G）用含 Happy 的原句参考：两轮对照 sv t3 .788->.806、t4 .777->.832，OVRL 同步更高
    "english": (CLEAN + r"\english_happy.wav", "好像也不需要那么久。开心的时候说Happy Happy Happy!那肯定是我自己说的呀。"),
}
LETTER_RE = re.compile(r"(?<![A-Za-z])[A-Za-z](?![A-Za-z])")

def _pick_emotion(text, emo):
    emo = _norm_emotion(emo)
    if emo == "neutral":
        ov = _REF_OVERRIDE.get(text or "")
        if ov:
            return _norm_emotion(ov)
        if len(LETTER_RE.findall(text or "")) >= 2:
            return "english"
    return emo
ALIAS = {"1": "neutral", "2": "happy", "3": "excited", "4": "angry", "5": "gentle",
         "6": "coquettish", "7": "sad", "8": "surprised", "9": "question", "10": "tease"}
DEF_GPT = r"D:\GPT-SoVITS\weights\fix2ft_sfxclean-e2.ckpt"
DEF_SOVITS = r"D:\GPT-SoVITS\weights\quanhaishen_cl208_e3_s624.pth"
DNSMOS_DIR = os.environ.get("GPT_DNSMOS_DIR", r"D:\GPT-SoVITS\dnsmos")
BEST_OF = max(1, int(os.environ.get("GPT_BEST_OF", "2")))
EARLY_STOP_SCORE = float(os.environ.get("GPT_EARLY_STOP_SCORE", "1.26"))
EARLY_STOP_SV = float(os.environ.get("GPT_EARLY_STOP_SV", "0.81"))
ONLINE_DNSMOS = os.environ.get("GPT_ONLINE_DNSMOS", "0") == "1"
AI_FIX = lambda t: re.sub(r"(?i)(?<![A-Za-z])AI(?![A-Za-z])", "诶艾", t)
DEFAULT_REWRITES = [("集火", "集中火力"), ("等一下", "等等"), ("不是吧", "不会吧")]

# 流式默认：32 token ≈ 0.64s 音频一个块；overlap 4 token 做 SOLA 拼接。
# 流式实验：P106 上 decode_streaming 分块总耗时明显变慢，且需要额外的 no_grad 保护，
# 当前生产默认禁用（仅保留非流式整段路径）。
ENABLE_STREAMING = False
STREAM_CHUNK_TOKENS = 32
STREAM_OVERLAP_TOKENS = 4
STREAM_CACHE_CHUNK = 6400  # 0.2s @16k PCM16，命中缓存时按此大小分块返回

PCM_CACHE_MAX_ENTRIES = 128
PCM_CACHE_MAX_BYTES = 32 * 1024 * 1024

_synth_lock = threading.Lock()
_loaded = {"ok": False, "error": ""}
_prompt_cache = {}
_text_cache = {}
_REF_OVERRIDE = {}
_pcm_cache = collections.OrderedDict()
_pcm_cache_bytes = 0
_pcm_cache_hits = 0
_pcm_cache_misses = 0


def apply_rewrites(t):
    t = AI_FIX(t or "")
    for a, b in DEFAULT_REWRITES:
        t = t.replace(a, b)
    return t


def hf_shelf(audio, sr, gain_db=-6.0, cut=8000.0):
    """整段 zero-phase 高频柔化（与旧版逐字节一致），供非流式路径使用。"""
    y = np.asarray(audio)
    if np.issubdtype(y.dtype, np.integer):
        y = y.astype(np.float32) / 32768.0
    else:
        y = y.astype(np.float32)
        if float(np.abs(y).max(initial=0.0)) > 2.0:
            y = y / 32768.0
    if y.ndim > 1:
        y = y.mean(axis=1)
    if not gain_db:
        return y
    f = np.fft.rfftfreq(len(y), 1.0 / sr)
    g = np.ones_like(f)
    lo = cut * 0.6
    hi = cut * 1.5
    tr = (f >= lo) & (f < hi)
    g[tr] = np.linspace(1.0, 10 ** (gain_db / 20.0), int(tr.sum()))
    g[f >= hi] = 10 ** (gain_db / 20.0)
    return np.fft.irfft(np.fft.rfft(y) * g, len(y)).astype(np.float32)


def resample_to_16k(y, sr):
    """抗混叠下采样到 16 kHz（polyphase FIR 低通；旧版 np.interp 会把 8–16k 折叠成混叠噪声）。"""
    y = np.asarray(y, dtype=np.float32)
    if sr == 16000:
        return y
    from math import gcd
    from scipy.signal import resample_poly
    sr = int(sr)
    g = gcd(sr, 16000)
    return resample_poly(y, 16000 // g, sr // g).astype(np.float32)


class _ShelfStream:
    """把 hf_shelf 的 -6dB/8kHz zero-phase 频率响应写成线性相位 FIR，流式逐块处理。

    与整段 FFT 版本在通带/阻带响应一致（同一组频率采样点->FIR 抽取），
    通过 scipy.signal.lfilter 维护滤波状态，输出样本数与输入相同（无额外延迟/拖尾）。
    """

    def __init__(self, sr=32000, gain_db=-6.0, cut=8000.0, ntaps=1025):
        self.sr = int(sr)
        self.gain_db = float(gain_db)
        self.cut = float(cut)
        nfft = 16384
        f = np.fft.rfftfreq(nfft, 1.0 / self.sr)
        g = np.ones_like(f)
        lo = self.cut * 0.6
        hi = self.cut * 1.5
        tr = (f >= lo) & (f < hi)
        g[tr] = np.linspace(1.0, 10 ** (self.gain_db / 20.0), int(tr.sum()))
        g[f >= hi] = 10 ** (self.gain_db / 20.0)
        full = np.fft.irfft(g, nfft)
        d = ntaps // 2
        self.h = np.concatenate([full[-d:], full[:d + 1]]).astype(np.float32)
        self.d = int(d)
        self.pending = np.zeros(0, dtype=np.float32)
        self.total_in = 0
        self.total_out = 0
        try:
            from scipy.signal import lfilter
            self._lfilter = lfilter
        except Exception:
            self._lfilter = None
        self.zi = np.zeros(len(self.h) - 1, dtype=np.float32) if self._lfilter is not None else None

    def _fir(self, x):
        if self._lfilter is not None:
            y, self.zi = self._lfilter(self.h, np.array([1.0], dtype=np.float32), x, zi=self.zi)
            return y.astype(np.float32, copy=False)
        # numpy fallback: valid direct convolution (slow, only if scipy missing)
        return np.convolve(x, self.h, mode="full").astype(np.float32)

    def process(self, x):
        x = np.asarray(x, dtype=np.float32).reshape(-1)
        if x.size == 0:
            return x
        self.total_in += x.size
        y = self._fir(x)
        if self._lfilter is None:
            # np.convolve full length: prefix d samples are pre-ringing that lfilter
            # keeps in state; emulate by aligning current output offset.
            pad = self.d
            # causal stream emulation (only used as fallback)
            if self.pending.size:
                y = np.concatenate([self.pending, y[pad:]])
            else:
                y = y[pad:]
        elif self.pending.size:
            y = np.concatenate([self.pending, y])
        n_emit = self.total_in - self.d - self.total_out
        if n_emit <= 0:
            self.pending = y
            return np.zeros(0, dtype=np.float32)
        out = y[:n_emit]
        self.pending = y[n_emit:]
        self.total_out += n_emit
        return out

    def flush(self):
        if self.total_in == 0:
            return np.zeros(0, dtype=np.float32)
        if self._lfilter is not None:
            y, self.zi = self._lfilter(self.h, np.array([1.0], dtype=np.float32),
                                       np.zeros(self.d, dtype=np.float32), zi=self.zi)
            y = y.astype(np.float32, copy=False)
        else:
            y = np.zeros(self.d, dtype=np.float32)
        self.total_in += self.d
        if self.pending.size:
            y = np.concatenate([self.pending, y])
        n_emit = self.total_in - self.d - self.total_out
        if n_emit <= 0:
            self.pending = y
            return np.zeros(0, dtype=np.float32)
        out = y[:n_emit]
        self.pending = y[n_emit:]
        self.total_out += n_emit
        return out


class _PcmPostProc:
    """32k float chunk -> (int16 量化 -> 6dB shelf -> 16k 降采样 -> int16 bytes)。"""

    def __init__(self, sr=32000):
        self.sr = int(sr)
        self.shelf = _ShelfStream(sr=self.sr, gain_db=-6.0, cut=8000.0)
        self.total_in = 0
        self.ratio = 16000.0 / float(self.sr)

    @staticmethod
    def _pcm(y16):
        if y16.size == 0:
            return b""
        return (np.clip(y16, -1.0, 1.0) * 32767.0).astype("<i2").tobytes()

    def process(self, a32):
        a32 = np.asarray(a32, dtype=np.float32).reshape(-1)
        if a32.size == 0:
            return b""
        # 与旧版整段路径一致：先量化到 int16，再转回 float 做 shelf。
        a32 = np.clip(a32, -1.0, 1.0)
        q = (a32 * 32767.0).astype(np.int16)
        x = q.astype(np.float32) / 32768.0
        y = self.shelf.process(x)
        if self.sr == 16000:
            y16 = y
        else:
            # 32k->16k：旧版 np.interp 近似隔点抽样；这里用全局相位隔点抽样，边界连续。
            start = self.total_in % 2
            y16 = y[start::2]
            self.total_in += y.size
        peak = float(np.abs(y16).max(initial=0.0)) if y16.size else 0.0
        if peak > 0.98:
            y16 = y16 * (0.98 / peak)
        return self._pcm(y16)

    def flush(self):
        y = self.shelf.flush()
        if y.size == 0:
            return b""
        if self.sr == 16000:
            y16 = y
        else:
            start = self.total_in % 2
            y16 = y[start::2]
            self.total_in += y.size
        peak = float(np.abs(y16).max(initial=0.0)) if y16.size else 0.0
        if peak > 0.98:
            y16 = y16 * (0.98 / peak)
        return self._pcm(y16)


def _finalize_full_pcm(audio_int16, sr):
    """旧版整段后处理：hf_shelf -> peak -> 16k -> PCM16 bytes。"""
    audio = hf_shelf(audio_int16, sr, gain_db=-6.0)
    audio = np.asarray(audio, dtype=np.float32)
    peak = float(np.abs(audio).max(initial=0.0))
    if peak > 0.98:
        audio = audio * (0.98 / peak)
    y16 = resample_to_16k(audio, sr)
    return (np.clip(y16, -1.0, 1.0) * 32767.0).astype("<i2").tobytes(), len(y16)


def load_models(gpt_path, sovits_path):
    t0 = time.time()
    change_gpt_weights(gpt_path)
    sw = change_sovits_weights(sovits_path)
    if hasattr(sw, "__iter__") and not isinstance(sw, (str, bytes)):
        for _ in sw:
            pass
    _loaded["ok"] = True
    print("models loaded in %.1fs" % (time.time() - t0), flush=True)


def _norm_emotion(emotion):
    emo = ALIAS.get(str(emotion), str(emotion))
    return emo if emo in REFS else "neutral"


_EMO_EXCITED = re.compile(r"(哈哈|嘿嘿|好耶|太棒|太好了|真棒|开心|高兴|兴奋|超喜欢|超级|哇|耶|赞)")
_EMO_GENTLE = re.compile(r"(休息|慢慢|别着急|没关系|辛苦|陪着你|抱抱|晚安|乖)")
_EMO_HAPPY = re.compile(r"(谢谢|感谢|你好|您好|早上好|早安|晚上好|欢迎回来)")
_EMO_QUESTION = re.compile(r"(吗|呢)\s*[?？]?$")


def detect_emotion(text):
    """按回复文本粗选参考语气（仅在请求 emotion=auto/未指定时使用）。"""
    t = (text or "").strip()
    if not t:
        return "neutral"
    if ("？" in t) or ("?" in t) or re.search(r"[吗呢]\s*[。.!！]?$", t):
        return "question"
    if _EMO_EXCITED.search(t) or ("！" in t or "!" in t) and re.search(r"[好棒喜欢谢开心高兴爱]", t):
        return "excited"
    if _EMO_HAPPY.search(t):
        return "happy"
    if _EMO_GENTLE.search(t):
        return "gentle"
    return "neutral"


def _get_prompt_bundle(emo):
    """缓存参考音频+提示文本特征（等价于 get_tts_wav 每次重算的部分）。"""
    emo = _norm_emotion(emo)
    key = (emo, iw.version, iw.model_version)
    b = _prompt_cache.get(key)
    if b is not None:
        return b
    ref, ref_text = REFS[emo]
    prompt_text = apply_rewrites(ref_text).strip("\n")
    if prompt_text[-1] not in iw.splits:
        prompt_text += "。"
    lang = iw.dict_language[i18n("中文")]
    zero_wav = np.zeros(int(iw.hps.data.sampling_rate * 0.3),
                        dtype=np.float16 if iw.is_half else np.float32)
    zero_wav_torch = torch.from_numpy(zero_wav)
    if iw.is_half:
        zero_wav_torch = zero_wav_torch.half().to(iw.device)
    else:
        zero_wav_torch = zero_wav_torch.to(iw.device)
    t_ref = time.time()
    with torch.no_grad():
        wav16k = iw.load_audio_gpu(ref, 16000, iw.device, match_librosa=True)
        if wav16k.shape[-1] > 160000 or wav16k.shape[-1] < 48000:
            raise OSError("参考音频在3~10秒范围外，请更换！")
        if iw.is_half:
            wav16k = wav16k.half().to(iw.device)
        else:
            wav16k = wav16k.to(iw.device)
        wav16k = torch.cat([wav16k, zero_wav_torch])
        ssl_content = iw.ssl_model.model(wav16k.unsqueeze(0))["last_hidden_state"].transpose(1, 2)
        codes = iw.vq_model.extract_latent(ssl_content)
        prompt_semantic = codes[0, 0]
        prompt = prompt_semantic.unsqueeze(0).to(iw.device)
    phones1, bert1, norm_text1 = iw.get_phones_and_bert(prompt_text, lang, iw.version)
    is_v2pro = iw.model_version in {"v2Pro", "v2ProPlus"}
    if is_v2pro and getattr(iw, "sv_cn_model", None) is None:
        iw.init_sv_cn()
    refers = []
    sv_emb = []
    for path in (ref, REFS["neutral"][0]):
        try:
            refer, audio_tensor = iw.get_spepc(iw.hps, str(path), iw.dtype, iw.device, is_v2pro)
            refers.append(refer)
            if is_v2pro:
                sv_emb.append(iw.sv_cn_model.compute_embedding3(audio_tensor))
        except Exception:
            traceback.print_exc()
    if not refers:
        refer, audio_tensor = iw.get_spepc(iw.hps, ref, iw.dtype, iw.device, is_v2pro)
        refers = [refer]
        if is_v2pro:
            sv_emb = [iw.sv_cn_model.compute_embedding3(audio_tensor)]
    b = {
        "prompt": prompt,
        "phones1": phones1,
        "bert1": bert1,
        "refers": refers,
        "sv_emb": sv_emb if is_v2pro else None,
        "is_v2pro": is_v2pro,
        "ref": ref,
        "ref_text": prompt_text,
        "zero_wav": zero_wav_torch,
        "norm_text1": norm_text1,
    }
    _prompt_cache[key] = b
    print("prompt bundle cached (%s, %.3fs)" % (emo, time.time() - t_ref), flush=True)
    return b


def _get_text_features(seg, lang, cache=True):
    key = (seg, lang, iw.version, iw.model_version)
    if cache:
        v = _text_cache.get(key)
        if v is not None:
            return v
    v = iw.get_phones_and_bert(seg, lang, iw.version)
    if cache:
        if len(_text_cache) >= 512:
            _text_cache.clear()
        _text_cache[key] = v
    return v


def _prepare_segments(text):
    """与 get_tts_wav(how_to_cut="按标点符号切"/"不切") 一致的目标文本切分。"""
    if len(text) > 40:
        text = iw.cut5(text)
    while "\n\n" in text:
        text = text.replace("\n\n", "\n")
    texts = text.split("\n")
    texts = iw.process_text(texts)
    texts = iw.merge_short_text_in_array(texts, 5)
    out = []
    for seg in texts:
        if len(seg.strip()) == 0:
            continue
        if seg[-1] not in iw.splits:
            seg += "。"
        out.append(seg)
    return out


def _ar_panel(bundle, phones2, bert2, temp, top_p, top_k):
    all_ids = torch.LongTensor(bundle["phones1"] + phones2).to(iw.device)
    bert = torch.cat([bundle["bert1"], bert2], 1).to(iw.device)
    with torch.no_grad():
        pred_semantic, idx = iw.t2s_model.model.infer_panel(
            all_ids.unsqueeze(0),
            torch.tensor([all_ids.shape[-1]], dtype=torch.long, device=iw.device),
            bundle["prompt"],
            bert.unsqueeze(0),
            top_k=int(top_k), top_p=float(top_p), temperature=float(temp),
            early_stop_num=iw.hz * iw.max_sec,
            repetition_penalty=1.35,
        )
    return pred_semantic, idx, all_ids, bert


def _synth_raw_full(text_used, emo, temp, top_p, top_k):
    """整段合成（等价 get_tts_wav 的 v2 路径），返回 (sr, int16 audio at sr)。"""
    bundle = _get_prompt_bundle(emo)
    lang = iw.dict_language[i18n("中文")]
    audio_opt = []
    for seg in _prepare_segments(text_used):
        phones2, bert2, _norm = _get_text_features(seg, lang)
        pred_semantic, idx, _all_ids, _bert = _ar_panel(bundle, phones2, bert2, temp, top_p, top_k)
        codes = pred_semantic[:, -idx:].unsqueeze(0)
        audio = iw.vq_model.decode(
            codes, torch.LongTensor(phones2).to(iw.device).unsqueeze(0),
            bundle["refers"], speed=1.0,
            sv_emb=bundle["sv_emb"] if bundle.get("is_v2pro") else None,
        )[0][0]
        max_audio = torch.abs(audio).max()
        if max_audio > 1:
            audio = audio / max_audio
        audio_opt.append(audio)
        audio_opt.append(bundle["zero_wav"])
    audio_opt = torch.cat(audio_opt, 0)
    sr = 32000
    return sr, (audio_opt.cpu().detach().numpy() * 32767).astype(np.int16)


def _sola(audio_fragments, overlap_len, search_len=320):
    """与 GPT_SoVITS/TTS_infer_pack/TTS.py 的 sola_algorithm 相同（去掉 print）。"""
    import torch.nn.functional as F
    dtype = audio_fragments[0].dtype
    for i in range(len(audio_fragments) - 1):
        f1 = audio_fragments[i].float()
        f2 = audio_fragments[i + 1].float()
        w1 = f1[-overlap_len:]
        w2 = f2[:overlap_len + search_len]
        corr_norm = F.conv1d(w2.view(1, 1, -1), w1.view(1, 1, -1)).view(-1)
        corr_den = F.conv1d(w2.view(1, 1, -1) ** 2, torch.ones_like(w1).view(1, 1, -1)).view(-1) + 1e-8
        idx = (corr_norm / corr_den.sqrt()).argmax()
        f1_ = f1[:-overlap_len]
        audio_fragments[i] = f1_
        f2_ = f2[idx:]
        window = torch.hann_window(overlap_len * 2, device=f1.device, dtype=f1.dtype)
        f2_[:overlap_len] = (window[:overlap_len] * f2_[:overlap_len]
                             + window[overlap_len:] * f1[-overlap_len:])
        audio_fragments[i + 1] = f2_
    return torch.cat(audio_fragments, 0).to(dtype)


def _iter_stream_audio32(bundle, text_used, temp, top_p, top_k,
                         chunk_tokens=STREAM_CHUNK_TOKENS, overlap_tokens=STREAM_OVERLAP_TOKENS):
    """Yield 32k float chunks (torch tensors on CPU) for one request.

    AR: infer_panel_naive(streaming_mode=True, chunk_length=chunk_tokens); same
    sampling params as the full path. Decode: vq_model.decode_streaming + SOLA,
    copied from GPT_SoVITS/TTS_infer_pack/TTS.py streaming_mode branch.
    """
    lang = iw.dict_language[i18n("中文")]
    vits = iw.vq_model
    upsample_rate = math.prod(vits.upsample_rates) * (
        (2 if vits.semantic_frame_rate == "25hz" else 1) / 1.0)
    for seg in _prepare_segments(text_used):
        phones2, bert2, _norm = _get_text_features(seg, lang)
        all_ids = torch.LongTensor(bundle["phones1"] + phones2).to(iw.device)
        bert = torch.cat([bundle["bert1"], bert2], 1).to(iw.device)
        phones = torch.LongTensor(phones2).to(iw.device).unsqueeze(0)
        sem_gen = iw.t2s_model.model.infer_panel_naive(
            all_ids.unsqueeze(0),
            torch.tensor([all_ids.shape[-1]], dtype=torch.long, device=iw.device),
            bundle["prompt"],
            bert.unsqueeze(0),
            top_k=int(top_k), top_p=float(top_p), temperature=float(temp),
            early_stop_num=iw.hz * iw.max_sec,
            repetition_penalty=1.35,
            streaming_mode=True,
            chunk_length=int(chunk_tokens),
            mute_emb_sim_matrix=None,
            chunk_split_thershold=0.0,
        )
        last_audio_chunk = None
        last_latent = None
        previous_tokens = []
        overlap_len = int(overlap_tokens)
        overlap_size = math.ceil(overlap_tokens * upsample_rate)
        is_first_chunk = True
        # IMPORTANT: infer_panel_naive(streaming_mode=True) is a generator and does
        # NOT set no_grad itself (non-stream get_tts_wav wraps it in torch.no_grad()).
        # Without this, every AR step keeps an autograd graph -> GB of VRAM/RAM spill
        # and 10x slowdown after the first streaming request.
        with torch.no_grad():
            for semantic_tokens, is_final in sem_gen:
                if semantic_tokens is None and last_audio_chunk is not None:
                    yield last_audio_chunk[-overlap_size:].detach().cpu().numpy()
                    break
                previous_tokens.append(semantic_tokens)
                _st = torch.cat(previous_tokens, dim=-1)
                if not is_first_chunk and semantic_tokens.shape[-1] < 10:
                    overlap_len = overlap_tokens + (10 - semantic_tokens.shape[-1])
                else:
                    overlap_len = overlap_tokens
                audio_chunk, latent, _mask = vits.decode_streaming(
                    _st.unsqueeze(0),
                    phones,
                    bundle["refers"],
                    speed=1.0,
                    sv_emb=bundle["sv_emb"] if bundle.get("is_v2pro") else None,
                    result_length=(semantic_tokens.shape[-1] + overlap_len
                                   if not is_first_chunk else None),
                    overlap_frames=(last_latent[:, :, -overlap_len * (
                        2 if vits.semantic_frame_rate == "25hz" else 1):]
                                    if last_latent is not None else None),
                    padding_length=0,
                )
                audio_chunk = audio_chunk.detach()[0, 0, :]
                if overlap_len > overlap_tokens:
                    audio_chunk = audio_chunk[
                        -int((overlap_tokens + semantic_tokens.shape[-1]) * upsample_rate):]
                audio_chunk_ = audio_chunk
                if is_first_chunk and not is_final:
                    is_first_chunk = False
                    audio_chunk_ = audio_chunk_[:-overlap_size]
                elif is_first_chunk and is_final:
                    is_first_chunk = False
                elif not is_first_chunk and not is_final:
                    audio_chunk_ = _sola([last_audio_chunk, audio_chunk_], overlap_size)
                    audio_chunk_ = (audio_chunk_[last_audio_chunk.shape[0] - overlap_size:-overlap_size]
                                    if not is_final
                                    else audio_chunk_[last_audio_chunk.shape[0] - overlap_size:])
                last_latent = latent
                last_audio_chunk = audio_chunk
                if audio_chunk_.numel():
                    yield audio_chunk_.detach().cpu().numpy()
        # 段间/段尾 0.3s 静音（与整段路径 zero_wav_torch 一致）
        yield np.zeros(int(iw.hps.data.sampling_rate * 0.3), dtype=np.float32)


_DNSMOS_SESS = None
_DNSMOS_FAILED = False


def _dnsmos_ovrl(pcm):
    """用 DNSMOS P.835 (sig_bak_ovr.onnx, CPU) 给 16k PCM16 打分，返回 OVRL（越高越干净）。"""
    global _DNSMOS_SESS, _DNSMOS_FAILED
    if _DNSMOS_FAILED:
        return 0.0
    if _DNSMOS_SESS is None:
        try:
            import onnxruntime as ort
            so = ort.SessionOptions(); so.log_severity_level = 3
            _DNSMOS_SESS = ort.InferenceSession(os.path.join(DNSMOS_DIR, "sig_bak_ovr.onnx"), so,
                                                providers=["CPUExecutionProvider"])
        except Exception:
            _DNSMOS_FAILED = True
            traceback.print_exc()
            return 0.0
    y = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
    n = int(9.01 * 16000)
    while len(y) < n:
        y = np.concatenate([y, y]) if len(y) else np.zeros(n, dtype=np.float32)
    hops = int(np.floor(len(y) / 16000.0 - 9.01)) + 1
    ovrs = []
    for i in range(min(max(1, hops), 4)):
        seg = y[i * 16000:i * 16000 + n]
        if len(seg) < n:
            seg = np.pad(seg, (0, n - len(seg)))
        s, b, o = [float(x) for x in _DNSMOS_SESS.run(None, {"input_1": seg[None, :].astype(np.float32)})[0][0]]
        ovrs.append(-0.06766283 * o * o + 1.11546468 * o + 0.04602535)
    return float(np.mean(ovrs))


_SPEAKER = None
_SPEAKER_TRIED = False


def _speaker_sim_init():
    """加载 ERes2NetV2 说话人模型并对 refs_clean 求质心，用于 best-of-N 选更像的样。"""
    global _SPEAKER, _SPEAKER_TRIED
    if _SPEAKER_TRIED:
        return _SPEAKER
    _SPEAKER_TRIED = True
    try:
        import glob
        sys.path.insert(0, os.path.join(SRC, "GPT_SoVITS", "eres2net"))
        from ERes2NetV2 import ERes2NetV2
        import kaldi as Kaldi
        state = torch.load(os.path.join(SRC, "GPT_SoVITS", "pretrained_models", "sv",
                                        "pretrained_eres2netv2w24s4ep4.ckpt"), map_location="cpu")
        model = ERes2NetV2(baseWidth=24, scale=4, expansion=4)
        model.load_state_dict(state); model.eval()
        dev = "cpu"
        try:
            if torch.cuda.is_available():
                model = model.cuda(); dev = "cuda"
        except Exception:
            traceback.print_exc(); dev = "cpu"

        class _S:
            pass
        s = _S(); s.model = model; s.device = dev

        def emb(y16):
            t = torch.from_numpy(np.asarray(y16, dtype=np.float32))[None, :]
            feat = torch.stack([Kaldi.fbank(t, num_mel_bins=80, sample_frequency=16000, dither=0)])
            with torch.no_grad():
                if dev == "cuda":
                    e = model.forward3(feat.cuda()).flatten().cpu().numpy()
                else:
                    e = model.forward3(feat).flatten().numpy()
            return e / (np.linalg.norm(e) + 1e-9)
        s.emb = emb
        from scipy.signal import resample_poly
        embs = []
        for p in sorted(glob.glob(os.path.join(CLEAN, "tone_*.wav"))) + [os.path.join(CLEAN, "english_happy.wav")]:
            try:
                x, sr = sf.read(p, dtype="float32")
                if x.ndim > 1:
                    x = x.mean(axis=1)
                if sr != 16000:
                    x = resample_poly(x, 16000, sr).astype(np.float32)
                embs.append(emb(x))
            except Exception:
                traceback.print_exc()
        if embs:
            c = np.mean(embs, 0)
            s.centroid = c / (np.linalg.norm(c) + 1e-9)
            _SPEAKER = s
    except Exception:
        traceback.print_exc()
        _SPEAKER = None
    return _SPEAKER


def _speaker_sim(pcm):
    sp = _SPEAKER
    if sp is None:
        return None
    y = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
    if len(y) < 4000:
        return None
    try:
        return float(np.dot(sp.emb(y), sp.centroid))
    except Exception:
        return None


def synth_pcm16k(text, emotion="neutral", temp=0.45, top_p=0.75, top_k=30,
                 use_cache=True):
    """整段合成，返回 (pcm_bytes, info_dict)。默认中性参考；仅显式 emotion=auto 才按文本选语气。"""
    raw_text = text or ""
    text = apply_rewrites(raw_text.strip())
    if not text:
        raise ValueError("empty text")
    if str(emotion or "neutral") == "auto":
        emo = detect_emotion(raw_text)
    else:
        emo = _norm_emotion(emotion)
    emo = _pick_emotion(text, emo)
    key = (text, emo, float(temp), float(top_p), int(top_k))
    if use_cache:
        cached = _pcm_cache.get(key)
        if cached is not None:
            _pcm_cache.move_to_end(key)
            return cached, {"text_used": text, "emotion": emo,
                            "seconds": round(len(cached) / 32000.0, 2),
                            "synth_sec": 0.0, "bytes": len(cached), "cache": "hit"}
    t0 = time.time()
    rolls = BEST_OF if BEST_OF > 1 else 1
    sp = _speaker_sim_init() if rolls > 1 else None
    best_pcm, best_n16, best_q, best_k = None, 0, -1.0, 0
    best_score, best_sv = -9.0, None
    tries = 0
    from concurrent.futures import ThreadPoolExecutor
    pool = ThreadPoolExecutor(max_workers=2)
    try:
        for k in range(rolls):
            tries = k + 1
            # 第 2 个候选换采样参数（top_p .80 / top_k 25）增加多样性
            tp, tk = (0.80, 25) if (rolls >= 2 and k > 0 and k == rolls - 1) else (float(top_p), int(top_k))
            sr, audio = _synth_raw_full(text, emo, float(temp), tp, tk)
            pcm_k, n16_k = _finalize_full_pcm(audio, sr)
            q, sv = None, None
            # SV 在 GPU 上算；DNSMOS 只在 GPT_ONLINE_DNSMOS=1 时才参与在线选样（CPU 0.5s/次，能省就省）
            fq = pool.submit(_dnsmos_ovrl, pcm_k) if (ONLINE_DNSMOS and rolls > 1 and not _DNSMOS_FAILED) else None
            fs = pool.submit(_speaker_sim, pcm_k) if sp is not None else None
            if fs is not None:
                sv = fs.result()
            if fq is not None:
                q = fq.result()
            if sv is None:
                q = q if q is not None else (_dnsmos_ovrl(pcm_k) if (rolls > 1 and not _DNSMOS_FAILED) else 0.0)
            score = sv if sv is not None else q
            if best_pcm is None or score > best_score:
                best_pcm, best_n16, best_q, best_k, best_score, best_sv = pcm_k, n16_k, q, k, score, sv
            if k + 1 < rolls:
                # 只用 SV 的早停（真实 16 句：sv>=0.81 停 11/16，sv .8206 / OVRL 3.028，与 sv+q 选样等效）
                if best_sv is not None and best_score >= EARLY_STOP_SV:
                    break
                if best_sv is None and best_q is not None and best_q >= 3.35:
                    break
    finally:
        pool.shutdown(wait=False)
    pcm, n16 = best_pcm, best_n16
    info = {"text_used": text, "emotion": emo, "seconds": round(n16 / 16000.0, 2),
            "synth_sec": round(time.time() - t0, 2), "bytes": len(pcm), "cache": "miss",
            "rolls": rolls, "tries": tries, "pick": best_k, "quality": round(best_q, 3) if best_q is not None else None,
            "sv": round(best_sv, 4) if best_sv is not None else None}
    if use_cache and pcm:
        _pcm_cache_put(key, pcm)
    return pcm, info


def _pcm_cache_put(key, pcm):
    global _pcm_cache_bytes
    old = _pcm_cache.pop(key, None)
    if old is not None:
        _pcm_cache_bytes -= len(old)
    _pcm_cache[key] = pcm
    _pcm_cache_bytes += len(pcm)
    while len(_pcm_cache) > PCM_CACHE_MAX_ENTRIES or _pcm_cache_bytes > PCM_CACHE_MAX_BYTES:
        _k, _v = _pcm_cache.popitem(last=False)
        _pcm_cache_bytes -= len(_v)


BEST_PCM_DIR = os.environ.get("GPT_BEST_PCM_DIR", r"D:\GPT-SoVITS\prewarm_best")


def _load_best_pcm_cache():
    """启动时预载离线挑选的 33 条固定回复最优 PCM（与 /tts 默认参数同 key）。"""
    man = os.path.join(BEST_PCM_DIR, "manifest.json")
    if not os.path.exists(man):
        return 0
    try:
        items = json.load(open(man, encoding="utf-8"))
    except Exception:
        traceback.print_exc()
        return 0
    n = 0
    for it in items:
        try:
            pcm = open(os.path.join(BEST_PCM_DIR, it["file"]), "rb").read()
            if not pcm:
                continue
            emo = it.get("emotion", "neutral")
            _pcm_cache_put((it["text"], emo, 0.45, 0.75, 30), pcm)
            if emo != "neutral":
                _REF_OVERRIDE[it["text"]] = emo
            n += 1
        except Exception:
            traceback.print_exc()
    print("best pcm cache loaded: %d" % n, flush=True)
    return n


def synth_stream_pcm(text, emotion="neutral", temp=0.45, top_p=0.75, top_k=30,
                     chunk_tokens=STREAM_CHUNK_TOKENS, overlap_tokens=STREAM_OVERLAP_TOKENS,
                     use_cache=True, on_chunk=None):
    """流式合成：边生成边回调 on_chunk(pcm_bytes)；返回 (full_pcm, info)。"""
    text = apply_rewrites((text or "").strip())
    if not text:
        raise ValueError("empty text")
    emo = _pick_emotion(text, _norm_emotion(emotion))
    key = (text, emo, float(temp), float(top_p), int(top_k))
    t0 = time.time()
    if use_cache:
        cached = _pcm_cache.get(key)
        if cached is not None:
            _pcm_cache.move_to_end(key)
            for i in range(0, len(cached), STREAM_CACHE_CHUNK):
                if on_chunk:
                    on_chunk(cached[i:i + STREAM_CACHE_CHUNK])
            return cached, {"text_used": text, "emotion": emo,
                            "seconds": round(len(cached) / 32000.0, 2),
                            "synth_sec": 0.0, "bytes": len(cached),
                            "first_chunk_sec": 0.0, "cache": "hit"}
    bundle = _get_prompt_bundle(emo)
    pp = _PcmPostProc(sr=32000)
    pieces = []
    first_at = None
    first_sample_at = None
    for a32 in _iter_stream_audio32(bundle, text, temp, top_p, top_k,
                                    chunk_tokens=chunk_tokens, overlap_tokens=overlap_tokens):
        b = pp.process(a32)
        if not b:
            continue
        if first_at is None:
            first_at = time.time() - t0
        pieces.append(b)
        if on_chunk:
            on_chunk(b)
    b = pp.flush()
    if b:
        if first_at is None:
            first_at = time.time() - t0
        pieces.append(b)
        if on_chunk:
            on_chunk(b)
    pcm = b"".join(pieces)
    if use_cache and pcm:
        _pcm_cache_put(key, pcm)
    info = {"text_used": text, "emotion": emo,
            "seconds": round(len(pcm) / 32000.0, 2),
            "synth_sec": round(time.time() - t0, 2), "bytes": len(pcm),
            "first_chunk_sec": round(first_at, 3) if first_at is not None else -1.0,
            "cache": "miss"}
    return pcm, info


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))
        sys.stderr.flush()

    def _send_json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path.split("?")[0] in ("/health", "/"):
            self._send_json(200, {"ok": _loaded["ok"], "loaded": _loaded["ok"],
                                  "error": _loaded["error"],
                                  "best_of": BEST_OF, "dnsmos": not _DNSMOS_FAILED,
                                  "pcm_cache_entries": len(_pcm_cache),
                                  "pcm_cache_bytes": _pcm_cache_bytes})
        else:
            self._send_json(404, {"ok": False, "error": "not found"})

    def _read_req(self):
        n = int(self.headers.get("Content-Length") or "0")
        raw = self.rfile.read(n) if n > 0 else b"{}"
        req = json.loads(raw.decode("utf-8"))
        text = req.get("text", "")
        if len(str(text)) > 500:
            text = str(text)[:500]
        return req, text

    def do_POST(self):
        if self.path.split("?")[0] != "/tts":
            self._send_json(404, {"ok": False, "error": "not found"})
            return
        stream = False
        try:
            req, text = self._read_req()
            if not str(text).strip():
                self._send_json(400, {"ok": False, "error": "empty text"})
                return
            stream = bool(req.get("stream"))
            use_cache = bool(req.get("use_cache", True))
            chunk_tokens = int(req.get("chunk_tokens") or STREAM_CHUNK_TOKENS)
            overlap_tokens = int(req.get("overlap_tokens") or STREAM_OVERLAP_TOKENS)
            if stream:
                if ENABLE_STREAMING:
                    self._stream_tts(text, req, chunk_tokens, overlap_tokens, use_cache)
                else:
                    self._send_json(400, {"ok": False, "error": "streaming disabled"})
                return
            t0 = time.time()
            with _synth_lock:
                pcm, info = synth_pcm16k(
                    text, req.get("emotion", "neutral"),
                    req.get("temp", 0.45), req.get("top_p", 0.75), req.get("top_k", 30),
                    use_cache=use_cache)
            print("TTS %s -> %.2fs audio in %.2fs (%d bytes) cache=%s emo=%s rolls=%s tries=%s pick=%s q=%s sv=%s" % (
                info["text_used"][:40], info["seconds"], time.time() - t0,
                len(pcm), info.get("cache"), info.get("emotion"),
                info.get("rolls"), info.get("tries"), info.get("pick"), info.get("quality"), info.get("sv")), flush=True)
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(pcm)))
            self.send_header("X-Sample-Rate", "16000")
            self.send_header("X-Audio-Seconds", str(info["seconds"]))
            self.send_header("X-Cache", str(info.get("cache", "")))
            self.send_header("X-Emotion", str(info.get("emotion", "")))
            self.send_header("X-Sv", str(info.get("sv", "")))
            self.send_header("X-Pick", str(info.get("pick", "")))
            self.send_header("X-Quality", str(info.get("quality", "")))
            self.end_headers()
            self.wfile.write(pcm)
        except Exception as exc:
            traceback.print_exc()
            if stream:
                try:
                    self.close_connection = True
                except Exception:
                    pass
            else:
                try:
                    self._send_json(500, {"ok": False, "error": str(exc)[:500]})
                except Exception:
                    pass

    def _stream_tts(self, text, req, chunk_tokens, overlap_tokens, use_cache=True):
        state = {"headers": False, "first": None, "bytes": 0, "t0": time.time(), "ok": False}
        self.close_connection = False

        def on_chunk(b):
            if not b:
                return
            if not state["headers"]:
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Transfer-Encoding", "chunked")
                self.send_header("X-Sample-Rate", "16000")
                self.send_header("X-Stream", "1")
                self.end_headers()
                state["headers"] = True
            if state["first"] is None:
                state["first"] = time.time() - state["t0"]
            self.wfile.write(("%X\r\n" % len(b)).encode("ascii") + b + b"\r\n")
            self.wfile.flush()
            state["bytes"] += len(b)

        info = None
        with _synth_lock:
            try:
                pcm, info = synth_stream_pcm(
                    text, req.get("emotion", "neutral"),
                    req.get("temp", 0.45), req.get("top_p", 0.75), req.get("top_k", 30),
                    chunk_tokens=chunk_tokens, overlap_tokens=overlap_tokens,
                    use_cache=use_cache, on_chunk=on_chunk)
                state["ok"] = True
            finally:
                if state["headers"]:
                    if state["ok"]:
                        try:
                            self.wfile.write(b"0\r\n\r\n")
                            self.wfile.flush()
                        except Exception:
                            pass
                    else:
                        # 中途失败：不发结束块并断开，让客户端看到 IncompleteRead，
                        # 避免把半截音频当成完整回复缓存。
                        self.close_connection = True
            if not state["headers"]:
                self._send_json(500, {"ok": False, "error": "empty stream"})
                return
        if state["ok"]:
            print("TTS stream %s -> %.2fs audio in %.2fs (first_chunk=%.3fs, %d bytes) cache=%s" % (
                info["text_used"][:40] if info else text[:40],
                info["seconds"] if info else -1, time.time() - state["t0"],
                state["first"] if state["first"] is not None else -1,
                state["bytes"], info.get("cache") if info else "?"), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=18801)
    ap.add_argument("--gpt", default=DEF_GPT)
    ap.add_argument("--sovits", default=DEF_SOVITS)
    ap.add_argument("--no-warm", action="store_true")
    a = ap.parse_args()
    try:
        load_models(a.gpt, a.sovits)
    except Exception as exc:
        traceback.print_exc()
        _loaded["error"] = str(exc)
    if _loaded["ok"]:
        try:
            _load_best_pcm_cache()
        except Exception:
            traceback.print_exc()
    if _loaded["ok"] and not a.no_warm:
        try:
            t_warm = time.time()
            synth_pcm16k("你好呀。")
            # 预热即缓存中性参考特征，后续请求不再做参考编码/BERT。
            _get_prompt_bundle("neutral")
            # 自由回复首次会懒加载说话人模型/DNSMOS；提前加载，避免首个请求多等数秒。
            try:
                _speaker_sim_init()
                _dnsmos_ovrl(b"\x00\x00" * 16000)
                print("free-reply scorer warmup done", flush=True)
            except Exception:
                traceback.print_exc()
            print("warmup done in %.2fs" % (time.time() - t_warm), flush=True)
        except Exception:
            traceback.print_exc()
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print("listening http://%s:%d/tts" % (a.host, a.port), flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
