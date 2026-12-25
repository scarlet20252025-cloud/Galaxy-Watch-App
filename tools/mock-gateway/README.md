# WatchAgent 本机网关（mock-gateway）

本地 Python 标准库实现的 WebSocket 网关，既充当控制面（会话/审批/消息），也充当语音链路
（Vosk 中文 ASR → 回复生成 → Qwen3-TTS / Windows SAPI 合成 → PCM16 回传）。

## 文件

| 文件 | 说明 |
|---|---|
| `server.py` | 网关主程序：`/ws/agent` 控制面、`/ws/voice` 语音面、Mock 会话/审批模拟、CLI 参数 |
| `voice_pipeline.py` | 语音管线：Vosk 识别、LLM 调用（OpenAI 兼容）、SAPI/Qwen TTS 后端、WAV→PCM16 16k 重采样 |
| `coopanion_tts.py` | 由 coopanion-soft-voice 便携包 Python 运行的 Qwen3-TTS 辅助进程（长驻 JSON-lines） |
| `test_voice_pipeline.py` | 语音管线单元测试（`python test_voice_pipeline.py`） |

## 启动

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App
# 1) 默认 SAPI（Windows 中文 Huihui）
python tools/mock-gateway/server.py --port 8765 --voice-mode tts \
  --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22

# 2) Qwen3-TTS（coopanion-soft-voice 0.5.10 便携包，固定 soft-child-design-2 音色）
python tools/mock-gateway/server.py --port 8765 --voice-mode tts \
  --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22 \
  --tts-backend qwen \
  --coopanion-runtime "E:/MC/gpt/coopanion-soft-voice/.runtime/release-0.5.10-final/coopanion-local-voice-0.5.10-windows-x64"
```

LLM（可选，OpenAI 兼容）：

```bash
export WATCH_LLM_URL="http://127.0.0.1:8000/v1"   # base URL 或完整 /chat/completions
export WATCH_LLM_MODEL="your-model"
export WATCH_LLM_API_KEY="sk-..."                  # 可留空
# 也可用 --llm-url / --llm-model / --llm-api-key；命令行优先
```

不配置 LLM 时使用占位回复；配置后失败会自动回退占位回复并打印日志。

## 手表侧连接

1. 手表与电脑同一 Wi-Fi（或电脑热点），手表打开无线调试；
2. `adb connect <手表IP>:<端口>`；
3. `adb reverse tcp:8765 tcp:8765`（App 默认端点 `ws://127.0.0.1:8765/ws/agent`）；
4. 启动 WatchAgent；语音端点由约定自动推导为 `/ws/voice`。

## 协议摘要

- 控制面 `/ws/agent`：
  - 客户端 `hello {v, type, client, last_seq}`
  - 服务端 `snapshot {seq, payload:{sessions, approvals, messages}}`、`session.delta`、
    `approval.requested` / `approval.resolved`、`message.upsert`
  - 客户端 `approval.respond {client_msg_id, payload:{request_id, decision:"allow_once"|"deny"}}`、
    `session.prompt {client_msg_id, payload:{session_id, text}}`
- 语音面 `/ws/voice`：
  - 客户端文本 `voice.start {turn_id, session_id, format:"pcm16", sample_rate:16000, channels:1}` →
    二进制 PCM16 分片（3200 字节/100ms）→ 文本 `voice.end {turn_id}`
  - 服务端 `voice.ready`、`voice.transcript`、`voice.reply`、二进制 PCM16 音频、`voice.done`
  - 语音转写与回复会通过 `message.upsert` 写入会话消息流

## 真机相关注意

- Qwen3-TTS 便携包运行在 AMD 核显绑定下（`scripts/activate_portable.py --root .`）；首次合成长文本
  会有数秒延迟，重复语句命中 PCM 缓存；
- 0.5.10 便携包是 speech-only 固定音色版，不支持任意音色包；自定义音色需完整运行时；
- `VoiceController` 丢弃 <0.3 秒的录音，避免滚动误触产生短语音消息；
- 本网关仍是 Mock/本机自用实现：没有鉴权/TLS，请勿暴露到公网；正式部署需加配鉴权与 TLS。
