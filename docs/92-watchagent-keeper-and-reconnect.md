# WatchAgent 常驻守护与断连恢复（2026-12-29）

## 问题

WatchAgent 依赖本机三段链路：

```
手表 App --wss(公网 Hub 10020)--> 本机 mock-gateway :8765 --> dsh-relay :19390 --> 当前 DSH Web 端口
```

DSH 桌面版每次重启后 Web 端口会变化（如 55721 → 57677 → 56692），而 relay 与 gateway 过去由人工/临时后台任务启动：
DSH 重启或终端会话结束后进程消失；手表端只能拿到 Hub 的 503，界面停在“连接中 / 重连中”。
同时旧版 `AgentClient` 只在失败回调里用主线程 Handler 安排重连，设备休眠或 App 回到前台时不会主动立即重试。

## 彻底解决

### 1. 本机常驻守护 `tools/watchagent-keeper.py`

- 单实例（Windows 命名互斥量），约每 4 秒巡检一次。
- 通过 `psutil` 读取 `DeepSeek Harness.exe` 进程的监听端口并 HTTP 探测 DSH 页面，自动发现**当前** DSH 端口。
- 自动启动/接管：
  - `node tools/dsh-relay/src/server.mjs --port 19390 --dsh-port <当前端口> --state-file E:/肥鱼不乐园/dsh-relay-state.json`
  - `python tools/mock-gateway/server.py --port 8765 ... --tls-cert/--tls-key --auth-token-file --dsh-relay http://127.0.0.1:19390 --dsh-token-file ... --dsh-events --hub-url wss://39.108.93.52:10020 --hub-channel agent`
- DSH 端口变化时自动重启 relay 和 gateway，并等待 relay 就绪。
- 校验 relay `/api/sessions`（Bearer token）与 gateway 进程参数；发现异常自动重启。
- 轮询公网 Hub `https://39.108.93.52:10020/health`，连续两次 `backend=false` 时重启 gateway。
- 启动：开始菜单 Startup 快捷方式 `WatchAgentKeeper.lnk`（`pythonw.exe` 隐藏运行），登录即自动启动；`schtasks` 创建计划任务在本机被拒绝（Access denied），故采用 Startup 快捷方式。
- 日志：`E:/肥鱼不乐园/gateway-relay/keeper.log`、`relay.log`、`gateway.log`。

### 2. 手表端自动重连（WatchAgent App）

`watch-app/app/src/main/java/com/scarlet/watchagent/network/AgentClient.kt`：
- 新增用户连接意图 `userWantsConnection`，手动断开不会被自动重连覆盖；
- 新增 15 秒看门狗：已连接但超过 120 秒没有服务端消息/心跳则强制重连；`socket == null` 但未安排重连时补排重连；
- 新增 `wakeOrReconnect()`：取消延迟重连并立即打开 WebSocket；
- 连接/收到消息时刷新 `lastServerAt`。

`AgentConnectionService.kt`：
- 注册 `ConnectivityManager.NetworkCallback`，网络恢复时调用 `wakeOrReconnect()`；
- 每 30 秒心跳调用 `wakeOrReconnect()`；
- `onStartCommand` 立即唤醒重连。

`MainActivity.kt`：
- `onStart` 调用 `AgentRuntime.ensureStarted` 与 `client.wakeOrReconnect()`，回到前台立即补偿重连。

## 验证

- 杀掉旧 relay/gateway 后 4 秒内 keeper 日志出现 `relay unhealthy -> restart`、`relay started`、`gateway started`；
- 公网 Hub `/health` 返回 `backend:true, client:true`；
- 网关日志出现 `hello from watchagent`、`watch.session -> session-...`；
- 手表截图确认页面已回到已连接会话。
- 说明：手表端改动已构建 `watch-app/app/build/outputs/apk/debug/app-debug.apk`；本机 ADB 于 01:33 后暂时失联，尚未安装到手表；旧版手表 App 在服务端恢复后已能自动重连。
