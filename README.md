# Galaxy Watch App

> 在 Galaxy Watch 7（Wear OS）上运行的 **Agent 对话管理 + 语音唤醒实时 AI 语音** 手表端应用。
> LLM / TTS / ASR 部署在自建服务器，手表只负责界面、音频采集/播放与网络流式接入。

## 当前状态（2026-12-25）

- 硬件已到手：**外版 Galaxy Watch 7 44mm 蓝牙版**（Wear OS），已与 **一加 Ace 2V（ColorOS 16 国行）** 配对成功（实测：拔掉 SIM 卡后完成配对，详见 [docs/07](docs/07-phone-pairing.md)）。
- **无线 ADB 已打通**（2026-12-25）：`adb pair` 配对 + `adb connect` 成功。实机读取：`SM-L310`、Android 16 / SDK 36、ABI `armeabi-v7a`（仅 32 位用户空间）、`/data` 22G（可用 21G）、251 个包、构建 `L310XXS2BZF4`、电池健康 100%。详见 [docs/01](docs/01-galaxy-watch-7-adb.md) 第 6 节。
- **最小 Compose for Wear OS 工程已建成并装到手表运行**（`watch-app/`，`com.scarlet.watchagent`）：`assembleDebug` 通过，`adb install` 成功，`MainActivity` 已显示；构建/安装说明见 [watch-app/README.md](watch-app/README.md)。
  - 工程暂用本机可用、可快速下载的保守组合：Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21 / Wear Compose 1.4.0 / compileSdk 35（中文路径需 `android.overridePathCheck=true`）；后续再迁到 [docs/02](docs/02-wear-os-dev.md) 推荐的 AGP 9.5.3 / Kotlin 2.5.0 / Wear Compose 1.7.2。
