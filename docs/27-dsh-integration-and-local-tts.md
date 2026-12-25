# DSH 真实会话接入 + 手表本地 TTS + 10 分钟耗电基线（2026-12-25 第 16 轮）

## 1. DSH 接入（参考 DING-HAO-RAN/dsh-watch）

用户推荐 `https://github.com/DING-HAO-RAN/dsh-watch`。该项目的 Node 中继在本机可以正常跑：

```powershell
# 用 DING-HAO-RAN/dsh-watch 的 relay（已复制到 E:\肥鱼不乐园\reference-dsh-watch）
node relay/src/server.mjs --port 19390 --dsh-port 57823 --state-file E:/肥鱼不乐园/dsh-relay-state.json
```

- 本机 DSH GUI 在 `127.0.0.1:57823`（原始 HTTP 401 需签名 cookie）；中继读取
  `~/.dsh/.credentials.yaml` 自行签名，启动即连上 DSH：`可见会话 794 个`，事件流已连接。
- 中继 REST：`/api/pair`、`/api/sessions`、`/api/session?id=`、`/api/approvals`、`/api/approval`、
  `/api/send`、`/api/answer` 等；配对码打印在中继 stdout，配对后保存 token 到
  `~/.dsh-watch-relay-token`（本机实测 32 字符）。
- WatchAgent 网关新增 `tools/mock-gateway/dsh_bridge.py` 与参数：

```
--dsh-relay http://127.0.0.1:19390
--dsh-token-file C:/Users/63526/.dsh-watch-relay-token
--dsh-session-limit 8          # 默认 8；时间最靠前/运行中的真实会话
--dsh-poll-seconds 3
```

实现要点：

- 每 3 秒轮询 `/api/sessions`，取前 N 个非 blank/非 subagent 会话；并发取 `/api/session?id=`
  的 `messages`；`/api/approvals` 映射为 WatchAgent 的 approvals。
- DSH 的 `running` → `working`，有 pending approval → `waiting_approval`，否则 `idle`；标题、
  项目、模型/摘要、`updatedAt` 格式化后填入 WatchAgent 现有的 `sessions/approvals/messages`
  JSON 结构（通过现有 `/ws/agent` snapshot/delta 下发，手表端协议不改）。
- 手表发出的 `session.prompt` 转发到中继 `/api/send`；`approval.respond` 转发到
  `/api/approval`（`allowed-once`/`rejected`），随后刷新快照。DSH 模式下不启动 Mock 会话模拟。
- 真机验证：WatchAgent 首页显示 `8 会话 · 0 待审批`，第一条为当前真实 DSH 会话
  `便宜且支持ADB调试的手表`（运行中，预览为当前对话摘要），第二条 `上下文溢出后接管会话 (2)`
  等真实项目会话；网关日志显示 `DSH initial state: sessions=8 approvals=0 messages=52`，
  手表每次重连 `hello` 收到真实快照。
- 注意：测试时 `/api/approvals` 为空，审批回写路径已实现但尚未遇到真实审批事件；需要等
  DSH 侧出现一条待审批请求再验证。轮询模式在 DSH 繁忙时可能延迟几秒；后续可改为中继
  WebSocket 事件推送。
- 2026-12-25 19:58–20:00 真机验证控制面 prompt 发送闭环：通过中继 `POST /api/create`
  建立隔离测试会话 `session-07a1726d-51f8-4cc4-828d-00a749bdfa9b`（cwd `E:/肥鱼不乐园`），
  种子消息得到回复「就绪」后，手表首页出现真实会话「控制面发送测试就绪」（状态空闲）。
  打开该会话滚到底部，点「继续」；桥接把 `session.prompt` 转发到中继 `/api/send`，
  中继会话消息从 2 条变为 4 条（user「继续」+ assistant 回复“目前没有待续的进行中任务…”），
  手表会话详情同步显示该回复。证明**手表控制面 → 网关 → DSH 真实会话的发送与回传可用**。
  审批回写路径仍因当前 DSH 审批策略 never ask 未遇到真实审批事件，未做真机回归。

## 2. 手表本地 TTS（替代 Samsung TTS，电脑不再跑 TTS）

用户纠正：不要电脑端 TTS，要手表本地 TTS 替代 Samsung TTS。

- 网关已改为 `--tts-backend none`：语音请求只回 `voice.reply` 文本，不再合成音频（SAPI/Qwen
  代码保留为可选历史实现，默认不启动）。
- 在手表安装 sherpa-onnx 离线 TTS 引擎 APK（armv7，85.7MB）：
  `sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-piper-zh_CN-xiao_ya-medium.apk`
  → 包名 `com.k2fsa.sherpa.onnx.tts.engine`，语音模型为中文 `xiao_ya`；
- 系统默认 TTS 引擎切换：

```
adb shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine
```

- WatchAgent 新增 `LocalTts.kt`（Android `TextToSpeech`，`setLanguage(Locale.SIMPLIFIED_CHINESE)`、
  `setAudioAttributes(USAGE_ASSISTANT)`），在 `voice.reply` 时直接本地朗读文本；`VoiceController`
  仍在播放/录制时停止旧 TTS。Manifest 增加 `<queries>` 查询 `android.intent.action.TTS_SERVICE`
  （否则 Android 11+ 绑定不到第三方 TTS 引擎，系统仍回退 Samsung TTS）。
- 真机日志（16:51–16:53）：

```
TextToSpeech: Sucessfully bound to com.k2fsa.sherpa.onnx.tts.engine
LocalTts: TTS ready: engine=com.k2fsa.sherpa.onnx.tts.engine lang=0 voices=3
sherpa-onnx-tts-engine: text: 我已收到你的语音。这是本地服务器合成的语音回复。, engineSpeed: 1.0
LocalTts: speak result=0 engine=com.k2fsa.sherpa.onnx.tts.engine text=我已收到你的语音。...
```

- 结论：**本轮可用的是“手表本地 TTS + 小雅中文音色”**，不是 coopanion 的 Qwen 音色。
  coopanion-soft-voice 的 Qwen3-TTS 0.6B 约 1.1GB + Windows x64 Vulkan，无法在 32 位
  armeabi-v7a / 2GB 手表上运行；要把 `soft-child-design-2` 音色搬到手表，需离线训练小型模型
  （Piper/VITS/ONNX）或构建自定义 TTS 引擎，尚未完成。

## 3. 10 分钟灭屏待机耗电基线（第 15 轮，FGS 保活开启）

- 条件：电量 89%，未充电，灭屏 + Doze 待机，`AgentConnectionService` 前台服务保活并保持网关连接；
  16:27:19–16:37:23（604 秒）。
- 结果：`Charge counter` 253612 → 252760 µAh，**消耗 0.852 mAh**，平均 **5.06 mA**；
  `battery level 89% → 88%`；`dumpsys batterystats --charged` 显示
  `Time on battery 10m7s`，`screen off 9m22s`，`Estimated battery capacity 417 mAh`，
  `Discharge: 0.852 mAh`。按容量推算满功耗约 **1.22%/h**（纯待机 + FGS 连接，亮屏/语音另计）。
- 原始文件：`E:/肥鱼不乐园/battery-fgs-start.txt`、`battery-fgs-end.txt`、`battery-fgs-stats.txt`。
- 局限：单次 10 分钟样本，未做长时重复、未开 Wi-Fi ADB、未含语音/表盘交互；后续可做 1 小时+
  并分别测 FGS 开关差异。

## 4. 当前屏幕设置

为配合真机测试，`screen_off_timeout` 已设 1800000ms、`svc power stayon true`（用户要求先保持
亮屏）；测试完可恢复 15000ms。
