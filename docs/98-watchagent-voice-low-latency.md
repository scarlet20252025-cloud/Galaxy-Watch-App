# 98 · WatchAgent 语音极端低延迟改造（流式 TTS + 快速路径 + 短静音端点）

日期：2026-12-29 晚
目标（用户原话）：“各方面学习研究，激进一点也无所谓甚至从模型上下刀，让延迟最低最低最低”。

## 1. 结果总览

| 阶段 | 优化前（本日 18:40 左右实测） | 优化后（18:52–18:57 实测） |
|---|---|---|
| 固定指令（缓存命中） | 静音等待 1.3 s + ASR 0.1–0.2 s + 缓存 TTS 0 s | 静音等待 0.6 s（真机日志 `silence=700 ms`）+ ASR 0.08–0.2 s → **约 0.8–0.9 s 首声** |
| 天气类追问（无城市） | LLM 两次调用 2.99 s + TTS 整段 3.30 s；`end_to_reply=3.11 s`，`done=+6.3 s` | 确定性快速追问 `end_to_reply=0.28 s`（首轮）/`0.109 s`（缓存后）；Qwen 首块 `+1.27 s`，预热命中时 `+0.0 s` |
| 自由回复 TTS 首声 | 必须等 `voice.done`（实测 Qwen 全部 2.4–3.3 s） | 第一块 PCM 到达即播放（`reply → first_pcm` 约 **1.0–1.3 s**；缓存句 0 ms） |
| 自由回复 LLM | 无 keep-alive、系统提示 4,333 字、常触发第二次 LLM（2 次 ≈ 3 s） | keep-alive 连接、提示压到 2,998 字、上下文裁剪、request_follow_up 直接收尾；真机日志 `llm_calls=1 total=0.75–0.85 s`，`end_to_reply=0.83–1.10 s` |
| 语音端点检测 | `SILENCE_END_MS=1300` | `SILENCE_END_MS=600`；真机日志 `command endpoint: silence=700 ms`（100 ms 分块粒度） |

> 延迟是“用户说完 → 听到第一个字”的体感；文本 `voice.reply` 在 TTS 之前立即下发，因此表盘上的回复文字出现得更早（`end_to_reply` 即文字到达时间）。

## 2. 服务端流式 Qwen TTS（从“整段合成完再发”改为“边合成边发”）

### 2.1 helper：`tools/mock-gateway/coopanion_tts.py`

- 新增 `_stream_resampler(in_rate, out_rate=16000)`：有状态的 24 kHz→16 kHz 线性重采样（float32 缓冲 + 相位状态），不整段积压；`flush()` 输出尾部。
- 新增 `synth_stream(engine, text, request_id, emit)`：按 `model_speech_pieces` 分片调用 `engine.synthesize_stream`，回调里每得到一段 PCM16 就 `emit({"event":"chunk","pcm":base64...})`，结束时 `emit({"event":"done",...})`；错误时发送 `event=error`。协议 stdout 仍只写 JSONL，原生日志走 stderr。
- `--serve` 收到 `{"text":..., "stream": true}` 走流式；旧的整段请求/响应路径不变（兼容）。

### 2.2 pipeline：`tools/mock-gateway/voice_pipeline.py`

- 新增 `synth_coopanion_stream(text, runtime, on_pcm)`：在 `_qwen_lock` 下复用常驻 helper，逐行读取 JSON 响应，把 `chunk` 的 base64 PCM 解码后回调；返回总字节数。helper 异常会杀掉进程并把 `_qwen_proc` 置空，下一轮自动重启。
- 保留 `synth_coopanion_pcm`（整段）和 `synth_sherpa_pcm`（回退）。

### 2.3 网关：`tools/mock-gateway/server.py`

- 独立语音（`voice-agent`）分支：若 `tts_backend == "qwen"` 且有 `coopanion_runtime`，通过线程 + `asyncio.Queue` 在工作线程调用 `synth_coopanion_stream`，事件循环把每个 PCM chunk 切片成 3200 字节的二进制 WebSocket 帧立即 `writer.write + drain`；`voice.reply` 文本在 TTS 开始前已经下发。
- 若流式中途失败且 **尚未发出任何 PCM**，回退到 `synth_sherpa_pcm`；若已发出部分 PCM 则不混用音色，只记录错误并发送 `voice.done`。
- 日志追加 `first_pcm_s=%.2f`（相对 TTS 开始）。旧服务器/旧客户端兼容：若手表仍等 `voice.done` 再播，只是没用上首块提前播放，协议不变。