- **第一轮精简已完成**：冻结 37 个包（Play 商店、Google 助手/Bixby 唤醒、Samsung Global Goals、Google 地图、三星账号/云、遥测、测试工具等），保留语音/TTS、媒体、健康、输入法、连接组件与表盘引擎；记录/恢复命令见 [docs/16](docs/16-debloat-log.md)。
- **UI 壳已上表验证**（2026-12-25）：主页会话列表（4 个 Mock 会话 + 待审批横幅）→ 会话详情（消息流）→ 审批中心 → 审批详情（允许一次 / 拒绝）；实测点击「允许一次」后返回会话页、状态变为「运行中」。截图见 `docs/data/screenshot-home-20261225.png`、`screenshot-approvals-20261225.png`、`screenshot-approval-detail-20261225.png`、`screenshot-session-detail-20261225.png`。
- **控制面 WebSocket 已接上并真机联调通过**（2026-12-25）：`AgentClient`（OkHttp WebSocket）+ `AgentStore` + 网关连接设置页；用本机 Python Mock 网关经 ADB reverse 实测「连接 → 快照 → delta 推送 → 审批回传 → 杀网关显示重连中 → 自动重连并恢复快照」。协议与验证记录见 [docs/18](docs/18-control-plane-ws-client.md)。第二轮又接上了**消息同步 + 快速指令**：快照携带 `messages`、`message.upsert` 增量、客户端 `session.prompt`；真机实测打开会话显示服务端消息，点「继续」后服务器回显用户气泡并返回 Mock 自动回复。会话详情已不再读 `MockData`（仅 `MockData` 作为未连接时的兜底初始数据）。
- **Agent Pulse WFF 表盘 + 复杂功能数据源已上表**（2026-12-25）：独立 `watchface` 模块（hasCode=false、format version 2）构建安装并设为当前表盘；App 内两个 `SuspendingComplicationDataSourceService`（Agent 状态 / 待审批）经 `DEBUG_SURFACE` 绑定到槽位，真机显示「待审批 / 3 项待批」，截图 `docs/data/screenshot-agent-pulse-face-20261225.png`；协议与验证见 [docs/19](docs/19-agent-pulse-watchface-and-complications.md)。已知：审批后表盘待批数由系统 `ComplicationDataRateLimitedEvaluator` 调度，真机实测约 17 秒后从 3 项刷新为 2 项（见 docs/19 第 6 节）。
- **语音 MVP 已打通**（2026-12-25）：会话详情底部「点按说话」→ `AudioRecord` 16 kHz PCM16 → `/ws/voice` WebSocket 二进制流 → Mock 网关回显 → `AudioTrack` 播放；真机实测录音 14.7s / 470400 字节、网关回显、UI 显示 ASR/TTS 文本并回到待机；第二次录音 26.6s / 851200 字节也可用。详见 [docs/20](docs/20-voice-mvp-pcm.md)。当前为 PCM16 半双工 + Mock 回显，真实 ASR/LLM/TTS、Opus、AEC 待后续。
- **语音交互升级为按住说话 + 服务器 SAPI TTS**（2026-12-25 第 5 轮）：`VoiceController` 支持按下开始/松开停止（含 CONNECTING 取消）；网关默认 `--voice-mode tts`，新增 `voice_pipeline.py`（Vosk 可选/未配置则 fallback ASR → 生成回复文本 → Windows SAPI 中文语音合成 → PCM16 回传）。Python 客户端自测 1 秒 PCM 输入得到占位 ASR/TTS 文本与 200552 字节（≈6.27s）合成语音。第 6 轮补上了 **真实 Vosk 中文 ASR**（模型需放 ASCII 路径 `C:/Users/63526/voice-models/vosk-model-small-cn-0.22`，启动加 `--vosk-model`）：用 SAPI 生成 4.9s 中文语音自测，识别为「帮 我 打开 手表 的 设计 看看 还有 多少 天 电量」（有少量错字），回复占位文本，TTS 回传 317146 字节（≈9.91s）；同时控制面收到 2 条 `message.upsert`（用户语音转写 + 助手回复）与 `session.delta`，语音消息已接入会话流。**手表真机复测未做**——手表无线调试端口 44357 仍拒绝连接且 30000–49999 无开放端口（ping 正常），待重新打开无线调试后安装最新 APK 验证。详见 [docs/21](docs/21-voice-hold-to-talk-and-tts-pipeline.md) 第 6 节。第 7 轮补充：`voice_pipeline.make_reply` 增加 OpenAI 兼容 LLM 接口（`--llm-url` / `--llm-model` / `--llm-api-key`，失败回退占位回复），新增 `test_voice_pipeline.py` 5 项单元测试全部通过（本地 Mock LLM HTTP 服务验证）。第 8 轮补充：用本地 Mock LLM HTTP 服务联调 Vosk + LLM + SAPI TTS 全链路成功——2.94 秒输入「帮我看看现在几点了」识别正确，4.49 秒返回回复文本与 7.63 秒 TTS 音频；语音交换通过 `message.upsert` 进入 s2 会话。真机仍等无线调试恢复。
- **Qwen3-TTS 服务器音色已接入并真机跑通**（2026-12-25 第 10 轮）：网关新增 `--tts-backend qwen --coopanion-runtime <便携包路径>`，通过 `coopanion_tts.py` 调用本机 `coopanion-soft-voice` 的 Qwen3-TTS 0.6B 引擎（默认 `soft-child-design-2` 音色），24 kHz WAV 重采样为 16 kHz PCM16 回传；真机按住说话 3.90s → 回复 → `tts=qwen`、`pcm_bytes=138240`（4.32s），UI 显示转写与回复并回到待机。同时修复了滚动导致录音卡住的手势取消问题（`awaitRelease()` 用 `try/finally` 收尾）。详见 [docs/22](docs/22-qwen3-tts-backend.md)。参考 DSHgo 的框架/视觉设计笔记见 [docs/23](docs/23-dshgo-design-study.md)。
- **表盘刷新与语音手势复测完成**（2026-12-25 第 12 轮）：审批后表盘约 17 秒由「3 项待批」刷新为「2 项待批」（系统 `ComplicationDataRateLimitedEvaluator` 调度，非数据源 bug，见 [docs/19](docs/19-agent-pulse-watchface-and-complications.md) 第 6 节）；`VoiceController` 新增 <0.3 秒超短录音丢弃，快速点按/滚动不再产生「Vosk 未识别」垃圾消息，2.5 秒正常按住说话仍可完成 Qwen3-TTS 回复（见 [docs/22](docs/22-qwen3-tts-backend.md) 第 8 节）。
- **海盐蓝 UI 主题落地**（2026-12-25 第 13 轮）：新增 `ui/WatchTheme.kt` 颜色 token；首页/会话/审批/设置统一近黑→深蓝渐变背景、卡片细描边、状态前导圆点、按连接状态着色的连接徽章与琥珀描边待审批横幅；真机首页截图 `docs/data/screenshot-home-seasalt-20261225.png`，说明见 [docs/24](docs/24-ui-seasalt-theme.md)。
- **表盘美化完成**（2026-12-25 第 14 轮）：Agent Pulse WFF v2 升级为「海盐蓝潮汐」——深蓝径向渐变、双细环、青蓝/青绿弧线、`AGENT PULSE` 眉题、112sp 时间与两个胶囊状态槽；装饰层在 AOD 全部隐藏（AOD 仅细体时间）。真机截图 `docs/data/screenshot-agent-pulse-tidal-20261225.png`、预览图 `docs/data/watchface-agent-pulse-tidal-preview-20261225.png`，说明见 [docs/25](docs/25-watchface-tidal-design.md)。复杂功能 `UPDATE_PERIOD_SECONDS` 改为 0（仅事件驱动更新）。
- **前台服务保活已上线**（2026-12-25 第 15 轮）：新增 `AgentConnectionService`（specialUse FGS + 低优先级常驻通知），App 启动时开启；真机确认 `isForeground=true`，按 HOME 后网关连接保持，灭屏 65 秒（Dozing）网关无断开日志。通知权限 `POST_NOTIFICATIONS` 首次启动时请求，FGS 权限已声明，详见 [docs/26](docs/26-foreground-service-keepalive.md)。
- **DSH 真实会话接入 + 手表本地 TTS**（2026-12-25 第 16 轮）：参照 `DING-HAO-RAN/dsh-watch` 的中继架构，`dsh_bridge.py` 将本机 DSH（57823）真实会话通过中继（19390）映射进 WatchAgent 协议；真机首页显示 `8 会话 · 0 待审批` 和真实会话（当前对话/上下文接管会话等）。PC 端 TTS 已停用（`--tts-backend none`）；手表安装 `sherpa-onnx` 离线 TTS 引擎（xiao_ya 中文音色）并设为默认 TTS，App 用 `LocalTts` 在手表本地朗读回复，真机日志确认 `LocalTts: TTS ready engine=com.k2fsa.sherpa.onnx.tts.engine` 与 `speak result=0`。10 分钟灭屏待机基线：消耗 0.852 mAh（0.852mAh/10m7s，约 5.06 mA，417mAh 电池约 1.2%/h，含前台保活连接）。详见 [docs/27](docs/27-dsh-integration-and-local-tts.md)。注：这里的手表本地音色是小雅，不是 coopanion 的 Qwen 音色（Qwen3-TTS 0.6B 无法在手表运行）。
- **语音→真实 DSH 闭环真机跑通**（2026-12-25 17:20）：在隔离测试会话 `session-ff11e8d4-...` 中，手表按住说话→Vosk 转写（测试音频被识别为“放心吧”）→网关 `/api/send` 发给真实 DSH 会话→取回真实助手回复“好的，有需要随时说。”→`voice.reply`→手表本地 sherpa TTS 朗读；测试会话已记录往返消息。详见 docs/28。
- **TTS 自定义音色评估**：`docs/29` 建议先试 32 位预编译中文 TTS Engine（theresa/keqing 等），同时在本机用 sherpa-onnx ZipVoice 零样本克隆 `soft-child-design-2.wav`（不训练、不占 GPU）；手表端 ZipVoice 需另建 TTS service 并验证 armv7 RTF；不建议直接 Piper 微调（4050 6GB 可能 1.5–3 天且音色未必达标）或魔改 Samsung TTS。
- **本地语音唤醒已集成并真机跑通**（2026-12-25 17:35，17:50 按用户纠正升级）：sherpa-onnx KWS wenetspeech 3.3M int8 模型进 APK assets（仅 armeabi-v7a），`WakeWordService` microphone FGS 常驻，设置页可开关（默认关闭，持久化）。**新流程**：唤醒词只负责唤醒 → 手表本地 TTS 固定应答“我在，请说。” → 进入指令聆听状态（能量 VAD：300ms 预录/静音 900ms 结束/6s 无语音放弃/最长 12s）→ 只把命令音频送 Vosk→DSH→本地 TTS；唤醒词与提示语不进命令。真机验证：唤醒后命令转写为“今天 天气 怎么样”（不再含唤醒词），DSH 回复“可以查，但我不知道你在哪个城市。告诉我城市名，我马上报今天天气。”，手表本地 TTS 朗读。APK 55MB。详见 docs/28-wakeword-kws.md 第 11、12 节。
- **独立语音模块 VoiceAgent**（2026-12-25 18:10）：按用户要求语音唤醒/语音对话不再走 DSH。新增 `tools/mock-gateway/voice_agent.py`（无 DSH import），直连 OpenAI 兼容 `deepseek-v4.1-flash-1214`，自有 12 条短期记忆 + `get_current_time`/`get_weather`(Open-Meteo) 工具；网关 `--voice-agent` 启用。真机测试：唤醒→固定应答→VAD 命令采集→VoiceAgent 回复 1.33s（ASR 2.68s，总 end_to_reply 4.01s），手表本地 TTS 朗读；DSH 测试会话消息数语音前后均为 18（未写入 DSH）。首页新增语音回合底部浮层（`VoiceOverlay`）。详见 docs/31。
- **SenseVoice ASR 接入**（2026-12-25 18:18）：下载并校验 `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`（163MB，sha256 `7d1efa...347e`），新增 `--sherpa-asr-model`；PC 识别 2.45s 音频仅 0.14s，准确输出“今天天气怎么样？”；真机 18:18 实测 `asr=0.08s agent=0.84s end_to_reply=0.92s`（独立 VoiceAgent，无 DSH）。VAD 起说改为连续 2 帧（200ms）避免瞬态误触发。详见 docs/32。
- **唤醒悬浮球（专业 AI 助手风格）**（2026-12-25 18:29）：新增 `VoiceRuntime` 进程级语音状态机与 `VoiceOrbView`（Canvas 发光球/旋转光环/阶段配色/声波条），通过 `VoiceOverlayController` 的 `TYPE_APPLICATION_OVERLAY` 悬浮窗居中显示在表盘/其他 App 之上（需 `SYSTEM_ALERT_WINDOW`，已 ADB 授权）；无权限时 App 内 fallback。无输入 6s 或回复播完后 260ms 淡出移除。KWS 命中现在直接调用 VoiceRuntime，不再依赖 DSH 会话页或 MainActivity 前台。截图 `docs/data/screenshot-voice-orb-overlay-20261225.png`。
- **短应答 + AI 追问跟随聆听**（2026-12-25 18:38）：唤醒应答改为只说“我在”（TTS 2.44s→1.71s）；VoiceAgent 新增 `request_follow_up` 工具，`voice.reply` 带 `follow_up` 字段；手表 TTS 播完后若 follow_up=true 自动重开麦克风进入“请继续说…”聆听（最多连续 6 轮，无需再说唤醒词）。真机验证：第一轮问天气未说城市 → AI 调用 request_follow_up 并追问；TTS 说完后自动开始 listening；第二轮说“广州” → 调天气工具回复并由 TTS 朗读。KWS 5 分钟灭屏采样消耗 2.556mAh（≈30.7mA，估算待机 13.6h；仅控制面 FGS 基线 5.1mA）。详见 docs/34。
- **自建 TTS 引擎 + 预热 + 变调**（2026-12-25 19:46）：新增 `watch-app/tts-engine`（独立包 `com.scarlet.watchagent.ttsengine`），用仓库 `assets/tts/xiao_ya` 直接跑 sherpa-onnx `OfflineTts`；App 启动即绑定预热（引擎 `onCreate` 加载+短句 warmup），`VOICE_PITCH=1.10` 轻微升调更接近 soft-child；`tts_default_synth` 已切到该引擎。字幕默认固定 12sp（仅长文本才缩字），解决输入/回答时字号忽大忽小。真机日志：`WatchAgentTts: engine ready ... voices=1`、`LocalTts: TTS ready engine=com.scarlet.watchagent.ttsengine`、`synth done`。详见 docs/36。
- **视觉资产 + 实时字幕 + 本地音色入库**（2026-12-25 晚）：语音唤醒悬浮球（`VoiceOrbView.kt`/`VoiceOverlayController.kt`）、WFF 表盘（`watch-app/watchface/`）、全部截图在 `docs/data/`；TTS 音色资产在 `assets/tts/xiao_ya/` 与 `assets/tts/soft-child-design-2.wav`（下载脚本 `tools/tts/fetch_tts_engine.py`）。字幕改为底部圆角黑底、自动换行不截断、新/纠错字符 450ms 高亮淡出；服务端 partial 增量+稳定纠错；TTS 播放期间屏蔽麦克风帧防自听；唤醒/追问立即进入输入态。模型：`deepseek-v4.1-flash-1214`（`max_tokens=1000`）。详见 [docs/35](docs/35-visual-assets-and-live-transcript.md)、[docs/36](docs/36-tts-voice-assets.md)。
- **最终架构与验收状态**（2026-12-25 第 49 轮）：见 [docs/44](docs/44-final-architecture-and-status.md)——汇总最终架构（手表本地 KWS/悬浮球/控制面；远端 10.13.24.1 语音 ASR+独立 VoiceAgent+sherpa TTS；本机 DSH 中继 SSE/历史分页）、对原目标的逐项验收证据、回归测试（20 项 unittest + partial WS 通过）与剩余项（静默唤醒、整日耗电、真正音色克隆、DSH 审批真实事件）。
- **DSH 事件推送（SSE）**（2026-12-25 22:13，详见 [docs/43](docs/43-dsh-event-push.md)）：仓库内 `tools/dsh-relay/`（vendored 自 DING-HAO-RAN/dsh-watch，新增 `/api/events` SSE）把 DSH `$events` 帧推给 `dsh_bridge.py --dsh-events`，事件到达同一秒触发 `DSH sync` 并广播快照；10s 兜底轮询仍保留。实测发送测试消息后 `event push #1 at 22:13:34 → DSH sync [22:13:34]`，比 3s 轮询更快。
- **DSH 历史分页**（2026-12-25 21:56，详见 [docs/41](docs/41-dsh-history-pagination.md)）：会话详情顶部新增「加载更早消息」，通过网关 `history.request → history.page` 调 relay `through=` 游标逐页加载；手表 `AgentStore` 保留已加载历史并在后续 DSH 快照刷新时不被清空。真机验证加载 8 条并从 `beforeSeq=12541` 推进；连续翻页、游标更新正常。
- **语音/服务端 TTS 迁移到 10.13.24.1（PCSERVER）**（2026-12-25 21:15–21:32，详见 [docs/39](docs/39-remote-voice-early-listen.md)）：远端计划任务 `WatchVoiceGateway` 在 `0.0.0.0:8766` 运行网关（SenseVoice ASR + sherpa xiao_ya TTS + 独立 VoiceAgent），LLM 仍是阿里云 token-plan `deepseek-v4.1-flash-1214`（云端，不是本机推理）；手表不再加载/合成 TTS，唤醒首句改用预制 `assets/voice/ack_wozai.pcm`，回复播放服务端 PCM，并在播放期间提前开麦、用播放包络做回声门控和 barge-in；关闭叉叉改为双击退出；已关闭常驻唤醒与手表 TTS 引擎等高耗电项（详见 docs/39 §4）。
- 已确认的关键事实：
  - 蓝牙版**有 Wi-Fi（2.4/5GHz）**、蓝牙 5.3，**没有 eSIM**；LTE 版才支持 eSIM，但外版 LTE 在国内开不了运营商 eSIM。
  - ADB 走 **无线调试**（`adb pair` / `adb connect`），没有 USB 口。
  - 本机 SDK 的 adb 是 37.0.3，但 `C:\Windows\System32\adb.exe` 是 1.0.26 旧版（不支持 `adb pair`）——**必须用 `E:\Android\Sdk\platform-tools\adb.exe`**。

