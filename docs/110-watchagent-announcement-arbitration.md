# 小腕与原生功能冲突处理、语音优先与主动语音播报（2026-12-30）

## 问题
手表原生已有三星健康（步数/心率/睡眠/久坐提醒等）、系统闹钟/计时器、通知中心。再加一套语音助手健康提醒与通知，容易出现：
- 同一条心率/久坐异常，三星健康通知一次、小腕再通知一次，重复打扰；
- 小腕主动播报打断用户正在进行的语音指令/电话；
- 提醒同时“通知提示音 + 语音朗读”两次声音；
- 系统勿扰/睡眠时段被语音播报绕过。

## 设计原则（冲突与优先级）
1. **数据源不重复造/不抢**：健康数据优先走官方 **Wear Health Services**（`PassiveMonitoringClient` 每日步数/距离/热量/心率，`MeasureClient` 点测心率）；Health Connect 有数据时补充睡眠/血氧等；直接传感器只在 Health Services/Health Connect 无数据时做短时回退。不读取三星健康私有 `HealthDataProvider`（其有签名白名单校验，第三方不可读）。
2. **原生健康提醒优先**：`WatchNotificationRelayService`（`NotificationListenerService`，需用户在“通知使用权”中允许 WatchAgent）监听原生通知。收到三星健康通知时记录 `native_health_any_at` 和类型（`native_alert_at_hr/spo2/sedentary/sleep`），随后 10 分钟内 `HealthAlertNotifier` 不再发自己的同类健康提醒（低电量除外）；原生健康通知由小腕语音念出后 `cancelNotification` 消除原生那张，避免双通知/双声音。
3. **小腕自己发的通知不重复响**：`AnnouncementManager.speakOrQueue()` 接受播报后，提醒/健康通知改用 `watchagent_reminders_silent` / `watchagent_health_silent` 的 **IMPORTANCE_LOW 静默可视化渠道**（无声音、无振动），只有小腕语音；若语音不可用（关闭播报或勿扰）则回退原 HIGH 渠道，由系统正常提示。
4. **原生提醒/闹钟保留**：系统闹钟/计时器仍由 `AlarmClock` 原生应用负责；`com.samsung.android.watch.alarm`、`com.samsung.android.app.reminder`、`com.samsung.android.calendar` 的通知由中继语音播报但**不取消**，用户仍可在通知里查看详情；消息、通话、媒体、前台服务/进行中的通知不播报。
5. **语音助手第一优先级（仲裁）**：
   - 优先级从高到低：**用户主动语音/电话模式** > **用户本地提醒** > **健康提醒** > **原生通知播报**；
   - 用户语音会话期间（`VoiceRuntime.state.phase != IDLE/ERROR` 或电话模式）不播报任何主动内容；新提醒/通知进入队列（最多 4 条，3 分钟过期，提醒优先于健康优先于原生），待语音结束自动队列播放；
   - 用户一开口/开启唤醒词/进入电话模式/取消时，`VoiceRuntime` 调 `AnnouncementManager.onUserVoiceStarted()` 立即停止当前主动播报；
   - 主动播报使用 `AudioTrack` USAGE_ASSISTANT + `AudioFocusRequest`（GAIN_TRANSIENT_MAY_DUCK），让其他媒体/系统声音让路，播完释放；
   - 勿扰模式（`NotificationManager.currentInterruptionFilter != ALL`）期间不播报，保留系统通知；不绕过 DND、不修改原生勿扰/睡眠设置；
   - 同一段文本 15 秒内不重复播报。
