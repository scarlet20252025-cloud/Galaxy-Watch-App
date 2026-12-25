# 静默唤醒可行性调查（2026-12-25 21:35）

## 1. 系统 BixbyWakeup 的证据

设备上 `pm path com.samsung.android.bixby.wakeup` → `/system/app/BixbyWakeup/BixbyWakeup.apk`
（已 pull 到 `E:/肥鱼不乐园/BixbyWakeup.apk`，5,971,209 字节）；`dumpsys package`：
`versionName=3.2.21.8`、`targetSdk=34`、`flags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA ]`，
并持有且已授予：

- `android.permission.RECORD_AUDIO`
- `android.permission.CAPTURE_AUDIO_HOTWORD`（`granted=true`，系统特权热词权限）

组件（`dumpsys package` 解析）：
`ExternalWakeupService`（受 `com.samsung.android.voicewakeup.permission.EXECUTE_EXTERNAL_SERVICE` 保护）、
`PersistentService`、`UtteranceRecordService`、`BnrService`；`BootCompletedReceiver`、`AlwaysMicOnReceiver`。
即系统语音唤醒依靠“系统分区应用 + 特权 hotword 权限 + 开机常驻服务”，不是第三方普通应用路径。

## 2. 我们应用为什么不能照做

- 我们的 WatchAgent 是普通安装的第三方应用，未在 `/system` 或 `/system/priv-app`；
  `CAPTURE_AUDIO_HOTWORD` 为 `signature|privileged` 权限，普通 `pm grant` 无法获取（需要平台签名/特权白名单）。
- Android 14+ 后台麦克风强制要求 `foregroundServiceType="microphone"` 的 FGS + 可见通知
  + 系统麦克风隐私指示。我们把 `WakeWordService` 渠道改为 `wake_word_silent_v2` +
  `IMPORTANCE_MIN`，但 `dumpsys notification` 仍显示 `importance=2`（系统对 FGS 通知有下限），
  只是静默低优先级，无法彻底消失。
- 使用 `SYSTEM_ALERT_WINDOW` 悬浮球还会产生系统 `AlertWindowNotification`
  （“正在其他应用的上层显示内容”，属主 package=android），这是叠加窗口的系统提示，非我们可控通知。
- 结论：**不 root / 不改系统分区的前提下，第三方应用无法做到系统应用那样的完全静默热词唤醒**。
  可选的非标准路线（均未实施）：
  1. 修改/替换 `/system/app/BixbyWakeup` 等系统应用（需要解锁/root 或刷机，Knox/保修/支付/OTA 风险，docs/09 已评估不推荐）；
  2. Shizuku 以 shell UID 运行独立热词进程（见下方实测：shell 已有权限，但 Shizuku 未安装、服务未实现）；
     2026-12-25 21:36 实测 `com.android.shell`：`CAPTURE_AUDIO_HOTWORD: granted=true`、
     `RECORD_AUDIO: granted=true, flags=[ SYSTEM_FIXED|GRANTED_BY_DEFAULT ]`，`appops get com.android.shell RECORD_AUDIO`
     为默认 allow；设备未装 Shizuku（`pm list packages` 无 shizuku/rikka），也没有 tinycap。
     因此“Shizuku user service 以 shell UID 跑 KWS”在权限上可行，理论上不需要 FGS 通知/麦克风隐私指示，
     但需安装并启动 Shizuku、把 KWS 放进 user service 进程（32 位 armeabi-v7a 的 sherpa-onnx AAR 已具备），
     并验证后台存活/耗电；本轮未实现；
     **PoC 实测（21:38）**：`tools/deploy/TestRecorder.java` 编译成 dex 后用
     `adb shell CLASSPATH=/data/local/tmp/shellrec.dex app_process /system/bin TestRecorder` 运行，
     进程 `uid=2000`（shell），`AudioRecord(VOICE_RECOGNITION)` 初始化成功并 2 秒录到 64,000 字节
     （RMS 约 165–227），全程没有启动任何 FGS/通知；
     `AudioSource.HOTWORD`（199）在该 API 上抛 `IllegalArgumentException: Invalid audio source -1`，
     所以 shell 方案应使用 `VOICE_RECOGNITION`。这证明 Shizuku user service 路线在权限上可行，
     但 Shizuku 仍未安装，KWS 尚未移植进该进程；
  3. 用 AccessibilityService 的 `TYPE_ACCESSIBILITY_OVERLAY` 替代 `SYSTEM_ALERT_WINDOW`，可去掉系统 AlertWindow 通知，但仍无法去掉麦克风 FGS 通知；
  4. 接受系统限制：仅在用户打开 WatchAgent（Activity 可见）时启动监听，或使用用户手动点按说话，避免常驻麦克风与通知。

## 3. 当前实际状态（2026-12-25 21:35）

为避免高耗电，手表侧 `wakeword_enabled=false`，WatchAgent 已 force-stop，无 watchagent 进程，
手处于 Dozing；需要唤醒时在 WatchAgent 设置里打开“语音唤醒”。语音服务仍在 10.13.24.1:8766。
