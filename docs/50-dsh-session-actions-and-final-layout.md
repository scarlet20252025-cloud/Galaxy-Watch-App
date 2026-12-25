# DSH 原生会话操作接入、透明顶栏与对话设置实测（2026-12-26 02:00）

## 1. 按 DSH Watch 插件的思路：直接调用 DSH 原生 RPC

用户指出「watch dsh 项目是通过 DSH 插件解决的」。核对 `reference-cyuni-dsh-watch/plugin/`：
- `plugin-index.js` 通过 Cordis 注入 `sessionController` / `workspaceController` / `workspaceRegistry`；
- `sessions.js` 的 `/api/conversation/action` 调用：
  `sessionController.rename({sessionId,title})`、
  `workspaceController.pinSession/unpinSession/archiveSession/unarchiveSession({sessionId})`；
- 读取置顶/归档集合来自 `workspaceRegistry.pinnedSessionIds / archivedSessionIds`。

我们没把插件直接装进正在运行的 DSH（避免改 profile/重启），而是在**自己中继里调用 DSH 暴露的同名
内部 RPC**（中继本身已有签名 cookie 与 RPC 通道）：

探测确认存在且可用的 RPC：
- `session/rename {request:{sessionId,title}}`
- `workspace/pinSession {request:{sessionId}}`
- `workspace/unpinSession {request:{sessionId}}`
- `workspace/archiveSession {request:{sessionId}}`
- `workspace/unarchiveSession {request:{sessionId}}`
（`session/pin`、`session/archive` 等不存在，返回 404。）

实现：
- `tools/dsh-relay/src/relay.mjs` 新增：
  - `POST /api/session/action {id, action: rename|pin|unpin|archive|unarchive, title?}`；
  - `GET /api/session-state`：用不存在的 id 调用 `workspace/unpinSession`/`unarchiveSession`
    读取 `pinnedSessionIds`/`archivedSessionIds`（无副作用）。
- `tools/mock-gateway/dsh_bridge.py`：会话输出增加 `pinned`、`archived`；方法
  `rename_session`、`session_action`。
- `tools/mock-gateway/server.py`：新增 WS 命令
  `session.rename / session.pin / session.unpin / session.archive / session.unarchive`，
  执行后 `async_refresh` 并回 `command.result`；capabilities 声明这些 actions。
- 手表：`AgentSession` 增 `pinned/archived`；`AgentProtocol` 增 `sessionRename`/`sessionAction`；
  `AgentClient` 增 `renameSession/pinSession/archiveSession`。

接口级验证（新建临时会话 `session-ebb84582-832a-485c-bbfc-b4b550b6d779`）：
`create OK → rename OK（WatchAgent 测试会话）→ pin OK（state pinned 含它）→ unpin OK →
archive OK（state archived 含它）→ unarchive OK`。全部通过，未污染现有会话状态。

## 2. 手表端：真实操作而非「本地假装」

`SessionSettingsScreen`（对话页齿轮）现已提供：
- 当前会话卡片：标题、工作区、模型 + 思考强度 + provider；
- **模型与思考强度**：请求 `/api/models` 按 provider 分组、选模型→选强度→`session.model`；
- **重命名会话**：点按进入输入框，保存发送 `session.rename`；成功后由 DSH 推送的新标题刷新；
- **置顶 / 取消置顶**：调用真实 `session.pin` / `session.unpin`；首页置顶分组使用服务端 `pinned`；
- **归档 / 恢复归档**：调用真实 `session.archive` / `session.unarchive`；首页归档会话单独在
  `已归档` 分组，不再混在普通工作区；
- **停止生成**、**复制会话 ID**、**连接设置**入口。

首页按真实状态分区：`置顶`（session.pinned 且未归档）→ `工作区 · <project>` 分组 →
`已归档` 分组。

## 3. 顶部黑块最终处理

- 彻底移除大块黑色 scrim；
- 会话页顶部为 **48dp 紧凑透明栏**（背景海洋插画透出，只有返回/会话设置 32dp 圆钮），
  消息列表放在栏下方的独立区域，不再从按钮下穿过（不会再出现实拍里整片黑或文字叠按钮）；
- 标题与状态在列表首项：16sp、最多两行，完整显示，不再被两个按钮挤成 5 个字。

## 4. 真机验证（SM-L310 / 480×480 / 38419）

- 已安装最新 APK 并连接 8765 网关：首页显示
  `会话`、`已连接·已连接网关`、`说句话`、`新建/设置`、`工作区 · 肥鱼不乐园 6`（截图
  `docs/data/screenshot-sessions-workspace-20261226.png`）；
- 对话页顶部透明紧凑栏，活动卡「正在执行 ops_bash · 8 步 ▾」+ 当前步骤，输入条完整；
- 会话设置页：返回/说句话圆钮 + 会话卡 + 模型栏；下滑可见 停止生成 / 重命名会话 /
  置顶 / 归档 / 复制会话 ID / 连接设置（截图
  `docs/data/screenshot-session-settings-20261226.png`）；
- 构建：`:app:assembleDebug` 成功（Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21）。

## 5. 仍未做/限制

- 「在电脑打开」：cyuni 插件的 `/api/conversation/open` 实际只是返回会话行，并没有真正聚焦
  DSH 桌面窗口的 RPC；本轮不伪造该按钮。若必须实现，需要额外 DSH 插件或桌面窗口协议。
- 会话搜索/归档列表分页、按工作区筛选、消息长按复制/引用/朗读、审批自动弹窗、用量/余额页、
  HTTPS 证书 pinning/一次性配对码尚未做。
- 当前桥接仍只拉前 8 个会话（按 relay 排序）；工作区只显示这 8 个范围内的分组。
