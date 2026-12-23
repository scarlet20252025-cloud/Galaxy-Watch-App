# 第二轮：更贴近目标的 Wear OS 语音 Agent 项目（2026-12-23）

> 目标：Galaxy Watch 7（Wear OS 5+）上的 **Agent 对话管理 + 语音唤醒 + 实时 AI 语音**；ASR/LLM/TTS 在自建服务器；手机是一加 Ace 2V（ColorOS 16、完整 GMS）。
> 第一轮只搜了 "DSH watch"（见 [11 文档](11-github-dsh-watch-projects.md)）；本轮扩展到 Wear OS 语音助手、自托管 Agent、唤醒词、实时语音等方向。

## 1. 结论

**没有找到“DSH 会话管理 + 端侧唤醒词 + 自建服务器 ASR/LLM/TTS”四项全中的现成项目。** 但有几项比第一轮更贴近目标：

- **最接近整体架构**：`avilabss/bitty.cool` —— Wear OS 5+ 手表 App + 自建服务器（Docker/PostgreSQL）+ 语音/审批/编码 Agent 权限提示 + 自托管 worker。
- **最接近“唤醒词 + 中继 + 审批”**：`Dadmin88/hermes-wear`（可选前台 “Hey Hermes” + 本地 Vosk 唤醒短语、durable relay、审批），但 0★、实验版、AGPL-3.0。
- **Galaxy Watch 7 上最直接的语音/离线 STT 参考**：`ThinkOffApp/ClawWatch`（Galaxy Watch 7 推荐、Vosk 离线 STT + 内置 TTS + 端侧 Agent）。
- **唤醒词/多后端最成熟参考**：`yuga-hashimoto/openclaw-assistant`（现 WakeHermesClaw，331★，唤醒词、Voice Overlay、Wear OS 组件、多后端）。
- **实时语音/打断参考**：`DevEmperor/SayOVA`（Gemini Live/OpenAI Realtime、barge-in、Wear OS 3+）。

## 2. 重点候选

### A. 第一梯队（与目标最相关）