## 3. 手表端渐进播放：`VoiceController.kt`

- 新增 `LinkedBlockingQueue<ByteArray> playbackQueue`、`streamPlaybackStarted`、`streamInputEnded`、`replyHeaderReceived`、`streamBytesWritten`。
- `voice.reply`：重置流状态和一个回复的 `replyPcm`，停止上一段播放，`replyHeaderReceived=true`，`phase=PLAYING`。
- 二进制消息（`onMessage(webSocket, bytes)`）：除了照旧写入 `replyPcm`（用于 `buildEnvelope` 回声包络），当处于 PLAYING 且为回复时立即 `startStreamingPlaybackIfNeeded()` 并把该块放入队列。
- `startStreamingPlaybackIfNeeded()`：创建/复用 AudioTrack，启动 `reply-playback` 线程从队列取块，1600 字节一次写入；首次写块记录 `stream playback first chunk bytes=3200`；队列收到空哨兵且 `streamInputEnded` 后等待 `playbackHeadPosition` 排空，回调 `onPlaybackFinished()`。
- `voice.done` → `handleReplyDone()`：取出完整 `replyPcm` 调 `startEarlyListeningWithPlayback(pcm)` 开启下一轮续听/复用 socket，同时 `finishStreamingPlaybackInput()` 给流队列发结束哨兵；流式播放不会重新开始整段播放。若 socket 已消失或走了旧路径，仍调用 `startPlayback(pcm, env)`（兼容旧服务器整段包）。
- `startEarlyListeningWithPlayback` 在开始录音前就设置 `replyEnvelope=env`，并在 `streamPlaybackStarted` 为真时不调用 `startPlayback`，避免整段重播/双播。
- `releaseTrack/stopReplyPlayback` 关闭流队列、`playbackStop=true`，防止取消/断线时播放线程悬挂。
- `SILENCE_END_MS` 从 1300 调为 600 ms；VAD 仍为 Silero + 低能量保底（不改检测逻辑），避免把句子中间的正常停顿误判得太激进；如要再压 100–150 ms 可继续下调，但会提高截断风险。
- 日志：`AudioTrack ready...`、`stream playback first chunk bytes=...`、`stream playback finished bytes=...`。

## 4. 语音 Agent/LLM 侧激进优化（`voice_agent.py`、`watch_persona.py`）

1. **持久 HTTP/1.1 Keep-Alive**：`_post_chat` 改用 `http.client.HTTPSConnection` 保存 `_http_conn`，不再每次 `urllib.request.urlopen` 重新做 TLS 握手；连接被服务端空闲关闭时自动重连一次；HTTP 非 200 仍抛 `LLM HTTP ...`。
2. **`request_follow_up` 短路**：LLM 调用工具要求追问时，若该轮没有待执行的 `watch_action`，不再发起第二次 LLM 调用来“复述该怎么追问”，直接按意图生成短句（天气→“你在哪个城市呀？告诉我，我帮你查。”；时间/提醒/默认追问分别有固定短句），并返回 `follow_up=True`。原先一次天气追问需要 2 次 LLM（实测 `total=2.99s llm_calls=2`）。
3. **天气确定性快速路径**：`_fast_weather_reply(text)` 在进入 LLM 前识别天气/气温/下雨类问句：先在常见城市列表中匹配，或用“XX天气”正则提取（排除“今天/明天/现在”等）；有城市直接调 `_get_weather` 并返回；无城市直接返回上述追问，`follow_up=True`。不走 LLM。
4. **系统提示压缩**：`watch_persona.build_action_catalog` 从“每个动作逐条 desc/target/text/risk”改为按类别分组的紧凑清单，仍保留所有动作名、参数拼写和枚举（测试断言所有 `ALLOWED_ACTIONS` 都出现）；`build_system_prompt` 实测从 **4,333 字符 → 2,998 字符（-31%）**。
5. **上下文裁剪**：送入 LLM 的 `sessions` 只保留前 6 条（id/title/state/workspace），`models` 只保留前 8 条（provider/id/name），`approvals` 只保留前 3 条；其余字段（battery/charging/pending_approvals/running_sessions 等）保持不变。
6. **可缓存的短句预热**：`server.py` 的 `_prewarm_reply_cache()` 从 25 条增至 33 条，新增“你在哪个城市呀？告诉我，我帮你查。”“能再说具体一点吗？”“没听清呢，你再说一遍好吗？”“嗯？我没太听懂，能再说具体一点吗？”“好呀，确认啦。”“好的，已取消。”“好呀，我们重新开始。”“我是小腕呀，能陪你聊天，也能帮你操作手表。”；启动预热约 +8 句（每句约 1.5 s，后台继续，不阻塞监听，首次请求若撞上正在预热的一句最多等该句结束）。
7. **模型/运行时层调查**：
   - `libqwen.dll` 暴露的相关环境变量只有 `QWEN_CPU_THREADS`、`QWEN_TTS_ADAPTIVE_KV`、`QWEN_TTS_COMPACT_GRAPHS`、`QWEN_TTS_KV_CONTEXT`、`QWEN_TTS_STREAM_TEXT_EMBEDDING`（以及 ggml Vulkan 调试/后端变量），前四个优化项在 `native-runtime.json` 里均已启用（adaptiveKv/compactGraphs/streamTextEmbedding）；`native_engine.py` 的 `kvPrecision` 写死为 `FP32`，没有暴露 FP16 开关；未发现可安全打开的新推理加速开关。
   - P106 合成时已跑在 1835 MHz、80–91% 利用率、48–67 W（上限 75 W）、59–62 °C，接近该卡上限；软件侧已通过流式、缓存、提示/LLM调用缩减拿到主要收益。再降低首声只能：换更强 GPU、换更小/更快的 TTS（如 sherpa 回退音色）、或做 LLM token 流式 + 分句 TTS（较大改造，尚未做）。
   - 模型侧“下刀”实际落在调用层：把第二次 LLM 调用去掉、把天气/追问做成确定性路径、压缩提示与上下文、去掉重复 TLS 握手；没有改动 Qwen 权重/量化本身（该便携运行时是 speech-only Q8 锁定音色）。

