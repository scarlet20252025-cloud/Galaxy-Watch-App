# 113 — 睡眠数据自动桥接（三星健康 Data SDK → 像素天气蓝牙 → 手表 → 小腕）

## 背景与最终结论
用户反馈小腕一直说“看不到睡眠数据”。调查：
- 手表上 `HealthConnectClient` 不可用（`NullPointerException: null cannot be cast to HealthConnectManager`；Wear OS 16 无此 system service）。
- Health Services 的 `DataType` 没有睡眠（只有步数/距离/热量/楼层/海拔/心率）。
- 三星健康手表端 `com.samsung.android.wear.shealth` 的 provider 有签名白名单，第三方不可读。
- 三星健康手机端（国行 7.1.4.004）**屏蔽了 Health Connect 同步入口**；在手机 Health Connect 中授权后读 `SleepSessionRecord` 恒为 0 条。
- **可用路径**：Android 手机上的 Samsung Health Data SDK v1.1.0 在开启三星健康「Data Read 开发者模式」后，可从一个本地调试应用直接读取 `DataTypes.SLEEP`（Astro522/SamsungHealthBridge 在同样国行 7.1.4.004 上已验证）。我们采用此路径，手机端读取后经现有 PixelWeather RFCOMM 通道推给手表。

## 数据链路
```
Galaxy Watch 三星健康睡眠
  → 手机 Samsung Health 7.1.4.004（已同步，首页显示睡眠得分 60）
  → 像素天气手机端 SamsungSleep.syncNow()
      · Samsung Health Data SDK: DataTypes.SLEEP.readDataRequestBuilder
        .setInstantTimeFilter(now-7d..now) → HealthDataPoint.startTime/endTime
        · 最后一晚(36h 内)：sleep_minutes / sleep_start_ms / sleep_end_ms / sleep_score
        · 近 7 晚：按醒来日期汇总(会话≥40min，夜≥120min) → sleep_7d_avg_minutes / sleep_7d_nights
      · JSON{type:"sleep",...} → BtSync.push (RFCOMM 长度前缀)
  → 手表像素天气 WearBtService → WearStore.saveSleep
  → ContentProvider content://com.scarlet.pixelweather.weather/sleep (列 payload)
  → WatchAgent HealthManager.readPhoneSleep() → snapshot() 合并 sleep_* 字段（sleep_phone=true）
  → /ws/voice context.health → 小腕 LLM 分析昨晚睡眠 + 近7晚平均 + 睡眠得分 + 作息关怀
```

## 手机端改动（`E:/肥鱼不乐园/ZeusWatch-Pixel/phone`，非 git 仓库）
- `libs/samsung-health-data-api.aar`（1.1.0；本地私有，不进公开仓库）；`build.gradle.kts`：
  - `minSdk 26 → 29`（AAR 要求 ≥29）；`implementation(files("libs/samsung-health-data-api.aar"))`；
  - `implementation("com.google.code.gson:gson:2.11.0")`；添加 `id("kotlin-parcelize")`（AAR 使用 Parceler，缺少会 `NoClassDefFoundError: kotlinx/parcelize/Parceler`）。
- 新增 `SamsungSleep.kt`：
  - `hasPermission(ctx)` / `requestPermissions(activity)`：`HealthDataService.getStore(ctx)` + `Permission.of(DataTypes.SLEEP, AccessType.READ)`。
  - `syncNow(ctx)`：校验授权 → 读最近 7 天睡眠点 → 计算最新一晚（`sleep_minutes`、`sleep_start_ms`、`sleep_end_ms`、`sleep_score`）与近 7 晚平均（`sleep_7d_avg_minutes`/`sleep_7d_nights`）→ `BtSync.push`；prefs `pixel_sleep` 记录 `last_sync/last_ok/records/source`；日志 `PixelSamsungSleep: sleep sync records=3 latest=true nights=3 pushed=true`。
- `MainActivity.kt`：
  - `onResume` 用 `lifecycleScope` 检查 `SamsungSleep.hasPermission`：已授权则同步；未授权且本轮未问过则 `requestSleepPermission()` → SDK 弹出三星健康权限页。
  - 设置弹窗新增“睡眠同步到手表（三星健康）”说明与「授权读取睡眠」「立即同步睡眠」按钮；授权/同步显示 Toast 与错误信息（含需开启开发者模式的提示）。
  - 旧 Health Connect 授权逻辑不再调用（`HealthSleep.kt` 仅保留历史代码；`AndroidManifest` 中旧 HC 权限/alias 无害保留）。
