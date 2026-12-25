# 手表本地 TTS 音色资产（2026-12-25 入库）

## 1. 当前手表默认音色：小雅（xiao_ya）

- 引擎 APK：`sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-piper-zh_CN-xiao_ya-medium.apk`（89,889,458 B，sha256 `f295bd6118b659aec5590c37f5086043400b42221e4b0d649dbe0af51313ecf4`；未直接放进 Git，用脚本下载）。
- 包名：`com.k2fsa.sherpa.onnx.tts.engine`；Android TTS Service：`com.k2fsa.sherpa.onnx.tts.engine.TtsService`。
- 仓库内音色文件：`assets/tts/xiao_ya/`（从 APK `assets/vits-piper-zh_CN-xiao_ya-medium/` 提取）
  - `zh_CN-xiao_ya-medium.onnx`（63,222,141 B，VITS/Piper 单说话人中文模型）
  - `zh_CN-xiao_ya-medium.onnx.json`、`tokens.txt`、`lexicon.txt`、`date.fst`、`number.fst`、`phone.fst`、`MODEL_CARD`
  - 采样率 22,050Hz，质量 medium。
  - **许可**：`MODEL_CARD` 写明训练数据为 BZNSYP / DataBaker，`License: Non-commercial use`（非商用）。个人自用可以，分发/商用前需核对许可。
- 下载/校验/提取脚本：`tools/tts/fetch_tts_engine.py`（默认保存到 `E:/肥鱼不乐园/tts-engine/xiaoya.apk`，`--extract` 可重新提取到 `assets/tts/xiao_ya/`）。
- 手表安装切换：

  ```powershell
  adb -s 192.168.137.184:<端口> install -r E:/肥鱼不乐园/tts-engine/xiaoya.apk
  adb -s 192.168.137.184:<端口> shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine
  ```

## 2. 自定义参考音色：soft-child-design-2

- `assets/tts/soft-child-design-2.wav`（24kHz mono 16-bit，4.4s，211,244 B）
- `assets/tts/soft-child-design-2.txt`（参考文本：“今天也辛苦啦，先休息一小会儿，我会乖乖等你。”）
- 来源：用户自己的 coopanion-soft-voice 项目；仅作音色克隆/训练参考。
- 现状：Qwen3-TTS 0.6B 无法在 32 位 armv7/2GB 手表运行；PC 上 ZipVoice int8 零样本可试听（RTF 1.2–1.4，4 线程），但未部署手表；若要搬上手表需离线训练小型中文 VITS/Piper 模型并替换 `assets/tts/` 音色。

## 3. 自建 Android TTS 引擎（WatchAgent TTS，2026-12-25 新增）

- 独立模块：`watch-app/tts-engine/`，包名 **`com.scarlet.watchagent.ttsengine`**（单独 APK；系统 TTS 管理器才不会忽略它——同一 App 包内的引擎曾被三星 TTS 管理器回退到 Samsung TTS）。
- Service：`com.scarlet.watchagent.ttsengine.WatchAgentTtsService`，声明 `BIND_TTS_SERVICE`、`TTS_SERVICE` intent + `DEFAULT` category + `android.speech.tts` meta-data（`res/xml/tts_engine.xml`）。
- 音色：直接用仓库共享的 `assets/tts/xiao_ya/`（ONNX 63MB / lexicon / tokens）通过 `OfflineTts(assets, config)` 加载，不依赖外部 sherpa TTS 引擎 APK。
- 构建/安装/切换：

  ```powershell
  cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
  gradle :tts-engine:assembleDebug
  adb -s 192.168.137.184:<端口> install -r tts-engine/build/outputs/apk/debug/tts-engine-debug.apk
  adb -s 192.168.137.184:<端口> shell settings put secure tts_default_synth com.scarlet.watchagent.ttsengine
  ```

- 性能优化：
  - Service `onCreate` 立即后台预加载模型并做一次短句 warmup（`prewarm + warmup done`）。
  - App `MainActivity.onCreate` 调 `VoiceRuntime.ensureStarted`，启动即绑定引擎开始预热，避免第一次回复才加载。
  - `numThreads=4`；冷加载 SM-L310 约 6–8s（一次），暖机后合成 16 字约 ~2–3s。
  - 变调：生成速度除以 `VOICE_PITCH=1.10` 再按 1.10 重采样，音高/共振峰略升高，听感更年轻柔和，贴近 soft-child；这是变调近似，不是真正的音色克隆（真正的 soft-child 音色需要训练小模型）。
- 真机日志（19:46）：
  - `TextToSpeech: Sucessfully bound to com.scarlet.watchagent.ttsengine`
  - `LocalTts: TTS ready: engine=com.scarlet.watchagent.ttsengine lang=0 voices=1`
  - `WatchAgentTts: engine ready: sampleRate=22050 speakers=1 voices=1`
  - `LocalTts: utterance start` → `WatchAgentTts: synth done chars=17 samples=82210 sr=22050` → `LocalTts: utterance done`
