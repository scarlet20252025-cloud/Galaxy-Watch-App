# 103 · 精确音量控制、电话字幕自动滚动与会话目录 / 安全发送

日期：2026-12-30 04:00 左右

## 1. 精确音量控制（媒体 / 系统 / 语音助手等）

### 问题
- 用户：“语音模型无法准确控制音量：比如媒体音量、系统音量、语音助手音量之类的，它不能准确控制。”
- 实测发现：
  - `DeviceController.streamIndex()` 只认 media/alarm，其余一律落回隐藏 `STREAM_ASSISTANT(11)`；而本表 `dumpsys audio` 的 `user mutable streams = 0x2e`，`STREAM_ASSISTANT` 不是用户可调流，`setStreamVolume(11, …)` 静默无效。
  - `语音助手` 通道原实现走 stream 11，调大/调小都不变；`系统音量` 被错误映射到 11。
  - 语音上下文没有暴露各通道当前值，模型只能猜。
  - 语音助手音量默认就是 `100%`（app 内增益满），`volume_up` 到顶；用户先说“大声一点”自然完全没变化。

### 修复
- 新增 `watch-app/app/src/main/java/com/scarlet/watchagent/device/AudioSettings.kt`：
  - 通道：`assistant / media / system / ring / notification / alarm / voice_call`；`normalizeStream` 接受中英文别名。
  - 系统流：`STREAM_MUSIC(3)`、`STREAM_SYSTEM(1)`、`STREAM_RING(2)`、`STREAM_NOTIFICATION(5)`、`STREAM_ALARM(4)`、`STREAM_VOICE_CALL(0)`。
  - 语音助手：`STREAM_ASSISTANT` 非用户可变，改用**应用内 PCM 线性增益**：`pct/70`，默认 **70% = 1.0×（与原响度一致）**，100% = 1.43×，0% = 静音；音量步进 **15%**（70→85→100 或 70→55→…），保证一次“大声/小声”就有可听变化。
  - 持久化在 `shared_prefs/audio_settings.xml`（`assistant_gain_pct`、`assistant_last_nonzero_pct`）。
  - `snapshot(context)` 输出 `audio_volume`：各系统流 `{level,min,max,pct}`，assistant `{pct,app_gain_pct,default_pct,linear_gain,stream_kind:"in_app_pcm_gain",stream_level,stream_max,stream_pct}`。
- `DeviceController.kt` `volume()` 重写：
  - `assistant` → `AudioSettings.setAssistantGain`（提升/降低按 15% 步进、设置按目标、默认 70%）。
  - 其它流 → `setStreamVolume`（`volume_up/down` 每次一格），写入后 `getStreamVolume` 读回校验，日志 `volume <act> stream=<name>(<idx>) before=.. after=.. target=.. ok=..`；异常/未知流只记录日志不误报。
- `VoiceController.kt`：
  - `startTrack()` 读取 `AudioSettings.assistantLinearGain` 并设置 `assistantSoftwareGain`；`AudioTrack.setVolume(1f)` 固定，音量由 PCM 样本缩放控制。
  - 播放线程所有 1600-byte 切片经 `writePcmScaled()`：1.0× 走原始直写快路径，否则把 16-bit LE 样本乘线性增益并 clamp 到 [-32768,32767]；流式播放与短 ACK/整段播放都生效，`assistant gain applied pct=.. linear=..` 日志确认。
  - `refreshDeviceContext` 增加 `audio_volume` 快照；`AgentApp` `watchContextProvider` 同步加入。
- `VoiceRuntime.kt`：`ensureStarted` 注册 `AudioSettings.onGainChanged = { controller?.applyAssistantGain(it) }`，在通话/播放中修改增益立即生效。
- 服务端 `voice_actions.py`：新增 `VOLUME_STREAMS` 与 `_parse_volume_command`：
  - 明确通道的“XX音量调到N/大一点/小一点/静音/最大/最小/一半/百分之X”等生成 `volume_set/up/down` + `stream=<通道>`；未指定通道的旧通用说法保持无 stream（手表默认 assistant）。
  - **“说话大声一点/小声一点”“大声说话/小声说话”“再大声一点”“你声音小一点”等 → `volume_up/down` + `stream="assistant"`**，不再只回答或只调媒体。
  - 防误判：问句/会话消息/重命名/搜索等不会被音量命令劫持；`打开系统设置里的声音` 仍打开声音设置。