## 调研结论速览

- **开发栈**：Kotlin 2.5 + Compose for Wear OS 1.7.2；AGP 9.5.3 / Gradle 9.9.4；建议 minSdk 34 / target 36 / compile 37；单 `:app` 模块独立应用。
- **ABI 坑**：国行 Watch 7 实测运行 32 位 armeabi-v7a —— 带 native 库时必须同时打包 arm64-v8a 与 armeabi-v7a。
- **常驻录音**：必须 `microphone` 类型前台服务 + `RECORD_AUDIO` + `PARTIAL_WAKE_LOCK` + OngoingActivity；Android 14+ 只能在前台启动，开机广播自启会被拒；24/7 录音约 12%/小时，必须实测。
- **国行 vs 外版**：国行无 Play 商店、GMS 大多不可用（不要依赖 GMS/FCM/Google 语音）；**外版有完整 GMS/Play 商店**，可正常用 Google 全家桶（但 GMS/Play 商店常驻耗电，极限省电时可选择性禁用，保留 `com.google.android.gms` 核心）。
- **语音路线**：先做「按住说话 + WSS/Opus + 自建服务器 ASR/LLM/TTS」半双工 MVP；唤醒词选 sherpa-onnx KWS，二期上；不加 Porcupine（免费层已停用）。
- **Agent 协议**：可参考 Agents Anywhere 的 AAP（快照+增量、WebSocket）或 ACP；手表端 MVP 聚焦「待审批/运行中/语音续聊」，复杂配置回手机。

