# 手表语音助手切到泉海参 GPT-SoVITS 音色（2026-12-29）

## 1. 部署结构

```
手表 (ws://10.13.24.1:8766/ws/voice)
  → PCSERVER watch-gateway (server.py --tts-backend gptsovits
        --gptsovits-url http://10.113.65.5:18801)
      → 本机 10.113.65.5:18801 GPT-SoVITS HTTP worker
        (E:\GPT-SoVITS-data\scripts\tts_http_server.py)
          权重：fix2ft_sfxclean-e2.ckpt + quanhaishen_sp_soup_e12e16.pth
```

- 网关只把 TTS 后端从 `qwen` 改成 `gptsovits`（`voice_pipeline.py` + `server.py` 新增
  `--tts-backend gptsovits --gptsovits-url <url>` 与 `synth_gptsovits_pcm()`，失败回退 sherpa xiao_ya）。
  ASR（SenseVoice）、云 LLM（voice-agent）、手表端协议都不变。
- GPT-SoVITS worker 在本机（RTX 4050）常驻：`/health`、`POST /tts {"text": ...}` 返回
  16k PCM16 原始字节。复用 `free_try.py` 当前默认配置：主力权重、C_mid 参数
  (0.45/0.75/30)、中性参考 + 中性辅助参考、文本改写（AI→诶艾等）、输出 6dB 高频柔化、
  >40 字按标点切分。
- 自启：本机 `%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\WatchGPTSovitsTTS.lnk`
  → `E:\GPT-SoVITS-data\scripts\run_tts_server.bat`，日志 `E:\GPT-SoVITS-data\tts_http.log`。
- PCSERVER 启动脚本 `C:\Users\PCserver\watch-gateway\run-voice-server.cmd` 已改；旧脚本备份
  `.bak-20261229`，`voice_pipeline.py`/`server.py` 备份同目录 `.bak-20261229`。

## 2. 验证（2026-12-29 23:54，Windows WS 客户端 → wss://10.13.24.1:8766/ws/voice）

- 输入 2.45s「今天天气怎么样？」（16k WAV），日志：
  - `voice timing standalone wall=23:54:11 asr=0.14s agent=0.00s first_text_s=0.00s`
  - `voice standalone reply sent ... tts=gptsovits pcm_bytes=117120 sentences=1 tts_s=2.94 first_pcm_s=2.94`
  - 回复文本：你在哪个城市呀？告诉我，我帮你查。
- 本机 worker 日志：`TTS 你在哪个城市呀？告诉我，我帮你查。 -> 3.66s audio in 2.91s (117120 bytes)`
- 网关启动预热：`gptsovits TTS prewarmed in 2.02s`。
- 测试脚本：`E:\肥鱼不乐园\tools\watch_voice_e2e.py`（需带 websockets 的 venv，如 `tts-train/venv-sherpa`）。

## 3. 注意 / 回退

- 本机需开机且网络与 PCSERVER 互通（校园网 IP `10.113.65.5` 是 DHCP，若变化需同步改
  PCSERVER `run-voice-server.cmd` 的 `--gptsovits-url`，否则 TTS 失败自动回退 sherpa xiao_ya）。
- 首包延迟约 3s（整句合成，无句内流式）；比原 qwen 流式（first_pcm ~1.3s）慢。
- 回退 qwen：把 `run-voice-server.cmd` 里 `--tts-backend gptsovits --gptsovits-url ...`
  改回 `--tts-backend qwen --coopanion-runtime "D:\TTS\voice"`，停掉 WatchVoiceGateway 的
  python 进程后 `Start-ScheduledTask WatchVoiceGateway`。
