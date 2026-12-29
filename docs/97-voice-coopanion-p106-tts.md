# WatchAgent 语音接入 PCSERVER 本地 Qwen3-TTS（coopanion-local-voice 0.5.10 / P106-090）

2026-12-29 18:07–18:10。目标：把用户部署在 SSH 服务器 `10.13.24.1`（PCSERVER）上的本地语音模型接入手表语音助手，替换原来的 sherpa xiao_ya TTS。

## 1. 接入架构

```
手表 /ws/voice (PCM16 16k)
  → 公网 Hub :10021 → 本机 hub bridge → PCSERVER voice gateway :8766 (Python 3.14)
      ├─ SenseVoice ASR（原有）
      ├─ VoiceAgent / 小腕人格（原有）
      └─ TTS backend=qwen
           └─ D:\TTS\voice\python\python.exe (Python 3.12)
               coopanion_tts.py --runtime D:\TTS\voice --serve   （常驻子进程，模型常驻）
                  └─ coopanion_soft_voice.NativeEngine（Qwen3-TTS 0.6B Base Q8 speech-only）
                     Vulkan / NVIDIA P106-090（由 D:\TTS\voice\native-runtime.json 选中）
                  └─ 每句合成 24 kHz WAV → gateway wav_to_pcm16k 重采样为 16 kHz PCM16
                     → 3200 字节分帧发给手表
```

- 手表的语音播放路径本来就是“服务端 PCM16 16k → AudioTrack”，**不需要更新手表 APK**；只要远端网关切换 TTS 后端，手表下一次说话就会用新音色。
- 运行时目录保持 `D:\TTS\voice` 不动；语音网关目录 `C:\Users\PCserver\watch-gateway`。

## 2. 改动文件

### 本地仓库
- `tools/mock-gateway/coopanion_tts.py`：
  - `--serve` 模式在加载模型前把 `sys.stdout` 重定向到 `sys.stderr`，协议 JSON 走保存的 `protocol` 句柄。避免 native 库/日志输出污染按行解析的 JSON（否则 gateway 会把日志行当作响应）。
  - 仍保持常驻子进程：启动加载一次模型（约 3.5–4s，P106 首次还要编译 shader），之后复用。
- `tools/mock-gateway/voice_pipeline.py`：
  - `synth_tts_pcm(..., backend="qwen")` 失败时自动回退 `synth_sherpa_pcm`（只要 `sherpa_tts_model` 传了）；原 qwen 异常会记录一行并继续给出语音，避免一次显存/驱动异常让整轮语音无回复。
- `tools/mock-gateway/server.py`：
  - 在已有 sherpa 预热旁新增 qwen 启动预热：`synth_tts_pcm("小腕正在预热声音，马上就好啦。", backend="qwen", coopanion_runtime=..., sherpa_tts_model=...)`；成功日志 `coopanion TTS prewarmed in Xs`。这样第一轮真实对话不再承担模型加载 + shader 编译。

### 远端 PCSERVER
- 上传 `coopanion_tts.py`、`voice_pipeline.py`（之前远端只有 `_QWEN_HELPER` 引用但缺少 helper 文件）。
- `server.py` 加入同上的 qwen 预热块（保存原始为 `remote_server.py` 本地副本；远端直接覆盖）。
- `run-voice-server.cmd` 启动参数：
  - 原：`--tts-backend sherpa --sherpa-tts-model "C:\Users\PCserver\watch-gateway\models\xiao_ya"`
  - 现：`--tts-backend qwen --coopanion-runtime "D:\TTS\voice" --sherpa-tts-model "C:\Users\PCserver\watch-gateway\models\xiao_ya"`（保留 sherpa 模型路径用于回退）。
- 已 `schtasks /End /TN WatchVoiceGateway` → `/Run` 重启；日志：
  - `coopanion TTS prewarmed in 16.87s`
  - `mock gateway listening wss://0.0.0.0:8766/ws/agent (voice-mode=tts, voice-agent=standalone)`
  - `hub bridge: backend connected wss://39.108.93.52:10021/ws/voice-backend`
  - 公网 `https://39.108.93.52:10021/health`：`backend=true`。