## 目标能力

1. **Agent 会话管理**：会话列表、对话流、审批/权限请求、任务状态、通知（参考 Agents Anywhere / ACP 协议）。
2. **语音唤醒 + 实时语音**：端侧离线唤醒词（KWS）触发，小带宽音频流（Opus/PCM）经 WebSocket 到自建服务器，流式 ASR → LLM → TTS 回播。
3. **常驻与耗电**：前台服务 + Ongoing Activity，尽量把常驻 KWS 的耗电压在可接受范围。

暂定不做：手表端 LLM 推理、刷机/root（先按官方系统）、LTE/eSIM 独立联网。

## 文档索引

| 文档 | 内容 |
|---|---|
| [docs/01-galaxy-watch-7-adb.md](docs/01-galaxy-watch-7-adb.md) | Galaxy Watch 7 规格、无线 ADB 步骤、到手验收清单、已知坑 |
| [docs/02-wear-os-dev.md](docs/02-wear-os-dev.md) | Wear OS 开发栈、系统限制、权限/后台/音频要点 |
| [docs/03-voice-pipeline.md](docs/03-voice-pipeline.md) | 唤醒词方案、实时语音链路、功耗与推荐路径 |
| [docs/04-agent-protocol.md](docs/04-agent-protocol.md) | Agents Anywhere / ACP / 竞品与手表端功能面 |
| [docs/05-roadmap.md](docs/05-roadmap.md) | 里程碑、验收项与风险 |
| [docs/06-debloat-and-battery.md](docs/06-debloat-and-battery.md) | 精简系统分级、第三方替换建议、省电设置与实测方法 |
| [docs/07-phone-pairing.md](docs/07-phone-pairing.md) | 一加 Ace 2V（ColorOS 16）与外版 Galaxy Watch 7 配对、防断连与已知限制 |
| [docs/08-manager-app-design.md](docs/08-manager-app-design.md) | 统一管理 App（体检/引导/保活/连接监控）设计、边界与 MVP |
| [docs/09-adb-capabilities.md](docs/09-adb-capabilities.md) | ADB 能改到什么程度：无 root 的优化/自定义边界与命令 |
| [docs/10-non-samsung-connection-fixes.md](docs/10-non-samsung-connection-fixes.md) | 非三星手机连接断连的社区症状、恢复 SOP 与管理 App 的修复流程 |
| [docs/11-github-dsh-watch-projects.md](docs/11-github-dsh-watch-projects.md) | GitHub 上 DSH 手表端项目调研（5 个 DSH 项目 + 2 个 Wear OS 参考） |
| [docs/12-more-wear-voice-agent-projects.md](docs/12-more-wear-voice-agent-projects.md) | 第二轮：Wear OS 语音 Agent/唤醒词/自托管项目与目标匹配矩阵 |
| [docs/13-wearos-dev-guidelines.md](docs/13-wearos-dev-guidelines.md) | 拾词仓库分析 + 官方/开源 Wear OS 开发资料筛选与规范清单 |
| [docs/14-watchface-resources-and-design.md](docs/14-watchface-resources-and-design.md) | 表盘资源、Watch Face Format 规则与 4 套 Agent 表盘设计方案 |
| [docs/15-agent-communication-capabilities.md](docs/15-agent-communication-capabilities.md) | 表盘/手表与 Agent 的通信通道、能力清单、控制面/语音面协议与验收 |
| [docs/16-debloat-log.md](docs/16-debloat-log.md) | 2026-12-25 第一轮精简记录：基线、冻结包、保留项、恢复方法 |
| [docs/17-watch-app-recommendations.md](docs/17-watch-app-recommendations.md) | 手表 App 推荐调研（高德、支付宝、讯飞输入法、网易云、微信等；未安装，附兼容性判断） |
| [docs/18-control-plane-ws-client.md](docs/18-control-plane-ws-client.md) | 控制面 WebSocket 客户端、AgentStore、Mock 网关与真机端到端验证（2026-12-25） |
| [docs/19-agent-pulse-watchface-and-complications.md](docs/19-agent-pulse-watchface-and-complications.md) | Agent Pulse WFF 表盘 + 复杂功能数据源：构建、安装、绑定命令、真机截图与坑 |
| [docs/20-voice-mvp-pcm.md](docs/20-voice-mvp-pcm.md) | 语音 MVP：点按说话 → PCM16 流式 WebSocket → Mock 网关回显播放、真机验证与限制 |
| [docs/21-voice-hold-to-talk-and-tts-pipeline.md](docs/21-voice-hold-to-talk-and-tts-pipeline.md) | 按住说话 + 服务器 SAPI 中文 TTS 管线；服务器自测通过，真机复测因无线调试端口关闭待续 |
| [docs/22-qwen3-tts-backend.md](docs/22-qwen3-tts-backend.md) | Qwen3-TTS 服务器后端（coopanion-soft-voice）接入、实测延迟、真机验证与手势修复 |
| [docs/23-dshgo-design-study.md](docs/23-dshgo-design-study.md) | DSHgo 参考研究：PC 插件/桥接自愈/诊断日志等框架思路与海盐蓝美术风格借鉴 |
| [docs/24-ui-seasalt-theme.md](docs/24-ui-seasalt-theme.md) | 海盐蓝 UI 主题 token、首页/卡片/徽章视觉整理与真机截图验证 |
| [docs/25-watchface-tidal-design.md](docs/25-watchface-tidal-design.md) | Agent Pulse 海盐蓝潮汐 WFF 表盘设计、AOD 隐藏策略、预览/真机验证 |
| [docs/26-foreground-service-keepalive.md](docs/26-foreground-service-keepalive.md) | 前台服务保活：specialUse FGS、常驻通知、灭屏 65s 连接不断验证 |
| [docs/27-dsh-integration-and-local-tts.md](docs/27-dsh-integration-and-local-tts.md) | DSH 真实会话接入、sherpa-onnx 手表本地 TTS（替代 Samsung TTS）与 10 分钟耗电基线 |
| [docs/28-voice-dsh-loop.md](docs/28-voice-dsh-loop.md) | 语音转写→真实 DSH 会话→真实回复→手表本地 TTS 的服务器闭环与真机验收 |
| [docs/28-wakeword-kws.md](docs/28-wakeword-kws.md) | 本地 KWS 语音唤醒（sherpa-onnx wenetspeech 3.3M）可行性与集成设计；已集成并真机触发验证 |
| [docs/29-tts-custom-voice-plan.md](docs/29-tts-custom-voice-plan.md) | 手表本地 TTS 自定义音色（soft-child-design-2）评估：32 位引擎、ZipVoice 零样本、Piper 训练路线与成本 |
| [docs/30-latency-breakdown.md](docs/30-latency-breakdown.md) | 语音回复耗时拆解：VAD 修复、ASR 1.26s、DSH 工具 16.4s 瓶颈与网关优化 |
| [docs/31-standalone-voice-agent.md](docs/31-standalone-voice-agent.md) | 独立语音模块 VoiceAgent（无 DSH 依赖）：直连 aliyun-dfy LLM、自有记忆/工具、真机计时与 DSH 隔离验证 |
| [docs/32-sensevoice-asr.md](docs/32-sensevoice-asr.md) | SenseVoice int8 ASR 接入：0.08–0.26s 识别、准确率提升、网关启动命令与真机耗时 |
| [docs/33-voice-orb-overlay.md](docs/33-voice-orb-overlay.md) | 专业 AI 助手风格：前台置顶居中圆形动画（VoiceOrbView + TYPE_APPLICATION_OVERLAY + 进程级 VoiceRuntime） |
| [docs/34-followup-short-prompt.md](docs/34-followup-short-prompt.md) | 短应答“我在” + AI 自主追问 follow_up 自动继续聆听；KWS 5 分钟耗电采样（约 30.7mA） |
| [docs/35-visual-assets-and-live-transcript.md](docs/35-visual-assets-and-live-transcript.md) | 语音唤醒动画/WFF 表盘资产清单与参数；底部字幕条、动态增量+纠错显示、回声隔离 |
| [docs/36-tts-voice-assets.md](docs/36-tts-voice-assets.md) | 手表本地 TTS 音色资产：xiao_ya 模型、soft-child-design-2 参考音色、下载脚本与许可 |
| [docs/37-noise-robust-voice-input.md](docs/37-noise-robust-voice-input.md) | Silero 神经网络 VAD（主）+低阈值能量兜底、噪声转写过滤与静默丢弃；唤醒打断/触屏取消实测 |

