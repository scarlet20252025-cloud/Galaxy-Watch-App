# 小腕健康数据、设备信息与主动提醒（2026-12-30）

## 目标
把小腕从“会聊天的语音助手”扩展成“能看手表状态、关注健康、主动提醒”的全能手表助手：
- 读取手表里的各种信息（电量/充电、温度、存储、运行时长、型号/系统、屏幕、下一个闹钟、提醒列表、健康快照）；
- 读取健康数据（心率、步数、每日距离、热量、睡眠、血氧、静息心率、呼吸频率等，取决于手表上可用的数据源）；
- 语音开启/关闭健康监测、设置异常提醒规则、设置一次/每天提醒；
- 后台健康监测：低电量、心率过高/过低、血氧低、久坐（白天）等主动发通知；电话模式中还能在对话里提及上次异常提醒；
- 所有能力接入现有语音助手（快路径确定性回答 + LLM 工具/上下文）并保持不诊断、不吓人、数据缺失/过期如实说的风格。

## 参考
- Wear OS Health Services — MeasureClient（间歇测量）：https://developer.android.com/health-and-fitness/health-services/active-data/measure-client
- Wear OS Health Services — PassiveMonitoringClient（后台步数/心率）：https://developer.android.com/training/wearables/health-services/passive
- Health Connect 客户端（1.1.0-alpha07，兼容本工程 compileSdk 35 / AGP 8.6.1；1.1.0 需要 compileSdk 36）

## 手表端实现
新增 `watch-app/app/src/main/java/com/scarlet/watchagent/health/`：
- **HealthManager**
  - 数据源优先级：
    1. **Wear Health Services `MeasureClient`**：点测心率（`DataType.HEART_RATE_BPM`，最长等 9 秒；手表不在手腕上/充电时可能读不到，不报错）；
    2. 直接传感器回退：`Sensor.TYPE_HEART_RATE` + `Sensor.TYPE_STEP_COUNTER`（当天基准 persisted；需 `BODY_SENSORS`、`ACTIVITY_RECOGNITION`）；
    3. **Health Connect**（若权限与数据存在）：步数、心率、静息心率、睡眠、血氧、活动热量、距离、呼吸频率（本机未授予或 Samsung Health 未写入时跳过对应字段）。
  - 后台健康服务：`HealthPassiveService` 注册 `PassiveMonitoringClient`（系统支持 `Daily Steps/Daily Distance/Daily Calories/HeartRate`），被动批次到达时更新快照并评估提醒。
  - 快照（SharedPreferences `health_state`）字段：`available/permission{health_connect,health_connect_all,body_sensors,activity_recognition}/updated_at/source/heart_rate/heart_rate_time/resting_hr/steps/step_goal/calories_kcal/distance_m/sleep_minutes/sleep_end_ms/spo2/hrv_ms/respiratory_rate/rules{hr_high,hr_low,battery_low,sedentary_minutes,step_goal}/monitor_enabled/last_alert`。
  - 周期刷新：启用监测后 WorkManager 每 15 分钟执行 `HealthMonitorWorker`（刷新 + 评估提醒）；`ensureMonitoring()` 在打开 App/语音上下文时保证调度并按需刷新（45 秒节流）。
  - 设备信息 `deviceInfo()`：`model/android/sdk_int/battery/charging/battery_temp_c/storage_free_gb/storage_total_gb/uptime_hours/screen_on/next_alarm`。
- **HealthAlertNotifier**：通知渠道 `watchagent_health_alerts`；规则与节流：
  - 低电量 ≤ 阈值且未充电：4 小时冷却（夜间也提醒一次）；
  - 心率 ≥ `hr_high`（默认 120）/ ≤ `hr_low`（默认 45）且读数在 2 小时内：2 小时冷却；
  - 血氧 < 90%（有最近读数）：4 小时冷却；
  - 久坐：08:00–21:59 步数 90 分钟未增加：2 小时冷却；
  - 夜间 23:00–07:00 与勿扰模式跳过（低电量除外）；提醒文案温和、建议休息/复测/不适及时就医，不做诊断。
- **HealthSetupActivity / HealthRationaleActivity**：语音动作 `health_monitor_on` / `health_refresh` 在没有权限时拉起权限向导：请求 `BODY_SENSORS`、`ACTIVITY_RECOGNITION`，再通过 `PermissionController.createRequestPermissionResultContract()` 请求 Health Connect 读取权限；任一权限拿到后即启用监测并首次刷新；Health Connect 权限说明 Activity 处理 `androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE`。
- **ReminderManager / ReminderReceiver / ReminderBootReceiver**：本地提醒（一次/每天），`AlarmManager.setExactAndAllowWhileIdle`（无精确闹钟权限时降级 `setAndAllowWhileIdle`），`watchagent_reminders` 通知渠道，开机重排；`listSorted()` 用于语音上下文。
- **DeviceController** 新动作：`health_refresh`、`health_monitor_on`、`health_monitor_off`、`health_rule_set(rule,value)`、`reminder_set(text,target|delay_sec,repeat)`、`reminder_cancel(target)`；`health_monitor_on/refresh` 缺权限拉起健康权限页；`health_rule_set` 后立即排队一次检查。
- **Manifest** 新增权限：`BODY_SENSORS`、`BODY_SENSORS_BACKGROUND`、`ACTIVITY_RECOGNITION`、`RECEIVE_BOOT_COMPLETED`、`SCHEDULE_EXACT_ALARM`、Health Connect `android.permission.health.READ_{HEART_RATE,RESTING_HEART_RATE,STEPS,SLEEP,OXYGEN_SATURATION,ACTIVE_CALORIES_BURNED,DISTANCE,RESPIRATORY_RATE}`；注册 `HealthSetupActivity`、`HealthRationaleActivity`、`HealthPassiveService`、`ReminderReceiver`、`ReminderBootReceiver`。
- **语音上下文**：`VoiceController.refreshDeviceContext` 与 `AgentApp.watchContextProvider` 都加入 `health`、`device_info`、`reminders`（顶层 battery/charging 等保留）。
- **依赖**：`androidx.health.connect:connect-client:1.1.0-alpha07`、`androidx.health:health-services-client:1.1.0`、`androidx.work:work-runtime-ktx:2.10.0`（Gradle 8.8/AGP 8.6.1/compileSdk 35 可用）。

