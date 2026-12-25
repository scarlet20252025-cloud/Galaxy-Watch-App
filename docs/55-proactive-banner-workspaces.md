# 工作区折叠 / 按工作区新建会话 / 主动横幅 / 会话管理动作（2026-12-26，第 2 轮）

## 1. 首页工作区可折叠（用户要求）

- `HomeScreen` 的 `置顶`、`工作区 · <name>`、`已归档` 三个分区全部可折叠：
  - 分区标题行整行可点，点击切换折叠；右侧显示数量、展开/收起箭头（新增手绘 `up`/`down` 图标）；
  - 折叠状态按 section key（`__pinned__`、`ws:<工作区>`、`__archived__`）持久化到
    `agent_runtime` SharedPreferences 的 `collapsed_workspaces` 字符串集合；
  - 折叠后仍显示工作区标题与数量，后面的工作区上移，节省滚动空间。
- 真机验证（03:08，SM-L310）：
  - 默认展开：`工作区 · 肥鱼不乐园` 右侧有 `6`、`+`（新建到该工作区）和 `^`（收起）；
  - 点标题后：该工作区 6 个会话全部隐藏，箭头变 `v`，下一个 `工作区 · 作业` 上移；
  - 截图：`docs/data/screenshot-workspace-collapsed-20261226.png`。
- 状态已持久化：重进 App 或重启后仍保持折叠。

## 2. 新会话开在对应工作区（参考 Agents Anywhere 的 workspace 分组）

用户明确：“新会话应该是开在对应工作区里，参考 Agents Anywhere 的 UI”。

- 手表首页每个工作区标题右侧新增 **`+` 按钮**：直接在该工作区新建会话。
- 全局“新建”按钮和语音/助手 `session_new` 不再无脑建到默认工作区：
  - 优先使用当前打开会话的 `workspace`；
  - 其次使用上次所在工作区；
  - 再回退到第一个非归档工作区。
- 协议与桥接：
  - `AgentProtocol.sessionCreate(workspace)` 的 payload 携带 `workspace`；
  - `AgentClient.createSession(workspace = "")`；
  - `DshRelayClient._resolve_workspace_cwd(workspace)` 在 `/api/sessions` 的当前会话中按
    `project == workspace` 或 `cwd basename == workspace` 解析出真实 `cwd`，再调用
    `/api/create {cwd}`；传入路径时直接使用；
  - `DshBridge.create_session(workspace)` 记录 `_created_workspace`，`_poll_once` 让新建的
    blank 会话置顶并带正确工作区名；网关 `session.create` 读取 `workspace`/`cwd`，占位会话和
    `command.result` 都保留工作区；
  - 服务端语音快路径新增：“在工作区 XX 新建会话” → `session_new` 带 `target=工作区`；
  - 手表助手上下文新增 `"workspace"` 字段，供 LLM 感知当前工作区。
- 真机验证（03:09）：
  - 折叠 `肥鱼不乐园` 后点该工作区的 `+`；
  - 网关日志：
    `recv: session.create` →
    `DSH session created (visible until first message): session-2064143b-... workspace= 肥鱼不乐园` →
    `dsh session created: ... workspace= 肥鱼不乐园`；
  - 中继查询新会话：`{'project': '肥鱼不乐园', 'cwd': 'E:\\\\肥鱼不乐园', 'blank': True}`；
  - 手表自动进入新会话：`新会话 / 空闲 / 暂无消息…`。
  - 测试产生的空白会话已归档清理。

## 3. 主动通知横幅（语音助手更“主动”）

- `AgentApp` 监听审批数量和会话运行状态的变化：
  - 有**新增审批**且当前不在审批页时：顶部弹出琥珀色横幅 `N 项审批等待处理 · 点此查看`；
  - 有**运行中会话完成**且当前不在该会话页时：弹出 `「标题」已完成 · 点此查看`；
  - 只在初始化之后的**增量变化**触发（首次快照不打扰）；显示 10 秒后自动消失；点击直达对应审批页/会话；
  - 与首页“说句话”卡片的动态状态提示、语音球聆听时上下文提示互补。
