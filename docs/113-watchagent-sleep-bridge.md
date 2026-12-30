# 113 — 睡眠数据自动桥接（手机 Health Connect → 像素天气 → 手表 → 小腕）

## 背景
用户反馈小腕仍然说“看不到睡眠数据”。上一轮已确认：
- 手表上 `HealthConnectClient` 不可用（NPE: `HealthConnectManager` 为空；Wear OS 16 / One UI 8 无该 system service）。
- Health Services 的 `DataType` 只有步数/距离/热量/楼层/海拔/心率，没有睡眠。
- 三星健康手表端 `com.samsung.android.wear.shealth` 的 HealthDataProvider 有签名白名单，第三方不可读。
- Samsung Health 官方博客确认：三星健康与 Health Connect 的同步发生在**手机侧**（Samsung Health → 设置 → Health Connect）；手表上的睡眠数据先进手机三星健康，再由手机写入 Health Connect。

因此手表单端无法自动读取三星健康睡眠；本轮改为**手机端健康桥**。

## 架构
```
Galaxy Watch 三星健康 (睡眠)
  → 手机 Samsung Health (同步，需设置→Health Connect 允许共享睡眠)
  → 手机 Health Connect (SleepSessionRecord)
  → 像素天气手机端 HealthSleep.syncNow()
      · 读最近 7 天 SleepSessionRecord，取最近 36h 的最后一晚 + 7 晚平均/天数
      · BtSync.push(JSON{type:"sleep", sleep_minutes, sleep_start_ms, sleep_end_ms, sleep_7d_avg_minutes, sleep_7d_nights, updated_at})
  → 手表 像素天气 WearBtService（识别 type=sleep → WearStore.saveSleep）
  → PixelWeather ContentProvider: content://com.scarlet.pixelweather.weather/sleep (列 payload)
  → WatchAgent HealthManager.snapshot() 读取并合并：
      sleep_phone=true（优先于手动 sleep_log），available 允许手机睡眠独立成立
  → /ws/voice 的 context.health 带睡眠字段 → 小腕 LLM 结合近 7 天平均与就寝时间分析作息
```

## 手机端改动（`E:/肥鱼不乐园/ZeusWatch-Pixel/phone`，非 git 仓库）
- `build.gradle.kts`：加 `androidx.health.connect:connect-client:1.1.0-alpha07`。
- `AndroidManifest.xml`：`READ_SLEEP` / `READ_HEALTH_DATA_IN_BACKGROUND` 权限；`<queries><package android:name="com.google.android.apps.healthdata"/></queries>`；Health Connect rationale `activity-alias`（`MainActivity`）。
- 新增 `HealthSleep.kt`：
  - `available()`、`granted()`、`hasSleep()`、`lastSync()`、`openHealthConnectSettings()`。
  - `syncNow(ctx)`：读取 Health Connect `SleepSessionRecord`（最近 7 天），按醒来日期汇总每晚时长（≥40 分钟会话，按日汇总 ≥120 分钟为有效夜），取最近 36h 的最新会话；计算 `sleep_7d_avg_minutes`/`sleep_7d_nights`；`BtSync.push` 发到手表；记录 `last_sync/last_ok/records`。
- `MainActivity.kt`：注册 Health Connect 权限请求 launcher；首次 `onResume` 若可用且未授权则弹出授权页（一次）；已授权则后台线程 `syncNow`；Settings 弹窗新增“睡眠同步到手表”说明 + “授权读取睡眠”/“立即同步睡眠”按钮；同步结果 Toast。
- `PixelApp.kt`：`WeatherWorker.doWork()` 在天气刷新后顺带 `HealthSleep.syncNow`（若已授权）。
- 权限请求只请求 `READ_SLEEP`（避免 Android 14 上额外后台权限导致授权页异常）；后台 Worker 的读取可能受 Android 14 “Health Connect 数据仅前台可读”限制，因此**打开手机 App 时同步**是可靠的；手表请求刷新触发的 Worker 读取可能失败，下次打开 App 会补推。

## 手表端改动
### 像素天气手表端（`ZeusWatch-Pixel/wear`）
- `WearStore.kt`：新增 `sleep_payload` 存储、`sleepRaw()`、`saveSleep()`。
- `WearBtService.kt`：收到 JSON 时若 `type=="sleep"` 则保存为 sleep payload，不触发天气解析/表盘刷新。
- `WeatherProvider.kt`：支持 `/sleep` 路径返回睡眠 payload（保留 `/current` 天气）。

### WatchAgent（`Galaxy-Watch-App/watch-app`）
- `HealthManager.kt`：
  - `readPhoneSleep(ctx)` 查询 `content://com.scarlet.pixelweather.weather/sleep`。
  - `snapshot()` 合并手机睡眠：`sleep_end_ms` 在 36h 内且 30–1440 分钟则采用（`sleep_phone=true`，优先于手动 `sleep_log`）；带 `sleep_7d_avg_minutes`/`sleep_7d_nights`；`available` 只要手机睡眠有效就为 true（即使手表传感器权限缺失）；缺失清单在覆盖后统一重建。
  - 仍保留 `sleep_log` 手动语音记录作为无手机桥时的兜底。
- `watch_persona.py`：字段说明增加 `sleep_phone`；当 `sleep_phone=true` 时明确直接分析，不再说“还没读到睡眠数据”；提示手机健康桥来源。
- 说明：`ZeusWatch-Pixel` 非 git 仓库，本轮它的改动不进入 Galaxy-Watch-App 提交。

## 部署步骤（尚未完成安装的部分）
1. 安装手机 `ZeusWatch-Pixel/phone/build/outputs/apk/debug/phone-debug.apk`（`adb install -r`）。
2. 安装手表像素天气 `ZeusWatch-Pixel/wear/build/outputs/apk/debug/wear-debug.apk`。
3. 安装 WatchAgent `Galaxy-Watch-App/watch-app/app/build/outputs/apk/debug/app-debug.apk`。
4. 手机打开三星健康 → 设置 → Health Connect → 开启共享睡眠（若之前未开启）。
5. 手机打开像素天气 → 允许“读取睡眠” → 设置里点“立即同步睡眠”；日志 `PixelHealthSleep: sleep sync records=... latest=true nights=... pushed=true`。
6. 手表上问小腕“我昨晚睡得怎么样/我身体怎么样”，`snapshot()` 中 `sleep_phone=true`；若无记录会如实说还没读到。

## 验证进度
- 代码构建：`ZeusWatch-Pixel` 手机/手表 `BUILD SUCCESSFUL`；WatchAgent `:app:assembleDebug` 进行中/结果见构建日志。
- 单测：141 项语音测试通过（本轮未新增单测；手机睡眠桥为 Android Health Connect 实机验证项）。
- 待设备上线后验证：手机 HC 权限页、`sleep sync` 日志、手表 provider `/sleep` 内容、WatchAgent 健康快照与真实问答复测。
