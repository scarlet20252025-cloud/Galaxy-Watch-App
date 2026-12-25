# 实施路线图与验收项

> 原则：先用最小代价把“手表 → 服务器 → 手表”跑通，再加常驻唤醒词；每一阶段都有可验证的验收标准。

## 里程碑

### M0 开发环境（现在）
- 安装/确认 Android Studio（或命令行 Gradle 工具链）、Wear OS SDK（API 35/36）。
- 本机已有：JDK 17/21、`E:\Android\Sdk`（android-35、build-tools 35.0.0）、SDK adb 37.0.3；**没有 Android Studio**。
- 建一个空 Compose for Wear OS 工程，`assembleDebug` 通过。
- 验收：`app-debug.apk` 产出；`adb install` 能装到模拟器（如可用）。
- **2026-12-25 进度**：已完成最小工程 `watch-app/`（Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21 / Wear Compose 1.4.0 / compileSdk 35）；`assembleDebug` 通过，`adb install` 到 SM-L310 成功，`MainActivity` 已显示（见 [watch-app/README.md](../watch-app/README.md)）。工具链升级到 AGP 9.5.3/Gradle 9.9.4 待下载条件改善。

### M1 手表到手与 ADB
- 完成 [01 文档](01-galaxy-watch-7-adb.md) 第 5 节验收清单。
- 执行 [06 文档](06-debloat-and-battery.md) 的精简与省电策略（分批执行、留 restore 记录、先测基线）。
- 记录系统版本、API level、电池健康。
- 验收：`adb pair`/`adb connect` 成功；装一个最小 APK 并启动；Wi-Fi 2.4/5GHz 与手机热点都能连。

### M2 控制面 UI（假数据）
- Wear Compose：待办/会话列表 → 会话详情（消息流 + 工具调用折叠）→ 审批页（允许/拒绝/总是允许）。
- 接一个本地 mock server（WebSocket 快照 + 增量事件）。
- 验收：圆屏/方屏正常；旋钮滚动；断线重连后状态补齐；审批可回传。
- **2026-12-25 进度**：Mock UI 壳已完成并上表验证（主页/会话详情/审批中心/审批详情，点击“允许一次”后会话状态更新为运行中）；尚未接 WebSocket，待做；数据来自 `MockData`。

### M3 语音 MVP（按住说话）
- 按住麦克风按钮（或长按实体键）开始录音：`AudioRecord` 16kHz 单声道 PCM →（可选 Opus 编码）→ WSS 到自建语音服务 → 流式 ASR/LLM/TTS → 手表播放。
- 半双工即可；先不做回声消除。
- 验收：端到端对话可用；测量唤醒→首字延迟、录音体积、耗电。

### M4 离线唤醒词
- 端侧 KWS（sherpa-onnx 等）跑在前台服务里，Ongoing Activity 常驻；用户主动开启才启动。
- 验收：唤醒率/误唤醒可接受；常驻 8 小时耗电可量化；锁屏/熄屏后仍能触发（如果系统允许）。

### M5 Agent 协议接入
- 选型：AAP over WS（接 Agents Anywhere 后端）或 ACP（远程传输 RFD / LiveKit 等）；**保留自建轻量协议兼容层**。
- 会话快照/增量、审批 `request_id`、`client_msg_id` 幂等、重连补齐；手机/手表/Web 共享会话。
- 验收：跑真实 Agent 会话（审批/继续/结果）不断线；断网恢复后状态一致。

### M6 打磨
- Tile/Complication/通知入口；快捷回复；错误提示；电量优化；Wi-Fi/蓝牙切换恢复。
- 验收：日常佩戴一周，记录续航、崩溃、断线次数。

## 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 常驻 KWS 被系统杀 / 耗电过高 | 唤醒不可靠 | 只在用户开启时前台服务；校准唤醒阈值；测 8h 耗电；必要时由手机/服务器兜底 |
| Wear OS 7 后台音频限制（Android 17） | 后台无法启动麦克风 FGS | 入口由用户点击/通知/长按触发；FGS 启动时界面可见 |
| 蓝牙共享网络延迟高/抖动 | 实时语音断续 | 主链路 Wi-Fi/手机热点；蓝牙只作备用；WebSocket 心跳与重连 |
| 蓝牙耳机/扬声器 AEC 问题 | 打断/全双工难 | 先做半双工；需要全双工再上 AEC 或耳机 |
| 国行无 GMS | Play/Wear 服务不可用 | 不依赖 GMS；自研网络与服务 |
| 二手电池老化/更新后续航差 | 一天一充甚至更短 | 到手实测；限制常驻后台；必要时省电模式 |
| 无 root / 系统限制 | 不能深度定制 | 先按官方 API；仅必要时评估 root（XDA 有 GW7 先例） |

## 待决策（等调研/到手后定）

- [ ] 语音唤醒引擎：sherpa-onnx 还是其他（见 03 文档）
- [ ] 控制面协议：直接复用 AAP/Agents Anywhere 后端，还是自建轻量协议 + AAP 适配器
- [ ] 实时语音：WebSocket + Opus 还是 WebRTC（LiveKit）
- [ ] 是否做手机 companion App（设置、长内容、推送转发）
- [ ] 手表的实际系统版本（Wear OS 6 还是 7）会影响后台/音频 API 行为
