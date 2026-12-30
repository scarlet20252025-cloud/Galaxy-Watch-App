# WatchAgent 电话模式：静默主动开口与相关控制补齐

日期：2026-12-30

## 1. 需求
- 电话模式长时间不说话后，语音助手要主动问话，或根据当时正在进行的话题继续主动提出话题。
- 继续检查并补齐电话模式相关控制。

## 2. 实现概览

### 2.1 手表端静默检测
`watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceController.kt`
- 新增 `phoneProactive` 状态（默认 true）及 `setPhoneProactive(enabled)`；`buildStartMessage()` 在电话模式把 `phone_proactive` 写入 voice.start 的 context。
- 电话模式聆听循环新增 `PHONE_IDLE_PROMPT_MS = 20_000L`：未检测到用户语音并且距离本轮聆听开始（或上一段 TTS 播放结束后的 `listenStart` 重置点）满 20 秒时，结束当前录音但不关闭连接，发送：
  `{"type":"voice.end","idle":true,"turn_id":...}`
- 收到服务端主动回复后仍走现有 `voice.reply`/PCM/`voice.done` 流程；播放结束自动重新进入电话聆听。
- 修复静音期间的计时/状态残留：`phoneMuted` 时清空 pre-roll、重置 `speechDetected/onsetStreak/lastVoiceAt` 与 `listenStart`，取消静音后重新开始 20 秒计时且不误发旧的半句语音。
- `phoneProactive=false` 或静音时不触发 idle 请求。

### 2.2 服务端主动开口
`tools/mock-gateway/server.py`
- `handle_voice()` 新增 `voice_idle_count`（每个语音连接独立）。
- `voice.end` 且 `idle=true`（要求 `voice_phone_mode`）：
  - 跳过 ASR（空 buffer），不把空闲回合当作用户话语。
  - 若 `context.phone_proactive == false`、没有 standalone `voice_agent`，或连续 idle 次数已达 3 → 不发 LLM/TTS，直接 `voice.done follow_up=true`，手表继续安静聆听。
  - 否则 `voice_idle_count += 1`，在 `_agent_worker` 中调用 `voice_agent.proactive_reply_stream(voice_context, on_sentence, voice_idle_count)`。
  - 任何真实可用用户转写都会把 `voice_idle_count` 归零；用户再次开口后主动搭话重新计数。
- 主动回复复用现有 `voice.reply` / 流式 PCM / `voice.done` 发送路径，电话模式 `follow_up` 恒为 true，因此播放完自动续听。

`tools/mock-gateway/voice_agent.py`
- 新增 `proactive_reply()` / `proactive_reply_stream()`：
  - 读取当前电话上下文与 `self.history` 最近 8 条，让模型顺着正在聊的话题自然追问/推进；没有明确话题时轻轻关心或抛出具体、轻松的话题；只输出一句 ≤25 字口语。
  - 把 `context.current_session` 最近 4 条消息（若有）带入精简上下文。
  - 特殊未完成状态优先提醒：待确认发会话、待确认设备操作、等待会话 prompt 时分别询问，不擅自执行。
  - 连续第三次及以上改为温柔确认对方是否还在/是否想结束，不催促。
  - 无 API key / LLM 异常时使用确定性中文兜底句；回复以 assistant 写入 `self.history`，下一轮用户接话可延续话题。
  - 清空本轮遗留的 `_pending_action(s)`，避免主动开口误触发动作。

### 2.3 相关控制补齐
- **电话界面第三按钮**：`PhoneCallScreen.kt` 增加「主动开 / 主动关」按钮（`auto` 图标），可在通话中一键开关主动搭话；`VoiceRuntime.setPhoneProactive()` 持久化到 `SharedPreferences("phone_settings")` 的 `proactive_enabled`，并同步到 `VoiceController`；通话重试/进入时自动套用。
- **语音指令**：`voice_actions.py` 新增 `phone_proactive_on` / `phone_proactive_off`：
  - “别主动搭话/不要主动找话题/停止主动问话” → `phone_proactive_off`；
  - “先安静一点/先别说话” → `phone_proactive_off`；
  - “可以主动一点/主动跟我聊/继续主动找话题/开启主动搭话” → `phone_proactive_on`。
  - 仅在 `context.phone_mode` 为真时由快速解析器识别，避免非电话场景误劫持。
  - `VoiceRuntime.onVoiceAction` 拦截这两个动作，不进入 DeviceController。
