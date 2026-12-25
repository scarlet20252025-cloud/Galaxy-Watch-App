# 语音服务迁移到 PCSERVER（10.13.24.1）+ 服务端 TTS + 提前监听/回声门控（2026-12-25 21:15–21:32）

## 1. 当前语音/AI 服务到底在哪

- **AI 模型本身是云端**：`VoiceAgent` 调用阿里云 Token Plan 的 OpenAI 兼容接口
  `https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`，模型
  `deepseek-v4.1-flash-1214`，key 从环境变量 `VOICE_AGENT_API_KEY`（远端 `.env`）读取。**不是本机推理**。
- **语音网关已迁移到 SSH 主机 10.13.24.1（PCSERVER）**：
  - 主机：Xeon E-2244G 4C8T / 16GB RAM / Win10 教育版 / Python 3.14.5 / sherpa-onnx 2.0.4 / numpy 2.5.5。
  - 目录 `C:\Users\PCserver\watch-gateway`：`tools/mock-gateway/`、`models/sensevoice/`（SenseVoice int8）、
    `models/xiao_ya/`（xiao_ya VITS）、`logs/voice.log`、`run-voice-server.cmd`、`.env`（密钥，不入库）。
  - 计划任务 `WatchVoiceGateway`（ONSTART，SYSTEM）启动；监听 `0.0.0.0:8766`（日志确认）。
  - 启动参数：`--host 0.0.0.0 --port 8766 --voice-mode tts --sherpa-asr-model ...sensevoice
    --tts-backend sherpa --sherpa-tts-model ...xiao_ya --voice-agent`。
  - ASR（SenseVoice）、TTS（sherpa-onnx xiao_ya）和网关都在远端；**手表不再做 TTS 合成**。
  - 控制面 DSH 会话（`ws://.../ws/agent`）仍在本地 PC 网关 8765 + DSH 中继 19390；
    手表 `VoiceController.voiceUrl()` 默认改为 `ws://10.13.24.1:8766/ws/voice`（可用 prefs 覆盖）。
  - 手表能直连 10.13.24.1:8766（`toybox nc ... rc=0`；PC 也通）。
- 远端实测（21:17，首次请求含模型冷加载）：ASR 0.14s、云 LLM 1.57s、TTS 1.58s（189728B 等）。
  重启后预热门日志：`sherpa TTS prewarmed in 1.46s`；后续真机回复 TTS 仅 **0.47–0.53s**
  （189728/264312 字节 PCM16 16k）；总 `end_to_reply` 约 1.7–2.5s（含云 LLM 1–2 次调用）。
- 服务端 `voice_pipeline.clean_for_tts()` 在合成前剥离 Markdown/代码块/列表符号，避免把 `**`、反引号念出来。

- 最终复测（21:38，Windows 本地 WebSocket 客户端 → 10.13.24.1:8766）：2.45s 命令音频按
  100ms 分片快速发送（0.8s 发完），`voice.transcript` 2.02s、`voice.reply` 2.07s、
  `voice.done` 2.39s，PCM 147,212 字节；即热态下 ASR+云 LLM 约 1.2s、TTS 约 0.32s；
  计划任务 `WatchVoiceGateway` 状态正常，服务端日志有 `sherpa TTS prewarmed in 1.46s`。

## 2. 手表端：服务端 PCM 播放、预制 ACK、提前监听与回声门控

- **不再使用手表本地 TTS**：`VoiceController` 移除 `LocalTts` 字段；`VoiceRuntime` 不再绑定
  WatchAgent TTS 引擎；实测 `am start` 后只有 `com.scarlet.watchagent` 一个进程，无 ttsengine 进程。
- **预制首句**：`assets/voice/ack_wozai.pcm`（22,582 字节，16k mono PCM16，约 0.71s，“我在”），
  唤醒时直接用 AudioTrack 播放，不等任何模型合成/加载。
- **服务端 TTS 播放**：`voice.reply` 后等待二进制 PCM，缓冲到 `voice.done`，随后 AudioTrack 播放；
  文本与 PCM 都来自远端网关。
- **提前监听**：
  - ACK 播放期间：`suppressBargeInWhilePlaying=true`，丢弃所有麦克风帧并清 preRoll，
    **ACK 完成后才开始命令监听**；此前“我在”被录进 transcript 的回声串录已修复
    （实测后续 partial 不再出现“我在”）。
  - 回复 TTS 播放期间：立即用新 turn 打开新的 `/ws/voice` 命令 socket 并开麦；利用服务端 PCM
    的 100ms RMS envelope 与 `AudioTrack.playbackHeadPosition` 构造参考回声，
    `ref` 取最近 4 帧最大值；当 `micRms > max(echoGain*ref,100)*2 + 400` 连续 2 帧判定用户
    barge-in，立即停止播放并只发送从该时刻起的帧（被压制的回声帧不进 preRoll）。
  - 实测（21:27）：服务端回复 264,312 字节（约 8.26s），播放/监听 21:27:49.5–21:27:56.2，
    静默期间无误触发；用户开口时 `barge-in during playback rms=5428 ref=3048 gain=0.68`，
    随后捕获新指令并进入新 turn。若 `follow_up=false` 且无人打断，播放完静默结束本轮。
  - 局限：这是基于已知播放包的**能量门控回声抑制**，不是真正的声学 AEC；强混响/大音量
    或用户声音很轻时仍可能误判，后续可在服务端做参考信号抵消。