- `voice_agent.py`：`watch_action` 的 `stream` enum 扩为七个通道并说明含义；系统提示说明当前各通道百分比在 `context.audio_volume`，选对通道、不编造；“说话大声/小声”归 assistant。`watch_persona.py` 动作目录与 `CORE_RULES` 同步更新。
- PCSERVER 已部署 `voice_actions.py / voice_agent.py / watch_persona.py` 并重启 `WatchVoiceGateway`；备份 `.bak-volume-20261230`、`.bak-session-20261230`。

### 验证
- Debug 广播（`DebugActionReceiver`）逐通道实测：
  - system 50% → `STREAM_SYSTEM` 1→8；ring 50% → 1→8；notification 50% → 0→8；alarm 50% → 与 notification 共享/别名实际 8（`STREAM_ALARM (aliased to: STREAM_NOTIFICATION)`）；voice_call 50% → 5→8；media 20% → 3；全部 `ok=true`。
  - assistant：`volume_set 70` → `volume_up` → 85（linear 1.214）→ `volume_down` → 70 → 55 → 设回 70；prefs 读回 70；日志 `assistant gain applied`。
- 真机（03:39–03:40）用户实际说“你好，说话可以大声一点吗？”→ 服务端 fast-command `volume_up, stream=assistant`；随后“再大声一点” → LLM `watch_action({"action":"volume_up","stream":"assistant"})`；手表日志 `AudioTrack ready ... assistantGain=100% linear=1.4285715`、`assistant gain applied pct=100 linear=1.4285715 hasTrack=true`，增益确实进入了播放。
- 语音上下文日志（03:39:50 起）出现完整 `audio_volume` JSON（含 system/media/assistant 等）。
- 单测：`python -m unittest test_voice_actions test_watch_persona test_sherpa_asr` 覆盖所有通道解析/校验/工具 schema 枚举/口头说法（104 项）。

## 2. 电话模式字幕自动滚动

- 用户反馈：电话模式文字有显示上限，超过只显示后面一半，需改成超过上限时自动滚动。
- `PhoneCallScreen.kt` `CallCaptionCard` 改为 48dp（约 3 行）并把 orb/顶部间距略收紧；使用 `ScrollState.animateScrollTo`：
  - 新消息（与上一段非前缀延伸）先 `scrollTo(0)`，停留 300ms，再以约 20dp/秒匀速滚到底；流式追加时从当前位置继续平滑滚动；时长 = 剩余距离 / 速度，限制 220ms–15s。
  - 调试页 `PhoneCallPreviewActivity`（debug-only，`--es mode long|stream|short`）可脱离真实通话验证；真机连续截图从顶部→中段→结尾（`scroll2-*.png`、`scroll-long-*.png`）。
- 归档：`docs/data/watchagent-phone-scroll-top-20261230.png`、`...-mid-...`、`...-end-...`；详见 `docs/102` 追加章节。

## 3. 会话目录、逐步引导与防误发

### 根因（2026-12-30 02:51 PCSERVER voice.log）
- 转写：`打开 R V C 模型训练的那一个会话，跟他说，把这次…`。
- 旧快速解析：顺序正则分隔符只写“跟它说”，不认“跟他说”，非贪婪 target 一直吃到“说”前 → `session_open(target="RVC模型训练的那一个会话，跟他")`；目标带口语尾巴且 RVC/RCV 拼写不同，匹配不到。
- 手表端旧 `prompt_current` 在 `currentSessionId` 为空时回退 `sessions.firstOrNull()` → 把消息发到了错误/新建的会话（日志生成“记录语音训练与手表接入工作”新会话）。
- 旧 LLM 路径找不到已有会话时会调用 `session_new` 新建会话再 `prompt_current`。
- 旧手表只收到网关按工作区挑选的 8 个会话（`--dsh-session-limit 8`）；完整 DSH 有约 17 个非空非子代理会话（原始 60 条含子代理/空白）。

### 网关（PC 本地，`E:/肥鱼不乐园/Galaxy-Watch-App/tools/mock-gateway`）
- `dsh_bridge.py`：
  - 新增 `self.session_index`（全部非 subagent/blank 会话，≤60，字段 id/title/workspace/state/updated_at，顺序同 relay）。
  - 新增 `_focus_sessions`（最多 5）与 `ensure_session_visible(sid)`；`_poll_once` 在 8 条展示选择后追加 focus 会话并纳入 details/messages/缓存，不清缓存。
  - `refresh_once` state 带 `session_index`，并纳入 changed 判定。