## 3. 实测数字（2026-12-29 18:07–18:09）

### 3.1 持久 helper 三次合成（gateway 使用的真实 `synth_tts_pcm(backend="qwen")`）
| 次序 | 文本 | 字数 | 音频时长 | 合成耗时 | RTF |
|---|---|---:|---:|---:|---:|
| 1（含加载+首次 shader） | 小腕正在预热声音，马上就好啦。 | 15 | 2.88s | 6.88s | 2.39 |
| 2 | 好呀，打开啦。要对它说什么？ | 14 | 3.20s | 2.39s | 0.75 |
| 3 | 好，发过去啦。 | 7 | 1.68s | 1.38s | 0.82 |

（助手子进程保持常驻；第 1 次在网关启动预热里已吸收，用户实际只遇到类似 2–3 的速度。）

### 3.2 真实 `/ws/voice` 端到端（本地客户端 → `wss://10.13.24.1:8766/ws/voice` TLS + Bearer）
- 输入：`E:/肥鱼不乐园/cmd_only.wav`（“今天天气怎么样？”），16k PCM16 流式发送。
- 事件时间（从 voice.start 起）：
  - 0.56s `voice.partial: "今天。"`
  - 1.48s `voice.partial: "今天天气怎么样？"`
  - 3.84s `voice.transcript: "今天天气怎么样？"`
  - 3.88s `voice.reply: "你告诉我城市名，我马上帮你查天气呀。"`，`follow_up=true`
  - 6.75s 第一帧 PCM 到达，同时 `voice.done`；`pcm_bytes=112,640`（16k PCM16 = 3.52s 音频）
- 结论：ASR+小腕（LLM）在 3.88s 给文本，Qwen TTS 用约 2.87s 合成 3.52s 音频（RTF≈0.82）；整链路正常，语音内容与小腕短句人格一致。旧 sherpa 后端 TTS 仅 0.16–0.6s，Qwen 本地音色更慢，属于用延迟换音质；当前手表 `VoiceController` 会缓存整段 PCM 并在 `voice.done` 开播，因此文本出现后约 2.9s 才出声（若以后要低延迟，需要服务端流式 PCM + 手表边收边播，属后续优化）。

### 3.3 回退验证
- 以不存在的 runtime 调 `synth_tts_pcm("测试回退。", backend="qwen", coopanion_runtime="D:\does-not-exist", sherpa_tts_model=...)`：
  - 日志 `coopanion TTS failed (coopanion runtime dir not found: D:\does-not-exist); falling back to sherpa`
  - 返回 33,134 字节 PCM，耗时 1.27s → 回退有效。

## 4. 回滚

1. 把 `C:\Users\PCserver\watch-gateway\run-voice-server.cmd` 的 `--tts-backend qwen --coopanion-runtime "D:\TTS\voice"` 改回 `--tts-backend sherpa`；
2. `schtasks /End /TN WatchVoiceGateway` 再 `/Run`；
3. `D:\TTS\voice` 运行时文件未改动，可继续由 `coopanion_tts.py` 或 CLI `render` 单独验证。

## 5. 仍待/后续

- 手表目前 ADB/Wi‑Fi 离线（用户收尾时关闭了手表 Wi‑Fi），本轮是服务端接入与端到端 WS 验证，**尚未在手表真机上实际听新音色**；手表联网并唤醒即可验证。
- 若 Qwen 2.9s 的 TTS 等待体感过长：可后续实现服务端流式 PCM + 手表边收边播（或对短确认保留 sherpa/更短文本），需改 `server.py` 发送帧逻辑和 `VoiceController` 播放缓冲策略。
- 远端 `coopanion_tts.py` 异常/超时恢复：当前 helper 失败后 `_qwen_ensure` 会杀进程并下一轮重启；没有单独给 `readline` 设超时，若 runtime 卡死需重启 WatchVoiceGateway。
