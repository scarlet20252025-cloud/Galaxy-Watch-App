# 语音原生升级：会话内语音输入 / 语音助手控制手表 / 动态多行输入框（2026-12-26）

## 1. 严格区分两个语音模块（用户要求）

| | 对话内语音输入 | 语音助手（唤醒词 / 说句话 / Tile / 通知） |
|---|---|---|
| 入口 | 会话详情页输入框的麦克风按钮 | “你好小智”唤醒、首页/Tile/通知“说句话” |
| 界面 | 输入框内实时显示转写；边框青蓝高亮、显示“语音输入中…”；**不显示悬浮球** | 全屏 AGSL 语音球浮层 / 应用内回退浮球 |
| 服务端模式 | `voice.start.mode="transcribe"`：只做 ASR，返回 `voice.partial`/`voice.transcript`/`voice.done`，**不调用 LLM、不合成 TTS、不写 DSH** | `mode="assistant"`：独立 VoiceAgent，可聊天 + 操作手表 |
| 结果 | 最终转写进入输入框草稿，用户可编辑后点发送；发送走控制面 `session.prompt` 进入当前 DSH 会话，回复显示在对话里 | 助手回复 + 播报，并可能返回结构化 `action` 控制手表/DSH |

实现要点：

- `VoiceUiState` 新增 `conversation: Boolean`；`VoiceRuntime.startConversationInput(context, sessionId)` 启动对话内输入；
  `conversationMode` 用于给状态打标签，结束时自动清除；`VoiceOverlayController` 收到 `conversation=true` 状态时隐藏（不显示）助手浮球；
  应用内 fallback 浮球也排除 conversation 状态。
- `VoiceController` 新增 `transcriptOnly` 路径：`voice.start.mode = "transcribe"`；`voice.done` 时调用 `onFinalTranscript`
  发出文字并回到 IDLE，不触发 reply/播放；8 秒未收到转写结果会自动释放输入框，防止网络丢失导致输入被锁。
- 服务端 `handle_voice` 新增 `voice.start.mode` 解析；`transcribe` 模式返回：
  `voice.partial` → `voice.transcript`（最终权威文本）→ `voice.done {mode:"transcribe"}`。
- 输入框即使在语音聆听中也不会禁用原生 IME：一旦打字就自动结束语音输入并采用键入文字（修复“原生输入法打字无文字输入”）。

### 真机验证（2026-12-26 02:27–02:28，SM-L310）

- 进入测试会话 `事件推送测试请求`，点输入框麦克风 → PC 播放“今天天气怎么样？”：
  - 日志 `voice ws open ...`、`command onset ...`、`voice.partial: 今天。` → `voice.partial: 今天天气怎么样？`；
  - 没有 `VoiceOverlay: system overlay shown`（对照：助手“说句话”会显示系统 overlay）；
  - 结束后输入框出现 `今天天气怎么样？`（草稿，可编辑）。
- 点发送：网关日志 `recv: session.prompt ...`、`dsh prompt sent: session-5f79886b... '今天天气怎么样？' mode=queue`；
  随后 `DSH incremental: session_delta=1 message_upsert=1` 两次，手表对话页显示 DSH 的思考/工具/回复，输入框清空。
  **语音输入真正进入了当前 DSH 会话，而不是独立聊天。**

## 2. 语音助手升级为“手表/DSH 控制器”

### 手表状态上下文（让助手主动、有据可依）

- `VoiceController.openVoiceSocket()` 在 `mode=assistant` 时附带 `context`（`VoiceRuntime.watchContext`）：
  `screen`（home/settings/approvals/conversation/session_settings）、`session_id`、`session_title`、
  `pending_approvals`、`running_sessions`、`wakeword_enabled`、`battery`、前 10 个 `sessions[{id,title,state,working}]`。
- 服务端 `VoiceAgent.reply_with_action(transcript, session_id, context)`：
  - 把 context JSON 注入 system prompt，要求结合状态回答并主动提醒待审批/运行中任务；
  - 支持 `watch_action` LLM 工具；遇到待审批为 0 时阻止 allow/deny 误操作；
  - 新增 `voice_actions.py` 快速确定性指令（不经过 LLM，约 0.17s 返回）：
    导航（首页/设置/审批）、允许/拒绝、新建会话、停止生成、打开/切换会话、当前会话、会话设置、
    开/关语音唤醒、音量大/小/设到百分比、退出、向当前会话发消息等。

### 手表动作协议

- `voice.reply` 新增可选字段 `"action": {"action": "...", "target": "...", "text": "..."}`；
- `VoiceController` 解析后通过 `VoiceRuntime.actions`（SharedFlow）发给 `AgentApp`；
- `AgentApp` 的 `LaunchedEffect` 执行：
  - `navigate` → 切换 `Screen`（home/settings/approvals）；
  - `session_open` → 按 ID/标题模糊匹配并进入会话，同时触发 `watch.session` 订阅；
  - `session_current` / `session_settings` → 回到当前会话/进入会话设置；
  - `session_new` → 控制面 `session.create`，`command.result` 返回新 `session_id`（`AgentStore.lastCreatedSession`）后自动进入；
  - `session_cancel` → 优先停止当前会话，否则停止任一运行中会话；
  - `approval_allow` / `approval_deny` → 对当前会话/第一条待审批调用 `approval.respond` 并本地收敛状态；
  - `wakeword_on` / `wakeword_off` → 改偏好并启动/停止 `WakeWordService`（减少常驻耗电）；
  - `volume_up` / `volume_down` / `volume_set` → `AudioManager.STREAM_MUSIC` 调音量；
  - `prompt_current` → 把 text 通过 `session.prompt` 发给当前 DSH 会话并切换过去；
  - `voice_close` → `VoiceRuntime.cancel()` 退出浮层。

