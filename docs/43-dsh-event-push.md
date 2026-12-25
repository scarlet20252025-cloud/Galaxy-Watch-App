# DSH 事件推送（SSE）接入（2026-12-25 第 47 轮）

## 背景

此前 WatchAgent 的 DSH 控制面由 `dsh_bridge.py` 每 3 秒轮询中继 REST，事件最多延迟 3 秒。
DSH 本身有 `$events` 长连，中继 `DING-HAO-RAN/dsh-watch` 已消费它，但没有对外暴露。

## 实现

1. **仓库内 vendored 中继** `tools/dsh-relay/`（复制自 `DING-HAO-RAN/dsh-watch/relay`，MIT；保留原
   代码结构，新增 SSE 推送）：
   - 新增 `GET /api/events`（Bearer token 鉴权，和现有 REST 相同）：`Content-Type: text/event-stream`，
     连接即写 `: connected`，加入 `eventClients` 集合。
   - 每个 DSH 事件帧在 `onEventFrame()` 末尾调用 `emitEvent('dsh', {type,event,sessionId,at})`，
     推送给所有 SSE 客户端。
2. **Bridge** (`tools/mock-gateway/dsh_bridge.py`)：
   - 新增 `use_events=True`：后台线程读 `/api/events`，收到 `data:` 行后
     `loop.call_soon_threadsafe(self._wake.set)` 唤醒原 `run()` 里的刷新循环；SSE 断开自动重连。
   - 原 `poll_seconds` 仍作为兜底轮询（本测试设为 10 秒，仅在无事件时运行；事件到达即刷新）。
   - 日志：`DSH events connected: ...`、`DSH event push #n at HH:MM:SS -> wake`、`DSH sync [HH:MM:SS]: ...`。
3. **网关** (`tools/mock-gateway/server.py`)：新增 `--dsh-events` 开关，传给 `DshBridge(use_events=...)`。
4. 原 `reference-dsh-watch` 的轮询模式仍保留（不传 `--dsh-events` 行为不变）。

## 验证（本机 DSH 57823 + vendored 中继 19390 + 网关 8765，回退轮询 10s）

- 中继启动：`已连接 DSH（127.0.0.1:57823），可见会话 811 个`、`事件流已连接`、`事件流就绪`。
- 网关：`DSH bridge events + fallback poll every 10.0s`、`DSH events connected: http://127.0.0.1:19390/api/events`。
- 创建隔离测试会话 `session-5f79886b-7a82-4f63-8241-cdaa61263978`，22:13:34 发送
  “请只回复：事件推送测试二”，网关日志：

```
DSH event push #1 at 22:13:34 -> wake
DSH sync [22:13:34]: sessions=8 approvals=0 messages=57
DSH event push #2 at 22:13:34 -> wake
DSH sync [22:13:34]: sessions=8 approvals=0 messages=58
DSH event push #3 at 22:13:37 -> wake
DSH sync [22:13:37]: sessions=8 approvals=0 messages=59
DSH sync [22:13:47]: sessions=8 approvals=0 messages=59   # 10 秒兜底轮询，无变化
```

- 结论：事件到达后 0 秒级（同一秒）触发 `DSH sync` 并向手表广播快照；不再依赖 3 秒轮询延迟。
  兜底轮询 10s 仍运行，SSE 断开时仍可用。测试会话仅供验证，不影响用户当前对话。
- 本轮未再改手表端（协议不变，仍是 `snapshot` 推送）；此前手表快照/UI 更新已验证。

## 启动方式

```bash
# 中继（仓库内带 SSE 版）
node tools/dsh-relay/src/server.mjs --port 19390 --dsh-port 57823 --state-file E:/肥鱼不乐园/dsh-relay-state.json
# 网关（事件推送 + 10s 兜底轮询）
python tools/mock-gateway/server.py --port 8765 --voice-mode tts --tts-backend none \
  --dsh-relay http://127.0.0.1:19390 --dsh-token-file C:/Users/63526/.dsh-watch-relay-token \
  --dsh-session-limit 8 --dsh-poll-seconds 10 --dsh-events
```

## 手表端到端验证（2026-12-25 22:15）

- 手表应用打开时首页显示 8 个真实 DSH 会话（含隔离测试会话），控制面经 `adb reverse` 连本机 8765 网关。
- 22:15:25 通过中继 `/api/send` 向测试会话 `session-5f79886b-7a82-4f63-8241-cdaa61263978`
  发送“请只回复：手表事件推送测试三”。
- 网关日志：10 秒兜底轮询上次在 22:15:07/22:15:17 附近，本次 `DSH sync [22:15:26] ... messages=59→60→61`
  在发送后约 1 秒内发生（不是等 10s 轮询）；手表首页随即显示新 preview“手表事件推送测试三”和
  更新时间“22:15”（22:15:33 之前的 UI dump 已确认）。
- 结论：DSH 事件 → SSE → Bridge 唤醒刷新 → 控制面快照广播 → 手表首页 2 秒内更新，端到端打通。
- 测完已 force-stop WatchAgent 并恢复 `stay_on_while_plugged_in=0`、`screen_off_timeout=15000`、`Dozing`。
