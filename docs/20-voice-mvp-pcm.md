# 语音 MVP：点按说话 → PCM16 流式 WebSocket → Mock 网关回传播放（2026-12-25）

> 后续（第 5 轮）：交互已改为**按住说话**，服务器默认加上了 SAPI 中文 TTS 管线（`--voice-mode tts`，仍保底 `echo`），详见 [docs/21](21-voice-hold-to-talk-and-tts-pipeline.md)。本页保留最初的 echo 版验证记录。

> 目标：打通 [docs/05](05-roadmap.md) 语音路线的**最小闭环**——手表端录音 → 通过独立 WebSocket 把音频流发给网关 → 服务器返回文本与音频 → 手表播放。
> 当前实现按要求做了 **PCM16 16 kHz 单声道**（还没上 Opus），服务器是 Mock 网关（回显音频 + 占位 ASR/TTS 文本），**还没有接真实的 ASR/LLM/TTS**。真机已验证录音、流式上传、语音结束、回传音频播放与状态复位。

## 1. 新增/改动

| 文件 | 说明 |
|---|---|
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceController.kt` | 语音控制器：OkHttp WebSocket（`/ws/voice`）、`AudioRecord` 16 kHz 单声道 PCM16 采集（100 ms/3200 字节分片）、`AudioTrack` 播放回传 PCM、状态机（IDLE/CONNECTING/RECORDING/WAITING/PLAYING/ERROR） |
| `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt` | 会话详情底部原「语音输入（即将接入）」占位改为可点击的语音面板；显示录音计时、ASR/TTS 文本；接入 `rememberLauncherForActivityResult` 申请麦克风权限；`AgentApp` 持有 `VoiceController` 并在销毁时 `release()` |
| `watch-app/app/src/main/AndroidManifest.xml` | 新增 `android.permission.RECORD_AUDIO` |
| `tools/mock-gateway/server.py` | 同一端口新增 `/ws/voice` 路径：识别 `voice.start` / 二进制 PCM 帧 / `voice.end`；回 `voice.transcript`、`voice.reply`、二进制回显 PCM、`voice.done` |

**语音端点推导**：取控制面 endpoint（默认 `ws://127.0.0.1:8765/ws/agent`），把 `/ws/agent` 换成 `/ws/voice`（即 `ws://127.0.0.1:8765/ws/voice`）。正式网关可沿用该路径约定。

## 2. 语音协议（v1，当前实现）

```text
客户端 → 网关（文本）: {"v":1,"type":"voice.start","turn_id":"<uuid>","format":"pcm16","sample_rate":16000,"channels":1}
客户端 → 网关（二进制）: PCM16 little-endian 16 kHz mono，100 ms 一块（3200 字节）
客户端 → 网关（文本）: {"v":1,"type":"voice.end","turn_id":"<uuid>"}

网关 → 客户端（文本）: {"v":1,"type":"voice.ready","turn_id":"..."}
网关 → 客户端（文本）: {"v":1,"type":"voice.transcript","turn_id":"...","text":"..."}
网关 → 客户端（文本）: {"v":1,"type":"voice.reply","turn_id":"...","text":"..."}
网关 → 客户端（二进制）: 回传 PCM16（当前 Mock 为原样回显）
网关 → 客户端（文本）: {"v":1,"type":"voice.done","turn_id":"..."}
```

- Mock 当前行为：收到 `voice.end` 后把录到的 PCM 原样分块回传，并发送「(Mock) 收到 X 秒音频」与「(Mock TTS) 回传 N 字节 PCM16」两条文本。
- 正式网关应替换为：VAD → 流式 ASR → LLM → 流式 TTS；文本事件可扩展 `asr.partial` / `llm.delta` / `tts.delta` 等；音频编码升级为 Opus。
- `VoiceController` 目前只处理上述事件；`voice.error` 会置为 ERROR 状态。

## 3. 交互与权限

- 会话详情滚动到底部：语音面板默认显示 `点按说话（PCM16 16 kHz）`。
- 点一下开始：
  - 未授权时通过系统权限对话框申请 `RECORD_AUDIO`（本机调试用 `adb shell pm grant com.scarlet.watchagent android.permission.RECORD_AUDIO` 直接授予）；
  - 连接 `/ws/voice`，`onOpen` 后发 `voice.start` 并启动 `AudioRecord`（`VOICE_RECOGNITION` 源，16 kHz，单声道，PCM16）；
  - 录制线程每 100 ms 读取并发送二进制帧；界面每 250 ms 更新 `● 录音中 X.Xs · 点按停止`。
