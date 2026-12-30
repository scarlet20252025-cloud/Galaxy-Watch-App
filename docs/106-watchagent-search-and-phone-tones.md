# WatchAgent：搜索改进、通话提示音与告别后再挂断

日期：2026-12-30

## 1. 上网搜索经常说“没找到可靠资料”
### 原因
- 旧搜索只取第一个返回结果的来源（通常是 Bing CN RSS）；对中文消费/设备类查询，Bing CN 的结果经常偏题（例如“一千元 VR 设备推荐”只返回“1000”百科等）。
- 首源有结果后不会查询 360 搜索等其他来源；摘要只有 130 字、最多 5 条，且 DuckDuckGo 在中国大陆经常超时并吃掉搜索预算。
- 提示词要求“资料不足就如实说没查到”，模型看到偏题摘要时倾向于直接回答“没找到可靠资料”。

### 改动
`tools/mock-gateway/voice_web_search.py`
- 新增 **360 搜索（www.so.com）** HTML 源与解析器 `parse_so_html()`（h3 标题 + res-list-summary/res-desc 摘要，过滤“其他人还搜/猜您关注/图片”等噪声）。
- 来源顺序调整为 `bing-cn → so → bing-www → ddg-html`；多源结果**合并、按 URL 去重、按查询词覆盖率排序**（`_rank_items`），达到 8 条即提前结束，避免卡在不可达源上。
- 单次搜索预算 8s（每个源最多 5s）；默认最多返回 6 条、标题 80 字、摘要 170 字、工具结果上限 3400 字；工具结果内明确提示模型：“只要有一条相关就整理回答，不要因为来源普通或摘要短说没找到可靠资料；全部无关或失败才说暂时没搜到”。
- 修复 `normalize_query` 对“帮我上网搜索一下…”的前缀剥离（之前会留下“索一下…”）；补充 `上网搜索/网上搜索/网上查` 等触发词。
`tools/mock-gateway/voice_agent.py`、`watch_persona.py`
- `web_search` 工具调用改为 `max_results=6, timeout=8.0`；`fetch_url` 读取正文上限 1800 字；预搜索提示与工具调用限制文案同步调整。
- 搜索回答长度上限 60→80 汉字；强调有相关结果就作答、可先 `fetch_url` 打开最相关链接或换更具体短关键词重试（总搜索仍≤3 次）。
- 人格提示/自检清单同步更新，保留“不可信数据/不能编造”的安全边界。

### 验证
- 本地搜索实测（2026-12-30 15:03）：`DeepSeek 最新消息`、`一千元 VR 设备推荐` 均来自 `bing-cn+so`，6 条相关结果，耗时约 0.64–0.77s；“维特鲁姆的智能原子的原理”也能命中《无敌少侠》智能原子相关摘要。
- PCSERVER 上验证：两个示例查询均 `ok=True source=bing-cn+so items=6 elapsed≈1.3s`，无错误。
- 真实模型静默调用（不播放 TTS）：
  - “帮我上网搜索一下一千元以内的VR设备推荐” → “搜到啦，千元内可看Pico Neo、大朋、NOLO Sonic和爱奇艺奇遇Dream，性价比都不错呀。”
  - “帮我搜索一下维特鲁姆的智能原子的原理” → “搜到啦，维特鲁姆人的智能原子出自《无敌少侠》，能让身体用时空跃迁的方式飞行，还能形成生物力场、增幅力量。”
  - 不再输出“没找到可靠资料”。
- 单元测试 131 项通过（skipped=1）；新增 360 解析、排序、前缀剥离测试。

## 2. 电话模式接通/挂断提示音
`watch-app/app/src/main/java/com/scarlet/watchagent/voice/PhoneTones.kt`（新增）
- 使用 `ToneGenerator`、`STREAM_VOICE_CALL`、音量 90：
  - 接通：`TONE_PROP_BEEP2`（双短音，500ms）
  - 挂断：`TONE_CDMA_CALLDROP_LITE`（低沉挂机音，600ms）
