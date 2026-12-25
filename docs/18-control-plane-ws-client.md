# 控制面 WebSocket 客户端与本地 Mock 网关联调（2026-12-25）

> 目标：把手表端从「本地 MockData」推进到「真实的 WSS 控制面客户端」：快照 + 增量、审批回传、断线自动重连与快照恢复；先用本机 Python Mock 网关做真机端到端验证，再替换成正式网关。

## 1. 本轮新增内容

| 文件 | 作用 |
|---|---|
| `watch-app/.../network/AgentProtocol.kt` | 协议解析/构造：`hello`、`snapshot`、`session.delta`、`approval.requested`、`approval.resolved`、`approval.respond`；Org.JSON 解析，无额外序列化依赖 |
| `watch-app/.../network/AgentClient.kt` | OkHttp WebSocket（4.12.0）：连接、握手后发 `hello(last_seq)`、消息分发、心跳 15s、断线指数退避重连（1/2/4/8/15s）、发送审批响应、手动断开/重连 |
| `watch-app/.../network/AgentStore.kt` | Compose 状态存储（`sessions`/`approvals` 列表、`connection`、`lastSeq`、`endpoint`）；`applySnapshot`（权威，重置 `lastSeq`）、`upsertSession`、`addApproval`、`resolveApproval`（含本地乐观更新） |
| `watch-app/.../ui/AgentApp.kt` | 接入 Store/Client；主页新增连接状态条（点击进入设置）；新增「网关连接」设置页（本机 ADB reverse / PC 热点两个预设端点、重新连接、断开）；审批「允许一次/拒绝」在已连接时发送 `approval.respond` 并本地先更新 UI |
| `watch-app/app/build.gradle.kts` | 增加 `com.squareup.okhttp3:okhttp:4.12.0` |
| `watch-app/app/src/main/AndroidManifest.xml` | 增加 `INTERNET`、`ACCESS_NETWORK_STATE`；`usesCleartextTraffic=true`（仅开发期 ws://，正式网关应改 wss://） |
| `tools/mock-gateway/server.py` | 纯 Python 标准库的 RFC6455 Mock 网关：`hello` 后发 `snapshot`；定时推送 `session.delta` 与新 `approval.requested`；收到 `approval.respond` 后广播 `approval.resolved` + `session.delta`；支持多客户端、ping/pong |

## 2. 协议（v1，当前实现）

客户端 → 网关：

```json
{"v":1,"type":"hello","client":"watchagent","last_seq":0}
{"v":1,"type":"approval.respond","client_msg_id":"<uuid>","payload":{"request_id":"a1","decision":"allow_once"}}
```

网关 → 客户端：

```json
{"v":1,"type":"snapshot","seq":1,"payload":{"sessions":[...],"approvals":[...]}}
{"v":1,"type":"session.delta","seq":2,"payload":{"session":{...}}}
{"v":1,"type":"approval.requested","seq":3,"payload":{"id":"a3","session_id":"s3",...}}
{"v":1,"type":"approval.resolved","seq":4,"payload":{"request_id":"a1","decision":"allow_once"}}
```

- `snapshot` 视为权威：清空并替换本地 sessions/approvals，并把 `lastSeq` 设为快照的 `seq`（服务端重启后序号可能重置）。
- `approval.respond` 目前带 UUID `client_msg_id`；网关端尚未做去重表，正式网关应做幂等与一次性校验。
- 表盘/通知尚未接入此协议（下一阶段做 `ComplicationDataSourceService`）。

## 3. 本地联调步骤（已实测）

前置：手表 USB 调试/无线 ADB 已连上（`adb connect <ip>:<port>`）；Mock 网关默认只监听本机 `127.0.0.1:8765`。

```bash
# 1) 本机启动 Mock 网关
cd E:/肥鱼不乐园/Galaxy-Watch-App
python tools/mock-gateway/server.py --port 8765

# 2) 另开终端：把手机的 8765 反向转发到电脑 8765（需要保持 adb server 存活）
ADB="E:/Android/Sdk/platform-tools/adb.exe"
"$ADB" start-server
"$ADB" -s <手表IP>:<端口> reverse tcp:8765 tcp:8765

# 3) 安装并启动手表 App（默认端点 ws://127.0.0.1:8765/ws/agent）
"$ADB" -s <手表IP>:<端口> install -r watch-app/app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s <手表IP>:<端口> shell am start -n com.scarlet.watchagent/.MainActivity
```

