# 视觉资产清单与实时转写/字幕实现（供 Gemini/美术二次修改）

> **单一唤醒词源**：`watch-app/app/src/main/assets/kws/wenetspeech/keywords_watchagent.txt`（已纳入 Git，格式为每行 `<拼音 token> @<中文> `）。`WakeWordService` / `KwsEngine` 只有这一个关键词文件，TTS 播放期间的“唤醒词打断”也走同一个 KWS 引擎、同一个 `handleWake` 路径；以后换唤醒词只改这个文件，不会出现打断词没跟着变的问题。修改后重新构建安装即可。
>
> **强制退出**：悬浮球右上角（安全区内的 `×`，中心约 `w*0.745, h*0.205`）为触摸取消按钮；点它或 `VoicePhase.ERROR` 状态下点任意处都会调用 `VoiceRuntime.cancel()` 停止 TTS/WebSocket/录音并关闭浮窗。选择触屏而非侧键，是因为非聚焦悬浮窗拿不到系统的返回键事件，强行聚焦又会和表盘/系统手势冲突；触屏 `×` 在系统悬浮窗和 App 内回退两种形态都能用。浮窗显示期间是模态的：所有触摸由 `VoiceOrbView.onTouchEvent` 消费，不会漏到底下的表盘/应用。
>
> **播放期间只允许唤醒词打断**：进入 `PLAYING` 时 `WakeWordBus.voiceActive=false`，KWS 继续复用同一个 `WakeWordService` 引擎监听；此阶段不再提前打开 follow-up 录音。唤醒词命中 → `VoiceRuntime.handleWake` 发现当前是 `PLAYING` → `cancelForInterrupt()` 停 TTS/关 socket → 立即开始新的“我说→我在→等待输入”回合。TTS 正常播完后才按 `follow_up` 进入等待输入或回到 IDLE。
>
> **实测记录（2026-12-25 19:18）**：`19:18:28.608 state=PLAYING voiceActive=false` → `19:18:28.715 WakeWordService: KWS listen start` → `19:18:34.640 wake word: 你好小智`（TTS 播放中）→ `state=ACKNOWLEDGING/CONNECTING/RECORDING`，新的“我在→等待输入”回合开始。触屏 `×` 取消同样实测：`19:14:57 overlay shown` → tap (357,98) → `19:15:00 overlay removed`。

> 2026-12-25 晚更新。语音唤醒悬浮球动画、WFF 表盘、语音音色全部已入仓库；本文是修改入口与当前参数表。

## 1. 语音唤醒动画（悬浮球）

| 文件 | 作用 |
|---|---|
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceOrbView.kt` | **核心美术文件**：纯 Canvas 绘制；球体、光环、声波条、阶段色、底部字幕条、增量高亮/纠错高亮 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceOverlayController.kt` | 系统悬浮窗（`TYPE_APPLICATION_OVERLAY`）、淡入 180ms / 淡出 260ms、唤醒屏幕 WakeLock |
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceRuntime.kt` | 进程级状态机、`WAKE_PROMPT = "我在"`、HANDLE_WAKE 入口 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceController.kt` | 语音回合状态机、VAD、实时 partial 接收、TTS 停顿/回声屏蔽、follow-up 立即输入态 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/service/WakeWordService.kt` | KWS 前台服务（麦克风 FGS，通知 id 1002） |
| `watch-app/app/src/main/java/com/scarlet/watchagent/voice/KwsEngine.kt` | sherpa-onnx KWS 推理（模型资产需复制，见 docs/28-wakeword-kws.md） |
| `docs/data/screenshot-voice-orb-overlay-20261225.png` | 悬浮球最新截图（监听态） |
| `docs/data/screenshot-voice-orb-recording-20261225.png` | 录音态截图（含声波条） |
| `docs/data/screenshot-voice-orb-overlay-latest-20261225.png` | 最新监听态截图副本 |

### 当前绘制参数（`VoiceOrbView.kt`）

- 画布：Wear OS 480×480，坐标按像素；`density` 由系统提供（SM-L310 约 2.0）。
- 球心：`cx = w/2`，`cy = h * 0.34`（上移，给底部字幕留空间）。
- 基础半径：`baseR = min(w,h) * 0.105`；呼吸 `1 ± 0.055`，RECORDING 频率 5.2，其余 2.2。
- 背景：全屏径向渐变 `#F2070C12 → #F60A1420 → #FB000000`。
- 阶段强调色：默认/聆听 `#5BC8F5`；思考 `#F6B64B`；回答 `#34D8B4`；错误 `#EF5B5B`。
- 光环：两条 `SweepGradient` 圆环，半径 `1.48R` / `1.24R`，旋转速度 `110°/s` / `-70°/s`。
- 声波条：RECORDING 时下半弧 7 根短线，角度 `-70° + i*23.3°`，长度随 `sin(t*7.5 + i*1.7)` 波动。
- 思考光点：WAITING / ACKNOWLEDGING 时沿 `1.48R` 轨道运行。
- 标签：位于 `labelBaseline = cy + radius * 2.05`，文字 `#EAF2F8`，13sp medium；文案映射见 `labelFor()`。
- **底部字幕条（新增）**：
  - 范围：`bandTop = h * 0.625`，`bandBottom = h - 10*density`，左右各留 `w * 0.055`；圆角 `16*density`。
  - 背景：`#C2000000`（半透明黑，压在悬浮球之上，避免被光环/声波遮挡）。
  - 文字：白 `#FFFFFFFF`，自动字号 13sp → 7sp，自动换行，**不截断、不省略号**。
  - 换行规则：字符级断行，但 `。，、？！；：）》」』】”’,.!?;:` 不放在行首（挂在前一行行尾）。
  - 高亮动画：新追加或纠错的字符以阶段强调色显示，并在 450ms 内淡回白色；不重绘整屏、不清空旧文字，所以不会闪烁。