- **幂等进入电话模式**：已在电话模式时再说“进入电话模式/给小腕打电话”只把通话页带到前台，不再取消并重拨。
- **人格提示**：`watch_persona.py` 的 CORE_RULES 与电话模式 system prompt 增加主动开口和 `phone_proactive_on/off` 规则；`build_system_prompt` 在 `phone_mode` 下提示“静默触发不是新用户命令”。
- `PhoneCallPreviewActivity` 同步新参数。

## 3. 验证
- 静默单元测试（不触发语音/TTS）：
  `python -m unittest test_voice_actions test_watch_persona test_sherpa_asr test_session_directory test_incremental_sync`
  → **128 tests OK (skipped=1)**（新增 5 项 `PhoneModeProactiveTests` + 既有会话语音测试；跳过 1 个缺 `sherpa_onnx` 的集成测试）。
- `py_compile server.py voice_agent.py watch_persona.py voice_actions.py` 通过。
- 手表端构建：
  `cd watch-app && gradle --no-daemon :app:assembleDebug --console=plain` → `BUILD SUCCESSFUL in 1m`；APK `watch-app/app/build/outputs/apk/debug/app-debug.apk`。
- PCSERVER 已上传 `voice_agent.py`、`watch_persona.py`、`voice_actions.py`、`server.py` 并重启 `WatchVoiceGateway`；Hub `/health` 返回 `backend:true`，网关日志显示 `voice agent: standalone direct-LLM module enabled`、`33/33 phrases prewarmed`。
- **服务端 idle 协议无声验证**（2026-12-30 14:30，直连 `wss://10.13.24.1:8766/ws/voice`，仅收包不播放）：发送 `voice.start(phone=true)` + `voice.end(idle=true)` 后，1.34s 收到 `voice.reply="诶，你下午这会儿忙不忙呀？"`（`follow_up=true`），随后收到 80,000 字节 PCM 与 `voice.done`（5.62s），证明服务端主动开口链路、上下文、TTS 与续听标记正常。
- **真机安装与验证（2026-12-30 14:35–14:39，ADB `192.168.137.184:36001`）**：
  - 新 APK `app-debug.apk` 安装成功（`lastUpdateTime=2026-12-30 14:35:21`）。
  - 调试电话页面截图确认底部三个按钮「主动开 / 静音 / 挂断」不越界；真实电话页截图 `phone-proactive-live.png` 显示倒计时 00:29、字幕「诶，还在吗？要不要听听我随便说点啥？」与三按钮。
  - **静默 20 秒实测**：测试前先把系统 `STREAM_ASSISTANT` 音量设为 0，确保全程无声；启动电话模式后保持沉默，logcat 出现 `VoiceController: phone idle voice.end`（14:37:05.383），随后 `voice.reply received follow_up=true: 诶，还在吗？要不要听听我随便说点啥？`（14:37:07.804），证明 20 秒静默触发、服务端主动开口与续听均正常。
  - **主动开关实测**：点击「主动开」→ UI 变「主动关」，日志 `phone proactive set enabled=false` / `phone proactive=false`；保持安静 24 秒无任何 `phone idle` 或主动回复；再点击恢复「主动开」。
  - **静音按钮实测**：点击后 UI 变为「已静音」，再次点击恢复；随后返回键挂断回到 `MainActivity`。
  - 收尾已恢复：`STREAM_ASSISTANT` 调回 7/15（`volume_set 47` 后 `streamVolume:7`）、`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、回到 HOME。
- 带声音的语音/TTS 实测未做；真机验收在系统语音助手音量为 0 的条件下进行，其余为静默单元测试、构建、部署健康检查与无声协议收包。

## 4. 已知边界
- 电话模式静默 20 秒触发；连续主动开口最多 3 次，期间用户没有有效语音则不再主动发言，用户一开口即重置次数。
- 服务端无 `voice_agent` 或 `phone_proactive=false` 时保持安静聆听，不主动开口。
- 主动回复单次限制 ≤120 字符（超出则用确定性短句），避免 TTS 长句拖慢。
- 若主动开口时存在未完成的待确认动作/待发送消息，会优先询问该事项而不是开新话题。
