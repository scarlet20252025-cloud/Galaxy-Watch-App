# 语音静音/恢复音量指令（2026-12-26 04:33）

睡前/需要安静时，用户可以直接说「静音」而不必说「音量调到 0」。在 `voice_actions.py` 的确定式
快路径里补充（不走 LLM）：

- `静音` / `闭嘴` / `别说话` / `安静` / `把声音关掉` / `关闭声音`
  → `{"action":"volume_set","target":"0"}`
- `取消静音` / `恢复声音` / `恢复音量` / `打开声音`
  → `{"action":"volume_set","target":"50"}`

手表端执行器（04:04 已改为作用于 `STREAM_ASSISTANT` 索引 11，04:22 已补
`MODIFY_AUDIO_SETTINGS` 权限）会把助手语音流调到 0 或约一半（15 级制下 50% ≈ 7~8 级）。

测试：`test_voice_actions.py::test_prompt_and_volume` 增补 3 条断言；全量 33 项测试通过。
已 scp 到远端 `C:\Users\PCserver\watch-gateway\tools\mock-gateway\voice_actions.py` 并重启
`WatchVoiceGateway`。

注意：`静音` 前不要与「关闭语音唤醒」混淆——后者已先被匹配为 `wakeword_off`；「关闭声音」不会匹配
唤醒词分支。恢复音量固定到 50%，不是恢复之前的音量值（未保存 mute 前音量）；如需精确恢复可在后续
版本记录 lastAssistantVolume。