- `VoiceController` 首次收到 `voice.ready`（每通电话一次）时播放接通音；手动挂断（按钮/返回）在 `VoiceRuntime.endPhoneMode()` 播放挂断音。

## 3. 先说完告别再挂断
### 服务端（`voice_actions.py` / `watch_persona.py`）
- 新增动作 `phone_hangup`（电话模式专用延迟挂断）。
- 电话模式下用户说“挂断/挂断电话/结束通话/退出通话/你挂断吧/你主动挂断吧/可以挂了”，或“拜拜/再见/晚安/我要睡了/先这样” → 返回一句告别（如“好呀，那先聊到这儿，拜拜啦。”或“晚安呀，做个好梦。”）+ `{"action":"phone_hangup"}`；非电话模式保持原来的 `voice_close`“好呀，挂啦。”
- 人格提示要求模型在电话模式中用户要结束通话/让你主动挂断时，必须先说简短温暖告别再调用 `phone_hangup`；绝不能在告别前挂断。
- `VoiceAgent` 的 `watch_action` 枚举自动包含 `phone_hangup`（由 `ACTION_SPECS` 生成）。

### 手表端（`VoiceController.kt` / `VoiceRuntime.kt`）
- `VoiceRuntime.onVoiceAction`：电话模式下收到 `phone_hangup` 或 `voice_close` 不再立即 `endPhoneMode()`，改为 `controller.requestPhoneHangup()`（延迟挂断）。
- `VoiceController.requestPhoneHangup()`：设置 `phoneHangupPending`；等待告别 TTS 播放完成。
  - `handleReplyDone()` 检测到挂断待处理时不重新打开麦克风/不启动 early listening，而是让已开始的流式播放继续（或在非流式情况下播完剩余 PCM），播放结束由 `onPlaybackFinished()` 收尾。
  - 增加 `replyExpected` 标志，避免 `voice.reply` 与 `phone_hangup` 动作并发时因 `replyDone` 竞态而提前挂断。
  - `completePhoneHangup()` 播放挂断提示音，延迟约 280ms 后通过 `onPhoneHangupFinished` 通知 `VoiceRuntime.endPhoneMode(playTone=false)`，避免重复播放提示音。
- 用户手动按「挂断」/返回键仍然立即结束通话并播放挂断提示音（不等待告别）。

### 验证
- 单元测试：电话/告别挂断、主动按钮、待确认状态等共 131 项通过（skipped=1）。
- 真机（ADB `192.168.137.184:36001`，APK `lastUpdateTime=2026-12-30 15:13:04`）：
  - 接通日志：`voice.ready` 后 `PhoneTones: phone tone connect stream=0 type=28 duration=500ms`。
  - 手动返回键挂断日志：`PhoneTones: phone tone hangup stream=0 type=95 duration=600ms`；随后回到 `MainActivity`。
  - 验证期间把系统语音助手音量临时设为 0（无 TTS 人声）；通话提示音走 `STREAM_VOICE_CALL` 正常触发。
  - **“告别语音播完后延迟挂断”尚未进行真人说话的真机端到端验证**（服务端动作/告别文本通过单测，手表端延迟状态机通过编译与代码审查）；待后续有语音交互时验证。
  - 收尾已恢复：系统语音助手音量 7/15、`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、回到桌面。
- 没有进行带声音的语音/TTS 对话测试；搜索验证采用静默模型调用与静默协议测试。

## 4. 关键文件
- `tools/mock-gateway/voice_web_search.py`、`voice_agent.py`、`voice_actions.py`、`watch_persona.py`、`test_watch_persona.py`
- `watch-app/app/src/main/java/com/scarlet/watchagent/voice/PhoneTones.kt`、`VoiceController.kt`、`VoiceRuntime.kt`
- PCSERVER 已上传上述服务端文件并重启 `WatchVoiceGateway`（Hub `backend:true`）。
