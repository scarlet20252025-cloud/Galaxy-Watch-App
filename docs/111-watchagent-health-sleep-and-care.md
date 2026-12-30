# 111 — 健康权限修复、睡眠记录与作息关怀人格（2026-12-30）

## 背景
用户反馈：小腕没有分析睡眠状况；称呼健康数据时权限提示混乱；希望人格会更关心用户的不良作息/习惯，并更全面自觉地关怀。

## 根因
1. **Health Connect 在 Wear OS 上不可用**：`HealthConnectClient.getOrCreate(ctx)` 抛
   `NullPointerException: null cannot be cast to non-null type android.health.connect.HealthConnectManager`。
   `getSdkStatus()` 仍返回 AVAILABLE，导致旧代码以为权限未开并引导用户去“健康连接”，且长期
   `health_connect_granted=0/8`；`HealthSetupActivity` 弹出的 Health Connect 权限页只显示心率/血氧两项。
2. **权限全 false 时旧健康数值残留**：`snapshot()` 未清空 stale 字段，LLM 可能一边说没权限一边引用旧静息心率/热量。
3. **睡眠数据无法从第三方手表 App 读取**：三星健康私有 Provider 有签名校验；Health Services 被动能力只有
   步数/距离/热量/楼层/海拔/心率，没有睡眠。因此即使权限齐全，睡眠字段也一直为空并被跳过。
4. **人格规则缺少作息关怀**：健康回答只做数值总结，没有针对熬夜/睡眠不足/久坐的主动关心。

## 改动
### 手表端 `watch-app/app/src/main/java/com/scarlet/watchagent/health/HealthManager.kt`
- `healthConnectAvailable()` 实际探测 `getOrCreate(...).permissionController.getGrantedPermissions()`，捕获异常后缓存
  false，避免反复尝试与误报；`health_connect_supported=false`。
- `permissionStatus()` 改为 `body_sensors` / `activity_recognition` / `core_all`，以及 `health_connect_supported`；
  不再要求 Health Connect 权限。`HealthSetupActivity` 只引导身体传感器/身体活动授权，Toast 提示相应权限。
- `snapshot()`：没有任何健康权限时把所有健康字段清空；新增 `missing` 字段数组；返回
  `sleep_start_ms`、`sleep_7d_avg_minutes`、`sleep_7d_nights`、`sleep_manual` 等字段。
- 新增 `logManualSleep(ctx, minutes, startMs, endMs)`：持久化最近一次手动睡眠与 8 天历史，用于平均睡眠趋势。
- 读取 Health Connect 睡眠的记录代码保留，但本机不可用时不报错不误导。

### 手表端 `device/DeviceController.kt` 与语音动作
- 新增动作 `sleep_log`：`minutes`（30–1440），可选 `text="就寝-起床"`（如 `23:30-07:00`）。
  手表解析睡眠区间并写入 `HealthManager.logManualSleep`，Toast 确认。
- `DeviceController` 增加 `health_connect` 设置页跳转（可作为系统入口保留）。
- `tools/mock-gateway/voice_actions.py`：
  - 新增 `sleep_log` 动作规范与参数校验（30–1440 分钟）。
  - 快速解析：`昨晚睡了7小时`、`昨晚只睡了5个半小时`、`昨天睡了6小时30分钟`、`昨晚1点半睡今早8点起`、
    `昨晚11点半睡，今早7点起` 等；自动换算夜间 12 小时制就寝时间与时长；排除“昨晚定了8小时闹钟/打算睡8小时”。
  - 回复按睡眠时长给简短关心；<7 小时提示“睡得有点少，中午记得补个觉呀”；熬夜（0–4 点睡）提示“睡得太晚啦”。
- `tools/mock-gateway/voice_agent.py`：`watch_action` 增加 `minutes` 参数；系统提示增加 `sleep_log` 与睡眠不可读时
  如实说明并邀请用户告知昨晚睡眠时长。

### 人格与提示 `tools/mock-gateway/watch_persona.py`
- 健康权限规则：只核对 `body_sensors`/`activity_recognition`/`core_all`；权限 false 时明确说哪个权限没开并引导
  “开启健康监测”；不得报数值、不得把残缺数据说成“都正常”；明确说明手表 Health Connect 不可用，不要叫用户去开健康连接。
- 睡眠分析与作息关怀：有睡眠数据时分析昨晚时长、入睡/起床时间（是否熬夜）、近 7 晚平均与天数；睡眠不足/熬夜先共情
  再给具体轻量建议；**睡眠字段缺失时如实说“手表现在还没读到你的睡眠数据”，并邀请用户直接说昨晚睡了多久/几点睡几点起，
  用 `sleep_log` 记下来**；日常聊天/早晚问候/电话静默主动开口时，如果记忆里有熬夜、久坐、喝水少、最近忙项目等习惯，
  偶尔自然关心一句，最多一句、不说教、不臆测。
- `HealthSetupActivity`、`DebugActionReceiver`（debug）支持 `minutes` 调试广播。

### 服务端与部署
- 上传 `voice_actions.py`、`voice_agent.py`、`watch_persona.py`、`test_watch_persona.py` 到 PCSERVER，重启
  `WatchVoiceGateway`；Hub 恢复 `backend:true`，`gptsovits reply cache prewarmed: 33/33`。

## 验证
- 本地单测：`python -m unittest test_voice_actions test_watch_persona test_voice_memory` → **138 tests OK (skipped=1)**
  （新增 `SleepLogTests` 4 项：快速解析、时间区间、不劫持闹钟、人格提示含权限/睡眠/关怀规则）。
- 手表真机日志（`SM-L310`）：
  - `manual sleep logged minutes=390 start=1798565400000 end=1798588800000`（通过调试广播 `sleep_log minutes=390 text=01:30-08:00`）。
  - `health connect unsupported on this device: NullPointerException: null cannot be cast to non-null type android.health.connect.HealthConnectManager`
    → 只记录一次并缓存不支持，不再反复尝试。
  - `refresh start: health_connect_granted=0/8 runtime=true`，被动监听注册成功，`refresh snapshot: {"heart_rate":70,...}`。
- 睡眠上下文注入说明：`snapshot()` 把手动睡眠合并为 `sleep_minutes=390`、`sleep_start_ms`、`sleep_end_ms`、
  `sleep_manual=true`；`sleep_7d_avg_minutes/sleep_7d_nights` 从 8 天历史计算；健康权限全无时所有健康字段为 null。
- 手表最终 APK 已构建安装（debug）；测试后恢复 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、HOME，
  并清除调试用手动睡眠记录（避免把 6.5 小时测试数据留在真实健康状态里）。

## 已知边界
- 三星健康睡眠原始数据第三方手表 App 不可读取；**自动睡眠分析需用户用语音告知，或后续由手机端桥接同步**；
  当前已提供可靠的语音 `sleep_log` 与人格化作息关怀，不再静默跳过或误报权限。
- Health Connect 权限页不再作为必选步骤；身体传感器/身体活动权限仍是心率、步数、被动监测的数据来源。
- 本机 `HealthConnectClient` 1.1.0-alpha07 与 Wear OS 16 的 HealthConnectManager 不兼容（NPE）；保留代码以便设备/版本支持时启用。