## 服务端实现（tools/mock-gateway）
由子代理完成，主代理合并部署：
- `voice_actions.py`：新增 `health_refresh`、`health_monitor_on`、`health_monitor_off`、`health_rule_set`（rule/value 校验范围）、`reminder_set`（text + HH:MM 或 delay_sec，repeat once/daily）、`reminder_cancel`（目标关键词/id/`all`）；`ACTION_SPECS`/`ALLOWED_ACTIONS` 自动同步。
- 快路径（中文）：健康查询（心率/步数/睡眠/血氧/HRV/呼吸/卡路里/距离/健康汇总—从 `context.health` 答，过期提示、缺数据如实说、未授权引导开启监测、异常只温和建议休息/复测/就医）；设备信息（电量/温度/存储/运行时长/型号/系统/下一个闹钟）；`开启/关闭健康监测`、`health_refresh`；5 类规则自然语言；`N 分钟后/晚上十点/每天 8:00/明天早上 7 点提醒我…`；提醒列表/取消；“提醒我喝水”无时间交 LLM 追问；不误伤“打开健康/设置闹钟”等既有指令。
- `watch_persona.py` / `voice_agent.py`：提示词与工具 schema 更新（`context.health/device_info/reminders` 字段说明、健康原则、提醒规则、示例、工具透传 `rule/value/delay_sec/repeat`）。
- 测试：`test_watch_persona.py` 新增 `HealthAndReminderTests` 20 项；全套 `test_voice_actions test_watch_persona test_voice_memory test_sherpa_asr test_session_directory test_incremental_sync` → **159 tests OK (skipped=1)**。

## 真机验证（SM-L310，Android 16 / 192.168.137.184:36001）
- 构建：APK 安装成功（`install -r ... Success`）。
- 权限向导：`health_monitor_on` 拉起 `GrantPermissionsActivity`（ACTIVITY_RECOGNITION/BODY_SENSORS 均允许），Health Connect 权限页允许后 `health connect permissions granted=2/8`；其余读取权限（steps/sleep/resting HR/calories/distance/respiratory/background）通过 `pm grant` 补齐用于测试。
- `HealthManager` 日志：`refresh snapshot: {"steps":0,"available":true,"source":"sensors"}`（手表当时在充电，未佩戴，心率未产出；步骤基准 90）。
- 被动监测：`passive caps supported=[Daily Steps, Steps, Daily Distance, Distance, Daily Calories, Calories, Daily Floors, Floors, Daily Elevation Gain, Elevation Gain, HeartRate] wanted=[Daily Steps, Daily Distance, Daily Calories, HeartRate]` → `passive listener registered`。
- 规则：`health_rule_set hr_high=100` 生效，随后恢复为 120；`health_rule_set hr_high=120` 日志确认。
- 提醒：`reminder_set text=起来活动一下 delay_sec=6` → `added ... at=16:45`，6 秒后 `reminder fired`，提醒列表清空；`reminder_set text=测试提醒 target=23:59` 后 `reminder_cancel target=测试提醒 removed=1` 生效。
- 说明：Health Connect 在本机没有 Samsung Health 写入的数据（步骤/睡眠查询为空），因此当前健康数据主要依赖 **Health Services 被动步数/距离/热量/心率 + 点测心率/传感器回退**；Samsung Health 自己的 `HealthDataProvider` 有签名校验，第三方不可读（已反编译确认 `SignatureChecker`）。
- 恢复：`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、`hr_high=120`、`monitor_enabled=true`（保留健康监测开启）；测试提醒已全部取消；回到 HOME。

## 已知限制与后续
- 手表当前在充电/未佩戴，**真机尚未取得一次真实心率读数**；待佩戴后可验证 `HealthManager`/`HealthPassiveService` 的心率数据与“心率超过阈值提醒”。
- 健康提醒依赖系统把被动数据投递到 `HealthPassiveService`（已注册，支持 Daily Steps/Distance/Calories/HeartRate），投递频率由 Health Services 决定；WorkManager 每 15 分钟兜底检查低电量/使用已有快照。
- Health Connect 权限在 Wear 权限页只弹出 2 项（实测心率、血氧），其余读取权限目前需在系统 Health Connect 设置中授权或 ADB 授权；未授权时对应字段为 null，助手会如实说没读到。
- 睡眠/血氧/静息心率等若 Health Connect 无数据则不可用；不编造。
- 医疗边界：仅播报测量数据和温和建议，不诊断、不替代医生；紧急不适提示就医/急救。
