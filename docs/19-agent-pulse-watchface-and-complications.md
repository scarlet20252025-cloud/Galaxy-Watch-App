# Agent Pulse WFF 表盘与复杂功能数据源（2026-12-25）

> 目标：实现 [docs/14](14-watchface-resources-and-design.md) 中推荐的 **方案 A「Agent Pulse」**——普通 Wear OS 表盘（Watch Face Format，XML，无代码）＋手表 App 里的两个复杂功能数据源，让表盘只读显示「Agent 状态」与「待审批数量」，点击打开 WatchAgent。
> 结果：**已构建、已安装、已设为当前表盘并绑定两个 Agent 复杂功能，真机显示 `待审批` + `3 项待批`**。已知问题已于 2026-12-25 第 12 轮复测确认：审批后表盘并非不刷新，而是由 `ComplicationDataRateLimitedEvaluator` 调度，约 **17 秒**后完成 `3 项待批 → 2 项待批` 刷新（见第 6 节）。

## 1. 新增文件

### 1.1 独立 WFF 表盘模块：`watch-app/watchface/`

| 文件 | 说明 |
|---|---|
| `watch-app/watchface/build.gradle.kts` | 独立 `com.android.application` 模块，`namespace/applicationId = com.scarlet.watchagent.watchface`，minSdk 34 / compileSdk 35 / targetSdk 35 |
| `watch-app/watchface/src/main/AndroidManifest.xml` | `android:hasCode="false"`（WFF 要求无代码）；`com.google.android.wearable.standalone=true`；`<property android:name="com.google.wear.watchface.format.version" android:value="2"/>` |
| `watch-app/watchface/src/main/res/raw/watchface.xml` | WFF v2 表盘：数字时钟 + 2 个 `ComplicationSlot` |
| `watch-app/watchface/src/main/res/xml/watch_face_info.xml` | 仅 `<Preview value="@drawable/preview"/>`（唯一必需项） |
| `watch-app/watchface/src/main/res/drawable/preview.png` | 450×450 预览图（PIL 生成：10:08 / 空闲 / 3 待审批） |
| `watch-app/watchface/src/main/res/values/strings.xml` | `Agent Pulse`、槽位显示名 |
| `watch-app/settings.gradle.kts` | 增加 `include(":watchface")` |

**表盘布局（450×450 坐标系）**

- `DigitalClock` + `TimeText`：时间居中，y≈108–238；交互模式 118sp MEDIUM 白字，AOD 模式 118sp THIN 白字（交互时间在 AOD 下 alpha=0，AOD 时间在交互下 alpha=0）；
- **槽位 1**（`slotId=1`，displayName `agent_status_label`）：`x=105 y=244 w=240 h=64`，`SHORT_TEXT`，绿色 `#00E5A0`，显示「空闲 / 工作中 / 待审批 / 出错 / 离线 / 同步中」；
- **槽位 2**（`slotId=2`，displayName `pending_approvals_label`）：`x=135 y=312 w=180 h=56`，`SHORT_TEXT`，琥珀色 `#FFB74D`，显示「N 项待批 / 无待批 / —」；
- 两个槽位 `supportedTypes="SHORT_TEXT EMPTY"`（**必须含 `EMPTY`**，否则运行时 `defaultDataSourcePolicy.systemDataSourceFallbackDefaultType EMPTY must be in the supportedTypes list` 报错，见第 4 节）；
- 两个槽位在 AOD 下隐藏（`Variant mode="AMBIENT" target="alpha" value="0"`），AOD 只留时间；
- 复杂功能数据的 `tapAction` 是打开 `MainActivity` 的 `PendingIntent`（表盘只做入口，不在表盘直接审批）。

### 1.2 手表 App 内的复杂功能数据源与运行时

