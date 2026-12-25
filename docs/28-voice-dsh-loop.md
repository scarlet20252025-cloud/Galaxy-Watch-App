# 语音转写 → 真实 DSH 会话 → 真实回复（服务器侧最小闭环）

日期：2026-12-25（第 17 轮）

## 1. 结论

网关（`tools/mock-gateway`）在 **DSH 模式**（启用 `--dsh-relay`）下，语音管线识别出用户文本后：

1. 把 Watch 端 `voice.start` 带来的 `session_id` 映射到真实 DSH 会话 id；
2. 通过中继 `POST /api/send` 把文本发给该会话（用户消息真实写入 DSH）；
3. 轮询 `GET /api/session?id=` 直到出现**新的**助手消息（或超时）；
4. 把助手回复文本作为 `voice.reply` 回传 Watch；**PC 端不合成音频**（`pcm=b""`），由手表本地 TTS 朗读；
5. 调用 `DshBridge.async_refresh()` 让 `/ws/agent` 控制面尽快广播快照。用户转写和助手回复都依赖真实 DSH 会话（由 bridge 每 3 秒轮询同步），不往本地 `messages` 写假消息。

非 DSH 模式（未启用 `--dsh-relay`）保持原 mock / 可选 LLM / SAPI / Qwen TTS / 回显行为，没有回归。

## 2. 会话 id 映射规则

DSH 模式下：

- Watch 会话列表里的 `sessions[].id` 就是真实 DSH 会话 id（`DshBridge._poll_once` 直接用 `s["id"]`，例如 `session-<uuid>` 或 `mnemon-...`）。
- 消息行 id 是 bridge 构造的 `dsh-<session_id>-<seq>`（`session_id` 是真实 DSH id，`seq` 来自中继 `/api/session` 的 `messages[].seq`）。
- 中继 `/api/session` 的消息项本身只有 `seq / role / text / time`，没有 `id`；`id` 只在网关快照里存在。

`DshVoiceLoop.resolve_session(requested)` 按以下顺序解析，返回 `(sid, how)`：

| 顺序 | 条件 | how |
|---|---|---|
| 1 | `requested` 精确等于当前 bridge 快照里的会话 id | `exact` |
| 2 | `requested` 是快照里某条消息的 `id`（`dsh-<sid>-<seq>`） | `message`（取该消息的 `session_id`） |
| 3 | `requested` 形如 `dsh-<sid>-<seq>` 且 `<seq>` 为数字，`<sid>` 是快照已知会话 | `message-prefix` |
| 4 | `requested` 精确等于中继 `/api/sessions` 全量列表里的 id（可能因 `--dsh-session-limit` 没进快照） | `relay-list` |
| 5 | 都没有命中 | `fallback`：取 bridge 快照第一个有 id 的会话；快照为空时取 `/api/sessions` 第一个非 `subagent`、非 `blank` 的会话 |
| 6 | 连回退会话也不存在 | `none`（语音返回“没有可用的 DSH 会话，语音未发送。”） |

`fallback` 和 `none` 都会写日志（`DSH voice: no session mapping ... fallback to ...` 等），便于排查手表的空/过期 `session_id`。

## 3. 改动文件与关键函数

| 文件 | 改动 |
|---|---|
| `tools/mock-gateway/dsh_voice.py`（新增） | `DshVoiceLoop`：`resolve_session`、`_baseline` / `_baseline_from_detail`、`_is_new_assistant`、`_wait_for_reply`、`_acquire` / `_release`、`turn` |
| `tools/mock-gateway/server.py` | 导入 `DshVoiceLoop` / `is_usable_transcript`；`Gateway.__init__` 新增 `dsh_reply_timeout`、`dsh_reply_poll` 和 `self.dsh_voice`；`handle_voice` 的 `voice.end` 增加 DSH 闭环分支；新增 `--dsh-reply-timeout`、`--dsh-reply-poll` 参数 |
| `tools/mock-gateway/voice_pipeline.py` | 新增 `is_usable_transcript(transcript, engine)`，拒绝未配置 ASR / 静音 / ASR 失败的中文括号占位文本，避免发进真实会话 |
| `tools/mock-gateway/dsh_bridge.py` | `DshRelayClient._request` 在异常时关闭 HTTPError 响应，消除测试中的 `ResourceWarning`（无行为变化） |
| `tools/mock-gateway/test_dsh_voice.py`（新增） | 13 个 stdlib-only 测试，使用本地假中继 HTTP 服务覆盖映射、回退、等待、超时、并发、基线失败、非 DSH 不回归 |
| `docs/28-voice-dsh-loop.md`（本文件） | 说明、验收命令、限制 |

