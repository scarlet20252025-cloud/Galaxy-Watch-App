# 公网连接：阿里云 ECS + FRP + WSS/TLS + Bearer 鉴权 + 配对码（2026-12-26）

## 结论 / 拓扑

选择 **阿里云 ECS 公网中转 + FRP（已有 frps）+ 端到端 WSS/TLS + 共享 Bearer 令牌 + 一次性配对码**。
原因：ECS 已有 `frps 0.71.1` 常驻并已放行 10001–10100；frp 支持断线重连、TCP 多路复用、TLS 加密
frpc↔frps；TLS 在 PC/语音服务器端直接终止，手表只信任证书指纹（无需域名/CA），Bearer 令牌保护
控制面（DSH 会话/审批）和语音面，公网裸端口无法直接操作。

```
手表 ──WSS(证书 pin + Bearer)──> 39.108.93.52:10020 ─frps→frpc(PC)─> 127.0.0.1:8765  (DSH 控制面)
手表 ──WSS(证书 pin + Bearer)──> 39.108.93.52:10021 ─frps→frpc(PC)─> 10.13.24.1:8766 (语音网关)
```

- 控制面仍在本机 PC（8765，DSH 中继 19390 本地）；
- 语音仍在 `PCSERVER 10.13.24.1:8766`（SenseVoice + xiao_ya + 独立 VoiceAgent），不在 PC/手表合成；
- frpc 跑在 PC，一条配置同时代理本机 8765 和内网 10.13.24.1:8766。

## 端点

| 用途 | 地址 |
|---|---|
| 控制面 · 公网 | `wss://39.108.93.52:10020/ws/agent` |
| 语音 · 公网 | `wss://39.108.93.52:10021/ws/voice` |
| 控制面 · PC 热点局域网 | `wss://192.168.137.1:8765/ws/agent` |
| 控制面 · ADB 反向 | `wss://127.0.0.1:8765/ws/agent` |
| 语音 · 局域网 | `wss://10.13.24.1:8766/ws/voice` |

App 默认控制面 = 公网；连续失败自动在 公网 → 热点局域网 → ADB 反向 之间轮换。
App 默认语音 = 公网；设置页可在 公网/局域网 间切换。旧的 `ws://` 端点启动时自动迁移为 `wss://`。

## TLS 证书（自签 + 指纹 pin）

- 证书生成于 ECS：`/root/watchagent-public/agent-cert.pem`；SAN：`IP:39.108.93.52`、
  `IP:192.168.137.1`、`IP:127.0.0.1`、`IP:10.13.24.1`、`DNS:localhost`；有效期 10 年。
- 本地副本：`E:/肥鱼不乐园/watch-public/agent-cert.pem` / `agent-key.pem` / `auth-token.txt`（**不进 Git**）。
- 远端语音机副本：`C:\Users\PCserver\watch-gateway\agent-cert.pem` / `agent-key.pem` / `auth-token.txt`。
- 证书 SHA-256 指纹：`dd60fb755d62d0ce2c5fba5ad2a40d3e74de221331f0421e4b58a7a93545233a`；
  App 的 `PublicNet.kt` 内置该指纹做 pin，其他证书直接拒绝；由于 SAN 覆盖所有端点，同时保留主机名校验。

## 鉴权与配对

- `server.py` 新增 `--tls-cert/--tls-key/--auth-token/--auth-token-file/--pair-code`。
- 启用 auth 后，`/ws/agent`、`/ws/voice` 握手必须带 `Authorization: Bearer <token>`，否则 401。
- 控制面网关还提供 `POST /pair {"code":"123456"}`（HTTPS，同样校验证书 pin）：
  - 配对码 6 位、一次性、用后自动轮换，当前码打印在网关日志：
    `auth: token required; pairing code: XXXXXX`，配对成功后日志 `pairing ok; new pairing code: ...`；
  - 成功返回 `{"ok":true,"token":"..."}`；手表设置页「公网配对」输入配对码即可保存令牌并重连；
  - 语音服务器不提供配对端点的使用，只需同一令牌。
- 实测（从本机经公网）：
  - `https://39.108.93.52:10020/health` → `200 {"ok": true, "auth": true}`；
  - `https://39.108.93.52:10021/health` → `200 {"ok": true, "auth": true}`；
  - `POST /pair {"code":"970328"}` → `200 {"ok":true,"token":"..."}`（已轮换为 `530875`）；
  - `/ws/agent`、`/ws/voice` 无令牌 → `401 Unauthorized`；带令牌 → `101 Switching Protocols`。

## FRP 配置

ECS 已有 `/etc/frp/frps.toml`：`bindPort=7000`、`allowPorts=10001-10100`、`frps` active/enabled。
本机 `E:/肥鱼不乐园/watch-public/frpc.exe` + `frpc.toml`（真实 token 不提交；示例见
`tools/deploy/frpc-watchagent.example.toml`）：