- `server.py`：
  - `snapshot().payload` 增加 `session_index`；`apply_dsh_state` 总是更新目录（空/缺失不清空旧目录），目录变化会广播快照。
  - `watch.session`：对 sid 先 `ensure_session_visible` 并 `await dsh.async_refresh()`，再发快照、预加载历史；若 refresh 后仍不在真实 sessions 保留占位（`_watch_placeholders`，最多 5），真实行出现后自动替换。
- 协议测试（主代理直接 WebSocket）：连接本地网关收到 `sessions=8, session_index=17`，其中含 `RCV变声器工具音源调研`；发 `watch.session` 该 id 后快照包含该会话真实标题/工作区与 5 条消息。本地网关已由 keeper 重启加载（新 PID，日志 `DSH focus session: ...`）。
- 单测 `test_session_directory.py`（10 项）覆盖选择上限仍 8、focus 追加去重/最多 5、缓存保留、目录过滤/顺序/上限、仅目录变化、watch.session 打开隐藏会话、未知 id 占位保留与替换、mock 空目录。

### 手表端（`watch-app/...`）
- `AgentProtocol.kt`：`parseSessionIndex(payload)` 解析 `session_index`；缺字段返回 null（旧网关保留旧目录）。
- `AgentStore.kt`：新增 `sessionIndex` 列表与 `applySnapshot(..., newSessionIndex=null)`；新增 `directorySessions()` = 目录 + 实时 `sessions` 按 id 合并（实时覆盖）。
- `AgentClient.kt`：snapshot 时传入解析出的 session index。
- `AgentApp.kt`：
  - `watchContextProvider`：`sessions` 改自完整目录（最多 60 条，含 id/title/workspace/state/working/preview≤140/updated_at）；新增 `current_session = {id,title,workspace,messages:[最近 8 条 {role,text≤260,time}]}`（文本经 Markdown 清理）；并记录 `voice context sessions=<n> directory=<n> current_msgs=<n>`。
  - `resolveSessionTarget()`：按 id 精确 → 去口语尾巴/标点后的标题精确 → 双向包含（仅唯一命中）→ bigram+字符相似度模糊匹配（阈值 0.52，前二差距 <0.08 视为歧义返回 null）。不再猜第一个。
  - `session_open`：找到 → 若在展示列表则进入 SessionDetail；否则调用 `client.watchSession(id)` 并设 `pendingOpenSessionId`，快照包含该会话后自动导航；8s 超时 Toast。找不到 → `skipNextPrompt=true` + Toast，不改当前会话语义。
  - `prompt_current`：**删除 `currentSessionId.ifBlank { sessions.firstOrNull() }` 回退**；currentSessionId 为空直接拒绝并 Toast“请先打开要发送的会话”；发送到 id 后若不在列表则 `pendingOpenSessionId=id` 并 watchSession，避免 UI 弹回；紧邻失败 session_open 的 prompt_current 被跳过并记日志 `prompt_current skipped: preceding session_open failed`。
  - 其他动作重置失败标志，避免误吞后续独立 prompt。
- Debug-only：`DebugActionReceiver` 增加 `voice_ui_action --es json '{"action":...}'` 注入 UI 动作；`PhoneCallPreviewActivity` 预览通话字幕；`VoiceRuntime.debugEmitUiAction()`。

### 语音服务端（PCSERVER，`tools/mock-gateway`）
- `voice_actions.py`：
  - 新增 `VOLUME_STREAMS` 校验（前节）与更强的 `validate_watch_action`。
  - 会话目录匹配：`_find_sessions(query, context, limit)` 归一化（去空格/标点/口语尾巴）后按 id、标题精确/包含、关键词/字符相似度排序；`_find_session` 仅高置信唯一时返回。
  - “打开/进入/切到 X [会话]，然后/并/再/接着 + 跟它/他/她说、告诉他/她、通知它、发送、说、发消息给他说 + Y”整句解析：同时支持 它/他/她，支持不带“会话”两字；target 清洗掉“的那一个/那个/这个/会话/对话/的”等；唯一命中生成 `sequence:[session_open(id), prompt_current(text)]`，回复带实际标题；候选多个 → 列出最多 3 个（序号+标题+工作区）并追问、无 action；未找到（目录存在）→ 提示并给相近候选、无 action、**不新建、不发送**；目录为空 → 旧行为（action 带清洗后的 query）。
  - “给 X 发消息说 / 发消息： / 发消息 Y”→ sequence 或候选追问；含“新建/新开/创建/新会话”的语句不再被“打开已有会话”劫持（返回 None 交 LLM，session_new 守卫允许）。
  - 搜索会话（目录非空）→ 本地匹配列候选并追问，无 `session_search` action（旧目录空保留）；单句打开唯一 → `session_open(id)` 且结果带标题；进入 awaiting prompt（“要对它说什么？”）；搜索/查看内容不进入发送等待。
  - 候选/未找到追问返回 follow_up=True，方便电话模式直接接“第一个/第二个”。
