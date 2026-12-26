# 公网连接改为服务器中转 Hub（不再使用 FRP，2026-12-26）

用户觉得 FRP 多一个转发进程太麻烦，要求像 Agents Anywhere 一样：**服务器做中转，DSH 和手表只负责配对/各自主动连服务器**。
本版已把公网链路改为：阿里云 ECS 上运行 `watch_hub.py`（WSS 中继），PC 控制面网关和语音网关都改为
**主动出站连接 Hub**；不再运行 frpc/frps 公网端口转发。

## 架构

```
手表 ──WSS(证书 pin + Bearer)──> 39.108.93.52:10020 /ws/agent ──┐
                                                         [Hub: agent channel]
PC 网关(8765, 本地 DSH 19390) ──outbound WSS /ws/agent-backend ──┘

手表 ──WSS(证书 pin + Bearer)──> 39.108.93.52:10021 /ws/voice ──┐
                                                         [Hub: voice channel]
PCSERVER 语音网关(10.13.24.1:8766) ──outbound WSS /ws/voice-backend ─┘
```

- Hub：`tools/mock-gateway/watch_hub.py`（stdlib-only，Python 3.14 在 ECS 上以 systemd 运行），监听 10020/10021；
  `/health` 查看 backend/client 状态；`/pair` 仅在 10020 提供一次性配对码；Bearer token 校验所有 `/ws/*`。
- PC 网关：`server.py` 新增 `--hub-url wss://39.108.93.52:10020 --hub-channel agent`；内部后台任务
  `run_hub_bridge` 先连 Hub `/ws/agent-backend` 再连本地 `wss://127.0.0.1:8765/ws/agent`，双向转发帧；
  本地监听（127.0.0.1 + 192.168.137.1）保留，断网/局域网仍可用。**不需要 frpc**。
- 语音网关：`server.py` 加 `--hub-url wss://39.108.93.52:10021 --hub-channel voice`，同样后台桥接到本地 8766 的 `/ws/voice`。
  远端 10.13.24.1 的 `run-voice-server.cmd` 已更新，计划任务 `WatchVoiceGateway` 已重启并连上 Hub。
- 手表端 **无需改 APK**：公网地址不变（`wss://39.108.93.52:10020/ws/agent`、`:10021/ws/voice`）；证书 pin、Bearer  token、设置页配对均沿用 `docs/74`。
- 出站桥接重连：任一侧断开后 `run_hub_bridge` 关闭两端、2 秒后重连 Hub backend 与本地 WS；Hub 后端连接保持时
  手表重连无需重建后端（单订阅客户端，新客户端替换旧客户端）。Hub 每 25s 对空闲侧发 ping 保活。
- 延迟/性能：Hub 纯帧转发（不解析消息），ECS 内存约 13MB；每条语音/控制帧多经过一跳 ECS（约 30–60ms）。

## ECS 部署

- 目录 `/root/watchagent-hub/`：`watch_hub.py`、`ws_wire.py`、`auth-token.txt`、`watchhub.service`。
- 证书/私钥：`/root/watchagent-public/agent-cert.pem`、`agent-key.pem`（与 docs/74 同一张自签证书）。
- systemd：`/etc/systemd/system/watchhub.service`，`enabled` + `active`；ExecStart 参数：
  `--host 0.0.0.0 --agent-port 10020 --voice-port 10021 --tls-cert ... --tls-key ... --auth-token-file /root/watchagent-hub/auth-token.txt`
- 部署时先停 frpc（释放 10020/10021），frps 的 7000/7500 保留（旧项目不受影响）；Amazon/Aliyun 安全组 10020/10021 已放行。
- 当前 Hub 日志（journal）：`[agent] backend connected ('116.23.158.54', 10157)`、`[agent] client connected ('116.23.154.54', 10231)`（IP 为示例/动态）、`[voice] backend connected ...`。

## 验证

- Hub `/health`：10020 `{"ok":true,"channel":"agent","auth":true,"backend":true,"client":true}`；
  10021 `{"ok":true,"channel":"voice","auth":true,"backend":true,"client":true}`。
- 本地网关日志：`hub bridge: backend connected wss://39.108.93.52:10020/ws/agent-backend`、
  `hub bridge: local connected wss://127.0.0.1:8765/ws/agent`、`hello from watchagent last_seq 22`、
  `watch.session -> session-d25fa2bb-...`；手表首页显示已连接。
- 公网语音完整回合（无 frpc）：15:00 触发「说句话」→ `voice ws open` → partial「现在几点了？」→
  远端 VoiceAgent 回复「下午三点整，星期六。另外还有两个会话在跑…」→ `pcm_bytes=234606` → `AudioTrack ready` 播放；
  Hub `client` 两路都为 true。远程 `voice.log`/watch `logcat` 无鉴权/证书错误。

## 已停用

- `frpc.exe`/`frpc.toml` 仍留在 `E:/肥鱼不乐园/watch-public/` 仅作旧方案备份，**当前不再运行**；
  电脑重启后**不需要**再启动 frpc。`frps` 继续留在 ECS（旧 Minecraft 等项目使用），与 WatchAgent 无关。
- `docs/74-public-network-wss-frp.md` 的 FRP 部分已被本文取代；其 TLS 证书/配对码/Bearer 令牌说明仍然有效。

## 配对码 / 当前状态

- Hub 启动日志：`auth: token required; pairing code: 401140 (POST /pair, single-use)`；配对成功后自动轮换，
  新码同样打印在 `journalctl -u watchhub`。
- 手表已通过 ADB 写入长期 token（`agent_runtime` 偏好），**当前不需要再配对**；以后新设备配对用 Hub 的最新码。
- 当前运行进程：ECS `watchhub.service` active；本地 PC 网关（`server.py --hub-url ... --hub-channel agent`）
  与远端语音网关（`--hub-url ... --hub-channel voice`）均已连上 Hub backend；frpc 已停止。

## 后续

- 多设备/多订阅客户端路由、端到端更细粒度权限、Hub 自身监控告警尚未做；
- PC 网关与 DSH 中继仍需按当前 DSH GUI 端口启动（Hub 出站连接自动重连，不再依赖 frp 自启动）。
