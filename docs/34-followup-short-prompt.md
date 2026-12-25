# 短应答“我在” + AI 自主追问跟随聆听（2026-12-25 18:38）

用户要求：
1. 唤醒应答只说“我在”，去掉“请说”，减少等待；
2. AI 可以主动决定是否继续聆听：回答不准确/需要追问时，回答完后自动重新打开等待输入，
   用户不必再次说唤醒词。

## 1. 实现

### 1.1 短应答
- `VoiceRuntime.WAKE_PROMPT` 与 `VoiceController.WAKE_PROMPT` 从 `"我在，请说。"` 改为 `"我在"`。
- 实测 TTS（sherpa xiao_ya）：
  - 旧：“我在，请说。” 18:29:53.350→55.787 = **2.44s**
  - 新：“我在” 18:37:56.632→58.337 = **1.71s**（含合成/播放）
  - 约省 **0.7s** 的唤醒等待。

### 1.2 AI 控制 follow_up
- `tools/mock-gateway/voice_agent.py`：
  - 新增工具 `request_follow_up(reason)`，系统提示要求：用户话语不完整/信息不足/可能误识别或需要追问时
    先调用该工具，再提出追问；提醒模型不需要追问时不要调用。
  - `VoiceAgent.reply_ex(transcript, session_id) -> (answer, follow_up)`；
    `reply()` 保持旧接口（返回文本）。
  - 安全网：最终回答以 `？`/`?` 结尾，或包含“告诉我/再说一次/请补充/哪个城市/确认一下/你是想”
    等追问提示词时也令 `follow_up=True`（模型未调用工具时仍可继续对话）。
  - 每次追问后最多连续自动跟随 6 轮（防止无限循环）；新一轮唤醒会重置计数。
- `tools/mock-gateway/server.py`：独立 VoiceAgent 模式在 `voice.reply` 中新增 `"follow_up": bool`；
  日志打印 `follow_up=`；DSH/旧 mock 路径不带该字段（默认 false）。
- `watch-app/.../voice/VoiceController.kt`：
  - `voice.reply` 读取 `follow_up`；TTS 读完且 `voice.done` 到达后，若 `follow_up=true` 不进入 IDLE，
    而是调用 `startFollowUp()`：不播唤醒应答，直接重置 `turnId`、打开新语音 WebSocket、进入
    commandMode 的 VAD 聆听窗口（label “请继续说…”，同样 6s 无语音放弃、最长 8s、静音 650ms 结束）。
  - 用 `webSocket === socket` 守卫 `onClosed/onFailure`，防止旧连接回调把新跟随轮次的
    `stopRequested` 置 true；`followUpMode` 控制界面/悬浮球文字。
  - 手动按住说话与首轮唤醒均重置 followUp 状态。
- `VoiceOrbView`：`CONNECTING/RECORDING` 标签遇“继续”显示 `请继续说…`；其余仍显示
  `正在连接… / 请说指令…`。悬浮窗在跟随聆听期间保持显示，结束才淡出。

## 2. 真机验证（18:37–18:38）

1. 唤醒（PC 扬声器“你好小智，今天天气怎么样？”测试声源）：
   - `WakeWordService: wake word: 你好小智`
   - `LocalTts ... text=我在`，1.71s 后 `utterance done`
   - VAD 采集命令；SenseVoice 0.34s 得 `天气怎么样？今天天气怎么样？`
2. 第一轮 VoiceAgent：
   - 模型调用 `request_follow_up({"reason": "用户询问天气但未说明城市，需要追问城市名"})`
   - `follow_up=True`，回复“你没说在哪座城市，你想问哪个城市的天气？”
   - 网关 `voice pipeline standalone ... follow_up=True`；
     手表日志 `voice.reply received follow_up=true`。
3. TTS 说完（18:38:12.653）后自动跟随：
   - 手表 **没有再次说唤醒词**，直接进入 listening：18:38:13.787 起持续 `vad rms=... speech=false`，
     随后 `command onset ...`；说明 `startFollowUp()` 自动重开麦克风成功。
4. 第二轮（在跟随窗口说“广州”）：
   - SenseVoice：`广州广州。`（0.33s）
   - VoiceAgent 调用 `get_weather({"city":"广州"})`（3.91s），结合上一轮记忆回复：
     “广州现在阴天，气温十二度，体感九度左右，今天大概十到十五度，降水概率七成多，出门记得带伞。”
   - `follow_up=False` → 说完后回到 IDLE，悬浮球淡出。

## 3. KWS 5 分钟灭屏耗电采样（18:31–18:36）

- 条件：KWS `WakeWordService` + `AgentConnectionService` 均前台运行；`input keyevent KEYCODE_SLEEP`
  后静置 300s，无语音交互；电池未充电。
- 结果：`Charge counter` 179772 → 177216 µAh，消耗 **2.556 mAh**，平均 **30.7 mA**；
  电量 63%→62%。417mAh 电池按此粗估全天待机约 **13.6 小时**（单次短样本，仅参考）。
- 对比：之前无 KWS、仅控制面 FGS 的 10 分钟灭屏测得 0.852mAh / 10m7s ≈ **5.1 mA**（约 82h 估算）。
  即 KWS 常驻麦克风监听额外约 **25 mA**，是续航的主要新开销。
- 原始文件：`E:/肥鱼不乐园/battery-kws-start.txt`、`battery-kws-end.txt`。
- 优化建议（尚未实施）：仅在屏幕亮/充电时 KWS；或 duty-cycle 监听（如每 1s 听 0.8s，会降唤醒率）；
  或手表端用更低功耗 KWS 模型/硬件 DSP。当前保留全天候唤醒，耗电代价明显。

## 4. 已知限制

- 跟随聆听仍用同一套能量 VAD；环境噪声较高时可能触发 `max duration`（本次第二轮录到 8.3s 才结束），
  SenseVoice 仍正确识别“广州广州。”。
- `follow_up` 安全网会把任何以问号结尾的回答视为继续聆听（例如反问句/澄清句），可通过工具/提示词继续优化。
- 短应答“我在”合成耗时 1.7s 中大部分是 TTS 引擎启动/合成；若要进一步缩短可预合成固定提示音
  （播放一个短音频文件/提示音），当前未做。
