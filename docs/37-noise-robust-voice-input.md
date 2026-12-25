# 抗噪语音输入优化（2026-12-25，Silero VAD 版）

## 0. 关键修正（用户反馈后）

用户反馈“降噪太严重、很难听到我叫他”——上一版 `ONSET_RMS=700 + 连续 3 帧（300ms）+ 自适应阈值最高 1800` 过于严格，轻声/日常佩戴说话会被直接过滤掉。已撤回该策略：**不再用高阈值能量门当作“降噪”**，改为 **Silero 神经网络 VAD 为主 + 低阈值能量 VAD 兜底**，并降低唤醒词 KWS 阈值，确保优先听到用户说话。

## 1. 手表端：Silero 神经网络 VAD（主）

- `VadEngine.kt`：使用已打包的 sherpa-onnx AAR（2.0.4）中的 `Vad` / `SileroVadModelConfig`，模型 `assets/vad/silero_vad.onnx`（643,854 B，已入 Git）。
  - `threshold = 0.35`（比默认 0.5 更灵敏，照顾轻声说话）
  - `minSpeechDuration = 0.1s`、`minSilenceDuration = 0.3s`、`windowSize = 512`（16k 下单窗口 32ms）
  - 每 100ms 采集块拆成 512-sample 窗口喂入，用 `Vad.compute(frame)` 的逐窗概率判断，而不是 `isSpeechDetected()`（后者在未 pop 段时可能一直为 true，导致无法收尾）。
- `VoiceController.kt` 起说：连续 **2 帧（200ms）** Silero 判为语音即进入录音，保留 300ms pre-roll，不削语音开头。
- 保持/端点：`(sileroSpeech && rms >= 200) || rms >= 600` 视为仍在说话；1.3s 无语音结束、最长 15s。这样既不会因一串微小概率抖动永不结束，也不会误杀轻声（实测轻声 rms≈500–550 仍可起说）。
- TTS 播放期间丢弃麦克风帧（SM-L310 无 AEC，`AcousticEchoCanceler.isAvailable()==false`）并 `reset` VAD；播完 200ms 后再开麦，避免自听。
- 兜底（仅当 Silero 加载失败）：`ONSET_RMS=350`、`KEEP_RMS=180`、连续 2 帧、`onsetThreshold=min(900, max(350, noiseFloor*1.8))`、`keepThreshold=min(900, max(180, noiseFloor*1.4))`。

## 2. 唤醒词

- KWS（`KwsEngine.kt`）`keywordsThreshold` 从 0.25 降到 **0.2** 后，2026-12-25 20:01:32 在手表已熄屏且无人说话时出现一次 **假唤醒“你好小智”**（日志 `WakeWordService: wake word: 你好小智`，并拉起悬浮球）。因此已**回退到 0.25**（模型默认值），源码注释记录了这次误唤醒；关键词仍只来自单一文件 `assets/kws/wenetspeech/keywords_watchagent.txt`。后续如需进一步提高召回，应优先加 VAD/二次确认，而不是继续降阈值。
- TTS 播放阶段允许同一 KWS 引擎监听唤醒词打断；触屏 `×` 强制退出；见 docs/35。

## 3. 服务端噪声文本过滤

`tools/mock-gateway/voice_pipeline.py::is_usable_transcript`：

- 去标点后有效字符 < 2、单字重复 ≤3（“嗯嗯嗯”）、纯语气词（嗯/啊/哦/呃/额/唔/哈/嗨/喂/呀/咦/呐）→ 视为噪声；
- 占位文本/ASR 失败仍拒绝。

`server.py` 的独立 VoiceAgent 分支：不可用转写时不调 LLM、不播“没识别到”的 TTS，只回空 `voice.transcript` + `voice.done`，手表静默结束本轮。

## 4. 真机日志（2026-12-25）

- 19:31:21 `VadEngine: Silero VAD ready: model=vad/silero_vad.onnx threshold=0.35`
- 19:32:52 `command onset rms=541 silero=true`（轻声也能起说；旧版 700/3 帧会漏掉）
- 19:32:53 `voice.partial: 今天天气。` → `今天天气怎么样？`
- 19:32:54 `vad rms=260 silero=false speech=true`（Silero 在静音处正常回落）
- 单元测试：`python -m unittest test_dsh_voice test_voice_pipeline` → `Ran 18 tests OK`。

## 5. 局限与下一步

- Silero 是语音/非语音 VAD，能区分环境稳态噪声与人声，但**不能区分“用户说话”和“旁边别人说话”**；若需要声纹门控要另加说话人验证。
- 它不是降噪（不改变送入 ASR 的波形）；SenseVoice 本身对噪声有一定鲁棒性，后续可评估 RNNoise/DeepFilterNet 等真正降噪前端，但需注意手表 32 位 armv7 实时性与语音失真。
- 端点条件最新版本已改好并安装（19:34），还需在安静房间做一次完整“起说→结束→回复”确认；PC 音箱回放受佩戴位置影响，建议直接佩戴实测。