- **双击强制退出**：`VoiceOrbView` 删除右上角 X 按钮及绘制；改为在悬浮球任意位置 **380ms 内双击**
  触发 `cancelListener`（`VoiceRuntime.cancel()`），单指点击仍被消费不漏到下层；错误态文案改为
  “出错了 · 双击退出”。实测 21:31:28 唤醒 → 双击 → 21:31:32.839 `VoiceOverlay: system overlay removed`。
- 保留 Markdown 显示在屏幕，但 TTS 文本由服务端清理；手表不再加载 63MB TTS 模型/引擎 APK。

## 3. 静默唤醒调查（为什么第三方很难像系统应用一样无声）

- `dumpsys package com.samsung.android.bixby.wakeup` 实测：`codePath=/system/app/BixbyWakeup`，
  `flags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA ]`，并持有
  `android.permission.CAPTURE_AUDIO_HOTWORD`（granted=true）与 `RECORD_AUDIO`。
  系统唤醒应用是 `/system/app` 系统应用 + 特权 hotword 权限，不需要第三方 FGS 通知。
- 我们的应用是第三方普通安装；Android 14+ 对后台麦克风强制要求 microphone 类型 FGS +
  可见通知 + 系统麦克风隐私指示。把 `WakeWordService` 通知渠道改为 `wake_word_silent_v2`、
  `IMPORTANCE_MIN` 后，`dumpsys notification` 仍显示 `importance=2`（系统对 FGS 通知有下限），
  只能做到静默/低打扰，不能彻底消失。`SYSTEM_ALERT_WINDOW` 还会触发系统
  `AlertWindowNotification`（“正在其他应用的上层显示内容”）。
- 真正静默需要：系统签名/特权权限（`CAPTURE_AUDIO_HOTWORD`）、把应用放进 `/system`（需要 root/刷机），
  或改 BixbyWakeup 等系统应用/用 Shizuku 以 shell UID 运行热词服务等非标准方案；当前未做，
  也不建议为了静默去 root（Knox/保修/支付风险已在 docs/09 记录）。
- 目前实际选择：**关闭常驻唤醒以省电**（见下节），需要时在 WatchAgent 设置里打开“语音唤醒”…
  （本轮结束时已把 preferences 的 `wakeword_enabled` 设为 false 并停掉服务）。

## 4. 高耗电功能已关闭（用户 21:28 要求）

- 强制停止 WatchAgent 与 WatchAgent TTS 引擎进程；**卸载 `com.scarlet.watchagent.ttsengine`**；
  `tts_default_synth` 恢复为 `com.samsung.SMT`；`wakeword_enabled=false`（run-as 修改并回读）；
  `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、`svc power stayon false`；
  `ps` 确认无 watchagent 进程，`mWakefulness=Dozing`。
- 远端 `WatchVoiceGateway` 计划任务继续运行（不连接手表时不耗手表电）；本地 DSH 控制面网关/中继保持原状。
- 重新使用：手表打开 WatchAgent → 设置里打开“语音唤醒”（会按需启动麦克风 FGS）或点按说话；
  语音会自动连 `ws://10.13.24.1:8766/ws/voice`。

## 9. 2026-12-25 21:47–21:50 复测：同 socket 提前监听 + follow_up 两轮

修复“回复后又显示出错”：`voice.done` 不再新建 socket，而是复用当前回复 WebSocket 直接发下一轮
`voice.start`（详见 `VoiceController.startEarlyListeningWithPlayback` 与提交 a8156284e2）。

- 21:47 按住说话：“现在几点了？”→ 回复“现在是晚上九点四十七分。”→ AudioTrack 正常播放，
  无新 socket、无“语音连接失败”，播放结束后悬浮球淡出。
- 21:50 追问两轮：按住说“今天天气怎么样？”→ ASR 识别为“今天天气。”→ 追问回复
  “你想查哪个城市的天气？”（`follow_up=true`，early listen 在播放期间开麦）；
  播放到约 2.06s 时用户说“广州”触发 barge-in，停止上一段播放并录制新指令；
  第二句识别“去广州。”→ 工具 `get_weather("广州")` → 回复长天气并正常播放，`follow_up=false`，
  播放结束后自动 IDLE、无错误。
- 服务端日志显示同一连接先 `voice.end` → 回复，再在同一连接收到新一轮 `voice.start`（turn_id 不同），
  证明协议与实现支持同 socket 多轮；第二句后再次 `voice.start` 用于 early listen，随后客户端无语音正常关闭。
- 测试后恢复省电：`stay_on_while_plugged_in=0`、`screen_off_timeout=15000`、`svc power stayon false`，
  WatchAgent force-stop，Dozing。
