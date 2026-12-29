# 102 · WatchAgent「电话模式」——和小腕的连续流式语音通话

日期：2026-12-30

## 目标

在 WatchAgent 里新增一个叫「电话模式」的功能：点一下就能和语音模型**像打电话一样连续聊**，不再每一轮都喊唤醒词或重新点语音按钮。用户说完一句后，助手流式回复并自动重新开麦；说话时播放中的回复会被打断；界面是通话页（时长、状态、实时字幕、静音、挂断）。

## 交互与界面

- 首页操作行：`新建 / 电话 / 设置`（三个等宽按钮，电话按钮带 `call` 图标）。
- 也可以直接说：「进入电话模式」「打开电话模式」「给小腕打电话」「跟小腕通话」→ 服务端返回 `phone_mode_on`，手表打开通话页。
- 通话页 `PhoneCallScreen`：
  - 顶部「电话模式 · 00:12」通话计时和状态点；
  - 中间渐变发光通话球（随录音音量/说话状态脉动）+ 名字「小腕」+ 状态（正在接通… / 我在听… / 正在听你说… / 小腕正在想… / 小腕正在说… / 已静音 / 通话已断开）；
  - 字幕卡（48dp，约 3 行）：实时显示 ASR partial 或流式回复文本；**超过显示上限时从第一行开始平滑自动向上滚动**（约 20dp/秒，新消息先回到顶部停留约 300ms 再滚动；流式增长时继续平滑跟随，不再一下子跳到后半段）；固定高度避免整页跳动；
  - 底部：静音/已静音、挂断；出错时左侧变为「重试」。
  - 通话期间保持屏幕点亮（`keepScreenOn`，离开页面即清除）。
- 挂断：底部「挂断」按钮、系统返回手势、或者对着手表说「挂断」「结束通话」「退出电话模式」→ 服务端返回 `voice_close`，电话模式下直接结束通话回到首页。
- 电话模式期间隐藏原语音球浮窗（`VoiceUiState.phone=true`，`VoiceOverlayController` 与 App 内 fallback orb 都跳过），避免系统 overlay 盖住通话页。

## 协议（`/ws/voice`）

在原有协议上只增不改：

- 手表 → 服务端：
  - `voice.start` 增加 `"phone": true`（每轮复用同一 socket 时都带上；同时 `context.phone_mode=true`）。
  - 首轮、复用 early-listening 轮、无 PCM 续听轮都通过统一的 `buildStartMessage()` 构造，避免复用 socket 时丢失 context/phone。
- 服务端 → 手表：
  - 电话模式下 `voice.done.follow_up` 恒为 `true`（包括 LLM 返回 `follow_up=false`、噪声/静音跳过、异常兜底路径），`voice.reply` 首句的 `follow_up` 也按电话模式返回。
  - 正常流式回复仍是 `voice.reply` / `voice.reply.append` / `voice.action` / `voice.done` + 16k PCM16 二进制帧。
  - 电话模式提示词：`watch_persona.build_system_prompt(..., phone_mode=True)` 追加「像打电话一样自然口语地接话，回复尽量短（默认一句，通常不超过 20 个汉字），不要念列表、链接或 Markdown，不要催促用户，也不要主动结束通话」。
- 新增语音动作：`phone_mode_on`（进入电话模式）；`voice_close` 复用为挂断。
- 快速指令（`voice_actions.parse_fast_command`）：
  - 进入：进入/打开电话模式、电话模式、给小腕打电话/打个电话、跟/和小腕通话等 → `phone_mode_on`，回复「好呀，接通啦。」
  - 挂断：挂断/挂掉/挂断电话/结束通话/退出电话模式/不要打了等 → `voice_close`，回复「好呀，挂啦。」

## 手表端实现