## 5. 实测证据（2026-12-29）

### 5.1 服务器 `/ws/voice` 真客户端（`cmd_only.wav` = “今天天气怎么样？”）

- 优化前（18:44 流式已上、但快速追问未上）：`voice.transcript` 5.000 s → `voice.reply` 5.047 s → 第一帧 PCM 6.313 s → `voice.done` 8.297 s；`tts_total_s=3.25`，`reply_to_first=1.266 s`；日志 `VoiceAgent timing: total=2.99s llm_calls=2`，`end_to_reply=3.11s`，`first_pcm_s=1.31`。
- 快速路径上线后（18:52）：
  - 首轮：`end_t=1.766`，`voice.reply=2.047`（**end_to_reply=0.281 s**），首帧 PCM 3.344 s（**reply→first=1.297 s**，Qwen 首块），`done=5.313 s`；回复“你在哪个城市呀？告诉我，我帮你查。”，`follow_up=true`。
  - 第二轮（同一文本，缓存命中）：`end_to_reply=0.109 s`，首帧 PCM 与 `voice.reply` 同一时刻（**reply→first=0.0 s**），总 PCM 130,560 字节。
  - 33 条预热部署后终验（19:02）：`end_to_reply=0.25 s`，`reply→first=0.0 s`（PCM 与 `voice.done` 同 tick 到达，130,560 字节全部为缓存直出），`reply="你在哪个城市呀？告诉我，我帮你查。"`。
- 真机日志（18:57 轮，用户语音/回环测试）：
  - 手表：`command endpoint: silence=700 ms`；`voice.reply received follow_up=true` 18:57:08.704；`AudioTrack ready` 18:57:09.429；`stream playback first chunk bytes=3200` 18:57:09.458；`command audio source=6`（开始提前续听）18:57:11.518；`stream playback finished bytes=69120` 18:57:11.793。
  - 服务器：`voice standalone reply sent ... tts_s=1.99 first_pcm_s=1.31`；另一轮 `VoiceAgent timing: total=0.75s llm_calls=1 ...`，`end_to_reply=0.83s`，`first_pcm_s=1.26s`；长句轮 `llm=0.85s`，`end_to_reply=1.10s`，`first_pcm_s=1.03s`。
- 真机流式播放验证成功：旧整段包与新流式包均可工作；`stream playback first chunk` 到 `finished` 约 2.3 s（69120 字节=2.16 s 16k PCM），期间已经启动提前续听。

## 6. 调试/验证工具