| 文件 | 说明 |
|---|---|
| `watch-app/app/src/main/java/com/scarlet/watchagent/complications/AgentComplications.kt` | 抽象基类 `AgentComplicationService : SuspendingComplicationDataSourceService`，两个子类：`AgentStatusComplicationService`（状态）、`AgentPendingComplicationService`（待批数/占位 `—`）；返回 `ShortTextComplicationData`（带点击打开 App 的 `PendingIntent`），支持 `SHORT_TEXT`；`getPreviewData` 返回预览文本 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/network/AgentRuntime.kt` | 进程级单例：`store`、`client`，`ensureStarted(context)` 启动 WSS；`store.onSummaryChanged` 时用 `ComplicationDataSourceUpdateRequester.create(ctx, ComponentName(...))` 请求更新两个数据源 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/network/AgentStore.kt` | 新增 `@Volatile snapshotReceived / agentSummary / pendingCount` 与 `refreshSummary()`；状态/审批/快照/连接变化后刷新 summary（离线→`离线`、未收快照→`同步中`、有待审批→`待审批`、有运行中→`工作中`、有错误→`出错`、否则`空闲`） |
| `watch-app/app/src/main/AndroidManifest.xml` | 注册上述两个服务：`exported=true`、`permission=com.google.android.wearable.permission.BIND_COMPLICATION_PROVIDER`、intent-filter `android.support.wearable.complications.ACTION_COMPLICATION_UPDATE_REQUEST`、`SUPPORTED_TYPES=SHORT_TEXT`、`UPDATE_PERIOD_SECONDS=300` |
| `watch-app/app/src/main/res/values/strings.xml` | `Agent 状态`、`待审批` 服务名 |
| `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt` | 改用 `AgentRuntime.store/client`；`DisposableEffect` 只调 `AgentRuntime.ensureStarted(context)`，不再在 `onDispose` 里 shutdown（这样退出 UI 后控制面连接和复杂功能仍能工作） |
| `watch-app/app/build.gradle.kts` | 新增 `androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1`（1.3.0 也可，但 1.2.1 与当前 compileSdk 35 兼容） |

数据流：

```
Mock 网关 / 真实网关 → WSS → AgentRuntime.client → AgentStore
  → refreshSummary() → agentSummary / pendingCount（@Volatile）
  → ComplicationDataSourceService.onComplicationRequest() → ShortTextComplicationData
  → Wear OS 复杂功能宿主 → WFF ComplicationSlot → Agent Pulse 表盘
  → 点击槽位 → PendingIntent → MainActivity
```

## 2. 构建、安装、设置（实测命令）

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
export JAVA_HOME="C:/Program Files/Java/jdk-17"
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain :watchface:assembleDebug
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain :app:assembleDebug

ADB="E:/Android/Sdk/platform-tools/adb.exe"
S="192.168.137.184:44357"
"$ADB" -s "$S" install -r watchface/build/outputs/apk/debug/watchface-debug.apk
"$ADB" -s "$S" install -r app/build/outputs/apk/debug/app-debug.apk

# 设为当前表盘（包名 = applicationId）
"$ADB" -s "$S" shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
  --es operation set-watchface --es watchFaceId com.scarlet.watchagent.watchface
```

绑定复杂功能（**`--ei slot` 不是 WFF 的 `slotId`，而是 11 + 槽位在表中的序号**：本项目第 1 个槽位用 11、第 2 个用 12；`--ei type 3` 表示 `SHORT_TEXT`）：

```bash
"$ADB" -s "$S" shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
  --es operation set-complication \
  --ecn component 'com.scarlet.watchagent/com.scarlet.watchagent.complications.AgentStatusComplicationService' \
  --es watchFaceId 'com.scarlet.watchagent.watchface' --ei slot 11 --ei type 3

"$ADB" -s "$S" shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
  --es operation set-complication \
  --ecn component 'com.scarlet.watchagent/com.scarlet.watchagent.complications.AgentPendingComplicationService' \
  --es watchFaceId 'com.scarlet.watchagent.watchface' --ei slot 12 --ei type 3
