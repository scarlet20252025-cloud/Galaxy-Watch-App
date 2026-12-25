# DSH 会话历史分页（2026-12-25 第 42 轮）

## 背景

`dsh_bridge.py` 之前每个会话只取最近 40 条消息（relay 的 `MAX_MESSAGES=40`），长会话看不到更早内容。
中继 `GET /api/session?id=<sid>&through=<seq>` 本身支持用 `beforeSeq` 往前翻页，返回
`messages`、`hasMore`、`beforeSeq`。

## 实现

- **Bridge** (`tools/mock-gateway/dsh_bridge.py`)
  - `DshRelayClient.get_session(sid, through=None)` 支持 `&through=<seq>`。
  - `DshBridge._map_message()` 复用消息映射；`DshBridge.fetch_history(sid, before_seq)` 调用
    relay 获取一页（最多 40 条），返回 `{session_id, messages, has_more, before_seq}`。
  - `_poll_once` 在会话对象上附带 `has_more`、`before_seq`，供手表显示“加载更早消息”按钮。
- **网关** (`tools/mock-gateway/server.py`)
  - 新增控制面消息 `{"type":"history.request","payload":{"session_id":"...","before_seq":N}}`，
    处理后在对应控制连接回复 `{"type":"history.page","payload":{...}}`。
- **手表端**
  - `AgentProtocol.historyRequest()`，`AgentSession` 增加 `hasMore` / `beforeSeq`（从快照解析
    `has_more` / `before_seq`）。
  - `AgentStore.prependHistory()` 去重后把旧消息插到该会话最前面，并推进分页游标；
    `historyIds` + `historyCursor` 保存已加载的历史，`applySnapshot()` 不再清掉这些旧页，
    避免 DSH 每 3 秒轮询广播快照时把用户刚翻出来的历史冲掉。
  - `AgentClient.requestHistory()` 与 `"history.page"` 分支。
  - 会话详情页顶部新增「加载更早消息」按钮（`session.hasMore && beforeSeq > 0`）；
    点击后显示「加载中…」，加载完成后旧消息插到列表前部。

## 真机验证（2026-12-25 21:56–21:58，SM-L310）

- 网关 DSH 模式启动：`DSH sync: sessions=8 approvals=0 messages=61`。
- 手表打开真实会话 `便宜且支持ADB调试的手表`，顶部出现「加载更早消息」。
- 点一次：网关日志 `history.request` → `history page sent ... messages=8 has_more=True before_seq=12541`；
  手表顶部消息变为更早的 round 35 内容，按钮仍在。
- 再等 7 秒（跨越至少两轮 DSH 轮询/快照）后 UI dump 仍显示该旧消息，说明历史页不会被后续快照清空。
- 连续第二次点击曾收到下一页（`messages=5 has_more=True before_seq=12254`），游标继续推进。
- 测试后已 force-stop WatchAgent、恢复 `stay_on_while_plugged_in=0`、`screen_off_timeout=15000`、`Dozing`。

## 已知限制

- 还没有做“保持当前滚动位置”：插入旧消息后 ScalingLazyColumn 的视觉位置可能跳动，后续可记录
  当前 visible item 并 offset 补偿。
- 历史页只在当前打开会话期间保存在内存（`AgentStore`）；重开/重连后会回到最近 40 条，再手动翻。
- 每页受 relay `MAX_MESSAGES=40` 限制；`hasMore` 取自 relay 响应。
- DSH 事件推送仍是 3 秒轮询快照（不是 DSH 事件流直推）；审批回写仍受 DSH 会话审批策略影响。
