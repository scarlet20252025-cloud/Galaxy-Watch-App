# 电话模式挂断：告别文字与朗读音频不一致修复（2026-12-30）

## 现象
用户反馈每次让助手主动挂断时，听到的 farewell 音频与期望告别不一致，像是“默认预设和实际说的内容冲突”。

## 根因
- `voice_agent.reply_with_action_stream()` 在 LLM token 流式输出时，只要 `_pending_actions` 还为空就把文本边生成边拆句发给 TTS。模型在挂断时常常**同一轮回复里先说一句告别，再附带 `watch_action(action=phone_hangup)` 的 tool_call**。
- 这句 pre-tool 告别已经被流式送出并开始合成/播放；`server.py` 收到后续最终结果时，因为 `first_reply_sent` 已为 true，只补发 `voice.action` 和 `voice.done(text=最终回复)`，**不再把工具返回后的最终告别文本送去 TTS**。
- 手表字幕用 `voice.done.text` 更新为最终回复，而耳朵听到的是 pre-tool 那一句，于是文本/音频/字幕互相冲突。

## 修复
1. `voice_agent.py`：在流式工具调用循环里记录本次 LLM 调用已流式发出的句子；若唯一的工具调用是 `watch_action(action=phone_hangup)` 且已有 pre-tool 句子，则**直接把已说出的告别作为最终答案返回**（`pre_tool_farewell=1`），不再发起第二次 LLM 调用，避免出现第二句不同意告别。若模型只发 tool_call 没有 pre-tool 文本，则仍走完整工具结果后的最终回复路径，此时最终回复会正常作为唯一 TTS 文本发送。
2. `voice_actions.py`：补齐电话模式确定性快路径挂断表达：`挂了吧`、`挂了拜拜`、`我挂了`、`不聊了拜拜`、`先这样吧` 等，直接返回固定告别 + `phone_hangup`，不再进入 LLM 工具分支。
3. `test_watch_persona.py`：新增流式 pre-tool 告别复用单元测试，覆盖 `watch_action(phone_hangup)`；快路径挂断断言扩展到上述口语表达。

## 验证
- 单测：`python -m unittest test_voice_actions test_watch_persona` → **109 tests OK**。
- PCSERVER 部署并重启 `WatchVoiceGateway`，`gptsovits reply cache prewarmed: 33/33`，Hub `/health` `backend: true`。
- PCSERVER 静默验证（不播放声音）：
  - `挂了拜拜`、`挂了吧` → 确定性快路径返回固定告别 + `phone_hangup`。
  - `你挂断吧，我困了`、`好了不聊了` → LLM 流式：`emitted == answer`（`same=True`），`llm_calls=1`，`pre_tool_farewell=1`，告别文本与 TTS 来源一致。
- 监听端的挂断延迟逻辑（等告别播完再提示音/挂断）沿用既有实现；本次仅修复服务端文本/音频不一致，无需重装手表 APK。

## 残余
- 通用其他工具（非 phone_hangup）如果模型在 tool_call 前先输出正文，仍可能出现 pre-tool 文本被流式发出的情况；当前靠提示词让模型先调用工具，后续可统一改成只在确认无 tool_calls 时流式发句。
