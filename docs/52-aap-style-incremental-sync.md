# 借鉴 Agents Anywhere：快照 + 增量投影 + 会话订阅（2026-12-26）

用户要求 DSH 通信“多借鉴 agentanywhere 这个项目”。本轮读了 `anywhere-labs/Agents-Anywhere`
（alpha 分支）的 AAP 客户端契约与 `alpha/connector-alpha/src/runtime/agents/dsh-bridge.ts`：

- AAP 的 DSH 适配器 `DshAgentAdapter` 暴露的是**按会话的订阅流**，不是全局广播：
  `watchAgents`、`watchSessions`、`watchSession(session_id)`、`getSnapshot({session_id,max_turns})`、
  `getCommands`、`setSelections`、`interrupt(session_id, slot_id)`、`cancelQueued`、`watchSlot`；
- 初始用 snapshot 投影，之后只消费会话/槽位的变化事件；模型/思考强度（selections）、
  命令清单（commands）、排队/打断（queue/steer/cancel）都是独立能力，不和消息混在一起；
- 客户端断线后重新订阅，服务端按订阅者过滤，不再把全部会话内容推给每个客户端。

## 本轮落地到 WatchAgent 的改动

1. **`watch.session` 会话订阅**
   - 手表 `AgentClient.watchSession(sessionId)` 发送 `{"v":1,"type":"watch.session","payload":{"session_id":...}}`；
   - 进入会话详情/会话设置时订阅该会话，回到首页/审批/设置时退订（`session_id=""`）；
   - 断线重连后 `onOpen` 在 `hello` 之后自动补发当前订阅；
   - 服务端 `Gateway.watch_targets` 记录每个 WS 客户端当前订阅，连接关闭时清理；
   - 服务端收到 `watch.session` 时只给该客户端发一次完整 `snapshot`（保证刚进入的会话消息齐全），
     之后走增量。
2. **`apply_dsh_state` 增量投影**（`tools/mock-gateway/server.py`）
   - 首次或结构变化（会话集合变化、存在消息被删除）→ 全量 `snapshot`；
   - 会话变化 → 每个变化会话一条 `session.delta`；
   - 审批变化 → `approval.requested` / `approval.resolved` 差量；
   - 消息变化 → **只向 `watch_targets[client] == message.session_id` 的客户端**发
     `message.upsert`；非订阅会话即使有 10 条新消息也不推正文（首页只靠 `session.delta`
     更新标题/preview/状态/步骤）；
   - 日志增加 `DSH incremental: session_delta=N message_upsert=N approvals=N`，
     全量 snapshot 时不再打印整份状态字典（之前会刷出几万字符）。
3. **桥接层对接**（`tools/mock-gateway/dsh_bridge.py`）
   - `refresh_once()` 只轮询返回 state，不再直接改 gateway/广播；
   - `run()` 和 `async_refresh()` 调 `gateway.apply_dsh_state(state)`；
   - 保持原有的 SSE `/api/events` 提前唤醒与 10s 兜底轮询；
   - 首次启动 `main()` 也用 `apply_dsh_state` 装载初始快照。

## 真机验证（2026-12-26 02:14–02:16）

- 设备 `192.168.137.184:38419`（SM-L310），新 APK 安装后自动重连，日志：
  `recv: hello ... last_seq 8` → `recv: watch.session` → `watch.session -> session-7b26...`。
- 在手表进入测试会话 `事件推送测试请求`（`session-5f79886b-...`）后日志：
  `watch.session -> session-5f79886b...`，界面显示原有两条消息。
- 通过 DSH 中继向该会话发“请只回复：增量订阅测试四”：
  - 网关日志：`DSH sync ... messages=59` → `DSH incremental: session_delta=1 message_upsert=1`；
    `messages=60` → `DSH incremental: session_delta=1 message_upsert=1`；
  - 手表 UI 实时出现 `你 · 02:16 请只回复：增量订阅测试四` 和 `Agent · 02:16 增量订阅测试四`；
    没有重复全量快照。
- 隔离验证：保持订阅该测试会话，向另一个非订阅会话 `控制面发送测试就绪` 发“请只回复：隔离测试”：
  - 网关日志：`DSH incremental: session_delta=1 message_upsert=0`（用户/回复两条各一次）；
  - 手表 UI 中 `隔离测试` 未出现（正文没有推给非订阅会话）。
- 结果证明：**订阅会话的消息用 message.upsert 实时到达，非订阅会话只更新会话摘要、不推正文。**

## 与 AAP 的差距 / 下一步

- AAP 的 `watchSession` 是长驻流；我们目前是“订阅 + 进入时快照 + 事件驱动刷新 + 差量”，语义接近，
  但底层仍由网关轮询 DSH 后 diff；后续可改成中继直接推送 per-session 事件流，进一步降低延迟/轮询。
- AAP 把 `commands`、`setSelections`、`slots`、`interrupt` 独立建模；我们已有
  `capabilities.actions`、模型列表/会话模型切换、`session.cancel`、`session.create/rename/pin/archive`、
  `prompt.queue/steer`，但还没有 `commands` 列表和 `slot` 排队模型。
- AAP 还有 TLS 证书 pinning / 一次性配对码 / 多端点发现；我们的中继当前仍走局域网 HTTP，
  后续可补 HTTPS 指纹、十位码配对与自动发现。
- 性能：这次改动显著减少了每 3–10 秒广播整份 messages 的带宽与 Compose 重组；
  2:16 的实测中新增两条消息也只触发两次 `message.upsert`。