- `watch-app/app/src/debug/java/com/scarlet/watchagent/debug/VoiceEchoService.kt` + `app/src/debug/assets/voice/cmd_only.wav`：debug-only 服务，用 AudioTrack 从表扬声器播放一段 16 kHz 指令音频，用来在没有真人在场时通过手表麦克风回环测试语音 WS/流式播放；`am startservice -n com.scarlet.watchagent/com.scarlet.watchagent.debug.VoiceEchoService` 触发（仅 debug APK 存在）。
- 本地 E2E 脚本临时文件已清理；验证命令模式见 docs/97 第 6 节。

## 7. 部署状态

- PCSERVER：`coopanion_tts.py`、`voice_pipeline.py`、`server.py`、`voice_agent.py`、`watch_persona.py` 已上传并重启 `WatchVoiceGateway`；本次流式/快速路径/提示压缩/KeepAlive 已生效（18:52–18:57 实测来自远端）。`server.py` 的 33 条预热列表已于 19:00 上传并重启；日志 `coopanion reply cache prewarmed: 33 phrases in 60.07s`，19:02 终验确认天气追问 PCM 与 `voice.reply` 同 tick 到达。
- 手表：流式播放 + 600 ms 端点 APK 已构建并安装（`lastUpdateTime=2026-12-29 18:45:41`）；debug 回环服务版本在 18:56 构建但未安装（不影响主功能）。真机 `stream playback first chunk/finished` 已确认。
- 代码尚未提交；待提交/推送（`git -c http.version=HTTP/1.1 push origin main`）。

## 8. 剩余瓶颈与下一步可选方向

| 环节 | 当前耗时（体感关键路径） | 可进一步做法 | 代价/风险 |
|---|---|---|---|
| 端点静音 | 600 ms 设定，实际约 700 ms | 降到 400–450 ms | 中文句中停顿 > 0.45 s 会被截断；误识别导致重说更慢 |
| ASR SenseVoice | 0.08–0.25 s | 已是 int8 本地；提升空间小 | 换更小模型收益 <0.1 s |
| LLM（自由回复） | 0.75–1.1 s（keep-alive+精简后） | 流式 token + 分句即时 TTS；进一步精简提示/历史 | 工程量大；分句 TTS 音色衔接需验证 |
| Qwen TTS 首块 | 1.0–1.3 s（P106，Q8） | 更强 GPU（RTX 4050 参考 RTF≈0.39）；或对自由回复改用 sherpa 超快音色；对高频句缓存 | 换 GPU 需硬件；sherpa 音色不同；已加 33 条预热缓存 |
| 传输/握手 | 公网 Hub + TLS/WS | 手表在校园网内可直连 `10.13.24.1:8766` 省公网跳数 | 仅内网有效；外网需公网 Hub |

“最低最低最低”是动态目标：当前主线已经从“说完到出声约 5–7 s”压到“固定指令约 0.8–0.9 s、缓存追问约 0.1–0.3 s、自由回复约 2–3 s（其中 Qwen 首块 1–1.3 s）”。若要继续强压自由回复，下一刀应选 **sherpa 快速音色**（音色会变）或 **流式 LLM+分句 TTS**（代码改造），而不是继续牺牲 VAD 静音。

## 9. 追加：LLM token 流式 + 分句即时 TTS（19:30 用户选定）

### 9.1 实现
- **VoiceAgent**（`tools/mock-gateway/voice_agent.py`）：
  - 新增 `_stream_chat(messages, tools, on_delta)`：OpenAI-compatible `stream: true` SSE 解析；累计 content 与按 index 拼接的 `tool_calls`；对 `on_delta` 逐 token 回调；流结束后 drain 响应，非 200 抛 `LLM HTTP ...`。
  - 新增 `_SentenceBuffer`：遇到 `。！？!?；;\n` 立即成句；没有强标点时，缓冲达到 10 字即尝试在最近逗号（位置≥4）处切出首从句；结束时 flush 剩余文本。阈值（10/4）集中在一处，可随时调回 16–24 以换取更连贯的语气但首声稍晚。
  - 新增 `reply_with_action_stream(..., on_sentence)`：复用 `reply_with_action` 主流程；LLM 循环里把 token 流送入 `_SentenceBuffer` 并调用 `on_sentence`；若有待执行 `watch_action` 或工具调用（可能覆盖最终回复），不把中间文本当作最终回复；快速指令/天气/确认/工具轮仍返回完整回复文本由服务端整段合成。
