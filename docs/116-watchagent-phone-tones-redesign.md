# 电话模式提示音重做：柔和琶音钟声

日期：2026-12-31

## 背景

用户反馈此前的接听/挂断提示音“极其难听”。旧实现直接使用 `ToneGenerator` 的 `TONE_PROP_BEEP2`（接听）与 `TONE_CDMA_CALLDROP_LITE`（挂断），在手表小扬声器上偏尖锐、像旧设备提示音。本次改为自合成 PCM 的柔和音乐盒/琶音钟声，不再使用系统提示音类型。

## 实现（`watch-app/app/src/main/java/com/scarlet/watchagent/voice/PhoneTones.kt`）

- 24 kHz 单声道 PCM16，`AudioAttributes.USAGE_VOICE_COMMUNICATION` + `CONTENT_TYPE_SONIFICATION`，`AudioTrack` 静态模式播放；音量随通话流（原 `STREAM_VOICE_CALL`）实际音量。
- 合成音色：正弦基频 + 少量 2 次/3 次泛音 + 轻微失谐（1.004×）增加温暖感；6ms 软起音、165ms 指数衰减、尾部 30ms 淡出，峰值软限幅至 0.82，避免破音。
- **接听**（650ms）：C5(523.25Hz) → E5(659.25Hz) → G5(783.99Hz) 上行大三和弦琶音，间隔 105ms，明快、友好。
- **挂断**（760ms）：G5 → E5 → C5 下行琶音，间隔 115ms、更柔一些，明确“结束”。
- 单线程执行器串行播放，异常时回退旧 ToneGenerator（仅保底，正常路径不会用）；日志：
  `PhoneTones: phone chime connect notes=3 duration=650ms stream=0`
  `PhoneTones: phone chime hangup notes=3 duration=760ms stream=0`
- 调用点未变：首次 `voice.ready` 播接通声；手动挂断/返回立即播挂断声；告别后自动挂断在告别 TTS 播完后播挂断声（`completePhoneHangup`）。

## 验证

- 构建：`gradle --no-daemon --max-workers=1 ... :app:assembleDebug` → `BUILD SUCCESSFUL in 45s`，APK 已安装。
- 静默真机自检：临时把 `voice_call` 系统音量调到 0，通过 debug-only 广播 `DebugActionReceiver` 的 `phone_tone` action 触发 connect/hangup；logcat 显示 `PhoneTones: phone chime connect notes=3 duration=650ms` 与 `...hangup...760ms` 均成功创建并播放；随后把 `voice_call` 恢复为 3/15（streamVolume:5? 实际恢复为 33% 映射 5）与屏幕超时 `15000`/`stay_on=0`。
- 未在真实通话中重新试听听感（按静音测试，避免深夜外放）；新音色由三音上行/下行琶音组成，用户下次电话可确认是否喜欢，如需更轻/更短可再调参数。

## 调试入口

`watch-app/app/src/debug/java/com/scarlet/watchagent/debug/DebugActionReceiver.kt` 新增 `action=phone_tone`（`target=connect|hangup`），debug 构建可用：
```bash
adb shell am broadcast -n com.scarlet.watchagent/com.scarlet.watchagent.debug.DebugActionReceiver \
  --es action phone_tone --es target connect
```
仅存在于 debug source set。
