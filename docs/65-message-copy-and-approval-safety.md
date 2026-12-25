# 消息长按复制 + 语音审批离线保护（2026-12-26 04:09）

参考 DSH Watch 的“长按回复可复制”交互，在 WatchAgent 会话详情增加消息复制，并修正语音助手审批动作的离线边界。

## 1. 长按消息复制

- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt::MessageBubble`
  - 每个非系统消息的文本气泡上增加 `pointerInput(message.id, message.text) { detectTapGestures(onLongPress = { copyMessage() }) }`。
  - 长按把完整消息文本写入系统剪贴板（`ClipboardManager.setPrimaryClip`），弹出 `Toast「已复制」`，并打印
    `WatchAgent: message copied: <id>` 方便 adb logcat 验证。
  - 不占用点击与滚动：只处理长按，普通滚动仍由 `LazyColumn` 接管；思考/tool 展开卡片仍可点击。
- 说明：手表输入法选择文本很麻烦，整条复制用于把 Agent 回复搬到手机/电脑；符合 DSH Watch 的交互。
- 验证：BUILD SUCCESSFUL；安装 Success；冷启动 `TotalTime 2377ms / WaitTime 2397ms`（04:10）。
- **真机长按验证通过（04:17）**：打开当前会话并滚到消息气泡，`adb shell input swipe 240 120 240 120 900` 长按后
  logcat 出现 `WatchAgent: message copied: dsh-session-ca7f9427-878f-478d-8c99-a028f6881444-19541`，
  确认剪贴板写入与 Toast 代码路径执行；测试时把 `screen_off_timeout` 临时调到 60s，验证后恢复 15s。
- 同次交互也顺带验证了会话页顶部「助手」胶囊：长按误触它时会正常进入 quick-voice 听音（悬浮球出现，
  8 秒无语音后静默关闭，没有产生播报）。

## 2. 语音审批动作的安全边界

- 旧实现：`approval_allow` / `approval_deny` 无论是否连接网关，都会先本地 `store.resolveApproval(0L, ...)`；
  如果当时 WebSocket 断开，本地显示已审批但服务器仍在等待审批，之后快照回来会“复活”。
- 新实现：只有 `store.connection == CONNECTED` 时才 `client.sendApproval(...)` + 本地乐观更新；
  离线时仅通过 `VoiceRuntime.setUiState(ERROR, "未连接网关，无法审批")` 提示；没有待审批项时提示
  `当前没有待审批项`，不执行任何本地变动。
- 这使语音“拒绝/允许”在断网、审批已被别处处理等竞态下更安全；真正“说出允许 → 网关收到
  approval.respond”的 Mock 端到端仍需等环境安静、可以发声时复测。

## 3. 文件与构建

- 修改：`AgentApp.kt`（MessageBubble 长按复制、approval 动作离线保护）。
- 构建：`:app:assembleDebug` BUILD SUCCESSFUL in 52s（JDK 17 / Gradle 8.8）。
- 待补：长按复制的 adb 实操验证（logcat `message copied:` + Toast）。

## 4. 审批失败反馈与悬浮球错误文案（04:25 补充）

- 语音审批失败（无待审批 / 离线）不再用 `VoiceRuntime.setUiState(ERROR)` 覆盖悬浮球的播放/聆听状态，
  改为 `Toast` 提示「当前没有待审批项」/「未连接网关，无法审批」，避免播放中途闪错误态。
- `VoiceOrbView.labelFor(ERROR)` 改为优先显示 `VoiceUiState.label`（截断 18 字），只有 label 为空才回退
  「出错了 · 双击退出」；这样语音错误原因能真正显示在悬浮球上，而不是一律显示通用文案。
- 构建：`:app:assembleDebug` BUILD SUCCESSFUL in 48s；已安装并重启。
