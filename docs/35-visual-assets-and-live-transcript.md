# 视觉资产清单与实时转写/字幕实现（供 Gemini/美术二次修改）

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

### 当前绘制参数（`VoiceOrbView.kt`，AGSL GPU 流体液态玻璃重制版）

- 画布：Wear OS 480×480（API 34+ 原生 `RuntimeShader` AGSL 60fps GPU 渲染，带 Canvas fallback）。
- 视觉架构（参考 Apple Intelligence / watchOS Siri 与 Samsung One UI Watch Galaxy AI / Bixby）：
  - **环形表圈极光晕**：贴合 480×480 圆形表盘边缘的流光极光，唤醒时从表圈向中心汇入一圈唤醒光波；随实时人声响度与阶段色彩平滑呼吸。
  - **3D 液态玻璃流体球**：球面折射 + 3 层丝绸状流体能量波 + Fresnel 边缘高光 + 左上角镜面反光；无字幕时居中 `cy = h * 0.435`（`baseR = 0.168`），字幕出现时通过临界阻尼弹簧平滑上移至 `cy = h * 0.305`（`baseR = 0.126`）。
  - **实时声波驱动**：`VoiceController` 每 100ms 归一化麦克风 RMS 写入 `VoiceRuntime.audioLevel`（无额外 StateFlow 重组），以快起慢落包络驱动球体呼吸、流光速度、表圈亮度及状态胶囊内 4 段微均衡器。
  - **阶段平滑过渡**：各阶段主/辅/高光三色与动效参数以指数插值平滑渐变，无突兀跳变：
    - 唤醒 `ACKNOWLEDGING`：冰青 + 电光蓝 + 唤醒光波；
    - 监听 `RECORDING`：海盐青 + 紫罗兰 + 霓虹粉虹彩 + 4 段实声微均衡器；
    - 思考 `WAITING`：暖琥珀 + 玫金漩涡 + 渐隐轨道彗星弧；
    - 回答 `PLAYING`：翠绿青 + 柔和同心声波涟漪；
    - 错误 `ERROR`：柔和珊瑚红低频脉冲。
  - **状态胶囊**：球体下方半透明磨砂胶囊（含实时状态指示器 + 12sp medium 文案）。
  - **圆形安全字幕区**：底部羽化暗色渐变衬底（替代生硬黑框），每行最大宽度按 480×480 圆形弦长动态计算，避免被圆形表圈裁切；自动字号 13sp → 7.5sp 不截断、保留中文标点禁则，并修复旧版增量高亮透明度归零闪烁问题（平滑从强调色渐变回 `#F5F9FD` 白）。
- 进出场动效：`VoiceOverlayController` 220ms 减速淡入 + 球体欠阻尼弹簧弹出；IDLE 时触发 `startDismiss()` 收缩淡出（280ms 加速退场）。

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