- 回退外部引擎：
  `adb shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine`（外部 sherpa APK 仍保留）。
- 局限：首次冷启动加载慢是当前最大延迟来源，已用 App 启动预绑定缓解；若要更快需要更小的 int8 模型或流式分句合成。

### 3.1 分句流式合成（2026-12-25 19:54 新增并真机验证）

- `WatchAgentTtsService.onSynthesizeText` 先按标点（，。！？；,.!?;）把回复切成短句；**先生成第一句并 `callback.start`/`audioAvailable` 开始送音**，随后逐句生成并继续送音（TextToSpeech 同时消费播放），首句播放不必等整段合成完成。
- 真机日志（冷启动首次，`debug_tts "第一句先播出来，后面的句子边播边合成"`）：

```
WatchAgentTts: engine ready: sampleRate=22050 speakers=1 voices=1
WatchAgentTts: prewarm + warmup done
WatchAgentTts: first audio seg=1/2 chars=8 samples=34612
LocalTts: utterance start id=watchagent-1798199648199
WatchAgentTts: synth done chars=18 segments=2 samples=92007 sr=22050 first_ms=1530 total_ms=6127
LocalTts: utterance done
```

- 解释：`first_ms=1530` 是 onSynthesizeText 开始后首句出声耗时（8 字）；`total_ms=6127` 包含在 `audioAvailable` 里等待播放消费的时间，不是延迟。冷启动加载引擎约 5.7s（app 启动预热可掩盖），暖机后第一句约 1.5s 开始播放。
- 回退旧逻辑：把 `splitSegments` 改成返回 `listOf(text)` 即可恢复整段合成。

### 3.2 int8 量化模型评估（2026-12-25 20:09，未采用）

- 用 `onnxruntime.quantization.quantize_dynamic` 对 `zh_CN-xiao_ya-medium.onnx` 做 QInt8 动态量化（MatMul/Gemm），
  模型从 **63,222,141 B → 18,652,718 B**。需要放到 ASCII 路径（`E:/tts-engine`）并用系统 Python 3.14 + onnxruntime 1.32 运行量化；
  工作区中文路径会让 onnx shape inference 写临时文件失败。
- PC 上同一 sherpa-onnx 2.0.4、4 线程、`今天天气怎么样？` 对比：

| 模型 | 加载 | 生成 | 样本 | RMS |
|---|---|---|---|---|
| fp32 | 1.37s | 0.10s | 36,069 | 0.0668 |
| int8 | 2.31s | 0.94s | 34,829 | 0.0645 |

- 结论：**int8 在 PC 上反而加载更慢、合成慢约 9 倍**，只省体积；不替换手表上的 fp32 模型。来源可复现：
  临时 `E:/tts-engine/`（未入仓库）+ 本机 venv `onnxruntime 1.32.0`。下次不要再重试同款量化。

### 3.3 唤醒应答“我在”预合成缓存（2026-12-25 20:41 真机验证）

- 问题：唤醒后固定应答“我在”每次都要等 TTS 合成，之前从 `wake word` 到 `utterance done` 约 **1.71s**。
- 实现：`WatchAgentTtsService` 在预热线程里额外合成一次 `ACK_TEXT = "我在"`（采样率 22050Hz，经 1.10 变调后缓存 13,440 个 float 样本，约 0.61s 音频）；`onSynthesizeText` 收到精确文本 `我在` 且 speed≈1.0 时直接 `streamCached` 输出 PCM，不经过 VITS 推理。
- 真机日志（20:41:29）：

```
wake word: 你好小智                 20:41:29.002
LocalTts: speak result=0 text=我在  20:41:29.042
LocalTts: utterance start           20:41:29.077
WatchAgentTts: ack cache hit samples=13440 sr=22050  20:41:29.270
LocalTts: utterance done            20:41:29.935
```

- 结果：唤醒到应答播完约 **0.93s**（此前 1.71s，节省约 0.8s）；其中 PCM 本身 0.61s，剩余为系统 TTS 播放调度开销。预热日志 `prewarm + warmup done; ack cached samples=13440 sr=22050`。
- 注意：仅对 Android TTS 请求的精确文本 `我在` 且 speechRate=1.0 生效；其它文本走原有分句流式合成。

### 3.4 音色接近 soft-child：用基频匹配把 VOICE_PITCH 调到 1.20（2026-12-25 20:42）

- 用自相关法测基频（F0）与频谱质心：`soft-child-design-2.wav`（24k，4.4s）F0 中位数 **326.5 Hz**、
  p25/p75 = 286.6/362.3 Hz、质心 2267；xiao_ya 基准（22.05k，三句合成）F0 中位数 **268.9 Hz**、
  p25/p75 = 218.3/324.3 Hz、质心 2162。
