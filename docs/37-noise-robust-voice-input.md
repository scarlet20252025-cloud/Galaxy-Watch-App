# 抗噪语音输入优化（2026-12-25）

## 1. 手表端自适应能量 VAD

`watch-app/.../voice/VoiceController.kt` 的录音循环：

- 维护慢速噪声底 `noiseFloor`（初始 80 RMS；仅在未起说且 `rms < 1500` 时按 `0.94/0.06` EMA 更新）。
- 起说阈值：`onsetThreshold = min(1800, max(700, noiseFloor * 3.2))`
  - 安静环境仍为 700 RMS，不牺牲灵敏度；
  - 稳定环境噪声（风扇/电视底噪 300–500）会把阈值抬到约 1000–1600，避免误触发；
  - 上限 1800 保证贴近手表说的正常语音（实测 1500–3500 RMS）仍能触发。
- 起说需连续 **3 帧**（300 ms）超阈值，压掉短促噪声/碰撞。
- 保持阈值：`keepThreshold = min(1500, max(250, noiseFloor * 1.8))`，停顿 1.3s 才结束、最长 15s；稳态噪声不再让录音一直拖到 15s。
- TTS 播放期间丢弃麦克风帧（SM-L310 无 AEC），播完 200ms 后再开麦，避免自听。
- 服务端仍接收完整 PCM（含 pre-roll），不削减语言内容；SenseVoice `use_itn=True, language=zh`。

## 2. 服务端噪声文本过滤

`tools/mock-gateway/voice_pipeline.py::is_usable_transcript` 增加：

- 去标点后有效字符 < 2 → 视为噪声；
- 单一字符重复 ≤3（如“嗯嗯嗯”）→ 视为噪声；
- 纯语气词（嗯/啊/哦/呃/额/唔/哈/嗨/喂/呀/咦/呐）→ 视为噪声；
- 占位文本/ASR 失败仍拒绝。

`server.py` 的独立 VoiceAgent 分支：不可用转写时 **不调用 LLM、不播报“没识别到”的 TTS**，只回空 `voice.transcript` + `voice.done`，手表静默回到待机/等待唤醒。这样噪声误触发不会产生无意义对话或“自问自答”式的提示音。

## 3. 唤醒词与强制退出（同日）

- TTS 播放阶段允许同一个 KWS 引擎监听唤醒词：唤醒词 → 停止 TTS → 重新“我在→等待输入”。
- 唤醒词配置只有一份：`watch-app/app/src/main/assets/kws/wenetspeech/keywords_watchagent.txt`（已入 Git），普通唤醒与打断共用。
- 悬浮球右上角触摸 `×`（`VoiceOrbView`）强制取消；错误态点击任意处退出；浮窗模态消费触摸，不再漏到底层应用。
- 实测日志：
  - 19:18:28 `state=PLAYING voiceActive=false` → 19:18:28.715 `KWS listen start` → 19:18:34.640 `wake word: 你好小智` → 新回合 `ACKNOWLEDGING/CONNECTING/RECORDING`（打断成功）。
  - 19:14:57 overlay shown → tap (357,98) → 19:15:00 overlay removed（触屏取消成功）。
  - 单元测试：`python -m unittest test_dsh_voice test_voice_pipeline` → Ran 18 tests OK。

## 4. 局限与下一步

- 这是能量 VAD + 自适应噪声底，不是神经网络 VAD；人声级噪声（如旁边有人说话）仍可能被当成指令，需要更强的 Silero VAD/声纹门控（后续可在手表接入 sherpa-onnx VAD 模型）。
- 唤醒词 KWS 仍为 wenetspeech 3.3M int8，阈值未动（避免牺牲唤醒率）；噪声环境下若不理想可单独调 `keywordsThreshold`。
- 实测环境是 PC 音箱回放，非真实佩戴噪声场景；建议在佩戴、电视/风扇/户外场景下再采日志校准 `onsetThreshold` 上限与 `noiseFloor*` 系数。
