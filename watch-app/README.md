# WatchAgent（最小 Wear OS 工程）

> 目的：先把「构建 → adb install → 在 SM-L310 上启动」链路打通；功能会逐步扩展到 Agent 控制面 / 表盘 / 语音。

## 当前版本矩阵（2026-12-25）

| 组件 | 版本 | 说明 |
|---|---|---|
| Gradle | 8.8（本机 `D:/MC/GitHub/gradle-8.8`） | 本机已有；Gradle 9.9.4 下载太慢（~65 KB/s），暂不升级 |
| AGP | 8.6.1 | 与 Gradle 8.8 匹配；**注意** AGP 9.x 的 Gradle 9.9.4 尚未下载 |
| Kotlin / Compose 插件 | 2.0.21 | 与 Wear Compose 1.4.0 匹配；后续计划迁到 2.5.0 / 1.7.2（见 docs/02） |
| Compose BOM | 2024.12.01 | — |
| Wear Compose | 1.4.0（foundation / material） | 后续计划迁到 material3 1.7.2 |
| activity-compose | 1.9.3 | — |
| compileSdk / targetSdk / minSdk | 35 / 35 / 34 | 本机已装 platforms;android-35 + build-tools;35.0.0；设备实际 SDK 36 |
| JDK | 17（`C:/Program Files/Java/jdk-17`） | 不要用系统默认 Java 25 |

> 为什么不用 docs/02 的 AGP 9.5.3 / Gradle 9.9.4 / Kotlin 2.5.0 / Wear Compose 1.7.2：Gradle 9.9.4 下载速度只有约 65 KB/s，预计 30+ 分钟；先用现有工具链打通流程，等下载条件改善后再升级（升级时去掉 `org.jetbrains.kotlin.android`，改用 AGP 9 内置 Kotlin，并重新验证）。

## 构建

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
export JAVA_HOME="C:/Program Files/Java/jdk-17"
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

### 中文路径问题

仓库在 `E:\肥鱼不乐园\...`（非 ASCII 路径），AGP 默认拒绝；`gradle.properties` 里已加：

```properties
android.overridePathCheck=true
```

实测可以正常完成构建；若之后 aapt2/资源编译遇到编码问题，可把工程复制/链接到纯 ASCII 路径构建。

## 安装与启动

手表必须已开启无线调试并连上同一网络（`adb pair` 只需一次）：

```bash
ADB="E:/Android/Sdk/platform-tools/adb.exe"
"$ADB" connect <手表IP>:<无线调试端口>
"$ADB" -s <手表IP>:<无线调试端口> install -r app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s <手表IP>:<无线调试端口> shell am start -n com.scarlet.watchagent/.MainActivity
```

> 不要用 `C:\Windows\System32\adb.exe`（1.0.26，不支持 `adb pair`）。无线调试端口在息屏/重启/开关后会变化；当前我们通过 `android.overridePathCheck` + 保持屏幕常亮（`svc power stayon true` + `settings put system screen_off_timeout 1800000`）来维持连接。

## 控制面（2026-12-25 实现）

