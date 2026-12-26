# 公网连接：阿里云 ECS + FRP + WSS/TLS + Bearer 鉴权 + 配对码（2026-12-26）

> **2026-12-26 15:00 更新**：公网已改为 ECS **Hub 服务器中转**，不再运行 frpc（见 `docs/75-server-hub-relay.md`）。
> 本文的证书指纹、TLS、Bearer 令牌和一次性配对码协议仍然有效；但当前配对码由 Hub 生成，查看方式为
> `journalctl -u watchhub`（部署时生成的是 `401140`），不再是本地 `gateway.log`；手表已保存长期 token，无需重新配对。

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

## 真机验收（2026-12-26 14:38–14:41，公网路径）

- 用户给出新无线调试端口 `43603`，安装 `app-debug.apk` 成功；`run-as` 写入临时
  `agent_runtime.xml`（`endpoint=wss://39.108.93.52:10020/ws/agent`、`auth_token=…`、
  `voice_endpoint=wss://39.108.93.52:10021/ws/voice`）后启动。
- 公网控制面：首页/设置显示 `已连接 · 已连接网关`、`wss://39.108.93.52:10020/ws/agent`；
  网关日志 `hello from watchagent last_seq 0`、`watch.session -> session-ca7f9427-…`、`models.request`。
  （首次启动因屏幕/后台切换未连上，唤醒并前置 Activity 后稳定连接；FGS `AgentConnectionService` 正常。）
- 公网语音完整回合：设置页触发「说句话」→ 手表 `voice ws open`（公网 10021）→
  `voice.partial: 现在。` → `现在几点了？` → 远端 `VoiceAgent timing ... agent=0.83s` →
  `voice standalone reply sent ... tts=sherpa pcm_bytes=82212` → 手表 `voice.reply received ... 现在是下午两点四十一分。`
  → `AudioTrack ready` 播放；远端日志 `voice client connected`、`voice.start`（带 context）均经公网 WSS + Bearer 鉴权成功。
- 语音结束后仍有正常的 `voice ws failure ... phase=IDLE ... EOFException` 日志（phase=IDLE 不弹错误 UI，纯日志噪声）。
- 手表已装新 APK；令牌通过 ADB 临时写入偏好，设置页「公网配对」输入配对码的点击路径尚未真机点测
  （配对接口已从 PC 经公网验证 200/token）。

## 尚未完成 / 后续

1. **一次性配对码不会要求频繁配对**：只有首次/新设备/令牌被清除或更换时才需要配对码；配对成功后
   长效 token 存在手表 `agent_runtime` 偏好中，后续重连、网关重启都继续用 token。网关重启会重新打印
   新的 6 位配对码（只影响尚未配对的新设备），不改 `auth-token.txt` 则已配对设备不受影响。
   当前网关最新配对码仍是 `530875`（PC 测试用过 970328 后轮换；`530875` 尚未被使用）。
2. frpc 当前在后台运行，但登录自启动任务因权限被拒（Access denied），**电脑重启后需手动运行**
   `E:/肥鱼不乐园/watch-public/frpc.exe -c E:/肥鱼不乐园/watch-public/frpc.toml`；
   网关/DSH 中继（约 19390）也需按需重启（中继依赖当前 DSH GUI 端口）。
3. 公网长时稳定性、断网重连、令牌轮换、设置页配对按钮点击与多设备场景尚未做压力测试；
   网关的 Bearer token 与证书私钥在 `E:/肥鱼不乐园/watch-public/`，不要提交仓库。