**1) [avilabss/bitty.cool](https://github.com/avilabss/bitty.cool) — ★37，Python + Kotlin，MIT（2026-12-17 创建，12-22 推送）**
- 形态：`apps/watch`（Wear OS/Android 手表，Kotlin/Compose）+ `apps/server`（Python，Docker + PostgreSQL）+ console + Apple Watch（新，仅模拟器验证过）。
- 要求：**Wear OS 5 或更新**（或 Android 8.1+ 独立手表），服务器需 Docker + https 域名，装 App 需电脑 adb 一次。
- 功能：按住表键说话，助手边写边朗读；**能听名字回应、只认你的声音**；即时命令；**手表上审批**（只给 Allow once / Deny，不提供 Always）；把 Claude Code/Codex/OpenChamber 的权限提示推到手表；Listen all day；Pause 一键关麦；支持 Hermes Agent 或 OpenClaw；Home Assistant、Wake-on-LAN；Web Push；服务端持有所有 key。
- 评价：**目标架构最匹配**（手表只连自己的服务器，ASR/TTS 可由服务器 worker 或手表自带完成；审批/语音/Agent 状态齐全）。但它是面向 Hermes/OpenClaw 的，不是 DSH 原生；接到 DSH 需要写 server 端适配。仓库很新，需实测。

**2) [yuga-hashimoto/openclaw-assistant](https://github.com/yuga-hashimoto/openclaw-assistant) — ★331，Kotlin，MIT（现名 WakeHermesClaw）**
- Android 原生语音客户端：**wake word、HotwordService、Voice Overlay、OpenClaw Gateway(WebSocket)+HTTP、Hermes API Server、Wear OS、on-device node、连续对话**。
- README 明确写了 Wear OS 组件使用**独立的每表 backend URL/auth token**；唤醒词/热词服务/Voice Overlay 指向 primary backend。
- 评价：唤醒词与多后端实现的成熟参考；但以手机为主，手表端功能/权限/ABI 需查代码与实测；不是 DSH 原生。

**3) [Dadmin88/hermes-wear](https://github.com/Dadmin88/hermes-wear) — ★0，Kotlin，AGPL-3.0（实验版 rc13）**
- `wear/`（Wear OS）、`mobile/`（Android companion）、`relay/`（Node + SQLite，逐设备鉴权、请求去重、恢复、结构化审批）、`profiles/`（可移植 Hermes profile）。
- 功能：点中心说话、TTS、应用内听写、**可选前台 “Hey Hermes” 检测、本地 Vosk 唤醒短语**；HTTPS 直连优先，失败经 Wear OS Data Layer 中继；请求有 ID/重试/恢复，关 App 后服务端继续执行，重开收敛结果。
- 评价：**“唤醒词 + 中继 + 审批 + 恢复”架构与本项目最像**；但社区极小、实验状态、AGPL（注意许可）。建议读其 `docs/voice.md`、relay 去重/恢复实现。

**4) [QuantumInkDev/hermes-gadget-wear](https://github.com/QuantumInkDev/hermes-gadget-wear) — ★0，Kotlin，MIT（2026-12-19 推送）**
- Wear OS + Android companion，对自建 Hermes agent：**hold to speak / release to send / swipe up cancel / 打字**；**审批提示**；直连 TLS 或手机 wss 中继；可选服务端扩展（Opus、宠物、手机 BYOK 语音）；M0/M1 完成、M2 真实 Hermes Ultra 对话通过。
- 评价：与目标功能面接近，但无唤醒词（长按触发），是很好的“半双工 + 审批 + 中继”参考。

**5) [ThinkOffApp/ClawWatch](https://github.com/ThinkOffApp/ClawWatch) — ★84，Kotlin，许可需核对（NOASSERTION）**
- **在 Galaxy Watch 上原生运行 Agent**：NullClaw 静态 ARM 二进制 + Vosk 离线 STT（英文小模型约 68MB）+ 内置 TTS；无云端 STT、无手机 companion；Wear OS 上通过 curl bridge 让子进程借父进程联网；失败回退 Kotlin Anthropic API。
- 要求：**推荐 Galaxy Watch 7 或更新**（Watch 4/5/6 麦克风较弱）；需要 Anthropic API key（或 NullClaw 支持的 provider）；模型/API key 可通过 ADB 推送。
- 评价：**GW7 + Vosk + TTS 的一手实测参考**；但它是端侧 Agent、直连模型 API，不是“服务器 ASR/LLM/TTS”；Vosk 英文模型、中文要换大模型并验证内存/功耗。

**6) [Ayoub2K/Wristle](https://github.com/Ayoub2K/Wristle) — ★2，Kotlin + TypeScript，MIT**
- Galaxy Watch 4 上语音问 Claude API：**按住 Home 键说话，答案流式显示并朗读**；直连 Claude API（手表自己的 Wi-Fi/LTE，无手机/电脑）；另一个 “Code” 页面可让电脑上的 Claude Code 会话执行任务，结果端到端加密回手表。
- 评价：GW 上“语音 + Claude API”的最小实现参考；无唤醒词、无审批面。

**7) [aaronhall105/jarvis-ai](https://github.com/aaronhall105/jarvis-ai) — ★0，Python，无 License 文件（alpha）**
- 自托管统一 Brain/Core + Android 手机 + **Wear OS 客户端** + Home Assistant + **realtime voice**（turn ID、打断、barge-in、恢复）+ **Android 唤醒词**、默认助手角色 + 审批感知动作执行 + durable work。
- 评价：功能面与目标最接近的“完整 Jarvis”，但 0★、alpha、无 License；只适合读设计思路，不建议直接复用代码。

### B. 第二梯队（语音/UI/单点参考）

- **[DevEmperor/SayOVA](https://github.com/DevEmperor/SayOVA)**（★1，Kotlin，Apache-2.0）：Wear OS 3+ 实时语音助手；Gemini Live / OpenAI Realtime；自然说话、随时打断、边听边看；自带 API key。适合参考 barge-in/实时音频。
- **[falabellamichael/Nexus-Watch](https://github.com/falabellamichael/Nexus-Watch)**（★1，Kotlin，无 License）：独立 Wear OS 助手，直连 Nexus mesh（Lemonade 本地模型/AgentHive）；语音或键盘、切模型、看来源；不需要手机。
- **[Junsung-Lee-coder/hermes-voice](https://github.com/Junsung-Lee-coder/hermes-voice)**（★0，Kotlin，MIT）：Android + Wear OS 的 Hermes 语音伴侣；手表录音、手机中继到 Hermes dashboard；支持文本/附件/历史。
- **[rob1nzon/llmwear](https://github.com/rob1nzon/llmwear)**（★0，Java，无 License）：Gemma 在手机本地跑（.litertlm），手表通过 Data Layer 语音提问/听 TTS；手机还提供 HTTP API。适合参考“手机承担 LLM、手表做语音端”。
- **[guberm/orbit-voice](https://github.com/guberm/orbit-voice)**（★1，Java，MIT）：Wear OS 语音 + 手机端离线 Whisper 识别 + ChatGPT 账号授权 + 加密历史；早期 alpha。
- **[0xConnorRhodes/android-wear-voice](https://github.com/0xConnorRhodes/android-wear-voice)**（★0，Kotlin）：Wear OS 录音并后台上传到自己服务器——最基础的“录音→自有服务器”参考。
- 另见此前 [02 文档](02-wear-os-dev.md)/[03 文档](03-voice-pipeline.md) 列出的 `hermes-wearos`、`omi4WearOS`、`koememo` 等音频/FGS 参考。

## 3. 目标匹配矩阵

| 项目 | GW7/Wear OS 可装 | Agent 会话/审批 | 语音流式 | 唤醒词 | 自建服务器 | 许可/活跃 | 结论 |
|---|---|---|---|---|---|---|---|
| bitty.cool | ✅ Wear OS 5+ | ✅ 审批/编码 Agent | ✅ 边写边读 | ✅ 名字/仅本人声音 | ✅ 自家 server + worker | MIT / 新 | **最接近整体目标** |
| WakeHermesClaw | ✅ 有 Wear OS 组件 | ⭕ OpenClaw/Hermes | ✅ | ✅ HotwordService | ✅ 自托管后端 | MIT / ★331 | 唤醒词/多后端参考 |
| hermes-wear | ✅ | ✅ 审批 | ✅ TTS/听写 | ✅ Vosk “Hey Hermes” | ✅ Node relay | AGPL / 0★ | 架构最像、成熟度低 |
| hermes-gadget-wear | ✅ | ✅ 审批 | ⭕ 按住说话 | ❌ | ✅ 自建/手机中继 | MIT / 0★ | 半双工 + 审批参考 |
| ClawWatch | ✅ GW7 推荐 | ⭕ 端侧 Agent | ✅ Vosk+TTS | ⭕ 点击说话 | ❌ 直连 Anthropic | 许可待核 / ★84 | GW7 离线语音一手参考 |
| Wristle | ✅ GW4 | ⭕ Claude Code 远端 | ✅ 流式+朗读 | ❌ | ⭕ 直连 Claude API | MIT / ★2 | 语音问 Claude/Code 参考 |
| jarvis-ai | ✅ Wear OS 客户端 | ✅ 审批/规划/durable | ✅ barge-in | ✅ (Android) | ✅ Brain/Core | 无 License / 0★ | 全栈设计参考，不可直接用 |
| SayOVA | ✅ Wear OS 3+ | ❌ | ✅ 实时/打断 | ❌ | ⭕ API key 直连 | Apache / ★1 | 实时语音实现参考 |
| Nexus-Watch | ✅ | ❌ | ✅ 语音/键盘 | ❌ | ✅ 本地 Nexus 模型 | 无 License / ★1 | Wear OS 直连本地模型参考 |
| hermes-voice | ✅ | ⭕ Hermes 会话 | ✅ 手表录音+手机中继 | ❌ | ✅ 手机→Hermes | MIT / 0★ | 手机中继参考 |
| llmwear | ✅ | ❌ | ✅ 语音/TTS | ❌ | ⭕ 手机本地 Gemma | 无 License / 0★ | 手机跑 LLM 参考 |
| orbit-voice | ✅ | ❌ | ✅ | ❌ | ⭕ 手机 Whisper | MIT / ★1 | 手机侧离线 ASR 参考 |

## 4. 建议下一步

1. **先读三个实现**（按优先级）：
   - `avilabss/bitty.cool`：`apps/server` 的 watch API + Web Push、`apps/watch` 的按键/语音/审批页、worker 的 ASR/TTS 方案（MIT）。
   - `Dadmin88/hermes-wear`：`docs/voice.md` 的 Vosk 唤醒短语、relay 去重/恢复、审批（AGPL，代码仅参考/若我们要开源也可考虑）。
   - `ThinkOffApp/ClawWatch`：GW7 上 Vosk（68MB 模型）+ TTS + 子进程联网桥的实现（注意其许可与英文模型；中文需换模型并测内存/功耗）。
2. **选型建议（我们的项目）**：
   - 控制面/审批/恢复：借鉴 bitty / hermes-wear / hermes-gadget-wear 的“请求 ID + 去重 + 恢复 + 审批”模式；
   - 语音面：端侧唤醒词用 sherpa-onnx（中文，见 [03](03-voice-pipeline.md)）；实时语音走自建 WSS/Opus 或参考 SayOVA 的实时/打断模型；
   - 若想最快出可用 MVP：可以评估直接**部署 Bitty**（Wear OS 5+、自托管服务器、审批/语音/Hermes/OpenClaw 现成），看它的 server API 能否挂接 DSH/我们的 Agent；但需要验证 GW7（Wear OS 7）与应用 ABI（32 位）。
3. **许可证**：bitty / WakeHermesClaw / hermes-gadget-wear / Wristle / hermes-voice / orbit-voice 是 MIT/Apache；hermes-wear 是 AGPL-3.0；ClawWatch 许可需核对；jarvis-ai、Nexus-Watch、llmwear 无 License 文件（只读不抄）。
4. **兼容性验证（到手后）**：以上项目大多在 Wear OS 5/6 或 Android 11 手表上验证，**GW7 32 位用户空间** + 含 `.so` 的 App（Vosk/NullClaw 等）要检查 `armeabi-v7a`；一加 Ace 2V 的 ColorOS 16 后台策略可能影响手表侧语音/连接（先见 [07](07-phone-pairing.md)/[10](10-non-samsung-connection-fixes.md)）。
