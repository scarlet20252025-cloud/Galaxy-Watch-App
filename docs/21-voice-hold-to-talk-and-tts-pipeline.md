# 按住说话 + 服务器侧 SAPI TTS 语音管线（2026-12-25 第 5 轮）

> 目标：把 [docs/20](20-voice-mvp-pcm.md) 的「点按切换 + Mock 回显」推进到 **按住说话** 交互，并把服务器侧从“回显音频”升级为“ASR 占位 → 生成回复文本 → **真实中文 TTS 合成** → PCM16 回传”。
> 结果：Android 侧代码已改并构建通过；服务器侧 TTS 管线已用 Python WebSocket 客户端自测通过。**手表真机复测未完成**：本轮晚些时候手表的无线调试端口 44357 拒绝连接，且 30000–49999 端口扫描不到开放端口（手表仍能 ping 通），需要重新打开手表的无线调试后再安装最新 APK 验证。

## 1. 交互：按住说话（press-and-hold）

- `VoiceController`：
  - 默认标签 `按住说话（16k PCM）`；录音中 `● 录音中 X.Xs · 松开停止`。
  - `start()` 在 IDLE/ERROR 时启动连接；`stop()` 现在支持：
    - `CONNECTING` 时松开：取消本次连接并回到 IDLE（避免快速点按后仍然开始录音）；
    - `RECORDING` 时松开：停止录音线程、发 `voice.end`、进入 `等待回复…`。
  - `onOpen` 检查 `stopRequested`，若用户在握手完成前已松开则直接关闭连接。
  - `post()` 在未提供新 transcript/reply 时**保留上一轮文本**，避免录音开始时旧 ASR/TTS 行消失导致列表重排、按钮位置跳动。
- `AgentApp.kt`：
  - 语音面板改用 `pointerInput(Unit) { detectTapGestures(onPress = { onVoiceHoldStart(); awaitRelease(); onVoiceHoldEnd() }) }`（替代点击切换）。
  - `onVoiceHoldStart`：已授权则 `voice.start()`；未授权则启动系统权限请求。授权结果回来只显示提示「麦克风已授权，请按住说话」，不自动开始录音。
  - 权限拒绝显示错误提示；随后再次按住可重新触发请求。
- 说明：在 `ScalingLazyColumn` 中，长按起始于语音面板且手指不移动会触发按住说话；从面板上开始的滚动手势可能短暂开始录音（后续可用更严格的指针处理优化）。

## 2. 服务器语音管线：`tools/mock-gateway/voice_pipeline.py`

新增纯 Python 标准库模块（不引入第三方依赖）：

| 步骤 | 实现 | 说明 |
|---|---|---|
| ASR（可选） | `transcribe(pcm16k, vosk_model_dir)` | 若传入 `--vosk-model <dir>` 且已安装 `vosk`，加载模型并识别；否则返回占位文本 `（未配置 ASR，收到 X 秒音频）` |
| 回复（LLM 占位） | `make_reply(transcript)` | 识别到文本则「我听到你说：…。这是本地服务器生成的回复。」；否则「我已收到你的语音。这是本地服务器合成的语音回复。」 |
| TTS（真实） | `synth_tts_pcm(text)` | 调 Windows SAPI（`System.Speech.Synthesis.SpeechSynthesizer`，中文语音 `Microsoft Huihui Desktop`）生成 WAV，再转为 **PCM16 16 kHz 单声道** 字节 |
| 发送 | `server.py /ws/voice` | `voice.transcript` → `voice.reply` → 二进制 PCM16 分块（3200 字节） → `voice.done` |

- `server.py` 新增参数：
  - `--voice-mode {tts,echo}`，默认 **tts**（`echo` 保留旧的回显模式用于对比/降级）；
  - `--vosk-model <dir>`（默认空，走 fallback ASR）。
- 若 TTS 失败：自动回退为回显录音并告知客户端（当前实现只在异常分支执行）。
- 该管线仍是 MVP：没有真实 LLM；ASR 只有在配置了 Vosk 中文模型时才是真识别；TTS 依赖 Windows 本机已安装 SAPI 中文语音。
- 本机环境：`python -m pip install --user vosk` 成功；但 Vosk 中文小模型（41.8MB）从 alphacephei 下载只有 ~20KB/s，本轮已取消，所以当前 ASR 为 fallback 占位。

## 3. 服务器侧自测（2026-12-25 14:53–14:56）

1. **独立 TTS 合成**（`python voice_pipeline.py "你好，我是手表助理。"`）：
   - 输出 `tts pcm bytes: 98834 seconds: 3.0885625`（PCM16 16k 单声道）；
   - 本机 SAPI 中文语音 `Microsoft Huihui Desktop | zh-CN` 可用；原始 WAV 为 22050Hz/1ch/16bit。