- 再点一下停止：`voice.end` → `等待回复…`；收到文本显示 `ASR：…`、`TTS：…`；收到二进制用 `AudioTrack`（`USAGE_VOICE_COMMUNICATION`）播放，显示 `正在播放回复…`；收到 `voice.done` 后恢复 `点按说话…` 并保留本轮 ASR/TTS 文本。
- 半双工：录音时不会播放；只有停止并收到回传后才播放。

## 4. 真机验证（SM-L310，2026-12-25 14:48–14:50）

环境：mock 网关运行在电脑 `127.0.0.1:8765`，`adb reverse tcp:8765 tcp:8765`，`pm grant RECORD_AUDIO`，App 已连接控制面（快照 4 会话、2 待审批）。

| 步骤 | 结果 |
|---|---|
| 点按语音按钮 | UI：`● 录音中 3.4s · 点按停止`；网关日志：`voice client connected` → `voice.start` → 持续 `voice audio received bytes=32000/64000/96000/128000...` |
| 再点停止 | UI：`正在播放回复…`、`ASR：(Mock) 收到 14.7 秒音频`、`TTS：(Mock TTS) 回传 470400 字节 PCM16`；网关日志：`voice.end bytes=470400 duration=14.70s` → `voice echo sent bytes=470400` → `voice client close` |
| 等待播放结束（约 14.7 s 音频） | UI 回到 `点按说话（PCM16 16 kHz）`，ASR/TTS 文本保留；无崩溃 |
| 第二次录音（中途发现按钮位置随文本消失而上移，按正确坐标停止） | 网关日志：`voice.end bytes=851200 duration=26.60s` → 回显 851200 字节；UI 显示 ASR/TTS 文本；证明重复使用可用 |

**修复记录**：第一次测试崩溃于 `VoiceController.kt:253`，异常 `java.lang.IllegalFormatConversionException: f != java.lang.Integer`（`%.1f`.format(Int 秒数)），改为 `bytesSent / (SAMPLE_RATE * 2.0)` 的 Double 后正常。`logcat -b crash` 已确认后续无新崩溃。

**交互改进（已构建，尚未二次真机复测）**：第二轮录音时，因语音面板的旧 ASR/TTS 行被清空、列表重新排版，按钮位置发生移动，导致第二次点击 stop 的坐标偏移。已改为 `post()` 在未提供新 transcript/reply 时保留旧文本（新的到达后覆盖），避免录制中布局跳动。`:app:assembleDebug` 通过。

**未验证/限制**
- 没有真实 ASR/LLM/TTS；Mock 只是回显音频 + 占位文本。
- 没有 Opus 编码（当前 PCM16 16 kHz 单声道 = 256 kbps），弱网带宽/流量未测。
- 没有 AEC/barge-in；半双工，不做边播边录。
- 录音只在 Activity 可见、用户点按期间进行，没有用前台服务；长会话/熄屏保活未做。
- 播放结束后的 `AudioTrack` 只在 `voice.done` 后延迟 300ms stop/release，未根据实际播放进度精确 drain；长音频（14.7s）实际能播完并复位。
- 语音结果只显示在语音面板，不写入会话消息流；没有语音失败重试/取消按钮。
- 走同一 mock 网关端口，实际生产要正式网关同时处理 `/ws/agent` 与 `/ws/voice` 并做好鉴权（当前无 TLS/无 token）。

## 5. 下一步

1. 真实语音服务适配：`/ws/voice` 接 ASR（流式）、LLM、TTS（流式）；事件协议先在网关层定好再替换 Mock。
2. Opus 编码（Android 端用 libopus/Concentus，或先用 PCM 跑通再压缩）；带宽/耗电对比。
3. 半双工→可打断：AEC 真机评估、`AudioManager.setCommunicationDevice`、蓝牙耳机路径。
4. 语音 UI 优化：录音时长、音量波形（App 内 Compose 可画）、取消/重试；语音内容写入会话消息。
5. 前台服务/持续唤醒方案（参见 docs/03）。