```
serverAddr = "39.108.93.52"; serverPort = 7000
auth.method = "token"; auth.token = "<from /etc/frp/frps.toml>"
transport.tls.enable = true
[[proxies]] watchagent-control: local 127.0.0.1:8765 -> remote 10020
[[proxies]] watchagent-voice:   local 10.13.24.1:8766 -> remote 10021
```

启动日志：`login to server success ... proxy added ... start proxy success` ×2；公网 10020/10021 开放。
尝试创建登录自启动计划任务被拒（Access denied，当前非管理员），**当前 frpc 由后台进程运行**，
重启电脑后需手动再运行 `E:/肥鱼不乐园/watch-public/frpc.exe -c E:/肥鱼不乐园/watch-public/frpc.toml`；
如需开机自启，提权后创建计划任务或放入当前用户 Startup 目录。

## 服务端/手表端改动

- `tools/mock-gateway/server.py`：多监听地址 + TLS + Bearer 校验 + `/health` + `/pair`；
  TLS 时同时支持 `wss://`；`--host` 仍支持 `127.0.0.1,192.168.137.1` 双地址。
- `watch-app/.../network/PublicNet.kt`（新）：OkHttp 共享客户端，证书 SHA-256 pin；wss/https 走 pinned TLS。
- `AgentStore`：新增 `authToken`；默认/局域网/ADB 常量改为 wss 地址。
- `AgentRuntime`：读取/保存 `auth_token`，旧 `ws://` 端点自动迁移为 wss。
- `AgentClient`：握手加 `Authorization`；`pair(code)` 调用 HTTPS `/pair` 并保存令牌重连；
  失败回退在 公网 → 局域网 → ADB 三端点轮换；旧 socket 回调守卫保留。
- `VoiceController`：默认语音端点改为公网 WSS；`openVoiceSocket()` 使用 `PublicNet` 加令牌；
  旧 `ws://10.13.24.1` 自动迁移 wss。
- `AgentApp` 设置页：公网/热点/ADB 控制面预设、6 位配对码输入与「配对」按钮、令牌状态、
  公网/局域网语音预设。
- 远端 `run-voice-server.cmd` 已加 `--tls-cert/--tls-key/--auth-token-file`，上传新 `server.py`，
  重启 `WatchVoiceGateway` 成功（日志 `auth: token required ...`、`listening wss://0.0.0.0:8766`）。

## 本机启动命令（WSS 版）

```powershell
# 1) 控制面网关（TLS + Bearer + 配对码；hosts 同时监听回环与热点）
python tools/mock-gateway/server.py --host 127.0.0.1,192.168.137.1 --port 8765 `
  --voice-mode tts --tts-backend none --dsh-relay http://127.0.0.1:19390 `
  --dsh-token-file C:/Users/63526/.dsh-watch-relay-token --dsh-session-limit 8 `
  --dsh-poll-seconds 10 --dsh-events `
  --tls-cert E:/肥鱼不乐园/watch-public/agent-cert.pem `
  --tls-key E:/肥鱼不乐园/watch-public/agent-key.pem `
  --auth-token-file E:/肥鱼不乐园/watch-public/auth-token.txt

# 2) FRP 客户端（把控制面 8765 和远端语音 10.13.24.1:8766 映射到 ECS 10020/10021）
E:/肥鱼不乐园/watch-public/frpc.exe -c E:/肥鱼不乐园/watch-public/frpc.toml
```

`E:/肥鱼不乐园/watch-public/` 下的 `agent-cert.pem`、`agent-key.pem`、`auth-token.txt`、`frpc.toml`、
`frpc.exe` 均不进入 Git；`frpc.toml` 的 `auth.token` 必须与 ECS `/etc/frp/frps.toml` 一致。

## 尚未完成 / 待真机

1. **新 APK 尚未安装到手表**：`app-debug.apk`（含公网 TLS/配对/设置页）已构建成功
   （`BUILD SUCCESSFUL in 1m 4s`），但手表无线调试端口不可达：mDNS 仍广告旧的 `40247`，用户提供的
   `46609` 也 `Connection refused`，而 ping `192.168.137.184` 正常（4ms）——说明手表在线但无线调试
   已在息屏/切换网络后关闭。当前手表上仍是旧 APK，旧 `ws://` 会连不上已改为 WSS+auth 的网关。
   需要在手表上重新打开「开发者选项 → 无线调试」并给出当前端口，安装后在设置页输入配对码
   （当前码见 `gateway.log` 最新 `pairing code`，写完时是 `530875`，用后轮换）。
2. 公网语音完整语音回合（ASR/LLM/TTS 回播）待新 APK 安装后用公网端点做一次真机端到端；
   目前只验证了 HTTPS health/配对/WSS 握手与鉴权。
3. 长期 frpc 自启动（提权后计划任务）与网关/DSH 中继自启动脚本尚未配置。
