# Agent 通信能力设计：表盘 / 手表与 Agent 的通道、协议与能力清单（2026-12-24）

> 目标：把「Agent（在电脑或服务器上）— 手表 App — 表盘/通知/Tile/语音」之间的通信能力定清楚：**哪些通道能用、能给 Agent 用户展示什么、能回传什么动作、协议怎么设计、哪些不能做**。
> 相关：[04 协议调研](04-agent-protocol.md)、[03 语音链路](03-voice-pipeline.md)、[11 DSH Watch 项目](11-github-dsh-watch-projects.md)、[12 更多语音 Agent 项目](12-more-wear-voice-agent-projects.md)、[14 表盘与 WFF](14-watchface-resources-and-design.md)。

## 1. 总体层次

```
┌──────────────┐   复杂功能数据源     ┌─────────────────────────────┐     WSS/JSON 控制面     ┌──────────────┐
│  WFF 表盘     │ ◀─────────────── │ 手表 App（Wear OS）           │ ◀──────────────────▶ │ 自建网关       │
│ (Complication│   (系统按需请求)    │ AgentClient / AgentStateStore │                        │ (鉴权/裁剪/    │
│  Slot)       │ ──PendingIntent──▶│ ComplicationDataSourceSupplier │                         │  事件分发)     │
└──────────────┘                  │ Tile / 通知 / OngoingActivity │     WSS/binary 语音面     └──────┬───────┘
                                  │ VoiceClient（独立连接）        │ ◀──────────────────▶ │ Agent 后端     │
                                  └─────────────────────────────┘                        │ DSH/AAP/ACP/  │
                                                                                           │ Hermes/OpenClaw│
                                                                                           └──────────────┘
```

- **表盘**只读本地缓存，不直接连 Agent/服务器；表盘点击只负责“打开 App”。
- **手表 App** 是和网关通信的主体：接收快照+增量、维护本地缓存、驱动表盘复杂功能/Tile/通知/语音。
- **网关**做鉴权、裁剪、配对、事件分发；**Agent 后端**（DSH、Agents Anywhere/AAP、ACP、Hermes、OpenClaw 等）只和网关对接。
- 手机伴侣可选：只用于首次配置/配对、Data Layer 传凭据或转发通知；不是必需，不承担音频。

## 2. 可用通道对比

| 通道 | 用什么 | 能做什么 | 限制/注意 |
|---|---|---|---|
| **手表直连自建网关**（推荐） | WSS/HTTPS（OkHttp），控制面 JSON + 语音面 binary | 会话快照/增量、审批、状态、语音流式 | 需要网络；Wi-Fi 优先（蓝牙连着手机时流量默认经手机代理）；要处理重连/心跳/Doze |
| **Wear OS Data Layer** | `MessageClient`、`DataClient`、`CapabilityClient` | 表↔手机小消息、同步设置/令牌、发现手机端能力 | 不适合音频/大文件；依赖手机端 App；蓝牙代理延迟；手机后台受限 |
| **FCM / 推送** | Google Play 服务 | 离线唤醒 App、推送审批通知 | 依赖 GMS/Google 账号（外版 GW7 有；国行没有）；不保证实时；只能做通知，不做流式语音 |
| **通知 / OngoingActivity** | Notification + action + `OngoingActivity` | 审批卡片（Allow once/Deny）、运行中任务的常驻入口 | 权限与渠道要配置；审批动作要防重放/过期；不要提供“Always on watch” |
| **Tile** | `TileService` | “待审批 N / 运行中 M”的轻入口 | 只做入口，不做复杂交互；更新频率有限 |
| **表盘复杂功能** | `ComplicationDataSourceService`（`SuspendingComplicationDataSourceService`） | 状态、待批数、进度、图标 | 系统按需请求/节流；只给原始数据，表盘负责渲染；无网络/无任意代码 |
| **语音通道** | 独立 WSS binary（Opus/PCM） | 按住说话→服务器 ASR/LLM/TTS→回播；打断 | 不能走 Data Layer；麦克风 FGS 只能前台启动；AEC 不一定可用（见 03） |