> 重要：`adb reverse` 依赖 adb server 存活。本机调试时用了一个后台常驻进程保持 `adb start-server` + `reverse`；一旦 `adb kill-server` 或后台进程结束，反向隧道即失效。若不想依赖反向隧道，可在设置页切到「PC 热点局域网」（`ws://192.168.137.1:8765/ws/agent`），并让 Mock 网关监听 `192.168.137.1`/`0.0.0.0`（注意 Windows 防火墙）。

## 4. 真机验证结果（SM-L310，2026-12-25 14:03–14:08，Android 16 / SDK 36）

| 步骤 | 结果 |
|---|---|
| 启动 App，自动连接 `ws://127.0.0.1:8765/ws/agent`（经 ADB reverse） | 服务器日志：`client connected`、`hello from watchagent last_seq 0`；UI 显示「已连接 · 已连接网关」 |
| 收到 `snapshot` | UI：`4 会话 · 2 待审批`、会话标题/预览/状态来自服务器快照（替换了原来的 `MockData`） |
| 4s 后收到 `session.delta`（s2 预览更新）与 8s 后收到 `approval.requested`（a3） | UI 变为 `4 会话 · 3 待审批`（`3 项审批等你决定`），新审批进入列表 |
| 打开审批中心 → 打开 a1 → 滚到按钮 → 点「允许一次」 | 服务器日志：`recv: approval.respond <uuid>`、`resolved a1 allow_once seq 4`；UI 回到会话页，s1 状态「运行中」、预览「已允许：运行 adb connect 192.168.137.184:44357」；主页待审批变 2 |
| 杀掉 Mock 网关进程 | 约 2s 内 UI 状态条变为「重连中 · 连接断开，自动重连中…」 |
| 重启 Mock 网关（新进程，初始 seq=1） | 客户端在退避后自动重连，服务器日志 `hello from watchagent last_seq 4`；UI 恢复「已连接 · 已连接网关」，并收到新快照；随后模拟事件再次推送，UI 更新到 3 待审批 |
| 点击主页连接状态条进入「网关连接」设置页 | 显示状态、当前端点、两个预设端点（本机反向 / PC 热点）与重新连接/断开按钮；已实测进入与返回 |

抓到的 UI 文本（uiautomator dump）示例：

```
Agent Watch
4 会话 · 3 待审批
已连接 · 已连接网关
3 项审批等你决定
修手表配对脚本 / 待审批 / 需要允许执行 adb connect …
```

## 5. 已知限制 / 下一步

- **审批消息文本仍来自本地 `MockData`**：协议当前只同步会话元数据与审批，不同步消息内容；会话详情中的消息气泡仍读 MockData。下一步把 `messages` 加入 snapshot/delta，或按会话按需拉取。
- **端点硬编码预设**：设置页目前只有两个预设端点，不能任意编辑；也没有持久化（App 重启回默认）。后续加 DataStore/SharedPreferences 或手机伴侣配置（也可支持扫码/配对码）。
- **`ws://` 明文**：仅用于局域网/ADB 反向开发；正式网关应使用 `wss://` 并启用 TLS、配对码/短期 token、刷新与吊销。当前没有认证与鉴权。
- **`client_msg_id` 未去重**：Mock 网关没做幂等表，正式网关必须做（同一 `client_msg_id` 只执行一次）。
- **未做消息序号严格乱序过滤**：目前靠快照 + delta 幂等覆盖；正式网关可加入 `seq` 检测与重同步。
- **Mock 网关只监听 `127.0.0.1`**：`LAN_ENDPOINT` 需要改监听地址和 Windows 防火墙规则后才能用。
- 调试设置尚未恢复：`svc power stayon true`、`screen_off_timeout=1800000` 等仍在生效；全部联调结束后要恢复默认省电策略。
- **WFF 表盘、复杂功能数据源、语音 MVP、真实网关（DSH/AAP 适配）** 仍未实现，是本目标后续轮次的主要工作。