### 真机验证（02:39–02:40）

- 用一键语音入口启动助手，PC 播放“打开设置”（SAPI 合成 wav）：
  - 远端日志 `VoiceAgent fast-command: '打开设置' -> action={'action': 'navigate', 'target': 'settings'}`；
  - `voice timing standalone ... asr=0.17s agent=0.00s end_to_reply=0.17s`（未调用 LLM）；
  - 手表日志 `VoiceController: voice action: {"action":"navigate","target":"settings"}`；
  - 回复播放后浮层收起，**手表界面实际切换到「设置」页**（UI dump：`设置`、`已连接 · 已连接网关`、端点等）。
- 其余快速指令已用单元测试核对（打开首页/审批、允许/拒绝、新建、停止、打开会话、会话设置、唤醒开关、音量、退出、向当前会话发消息等）。
- 注意：`approval_allow/deny` 在上下文 `pending_approvals=0` 时直接语音回复“现在没有待审批的事项”，不会误触操作；
  模型发起的 `watch_action` 也有同样拦截。LLM 工具调用路径需要真实网络/密钥，已具备代码与 schema，后续继续用自然语言指令回归。

## 3. 动态多行输入框 + 顶栏按钮人体工学（用户反馈）

- 用户反馈：“输入框没有多行显示功能，只能看到最前面几个字，可以做的更大方一点，最上面的两个按钮也别那么挤”；
  并要求“动态变化、动效做好、参考 PR 的 AGSL 美学”。
- `WatchMetrics`：
  - `headerButton` 32→**40dp**；`headerTop`/`headerInset` 继续用圆方程计算，按钮距表圈更远、点击热区更大；
  - 动态输入条：最小高度按一行文字 + 32dp 按钮行计算（约 71dp），不再固定单行 36dp；
    `composerBottomGap` 独立字段；`composerWidth` 根据底部圆弦和最小高度计算。
- `SessionDetailScreen` 输入框改为**垂直布局**：
  - 上方 `BasicTextField` 全宽、`singleLine=false`、`maxLines=4`、13.5sp/18sp，空时占位“发消息…”；
  - 下方按钮行：左侧聆听时显示青色圆点 + “语音输入中…”，右侧 30dp 麦克风/发送圆钮；
  - `Modifier.animateContentSize(tween(200, FastOutSlowInEasing))`：文本换行到 2–4 行时容器**平滑向上展开**；按钮/边框/麦克风底色使用 `animateColorAsState`；发送可用性变化有 180ms 颜色过渡；
  - `composerExtra` 通过 `animateDpAsState` 同步给消息列表底部 padding、上下渐隐高度和“回到最新消息”按钮位置；消息列表保持全屏穿透不被硬遮挡；
  - 原生输入法兼容：`onValueChange` 永远接收文字；若正在聆听则自动 `VoiceRuntime.stop()` 并采用键入内容。
- 真机验证（02:41，480×480）：
  - 空输入框：`发消息…` + 底部麦克风/发送按钮，顶栏返回/齿轮 40dp，截图
    `docs/data/screenshot-composer-layout-20261226.png`；
  - 输入长文本 `hello world this is a long message to test multiline display` 后：
    UI 文本完整显示 3 行，输入框 bounds 从单行区扩展到 `[103,202][387,314]`，消息上移；
    截图 `docs/data/screenshot-composer-multiline-20261226.png`；键盘收起后文字仍在，发送按钮可用。
  - 原生键盘测试：点击输入框打开 HoneyBoard 全屏九宫格，输入 `hhm` 后按右上提交键，应用输入框得到 `hellohhm`，文字提交正常；
    输入过程中若聆听语音则会自动结束语音输入，不再锁死输入框。

## 4. 本轮修改文件

- 服务端：`tools/mock-gateway/voice_actions.py`（新增）、`voice_agent.py`、`server.py`
  （已上传到 10.13.24.1 的 `C:\Users\PCserver\watch-gateway\tools\mock-gateway\` 并重启 `WatchVoiceGateway`）。
- 手表：`voice/VoiceController.kt`、`VoiceRuntime.kt`、`VoiceOverlayController.kt`、`ui/AgentApp.kt`、
  `ui/WatchMetrics.kt`、`network/AgentStore.kt`、`network/AgentClient.kt`。
- 已安装到 `192.168.137.184:38419` 真机；构建 `:app:assembleDebug` 成功。

## 5. 后续

- 继续回归自然语言 `watch_action`（如“帮我看看有没有待审批的，顺便调小音量”）以及真实审批出现时的允许/拒绝；
- 新建会话后如果 DSH 暂不把空白会话放进前 8 条快照，自动进入新会话仍需要补充（可让 bridge 返回并置顶新会话）；
- 多行输入框做 Enter 换行 vs 发送的键盘动作映射、以及更细的文字渐变/弹簧动效可继续打磨；
- 语音助手主动提醒（例如唤醒时提示存在待审批/运行中任务）可用浮层小字或短提示音实现，避免额外 TTS 延迟。