2. **完整 `/ws/voice` 自测**（Python 客户端，`--voice-mode tts`）：
   - 连接 `127.0.0.1:8765/ws/voice` → `101 Switching Protocols`；
   - 发 `voice.start` + 1 秒 PCM16（32000 字节）+ `voice.end`；
   - 收到文本事件：`voice.ready`、`voice.transcript`（占位：`（未配置 ASR，收到 1.0 秒音频）`）、`voice.reply`（`我已收到你的语音。这是本地服务器合成的语音回复。`）、`voice.done`；
   - 二进制音频总计 **200552 字节（≈6.27 秒）**（SAPI 合成回复语音 + 16k 重采样）；
   - 网关日志：`voice pipeline asr=fallback transcript=... reply=... pcm_bytes=200552`、`voice audio sent bytes=200552`。
   - （终端打印中文乱码只是 Windows 控制台编码显示问题，服务端日志中的 UTF-8 文本正确。）

## 4. 真机复测未完成（阻塞：手表无线调试端口关闭）

- 14:54 安装最新 APK 时 `adb` 报 `device '192.168.137.184:44357' not found`；之后：
  - `adb connect 192.168.137.184:44357` → `Connection refused`；
  - `adb mdns services` 仍缓存该端口，但 TCP 连接失败；
  - 扫描 192.168.137.184 的 30000–49999 端口与 5555 → 0 个开放端口；
  - 同时 `ping` 手表正常（可达，RTT 约 147–784ms），说明手表 Wi-Fi 在线，但**无线调试已关闭/未监听**（可能因熄屏/系统策略/重启）。
- 因此本轮**没有**在手表上验证按住说话和 SAPI TTS 回播。待用户重新打开手表的无线调试（并连回 PC 热点）后，需要：
  1. 重新 `adb connect <port>`；
  2. 安装最新 `app-debug.apk`、`pm grant ... RECORD_AUDIO`；
  3. 在会话详情底部按住语音面板 2–3 秒后松开，检查网关日志 `voice pipeline ...`、UI 的 ASR/TTS 文本、播放是否完成并回到 `按住说话（16k PCM）`。
- 注：`watch-app/app/build/outputs/apk/debug/app-debug.apk` 已包含最新的按住说话与 TTS 客户端代码（构建成功），但手表上当前安装的是上一轮版本。

## 5. 下一步

1. 恢复无线调试，完成按住说话 + TTS 回播的真机验证；复测“保留旧文本”布局修复。
2. ASR：补 Vosk 中文模型（或换更快镜像/更小模型/其它离线 ASR），或接入用户的自建 ASR 服务；区分 `asr.partial` 与最终 `transcript`。
3. LLM：把 `make_reply` 换成真实 LLM（OpenAI 兼容或自建），保留文本事件协议。
4. Opus 编码、AEC/barge-in、语音结果写入会话消息。

## 6. 第 6 轮补充：真实 Vosk 中文 ASR + 语音消息回填（2026-12-25 15:00–15:02）

- **Vosk 中文小模型下载完成并可用**：`vosk-model-small-cn-0.22`（43,898,754 字节 zip）通过 16 路 Range 并发下载完成（198 秒，均速约 220 KB/s；单连接只有 ~20 KB/s），解压到 `E:/肥鱼不乐园/voice-models/vosk-model-small-cn-0.22`。
- **路径坑**：Vosk 在 Windows 上不接受非 ASCII 模型路径；直接用 `E:/肥鱼不乐园/...` 报 `Failed to create a model` / `Folder does not contain model files`。复制到 `C:/Users/63526/voice-models/vosk-model-small-cn-0.22` 后正常。服务启动需传 ASCII 路径：
  ```bash
  python tools/mock-gateway/server.py --port 8765 --voice-mode tts \
    --vosk-model "C:/Users/63526/voice-models/vosk-model-small-cn-0.22"
  ```
- **单测 ASR**：用 Windows SAPI 生成「帮我打开手表的设置，看看还有多少电量。」（4.9 秒 PCM），Vosk 识别为 `帮 我 打开 手表 的 设计 看看 还有 多少 天 电量`（"设置"→"设计"、"多少"→"多少 天"，小模型有少量错字但可理解）；`make_reply` 生成回复「我听到你说：…。这是本地服务器生成的回复。」（仍为占位 LLM）。
- **完整 `/ws/voice` 自测（Vosk + 占位 LLM + SAPI TTS）**：
  - 输入 4.9 秒中文语音（156,874 字节 PCM16）；
  - 事件：`voice.ready` → `voice.transcript`（Vosk 识别文本）→ `voice.reply` → `voice.done`；
  - 回传 TTS 音频 **317,146 字节（≈9.91 秒）**；
  - 同时控制面收到两条 `message.upsert`（s1 user `🎤 帮 我 打开 手表 的 设计 看看 还有 多少 天 电量`、s1 agent 回复文本），以及 `session.delta`（state=idle）。
