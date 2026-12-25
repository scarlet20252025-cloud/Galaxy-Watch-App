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
- 失败尝试（已定位根因并修复，见 2.2）：把 gate 提到 280、缩短 hangover、或改用 Silero VAD 门控后，
  曾出现 gate 开但无 `wake word` 日志。当时误以为 pre-roll 回放无效；实际根因是**复用了
  `reset()` 过的同一个 KWS stream**，而不是 gate/pre-roll。

## 2.2 根因修复：gate 打开时新建 KwsEngine stream（2026-12-25 20:51）

- 在主机上用 `wake-test-prompt.wav` 复现：
  - 全音频连续输入 → 命中「你好小智」；
  - 复用 `reset_stream(stream)` 后喂 pre-roll + 当前音频 → **任何 gate（150/180/220/280）都检测不到**；
  - gate 打开时改为 `kws.create_stream()` 新建 stream，再喂 pre-roll + 当前音频 →
    **gate 150/220/250/280/320/400、pre-roll 1s/2s 全部命中**。
- 代码修改：`KwsEngine.newStream()` 释放旧 stream 并 `createStream()`；`WakeWordService`
  在每次 gate 打开、以及每次 `listen start` 时调用 `newStream()`。门控参数更新为
  `gate = max(280, noiseFloor*1.8)`、`keepGate = max(140, gate*0.5)`、2s pre-roll、
  1.2s hangover，`noiseFloor` 在 `rms < gate` 时自适应（0.92/0.08）。
- 真机验证（20:51，自身 TTS 回放「你好，小智」）：
  `KWS gate open rms=1732 noise=113 preRoll=20` → `LocalTts: utterance done` →
  `wake word: 你好小智` 20:51:09.841 → ACK `utterance start` 09.864 → `done` 10.513（**0.649s**）
  → `VoiceOverlay: system overlay shown`。检测成功。
- 空闲 CPU 观察（20:50:06–20:51:58，Dozing）：`dumpsys cpuinfo` 前五名
  `android.hardware.audio.service 17%`、`system_server 8.7%`、`audioserver 7.4%`、
  `surfaceflinger 6%`、`adbd 3.1%`，**`com.scarlet.watchagent` 已跌出前五（<3.1%）**，
  相比连续 KWS 时的 42–43% 明显下降（该窗口含真机唤醒测试）。
- 待办：手表当前在充电（status=2），**无法测 mA 放电**；拔充电后需重做 5 分钟 Dozing 测试，
  验证新门控的实际 mA 与误唤醒频率。低电量暂停分支也仍未在 <10% 触发过。

## 2.1 低电量暂停唤醒（2026-12-25 20:46 实现）

- `WakeWordService` 新增 `isLowBattery()`：`BatteryManager.BATTERY_PROPERTY_CAPACITY` 在
  **1..10% 且未充电** 时，暂停打开麦克风/KWS，通知文案改为“电量低，已暂停语音唤醒”，每 15 秒复查；
  电量恢复或开始充电后自动恢复监听并打印 `KWS resumed`。避免常驻 KWS 在低电量时把表耗到自动关机。
- 构建/安装成功；安装时手表电量 17% 且 `status: 2`（充电中），因此守护路径没有触发
  （日志显示 `KWS listen start`），**低电量暂停分支尚未在 <10% 真机验证**；等下次自然低电或专用放电测试再验收。

## 2.3 误唤醒负样本与新版 KWS 模型评估（2026-12-25 20:53–20:55）

- **KWS 模型评估**：主机上对比当前 `sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01`
  与 `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20`（encoder int8 / decoder fp32 / joiner int8），
  同一关键词文件 `你好小智/小智小智/你好肥鱼`、阈值 0.25：
  - 两者在 `wake_only.wav`、`wake-test-prompt.wav` 都命中「你好小智」（1.4s 处）；
  - 在 `cmd_only.wav`、`cmd_weather.wav`、`noise_moderate.wav`、`voice-test-prompt.wav` 都零命中；
  - 单线程推理耗时几乎相同（约 0.02x 实时）。因此**不换模型**，继续用当前 wenetspeech 3.3M。