`server.py` 的 DSH 分支要点：

- 仅 `voice_mode == "tts"` 时走 ASR → DSH；`echo` 模式保持原 mock 回显，不发 DSH。
- 转写通过 `is_usable_transcript` 校验；失败/占位文本直接回 `voice.reply` “没有识别到有效语音，未发送到 DSH。”，不调用 `/api/send`。
- `reply_text = await asyncio.to_thread(self.dsh_voice.turn, voice_session_id, transcript)`，等待期间不阻塞 asyncio 事件循环（`/ws/agent` 控制面仍可处理 hello/snapshot）。
- 发送 `voice.transcript` / `voice.reply` / `voice.done`，不发送任何二进制 PCM 帧，也不调用 `add_voice_messages`（避免和 bridge 快照重复）。
- 发送后 `async_refresh()` 失败只记日志，不影响 `voice.reply` 已经回传。

## 4. 等待真实回复与“旧消息不误判”

`DshVoiceLoop.turn` 的流程：

1. **发送前基线**：`GET /api/session?id=<sid>`，记录该页所有消息的最大数字 `seq`（`baseline.max_seq`）和消息指纹集合（`role|seq或time|text[:160]`）。基线取不到时重试一次；仍失败则**不发送**，回 `voice.reply` “无法读取 DSH 会话状态，语音未发送，请稍后再试。”，避免在没有基线的情况下把旧消息当成回复。
2. **发送**：`POST /api/send`，body `{"sessionId": sid, "text": transcript}`（中继默认 `mode=queue`）。
3. **轮询**：每 `--dsh-reply-poll` 秒（默认 1.0）`GET /api/session?id=<sid>`，只接受 `role` 为 `assistant` / `agent`、文本非空、且满足以下之一的消息：
   - 有数字 `seq` 且 `seq > baseline.max_seq`；或
   - 消息没有 `seq` 时，其指纹不在基线指纹集合里。
   - 基线中已有的旧助手消息（含 `seq <= baseline.max_seq` 的）一律忽略。
4. **成功**：返回新助手消息文本（多条新消息时取 seq 最大、最新的那条）。
5. **超时**：达到 `--dsh-reply-timeout`（默认 60 秒）仍无新回复，返回兜底文本：“已把语音发给 DSH，但 60 秒内没收到助手回复；请稍后在手表会话里查看。”并写日志。
6. **异常**：relay 发送失败返回“发送到 DSH 会话失败：…”，其他异常返回“语音处理失败：…”，保证 voice 连接仍能收到 `voice.reply` + `voice.done`。

备注：中继在 `/api/session` 返回的是最新一页（`messages` 已由 `normalizeMessages` 合并同一轮内的多条 assistant 事件、遇到 `turn/end` 或下一条用户消息才 flush）。所以等待期间没看到新 assistant 消息是正常现象，直到该轮结束才出现一条完整的新助手消息。

## 5. 并发规则

- `DshVoiceLoop` 用 `threading.Lock` 保护 `self._pending` 集合。
- `turn()` 在发送前 `_acquire(sid)`；同一会话已有等待中的 prompt 时，**立即**返回“这个会话的上一个语音请求还在等待 DSH 回复，请稍后再试。”，不会再次调用 `/api/send`。
- `finally: _release(sid)` 保证成功、超时、发送失败、异常都会释放。
- 不同会话可以同时等待（各自独立的 sid 锁；thread worker 并行）。
- 现有 `handle_voice` 每条语音连接串行处理 `voice.start → PCM → voice.end`；并发主要来自多个语音连接或同一会话连续快速说话。

