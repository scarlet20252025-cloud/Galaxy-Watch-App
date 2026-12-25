# Qwen3-TTS 服务器语音后端（coopanion-soft-voice）与语音收尾验证

日期：2026-12-25。范围：把 WatchAgent 服务器端 TTS 从 Windows SAPI 切换为本地
`coopanion-soft-voice`（Qwen3-TTS 0.6B Base）音色；并修复/复测按住说话手势。

## 1. 先分清“自带 TTS”是哪一层

- **手表系统自带 TTS**：Samsung TTS 引擎（系统设置里可换引擎/语音，也可 sideload 第三方 TTS），
  但 WatchAgent **目前不用它**。
- **WatchAgent 当前语音回复**：`tools/mock-gateway/voice_pipeline.py` 在服务器端合成 PCM，
  经 `/ws/voice` 以二进制发给手表，手表 `AudioTrack` 播放。此前用的是 Windows SAPI
  `Microsoft Huihui Desktop`。
- 换声音 = 换服务器端 TTS 后端，手表 APK 不需要改（协议仍为 16 kHz 单声道 PCM16）。

## 2. coopanion-soft-voice 运行包与音色

- 仓库：`https://github.com/scarlet20252025-cloud/coopanion-soft-voice`
- 本地便携版 0.5.10：
  `E:\MC\gpt\coopanion-soft-voice\.runtime\release-0.5.10-final\coopanion-local-voice-0.5.10-windows-x64`
- 便携包自带 Python 3.12 + Qwen3-TTS 0.6B Base Q8 原生 Vulkan 引擎 + `soft-child-design-2` 音色。
- 0.5.10 便携包是 **speech-only 固定音色版**，只接受 `soft-child-design-2`；自定义参考音色 ZIP
  需要完整运行时或重建 reference 特征，不能仅替换 wav 文件。
- 绑定 Vulkan 设备（本机验证）：
  - 默认核显：`python\python.exe scripts\activate_portable.py --root .` → `AMD Radeon(TM) Graphics`
  - 独显需显式：`--device-name "NVIDIA GeForce RTX 4050 Laptop GPU"`（本机测试反而更慢，见第 4 节，已切回核显）

## 3. 网关接入方式

新增 `tools/mock-gateway/coopanion_tts.py`：

- 由便携包的 `python\python.exe` 运行（只有它有 `coopanion_soft_voice` + numpy 依赖）。
- `--serve` 模式：启动时加载 `NativeEngine`，stdout 输出一行 `{"event":"ready"}`；之后每行
  JSON 请求 `{"text": "...", "output": "x.wav"}`，返回 `{"ok": true, "wav": ..., "seconds": ...}`。
- 内部用 `speech_text.model_speech_pieces()` 分句（每句 ≤60 字，避免原生引擎的长度上限），
  用 `synthesize_stream(piece, "accepted", receive)` 收集 float32 块，写 24 kHz 单声道 PCM16 WAV。

`voice_pipeline.py`：

- 新增 `synth_coopanion_pcm(text, runtime)`：全局单例 helper 进程 + 锁；每次请求写临时 WAV，
  失败杀进程重试一次；用现有 `wav_to_pcm16k()` 转成 16 kHz PCM16。
- 新增统一入口 `synth_tts_pcm(text, voice=..., backend="sapi", coopanion_runtime="")`；
  `backend="qwen"` 走 Qwen3-TTS，默认仍 `sapi`（保留回退能力）。

`server.py`：

- 新参数 `--tts-backend {sapi,qwen}` 和 `--coopanion-runtime`（也可用环境变量
  `COOPANION_TTS_RUNTIME`）；`qwen` 必须给 runtime 路径，否则启动报错。
- 启动：`python tools/mock-gateway/server.py --port 8765 --voice-mode tts --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22 --tts-backend qwen --coopanion-runtime "E:/MC/gpt/coopanion-soft-voice/.runtime/release-0.5.10-final/coopanion-local-voice-0.5.10-windows-x64"`
- LLM 相关环境变量：`WATCH_LLM_URL`（OpenAI 兼容 base URL 或完整 `/chat/completions`）、`WATCH_LLM_MODEL`、`WATCH_LLM_API_KEY`；不传时回退占位回复，命令行的 `--llm-url/--llm-model/--llm-api-key` 优先于环境变量。
- 语音日志增加 `tts=qwen|sapi` 字段，便于确认实际后端。

## 4. 实测数据（2026-12-25）