- **负样本真机测试**（20:54，手表充电中，门控 gate 280 + newStream）：
  - `debug_tts "请帮我设置一个闹钟"`：`KWS gate open rms=1212 preRoll=1` → 播放完 → `KWS gate idle`，
    **无 wake word**（正确拒绝）。
  - 另一次 `debug_tts "今天天气怎么样？"` 在 TTS 播完约 2.9s 后出现一条 `wake word: 你好小智`
    （gate 24.422 rms=732），无法确认是环境/人声还是误唤醒；**不能据此判定通过或失败**，
    需要在可控录音环境重测负样本。
- 手表仍在充电（19%），新门控下的 5 分钟 mA 放电与低电量暂停分支仍未测。

## 2.4 第二次放电复测失败（2026-12-25 21:01）

- 20:56:44 启动 5 分钟测试，但开始/结束的 `dumpsys battery` 都是 `status: 2`（充电），
  `Charge counter 54244 → 57652 µAh`（+3.4mAh，平均 -40.76mA 充电电流），**数据无效**。
- 测试窗口内没有 `wake word` / `VoiceOverlay` / `VoiceRuntime` 日志；但 `dumpsys cpuinfo`
  （20:59:35–21:00:06）显示 `com.scarlet.watchagent` **112% CPU**（78% user +33% kernel），
  同时 KWS gate open/idle 每 1–2 秒交替（rms 320–1444）。可能是：
  - 环境噪声频繁触发门控，且每次 gate open 都 `newStream()` + 重放 20 帧 pre-roll，开销叠加；
  - 或采样窗口包含其他后台工作。
- 需要：在**稳定放电**（status=3）环境重测 5 分钟；同时统计门控打开次数，必要时提高 gate /
  缩短 pre-roll / 降低重放开销，不能仅凭"CPU 跌出前五"的瞬时观察宣称功耗已降低。
- 低电量暂停分支仍因充电中未触发（电量 20%、status 2），仍未真机验证。

## 2.5 gate 提高到 700（2026-12-25 21:04）

- 主机测得 `wake-test-prompt.wav` 每 100ms RMS 最大值约 **4996**、中位数 751；
  新建 stream 后 gate 400/500/600/800/1000 全部仍能命中唤醒词。房间环境噪声约 150–500 RMS。
  因此把门控提高到 `gate = max(700, noiseFloor*2.5)`、`keepGate = max(250, gate*0.45)`，
  以明显减少环境噪声打开 KWS 的次数。
- 真机验证（21:04，自身 TTS 回放「你好，小智」）：
  `KWS gate open rms=1016 noise=269 preRoll=9` → TTS 播放 → `wake word: 你好小智` 21:04:14.051
  → ACK `utterance start` 14.102 → `utterance done` 15.165（**1.06s**）→ 悬浮球显示。
- 随后 21:04:53 出现 `KWS gate open rms=2057` → 21:04:57 又触发 `wake word: 你好小智`
  （当时没有 debug_tts 任务，可能是用户/环境大声说话），21:05:13 又有 `gate open rms=4470`；
  因此该时段的空闲 CPU 采样被真实语音污染，无法作为纯粹待机数据；
  `dumpsys cpuinfo`（21:00:06–21:05:06 五分钟窗口）前五名不含 WatchAgent（<3.7%），只能作为粗略旁证。
- 仍缺：**充电停止且无语音干扰时的 5 分钟 mA 放电数据**；`status` 在 2/3 间变化，待用户不充电时重测。

## 3. 当前限制

- 常驻 KWS 仍使手表待机约 **37.5 mA**（417mAh 估算约 11 小时，不含亮屏/语音/网络）；日常
  若需更久，需要更激进的门控（例如更准确的 VAD + 更长 pre-roll/上下文重建）或换更轻的 KWS 模型，
  目前未解决。**不要**把 37.5 mA 当作可长期接受的最终值；也不要把 A 的 74.8 mA 当待机基线。
- 误唤醒：阈值 0.2 时确实出现一次假唤醒；回退 0.25 后 5 分钟测试内无 wake word 日志，但
  样本太短不能证明误唤醒率。
- 屏幕保持策略：开发期曾设 30 分钟，现恢复 15s；语音悬浮球显示期间靠 `FLAG_KEEP_SCREEN_ON`
  与短暂 wake lock 保持亮屏，隐藏后按系统 15s 超时熄屏。
- 唤醒提示音“我在”在冷/热 TTS 下分别约 2.4s/1.7s；可后续改成预合成固定提示音进一步省时间。