## 6. 测试命令与实测结果

```powershell
cd E:\肥鱼不乐园\Galaxy-Watch-App\tools\mock-gateway
python -m unittest test_dsh_voice test_voice_pipeline -v
```

实测（2026-12-25 17:07，Python 3.14.8）：

```
Ran 18 tests in 3.589s

OK
```

其中 `test_dsh_voice` 13 个、原有 `test_voice_pipeline` 5 个。覆盖：

- `test_maps_exact_session_id_and_sends`：`session_id` 精确映射 → `/api/send` 到对应会话 → 等到新助手回复（含 Bearer token 检查）。
- `test_maps_bridge_message_id_to_real_session`：`dsh-<sid>-<seq>` 消息 id / 前缀反查真实 DSH 会话。
- `test_unknown_session_falls_back_to_available_session`：未知 `session_id` 回退 bridge 快照第一个可用会话并写日志。
- `test_fallback_uses_relay_list_when_bridge_snapshot_empty`：快照为空时从 `/api/sessions` 回退，跳过 `blank` / `subagent`。
- `test_waits_for_new_reply_and_ignores_old_messages`：发送后第一次 poll 仍只有旧助手消息（不返回），第二次才出现新回复 → 返回新回复。
- `test_reply_without_seq_uses_fingerprint`：无 `seq` 消息用指纹判定新回复。
- `test_timeout_returns_fallback_reply`：始终只有旧消息 → 等待到超时 → 兜底回复，且未把旧消息当回复。
- `test_same_session_concurrent_turn_is_rejected`：第一个 turn 等待中时，第二个同会话 turn 立即返回忙兜底，且 `/api/send` 只发生一次。
- `test_baseline_failure_does_not_send`：基线读取失败（重试一次后）不发送。
- `test_no_available_session_returns_fallback`：无可用会话回退文本。
- `test_usable_transcript_rejects_placeholders`：占位/失败转写不会被发送。
- `test_dsh_gateway_creates_voice_loop`、`test_non_dsh_gateway_keeps_mock_flow`：server.py 构造与 DSH / 非 DSH 兼容。

额外验证（临时脚本，不在仓库内，不连接真实 DSH 发送）：

- 用假中继启动真实 `server.Gateway`（`/ws/voice`）→ 替换 `transcribe` 返回“打开设置” → 收到 `voice.transcript` / `voice.reply`（假中继新助手回复）/ `voice.done`，**无二进制 PCM 帧**，假中继只收到一次 `/api/send`；第二次用占位转写时返回“没有识别到有效语音，未发送到 DSH。”且不再发送。结果 `E2E_OK`。
- 对真实中继只做只读检查（不调用 `/api/send`）：`/api/sessions` 当前 60 个会话、非 blank/非 subagent 10 个、bridge 取前 8 个；`resolve_session(真实首会话 id)` = `exact`，未知 id = `fallback` 且回退首会话，`dsh-<sid>-<seq>` 消息 id = `message` 且映射正确；`_baseline(首会话)` 成功（`messages=7`、`max_seq=6975`、`asOfSeq=6978`）。

## 7. 真实 DSH 模式启动 / 验收命令

不要杀主代理当前运行在 8765 的网关；先用新端口（如 8766）验证：

```powershell
cd E:\肥鱼不乐园\Galaxy-Watch-App
python tools/mock-gateway/server.py --port 8766 --voice-mode tts --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22 --tts-backend none --dsh-relay http://127.0.0.1:19390 --dsh-token-file C:/Users/63526/.dsh-watch-relay-token --dsh-session-limit 8 --dsh-poll-seconds 3 --dsh-reply-timeout 60 --dsh-reply-poll 1.0
```

启动日志应出现：

```
DSH initial state: sessions=8 approvals=0 messages=...
mock gateway listening ws://127.0.0.1:8766/ws/agent (voice-mode=tts, dsh=http://127.0.0.1:19390, reply-timeout=60.0s)
DSH bridge polling every 3.0s (limit=8 sessions)
```