6. **主动唤醒 & 播报协议**：新增 `/ws/voice` `voice.speak` 轻量消息：`{v:1,type:"voice.speak",text:"..."}` → 服务端仅做 TTS（`synth_tts_cached`，失败回退 sherpa），回 `voice.reply` + PCM16 16k 二进制帧 + `voice.done`，不走 ASR/LLM/记忆；手表 `ProactiveSpeaker` 收到首帧即用**小腕电话同款 TTS 音色**播放；服务端不可用/超时 15 秒自动回退手表本地 TTS（`LocalTts`），离线也能播。
7. **通知使用权**：语音指令“开启语音播报通知”会检查 `NotificationListenerService` 授权，未授权则打开系统“通知使用权”页（`Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`）；也可说“打开通知使用权”。关闭播报说“关闭语音播报 / 关闭通知播报”。

## 代码
- 服务端：
  - `tools/mock-gateway/server.py`：`handle_voice_speak` + `voice.speak` 分支；
  - `voice_actions.py`：新增 `announce_on/announce_off` 动作，`open_system_settings` 允许 `notification_access`，快路径“开启/关闭语音播报”“打开通知使用权”；
  - 测试全套 159 项通过（跳过 1 项）。
- 手表：
  - `voice/ProactiveSpeaker.kt`：WebSocket `voice.speak` 客户端 + AudioTrack 流式播放 + AudioFocus + 本地 TTS 回退；
  - `voice/AnnouncementManager.kt`：优先级仲裁、队列、勿扰、去重、语音占用检测；
  - `voice/WatchNotificationRelayService.kt`：原生通知中转（白名单/分类过滤、原生健康告警标记与去重、播报后取消原生健康通知）；
  - `health/HealthAlertNotifier.kt`、`health/ReminderManager.kt`：接入播报仲裁，播报成功改用静默通知渠道；健康提醒遇到原生健康通知 10 分钟内不重复；
  - `device/DeviceController.kt`：新增 `announce_on/off`（未授权时打开通知使用权页）、`open_system_settings(target="notification_access")`；
  - `voice/VoiceRuntime.kt`：用户语音入口停止当前主动播报；
  - `AndroidManifest.xml`：注册 `WatchNotificationRelayService`（`BIND_NOTIFICATION_LISTENER_SERVICE`）。

## 真机验证（SM-L310）
- `voice.speak` 主动播报（本地提醒 8 秒后触发）：
  - `Announcement: speaking category=reminder text=小腕提醒：起来活动一下`
  - `ProactiveSpeaker: connected, voice.speak sent chars=11` → `reply text=小腕提醒：起来活动一下`
  - `MediaFocusControl: requestAudioFocus ... USAGE_ASSISTANT/CONTENT_TYPE_SPEECH` → 播放 77,440 字节 PCM → `abandonAudioFocus` → `announcement finished ok=true`
  - 通知为 `watchagent_reminders_silent`（IMPORTANCE_LOW、无声音、无振动），只有小腕语音一次声音。
- 通知使用权：`cmd notification allow_listener ...WatchNotificationRelayService` 后 `dumpsys notification` 显示 4 个已启用监听器包含小腕；`NotifyRelay` 服务随系统绑定。原生通知播报路径做代码过滤（白名单/分类/DND/语音忙/去重）；本次未构造出真实三星健康通知，故原生通知真机播报尚未实测，需用户后续在实际通知到达时确认。
- 规则恢复：hr_high=120 等默认；健康监测保持开启；`screen_off_timeout=15000`、`stay_on=0`、回 HOME。

## 已知限制
- 小腕无法读取三星健康 App 内部的提醒开关状态（三星未公开），因此“原生健康提醒优先”是通过通知监听实时避让（10 分钟窗口）+ 用户可关闭自己阈值提醒实现；如果用户没给通知使用权，则只能靠小腕自身规则。
- 通知播报只覆盖白名单原生应用（三星健康/健康监测/提醒/闹钟/日历）与高优先级 ALARM/REMINDER/EVENT 通知；消息/来电/媒体/前台服务不主动播报，避免打扰。
- 原生通知已播放的系统提示音无法由小腕撤回；只在播报成功后取消三星健康那张通知，其他原生通知保留。
- 主动播报走网络 TTS，断网/服务器不可用时降级本地 TTS；本地 TTS 音色与服务端电话音色可能不同。