- Mock 网关真机验证（02:58）：
  - 启动 mock 服务（4 会话、初始 2 审批），约 8 秒后 mock 推送第 3 条 `approval.requested`；
  - 手表顶部出现 **`3 项审批等待处理 · 点此查看`**（截图 `docs/data/screenshot-proactive-banner-20261226.png`）；
  - 横幅出现后点击 → 界面切到审批页：`← 返回 / 3 待审批 / shell / ...`，证明点击目标正确；
  - 测试完成后已停止 mock，恢复真实 DSH 控制面网关（job `bash-85ba12f954af4a9f`）并重新连接。
- 说明：真实 DSH 当前审批策略为 never ask，因此真实审批事件仍只在 mock 中验证了横幅/跳转；
  审批“允许/拒绝”语音动作本身已通过快速指令单元测试与代码路径接入（`approval_allow/deny`），
  尚未用真实审批事件做声学端到端回归。

## 4. 语音助手会话管理动作扩展

新增快速指令与 LLM `watch_action` 枚举（`voice_actions.py` / `voice_agent.py`）：

| 语音说法（示例） | action | 手表执行 |
|---|---|---|
| 返回 / 返回上一页 | `navigate(target=back)` | 按当前页面回退（会话设置→会话详情；会话详情→首页；审批详情→审批列表） |
| 把当前会话重命名为 XXX | `session_rename(text=XXX)` | `client.renameSession(currentSessionId, XXX)` |
| 置顶当前会话 | `session_pin` | `client.pinSession(currentSessionId, true)` |
| 取消置顶 / 取消置顶当前会话 | `session_unpin` | `client.pinSession(currentSessionId, false)` |
| 归档当前会话 | `session_archive` | `client.archiveSession(currentSessionId, true)` 并回首页 |
| 恢复归档 / 取消归档 | `session_unarchive` | `client.archiveSession(currentSessionId, false)` |
| 在工作区 XX 新建会话 | `session_new(target=XX)` | `createSessionHere("XX")` 解析 cwd 后创建 |

- 本地单测覆盖：`把当前会话重命名为测试标题` → `session_rename/text=测试标题`；
  `重命名当前会话为我的测试`、`取消置顶当前会话`、`解除置顶`、`恢复归档`、`返回`、
  `在工作区肥鱼不乐园新建会话`、`在工作区 作业 里新建一个会话` 均解析正确。
- `watch_action` LLM 工具自动获得新枚举；system prompt 同步说明 `navigate(target=back)` 与
  `session_rename(text=...)`、`session_new(target=工作区)`。
- 远端已上传 `voice_actions.py`/`voice_agent.py` 并重启 `WatchVoiceGateway`。

## 5. 冷启动上下文预热与其它修正

- `MainActivity.handleStartVoice` 延迟 350ms 再调用 `VoiceRuntime.startQuickVoice`，让
  `AgentApp` 的首个 `watchContext` 快照（页面/会话/审批/运行中/电量/工作区）先发布，
  避免冷启动一键语音带空 context。
- 主动横幅自动消失时间从 6s 延长到 10s，避免还没点就消失。
- 修复上一轮截图/用户可见的小问题：在 Approval 等页面调用 `am start --ez start_voice true`
  时 `onNewIntent` 触发快速指令；测试脚本一次性的 `cmd_allow.wav` 识别受环境声干扰，
  已放弃用 PC 扬声器做该条声学测试，改用日志与单测验证路径。

## 6. 本轮构建与部署

- 手表 APK 已编译并安装到 `192.168.137.184:38419`（包含折叠工作区、`+` 按工作区新建、
  主动横幅、会话管理动作）。
- 本地控制面网关已重启（加载按工作区解析 cwd 的 `server.py`/`dsh_bridge.py`）。
- 远端 10.13.24.1 语音网关已上传并重启（`voice_actions.py`/`voice_agent.py`）。
- 文档截图：`docs/data/screenshot-workspace-collapsed-20261226.png`、
  `docs/data/screenshot-proactive-banner-20261226.png`。
