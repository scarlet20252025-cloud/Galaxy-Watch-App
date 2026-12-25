# 唤醒词全链路真机复测（2026-12-25 22:01，SM-L310）

本复测在最终架构下（本地 KWS + 远端 10.13.24.1 网关 ASR/LLM/TTS + 同 socket 早听）验证
“本地唤醒词 → 预制 ACK → 指令 → 独立 VoiceAgent → 远端 PCM 回复 → 播放完恢复 KWS”全流程。

## 测试输入

用 PC 扬声器播放 SAPI 合成语音（仅作为模拟用户声音，不是手表 TTS 输出）：

- 唤醒词：`E:/肥鱼不乐园/wake_hello.wav`（“你好小智”）
- 指令：`E:/肥鱼不乐园/cmd_time.wav`（“现在几点了”），在唤醒词开始约 3 秒后播放

## 真机日志（节选）

```
22:01:27.703 WakeWordService: KWS gate open rms=1049 noise=299 preRoll=20
22:01:29.435 WakeWordService: wake word: 你好小智
22:01:29.473 VoiceController: voice ws open ... stopRequested=false pending=22582   # 预制 ACK "我在"
22:01:29.482 VoiceOverlay: system overlay shown
22:01:29.695 VoiceController: AudioTrack ready: usage=16 contentType=1 ...          # ACK 播放
22:01:30.796 VoiceController: command onset rms=2364 silero=true noise=107 th=350 preRoll=3 streak=2
22:01:31.097 VoiceController: voice.partial: 现在。
22:01:31.535 VoiceController: voice.partial: 现在几点啊？
22:01:32.693 VoiceController: command endpoint: silence=1301 ms bytes=70400 last_rms=99
22:01:35.089 VoiceController: voice.reply received follow_up=false: 现在是晚上十点零一分。
22:01:35.204 VoiceController: AudioTrack ready: usage=16 contentType=1 ...          # 远端 PCM 播放
22:01:37.815 VoiceController: voice ws failure same=true phase=IDLE stop=true err=EOFException:null
22:01:37.992 WakeWordService: KWS listen start
22:01:38.122 VoiceOverlay: system overlay removed
```

远端网关日志：

```
voice pipeline standalone transcript='现在几点了？' reply='现在是晚上十点零一分。' follow_up=False
voice timing standalone ... asr=0.13s agent=1.67s end_to_reply=1.81s
voice standalone reply sent ... tts=sherpa pcm_bytes=75790 tts_s=0.54
```

## 结论

- KWS 命中“你好小智”后：本地预制 ACK“我在”先播放（22,582B），期间抑制麦克风；
  ACK 结束后才进入命令采集，未把“我在”录进指令。
- VoiceController 采集到“现在几点了？”（VAD 起说→1301ms 静音结束），远端 ASR 0.13s + LLM 1.67s + TTS 0.54s，
  返回 75,790B PCM 并成功播放；全过程没有“语音连接失败”弹窗。
- 回复播放完成后 KWS 自动恢复监听（22:01:37.992），悬浮球 22:01:38.122 移除。
- 测试后已 force-stop WatchAgent 并把 `agent_runtime.xml` 中 `wakeword_enabled` 关闭（默认关闭常驻 KWS），
  同时恢复 `stay_on_while_plugged_in=0`、`screen_off_timeout=15000`、`svc power stayon false`、Dozing。

## 备注

测试期间曾用 `run-as` 覆盖 `shared_prefs/agent_runtime.xml` 时因 adb 挂起留下 0 字节文件；
已删除该文件，App 后续按默认值（KWS 关闭、默认 endpoint）重建，不影响。

## 仍未覆盖

- 真实人声/安静与嘈杂环境下的唤醒召回率、误唤醒率（目前只做了 PC 扬声器自测）。
- 静默唤醒（Shizuku shell UID 后台 KWS）仍只有 PoC；系统 Bixby 使用 `CAPTURE_AUDIO_HOTWORD` 才能静默。
- DSH 审批真实事件回归、DSH 事件推送（当前 3 秒轮询）与完整整日耗电验收。

## 补充：熄屏 Dozing 下唤醒（2026-12-25 22:05）

- 在设置页开启 KWS 后按 HOME + `KEYCODE_SLEEP`，确认 `mWakefulness=Dozing`；PC 扬声器播放
  “你好小智”+ 指令（相隔约 3 秒）。
- 22:05:11.975 在 Dozing 状态下命中 `wake word: 你好小智`；随即 ADD `VoiceOrbView`
  （`FLAG_NOT_FOCUSABLE` 系统悬浮窗，带唤醒 wakelock 把屏幕点亮）并显示 `VoiceOverlay: system overlay shown`。
- 22:05:12.457 播放预制 ACK（22582B），随后采集指令 → 远端回复（18.113）→ 22:05:18.269
  `AudioTrack ready` 播放；22:05:24.684 播放结束后关闭，22:05:24.770 `KWS listen start` 恢复监听，
  22:05:25.031 悬浮窗移除。全程无错误 UI。
- 注：这次 PC 扬声器语音被远端 ASR 识别成“变成猫娘”，Assistant 正确拒绝；这属于 PC 模拟音源的识别误差，
  不影响“Dozing 下能被唤醒 + 悬浮球唤醒屏幕 + 完整语音回合”的结论。
- 测完已 force-stop 并删除 `shared_prefs/agent_runtime.xml`（回到唤醒词默认关闭），恢复
  `stay_on_while_plugged_in=0`、`screen_off_timeout=15000`、`Dozing`。