- 退出动画：`VoiceOverlayController` 在 phase=IDLE 时 `alpha 0`、260ms 后移除悬浮窗。

## 2. WFF 表盘资产

- 主文件：`watch-app/watchface/src/main/res/raw/watchface.xml`
- 预览：`watch-app/watchface/src/main/res/drawable/preview.png`、`docs/data/watchface-agent-pulse-tidal-preview-20261225.png`
- 清单/元数据：`watch-app/watchface/src/main/AndroidManifest.xml`、`res/xml/watch_face_info.xml`、`res/values/strings.xml`、`watchface/build.gradle.kts`
- 设计文档：`docs/25-watchface-tidal-design.md`、`docs/19-agent-pulse-watchface-and-complications.md`、`docs/14-watchface-resources-and-design.md`
- 真机截图：`docs/data/screenshot-agent-pulse-tidal-20261225.png`、`docs/data/screenshot-agent-pulse-2pending-20261225.png`
- 说明：用户已在 WearHub 换表盘，本仓库的 WFF 文件保留作参考/二次设计素材；改色/改时间字号/改 ComplicationSlot 布局直接编辑 `watchface.xml`。

## 3. 输入文字实时显示（2026-12-25 改进）

### 服务端：增量 + 动态纠错

- `tools/mock-gateway/server.py` 的 `_voice_partial_loop` 每 0.35s 用已收到 PCM 调 SenseVoice，新增规则：
  - 至少 2 个有效字符（去标点）才发 `voice.partial`，过滤 "。"、"被。" 噪声。
  - 纯增长/尾部单字符修正立即发送，用户能实时看到逐字增加。
  - 与旧文本差异较大的“纠错”必须连续两次（约 0.7s）一致才发送，避免 ASR 来回跳导致闪烁。
  - `voice.end` 时停止 partial、等待在途任务，再做最终转写；`SenseVoiceAsr` 加 `threading.Lock` 防止并发解码。
- 最终 `voice.transcript` 始终以服务端最后结果覆盖显示文字（权威文本）。

### 手表端：字幕式展示与高亮

- `VoiceController` 收到 `voice.partial` 后更新 `lastTranscript`；**所有** `VoiceUiState` 更新（包括每 300ms 的计时 label 更新）都必须携带 `transcript = lastTranscript`，否则会清空文字闪烁（本轮已修）。
- `VoiceOrbView` 使用底部黑色圆角字幕条显示字幕（见上方参数），`VoicePanel`（App 内会话页）显示完整 `ASR/TTS` 行。
- 输入状态从唤醒词命中起就立即显示（`CONNECTING/RECORDING`，标签“请说指令/请继续说”），TTS 提示/回复播放期间不把麦克风帧送入 VAD/ASR，避免自己听到自己（SM-L310 `AcousticEchoCanceler.isAvailable() == false`，实测 `source=VOICE_COMMUNICATION` 还会导致麦克风近乎无声，已回退 `VOICE_RECOGNITION`）。
- 说话 1.3s 无声才结束（原 0.7s 会在自然停顿处截断），最长 15s；起说阈值 `ONSET_RMS=700`、`KEEP_RMS=250`、连续 2 帧（200ms）。TTS 结束后 200ms 保护再开麦，避免尾部回声。
- `follow_up=true` 的 AI 回复：在回复到达时立即进入输入状态（“请继续说…”），不等待 TTS 播完（TTS 继续朗读），麦克风在 TTS 期间静默丢弃，播完 200ms 后开始采集。

### 已验证日志（2026-12-25 19:04+）

- 19:07:55 唤醒 → 19:07:57.347 提示“我在”播完 → 19:08:00 onset → partial `今天天气怎么样？`；无 TTS 自触发。
- 19:04:36 唤醒监听 `今天天气。` → `今天天气怎么样？` 稳定增长。
- `LocalTts: speak result=0 engine=com.k2fsa.sherpa.onnx.tts.engine`，TTS 全在手表本地。

## 4. 修改建议

- 改颜色/球大小/动画速度：只改 `VoiceOrbView.kt` 中常量与 `accent` 分支；字幕条与高亮逻辑在 `onDraw` 后半段。
- 改悬浮窗淡入淡出/时长：`VoiceOverlayController.kt` 的 `180` / `260` / `20` ms。
- 改字幕行高/字号/圆角/黑色浓度：`VoiceOrbView.kt` 里 `bandTop`、`bandBottom`、`baseSizeSp=13f`、`#C2000000`、`450_000_000L`（高亮时长）。
- 改表盘：直接改 `watchface.xml` 与 `preview.png`；`wff-validator` 见 docs/14。
- 所有截图为 480×480 真机；`docs/data/` 存放。