手表端把服务器指向 `ws://127.0.0.1:8766`（或经端口转发）后，在会话详情页按住说话；网关日志应出现：

```
DSH voice: session '<sid>' -> <sid> (exact)
voice pipeline dsh=1 asr=vosk transcript='...' reply='...'
DSH sync: sessions=... messages=...
voice dsh reply sent transcript='...' reply='...'
```

手表收到 `voice.reply` 后用本地 sherpa-onnx TTS 朗读；会话里的用户/助手消息由 bridge 每 3 秒同步（并因 voice turn 结束时的 `async_refresh()` 提前广播一次）。

**真实真机验收（2026-12-25 17:20）**：通过中继 `/api/create` 新建隔离测试会话 `session-ff11e8d4-f8d3-4233-b857-4f0692886e38` 并发送初始化消息；在手表打开该会话按住说话（测试声源为电脑扬声器播放的 SAPI 语音“测试语音闭环”，仅作声源，不是产品 TTS 路径）。网关日志：`voice.end bytes=140800 duration=4.40s`、`DSH voice: session 'session-ff11e8d4-...' -> ... (exact)`、`voice pipeline dsh=1 asr=vosk transcript='放心 吧' reply='好的，有需要随时说。'`、`voice dsh reply sent ...`；测试会话消息为 user `放心 吧` / assistant `好的，有需要随时说。`；手表日志 `LocalTts: speak result=0 engine=com.k2fsa.sherpa.onnx.tts.engine text=好的，有需要随时说。`。ASR 把测试短语听成“放心吧”（Vosk 小模型误识别），但语音→真实 DSH→真实回复→手表本地 TTS 的完整闭环已跑通。

## 8. 遗留限制与风险

1. **`/api/send` 默认 `mode=queue`**：目标会话正在运行时，新语音 prompt 会排队，可能超过 60 秒才回复并触发超时兜底；超时后 DSH 仍可能稍后完成，bridge 快照会同步消息，但手表不会自动再收到第二次 `voice.reply`（需要再说话或手动查看）。
2. **长回复/Markdown**：`voice.reply` 原样返回助手全文，手表本地 TTS 会朗读 Markdown 符号且长文耗时较长；尚未做摘要/截断/去 Markdown。
3. **轮询开销**：等待期间每秒一次 `/api/session`；relay 在该请求中做 `session/projections`（便宜）并在 `asOfSeq` 变化时可能读取会话页（较重）。`--dsh-reply-poll` 可调大；与 bridge 的 3 秒轮询并存（只读并发，现有 `session.prompt` 也使用同样的 `async_refresh` 调用方式）。
4. **断线期间仍占锁**：手表在等待中离线时，worker 仍会等到超时（最多 `--dsh-reply-timeout` 秒）才释放该会话的 pending 锁；期间同会话新语音会收到忙兜底。
5. **超时边界**：基线只保留最新一页的 `max_seq`；若中继分页/seq 异常或新助手消息的 `seq` 不大于基线，则不会识别为回复，最终走超时兜底（不会误把旧消息发回）。无 `seq` 时依赖指纹（`role|seq或time|text[:160]`），文本前 160 字符完全相同的新旧消息可能被误判。
6. **空 `session_id`**：手表不在会话页或缓存了旧会话时，可能回退到 bridge 排序第一的可用会话；日志会记录 `fallback`，可能不是用户预期的会话。
7. **真实 DSH 发送验收**：2026-12-25 17:20 已在隔离测试会话 `session-ff11e8d4-f8d3-4233-b857-4f0692886e38` 完成真机全链路（语音转写→`/api/send`→真实助手回复→`voice.reply`→手表本地 sherpa TTS），未污染主会话；超时、长回复、并发排队等边缘情形仍需更多用例。
8. **`dsh_bridge.py` 仅做了异常响应关闭清理**；其原有的快照/delta/审批/发送逻辑未改。DSH 模式仍不启动 Mock 会话模拟。