- 对 xiao_ya 输出做不同重采样倍率，F0 中位数随之变化：

| VOICE_PITCH | F0 中位数 | p25 | p75 | 频谱质心 |
|---|---|---|---|---|
| 1.00 | 268.9 | 218.3 | 324.3 | 2162 |
| 1.10（旧） | 298.0 | 239.7 | 355.6 | 2073 |
| **1.20（新）** | **329.1** | 268.9 | 386.8 | 2189 |
| 1.25 | 341.9 | 275.6 | 400.9 | 2246 |

- 参考文本 xiao_ya 原速合成 4.52s，与 soft-child 4.4s 语速接近；**选 1.20**（F0 中位数最接近 326.5，
  质心也更接近参考）写入 `WatchAgentTtsService.VOICE_PITCH`。`genSpeed=speed/VOICE_PITCH` 保证语速不变。
- 仍是“变调近似”，不是声纹克隆；真正克隆需要训练/蒸馏小模型（见 docs/29）。
- 重新构建/安装 `tts-engine-debug.apk` 后日志：`engine ready ...`、
  `prewarm + warmup done; ack cached samples=14004 sr=22050`，`tts_default_synth` 仍为自建引擎。
- 2026-12-25 20:45 用**手表自身 TTS** 回放验证（`am start ... --es debug_tts "你好，小智"`，同时 KWS 门控开启）：
  `KWS gate open rms=151 preRoll=4` → `LocalTts: utterance done` → `WakeWordService: wake word: 你好小智`
  → `LocalTts: speak text=我在` → `utterance start` 13.224 → `utterance done` 13.888（**约 0.66s**）→ 悬浮球显示。
  说明 1.20 音高下自建 TTS、ACK 缓存、能量门控 KWS 与悬浮球整条链路正常，且此轮未出现门控打开后识别不到唤醒词的问题
  （此前 PC 扬声器一次未触发更可能是音量/时序；在真实近场仍应继续统计召回率）。

## 4. 当前语音链路

- PC 不做 TTS（网关 `--tts-backend none`）；手表 `LocalTts.kt` 调系统 `TextToSpeech`，默认引擎已切**自建 `com.scarlet.watchagent.ttsengine`**（xiao_ya 模型 + 1.10 变调近似 soft-child；预热 + 启动绑定 + 分句流式）；实测 `LocalTts: TTS ready: engine=com.scarlet.watchagent.ttsengine lang=0 voices=1`、`WatchAgentTts: synth done ... first_ms=...`。外部 sherpa TTS 引擎 APK 仍保留作回退。
- 语音模型：ASR 为 SenseVoice int8（`E:/肥鱼不乐园/voice-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`），LLM 为 `deepseek-v4.1-flash-1214`（独立 VoiceAgent，不写 DSH），`max_tokens=1000` 避免回答被截断。
- 修改音色/试听可参考 `docs/29-tts-custom-voice-plan.md`；视觉/动画见 `docs/35-visual-assets-and-live-transcript.md`。

## 2026-12-25 22:06 音高匹配 soft-child 参考（远端 sherpa TTS，VOICE_TTS_PITCH=1.12）

- 用简单自相关基频测量（40ms 窗 / 20ms 步长，voiced 帧中位数）：
  - `assets/tts/soft-child-design-2.wav`：**333 Hz**（p25 288 / p75 365，4.4s）
  - xiao_ya 1.0 合成同一参考句：**294 Hz**（p25 230 / p75 339，4.59s）
  - 目标音高比例约 **1.13**。在 `voice_pipeline.synth_sherpa_pcm` 加入
    `VOICE_TTS_PITCH`（默认 1.12）：生成时 speed=1/1.12 变慢、再把输出按 1/1.12 重采样缩短，
    保持时长不变、基频/共振峰整体上移。
  - 1.12 重测同一句：**323 Hz**（p25 242 / p75 381，4.43s），接近参考 333Hz。
- 已部署到远端 10.13.24.1：`voice_pipeline.py` scp 覆盖，`.env` 增加 `VOICE_TTS_PITCH=1.12`，
  计划任务 WatchVoiceGateway 重启后日志 `sherpa TTS prewarmed in 1.50s`；xiao_ya 单句 TTS 仍约
  0.16–0.6s。说明：这是音高/共振峰变调近似，不是声纹克隆；Qwen/coopanion soft-child 模型体积
  ~1.1GB，无法在 32 位手表运行，远端也无可用 NVIDIA 驱动，故不在远端部署 Qwen。

- 真机端到端验证（22:08）：按住说话→远端 SenseVoice ASR 0.15s→VoiceAgent（触发 `request_follow_up`）3.17s→sherpa TTS 0.36s（159,526B PCM）→手表 `AudioTrack ready` 正常播放；follow_up=true 时早听/继续聆听流程也正常启动。说明音高匹配版在远端运行正常，TTS 延迟仍保持亚秒级。
