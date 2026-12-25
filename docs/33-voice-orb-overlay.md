# 专业 AI 助手风格：前台置顶居中圆形动画（2026-12-25 18:29）

用户要求：被唤醒时有“像专业 AI 助手一样”的前台置顶居中圆形动画，而不是纯后台；任务完成或
没有输入时自动淡出。已实现系统级 `TYPE_APPLICATION_OVERLAY` 悬浮窗（海盐蓝/青色发光 Orb），
并在应用内提供 Compose fallback。

## 1. 实现

### 1.1 进程级 VoiceRuntime（`voice/VoiceRuntime.kt`）
- 把 `VoiceController` 从 Compose 页面提升为进程单例，暴露 `StateFlow<VoiceUiState>`；
  - `handleWake(context, keyword)`：KWS 命中后直接启动语音回合（固定应答“我在，请说。”→指令聆听），
    **不再依赖 MainActivity 在前台，也不依赖 DSH 会话页**；调用前自动切回主线程。
  - `startPushToTalk(sessionId)`：会话详情页手动按住说话仍可用。
  - `setUiState/resetState/stop`；所有状态变化同步 `WakeWordBus.voiceActive`。
- `WakeWordService` 命中后调用 `VoiceRuntime.handleWake(applicationContext, hit)`（替换原来的
  `WakeWordBus.emit` + UI collector 路径）。`AgentApp` 改为 `VoiceRuntime.state.collectAsState()`，
  不再自建 VoiceController、不再在 `onDispose` 里 release 语音引擎。

### 1.2 圆形动画 `voice/VoiceOrbView.kt`
- 纯 Canvas 绘制，可直接放入 WindowManager 或 Compose `AndroidView`：
  - 全屏近不透明蓝黑径向渐变遮罩（`#070C12`），让表盘/应用内容退后；
  - 居中发光球（径向渐变核心 + 多层旋转 SweepGradient 光环 + 呼吸缩放）；
  - 阶段配色：应答/连接/聆听=海盐蓝，思考=琥珀，回答=青绿，错误=红；
  - RECORDING 有环绕声波条，WAITING/ACKNOWLEDGING 有轨道小光点，RECORDING/PLAYING 有扩散波纹；
  - 阶段标签：已唤醒 / 正在连接… / 请说指令… / 思考中… / 正在回答… / 出错；
  - `setState(IDLE)` 保留最后一帧，由宿主做淡出，避免闪黑。

### 1.3 系统悬浮窗 `voice/VoiceOverlayController.kt`
- 通过 `WindowManager.addView`（`TYPE_APPLICATION_OVERLAY`，`MATCH_PARENT`，`FLAG_NOT_FOCUSABLE
  | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`，`PixelFormat.TRANSLUCENT`）
  显示 VoiceOrbView；不拦截触摸；`alpha 0→1` 180ms 淡入。
- 收到 IDLE 后 260ms 淡出，动画结束且当前仍 IDLE 再 `removeView`；语音进行中到达的新状态会取消淡出。
- 需要 `SYSTEM_ALERT_WINDOW`（已加 Manifest 权限）；本机已由 ADB 授权：
  `adb shell appops set com.scarlet.watchagent SYSTEM_ALERT_WINDOW allow`
- 未授权时 `Settings.canDrawOverlays` 为 false，`AgentApp` 用 `AnimatedVisibility(fadeIn/fadeOut)
  + AndroidView(VoiceOrbView)` 在应用内全屏居中显示同款 Orb（只在 App 可见时）。
- 观察：在系统快捷设置面板上系统窗口层级高于应用悬浮窗，Orb 不覆盖快捷设置；在表盘/App 上正常覆盖。

## 2. 真机验证

- 18:27 授权 `SYSTEM_ALERT_WINDOW: allow`；安装新版 APK，KWS ready。
- 18:27 测试（快捷设置界面打开时）：日志 `VoiceOverlay: system overlay shown`、
  `WindowManagerGlobal#addView ty=2038 ... VoiceOrbView`，无输入 6s 后自动 `removeView` /
  `system overlay removed`；系统快捷设置位于更上层，截图中看不到 Orb。
- 18:28 回到表盘/主屏（HOME）后播放唤醒词（PC 扬声器测试声源）：`wake word: 你好小智` →
  `system overlay shown`，截图确认 **Orb 居中显示在表盘上**（背景表盘被压暗，中心青色光球 + 旋转细环 +
  阶段文字；`docs/data/screenshot-voice-orb-overlay-20261225.png`）。随后命令采集、`正在回答…`、
  本地 TTS 朗读，任务结束或 6s 无语音后淡出移除。
- 18:29 调整遮罩更暗、Orb 半径 0.105→0.125、标签位置微调；新截图确认覆盖 App 主屏/表盘的中置 Orb。

## 3. 已知限制

- `SYSTEM_ALERT_WINDOW` 需要 ADB 或设置里授权；未授权时只能应用内显示（不会覆盖表盘/其他 App）。
- 系统快捷设置/下拉面板层级高于应用悬浮窗，Orb 会被其遮住（系统行为）。
- 语音回合期间全屏遮罩浮层不接收触摸；结束自动消失；长时间播放长回复时 Orb 会一直显示。
- `VoiceRuntime` 进程级单例未在 Activity 销毁时 release；进程结束自然释放。