- **语音消息回填实现**：
  - `VoiceController.start(sessionId)` 把 `session_id` 放进 `voice.start` 的 JSON；
  - `server.py` 在 voice 完成后调用 `add_voice_messages()`，把用户转写与助手回复追加到 `messages`，并向控制面广播 `message.upsert` ×2 + `session.delta`；
  - 手表 App 下次运行时会在会话详情中看到语音交换（当前已构建；待设备恢复后真机验证）。
- **仍未解决**：手表无线调试端口 44357 仍拒绝连接（扫描 30000–49999 无开放端口，ping 正常）；因此第 5、6 轮的客户端改动尚未安装到手表上做真机复测。Vosk 模型与 TTS 均只在电脑服务器侧验证。
- **已知限制**：LLM 仍是占位回复；Vosk 小模型有错字、没有 partial 结果；语音消息目前由 Mock 网关写入，真实网关需在 ASR/LLM 完成后做同样广播。

## 7. 第 7 轮补充：可插拔 LLM 接口与单元测试（2026-12-25 15:03）

- `voice_pipeline.make_reply(transcript, llm_url="", llm_api_key="", llm_model="gpt-4o-mini")` 支持 **OpenAI 兼容** `/chat/completions`（传 base URL 或完整 URL 均可）：
  - 有 `llm_url` 时用 `urllib` POST（system 提示「你是一个手表语音助手，请用简短中文回复。」），读取 `choices[0].message.content`；
  - 请求失败/无 `llm_url` 时回退到本地占位回复；
  - `server.py` 新增 `--llm-url`、`--llm-model`、`--llm-api-key` 参数，管线日志标记 `llm=<model>` 或 `llm=placeholder`。
  - 目前只用本地 Mock HTTP 服务验证过接口格式，未对真实 LLM 服务联调（用户自建 LLM 接入时配好 URL/key 即可）。
- 新增 `tools/mock-gateway/test_voice_pipeline.py`（标准库 unittest）：
  - WAV→PCM16 16k 降采样；
  - 占位回复；
  - OpenAI 兼容接口在本地 Mock HTTP 服务下的请求/解析；
  - LLM 失败回退；
  - 未配置模型时 ASR 回退文本。
  - 运行结果：`Ran 5 tests in 2.6s — OK`。
- 15:03 再次检查手表 ADB：`adb connect 192.168.137.184:44357` 仍 Connection refused，`adb devices` 为空；手表仍 ping 通。真机复测继续阻塞，等待重新打开无线调试。

## 8. 第 8 轮：Vosk + OpenAI 兼容 LLM + SAPI TTS 完整链路联调（2026-12-25 15:05）

- 启动本地 Mock LLM HTTP 服务（`127.0.0.1:18080/v1/chat/completions`），网关以以下参数启动：
  ```bash
  python tools/mock-gateway/server.py --port 8765 --voice-mode tts \
    --vosk-model "C:/Users/63526/voice-models/vosk-model-small-cn-0.22" \
    --llm-url "http://127.0.0.1:18080/v1" --llm-model mock-llm --llm-api-key test
  ```
- 用 SAPI 生成 2.94 秒中文语音「帮我看看现在几点了。」作为 `/ws/voice` 输入：
  - Vosk 识别：`帮 我 看看 现在 几点 了`（正确）；
  - LLM（Mock HTTP 服务）回复：`好的，收到：帮 我 看看 现在 几点 了。这是 Mock LLM 的回复。`；
  - 管线总延迟（`voice.end` → `voice.transcript/reply/done`，含首次加载 Vosk 模型与 SAPI 合成）：**4.49 秒**；
  - 回复 TTS 音频 **244,062 字节（≈7.63 秒）**；
  - 控制面收到 `message.upsert`（s2 user `🎤 帮 我 看看 现在 几点 了`、s2 agent 上述回复）。
- 第二次请求（1 秒静音 PCM，Vosk/模型已缓存）：`voice.end` → 回复完成 **3.29 秒**（识别结果为空，回退为占位文本；Mock LLM 仍生成回复，TTS 回传 312,360 字节 ≈9.76 秒）。
- 说明：以上是服务器侧完整链路，**真实 LLM 仍为 Mock HTTP 服务**；换成真实 OpenAI 兼容服务只需改 `--llm-url/--llm-model/--llm-api-key`。手表端真机复测仍因无线调试关闭未完成（15:04 端口仍不可达）。