- 源码：`network/AgentProtocol.kt`（JSON 协议解析/构造）、`network/AgentClient.kt`（OkHttp WebSocket、hello/snapshot/delta、审批回传、心跳 15s、1/2/4/8/15s 退避重连）、`network/AgentStore.kt`（Compose 状态存储，`applySnapshot` 为权威快照）。
- 主页顶部连接状态条可点开「网关连接」设置页：两个预设端点（`ws://127.0.0.1:8765/ws/agent` 经 ADB reverse；`ws://192.168.137.1:8765/ws/agent` PC 热点）、重新连接、断开。
- 本地 Mock 网关：`../tools/mock-gateway/server.py`（纯 Python 标准库，RFC6455；`hello` 后发 `snapshot`，4s 后 `session.delta`、8s 后 `approval.requested`，`approval.respond` 后广播 `approval.resolved` + `session.delta`）。
- 联调流程：启动 mock 网关 → `adb -s <手表IP>:<端口> reverse tcp:8765 tcp:8765`（需保持 adb server 存活）→ 安装启动 App → 默认端点自动连接。真机已实测快照、delta、审批回传、断线重连与设置页，详见 `../docs/18-control-plane-ws-client.md`。
- 第二轮（2026-12-25）新增：快照携带 `messages`；`message.upsert` 增量；客户端 `session.prompt`；会话详情改读 `AgentStore.messagesFor()`；新增「继续」「总结进展」快速指令（连接时可用，本地先乐观回显）。真机已验证：打开会话显示服务端消息「网关快照：会话消息已同步（Mock 网关）」，点「继续」后服务器日志收到 `session.prompt` 并返回自动回复，界面显示用户气泡与助手气泡。
- 已知限制：无消息分页/编辑/删除，Mock 回复只是流程占位；端点只能从两个预设切换（已持久化到 SharedPreferences，App 重启保留）；`ws://` 明文仅开发用；尚无认证/`client_msg_id` 去重。

> 注意：`adb reverse` 依赖 adb server 存活；本机调试时用后台常驻进程保持。不要在其他命令末尾执行 `adb kill-server`，否则反向隧道会断。

## 语音 MVP（2026-12-25 实现）

- 源码：`voice/VoiceController.kt`（OkHttp WebSocket `/ws/voice` + AudioRecord 16 kHz PCM16 采集 + AudioTrack 播放）、`ui/AgentApp.kt` 语音面板与权限申请、`AndroidManifest.xml` 新增 `RECORD_AUDIO`。
- 使用：会话详情滚到底部 → 点「点按说话（PCM16 16 kHz）」→ 再次点按停止；录制期间每 100 ms 发送 3200 字节二进制帧；网关返回文本（ASR/TTS）与回显 PCM。
- Mock 网关 `../tools/mock-gateway/server.py` 已支持 `/ws/voice`（同一 8765 端口）：`voice.start` → 二进制 PCM → `voice.end` → `voice.transcript`/`voice.reply`/二进制回显/`voice.done`。
- 真机验证：14.7 秒 / 470400 字节录音与回显、UI 显示「ASR：(Mock) 收到 14.7 秒音频」「TTS：(Mock TTS) 回传 470400 字节 PCM16」并回到待机；第二次 26.6 秒 / 851200 字节通过；细节见 [docs/20](../docs/20-voice-mvp-pcm.md)。
- 注意：需授予 `RECORD_AUDIO`（调试可 `adb shell pm grant com.scarlet.watchagent android.permission.RECORD_AUDIO`）；当前 PCM16 256 kbps、半双工、无 Opus/AEC、无前台服务。
- 第 5 轮升级：交互改为**按住说话**（`detectTapGestures onPress` → `voice.start()`，`awaitRelease` → `voice.stop()`；CONNECTING 阶段松开会取消连接）；服务器默认 `--voice-mode tts`，由 `voice_pipeline.py` 用 Windows SAPI 中文语音合成回复并回传 PCM16（未配 Vosk 模型时 ASR 返回占位文本，回复文本为占位生成）。服务器自测通过，**手表真机复测未完成**（无线调试端口关闭/需重新打开），详见 [docs/21](../docs/21-voice-hold-to-talk-and-tts-pipeline.md)。当前设备上仍为上一版安装包。
- 第 6 轮补充：`voice.start` 现在携带 `session_id`；服务器在语音完成后把转写（用户）与回复（助手）作为 `message.upsert` 广播到控制面并更新 session，使语音交换进入聊天记录。服务器已启用 Vosk 中文小模型（ASCII 路径 `C:/Users/63526/voice-models/vosk-model-small-cn-0.22`）并通过 4.9s 合成语音自测（识别有小错字、TTS 回传播放音频约 9.91s）；LLM 仍是占位回复。

## Agent Pulse 表盘（2026-12-25 实现）