官方参考：
- Wear OS 网络：[Wear OS 网络通信](https://developer.android.com/training/wearables/data/network-communication)；主动请求 Wi-Fi：[Horologist Network Awareness](https://google.github.io/horologist/network-awareness/)。
- Data Layer：[Data Layer API](https://developer.android.com/training/wearables/data-layer)。
- 复杂功能数据源：[Complications](https://developer.android.com/training/wearables/complications)、[Exposing data](https://developer.android.com/training/wearables/complications/exposing-data)（依赖 `androidx.wear.watchface:watchface-complications-data-source-ktx:1.3.0`）。
- 通知/前台服务/麦克风限制见 [02 文档](02-wear-os-dev.md)。

## 3. Agent 能力清单（给表盘/手表暴露什么）

| 能力 | 数据示例 | 最适合的呈现面 | 到达表盘的方式 | 更新/限制 |
|---|---|---|---|---|
| Agent 当前状态 | `idle / working / waiting_approval / offline / error` | **表盘状态槽 + App** | `SHORT_TEXT`/`MONOCHROMATIC_IMAGE` | 变化时更新；离线显示 offline/`EMPTY` |
| 待审批数量 | `3`（+ 可选“1 个新”） | **表盘待批槽 + Tile + 通知** | `SHORT_TEXT` | 审批新增/解决时更新；0 显示“—” |
| 待审批摘要 | 工具名/命令摘要/请求时间 | **通知 + App**（表盘最多一行短文本） | 通知不经过表盘；表盘只显示数量 | 审批必须带 `request_id`、过期时间；表盘只做入口 |
| 运行中会话数 | `2` | 表盘副槽/App/Tile | `SHORT_TEXT` | 低频更新 |
| 当前任务进度 | `current/target` | App；可选表盘 `RANGED_VALUE`/`GOAL_PROGRESS` | 复杂功能 `RANGED_VALUE`/`GOAL_PROGRESS` | 系统节流，非实时 |
| 最近一条回复 | 短文本摘要（≤ 8–10 字） | App/通知；表盘不建议放 | `SHORT_TEXT`（可用但隐私风险） | 注意锁屏/旁人可见 |
| 语音状态 | `listening / thinking / speaking` | **App**（波形）；表盘只放静态图标 | `MONOCHROMATIC_IMAGE` | WFF 不能画实时波形/连续动画 |
| 手表 → Agent：发送/回复 | 文本或语音转写 | App 输入页 | WSS `session.prompt`/`message` | 需要 `client_msg_id` 幂等 |
| 手表 → Agent：审批 | `approve once` / `deny` | **通知 action 或 App 审批页** | WSS `approval.respond` | **不在表盘直接做**；不带“Always” |
| 手表 → Agent：取消/停止 | 停止当前生成/任务 | App + OngoingActivity 通知 action | WSS `session.cancel`/`task.cancel` | 服务端确认 |
| 手表 → Agent：开始/结束语音 | start/stop | App 语音页 | 独立语音 WSS | FGS 麦克风限制；首版半双工 |
| 打开电脑上的会话 | deep link | App / 通知 | `open_on_desktop` | 可选 |

**原则**：表盘 = 只读、瞥一眼、点开 App；审批/取消/发送等有副作用的动作只在 App/通知里完成（最多允许 “Allow once / Deny”，且必须展示工具/命令详情）。

## 4. 推荐协议：控制面 + 语音面分离

### 4.1 控制面（WSS/JSON）

- 建连后先认证（设备配对码换 token；短期 access + refresh；可吊销）。
- **快照 + 增量**：`session.snapshot`（全量，含 `seq`）→ `*.delta`（`seq` 递增）；断线重连带 `last_seq`，网关补发或重发快照。
- 幂等：客户端消息带 `client_msg_id`；服务端回 `ack`；重试不重复执行。
- 审批：`approval.requested {request_id, tool, summary, args_preview, created_at, expires_at}`；`approval.resolved {request_id, decision}`；服务端保证一次性、防重放。
- 心跳 + 指数退避重连；离线队列只缓存可重放事件（不要无限堆积）。
- 初始信封示例（自己定，也可兼容 AAP 语义）：

```json
{"v":1,"type":"agent.status","seq":42,"ts":1798000000000,"payload":{"state":"waiting_approval","pending_approvals":2,"active_sessions":1}}
{"v":1,"type":"approval.requested","seq":43,"payload":{"request_id":"ap_01J...","tool":"shell","summary":"运行 git push origin main","expires_at":1798000300000}}
{"v":1,"type":"approval.respond","client_msg_id":"m_01J...","payload":{"request_id":"ap_01J...","decision":"allow_once"}}
```

- **可复用的现成协议语义**：
  - **AAP（Agents Anywhere）**：`sessions.watch` 首帧快照 + `turn_upsert`/`item_upsert` 增量、能力声明（CapabilityState/Selections/Commands），传输可为 WebSocket/HTTP+SSE/MeshCall（见 [04 文档](04-agent-protocol.md)）。
  - **ACP**：JSON-RPC；`session/prompt`、`session/update`、`session/request_permission`；v2 的 `session/prompt` 返回 `messageId`，支持 HTTP/WS 传输 RFD（见 [04 文档](04-agent-protocol.md)）。
  - **DSH 手表中继**：`DING-HAO-RAN/dsh-watch` 证明不能直连 DSH `/api`（只认自签 cookie + 响应几百 KB），需要电脑中继裁剪；`XZPRX/dsh-watch` 用 DSH 插件 + SSE + 审批；`cyuni1996/dsh-watch` 用 DSH 插件 + 手表 App + 语音输入；`bitty.cool` 用自建 server + Web Push + 手表审批。详见 [11](11-github-dsh-watch-projects.md)/[12](12-more-wear-voice-agent-projects.md)。
- 建议：**网关内部协议按 AAP 的“快照+增量+能力声明”设计**，对外/对后端做 DSH/Agents Anywhere/Hermes 适配器——不要把手表端绑死某一个 Agent 产品。

### 4.2 语音面（独立 WSS/binary）

- 端点独立（如 `/ws/voice`），WSS + binary 帧；控制事件走 JSON。
- 音频：16 kHz 单声道 PCM16 → Opus 24 kbps / 20 ms；服务端 VAD → 流式 ASR → LLM → 流式 TTS → Opus 回传；首版半双工、点按打断（见 [03 文档](03-voice-pipeline.md)）。
- 帧带 `session_id`/`turn_id`/`seq`；打断时服务端取消合成并丢弃过期帧；客户端忽略旧 `turn_id`。
- 不用 Data Layer / 不用普通 HTTP 大包；不把 LLM/TTS 密钥放手表。

## 5. 表盘联动的数据流

```
Agent 后端（DSH/AAP/...）
   → 网关（鉴权、裁剪、事件）
   → Watch App：AgentClient 收到快照/增量
   → AgentStateStore（Room/DataStore：状态、待批数、任务进度、离线时间）
   → ComplicationDataSourceService（onComplicationRequest 从缓存读）
   → 系统请求时返回 ComplicationData（SHORT_TEXT/…）
   → WFF 表盘显示；点击 → PendingIntent → AgentActivity（待办/审批/语音）
```

- 审批请求同时触发：本地通知（带 Allow once / Deny action，经 `PendingIntent` 发送 `approval.respond` 或打开 App） + Tile/表盘数量更新；**过期或已处理的审批要从表盘/通知里清掉**。
- 离线：表盘显示 `offline`/`EMPTY`；数据源不要自己联网重试；App 重连后更新缓存并请求系统刷新。
- 代理/刷新：系统在复杂功能变活跃或固定间隔请求 `onComplicationRequest()`；不要依赖秒级刷新；表盘设计要能在数据缺失时降级。

## 6. 最小实现与验收

**手表 App 组件**
- `AgentClient`（OkHttp WebSocket；认证、心跳、重连、`last_seq`、`client_msg_id`）
- `AgentStateStore`（Room/DataStore：状态、待审批、会话、任务进度、最后同步时间）
- `AgentComplicationDataSource`（`SuspendingComplicationDataSourceService`，返回 `SHORT_TEXT`、`MONOCHROMATIC_IMAGE`、`RANGED_VALUE`、`GOAL_PROGRESS`，空数据显示 `EMPTY`）
- `AgentTileService`（待批/运行中入口）
- `ApprovalNotifier`（Allow once/Deny 通知、TTL、去重）
- `AgentActivity`（会话列表/详情/审批/语音页）；`VoiceClient`（独立语音 WS + FGS）

**网关接口（最小）**
- `POST /pair`（配对码 → token）、`POST /token/refresh`、`GET /health`
- `WS /ws/agent`（控制面：snapshot/delta/approval/status）
- `WS /ws/voice`（语音面）
- 后端适配器：DSH relay（读本机凭据、裁剪、签名 cookie，不给手表）/ AAP / Hermes 等

**验收清单**
- [ ] 配对 → 建连 → 收到快照；断网/重启 App → 带 `last_seq` 恢复或重发快照
- [ ] Agent 状态/待批数变化时：表盘复杂功能在系统允许的延迟内更新；0 待批/离线/无数据态正确
- [ ] 审批：通知/App 可 Allow once / Deny；表盘只能点开 App；重复 `request_id`/过期请求不生效
- [ ] 点击表盘槽 → 打开对应页面；AOD 下仍符合 15% 像素限制
- [ ] 语音：FGS 麦克风只能在可见页启动；Wi-Fi 下流式往返可用；断开有提示；切后台/熄屏行为符合 02/03 文档
- [ ] 安全：token 可吊销；TLS；手表无 LLM/TTS key；审批显示工具/命令详情；日志不含敏感内容
- [ ] 耗电：24h 连接 + 表盘刷新 + 通知的电池曲线可接受

## 7. 待决策

- [ ] 先接哪个 Agent 后端：DSH（先做 relay 适配）还是 Agents Anywhere（直接用 AAP 语义）/ Hermes/OpenClaw
- [ ] 控制协议：完全复刻 AAP 还是“AAP 风格自研 + 适配器”
- [ ] 是否做手机伴侣（仅配置/配对/转发，不传音频）
- [ ] 是否用 FCM（外版 GW7 可用；自建服务器也可以只走 WSS；先不依赖）
- [ ] 语音服务栈（ASR/LLM/TTS）与 Opus 编码库
- [ ] 表盘 MVP 采用 [14 文档](14-watchface-resources-and-design.md) 的方案 A（Agent Pulse）