- **Server**（`tools/mock-gateway/server.py` 独立语音分支）：
  - 语音 agent 在工作线程运行，句事件与结果通过 `ev_q` 回传事件循环；TTS 在独立 `_tts_worker` 任务按句顺序合成并发送 16k PCM，**与 LLM 生成并行**。
  - 新协议（兼容旧客户端回退）：
    - 第一个分句：`{"type":"voice.reply","text":"<首句>","streaming":true,"follow_up":false}`；
    - 后续分句：`{"type":"voice.reply.append","delta":"<分句>"}`；
    - LLM 动作结果：`{"type":"voice.action","action":{...}}`（若首条 `voice.reply` 尚未发送，则动作仍直接放进 `voice.reply`，保持旧客户端兼容）；
    - 收尾：`{"type":"voice.done","follow_up":..., "text":"<完整回复>"}`。
  - 每句失败且该句尚未发出 PCM 时仍回退 sherpa；`tts_s` 为所有句子的总合成时间，`first_pcm_s` 相对第一句 TTS 开始时间；新增 `first_text_s`（voice.end→首句文本）。
- **Watch**（`watch-app/.../voice/VoiceController.kt`）：
  - 新增 `voice.reply.append`：累加 `lastReply` 并刷新 UI 文本（不重置播放状态、不会重启 PCM 流）；
  - 新增 `voice.action`：执行动作（与 `voice.reply.action` 同一路径）；
  - `voice.done`：更新 `follow_up` 与完整 `text`（若 append 后文本有差异），再走原有 `handleReplyDone()` 提前续听/流式播放收尾。

### 9.2 端到端实测（“请介绍一下你自己，你能做什么？”）
- 19:36（逗号阈值 24，回复 39 字）：transcript 3.25s；`voice.reply` 首句 4.704s（`first_text_s≈1.46s`）；首块 PCM 6.063s（`first_pcm_s=1.35s`）；2 句；done 10.907s；总 PCM 253,440 B（7.92s 音频）。
- 19:41（逗号阈值 10，回复 90 字）：`voice.end` 2.969s；transcript 3.203s（ASR 0.23s）；`voice.reply` 首短语 4.109s（`first_text_s=0.91s`，比 LLM 总耗时 1.33s 提前约 0.42s）；随后 `voice.reply.append` × 7 直到 4.484s；首块 PCM 5.437s（`first_pcm_s=1.32s`，相对 TTS 开始）；8 句；done 19.422s；总 PCM 606,720 B（18.96s 音频），TTS 总合成 15.31s；`VoiceAgent timing total=1.32s llm_calls=1`。
- 结论：自由回复的**文字**可提前 0.3–0.5s 出现，**首声**相对“等 LLM 完成再整段流式 TTS”节省约 0.2–0.6s；受当前人格≤35 字短回复限制，收益不会超过一个量级；Qwen 首块（1.0–1.3s）仍是最大单点。若允许更长回答，重叠收益会更大；逗号阈值降到 10 会让长回答分成 8 个短片段，语气连贯性可能比 24 阈值略差，可按听感调高。

### 9.3 对后续更换音色/声线的影响
- **架构上耦合很小**：LLM token 流、`_SentenceBuffer`、`voice.reply/append/action` 协议与手表播放都只面向“文本分句 → PCM 字节流”，不依赖 Qwen 或某个具体音色。换音色 = 换 `coopanion_tts.py`/`voice_pipeline.py` 的 TTS 后端或 runtime/voicepack，服务端流式接口与手表 APK 无需改。
- **需要一起改的只有**：`server.py` 的 TTS 分句 worker 若换非 Qwen 后端，目前该 worker 只对 qwen 走分块流式，其他后端会回退 `synth_tts_pcm`（整句整段）；仍可用，但要在新后端实现流式才保留“首块即播”。另外启动预热列表、缓存与音色 id 要在换音色/重启 helper 时重新生成（当前缓存是进程内内存，helper 重启即清空，不会串音色）。
- **音质影响**：分句是逐短语调用 TTS，每段之间没有前文的声学上下文；换到对上下文/韵律敏感的声线（如更长的情感模型、voice cloning 参考音频模型）时，短片段拼接可能更容易听出“分段感”。可把 `_SentenceBuffer` 阈值调高（如 16–24）、只按 `。！？` 强分句，或对具体音色关闭分句流式退回整段 TTS。Qwen3-TTS speech-only 的参考音色是 runtime 锁定的，换完整 voicepack 仍可沿用同一 helper 接口。

