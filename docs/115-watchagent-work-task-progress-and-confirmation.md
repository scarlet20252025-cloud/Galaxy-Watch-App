# WatchAgent 工作分析任务：指令确认、进度可见与自动汇报

日期：2026-12-31

## 问题背景

1. 用户用手表语音让小腕“自己去研究/分析某个会话的工作进度”时，第一轮打开会话后，第二轮纠偏话术（“不用对它说什么，你就自己去研究一下他目前工作进度怎么样。”）被 `_awaiting_prompt` 分支当成“要对它说的话”直接 `prompt_current` 发送到 DSH 会话，缺少 `follow=true` 与结构化工作请求，导致工作没有回读。
2. 用户不知道任务进行到哪，也不知道完成后小腕会通过什么方式汇报。
3. 用户要求：面对工作，对不能完全确定的指令信息，先反复确认，像专业工作逻辑一样。

## 本次改动

### 1. 修正 `_awaiting_prompt` 与电话模式下的工作分析请求（`tools/mock-gateway/voice_agent.py`）

- 新增 `_work_task_context(ctx)`：不依赖 `screen=="conversation"`，只要有 `current_session.id`、`session_id` 或 `current_session.title`（电话模式也有），就能识别当前会话为目标。
- `_awaiting_prompt` 分支优先调用 `_work_task_or_confirm()`，不再把“你自己去研究…”当消息正文发走。
- 工作分析检测提供 `_is_progress_question()` 排除，避免把“研究一下他目前工作进度怎么样”这种带进度字样的**指令**误判为进度询问；同时排除“看看这个会话里说了什么”等只读查看句。
- 无当前会话时，`_looks_like_work_request()` 会先问“你想让我分析哪一个项目或会话呀？”，不再猜目标或原样转发。

### 2. 工作指令的确认流程

- `_WORK_GOAL_HINT` 识别明确目标关键词（进度/改进/优化/建议/风险/问题/架构/代码/方案/功能/测试/文档/检查/审查等）。
- 目标明确、当前会话已打开的指令（如“去分析一下 RCV…工作进度”“你了解一下这个项目并分析还有什么能做的改进”）→ 直接生成结构化工作请求（含 `follow=true`、`work_task=true`），回复“好呀，我这就去认真看看《…》，分析好了再告诉你呀；着急的话随时问我进度。”
- 目标模糊的指令（如“帮我分析一下这个项目”）→ 先不发送，小腕复述理解：“我理解你是想让我自己去分析《…》的整体情况、值得改进的地方和下一步建议，分析完再汇报给你，对吗？……没问题就说‘确认’，我就开始。” 并保存 `_pending_work`。
- 待确认状态：
  - “确认/是的/可以/开始吧/按你的判断来/都可以/你决定” → 生成结构化工作请求并发送。
  - “主要看工作进度/重点看风险”等补充 → 把补充并入请求，**更新需求后再次确认**（“好的，我更新一下需求：……确认吗？”），反复确认直到明确同意。
  - “算了/先不/取消/不做了” → 清空任务，不发送。
  - 其他设备命令（如“打开设置”）→ 清掉待确认工作，按正常指令处理。
- 被确认通过的结构化工作请求包含：当前会话标题/工作区、用户原话、“请直接开始做，不要只回复计划、也不要反问”、①现状 ②3–5 条按价值/成本排序的改进 ③最推荐的 1–2 个下一步，以及最后一行“语音播报摘要：”（≤180 字、纯口语）。

### 3. 进度可见：三处呈现

服务端 `_is_progress_question()` / `_progress_reply()` 支持确定性进度问答（不调用 LLM）：
- 正在运行：读取 `voice_task`（active/session_id/title/elapsed_seconds/state/activity/steps_count）与 `sessions`/`current_session` 的 `state/working/activity/steps_count`，回答如“还在分析《标题》呢，已经分析 2 分 5 秒了，走到第 4 步，现在正在执行 ops_bash。别急，分析完我马上告诉你呀。”
- 已完成：读取 `current_session.messages` 最新 assistant 回复，优先提取“语音播报摘要”，回答“《标题》已经看完啦，结论是：……”。
- 没有任务：“现在没有正在分析的任务呀。”
- 触发词覆盖：进度/进展/看完了/分析完了/还在看/还在分析/到哪了/做到哪/完成了吗/怎么样了等。

手表端（`watch-app/app/src/main/java/com/scarlet/watchagent/`）：
- `ui/AgentApp.kt` 的语音上下文新增：
  - `sessions[]` 每项增加 `activity`、`steps_count`；
  - `current_session` 增加 `state/working/activity/steps_count`；
  - 顶层 `voice_task`：`active/session_id/title/elapsed_seconds/state/activity/steps_count`。
