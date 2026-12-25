# 独立语音模块：语音唤醒不经过 DSH（2026-12-25 18:10）

用户要求：“不走 dsh，语音唤醒走单独模块不关联 dsh，类似直接部署 agent”。按 DSHgo 那种
“独立模块/独立进程、PC 侧桥接 + 手表客户端”的思路，新增 `VoiceAgent` 直接调用
OpenAI 兼容模型，语音链路与 DSH 完全解耦；DSH 只保留为控制面会话面板（可不启用）。

## 1. 架构

```
手表 KWS 唤醒（sherpa-onnx，本地）
  → 固定应答“我在，请说。”（本地 TTS）
  → 能量 VAD 采集命令（不包含唤醒词/提示语）
  → /ws/voice（gateway）
  → VoiceAgent（独立模块，无 DSH import/无 relay 调用）
       ├─ 自有短期记忆（最近 12 条消息，进程内）
       ├─ 工具：get_current_time / get_weather(Open-Meteo)
       └─ 直接 POST OpenAI 兼容 /chat/completions（aliyun-dfy）
  → voice.reply 文本 → 手表本地 sherpa TTS 朗读
```

- 语音轮次**不写入 DSH 会话**，也不要求存在 DSH 会话；`/ws/agent` 控制面是否存在不影响语音。
- 网关新增 `--voice-agent`（启用独立语音模块）与 `--voice-agent-base-url` / `--voice-agent-model` /
  `--voice-agent-api-key` / `--voice-agent-credentials`。
- 默认模型：`deepseek-v4.1-flash-1214`（OpenAI 兼容 completions；
  base URL `https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`）。
  密钥优先取环境变量 `VOICE_AGENT_API_KEY`；否则从 `~/.dsh/.credentials.yaml` 读取
  `ALIYUN_DFY_API_KEY`（也可 `--voice-agent-credentials` 指定文件）。不把密钥写进仓库。
- 当前启动参数（本地开发）：

```
python tools/mock-gateway/server.py --port 8765 --voice-mode tts \
  --vosk-model C:/Users/63526/voice-models/vosk-model-small-cn-0.22 \
  --tts-backend none --voice-agent \
  --dsh-relay http://127.0.0.1:19390 \
  --dsh-token-file C:/Users/63526/.dsh-watch-relay-token \
  --dsh-session-limit 8 --dsh-poll-seconds 3 --dsh-reply-poll 0.3
```

  说明：这里保留 `--dsh-relay` 只是给首页控制面会话面板用；语音请求会优先走 `--voice-agent`
  分支，**不会**调用 DshVoiceLoop / `/api/send` / `/api/session`。如果不需要 DSH 会话面板，
  去掉 `--dsh-relay*` 参数即可，语音仍可独立工作。

## 2. VoiceAgent 模块（`tools/mock-gateway/voice_agent.py`）

- 类 `VoiceAgent`：
  - `reply(transcript, session_id="")`：不抛异常，失败返回中文兜底。
  - 工具循环最多 3 轮：支持模型返回 `tool_calls`，执行工具后回填 `role=tool` 再请求。
  - 工具：`get_current_time`（本机日期/星期/时间，0s）；`get_weather(city)`（Open-Meteo
    地理编码 + 当天天气，超时 8/10s）。
  - 记忆：`history` 最多 12 条消息；说“清空对话/重新开始/忘掉之前/新话题/清空记忆”会清空并回
    “好的，我们重新开始。”。
  - 系统提示：手表语音助手、简洁口语、1-3 句、不用 Markdown；当前本地时间注入 system。
- 单独可用：`python tools/mock-gateway/voice_agent.py --text "现在几点了？"`。

## 3. 计时与真机验收

**PC 直连（脚本）**
- “现在几点了？”：总 **2.06s**，2 次 LLM 调用，工具 0.00s；回答“现在手表显示是下午六点零八分……” 。
- “今天天气怎么样？我在广州”：总 **5.42s**，工具 3.90s（Open-Meteo 地理编码 0.86s + 预报较慢），
  2 次 LLM 调用；回答“广州现在阴天，十二度，体感九度左右……” 。

**真机（18:09，语音唤醒）**
- 18:09:41.356 `wake word: 你好小智` → 41.368 说“我在，请说。”→ 43.876 说完 →
  47.690 命令起说（rms=1058）→ 52.172 静音 701ms 结束（录音 4.8s）。
- 网关日志：
  - `voice.end bytes=153600 duration=4.80s`
  - `voice pipeline standalone transcript='非 天气 怎么样' reply='你想问哪个城市的天气？我刚才没听清，请再说一遍城市名。'`
  - `VoiceAgent timing: total=1.33s llm_calls=1 tool_time=0.00s`
  - `voice timing standalone asr=2.68s agent=1.33s end_to_reply=4.01s`
- 手表：18:09:56.564 `voice.reply received` → 56.569 `LocalTts utterance start`（约 5ms 后开始朗读）。
- **DSH 隔离验证**：测试会话 `session-ff11e8d4-...` 消息数语音前 18、语音后仍为 18，
  最后两条仍是“请只回复：好。”/“好。” —— 语音轮次没有写入 DSH。
- 延迟对比：同样“天气”类请求经 DSH 工具为 16.4s；独立 VoiceAgent 本句 end_to_reply 4.01s
  （ASR 2.68s + Agent 1.33s），PC 直连天气含工具 5.42s。ASR 的 Vosk 小模型把“今天天气怎么样”
  听成“非 天气 怎么样”，语音助手正常追问城市；识别准确率是下一步优化点。

## 4. 界面

- `AgentApp` 新增 `VoiceOverlay`：不在会话详情页时，语音回合进行中会在页面底部显示当前阶段、
  转写和回复摘要；语音结束自动消失。
- 会话详情页继续保留原有语音面板（手动按住说话也走同一个 `/ws/voice` 独立模块）。

## 5. 待办 / 后续

- 用更准的中文 ASR（sherpa-onnx 流式/离线模型或更大 Vosk 模型）替换当前小模型，降低误识别。
- 独立语音 UI 可进一步做成专属“语音助手”页面与历史，不再借用会话详情面板。
- 语音回复可做流式 TTS/句级播放，降低长回复等待；天气工具可缓存/换更快数据源。
- 当前浏览器/relay 的 DSH 控制面与语音无调用关系，后续可把语音网关拆成真正独立进程/端口。