## 开发环境速查（本机）

- Android SDK：`E:\Android\Sdk`（platform-tools 37.0.3；platforms `android-35`；build-tools `35.0.0`）
- JDK：`C:\Program Files\Java\jdk-17` / `jdk-21`（系统默认 Java 25）
- Gradle：本机 `D:\MC\GitHub\gradle-8.8`；项目会自带 wrapper 固定版本
- Git 提交身份：`scarlet20252025-cloud <scarlet20252025-cloud@users.noreply.github.com>`
- git 操作用 `-c http.version=HTTP/1.1`（本机 HTTP/2 会卡）
| [docs/45-dsh-watch-design-study.md](docs/45-dsh-watch-design-study.md) | DSH Watch 深度研读（单状态机、圆屏自绘、安全配对/证书 pinning、向导）与本次深海主题三页落地 |
| [docs/46-conversation-order-and-live-steps.md](docs/46-conversation-order-and-live-steps.md) | 会话时间线/角色标签、正在处理与深度求索状态、工具步骤卡、遮挡与自动滚动修复、性能取舍 |
| [docs/47-round-safe-and-compact.md](docs/47-round-safe-and-compact.md) | 按 DSH Watch WatchLayout 移植圆屏安全区（按钮/输入框在圆内）、压缩固定控件释放 58% 消息区、步骤卡默认折叠 |
| [docs/48-wearos-ui-study-and-redesign.md](docs/48-wearos-ui-study-and-redesign.md) | 学习官方 Compose for Wear OS 样例/设计原则后的 UI 重构：字体层级、配色对比、滚动头、scrim 顶栏、圆弦安全区 |
| [docs/49-session-settings-workspace-and-topbar-fix.md](docs/49-session-settings-workspace-and-topbar-fix.md) | 对话级设置（模型/强度/置顶/复制 ID）、首页工作区分组、移除顶部黑块；待真机安装验证 |
| [docs/50-dsh-session-actions-and-final-layout.md](docs/50-dsh-session-actions-and-final-layout.md) | 通过 DSH 原生 RPC 接入真实重命名/置顶/归档（非本地假状态）、透明 48dp 顶栏、对话设置实测 |
| [docs/51-fullbleed-chat-vignette.md](docs/51-fullbleed-chat-vignette.md) | 全屏穿透式对话列表：内容在浮动顶钮/输入条下方自由滚动，柔和上下渐隐替代硬裁切/黑条 |
| [docs/52-aap-style-incremental-sync.md](docs/52-aap-style-incremental-sync.md) | 借鉴 Agents Anywhere：watch.session 订阅、会话增量投影、按订阅者过滤 message.upsert |
| [docs/53-voice-native-upgrades.md](docs/53-voice-native-upgrades.md) | 会话内语音输入（转写→草稿→DSH 发送）与语音助手严格区分；助手控制手表/DSH、动态多行输入框与动效 |
| [docs/54-proactive-control-and-session-nav.md](docs/54-proactive-control-and-session-nav.md) | 自适应输入框（默认贴底单行→长文本平滑展开）、新建会话即时进入、首页/浮层主动提示、LLM watch_action 回归 |
| [docs/55-proactive-banner-workspaces.md](docs/55-proactive-banner-workspaces.md) | 工作区折叠、按工作区新建会话、主动通知横幅、会话管理语音动作（重命名/置顶/归档/返回） |
| [docs/56-entry-fix-and-effort-voice.md](docs/56-entry-fix-and-effort-voice.md) | singleTop 修复运行中一键语音入口；语音切换思考强度 session_effort |
| [docs/57-proactive-notification-and-motion.md](docs/57-proactive-notification-and-motion.md) | 常驻通知动态显示待审批/运行中任务；工作区折叠箭头旋转动效 |
| [docs/58-assistant-entry-chip.md](docs/58-assistant-entry-chip.md) | 会话页顶部居中“助手”胶囊入口（与对话内语音输入明确区分） |
| [docs/59-test-coverage-and-mute-status.md](docs/59-test-coverage-and-mute-status.md) | 语音操作 9 项单测补齐、29 项回归通过；静音状态与醒来后验证清单 |
| [docs/60-voice-model-switch.md](docs/60-voice-model-switch.md) | 语音切换模型 session_model、自动加载模型目录并注入助手上下文；30 项单测通过 |
| [docs/61-incremental-sync-tests.md](docs/61-incremental-sync-tests.md) | 增量投影与按会话消息订阅的网关单测（快照/增量/审批/结构变化）；32 项单测通过 |
| [docs/62-performance-pass.md](docs/62-performance-pass.md) | 一轮全链路性能优化：手表 ping/通知去抖/摘要去重、网关 SSE 60s 兜底与事件合并；冷启动 3.03s、PSS 72.6MB |
| [docs/63-gesture-control-pc.md](docs/63-gesture-control-pc.md) | 手势控制 PC 研究：五类方案、官方/非官方边界、WatchAgent 三条落地路线与限制清单 |
| [docs/64-voice-volume-stream-fix.md](docs/64-voice-volume-stream-fix.md) | 语音音量指令修复：从 STREAM_MUSIC 改为隐藏 STREAM_ASSISTANT(11)，避免助手语音音量无响应 |
| [docs/65-message-copy-and-approval-safety.md](docs/65-message-copy-and-approval-safety.md) | 消息长按复制到剪贴板；语音审批动作离线不误判、无待审批时明确提示 |
| [docs/66-dsh-detail-cache.md](docs/66-dsh-detail-cache.md) | DSH 会话详情缓存：仅拉取 seq/updatedAt 变化的会话，8 次重复请求降为 0（1.83s→0.03s） |
| [docs/67-voice-session-search.md](docs/67-voice-session-search.md) | 语音筛选会话 session_search：服务端快速指令/LLM 动作 + 手表首页搜索标签与过滤 |
| [docs/68-notification-approval-action.md](docs/68-notification-approval-action.md) | 常驻通知「查看审批」直达 + open_target 深链导航（approvals/settings/home） |
| [docs/69-voice-mute-commands.md](docs/69-voice-mute-commands.md) | 语音静音/恢复音量快捷指令（volume_set 0/50），作用于助手语音流 |
| [docs/70-battery-investigation-and-mock-data-fix.md](docs/70-battery-investigation-and-mock-data-fix.md) | 耗电核查（80% 亮屏 + 三星表盘 runtime 56% CPU，WatchAgent 1.2%）与断连假审批 MockData 修复 |
| [docs/71-chat-focus-scaling-and-voice-fixes.md](docs/71-chat-focus-scaling-and-voice-fixes.md) | 本地乐观消息排序修复、partial 防抖、无框对话 + 表盘式边缘缩放布局（截图） |
| [docs/72-workspace-session-join-fix.md](docs/72-workspace-session-join-fix.md) | 手表新建会话只传 cwd 未进工作区导致 DSH 看不到；改为解析 workspaceId 创建，并恢复「清理磁盘空间」可见会话 |
| [docs/73-perf-and-bug-audit.md](docs/73-perf-and-bug-audit.md) | 工作区可见性复核、未知工作区 400 拒绝、网关多地址监听、端点自动回退、旧 socket 回调守卫、PSS/CPU/崩溃检查 |
| [docs/74-public-network-wss-frp.md](docs/74-public-network-wss-frp.md) | 公网连接：阿里云 ECS + FRP + 自签证书指纹 pin + Bearer 鉴权 + 一次性配对码（WSS 控制面/语音端点） |
| [docs/75-server-hub-relay.md](docs/75-server-hub-relay.md) | 公网改为 ECS Hub 服务器中转（不再用 FRP）：出站 WSS 桥接、Hub 鉴权/配对、真机语音验收 |
| [docs/76-echo-gate-calibration.md](docs/76-echo-gate-calibration.md) | 修复语音助手被自己 TTS 回声打断：峰值保持 echoGain、1.25×ref+500 阈值、3 帧触发、真机复测 |
| [docs/77-ui-redesign-research.md](docs/77-ui-redesign-research.md) | 设计调研：One UI Watch 9 / Apple HIG / M3 Expressive 原则、模型选择器对比、token 与五态 |
| [docs/78-ui-redesign-obsidian.md](docs/78-ui-redesign-obsidian.md) | 墨海/Glacier 视觉重做、会话设置当前模型 Hero + 模型选择器 + 强度 chips 与截图 |
| [docs/79-ui-redesign-round2.md](docs/79-ui-redesign-round2.md) | UI 重做第二轮：页面转场、聊天模型胶囊、审批页重做、App 图标、短会话防遮挡 |
| [docs/80-ui-redesign-round3.md](docs/80-ui-redesign-round3.md) | 设置页瘦身 + 关于与诊断页、模型搜索/乐观切换/触觉、VoiceOrb 换墨海配色 |
| [docs/81-ui-redesign-round4.md](docs/81-ui-redesign-round4.md) | 空会话防遮挡：隐藏模型胶囊 + 单行空态提示 + padding 编译修复 |
| [docs/82-ui-redesign-round5.md](docs/82-ui-redesign-round5.md) | 空态单行提示位置确认、模型搜索与乐观切换真机验证（Qwen4-Max/低强度） |
| [docs/83-ui-redesign-round6.md](docs/83-ui-redesign-round6.md) | 审批列表/审批详情真机巡检（Mock TLS 网关），记录主动横幅与 TimeText 重叠问题 |
| [docs/84-ui-redesign-round7.md](docs/84-ui-redesign-round7.md) | 主动横幅移到底部避让语音卡；审批列表/详情加顶部 34dp 渐隐避免 TimeText 覆盖正文 |
| [docs/85-ui-redesign-round8.md](docs/85-ui-redesign-round8.md) | 最近使用供应商置顶、乐观切换超时延到 8s；手表离线时清理测试会话与待办 |
| [docs/86-ui-redesign-round9.md](docs/86-ui-redesign-round9.md) | 真机复验：审批详情顶部渐隐、首页三审批、VoiceOrb 墨海配色实拍 |
| [docs/87-ui-redesign-round10.md](docs/87-ui-redesign-round10.md) | App 图标 launcher 实拍确认；目标完成度自查与主动横幅待办 |
| [docs/88-ui-redesign-final.md](docs/88-ui-redesign-final.md) | 收尾：底部主动横幅实拍、缩短文案、最终状态与目标完成度 |
| [docs/89-ui-liquid-chrome.md](docs/89-ui-liquid-chrome.md) | 液银章主题落地：Material Icons、半透明消息气泡、去模型胶囊、列表 26dp 裁切、顺序转场，真机 DSH 工作区验证 |
| [docs/90-battery-standby-observation.md](docs/90-battery-standby-observation.md) | 找回原续航计划：拔电后 ≥1 小时熄屏待机耗电采样（batterystats + charge counter），采样进行中 |
| [docs/91-watchface-onair.md](docs/91-watchface-onair.md) | ON AIR 像素电台 WFF v2 表盘：v19 完美像素化生图背景（2px/24色）、弧形控制台、大横电池+动态电量/充电闪烁、独立举牌少女、心率/日期/星期/步数与 AOD |
| [docs/92-watchagent-keeper-and-reconnect.md](docs/92-watchagent-keeper-and-reconnect.md) | WatchAgent 断连根治：常驻守护自动发现 DSH 端口并拉起 relay/gateway；手表端看门狗/网络回调/前台恢复立即重连 |
| [docs/93-watchagent-message-sync-reading.md](docs/93-watchagent-message-sync-reading.md) | 消息同步与阅读重做：DSH 历史预加载/缓存、本地乐观消息持久化、会话全宽气泡与圆形分页全屏阅读器、语音字幕固定几何分页防跳字 |
| [docs/94-watchagent-markdown-compat.md](docs/94-watchagent-markdown-compat.md) | 会话 Markdown 兼容显示：去原始 #/**/反引号/表格竖线，标题/粗体/列表/引用/代码块/表格转手表可读富文本与纯文本，阅读器修复超多页页码溢出 |
| [docs/95-watchagent-fold-process-and-translucent-controls.md](docs/95-watchagent-fold-process-and-translucent-controls.md) | 思考过程与工具步骤按轮合并、默认折叠（点开才显示）；恢复顶栏按钮/输入条透明与全高滚动区，纠正裁窄阅读区的回滚 |
| [docs/96-watchagent-persona-and-device-control.md](docs/96-watchagent-persona-and-device-control.md) | 小腕人格卡（Character Card V2/Claude Character/Agent Persona/Model Spec 参考，温柔体贴带一点二次元）、短句优先、人格与执行双重边界、二次确认与提示注入防护；打开会话后自动续听并直接把下一句作为 prompt_current 发送，单句“打开会话并告诉它”走 sequence；设备控制：打开应用/系统设置、媒体、分通道音量、亮度、勿扰、手电筒、闹钟/计时器、重连；语音上下文扩展与远端网关部署 |
| [docs/97-voice-coopanion-p106-tts.md](docs/97-voice-coopanion-p106-tts.md) | 语音接入 PCSERVER 本地 Qwen3-TTS（coopanion-local-voice 0.5.10 / P106-090）：常驻 helper 协议隔离、qwen 启动预热、sherpa 自动回退、真实 `/ws/voice` 端到端验证；提速：128MiB PCM 缓存、25 条固定回复后台预热（固定指令 tts_delta=0s）、短句上限 20 字、高优先级 helper、电源永不休眠/GPU 1835MHz 观测 |
| [docs/98-watchagent-voice-low-latency.md](docs/98-watchagent-voice-low-latency.md) | 语音极端低延迟改造：Qwen TTS 分块流式重采样 + gateway 边收边发 PCM + 手表 AudioTrack 首块即播；VAD 端点 1300→600ms；LLM keep-alive/提示压缩/上下文裁剪/request_follow_up 短路/天气确定性快速路径/33 条预热缓存；LLM token 流式 + 分句即时 TTS（voice.reply/append/action 协议与手表增量文本/流式播放）；真机与端到端实测 |
| [docs/99-watch-gptsovits-quanhaishen-tts.md](docs/99-watch-gptsovits-quanhaishen-tts.md) | 手表语音换泉海参音色：GPT-SoVITS worker 全在 PCSERVER P106（127.0.0.1:18801）；网关 --tts-backend gptsovits 调用 + sherpa 回退；非 Qwen 精确文本 PCM 缓存与 33 条开始预热（命中 0.2s 首 PCM） |
| [docs/100-voice-web-search-and-pixel-weather.md](docs/100-voice-web-search-and-pixel-weather.md) | 语音联网搜索（无 key：必应中国 RSS→DuckDuckGo HTML→必应全球 RSS 降级；新增 web_search / fetch_url，显式搜索预跑与提示注入边界）；天气默认用 voice.start.context.pixel_weather（无城市/同城直接答、不反问；异城 Open-Meteo；缺失才回退追问）；PCSERVER 部署与端到端实测；手表端录音中单击提前结束 voice.end（400ms 双击窗口后触发，不取消）、像素天气 Wear 只读 ContentProvider 经 WatchAgent 注入 pixel_weather（无城市/同城直接答，实测不再追问） |
| [docs/101-voice-asr-accuracy.md](docs/101-voice-asr-accuracy.md) | 语音识别准确率优化：ASR 换 X-ASR 中英 transducer int8（137MB，PCSERVER 同机 CER 10.03%→5.28%、ASR 0.150→0.138s）+ 腕上热词（维特鲁姆/智能原子/小腕/勿扰模式/会话/猫娘/无敌少侠/DeepSeek 等）+ 确定性后处理；SenseVoice int8/fp32、Paraformer、FireRed、Qwen3-ASR、FunASR-Nano 对比，回退与复现（详见 docs/101） |
| [docs/102-watchagent-phone-mode.md](docs/102-watchagent-phone-mode.md) | 电话模式：WatchAgent 连续流式语音通话（全屏通话界面、流式字幕、自动续听、播放中说话可打断、静音、挂断）；/ws/voice 增加 phone 标记与强制续听；phone_mode_on 动作与快速指令；电话模式提示词；服务器与手表端验证 |
| [docs/103-watchagent-volume-and-session-control.md](docs/103-watchagent-volume-and-session-control.md) | 精确音量控制（7 通道 map + 系统流读回校验；语音助手因 STREAM_ASSISTANT 不可变改用 70% 基准 PCM 线性增益，口头“说话大声/小声”直达 assistant；audio_volume 上下文）；电话字幕超限平滑自动滚动；完整会话目录（网关 session_index/focus 任意会话打开）、手表上下文 sessions/current_session.messages、会话模糊消歧、失败不落回 firstOrNull 的防误发、session_new 意图守卫与多步引导（找→选→开→查/发） |
| [docs/104-watchagent-system-assistant-volume-and-session-voice.md](docs/104-watchagent-system-assistant-volume-and-session-voice.md) | 语音助手系统音量真正联动系统“人工智能语音助手”滑块（无障碍驱动系统设置，突破 MODIFY_AUDIO_ROUTING 限制）；会话页语音助手默认把话语梳理逻辑后发给当前会话，歧义先追问确认 |
| [docs/105-watchagent-phone-proactive-idle.md](docs/105-watchagent-phone-proactive-idle.md) | 电话模式静默 20s 主动开口/延续话题（历史+上下文，连续最多 3 次）、待确认事项优先、静音重置计时；通话页主动开关按钮与 phone_proactive_on/off 指令 |
| [docs/106-watchagent-search-and-phone-tones.md](docs/106-watchagent-search-and-phone-tones.md) | 搜索加入 360 源、多源合并/去重/相关性排序与更积极作答；电话模式接通/挂断提示音；告别语音播完后延迟挂断 phone_hangup |
- [docs/107-voice-hangup-audio-text-consistency.md](docs/107-voice-hangup-audio-text-consistency.md)
- [docs/108-watchagent-persistent-memory.md](docs/108-watchagent-persistent-memory.md)
- [docs/109-watchagent-health-and-proactive-alerts.md](docs/109-watchagent-health-and-proactive-alerts.md)
- [docs/110-watchagent-announcement-arbitration.md](docs/110-watchagent-announcement-arbitration.md)
- [docs/111-watchagent-health-sleep-and-care.md](docs/111-watchagent-health-sleep-and-care.md)
- [docs/112-watchagent-human-like-chat-and-empty-reply-fix.md](docs/112-watchagent-human-like-chat-and-empty-reply-fix.md)
- [docs/113-watchagent-sleep-bridge.md](docs/113-watchagent-sleep-bridge.md)
- [docs/114-watchagent-voice-work-task-follow.md](docs/114-watchagent-voice-work-task-follow.md)
- [docs/115-watchagent-work-task-progress-and-confirmation.md](docs/115-watchagent-work-task-progress-and-confirmation.md)
- [docs/116-watchagent-phone-tones-redesign.md](docs/116-watchagent-phone-tones-redesign.md)
- [docs/117-watchagent-netease-amap-control.md](docs/117-watchagent-netease-amap-control.md)
- [docs/118-watchagent-phone-location-bridge.md](docs/118-watchagent-phone-location-bridge.md)
- [119 高德手表版空白与卡顿：根因、手机定位共享与性能结论](docs/119-watchagent-amap-blank-and-performance.md)
- [120 原生三星天气接入手机定位桥 + 高德导航语音播报](docs/120-watchagent-native-weather-location-and-navigation-tts.md)
- [121 模糊导航目的地候选选择 + 语音被打断修复](docs/121-watchagent-vague-navigation-and-voice-interruption-fix.md)
- [122 高德导航自动地图路线页、常驻前台与持续语音播报](docs/122-watchagent-navigation-map-resident-and-voice.md)
- [123 去掉像素天气依赖：小腕中枢（原 WatchAgent Link）与按需蓝牙客户端](docs/123-watchagent-phone-companion-migration.md)
- [124 小腕中枢 2.0：远程 DSH 管理、三星健康多维读取与手表桥接](docs/124-xiaowan-hub-dsh-remote-health.md)
- [125 健康佩戴/充电保护、手机拍照上传与 phone 独立通道](docs/125-watchagent-health-wear-guard-phone-attachments.md)
- [126 小腕中枢专业化美化（对齐 DSH Go 暗色风格）](docs/126-watchagent-hub-polish-dshgo.md)