```

返回 `Broadcast completed: result=1, data="Favorite Id=[4]"` 即成功；`result=2` 的 `IndexOutOfBoundsException: Complication slot is out of range` 说明 slot 编号不对（试过 0–5、10、13–16 均失败，11/12 成功）。

## 3. 真机验证（SM-L310，2026-12-25 14:33–14:35）

- `:watchface:assembleDebug` 与 `:app:assembleDebug` 均 BUILD SUCCESSFUL；两个 APK 均 `adb install -r` 成功。
- 设为当前表盘后，`dumpsys activity activities` 显示顶层窗口为 `com.google.wear.watchface.runtime.DeclarativeWatchFaceRuntime0`；截图确认新布局：大号时间 + 三个状态圆点/图标（系统通知指示）。无复杂功能数据时槽位为空。
- 绑定两个数据源后再回到表盘（截图 [screenshot-agent-pulse-face-20261225.png](data/screenshot-agent-pulse-face-20261225.png)，14:33）：

```
            14:33
          待审批        ← 槽位 1（AgentStatusComplicationService，绿色）
        3 项待批        ← 槽位 2（AgentPendingComplicationService，琥珀色）
```

- 系统日志（`adb logcat`）确认：
  - `DebugSurfaceReceiver` 成功把两个 provider 分别设置到 `watchFaceSlotId=11/12`；
  - `ComplicationsUpdateController] processComplicationData ... watchFaceSlotId=11 ... AgentStatusComplicationService` 与 `watchFaceSlotId=12 ... AgentPendingComplicationService`；
  - `DWF:WearComplicationProvider: [12:SHORT_TEXT] com.scarlet.watchagent/...AgentPendingComplicationService`；
  - `DWF:DeclarativeWatchFaceRuntime: CanvasComplication loadData for: com.scarlet.watchagent.watchface`。
- 在 App 内点「允许一次」处理 a1 后：
  - 网关日志：`resolved a1 allow_once seq 4`；
  - App 主页显示 `4 会话 · 2 待审批`；
  - 系统日志出现 `[ProviderRequestReceiver]requestUpdates com.scarlet.watchagent/.complications.AgentStatusComplicationService`（两次）与 `AgentPendingComplicationService`（两次）——说明 `ComplicationDataSourceUpdateRequester` 生效；
  - 但表盘仍显示「3 项待批」。`ComplicationDataRateLimitedEvaluator` 日志显示 `Schedule triggered by watch face turning visible.`，说明系统对 provider 主动更新做了限流/延迟，表盘没有立即刷新（见第 4 节）。

## 4. 踩过的坑

1. **`supportedTypes` 必须包含 `EMPTY`**：最初两个槽位只写 `SHORT_TEXT`，`set-watchface` 成功但 `WearServices` 报 `defaultDataSourcePolicy.systemDataSourceFallbackDefaultType EMPTY must be in the supportedTypes list: [SHORT_TEXT]`，表盘无法编辑/绑定复杂功能。改成 `SHORT_TEXT EMPTY` 后正常。
2. **`DEBUG_SURFACE set-complication` 的 `slot` 参数不是 WFF `slotId`**：样本 README 的 11–15 对应槽位序号 0–4。我们两个槽位（slotId 1、2）实际用 11、12 成功；用 0/1/2 等直接报 `Complication slot is out of range`。
3. **WFF `hasCode=false` 与 `format.version=2`**：表盘 APK 不能含代码；`watch_face_info.xml` 只需要 `Preview`。`<property>` 在 manifest 里声明格式版本（2）。
4. **WFF 表盘的 `ComplicationSlot` 默认可点/touchable 是系统行为**；槽位点击动作由 `ShortTextComplicationData.tapAction` 的 `PendingIntent` 决定。
5. **系统限流**：provider 通过 `ComplicationDataSourceUpdateRequester` 主动请求更新是“尽力而为”，Wear OS 会按 `ComplicationDataRateLimitedEvaluator` 调度；`UPDATE_PERIOD_SECONDS=300` 下不会即时刷新。要验证实时刷新，需要在表盘可见时再触发一次状态变化，或等下一次系统调度；本次未能立即验证到 2 项待批。后续可以把 `UPDATE_PERIOD_SECONDS` 调小（如 0，仅靠 provider requestUpdate）或增加更明确的刷新验证，并记录系统的实际延迟。
6. **同一进程**：`ps -A` 确认 UI 与复杂功能服务都在 `com.scarlet.watchagent` 单进程；`AgentRuntime` 单例共享状态，无需跨进程通信。
7. 调试期间 `AgentRuntime` 常驻连接；最终发布前要评估后台连接的生命周期/耗电（应由前台服务/Tile/表盘触发时再连接，或加开关）。

## 5. 后续

- 验证并优化表盘动态刷新：调整 `UPDATE_PERIOD_SECONDS`，或在表盘可见时触发审批变化，确认「3 项待批 → 2 项待批」能在可接受时间内刷新；记录真实延迟。
- 2026-12-25 第 4 轮补充观察：重装 App 后重新绑定复杂功能时，若系统未实际调用 DataSource（日志无 `AgentComp` 输出），表盘会显示 `getPreviewData` 的占位文本「空闲 / 3 项待批」；需要排查 provider 请求时机/缓存与权限，并确保日志里能看到 `AgentComp` 的实时状态输出。已在 `AgentComplications.kt` 增加 `currentText()` 的 `Log.i("AgentComp", ...)` 诊断日志。该问题未在本轮解决。
- 验证点击槽位 → 打开 `MainActivity` 的 `PendingIntent`。
- 表盘视觉迭代：可加状态图标（`MONOCHROMATIC_IMAGE`）/进度环、AOD 状态点；用 WFF validator 校验。
- 处理进程死亡/启动：表盘首帧可能显示 `—`，runtime 重连并收到快照后会刷新。
- 对接真实 Agent 网关（DSH relay/AAP），替换 Mock 数据；语音 MVP。

## 6. 第 12 轮复测：表盘刷新延迟约 17 秒（已解决疑问）

2026-12-25 16:00 真机复测（App 已连接，current watch face = Agent Pulse，待审批 3 项）：

1. 打开 App → 审批中心 → `shell / 运行 adb connect 192.168.137.184:44357` → 点「允许一次」。
2. 网关日志：`resolved a1 allow_once seq 11`；App 内回到会话显示「运行中」。
3. 按 HOME 回到表盘，立即截图（16:00:05）仍为 `待审批 / 3 项待批`；
4. 等待后系统日志出现（16:00:08.928）：

```
ComplicationDataRateLimitedEvaluator: New evaluation for watchFaceSlotId=11 ...
ComplicationDataRateLimitedEvaluator: First evaluation or previous evaluation was NO_DATA ... sending data immediately
DWF:WearComplicationProvider: [11:TEXT] "待审批"
DWF:WearComplicationProvider: [12:TEXT] "2 项待批"
```

5. `15:59:51` App 侧的 `requestUpdates` 确实发出；系统在 `15:59:57` 记录
   `Schedule triggered by watch face turning visible.`，随后约 17 秒完成新数据评估与显示；
6. 16:00:53 再次截图，表盘显示 `待审批 / 2 项待批`（`docs/data/screenshot-agent-pulse-2pending-20261225.png`）：

结论：provider → 系统调度 → WFF 槽位链路正常；延迟来自 Wear OS 的复杂功能限流（保护电量），
不是数据源逻辑错误，也不是复杂功能绑定失效。若后续希望更快，可评估把
`UPDATE_PERIOD_SECONDS` 从 300 调为 0（只由 provider requestUpdate 驱动）并实测系统实际最短刷新间隔；
本轮不贸然改，以免增加耗电与系统调度不确定性。

另：测量期间系统弹出了三星健康隐私提示和「健身器材未连接」toast，会临时覆盖槽位区域；
关闭提示后表盘显示恢复正常。测试时需先把这类系统弹层清掉。