- 独立模块 `watchface/`（`com.scarlet.watchagent.watchface`）：WFF 格式版本 2，`hasCode=false`；数字时钟 + 2 个 `SHORT_TEXT EMPTY` 复杂功能槽（slotId 1 = Agent 状态，slotId 2 = 待审批数）；预览图 `watchface/src/main/res/drawable/preview.png`。
- 构建：`gradle :watchface:assembleDebug` → `watchface/build/outputs/apk/debug/watchface-debug.apk`。
- 复杂功能数据源在 App 内：`complications/AgentComplications.kt` 的 `AgentStatusComplicationService` / `AgentPendingComplicationService`；`network/AgentRuntime.kt` 为进程级共享 runtime（退出 UI 后连接仍存活），summary 变化时用 `ComplicationDataSourceUpdateRequester` 请求刷新。
- 安装表盘 APK 与 App 后，可用 `DEBUG_SURFACE` 设为当前表盘并绑定槽位（命令见 [docs/19](../docs/19-agent-pulse-watchface-and-complications.md)）。注意 `--ei slot` 用 11 + 槽位序号（本项目第 1 个槽=11、第 2 个=12），不是 WFF 的 `slotId`。
- 真机结果：表盘显示「待审批 / 3 项待批」（`../docs/data/screenshot-agent-pulse-face-20261225.png`）；审批后 App 内已变 2 待审批，但表盘立即刷新受系统 `ComplicationDataRateLimitedEvaluator` 限流，待后续验证优化。

## 当前界面（2026-12-25）

入口 `com.scarlet.watchagent/.MainActivity` 渲染 `ui/AgentApp.kt`（已接入控制面 WebSocket + AgentStore；启动时先用本地 `MockData` 兜底，连接成功后由网关 `snapshot` 替换）：

- **主页**：4 个 Mock 会话（状态 + 摘要 + 工作区 + 时间）+ 待审批横幅；顶部 `TimeText`、`ScalingLazyList` 滚动。
- **会话详情**：消息气泡（用户/Agent/系统）、状态、待审批入口，底部“语音输入（即将接入）”。
- **审批中心 → 审批详情**：显示 tool / summary / detail，「允许一次 / 拒绝」；决定后返回所属会话并更新状态与预览。**真机实测**：点击待审批横幅 → 打开第一条审批 → 点「允许一次」→ 返回会话页，状态由「待审批」变为「运行中」，无崩溃。
- 早先的最小 Hello 页面截图：`../docs/data/screenshot-hello-20261225.png`；新 UI 截图：`../docs/data/screenshot-home-20261225.png`、`screenshot-approvals-20261225.png`、`screenshot-approval-detail-20261225.png`、`screenshot-session-detail-20261225.png`。
- 源码：`model/AgentModels.kt`、`data/MockData.kt`、`ui/AgentApp.kt`。
- 已知：`com.google.android.wearable.assistant` 第一次重启后曾被系统自动重新启用（已重新冻结；若再复发应改用 `pm uninstall --user 0`）。

## 下一步

1. ~~接入控制面 WebSocket：`AgentClient` + `AgentStateStore`（先本地 mock server）~~ ✅ 2026-12-25 已完成并真机联调；~~消息同步 + 快速指令~~ ✅ 第二轮已完成并真机验证（见上）。下一步：消息分页/ack 与失败重试、端点持久化/自定义、认证/配对码、对接真实网关（DSH relay/AAP 适配）。
2. 升级工具链到 docs/02 推荐版本（Gradle 9.9.4 下载完成后）。
3. ~~做 WFF 表盘原型 + `ComplicationDataSourceService`（Agent 状态 / 待审批数）~~ ✅ 基础版已上表验证（见上）；下一步：验证表盘动态刷新延迟/点击槽位打开 App、AOD/视觉优化、WFF validator 校验。
4. ~~语音：`AudioRecord` 16k + WSS（先半双工）~~ ✅ PCM16 回显版已真机验证（见上）；下一步接真实 ASR/LLM/TTS、Opus 编码、AEC/打断、语音结果写入会话。
5. 性能优化与真机耗电回归。