- `PixelApp.kt`：`WeatherWorker` 在天气刷新后 best-effort 调 `SamsungSleep.syncNow`。
- 手机三星健康操作（已实际完成）：
  - 设置 → 关于三星健康 → 连点版本号 10 次 → 出现 Developer mode (Samsung Health Data SDK) → 同意警告 → 打开 Developer mode 读取开关；
  - 打开像素天气 → 三星健康权限弹窗 → 打开“所有权限(睡眠)” → 完成；
  - 随后同步：`records=3 latest=true nights=3 pushed=true`。

## 手表端改动
### 像素天气手表端（`ZeusWatch-Pixel/wear`，已安装）
- `WearStore.kt`：`sleep_payload` 存储、`sleepRaw()`、`saveSleep()`。
- `WearBtService.kt`：收到 `type=="sleep"` 的 JSON 存 sleep payload，不走天气解析/通知。
- `WeatherProvider.kt`：新增 `/sleep` 路径返回睡眠 JSON。
- 真机验证（2026-12-30 23:27）：
  `Row: 0 payload={"type":"sleep","source":"phone_samsung_health","updated_at":1798644442663,"sleep_minutes":465,"sleep_start_ms":1798578840000,"sleep_end_ms":1798606740000,"sleep_score":60,"sleep_7d_avg_minutes":412,"sleep_7d_nights":3}`
  （465 分钟=7h45m；近 7 晚平均 412 分钟≈6h52m，记录 3 晚；睡眠得分 60）。

### WatchAgent（`Galaxy-Watch-App/watch-app`，已安装）
- `HealthManager.kt`：
  - `readPhoneSleep(ctx)` 查询 `content://com.scarlet.pixelweather.weather/sleep`。
  - `snapshot()`：手机睡眠 `sleep_end_ms` 在 36h 内且 30–1440 分钟 → 使用 `sleep_phone=true`，带 `sleep_start_ms/sleep_end_ms/sleep_7d_avg_minutes/sleep_7d_nights/sleep_score`；优先于手动 `sleep_log`；`available` 只要手机睡眠有效即为 true（即使传感器权限缺失）；缺失清单在覆盖后重建。
  - 仍保留手动 `sleep_log` 兜底。
- `watch_persona.py`：字段说明加 `sleep_phone`、`sleep_score`；明确 `sleep_phone=true` 时直接分析，不再说“还没读到”；并保留作息关怀规则。
- 说明：`ZeusWatch-Pixel` 非 git 仓库，其改动不进入 Galaxy-Watch-App 提交。

## 空回复问题最终根因（与 docs/112 相关）
“我没想好怎么回答，请再说一次”的真实原因已用日志证实：
- `VoiceAgent stream empty: finish=length reasoning_chars=1497`：该模型默认开启隐藏推理；一次简单问题就可能用掉 600 `max_tokens` 的预算，导致 `finish_reason=length` 且**可见 content 为空**，触发兜底/重试。
- 参数探测：base 2.19s/175 reasoning tokens；`reasoning_effort:"none"` 0.76s/0 reasoning tokens（同样支持 `enable_thinking:false` 等，但采用标准的 `reasoning_effort:"none"`）。
- 修复：`voice_agent.py` 的 `_post_chat` 与 `_stream_chat` 请求体统一加 `"reasoning_effort": "none"`（语音优先，隐藏思考无价值且拖慢响应/造成空回复）；保留 600 `max_tokens` 与空回复重试兜底。
- 真机/服务端实测（真实 LLM，带上面 465 分钟睡眠上下文）：
  - “我昨晚睡得怎么样？”→“昨晚睡了七小时四十五分，还不错呀，不过睡眠得分只有六十分，稍微浅了点。今晚早点休息，别熬太晚哦。”0.86s，一次成功，流式分句正常。
  - “我身体怎么样？”→“心率七十二，挺平稳的；今天走了六百九十七步，有点少哦。血氧还没读到，起来动一动吧。”0.88s。
- 语音类单测 141 项通过（跳过 1）。

## 部署与设备状态
- 已安装：手机 `ZeusWatch-Pixel/phone/build/outputs/apk/debug/phone-debug.apk`（含 Samsung Health SDK）；手表像素天气 `.../wear-debug.apk`；WatchAgent `Galaxy-Watch-App/watch-app/app/build/outputs/apk/debug/app-debug.apk`（含睡眠合并 + sleep_score）。
- 服务端已部署 `voice_agent.py`（reasoning_effort none）与 `watch_persona.py`（sleep 字段），`WatchVoiceGateway` 已重启。
- 最后手表屏幕超时/常亮恢复：待收尾时 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、HOME。
- 备注：需要手机开着像素天气权限一次（已授权），后台 Worker 在 Android 前台限制下可能失败，但手机打开 App/收到 watch 刷新时会同步；手表端读取 provider 无需额外权限。
