# KWS 误唤醒、门控与待机耗电实测（2026-12-25 20:00–20:38）

## 1. 关键结论（先看）

- 20:00–20:15 的 15 分钟测试**不是有效待机数据**：KWS 在 20:01:32 误唤醒「你好小智」，
  悬浮球代码的 `SCREEN_BRIGHT_WAKE_LOCK` 点亮屏幕；加上当时 `screen_off_timeout=1800000`
  （30 分钟）和 20:02:44 的 motion wake，屏幕几乎整段亮着，平均 **74.8 mA**（22%→15%）。
- 把 `keywordsThreshold` 从 0.2 **回退到 0.25**，并把屏幕超时恢复 **15000 ms**、关闭常亮
  （`stay_on_while_plugged_in=0`、`svc power stayon false`）。
- 真正 Dozing + 连续 KWS（不门控）5 分钟：**57.55 mA**；`dumpsys cpuinfo` 显示
  `com.scarlet.watchagent` 占 **42% CPU**（KWS 推理常驻）、audio.service 20%、audioserver 7%。
- 加入**能量门控**后 5 分钟 Dozing：**37.49 mA**（比连续 KWS 降约 35%）；但房间环境声
  仍会较频繁触发 `KWS gate open`，CPU 仍偏高。门控版用 PC 播放 `wake-test-prompt.wav` 已确认
  仍能识别唤醒词并拉起悬浮球（20:38:22 gate open rms=153 → 20:38:25 `wake word: 你好小智`）。
- 尝试过更严格的能量门及 Silero VAD 门控：都出现 gate 打开但**未能识别唤醒词**（pre-roll
  回放不足以弥补门控打开前的音频上下文），已回退到已验证的能量门版本，不再当作可用方案。

## 2. 测试矩阵与原始数据

| 编号 | 时间 | 条件 | 电荷计 µAh | 时长 | 平均电流 | 电量 |
|---|---|---|---|---|---|---|
| A（无效） | 20:00:46–20:15:49 | 忘记关 30min 超时；阈值 0.2；KWS 误唤醒亮屏 | 63048→44304（-18744） | 902s | **74.81 mA** | 22%→15% |
| B | 20:18:15–20:23:17 | Dozing；阈值 0.25；连续 KWS（未门控） | 41464→36636（-4828） | 302s | **57.55 mA** | 14%→12% |
| C | 20:26:05–20:31:06 | Dozing；阈值 0.25；能量门控 KWS | 33796→30672（-3124） | 300s | **37.49 mA** | 11%→10% |

原始文件：`E:/肥鱼不乐园/battery-kws2-*.txt`（A）、`battery-kws3-*.txt`（B）、`battery-kws4-*.txt`（C）。

### A 为什么无效（日志证据）

- `WakeWordService: wake word: 你好小智` 20:01:32；`VoiceOverlay: system overlay shown`；
  `PowerManagerService: Waking up from Dozing ... WAKE_REASON_WAKE_MOTION` 20:02:44；
  `mWakefulness=Awake`、`PowerManagerService.Display holding display`（20:02:44 起）。
- `top`：`com.scarlet.watchagent` 42% CPU，audio.service 20%。

### B 的 CPU 证据

- `dumpsys cpuinfo`（最近 67s）：`43% 1942/com.scarlet.watchagent: 41% user + 2.1% kernel`、
  `17% android.hardware.audio.service`、`6.8% audioserver`。说明不门控时 zipformer KWS
  在 32 位 SM-L310 上常驻推理本身就很贵。

### C 的门控实现与实测日志

- `WakeWordService.listenLoop` 保留 10 帧（1s）pre-roll + 1.2s hangover；仅当
  `rms >= max(150, noiseFloor*1.6)` 时打开 KWS，静音时 `engine.resetStream()` 并跳过推理；
  每次 `KwsEngine.accept()` 前按 100ms 分块送 PCM。
- 唤醒验证：20:38:22.543 `KWS gate open rms=153 preRoll=5` → 20:38:25.962
  `wake word: 你好小智` → `VoiceOverlay: system overlay shown`。
- 补充验证（20:45，手表自身 TTS 回放“你好，小智”）：KWS gate 打开后稳定触发 `wake word: 你好小智`，
  随后 ACK 缓存 0.66s 播完并显示悬浮球；说明能量门控/唤醒词在当前版本可用（PC 扬声器某次未触发更可能是音量低/时序）。
- 失败尝试：把 gate 提到 280、缩短 hangover、或改用 Silero VAD 门控后，出现 gate 开但无
  `wake word` 日志（预录音回放无法让 zipformer 重新累积到关键词）。因此当前保留低 gate
  能量门，不采用 VAD 门控。

## 2.1 低电量暂停唤醒（2026-12-25 20:46 实现）

- `WakeWordService` 新增 `isLowBattery()`：`BatteryManager.BATTERY_PROPERTY_CAPACITY` 在
  **1..10% 且未充电** 时，暂停打开麦克风/KWS，通知文案改为“电量低，已暂停语音唤醒”，每 15 秒复查；
  电量恢复或开始充电后自动恢复监听并打印 `KWS resumed`。避免常驻 KWS 在低电量时把表耗到自动关机。
- 构建/安装成功；安装时手表电量 17% 且 `status: 2`（充电中），因此守护路径没有触发
  （日志显示 `KWS listen start`），**低电量暂停分支尚未在 <10% 真机验证**；等下次自然低电或专用放电测试再验收。

## 3. 当前限制

- 常驻 KWS 仍使手表待机约 **37.5 mA**（417mAh 估算约 11 小时，不含亮屏/语音/网络）；日常
  若需更久，需要更激进的门控（例如更准确的 VAD + 更长 pre-roll/上下文重建）或换更轻的 KWS 模型，
  目前未解决。**不要**把 37.5 mA 当作可长期接受的最终值；也不要把 A 的 74.8 mA 当待机基线。
- 误唤醒：阈值 0.2 时确实出现一次假唤醒；回退 0.25 后 5 分钟测试内无 wake word 日志，但
  样本太短不能证明误唤醒率。
- 屏幕保持策略：开发期曾设 30 分钟，现恢复 15s；语音悬浮球显示期间靠 `FLAG_KEEP_SCREEN_ON`
  与短暂 wake lock 保持亮屏，隐藏后按系统 15s 超时熄屏。
- 唤醒提示音“我在”在冷/热 TTS 下分别约 2.4s/1.7s；可后续改成预合成固定提示音进一步省时间。
