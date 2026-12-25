# 更准更快的 ASR：sherpa-onnx SenseVoice int8（2026-12-25 18:18）

## 1. 模型与下载

- 模型：`sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2`（官方 `asr-models` release）
- 大小：163,002,883 B；官方 sha256：`7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e`
- 本机路径：`E:\肥鱼不乐园\voice-models\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17\`
  （`model.int8.onnx` + `tokens.txt`，另含 test_wavs）
- 下载工具：`E:\肥鱼不乐园\voice-models\dl_sensevoice.py`（gh-proxy 分片 12 并发，69s 完成，sha256 校验通过）
- 运行环境：`E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe`（Python 3.12，
  sherpa-onnx 2.0.4、numpy、vosk 均在；网关需要改用这个 Python 才能 import sherpa_onnx）

## 2. PC 验证（venv-sherpa，2 线程 CPU）

- 模型加载：**1.89s**
- `cmd_only.wav`（2.45s 音频，“今天天气怎么样”）：**0.14s** → `今天天气怎么样？`
- `wake-test-prompt.wav`（3.71s，“你好小智，今天天气怎么样？”）：**0.17s** → `你好，小智。今天天气怎么样？`
- 官方 `test_wavs/zh.wav`（5.59s）：**0.26s** → `开饭时间早上9点至下午5点。`
- 对比 Vosk small-cn-0.22：2.8s 音频约 1.26s、4.8s 音频约 2.68s，且把“今天天气怎么样”听成
  “非 天气 怎么样”。SenseVoice 更快且准确。

## 3. 网关集成

- 新增 `tools/mock-gateway/sherpa_asr.py`：`SenseVoiceAsr(model_dir, num_threads=2)`，
  `transcribe(pcm16k_bytes)` → `(text, "sensevoice")`；使用
  `OfflineRecognizer.from_sense_voice(..., use_itn=True, language="zh")`。
- `server.py` 新增 `--sherpa-asr-model`（env `VOICE_SHERPA_ASR_MODEL`）；模型加载成功则优先使用
  SenseVoice，失败自动回退 Vosk；`voice.end` 中 ASR 用 `asyncio.to_thread` 执行，不阻塞事件循环。
- 当前启动命令（venv Python）：

```
E:/肥鱼不乐园/tts-train/venv-sherpa/Scripts/python.exe tools/mock-gateway/server.py \
  --port 8765 --voice-mode tts \
  --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22 \
  --sherpa-asr-model E:/肥鱼不乐园/voice-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17 \
  --tts-backend none --voice-agent \
  --dsh-relay http://127.0.0.1:19390 \
  --dsh-token-file C:/Users/63526/.dsh-watch-relay-token \
  --dsh-session-limit 8 --dsh-poll-seconds 3 --dsh-reply-poll 0.3
```

## 4. 真机结果

- 18:16 首测：`asr=0.19s agent=0.88s end_to_reply=1.06s`；Vosk 的错识别与单帧瞬态误触发导致只采集
  1.1s（“嗯。”），语音助手自然回应。
- 18:17–18:18 复测（双帧起说判定后）：命令录音 1.90s（`bytes=60800`，onset rms=648 streak=2，
  silence=701ms），网关：
  - `voice pipeline standalone transcript='你是AI吗？' reply='是的，我是你手表上的语音助手，属于人工智能，可以帮你查天气、看时间、答问题。'`
  - `voice timing standalone asr=0.08s agent=0.84s end_to_reply=0.92s`
  - 手表 `voice.reply received` → `LocalTts utterance start` 后本地 sherpa 朗读。
- `VoiceController` VAD 起说条件改为连续 2 个 100ms 块超过 `ONSET_RMS=400`（`streak>=2`），避免单个
  瞬态/杂音把监听窗口提前结束；`KEEP_RMS=200`（PC 扬声器视频测试中 320 会把低音量音节误判为静音），
  静音 650ms、无语音 6s、最长 8s。
- 18:23 再测：唤醒→提示→命令起说 `rms=544 streak=2`→静音 708ms 结束（录音 2.10s）；
  SenseVoice 输出 `今天天气怎么样？`（PC 扬声器播放的“广州”开头被截掉约 0.8s，测试声源距离/音量
  所致），VoiceAgent 回复“你想查哪个城市的天气呢？告诉我城市名，我马上帮你看看。”；
  `asr=0.09s agent=0.97s end_to_reply=1.06s`。真实佩戴说话时音量更大、起说更完整。

## 5. 当前瓶颈（更新）

- **可控管线**：录音尾部 0.65s 静音 + SenseVoice 0.08–0.2s + VoiceAgent 0.8–2s ≈ 1.5–3s（不含固定应答
  2.5s）。
- **VoiceAgent 天气工具**：Open-Meteo 预报请求自身约 3–5s；纯问答约 0.8–2s。
- **长回复 TTS 播放**：本地 sherpa 朗读整段文本（已剥离 Markdown）；未做流式/摘要。
- Vosk 仍保留为回退；无需安装模型时网关退回 Vosk。
