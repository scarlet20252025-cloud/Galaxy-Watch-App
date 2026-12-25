# 语音回复慢：耗时拆解与优化（2026-12-25 18:00）

用户反馈“回复生成太慢，检查耗时”。本轮给网关/手表加了阶段耗时日志并实测，结论是：
**可控管线约 2 秒，真正的大头是 DSH 执行工具调用（天气查询）的 16.4 秒；ASR 1.26 秒次之；
上一版 VAD 参数还会把 2 秒命令拖成 12 秒（已修）。**

## 1. 实测时间线（2026-12-25 18:00，测试会话 `session-ff11e8d4-...`）

| 阶段 | 手表/网关日志 | 耗时 |
|---|---|---|
| 唤醒词命中 | `18:00:17.981 WakeWordService: wake word: 你好小智` | — |
| 固定应答开始 | `18:00:18.005 LocalTts: utterance start` | ≈0.02s |
| 固定应答结束（“我在，请说。”） | `18:00:20.475 utterance done` | **2.47s**（固定语音） |
| 命令起说 | `18:00:21.823 command onset rms=636 preRoll=3` | 提示结束+200ms 后开麦 |
| 命令结束 | `18:00:24.326 command endpoint: silence=700 ms bytes=89600` | 录音 2.8s（含 0.65s 尾部静音） |
| Vosk ASR | 网关 `asr=1.26s` | **1.26s** |
| DSH 发送/等待 | `DSH voice timing baseline=0.03s send=0.13s wait=16.24s` | **16.40s** |
| 网关到手表回传 | `voice.end→reply 17.66s`；`voice.reply received 18:00:42.284` | ≈0.1s 网络 |
| 回复 TTS | `18:00:42.287 utterance start` | 回传后 **3ms** 即开始 |

同一测试会话里另外测得：

- **简单无工具提问**（“请只回复：好。”）经 relay 直接发送：**1.45s** 返回（send 0.12s）。
- 17:56 那次“今天天气怎么样”触发天气工具：**DSH wait = 7.88s**；18:00 同类问题触发定位+天气：
  **DSH wait = 16.40s**。DSH 会话消息时间也显示 user 18:00:25 → assistant 18:00:41，证明是 DSH
  自身的 Agent/工具耗时，不是中继或手表链路。
- 上一版（17:56）VAD `KEEP_RMS=220` 低于环境噪声，`silence` 永不到达，命令被迫顶到 `MAX=12s`
  才结束，把 ASR 拖到 **2.88s**；现在 `KEEP_RMS=320 / ONSET=550 / SILENCE=650ms / MAX=8s /
  NO_SPEECH=5s`，实测命令录音降到 **2.8s**，ASR 降到 **1.26s**。

## 2. 已做的优化

1. **VAD 阈值修正**（`VoiceController.kt`）：起说 550、维持 320、静音 650ms 结束、最长 8s、5s 无语音放弃；
   避免环境噪声把命令录音拖到 12s 上限。实测静音 700ms 正常收尾（`last_rms=174`）。
2. **回复优先发送**（`server.py`）：原来 `await dsh.async_refresh()` 在发送 `voice.reply` 之前，
   实测 refresh 约 0.10–0.11s；现改为 transcript/reply/done 先发，refresh 之后再做。
3. **DSH 回复轮询 0.3s**（`dsh_voice.py` / `server.py` 默认值、当前网关参数都改 0.3s；原 1.0s），
   最多省约 0.7s 检测延迟。
4. **计时打点**：
   - 网关：`voice timing wall=... asr=... dsh_wait=... end_to_reply=...`、`DSH voice timing baseline=... send=... wait=... total=...`、`post-reply refresh=...`；
   - 手表：`LocalTts utterance start/done`、`VoiceController voice.reply received`、`command onset rms=...`、`command endpoint: silence=... / max duration ...`、`vad rms=...`（每 1s 一条 debug）。
5. **TTS 文本清理**（`VoiceController.toSpeechText`）：朗读前移除 `**`、`#`、反引号、列表符号、Markdown 链接，
   避免把 Markdown 符号读出来；实测回复里长 Markdown 文本（162 字）仍会被完整朗读，TTS 播放本身可能 20s+。

## 3. 结论与下一步建议

- 语音回复的总延迟 ≈ **固定应答 2.5s（可接受）+ 录音尾部 0.65s + ASR 1.3s + DSH 耗时（1.5s 简单问题，
  工具调用 8–16s）+ TTS 首音 ~5ms**。
- 目前真正的慢点是 **DSH 工具调用**（天气查询本身/模型调用），不是网关或手表。若希望语音场景更快：
  1. 对语音请求在发送给 DSH 前加一句“语音速答，尽量少用工具/一两句话回答”，或配置专用的快速模型；
  2. 对天气这类工具，让 DSH 侧缩短工具链/缓存结果；
  3. 手表端可把尾部静音从 650ms 再压到 500ms（代价是话尾容易被截断），或改用更快的流式 ASR；
  4. TTS 对长回复只读前 2–3 句，其余显示在屏幕（需要产品确认，当前未截断）。

## 4. 当前仍未解决

- 工具型 DSH 请求 8–16s 是 DSH/模型/工具本身的耗时，语音网关层无法消除。
- 未对 TTS 实际播放完成耗时做系统性测量（只测到 `utterance start`；回复 162 字朗读时间很长）。
- 未接入流式 ASR/partial，只做整段 Vosk 识别。
