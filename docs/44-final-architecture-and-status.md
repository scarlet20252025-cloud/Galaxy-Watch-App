# WatchAgent 最终架构与验收状态（2026-12-25 第 49 轮）

## 1. 最终架构（以用户后续指令为准）

```
手表（Galaxy Watch 7 / SM-L310 / Wear OS 7 / armeabi-v7a）
  ├─ WatchAgent (com.scarlet.watchagent)
  │    ├─ 本地 KWS：sherpa-onnx zipformer wenetspeech 3.3M int8（assets）+ WakeWordService(mic FGS)
  │    ├─ 悬挂球 VoiceOrbView（AGSL 液态玻璃，系统 overlay + 唤醒 wakelock；双击退出）
  │    ├─ VoiceController：AudioRecord 16k PCM16 + Silero VAD(512窗) + 本地预制 ACK "我在"
  │    ├─ 控制面 AgentClient：ws://127.0.0.1:8765/ws/agent（经 adb reverse 到本机网关）
  │    └─ AgentStore/AgentApp：会话/消息/审批/历史分页（加载更早消息）
  ├─ 语音 WebSocket：ws://10.13.24.1:8766/ws/voice（远程，不再用手表本地 TTS）
  └─ AgentConnectionService(FGS specialUse 保活控制面)

10.13.24.1（PCSERVER，语音模块，计划任务 WatchVoiceGateway，0.0.0.0:8766）
  ├─ SenseVoice int8 ASR（sherpa-onnx 2.0.4）
  ├─ 独立 VoiceAgent（无 DSH 依赖，自有 12 条记忆；云端 LLM
  │    aliyun-dfy / deepseek-v4.1-flash-1214，OpenAI-compatible；时间/天气/FollowUp 工具）
  ├─ sherpa-onnx VITS xiao_ya TTS，VOICE_TTS_PITCH=1.12 音高匹配 soft-child 参考
  └─ 服务端 PCM16 16k 回传（0.16–0.6s/句；预热门 1.5s）

本机 PC（控制面 + DSH 面板）
  ├─ dsh-relay（仓库内 tools/dsh-relay，vendored DING-HAO-RAN/dsh-watch MIT + /api/events SSE）
  ├─ dsh_bridge.py（--dsh-events：SSE 即时刷新；10s 兜底轮询；history.request → relay through=）
  └─ mock-gateway server.py 8765（/ws/agent 控制面；--tts-backend none）
```

## 2. 对原目标的验收清单

| 目标 | 状态 | 证据 |
|---|---|---|
| 1. 本地 KWS + 前台常驻/麦克风 FGS | ✅ 已实现并真机验证（默认关闭，设置页可开） | `docs/28-wakeword-kws.md`、`docs/42-wake-flow-e2e.md`；`WakeWordService` mic FGS 0x80；Dozing 下唤醒 22:05:11；阈值 0.25，gate 700；低电量 <10% 暂停 |
| 1. 误唤醒与耗电可接受 | ⚠️ 部分：防误唤醒（两次唤醒门控 + newStream 修复 + 阈值 0.25）已验证；耗电实测 KWS 5 分钟约 30–37mA（估 11–13h），未做整日/稳定放电 | `docs/38-kws-power-and-false-wake.md`；测试期间手表在无线充电，无法做长时间放电 |
| 1. 静默唤醒 | ❌ 未实现（仅调研 + shell UID 录音 PoC）；需要 Shizuku/系统权限 | `docs/40-silent-wake-research.md` |
| 2. 语音→真实 AI/DSH→回复 | ✅ 语音独立 VoiceAgent 真机跑通（ASR 0.13–0.34s、LLM 1.3–3s、TTS 0.16–0.6s）；DSH 语音闭环曾跑通（docs/28），后按用户要求解耦 | `docs/31`、`docs/32`、`docs/42`；22:01 唤醒→我在→指令→回复 |
| 2. 回复朗读 | ✅ 服务端 PCM 在手表 AudioTrack 播放；提前监听 + barge-in + follow_up 两轮已验证 | `docs/39`、`docs/42`；同 socket 复用修复 a8156284e2 |
| 3. TTS 轻量化/替代 Samsung | ✅ 已改为远端 sherpa xiao_ya（不在手表合成，Samsung TTS 非默认；手表自建 tts-engine 模块已弃用） | `docs/36`、`docs/39`；远端 TTS 0.16–0.6s |
| 3. 音色接近 soft-child | ⚠️ 仅音高匹配：参考 F0 333Hz、xiao_ya 294Hz → VOICE_TTS_PITCH 1.12（实测 323Hz）；不是声纹克隆，Qwen3-TTS 0.6B 无法上表/远端无可用 GPU | `docs/36` 2026-12-25 22:06 节 |
| 4. DSH 审批/发送/历史分页/事件推送 | ✅ 发送、历史分页、SSE 事件推送真机验证；审批转发代码路径已实现，但当前会话审批策略 never ask，未遇真实审批事件 | `docs/18`、`docs/41`、`docs/43`；发送测试“继续”/控制面测试会话 |
| 5. 真机安装/交互/性能/耗电验证 + 文档 | ✅/⚠️ 安装、UI、语音、KWS、事件、分页、TTS 均有真机记录；耗电仅 10 分钟 FGS 待机（5.06mA）与 KWS 5 分钟（30–37mA），未做整日验收；文档 docs/01–44 持续同步 | 见各 docs 与 `docs/data/` 截图 |

## 3. 本轮回归

- `python -m unittest test_dsh_voice test_voice_pipeline -v`（venv-sherpa）→ **Ran 20 tests ... OK**。
- `python test_voice_partial_ws.py` → `PASS partials: ['今天。','今天天气。','今天天气怎么样？']`、最终 transcript 与回复正常。
- 手表当前在**无线充电**（level 63%，Wireless powered true，status 2），故本轮不做放电测试。

## 4. 仍待完成 / 后续建议

1. 真正整日耗电验收：需要拔掉充电器、在稳定环境测 KWS 常驻 + 控制面 FGS 的 mA/小时与夜间 Dozing。
2. 静默唤醒：安装 Shizuku 并实现 shell UID 的 KWS user service（现有 `tools/deploy/TestRecorder.java` 仅录音 PoC），可绕开第三方麦克风 FGS 通知。
3. 更接近 soft-child 的音色：训练/蒸馏一个小型 VITS/Piper ONNX（需要数据与 4050 训练时间），或部署有 GPU 的远程 TTS；当前只是变调近似。
4. DSH 审批真实事件回归（需要临时把审批策略切到 ask，或用受控测试会话）；以及手表历史分页滚动位置保持。
5. 清理：`watch-app/tts-engine` 模块已弃用，可后续从 settings/仓库移除；docs/27 描述的手表本地 TTS 已被 docs/36/39 的远端方案取代。

## 5. 常用启动命令

```bash
# 本机中继（仓库内带 SSE）
node tools/dsh-relay/src/server.mjs --port 19390 --dsh-port 57823 --state-file E:/肥鱼不乐园/dsh-relay-state.json
# 本机控制面网关（DSH 事件推送 + 10s 兜底）
python tools/mock-gateway/server.py --port 8765 --voice-mode tts --tts-backend none \
  --dsh-relay http://127.0.0.1:19390 --dsh-token-file C:/Users/63526/.dsh-watch-relay-token \
  --dsh-session-limit 8 --dsh-poll-seconds 10 --dsh-events
# 手表
adb -s 192.168.137.184:<port> reverse tcp:8765 tcp:8765
# 远端语音网关：计划任务 WatchVoiceGateway（C:\Users\PCserver\watch-gateway\run-voice-server.cmd）
```