- `VoiceController`：
  - 新增 `startPhoneCall()`：不播固定 ACK，直接连 `/ws/voice` 并进入 VAD 监听，首包就带 `phone=true`。
  - 内部 `phoneCall` 状态贯穿整通电话：
    - 每轮 `voice.reply` / `voice.done` 都强制视为需要续听；
    - 有 PCM 的回复照旧走流式 `AudioTrack` 首块即播，并在 `voice.done` 后复用同一 socket 进入 early listening；
    - 无 PCM（噪声/静音轮）时不再关闭 socket，而走 `startPhoneListening()` 复用同一连接重新监听；
    - 电话模式取消 `NO_SPEECH_TIMEOUT_MS`（原来 8s 无语音就退出），静置等待不会挂断；
    - 播放期间保持回声门控 + barge-in 检测：用户在 TTS 播放时开口会停止播放并继续当前录音，作为下一轮输入；
    - `setPhoneMuted()`：静音时录音线程丢弃麦克风帧、不触发 VAD/回声门控；取消静音后继续聆听；
    - 起始 VAD 增加最低能量门槛（Silero 命中且 `rms >= 240`），避免电话模式持续监听时被环境底噪误触发空轮次（实测底噪 `rms≈200` 的 Silero 抖动曾触发一次 2.7s 的空白录音）；
    - 异常断开时状态为 ERROR「通话已断开，点重试」，不会自动退出，等待用户重试或挂断。
  - `buildStartMessage()` 统一发送 `voice.start`（含 `phone` 与实时设备/像素天气 context），修复之前复用 socket 续听时丢掉 context 的问题。
- `VoiceRuntime`：
  - 新增 `phoneMode` / `phoneMuted` StateFlow；`startPhoneMode()`、`endPhoneMode()`、`retryPhoneMode()`、`setPhoneMuted()`。
  - 在 `onVoiceAction` 中拦截 `phone_mode_on`（自动拉起 MainActivity 并进入电话页）与电话模式下的 `voice_close`（直接挂断，不再下发给 UI 当普通关闭）。
  - 电话模式期间所有 `VoiceUiState` 都带 `phone=true`，并禁止生成主动提示文案，避免审批/任务提示混入通话字幕。
- `AgentApp`：
  - 首页三按钮行新增「电话」入口；权限未授予时先申请 RECORD_AUDIO，授权成功后直接进入电话模式。
  - 电话模式时跳过普通页面、主动横幅和 fallback orb，只渲染 `PhoneCallScreen`；启动时回退到 Home。
- `PhoneCallScreen.kt`：新文件，独立通话界面（见上）。

## 服务端实现

- `tools/mock-gateway/server.py`：
  - `handle_voice` 每个连接跟踪 `voice_phone_mode`；`voice.start` 有 `"phone"` 字段就更新（旧客户端不传则保持原值，新连接默认 False）。
  - 新增纯函数 `phone_follow_up(follow_up, phone_mode)`；standalone 分支统一用它强制电话模式 `follow_up=True`。
  - 在调用 voice agent 前确保 `voice_context["phone_mode"]=True`。
  - 日志各关键行追加 `phone=1/0`，保留原字段。
- `tools/mock-gateway/watch_persona.py`：`build_system_prompt` 末尾新增可选 `phone_mode` 参数；为 True 时追加电话模式简短口语提示，并把 `phone_mode_on` 放进动作目录。
- `tools/mock-gateway/voice_agent.py`：构造系统提示时传入 `phone_mode=bool(context["phone_mode"])`，不增加额外 LLM 调用。
- `tools/mock-gateway/voice_actions.py`：新增 `phone_mode_on` 白名单动作及电话模式进入/挂断快速指令。

## 验证