- `voice_agent.py`：
  - prompt_ctx 保留完整 `sessions`（≤60，字段 id/title/workspace/state/preview≤80/updated_at≤19）与 `current_session`（最近 8 条消息 text≤220），不再截成 6 条；models/approvals 原裁剪保留。
  - `_run_tool(watch_action)` 增加 `session_new` 守卫：只有用户本轮原话含 新建/新开/创建/新会话/开个/建一个/建个/另开一个/新开一个 且含 会话/对话 时才允许；否则拒绝并提示改用 session_open(target=id)/追问。`prompt_current` 无 `session_id` 且同轮无 session_open 时也拒绝并提示先打开。
  - 系统提示/工具 schema/动作目录/few-shot 更新（见 `watch_persona.py`）：完整目录查找；多候选列出并追问；绝不用 session_new 代替打开；打开用精确 id；查看/检查先 open 再看 `current_session.messages`；发送前确认目标；电话模式允许最多念三个候选。
- `watch_persona.py`：新增“会话与消息（重要）”规则 6 条、POST_HISTORY 第 8 条、catalog/schema 更新、两个示例。
- PCSERVER 已上传并重启，备份 `.bak-session-20261230`；Hub 语音后端 `backend:true`。

### 验证
- 本地单测：`python -m unittest test_voice_actions test_watch_persona test_sherpa_asr test_incremental_sync test_session_directory` → **Ran 116 tests, OK (skipped=1)**（仅缺 `sherpa_onnx` 的集成测试跳过）。
- 真实解析抽查（带包含 `记录语音训练与手表接入工作`、`RCV变声器工具音源调研` 的目录）：
  - 用户原句 `打开 R V C 模型训练的那一个会话，跟他说，…` → 不再带错误 target；回复列出相近两条并问“是哪一个？”、无 action（不新建、不误发）。
  - `打开 RCV变声器工具音源调研，跟它说 测试一下`（以及带“会话”、然后告诉它、进入…并告诉它等）→ `sequence:[session_open(session-7b26f877), prompt_current("测试一下")]`。
  - `给RCV变声器工具音源调研发消息说 我晚点再看` → 同一 sequence；`找一下变声器的会话` → 候选追问无 action；`打开不存在的会话并告诉它 你好` → 无 action 提示；`在闲聊工作区中新建一个会话，告诉它 你好` → None 交 LLM。
- 真机（04:11–04:12，手表 `192.168.137.184:44173`，debug 版 APK 安装成功）：
  - 语音快速问答后日志 `voice context sessions=19 current= current_msgs=0 directory=19`，确认完整目录进入上下文（19 条非空会话）。
  - 注入失败序列：`session_open("绝对不存在的会话XYZ")` → `W WatchAgent: session_open not resolved ...`；紧随的 `prompt_current("TEST_SHOULD_NOT_SEND")` → `W WatchAgent: prompt_current skipped: preceding session_open failed`，未发送任何消息。
  - 网关侧用真实目录打开 `RCV变声器工具音源调研` 快照含 5 条消息已通过 WebSocket 脚本验证；打开隐藏会话“深岩银河崩溃排查”时网关日志出现 `DSH focus session: session-696375d3...` 与 `sessions=9`。
- 屏幕超时/常亮已恢复 `15000` / `0`。

## 4. 已知边界 / 后续
- 候选指代（“第一个/第二个”“打开它”）以及“新建…告诉它…”交 LLM + 守卫，不是确定性快路径；依赖模型在电话模式下一轮选择精确 id。
- “检查会话内容”依赖打开后下一轮手表上传 `current_session.messages`（最近 8 条）；更早历史未随语音上下文发送，需要翻页或后续扩展。
- 语音助手音量在旧版只是应用内 PCM 增益；后续已改用辅助功能驱动系统设置滑块，直接修改 `STREAM_ASSISTANT`（见 docs/104）。
- 闹钟与通知流在本表为别名（`STREAM_ALARM (aliased to: STREAM_NOTIFICATION)`），调其一同时影响另一个。
- 网关 `session_index` 变化会触发整包 snapshot，可能比之前更频繁；当前目录 17–19 条，开销可接受。