| 项目 | 结果 |
|---|---|
| 便携包单次合成（AMD 核显） | 4.32s 音频，`elapsedMs=8704`，日志 `TTFA 6044.3 ms`、`RTF 2.008` |
| 网关内首次调用（AMD 核显，含加载） | 4.8s 音频 / 4.95s |
| 网关内第二次相同文本 | 4.8s 音频 / 0.02s（引擎 PCM 缓存命中） |
| RTX 4050 显式绑定测试 | 3.76s 音频 / 27.6s（`CodecDecode 20277.2 ms`，首跑明显更慢；已回切 AMD 核显） |
| 真机按住说话（Qwen 后端） | 录音 3.90s（124800 字节）→ Vosk 未识别到有效语音 → 占位回复 → `tts=qwen` → `pcm_bytes=138240`（4.32s）→ 界面显示 `🎤（Vosk 未识别到有效语音）` 与回复文本，并回到「按住说话（16k PCM）」待机 |

真机网关日志节选（2026-12-25 15:45）：

```
voice.end bytes=124800 duration=3.90s
voice pipeline asr=vosk llm=placeholder tts=qwen transcript='（Vosk 未识别到有效语音）' reply='我已收到你的语音。这是本地服务器合成的语音回复。' pcm_bytes=138240
voice audio sent bytes=138240
```

## 5. 按住说话手势修复

真机测试时发现：从语音按钮开始滑动手势会让 `awaitRelease()` 被取消，旧代码在 `awaitRelease()`
之后才调用 `onVoiceHoldEnd()`，导致录音停不下来（需再点一次录音条才结束）。已在
`AgentApp.kt` 改成：

```kotlin
onPress = {
    onVoiceHoldStart()
    try { awaitRelease() } finally { onVoiceHoldEnd() }
}
```

重新构建安装后真机复测（Qwen 后端那次录音）：按下 → 录音 → 4 秒后松开 → 自动进入
`等待回复…` → 收到回复并回到待机，未再出现卡录音。测试滚动时也不要从语音按钮起手
（这一手势语义本身有歧义），后续可再改成滚动/按住互斥的 `awaitEachGesture` 处理。

## 6. 已知限制与后续

- Qwen3-TTS 在 AMD 核显上 RTF≈2，一次回复约 5 秒；首包延迟对实时语音偏高，后续可评测独显预热后
  的稳定表现、缓存/预合成短句、或改用流式合成。
- 当前 `synth_tts_pcm` 同步阻塞网关事件循环（SAPI 原本也是）；后续可放线程池/独立 worker 服务。
- 仍是半双工 PCM16；Opus、AEC、VAD 打断、真实 LLM 尚未完成。
- 自定义音色包（非 `soft-child-design-2`）需要完整 CUDA/PyTorch 运行时，便携 speech-only 包不支持。
- 用户建议参考的 DSHgo 设计笔记见 [docs/23](23-dshgo-design-study.md)。

## 7. 音量归类：把语音播放归到“语音助手”

2026-12-25 用户指出：手表音量设置里有「媒体 / 系统 / 语音助手」分类，希望 WatchAgent 的语音
归到语音助手而不是媒体。`VoiceController.startTrack()` 原来使用
`AudioAttributes.USAGE_VOICE_COMMUNICATION`，现改为：

```kotlin
AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANT)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()
```

真机验证（15:56）：

- `logcat` 的 `VoiceController` 日志：`usage=16 contentType=1 stream=AudioAttributes: usage=USAGE_ASSISTANT content=CONTENT_TYPE_SPEECH`；
- `adb shell dumpsys audio` 中该 App 的 AudioTrack 记录为
  `package:com.scarlet.watchagent type:android.media.AudioTrack attr:... usage=USAGE_ASSISTANT ...`；
- 系统音频策略存在 `STREAM_ASSISTANT` / `VOLUME GROUP AUDIO_STREAM_ASSISTANT`，与设置中的「语音助手」音量对应。

（当前 `AudioTrack` 额外打印了上面的属性日志，便于后续回归确认；正式发布可降级为 debug 日志。）

## 8. 语音手势噪声抑制（2026-12-25 第 12 轮）

滚动会话时如果手指从「按住说话」按钮起手，`detectTapGestures` 仍会先触发 onPress，随后因
滚动被取消，`try/finally` 会调用 onVoiceHoldEnd；之前这会产生 0.1 秒级录音并让服务器新增一条
「（Vosk 未识别到有效语音）」消息。`VoiceController` 现在加了最小时长门槛：

```kotlin
private const val MIN_VOICE_BYTES = SAMPLE_RATE * 2 * 3 / 10 // 0.3 秒
// finally 中：bytesSent < MIN_VOICE_BYTES 时不发 voice.end，直接 close("too-short") 并回 IDLE
```

真机验证（16:03–16:04）：

- 快速点按语音按钮：网关只收到 `voice.start` 后客户端关闭（无 `voice.end`），App 回到
  `按住说话（16k PCM）`，会话没有新增消息；
- 按住 2.5 秒：网关收到正常 `voice.end`，Vosk 识别「楼主 说」，Qwen3-TTS 返回回复，
  App 显示 `🎤 楼主 说` 与回复并回到待机，链路不受影响。

