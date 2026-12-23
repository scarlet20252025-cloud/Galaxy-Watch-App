# GitHub 上的 DSH Watch 项目调研（2026-12-23）

> 检索方式：`gh search repos` 多关键词（`dsh watch`、`dsh-watch`、`DeepSeek Harness watch`、`DeepSeek Harness smartwatch`、`dsh wear os`、`dsh wearable`、`wear os deepseek`、`dsh 手表`、`dsh watch app` 等）+ 各仓库 README / 元数据。星数为检索时快照。
> 结论：真正做 **DeepSeek Harness 手表端** 的仓库不多，能确认的有 **5 个**，分成 3 种架构；另有 2 个通用 Wear OS AI 客户端可做 UI 参考。

## 1. 总览

| 仓库 | ★ | 语言/许可 | 最近推送 | 架构 | 一句话 |
|---|---:|---|---|---|---|
| [DING-HAO-RAN/dsh-watch](https://github.com/DING-HAO-RAN/dsh-watch) | 5 | Java / MIT | 2026-12-05 | 电脑中继（HTTP/JSON）+ 手表/手机 APK | 功能最全的“看/控电脑 DSH 会话”，含审批、提问、子智能体、模型切换、用量 |
| [cyuni1996/dsh-watch](https://github.com/cyuni1996/dsh-watch) | 4 | Kotlin / MIT | 2026-11-07 | DSH 插件 + 手表 App | 原生集成 DSH 插件、桌面安装向导，支持语音输入（转写走电脑 DSH） |
| [dsdzm/DSH-Watch](https://github.com/dsdzm/DSH-Watch) | 3 | Kotlin / GPL-3.0 | 2026-12-23 | **本地重实现 Agent 引擎**（不远程电脑） | 手表/手机同一 APK，模型走云端 API、工具循环在设备上跑，无需电脑 |
| [XZPRX/dsh-watch](https://github.com/XZPRX/dsh-watch) | 2 | Java / MIT | 2026-11-01 | DSH 进程内零依赖插件 + 极小 APK | 实时动作流（SSE）、手表审批提权、局域网发现 + 6 位配对、公网回退 |
| [Pomelosptea/dsh-watch](https://github.com/Pomelosptea/dsh-watch) | 1 | Kotlin / MIT | 2026-11-09 | 手表 App + Node 桥接 + ZeroTier | 长按鲸鱼 logo 语音或键盘输入，ZeroTier 虚拟局域网连主机，离线队列 |
| [Yzd-0927/WatchDPS](https://github.com/Yzd-0927/WatchDPS) | 1 | Kotlin / 无 License 文件 | 2026-05-29 | 纯 DeepSeek API 聊天客户端（非 DSH） | Wear OS Compose 聊天 UI 参考，API Key 本地保存、token 统计 |
| [ImWuMie/wear-agent](https://github.com/ImWuMie/wear-agent) | 5 | Kotlin / AGPL-3.0 | 2026-10-17 | 通用 Wear OS AI 聊天客户端（非 DSH） | SSE、thinking 折叠、图片输入、Markdown/LaTeX、工具调用，UI/交互参考价值高 |

**相邻手机端项目（非手表，但协议/网关可参考）**：[hongshuxifan321/dsh-mobile-app](https://github.com/hongshuxifan321/dsh-mobile-app)（★121，Android 客户端）、[SCSpotato/dsh-remote](https://github.com/SCSpotato/dsh-remote)（★84，Kotlin 原生 Android 客户端）、[Hyna-hla/dsh-remote](https://github.com/Hyna-hla/dsh-remote)（★25，Kotlin 手机遥控端）。

## 2. 三种架构

### A. 遥控电脑上的 DSH（4 个项目：DING、cyuni、XZPRX、Pomelosptea）
电脑跑 DSH；手表作为客户端看会话、发消息、审批/回答、切换设置。差异只在中间层：
- DING / XZPRX / Pomelosptea：电脑侧独立**中继/桥接/插件**；
- cyuni：直接做成 **DSH 插件**（在 DSH 进程里起服务），桌面还有安装向导自动用 ADB 装手表 App。
- 前提是电脑开机且 DSH 可达；网络用局域网/插件/ZeroTier/可选中继公网。

### B. 本地 Agent（dsdzm/DSH-Watch）
把 DSH 的对话引擎、工具循环、上下文裁剪、MCP 客户端用 Kotlin 重写进 APK，手机/手表同一份（约 12 MB，minSdk 26），模型走云端 API、工具在设备上执行。**不需要电脑**，但和“远程 DSH 会话”是两种产品。

### C. 通用 AI 聊天客户端（WatchDPS、wear-agent）
不是 DSH 项目，但给出了 Wear OS 圆形屏上的聊天 UI、流式回复、Markdown/LaTeX/thinking 渲染、工具开关等可直接借鉴的实现。

## 3. 逐个项目看点

- **DING-HAO-RAN/dsh-watch**（功能最全，Java）
  - 看工作区/时间/运行状态浏览会话；展开工具调用与思考；发消息、停止生成、翻历史；回答单选/多选/打字提问；批准授权；切换模型/推理强度、看 token 用量；看子智能体、计划/任务；手机端另有文件浏览与终端。
  - 中继不装插件也能用：从本机 DSH 凭据推导合法票据、裁剪几百 KB 原始响应；**只读凭据、不改配置**。另可选中继远程通道（插件 `ds-harness-remote` + 登录 + 公网地址，按需开 cloudflared）。
  - 手表端最低 Android 8.0，开发机 OPPO Watch（Android 11，466×466 圆屏）；构建需要 JDK 17 + Android SDK platform-35，aapt2/javac/d8 直出 APK，不依赖 Gradle。
  - 备注：安装说明写的是“数据线 + USB 调试”，我们是 GW7 **无线 ADB**，直接用 `adb install` 即可；未见语音输入/实时语音功能。
- **cyuni1996/dsh-watch**（Kotlin，和 DSH 集成最顺）
  - DSH 插件 + 手表应用；桌面插件提供首次连接向导、设备授权、ADB 安装手表 App（同局域网）。
  - 手表：创建/浏览/搜索会话、键盘+**语音输入**（转写由电脑端 DSH 提供，可编辑后发送）、选模型/思考强度、看进度/停止、账号余量、表冠滚动、字号、自动朗读。要求 **Android 11+、圆屏**，优先适配小米手表 5 智能模式。
  - 注意：它是 DSH 插件，DSH 大版本更新可能影响可用性；语音是“录音→电脑端 DSH 转写”，不是端侧实时语音/唤醒词。
- **dsdzm/DSH-Watch**（最活跃，GPL-3.0）
  - 约 12 MB APK，Kotlin 2.0 + Compose，手表两套版式（经典/M3E）+ 手机 Material 3；`com.dshwatch`。
  - 本地工具循环、MCP 客户端（HTTP/SSE）、声明式插件、文件浏览器、系统设置操作、内嵌代码/视频渲染等；模型用 DeepSeek 开放平台账号或 API Key。
  - 适合参考“手表本地执行工具”的边界/UI；但与我们要做的“服务器跑 LLM/TTS + 手表终端”路线不同，且 GPL-3.0 对闭源复用有限制。
- **XZPRX/dsh-watch**（极简审批/动作流）
  - 手表端 32–54 KB 单 APK，纯 framework 零第三方库（aapt2/javac/d8，无 Gradle）；电脑侧是 DSH 插件（零依赖 Node 内建模块）。
  - HTTP + SSE 推工具调用/结果/回复；审批 `approval/request` prepend 到 Web UI 之前；`agent.followup/steer` 发指令；局域网自动发现 + 6 位配对，公网隧道回退。
  - 参考价值：审批卡片、SSE 重连、超轻量客户端实现；功能面较窄。
- **Pomelosptea/dsh-watch**（语音入口 + ZeroTier）
  - OPPO Watch X2（Android 11/ColorOS Watch，466×466）实测；Kotlin Compose Wear 圆屏；长按鲸鱼 logo 说话/键盘、NDJSON 流式回复、离线待发/撤回、记录。
  - 内置 Wear 版 ZeroTier（官方内核 + VpnService，替换成圆屏 UI）+ Node 桥接。参考价值：长按语音触发、VPN 内网方案、离线队列；依赖 ZeroTier 网络与主机常开。
- **WatchDPS**（Wear OS 聊天 UI）
  - 最小 Wear Compose 聊天：API Key 本地存储、脱敏显示、token 累计、暗色；minSdk 30/target 34；无 DSH。仓库没有 License 文件（README 末尾写 MIT，复用前要确认）。
- **wear-agent**（Wear OS UI/流式渲染）
  - SSE 流式（OpenAI Completions/Responses、Anthropic）、thinking 折叠、图片输入（Wear 圆形选择器、1024px 压缩）、Markdown+LaTeX（JLaTeXMath）、token 用量、工具调用（web search 等）、消息操作；AGPL-3.0。

## 4. 对 Galaxy Watch 7 项目的适配判断

- **硬件/系统**：GW7 为 Wear OS 5→7、API 34+、圆形 480×480，满足 DING（Android 8+）、cyuni（Android 11+、圆屏）的 UI 前提；但 GW7 用户空间是 **32 位**（见 02），若用带 native .so 的 APK 要确认包含 armeabi-v7a；纯 Kotlin/Java 无 .so 不受影响。
- **安装方式**：这些项目都按手机 USB/ADB 安装描述；我们只能**无线 ADB**（`adb pair`/`adb connect`/`adb install`），需要验证安装与启动正常。
- **和我们的需求（Agent 对话管理 + 语音唤醒 + 实时 AI 语音，服务器跑 ASR/LLM/TTS）的差距**：
  1. 没有一个项目做 **端侧唤醒词（KWS）+ 实时流式语音**（`wear-agent` 是文本聊天，cyuni 的语音是录音后转写，且依赖电脑 DSH）；
  2. 没有项目覆盖 **一加 Ace 2V + ColorOS 16 + 外版 Galaxy Watch 7** 的非三星连接管理/保活/断连恢复（这是我们要做的管理 App 的差异化）；
  3. 多数是看/控电脑 DSH 会话；我们的语音链路是“手表 ⇄ 自建语音服务器（VAD/ASR/LLM/TTS）”，控制面可以借鉴它们的会话/审批/通知设计。
- **可借鉴/可复用（注意许可证）**：
  - 控制面 UI + 会话/审批/任务/子智能体：DING-HAO-RAN（MIT，Java）和 cyuni1996（MIT，Kotlin）；
  - 审批卡片 + SSE 实时动作流 + 超轻量 APK：XZPRX（MIT）；
  - 语音入口/长按触发 + VPN 内网：Pomelosptea（MIT）；
  - 本地工具循环 / MCP / 声明式插件：dsdzm（GPL-3.0，仅参考/如项目也 GPL 再谈复用）；
  - Wear OS 聊天 UI、流式 Markdown/LaTeX、thinking 折叠：wear-agent（AGPL-3.0）、WatchDPS（无 License，仅阅读）；
  - 手机端远程网关/协议：dsh-mobile-app（★121）、dsh-remote（★84 Kotlin）。

## 5. 建议的下一步

1. **读代码而不是先造轮子**：优先精读 `cyuni1996/dsh-watch`（Kotlin + 插件 + 安装向导 + 语音输入，结构最接近我们的技术栈）和 `XZPRX/dsh-watch`（审批/SSE/极简 APK），再看 `DING-HAO-RAN/dsh-watch` 的会话/审批/任务 UI 与中继裁剪思路。
2. **确定我们的边界**：我们做的是“手表端 Agent 会话 UI + 语音终端”，不是复刻 DSH 遥控；控制面协议可参考 DSH/AAP，但语音面走独立 WSS/Opus（见 03）。
3. **验证清单**（GW7 到手后）：
   - [ ] 用无线 ADB 装一个上述 APK（优先 cyuni 或 DING），看圆屏适配、32 位 ABI、Android 16/17 权限是否正常
   - [ ] 抓这些 App 的 Activity/Intent/通知，研究能否复用其“审批卡片/语音入口/连接检测”
   - [ ] 对比它们的 DSH API/中继协议与我们自建服务器的接口，决定复用或自研
4. **许可证**：MIT 项目可借鉴代码但要保留版权声明；GPL-3.0（dsdzm）、AGPL-3.0（wear-agent）注意传染性；WatchDPS 仓库无 License，只读不抄。

> 备注：GitHub 上没有找到“DSH + 唤醒词 + 实时语音”一体化项目；这正是我们项目的空白点。
