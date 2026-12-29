# 手表语音助手换泉海参音色：TTS 全部跑在 PCSERVER P106 上（2026-12-30）

## 1. 最终部署结构

```
手表 (wss://10.13.24.1:8766/ws/voice)
  → PCSERVER watch-gateway (server.py --tts-backend gptsovits
        --gptsovits-url http://127.0.0.1:18801)
      ├─ SenseVoice ASR（原有）
      ├─ VoiceAgent / 小腕人格（原有，云 LLM）
      └─ 本机 PCSERVER 上的 GPT-SoVITS HTTP worker（127.0.0.1:18801，P106-090 3GB）
           D:\GPT-SoVITS\venv\Scripts\python.exe tts_http_server.py
           权重 fix2ft_sfxclean-e2.ckpt + quanhaishen_sp_soup_e12e16.pth
```

- **本机（10.113.65.5）不参与 TTS**；所有语音处理都在 SSH 主机 PCSERVER 的 P106 上。
- 网关只把 TTS 后端从 `qwen` 换成 `gptsovits`（`voice_pipeline.py` + `server.py` 新增
  `--tts-backend gptsovits --gptsovits-url <url>` 与 `synth_gptsovits_pcm()`，失败自动回退
  sherpa xiao_ya）。ASR、云 LLM、手表端协议都不变。
- GPT-SoVITS worker 复用 `free_try.py` 当前默认配置：主力权重、C_mid 参数 (0.45/0.75/30)、
  中性参考 + 中性辅助参考、文本改写（AI→诶艾等）、输出 6dB 高频柔化、>40 字按标点切分；
  返回 16k PCM16 原始字节。
- PCSERVER 上新增计划任务 `WatchGPTSovitsTTS`（ONSTART，SYSTEM）→ `D:\GPT-SoVITS\run_tts_server.bat`，
  日志 `D:\GPT-SoVITS\tts.log`。`WatchVoiceGateway` 启动脚本
  `C:\Users\PCserver\watch-gateway\run-voice-server.cmd` 已改；旧脚本与 `voice_pipeline.py`/`server.py`
  均有 `.bak-20261229` 备份。
- PCSERVER 上的 GPT-SoVITS 环境：`D:\Python312` + `D:\GPT-SoVITS\venv`（复用本机 RVC 的
  torch 2.7.1+cu118 包到 `D:\GPT-SoVITS\rvc\site-packages`）+ `D:\GPT-SoVITS\src`（代码与
  pretrained_models）+ `D:\GPT-SoVITS\weights` + `D:\GPT-SoVITS\refs_clean`。
  `D:\GPT-SoVITS\_pkg\setup.log` 为安装记录；安装 tar 包已清理。

## 2. 验证（2026-12-30 00:18，Windows WS 客户端 → wss://10.13.24.1:8766/ws/voice）

- 输入 2.45s「今天天气怎么样？」（16k WAV）：
  - `voice timing standalone wall=00:18:23 asr=0.44s agent=0.01s first_text_s=0.01s`
  - `voice standalone reply sent ... tts=gptsovits pcm_bytes=103040 sentences=1 tts_s=1.99 first_pcm_s=1.99`
  - 回复文本：你在哪个城市呀？告诉我，我帮你查。
- PCSERVER `tts.log`：`TTS 你在哪个城市呀？告诉我，我帮你查。 -> 3.22s audio in 1.99s (103040 bytes)`；
  网关启动 `gptsovits TTS prewarmed in 1.40s`；GPU（P106）用 1551 MiB / 3072 MiB。
- 测试脚本：`E:\肥鱼不乐园\tools\watch_voice_e2e.py`（带 websockets 的 venv，如 `tts-train/venv-sherpa`）。

## 3. 网关侧固定回复缓存与预热（2026-12-30 00:29 补充）

- GPT-SoVITS HTTP worker 自身没有回复缓存，固定确认语（“好呀，调大啦。”等）每轮都会重新合成（约 1.5–2s）。
  在 `server.py` 增加 `Gateway.synth_tts_cached(text)`：对非 Qwen 后端按**精确文本**缓存 PCM（内存字典，上限 256 条）；
  `voice_standalone` 的逐句 TTS 走该缓存，`voice.done` 文本不变。
- GPT-SoVITS 的 sherpa 回退结果**不写入缓存**（避免 worker 临时异常把错误音色固定下来）；正常的 gptsovits PCM 才缓存。
- 启动时 `_prewarm_reply_cache()` 对 gptsovits 同样后台预热固定 33 条：日志
  `gptsovits reply cache prewarmed: 33 phrases in 57.51s`。缓存只在网关内存中，**重启网关 / 切换音色会自动清空**。
- 实测（00:31，`tools/watch_voice_e2e.py`，cmd_only16.wav「今天天气怎么样？」）：
  `transcript 0.20s → voice.reply 0.20s → done 0.20s`，`first_pcm 0.20s`，`pcm_bytes=103040`（命中缓存的
  “你在哪个城市呀？告诉我，我帮你查。”）。未缓存的自由回复仍走 GPT-SoVITS worker，00:28 实测
  `done 1.81s / first_pcm 1.81s / pcm_bytes=106880`（整句合成完再发，worker 无句内分块流式）。

## 4. 注意 / 回退

- 首次开机 TTS worker 加载约 40–60s（BERT/HuBERT 冷加载 + 预热）；网关先启动不影响，预热失败会在
  第一次语音请求时重试。
- 回退 qwen：把 `run-voice-server.cmd` 里 `--tts-backend gptsovits --gptsovits-url http://127.0.0.1:18801`
  改回 `--tts-backend qwen`，停掉 `watch-gateway\tools\mock-gateway\server.py` 与
  `coopanion_tts.py` 进程后 `Start-ScheduledTask WatchVoiceGateway`。
- 停用 GPT-SoVITS worker：`Stop-ScheduledTask WatchGPTSovitsTTS` + 结束 `tts_http_server.py` 进程。
