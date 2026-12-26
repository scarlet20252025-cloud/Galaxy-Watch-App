# 工作区可见性复核 + 全链路性能/bug 复查（2026-12-26 12:50–12:58）

## 1. 工作区会话修复复核

- `~/.dsh/storages/workspace.json`：肥鱼不乐园 `sessionIds` 共 148 个，**包含**重建后的
  `session-6645cf14-6632-4360-9840-c86a9f7cb60e`，**不包含**旧孤儿 `session-b82732f9-...`。
- 中继 `/api/sessions`：`清理磁盘空间`（6645cf14…）`project=肥鱼不乐园, running=true`；旧孤儿
  `b82732f9…` 已 `running=false` 并归档。
- 为避免再次产生“桌面不可见”的孤儿，`tools/dsh-relay/src/relay.mjs` 的 `/api/create` 对
  **显式传入但无法解析的 `workspace` 返回 400**（`找不到工作区: ...`），不再静默回退 cwd。
  已验证：
  - `POST /api/create {"workspace":"不存在的测试工作区"}` → `400`，不创建会话；
  - `POST /api/create {"workspace":"肥鱼不乐园"}` → `200` 并由 `/api/session/action archive` 归档测试会话；
  - 中继重启后日志：`会话索引已预热（841 条）`、`事件流就绪`。
- 旧孤儿 `b827…` 已取消并归档；用户如需要，可在 DSH 里取消归档查看。新的 `6645cf14…`
  会话继续运行在肥鱼不乐园工作区，DSH 桌面侧栏刷新后可见。

## 2. 新发现并修复的两个问题

### 2.1 ADB 反向隧道丢失后控制面永久重连失败

- 现象：`adb reverse --list` 为空（adb server 重启/被杀后会丢）；网关仅监听 `127.0.0.1:8765`，
  手表默认端点也是 `ws://127.0.0.1:8765/ws/agent`，App 只能永远重连失败，UI 一直“重连中”。
- 修复 A（网关多地址）：`tools/mock-gateway/server.py` 支持 `--host` 逗号分隔多地址，逐个
  `start_server`，某一地址绑定失败只告警不退出；本地网关现在同时监听
  `127.0.0.1:8765` 与 **热点地址 `192.168.137.1:8765`**（只绑热点口，不绑学校 LAN 口，避免无鉴权暴露给大网）。
- 修复 B（端点自动回退）：`AgentClient.kt` 连续两次连接失败后，若当前端点是已知默认端点，
  会在 `127.0.0.1`（ADB 反向）与 `192.168.137.1`（PC 热点局域网）之间自动切换，自定义端点不动；
  `attempt` 归零后重试，避免无限死等。
- 验证：
  - 手表侧 `toybox nc 192.168.137.1 8765` → `rc=0`；
  - 删除全部 reverse、force-stop 重启 App：日志
    `endpoint fallback: ws://127.0.0.1:8765/ws/agent -> ws://192.168.137.1:8765/ws/agent`，
    网关日志 `client connected ('192.168.137.184', 58060)` → `hello from watchagent`；
  - 之后重新加回 reverse，网关重启，手表自动重连（12:56:26 `client connected ('127.0.0.1', 58656)`，
    `hello from watchagent`），无手动操作。

### 2.2 重连时旧 WebSocket 回调污染新连接

- `AgentClient.kt` 的回调（onOpen/onMessage/onClosing/onClosed/onFailure）原未校验
  `socket === webSocket`；`reconnect()` 先关旧再开新时，旧连接迟到的失败/关闭回调可能把新连接
  标为失败、重复排重连，造成 UI 抖动和额外射频唤醒。
- 修复：全部回调加 socket 身份守卫；`onClosing` 不再清空 `socket`，交给受守卫的 `onClosed`
  统一清理并只排一次重连；`socket` 改为 `@Volatile`。
- 验证：编译 `BUILD SUCCESSFUL`，安装到手表；杀掉网关等待 4s 再重启，App 自动恢复连接，
  未出现重复重连或错误弹窗。

## 3. 性能/稳定性复查结果

- `adb install -r` 最新 APK 成功；`dumpsys meminfo`：WatchAgent **TOTAL PSS 71,047 KB /
  RSS 123,348 KB**；`top -b -n 2 -d 1 -m 12` 中 WatchAgent 未进入前 12 名（亮屏、刚启动/重连后）。
- `logcat -d -t 600` 无 `FATAL EXCEPTION` / `ANR in` / AndroidRuntime 崩溃；App 后台 FGS
  (`AgentConnectionService`, foregroundId=1001, specialUse) 正常；亮屏测试后 `mWakefulness=Awake`，
  测试完发送 sleep 回 Dozing。
- 电量 93%、`status=3`（放电），温度 25.1°C；未做新的长时耗电采样（上轮 10 分钟待机约 5mA/KWS 约 30mA 数据仍有效，
  本轮改动仅多地址绑定/回退，无新增常驻定时器）。
- 首次连接会发 2 次 `models.request`（`connected` 状态推进 + UI 首帧），无循环请求；网关 SSE
  事件合并 0.6s、兜底轮询 60s、详情缓存沿用，`DSH sync` 空闲期间无重复广播。
- Python 单测：`Ran 33 tests in 3.989s OK`；`node --check tools/dsh-relay/src/relay.mjs` 通过。

## 4. 尚未做 / 已知边界

- DSH 桌面端是否需要手动刷新才能立刻看到新会话，取决于其自身列表刷新；数据层（workspace.json、
  中继列表）已确认正确。
- 控制面网关仍无 token 鉴权：本轮只绑定回环 + 热点口，后续可加配对 token/TLS（避免校园网暴露）。
- 未重新做整夜耗电、低电量暂停、KWS 误唤醒长稳测试。
- 语音仍使用远端 10.13.24.1:8766 的 SenseVoice + xiao_ya(pitch 1.12)；音色“像 soft-child”只是近似，
  非声纹克隆。
