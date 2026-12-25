# 全链路性能优化一轮（2026-12-26 03:47–03:52）

目标：按用户要求做一轮“整个 Agent 系统 + 手表其它”的性能优化，保持功能不变、不引入常驻动画，优先降低空闲耗电、网络唤醒与高频重组。

## 1. 手表端（WatchAgent APK）

| 优化 | 之前 | 之后 | 原因 |
|---|---|---|---|
| 应用层 ping（用于 RTT 诊断） | 每 5s 首包，之后每 15s 一次 | 首包 10s，之后每 60s | 与协议层 WebSocket ping 重复；60s 足够 RTT 展示，减少射频唤醒 |
| OkHttp 协议层 pingInterval | 15s | 30s | 保持 NAT/反向隧道活性，同时减半心跳 |
| 状态摘要 / 通知回调 | 每次消息增量都触发 `onSummaryChanged` 与 `onNotificationSummary` | 仅在摘要文本/待审批数/运行数/连接状态变化时触发 | 流式回复时每条消息都会更新 store，避免手表表盘复杂功能和通知反复刷新 |
| 前台通知更新 | 每次回调都 post 一个 runnable | 600ms 尾部去抖合并为一个 runnable | 一批 snapshot/delta 只产生一次通知更新 |
| 语音上下文 JSON（session/models/screen/battery） | 每次 sessions/approvals 变化都在 Compose LaunchedEffect 里重建 | **改为懒构建**：AgentApp 用 `SideEffect` 只登记 `VoiceRuntime.watchContextProvider`，仅在语音启动/主动提示时构建 | 避免流式消息/会话列表更新时在主线程反复分配 JSONArray 与查询电池 |

确认项：
- `WakeWordService` 未启用（KWS 默认关闭、`wakeword_enabled=false`）；只有 `AgentConnectionService` 一个 FGS。
- `DeepSeaBackground` 与各图标都是静态 Canvas 绘制，无 `rememberInfiniteTransition`/`infiniteRepeatable`/while 动画；代码里唯一的 10s 延时是主动提示横幅自动消失（非持续动画）。
- 手表显示设置保持 15s 息屏、`stay_on_while_plugged_in=0`；默认 TTS 已恢复 `com.samsung.SMT`，本地合成引擎 APK 未启用。
- 系统动画缩放三项（window/transition/animator）从 1.0x 调到 **0.5x**，减少列表/页面切换的过渡耗时；不影响功能（已写入设备全局设置）。

实测（同一 APK 冷启动，先 force-stop，再 `am start -W`；设备处于无线充电、Dozing）：

| 指标 | 优化前（03:46 采样） | 优化后（03:49 采样） |
|---|---|---|
| 进程 PSS | 81,133 KB | 72,566 KB |
| 进程 RSS | 143,144 KB | 122,828 KB |
| CPU | 1.5% | 1.5% |
| 冷启动 WaitTime | 未测 | **3,029 ms**（懒构建复测 3,023 ms） |
| FGS | AgentConnectionService foregroundId=1001 | 同 |

补充复测（04:02，含懒构建上下文改动）：冷启动 3,023 ms，PSS 78,063 KB / RSS 138,024 KB，采样时 CPU 0%；PSS 随进程预热与采样时点有波动（72.6–78 MB），稳定结论只以“冷启动 3.0s、无持续动画、无 KWS、单一 FGS”为准。

限制：两次 PSS 都是刚启动/运行一段时间后的单次采样，不是长时间稳态对比；手表当时在**无线充电**（level 31%、status=2），无法做可靠的熄屏放电 mAh 测试；`am start -W` 的 WaitTime 只反映 Activity 启动返回，不等同于首帧渲染时间。

## 2. PC 侧网关 / DSH 桥接

| 优化 | 之前 | 之后 | 原因 |
|---|---|---|---|
| SSE 事件模式下的兜底轮询 | 10s（与事件推送同时跑） | 60s | DSH 桥每次刷新要拉 sessions/approvals + 前 8 个会话的详情，空闲 10s 一次纯属浪费；事件到达会立即唤醒 |
| SSE 事件突发合并 | 每个 DSH 事件都 `wake.set` 触发一次刷新 | 事件线程每次唤醒后 `sleep(0.6)` 合并突发 | 流式回复期间 token/工具事件很多；0.6s 一次刷新足够 |
| 日志 | 事件模式仍打印 “fallback poll every 10.0s” | 打印实际 `fallback poll every 60.0s` | 避免误判 |
| 网关重启 | `--dsh-poll-seconds 10 --dsh-events` | 同参数，已重启加载新代码；日志确认 `events connected`、`fallback poll every 60.0s`、手表重连 hello 正常 | — |

未改但已存在的省电/性能基础：
- 控制面采用 AAP 风格快照 + 增量：只有当前订阅会话的消息才推 `message.upsert`；
- 会话列表/审批全局广播，消息不重复全量广播；
- 语音 ASR/LLM/TTS 在远端 10.13.24.1，手表不做本地 TTS/ASR；KWS 默认关闭；
- `AgentConnectionService` 只有一条常驻控制面 WebSocket；`MainActivity` 中 `voice` 初始化不再加载手表 TTS 模型。

## 3. 测试与回归

- `:app:assembleDebug`：BUILD SUCCESSFUL in 37s（JDK 17 / Gradle 8.8）。
- 安装到 `192.168.137.184:38419`：Success。
- 冷启动后网关日志：`hello from watchagent last_seq 0`、`recv: watch.session`、`watch.session -> session-ca7f9427-...`，控制面连接正常。
- 网关单测（此前 32 项）未受本次 Python 改动影响：改动只在 `dsh_bridge.run/_event_stream_loop`，未改协议结构；重跑命令：
  `python -m unittest test_incremental_sync test_voice_actions test_dsh_voice test_voice_pipeline`。

## 4. 未完成 / 下一步

- 需要拔掉无线充电后做 1 小时以上熄屏待机采样，对比优化前后 mAh/min 与 CPU；当前充电状态不能下结论。
- 可进一步压缩 DSH 快照：8 个会话 × 最多 40 条消息 + 长文本，重连时仍可能传输数百 KB；可考虑仅首页会话摘要、进入会话再拉 history，或在服务端截断超长消息。
- ~~手表 `watchContext` 仍会在 sessions/approvals 变化时重建 JSON~~ → 已改为懒构建（见上表）；后续可继续减少 Compose 重组的 `watchContextProvider` 赋值与电池查询。
- 前端 Compose 重组未做 Layout Inspector/Baseline Profile 采样；`am start -W` 3.0s 对智能手表属可接受但可继续用 baseline profile 优化首帧。
