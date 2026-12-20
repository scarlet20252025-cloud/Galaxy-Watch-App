# Agent 对话管理：协议、竞品与手表端设计（调研 2026-12-20）

> 结论先行：**手表端 MVP 做“待处理优先”的窄场景**（审批 / 通知 / 语音续聊），协议层可参考 **AAP（Agents Anywhere）** 或 **ACP**，不要自造一套无法扩展到多端的协议；语音链路与对话控制面分开两条连接。

## 1. Agents Anywhere 与 AAP

- [Agents Anywhere](https://github.com/anywhere-labs/Agents-Anywhere) 是开源跨设备 Agent 工作台（桌面/手机/平板/Web），统一驱动 Claude Code、Codex、DSH 等 19 款 Agent；核心是自研的 **AAP** 协议，并内置 ACP v1/v2 桥接。
- v3 架构分三层：**工作设备端执行**（connector-v3，持有 Agent/仓库/终端）、**控制面**（server-v3，只做账号/OIDC、设备路由、推送）、**流式 Mesh 隧道**（客户端订阅会话）。见 [architecture.md](https://github.com/anywhere-labs/Agents-Anywhere/blob/main/docs/zh-CN/architecture.md)。
- AAP 传输无关：stdio NDJSON / WebSocket / HTTP+SSE / MeshCall（Noise_IK 端到端加密）。**快照 + 增量**模型：`sessions.watch` 首帧给全量快照，之后 `turn_upsert` / `item_upsert` 按 id 覆盖；能力由服务端声明（CapabilityState/Selections/Commands）。规范与一致性测试见 [anywhere-agent-protocol](https://github.com/anywhere-labs/anywhere-agent-protocol)、[dsh-agent-bridge](https://github.com/anywhere-labs/dsh-agent-bridge)。
- 官方 Android 客户端（Kotlin/Compose，Android 8.0+）没有 Wear OS 端；可参考其 Android 层与 AAP 规范，或直接部署 server-v3 + connector-v3 当后端。见 [android/README.md](https://github.com/anywhere-labs/Agents-Anywhere/blob/main/android/README.md)、[mobile-bridge.md](https://github.com/anywhere-labs/Agents-Anywhere/blob/main/docs/v3/mobile-bridge.md)。

## 2. ACP（Agent Client Protocol）

- JSON-RPC 2.0；v1 已稳定，v2 于 2026-07-20 Draft、2026-11-20 Preview（[公告](https://agentclientprotocol.com/announcements/acp-v2-preview)）。
- v1 主要方法：`initialize`、`authenticate`、`session/new|load|resume`、`session/prompt`、`session/update`（流式分片/工具调用/计划/用量）、反向 `session/request_permission`、`fs/*`、`terminal/*`（[v1 概览](https://agentclientprotocol.com/protocol/v1/overview)）。
- v2 把 prompt 改成“插入即确认”：`session/prompt` 返回 `messageId` 不阻塞；统一流式/非流式 update；认证挪到 `auth/` 命名空间（[迁移指南](https://agentclientprotocol.com/protocol/v2/migration)）。
- 规范只定义 stdio 传输；Streamable HTTP / WebSocket 传输的 RFD 在 2026-04-22 进入 Draft（`/acp` 端点，POST + SSE/WS 升级），Python SDK 已有实现（[RFD](https://agentclientprotocol.com/rfds/streamable-http-websocket-transport)）。Kotlin 官方 SDK 是 KMP、协程、client/agent 双端，发在 Maven Central（[kotlin-sdk](https://github.com/agentclientprotocol/kotlin-sdk)）。

## 3. 现有手表端产物（可借鉴）

| 项目 | 形态 | 可借鉴点 |
|---|---|---|
| [BotBus](https://botbus.io/) / [botbus-protocol](https://github.com/botbus-io/botbus-protocol) | 电脑端 + iPhone/Apple Watch/Android 手机 | 审批/继续/新建任务、四类通知、公开同步协议与 fixtures；无 Wear OS 端 |
| [Agent Overwatch](https://github.com/jacoblee93/agent-overwatch) | Apple Watch 监管 Claude Code/Codex/ACP | “agent ring”运行任务、语音建 thread、通知里审批 PR；本机 bridge + APNs |
| dsh-watch（[cyuni1996](https://github.com/cyuni1996/dsh-watch) / [XZPRX](https://github.com/XZPRX/dsh-watch) / [DING-HAO-RAN](https://github.com/DING-HAO-RAN/dsh-watch)） | Android 手表连 DSH | 手表 → HTTP/JSON 中继 → DSH（DSH API 只认自签 cookie）；圆屏/方屏、会话/工具调用/审批/语音输入 |
| dsh-remote / [wear-agent](https://github.com/ImWuMie/wear-agent) | Kotlin Android 远程客户端 / Wear OS 聊天 | 会话、审批、通知；Wear Compose 圆屏、SSE 流式、折叠 thinking、Markdown |

**竞品共性**：手表只做“看状态 + 审批 + 语音续聊”；不搬完整 IDE；通知和 Tile 是入口；复杂配置回手机。

## 4. 手表端功能面与 Wear OS 约束

- 核心：会话列表（运行中/待审批/错误/未读）、消息流（工具调用可折叠）、审批（允许/拒绝/总是允许 + 工具与命令详情）、计划/任务状态、通知、语音输入、快捷回复、项目/模型切换。
- Wear OS 设计原则（[principles](https://developer.android.com/training/wearables/principles)、[Tile best practices](https://developer.android.com/design/ui/wear/guides/surfaces/tiles/bestpractices)、[rotary input](https://developer.android.com/training/wearables/compose/rotary-input)）：
  - 交互只有几秒 → 只做关键任务；首屏就是“需要你处理”的待办；
  - Tile 一件事 + 至少一个可交互元素；Complication 放一条可瞥见信息；
  - 通知承载高价值事件，带 action 直达审批；旋钮滚动/确认；
  - 小屏不放大段文本；长内容和设置放手机端。
- 后台限制：Wear OS 7（Android 17）收紧后台音频与音频焦点；后台做音频交互必须前台服务，且不能从后台随意启动 FGS；麦克风等 while-in-use 权限更严（[Wear OS 7 changes](https://developer.android.com/training/wearables/versions/7/changes)）。详见 02 文档。

## 5. 建议的自建服务器架构

```
手表 App ──WSS/JSON── 自建网关（鉴权、会话状态、事件总线、推送）
   │                         │
   │                    connector / Agent（工作端）
   └──WSS/binary── 语音服务（VAD→ASR→LLM→TTS，流式 Opus/PCM）
```

- **控制面**：WSS 长连接推 JSON 事件；服务端保存快照 + 增量序号，重连补齐；消息带 `client_msg_id` 幂等；审批带 `request_id`/过期/防重放；手机、手表、Web 共享同一会话。
- **语音面**：单独 WebSocket（二进制 Opus/PCM 16k-24k）+ JSON 事件；或 WebRTC（LiveKit Agents 提供 Android SDK、turn detection、barge-in）。链路：VAD→STT→LLM→TTS 分句流式下发；打断时取消合成、丢过期帧；含心跳/重连/Wi-Fi↔蜂窝切换。见 [LiveKit Android](https://docs.livekit.io/transport/sdk-platforms/android/)、[Turns](https://docs.livekit.io/agents/logic/turns/)。
- **鉴权**：配对码绑定设备 → 短期 JWT + refresh token；WSS/TLS；设备可吊销；LLM/TTS 密钥只放服务端；可选 mTLS/Tailscale；推送用 FCM（蓝牙手表可经手机转发）。
- **语音唤醒**：第三方 App 难长期驻留监听 → 本地 KWS（sherpa-onnx/openWakeWord）只在用户主动开启后跑；或长按/抬腕/通知入口触发，配前台服务。

## 6. 可复用组件清单

- 后端与协议：Agents Anywhere（server-v3/connector-v3）、anywhere-agent-protocol（规范/适配器/一致性测试）、ACP kotlin-sdk、botbus-protocol。
- 实时语音：LiveKit Agents + Android SDK。
- 手表 UI：wear-agent（Wear Compose 聊天 UI）、dsh-watch（中继/鉴权参考）、dsh-remote（Kotlin 远程会话/审批/通知）。
