# 112 — 空回复兜底修复与更真人感的聊天（2026-12-30）

## 1. 用户反馈与根因
用户反馈小腕连续说“我没想好怎么回答，请再说一次”，并且聊天生硬、像一问一答。

### 空回复日志证据
PCSERVER `voice.log` 在 18:57:29 / 18:57:42 两轮：
- `voice pipeline standalone transcript='那你对我刚刚跟你聊天说我去拿外卖和今天增加的步数有什么感觉？' reply='我没想好怎么回答，请再说一次。' follow_up=True`
- `VoiceAgent timing: total=3.50s llm_calls=1 tool_time=0.00s reply_len=15 action=None`
- 下一轮同样 `total=3.37s llm_calls=1 reply_len=15`。

根因：`voice_agent.py` 的流式 LLM 偶发返回空的可见 content（`finish_reason` 可能是 length / 隐藏思考占用了预算 / 上游瞬时问题），而旧逻辑拿到空 `answer` 就**直接**用兜底句“我没想好怎么回答，请再说一次。”，既没重试也没日志。`max_tokens=400` 偏小进一步增加了空回复概率。

## 2. 空回复修复
`tools/mock-gateway/voice_agent.py`：
- `_stream_chat()` 现在累计并返回 `finish_reason`，统计 `reasoning_content` 字符数；当 `content` 与 `tool_calls` 同时为空时打印 `VoiceAgent stream empty: finish=... reasoning_chars=...`。
- `_post_chat` / `_stream_chat` 的 `max_tokens` 从 400 提升到 600。
- 当最终文本为空时：先记录 `VoiceAgent empty reply: finish=...; retrying once`，**用同一对话上下文做一次不带工具的单次重试**（system 提示明确要求直接用 1–2 句自然口语回应，不要只说思考/不要空着/不要说请再说一次）；重试后若仍为空，才用更自然的兜底“嗯……我刚刚有点走神，你再跟我说一遍好不好？”。不再直接输出“我没想好怎么回答”。
- `max_history` 默认 12 → 16，保留更多最近对话上下文。

## 3. 更真人感的聊天设计
参考来源（只借方法/机制，不搬代码）：
- YuriOS《Prompt Engineering for Companions》第 14 章：提示词按「人格/身份（开头，首因）→ 记忆/摘要（中间）→ 近期对话（结尾，近因）→ 本轮说话方式（末尾最高优先级）」组织；用示范而非形容词；正向表述；避免客服默认语气与过度约束。
- SillyTavern 文档的 Main Prompt / Post-History Instructions 概念：把“这一轮怎么回复”的短指令放在最靠近生成的位置。
- Pipecat / LiveKit Agents / Sesame 等实时语音 Agent 方向：低延迟流式、自然打断与续听；本轮暂未更换框架（现有 VAD+流式 LLM 分句+TTS 已实现低延迟与 barge-in），先把对话人格与上下文接续补强。

实现：
### `tools/mock-gateway/watch_persona.py`
- 重写“说话方式”为**像真人朋友聊天，不是客服问答**：
  - 动作确认/指令回执仍一句 ≤20 个汉字；
  - 日常聊天/倾诉可自然 1–2 句（总长尽量 ≤45 个汉字），先接住内容/情绪再回应；
  - 换开场方式，不每句“好呀/收到啦”；允许温和的小情绪与小主意；不无脑附和、不客服腔。
- 新增 6 个“像朋友一样聊天”的对话示范（含用户之前失败的两类问题：对拿外卖/步数的感受、回忆刚才说了什么；以及练车吐槽、好累、拿到外卖等）。
- 在系统提示末尾（最靠近生成的位置）追加 `# 本轮说话方式（最高优先级）` 的短正向提醒：先回应对方具体内容或情绪、换说法不复述最近说过的话、不要客服腔/机械反问、不知道就坦白说，不要只回“请再说一次”。
- 电话模式“尽量不超过 20 个汉字 / 不要念列表 / 不要催促 / 不要主动结束通话”保持不变。

