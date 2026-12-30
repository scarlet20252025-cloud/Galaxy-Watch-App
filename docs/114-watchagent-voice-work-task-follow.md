# 114 — 语音工作分析任务：结构化委托 + DSH 完成后主动读取/播报（2026-12-31）

## 用户反馈
手表语音里说“你去了解一下这个项目，并分析还有什么能做的改进。”——这句话被当成普通消息原样发给了 DSH；而小腕说完“发过去啦”就结束，不会等 DSH 分析完、也不会读结果。用户希望她能**主动去做工作分析的思考**，并顺利把结果读回来。

## 根因
1. 对话页语音默认把任何话语经 `_finalize_action` 润色后 `prompt_current` 原样发给当前 DSH 会话（`voice_agent.reply_with_action` 的 `conv` 分支），没有识别“这是在让小腕去做工作分析”。
2. 小腕没有 **DSH 任务跟踪**：发完 `prompt_current` 后动作链路就结束了；DSH 后续产生的 assistant 消息只在手表 UI 里出现，不会触发语音读取/播报。
3. 即使让 LLM 调用 `prompt_current`，也没有 `follow` 标记告诉手表“这是要回报结果的任务”。

## 服务端改动
### `tools/mock-gateway/voice_agent.py`
- 新增 `_work_task_request(text, conv)`（在对话默认转发前执行）：
  - 当文本是**对小腕发出的工作分析/思考请求**（含“了解/分析/研究/评估/思考/总结/看看/改进/优化/建议”等，且以“你/小腕/请你/帮我/你去/我想让你…”开头或称呼；对象为当前项目/代码/工作/会话等），生成结构化委托：
    - 保留用户原话 + 当前会话标题/工作区；
    - 指示 DSH“直接开始做、不要只回计划或反问；给出①现状概括②3–5 条按价值/成本排序的改进（理由+如何落地）③最推荐的 1–2 个下一步”；
    - 要求最后另起一行输出「语音播报摘要：」≤180 字、纯口语、无 Markdown、先结论。
  - 动作：`{"action":"prompt_current","text":<结构化委托>,"follow":true,"work_task":true}`；
  - 回复：“好呀，我这就去认真看看《会话名》，分析好了再告诉你呀。”（不假称已读完项目）；
  - 普通聊天/要发给会话的内容仍按原流程转发，不带 follow（测试覆盖）。
- `_rewrite_action_for_session`：带 `work_task` 或 `follow` 的 prompt_current 不再被 LLM 润色改写，保持完整委托说明。
- `watch_action` 工具 schema 增加 `follow`（布尔，仅 prompt_current）；`_run_tool` 透传 `follow:true`；`_SYSTEM_PROMPT` 增加工作分析路由规则（LLM 路径也能委托并回报）。

### `tools/mock-gateway/watch_persona.py`
- 会话规则新增：
  - 用户让小腕去做工作分析/思考时：用 `prompt_current` 把明确工作请求发给当前会话并带 `follow=true`，只回一句“我这就去认真看看，分析好了再告诉你呀”；不要原话转发、不要假装读过项目；
  - 普通会话消息仍按原流程润色后转发、不带 follow。

## 手表端改动（`watch-app/app/src/main/java/com/scarlet/watchagent/`）
- `ui/AgentApp.kt`：
  - 新增 `VoiceTaskFollow(sessionId, baselineIds, startedAt, requestText)` 状态。
  - `prompt_current` 执行成功且动作带 `follow=true` 或 `work_task=true` 时：记录发送前该会话已有 assistant 消息 ID 集合（baseline），登记 `pendingVoiceTask`；日志 `voice task follow registered session=... baseline=N`。
  - 新增 `LaunchedEffect(sessions state, store.messages.size, pendingVoiceTask)`：
    - 当该会话出现**新的** assistant 非空消息，且会话状态不是 WORKING/WAITING_APPROVAL 时触发；
    - 等 1400ms 防抖后再检查会话是否仍在运行（防止中间消息提前播报）；
    - 优先提取最新回复中的「语音播报摘要：」后的内容（无则用全文，`MarkdownFormat.toPlainText` 去 Markdown、压缩空白）；超过 280 字截断并提示“详细内容在手表屏幕上了，点开就能看。”；
    - 调 `AnnouncementManager.speakOrQueue(ctx, "小腕汇报：<摘要>", "task")`（用户正在语音通话时自动排队，回落后播）；同时设置 `proactiveNotice = "小腕分析完了 · 点此查看"`；
    - 日志 `voice task follow completed session=... chars=... spoken=true/false`；清空 pending。
  - 导入 `AnnouncementManager`。
- `voice/AnnouncementManager.kt`：播报优先级加入 `"task" -> 1`（与健康同级，高于普通原生通知）；仍遵守用户语音优先、勿扰静音、队列最多 4 条/3 分钟过期、15 秒去重。
- 说明：pending 任务是手表 App 进程内状态，App 被杀/重启会丢失自动回读（DSH 结果仍在会话中，可手动打开查看）。如需重启后继续跟踪可再持久化。

## 验证
- 单测：`python -m unittest test_voice_actions test_watch_persona test_voice_memory` → **143 tests OK (skipped=1)**。
  - `WorkTaskDelegationTests.test_analysis_request_delegates_with_follow`：原句 → `prompt_current`，`follow=True`，文本包含“小腕转交的工作请求”与“语音播报摘要”；
  - `test_plain_chat_still_forwarded_without_follow`：普通聊天仍原样转发、不带 follow。
- 构建：`gradle --no-daemon --max-workers=1 ... :app:assembleDebug` → `BUILD SUCCESSFUL in 1m 27s`；APK 已安装手表（`Success`）。
- 服务端：`voice_agent.py`、`watch_persona.py` 已上传 PCSERVER，`WatchVoiceGateway` 已重启；手表恢复 `screen_off_timeout=15000`、`stay_on=0`、HOME。
- 尚未做真实语音端到端（深夜保持安静）：手表端任务跟踪为 Compose 状态逻辑，已编译安装，等待用户实际说一句工作分析请求验证（例如在项目会话里说“你去了解一下这个项目，并分析还有什么能做的改进”）。
