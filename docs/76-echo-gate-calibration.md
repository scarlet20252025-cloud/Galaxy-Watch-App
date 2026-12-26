# 修正语音助手被自己声音打断（回声门控标定，2026-12-26 15:31）

## 复现

真机（SM-L310，端口 40301）触发「说句话」→ 说“现在几点了？”→ 助手回复“三点三十二分，星期六。”，
回复播放时日志：
```
15:32:06.830 I/VoiceController: barge-in during playback rms=8599 ref=3342 gain=0.93
15:32:07.496 I/VoiceController: voice.partial: 减C。
```
即：手表扬声器的 TTS 回声 RMS ≈ 8500–9000，而计算出的参考包络 ref ≈ 3300（扬声器链路增益约 2.6×）。
旧门控按 `expected = max(echoGain*ref, 100)`，阈值 `expected*2+400 ≈ 7084`，且只需连续 2 帧，
所以自己的 TTS 回声直接把“播放中提前监听”触发了 barge-in，并把回声上传成新指令（“减C。”）。

## 修复（`VoiceController.kt` 播放中回声门控）

- `echoGain` 改为**峰值保持**：当 `ref>=150` 且 `ratio=rms/ref` 在 `0.15..6.0` 时快速跟随
  （`echoGain = max(echoGain, min(ratio,5.0))`，上限 5×），不再用会被静音段拉低的慢 EMA。
- 阈值改为 `max(echoGain * max(ref,150) * 1.25 + 500, 900)`；首 3 帧（300ms）只用于校准、不允许打断；
  连续 **3 帧**（300ms）超阈值才认定用户插话。
- 触发 barge-in 后仍然只上传从该时刻起的帧（被压制帧不入 preRoll），避免把回声带入 ASR。
- `playback echo rms/ref/gain/threshold` 每 5 帧打印一条 debug 日志便于后续标定。

## 真机验证（同一台表、同一 wav）

重新构建安装（`Success`）后再跑一遍：
```
15:34:17.217 playback echo rms=8358 ref=5012 gain=1.67 threshold=10947
15:34:17.717 playback echo rms=9164 ref=4951 gain=1.85 threshold=11955
15:34:18.218 playback echo rms=5362 ref=3213 gain=1.85 threshold=7935
15:34:18.717 playback echo rms=6049 ref=3233 gain=1.87 threshold=8061
15:34:19.217 playback echo rms=1939 ref=2825 gain=3.71 threshold=13613
...
15:34:20.400 voice ws failure same=true phase=IDLE stop=true err=EOFException:null
```
**没有 barge-in 日志、没有 voice.partial；回复播完后正常回 IDLE**。回声不再触发打断/上传。
（`phase=IDLE` 的 EOF 日志是正常关闭提示，不是错误 UI。）

## 取舍 / 局限

- 这是能量阈值抑制，不是声学 AEC；手表 `AcousticEchoCanceler.isAvailable()==false`。
- 播报期间要主动打断，需要明显高于 TTS 回声的音量（阈值约 `1.25*echoGain*ref+500`，实测约 10k–17k RMS）；
  如果真人靠近说话仍被打断失败，可再降 `1.25` 或把 3 帧改 2 帧（需权衡自打断）。
- 正常 follow_up/播放结束后聆听链路不变。