- 单元测试：`cd tools/mock-gateway && python -m unittest test_voice_actions test_watch_persona test_sherpa_asr` → **Ran 77 tests, OK (skipped=1)**（跳过的是需要 `sherpa_onnx` 的集成测试，环境未安装，与本次无关）；新增 5 个测试覆盖 `phone_mode_on` 注册、快速指令、强制续听纯函数、电话提示词与目录、VoiceAgent 注入 phone_mode。
- 构建：`gradle --no-daemon :app:assembleDebug --console=plain` → `BUILD SUCCESSFUL`；APK 安装到 `SM-L310` 成功。
- 真机（2026-12-30 03:06–03:12，手表 `192.168.137.184:44173`）：
  - 首页三按钮显示正常，点「电话」进入通话页；通话页截图 `E:/肥鱼不乐园/pixel-weather/phone-call-1.png`、`phone-call-loop-3.png`、`phone-call-loop-6.png`。
  - 用 debug-only `VoiceEchoService` 播放 `cmd_only.wav` 模拟说话：VAD 端点、ASR、LLM、GPT-SoVITS TTS、手表首块流式播放全部闭环；首轮后自动进入 early listening 并保持通话，无语音超时不再退出。
  - 服务器日志确认电话模式：`voice.start` 带 `"phone":true`，每轮 `follow_up=True phone=1`（即使 LLM 返回 follow_up=False 也被强制为 True），ASR ~0.06–0.13s、首文本 ~0.5–0.8s、首 PCM ~0.6–0.85s（GPT-SoVITS 缓存/worker 热态）。
  - 测试期间用户实际对表连续通话多轮（天气、追问、多轮闲聊），回合一一切换正常；说「挂断电话」触发 `voice_close`，电话页关闭，回到应用；日志出现 `voice action: {"action":"voice_close"}`。
  - 静音按钮在用户连续使用期间做过一次界面验证但未取得 `phone muted` 日志（点击时通话尚未建立），功能代码为简单标志位，后续可再真机点一次确认。
- PCSERVER 部署：
  - 上传前备份 `server.py.bak-phone-20261230`、`voice_actions.py.bak-phone-20261230`、`voice_agent.py.bak-phone-20261230`、`watch_persona.py.bak-phone-20261230`。
  - 四个文件上传并核对 sha256 与本地一致；`WatchGPTSovitsTTS` worker `/health` 为 `ok:true`；`schtasks /End` + `/Run WatchVoiceGateway` 后 Hub `https://39.108.93.52:10021/health` 返回 `backend:true`，日志连续出现 `phone=1` 轮次。

## 关键文件

- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/PhoneCallScreen.kt`（新增）
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt`
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/DeepSeaUi.kt`（新增 call/call_end/mic_off 图标映射）
- `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceController.kt`
- `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceRuntime.kt`
- `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceOverlayController.kt`
- `tools/mock-gateway/server.py`、`watch_persona.py`、`voice_agent.py`、`voice_actions.py` 及测试
- 手表端临时测试：`watch-app/app/src/debug/java/com/scarlet/watchagent/debug/VoiceEchoService.kt`（既有 debug 工具，不在 release 路径）

## 已知限制

- 电话模式只处理语音模型对话（含设备/会话动作）；不建立真实蜂窝/Wi-Fi 通话。
- TTS 仍按句合成（GPT-SoVITS worker 禁用流式解码），首音频延迟 0.6–0.9s 热态；长句仍会等整句合成再播。
- 挂断瞬间服务端仍可能把「挂断」回复的文本/音频发完；手表收到 `voice_close` 立即关闭 socket/播放，因此那句告别语不一定能听到。
- 来电/蓝牙音频路由切换、安静环境下持续监听功耗未来可继续评估；当前保持 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`。


## 追加（2026-12-30 03:30–03:35）：字幕自动滚动

- 用户反馈：电话模式字幕有显示上限，超过后只显示后面一半，要求超过上限时自动滚动。
- `PhoneCallScreen.kt` `CallCaptionCard`：
  - 高度 39dp → 48dp（约 3 行），整体排版压缩 orb/间距保持圆形适配。
  - 用 `ScrollState.animateScrollTo` 匀速滚动：新消息（与上一段不是前缀延伸）先 `scrollTo(0)`，停留 300ms 后按约 20dp/秒滚动到底；流式追加时从当前位置继续平滑滚动；`remaining = max - value` 控制时长，上限 15s。
  - 调试页 `PhoneCallPreviewActivity`（debug-only，支持 `--es mode long|stream|short`）用于不打电话也能复现长字幕滚动。
  - 真机连续截图（`E:/肥鱼不乐园/pixel-weather/scroll2-*.png`、`scroll-long-*.png`）验证：初始从顶部开始，中间经过中段，约 5s 后到达结尾；归档 `docs/data/watchagent-phone-scroll-top-20261230.png`、`watchagent-phone-scroll-mid-20261230.png`、`watchagent-phone-scroll-end-20261230.png`。