### `tools/mock-gateway/voice_memory.py`
- `context_for()` 在用户画像后固定注入“【最近聊过（按时间先后，用于接续话题）】”——最近 3 条 episode 的「用户：… / 小腕：…」摘要（每条截断 70/60 字），让下一次对话/新通话能自然接续上次话题，而不只是靠关键词检索。

### `tools/mock-gateway/voice_agent.py`
- 电话模式静默主动开口：`proactive_reply` 携带 `reminders` 与精简 `health`（睡眠、步数、心率、missing 等），引导优先接着历史/记忆里的最近话题（如练车预约、项目、找工作、作息）或结合睡眠/步数轻轻关心，不要泛泛问“在想什么呢”；fallback 句更口语自然（保留“安静/还在/想聊了叫我”语义以便测试）。
- 空回复单次重试与更自然的失败兜底（见第 2 节）。

## 4. 验证
- 本地单测：`python -m unittest test_voice_actions test_watch_persona test_voice_memory` → **141 tests OK (skipped=1)**；
  新增 `HumanLikeAndEmptyReplyTests` 3 项：空流式回复触发一次无工具重试并恢复；人格提示包含真人聊天/示范/最高优先级提醒；近期 episode 进入 memory context。
- PCSERVER 真实 LLM 静默复测（text-only，无 TTS/无声音，`19:08:54`）：
  - Q1“那你对我刚刚跟你聊天说我去拿外卖和今天增加的步数有什么感觉？”→“感觉你是特意走了一趟去拿外卖，还惦记着走了多少步，挺可爱的呀；今天 697 步不算多，饭后散散步也挺好。”（0.79s，不再兜底）
  - Q2“自己去回忆一下我刚刚说的重复回复。”→“记得呀，你刚说拿到麦当劳麦辣鸡腿堡五件套，还问了健康和拿外卖的步数呢。”（1.24s）
  - Q3“今天练车又没约上，好烦。”→“又是预约没抢上呀……跑来跑去确实挺折腾的，先歇会儿缓缓，晚点我陪你看看还能约哪个时间？”（0.83s）
  - Q4“好累啊。”→“听着都替你觉得累，先靠一会儿，喝口水别硬撑啦。”（0.72s）
  - Q5“我身体怎么样？”→“心率 72，今天走了 697 步，都挺正常的呀；睡眠还没读到呢，昨晚睡了多久呀？”（1.39s，未再提 Health Connect 权限）
- 服务端已上传 `voice_agent.py`、`watch_persona.py`、`voice_memory.py` 并重启 `WatchVoiceGateway`；Hub `backend connected`，`gptsovits reply cache prewarmed: 33/33`。

## 5. 关键路径
- `E:/肥鱼不乐园/Galaxy-Watch-App/tools/mock-gateway/{voice_agent.py,watch_persona.py,voice_memory.py,test_watch_persona.py}`
- 部署：PCSERVER `C:/Users/PCserver/watch-gateway/tools/mock-gateway/`，任务 `WatchVoiceGateway`，日志 `logs/voice.log`
- 无需重装手表 APK（本轮均为服务端改动）。

## 后续定位（2026-12-30 23:32 补充）
日志证实空回复的直接原因是**隐藏推理耗尽 `max_tokens`**：`VoiceAgent stream empty: finish=length reasoning_chars=1497`，`finish_reason=length` 且可见 `content` 为空。参数探测（PCSERVER 同模型）：
- base：2.19s，175 reasoning tokens；
- `reasoning_effort: "none"`：0.76s，0 reasoning tokens；
- `enable_thinking:false` / `thinking:{type:disabled}` 同样有效。
修复：`voice_agent.py` 的 `_post_chat` 与 `_stream_chat` 请求体加入 `"reasoning_effort": "none"`；保留重试兜底。真实 LLM 实测睡眠问题 0.86s 一次成功，不再出现空内容。