- 新增 `voice/TaskProgressNotifier.kt`：
  - 分析运行中发一条**静默、常驻**通知“小腕正在分析《标题》— 当前活动 · 第 N 步 · 已用时间”，状态/步骤变化时更新；
  - 分析完成后取消进度通知，发出可读的“小腕分析完了 · 《标题》”文字通知（含摘要，静默渠道，避免与语音播报双重声音），用户可在通知栏回看。
- 电话模式 `ui/PhoneCallScreen.kt` 增加 `taskProgress`，在状态行下方显示“✦ 正在分析《标题》· activity · N 步”，三按钮布局保持；无任务时不显示。
- 任务登记时同步设置 `proactiveNotice = "小腕开始分析《…》· 查看进度"`，便于离开会话页时看到入口。
- 原有的会话页 LiveActivityCard 继续显示实时活动与步骤。

### 4. 完成后的汇报渠道

1. **语音播报**：既有逻辑在 DSH 会话停止运行且出现新的 assistant 回复后（1.4s 防抖），提取“语音播报摘要：”之后内容（否则用回复正文截断），调用 `AnnouncementManager.speakOrQueue(ctx, "小腕汇报：…", "task")` → 语音服务 `voice.speak` → GPT-SoVITS 播放；若正在通话会排队，静音/DND 时由后续通知兜底。
2. **文字通知**：`TaskProgressNotifier.report()` 发“小腕分析完了 · 《标题》”通知，带摘要全文（BigTextStyle），点开回到 App。
3. **点此查看**：`proactiveNotice = "小腕分析完了 · 点此查看"`，打开对应会话详情查看完整分析。
4. **随时追问**：用户可在分析中或完成后说“进度怎么样了/看完了吗/分析完了吗”，由确定性的 `_progress_reply()` 立即回答。

## 验证

- 单测：`python -m unittest test_voice_actions test_watch_persona test_voice_memory` → **151 tests OK**。新增 8 项：模糊工作确认、澄清后再次确认、取消、无目标澄清、`_awaiting_prompt` 纠偏不再原样转发、运行中进度、已完成摘要、无任务进度。
- 构建：`gradle --no-daemon --max-workers=1 ... :app:assembleDebug` → `BUILD SUCCESSFUL in 1m 33s`；APK 已安装到 SM-L310（`lastUpdateTime=2026-12-31 01:35:19`）。
- 部署：PCSERVER `voice_agent.py`、`watch_persona.py` 已上传（SHA-256 校验一致），`WatchVoiceGateway` 重启后 `gptsovits reply cache prewarmed: 33/33`，Hub 语音通道 `backend:true`。
- 现场：手表 `POST_NOTIFICATIONS granted=true`；`screen_off_timeout=15000`、`stay_on_while_plugged_in=0` 已恢复。

## 未覆盖/注意

- 本次没有向真实会话发送新的测试消息；完整“确认 → DSH 运行 → 进度通知 → 完成播报/通知”的真机闭环未在真实任务上复测（此前 RCV 任务在 01:13 被 `dsh cancel sent` 取消）。服务器与手表状态机均以单测+协议校验+构建安装验证。
- 进度通知的文本与步骤随会话状态刷新而更新，不额外定时轮询；已用时间在状态变化时计算。
- 通知渠道：`watchagent_task_progress`（IMPORTANCE_LOW，静默常驻）、`watchagent_task_reports`（IMPORTANCE_DEFAULT 但 channel 关闭声音/振动，仅文字展示）；如用户在系统里关闭应用通知，文字反馈不可见，语音播报仍走原链路。


## 追加修复（2026-12-31 01:40 真实测试记录）

日志显示 01:39:45 打开 RCV 会话后，01:40:00 用户说“不用说什么，我让你去分析他的工作进度情况。”，仍被当成普通消息润色发送。
根因：`_work_task_request()` 的“对谁说”正则只认 `你去/你帮我/请你/…`，不认 `我让你/让你`，导致这条明确的自我分析指令没被识别为工作请求，落入旧 `_awaiting_prompt` 默认分支。
修复：`addressed` 增加 `我让你|让你|让你自己|你自己|你就自己|你帮我` 等表达；回归测试使用原句“不用说什么， 我让你去分析他的工作进度情况。”断言生成 `prompt_current`（`follow=true`、`work_task=true`）且不再出现“发过去啦”。
