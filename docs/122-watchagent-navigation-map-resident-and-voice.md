# WatchAgent 高德导航：自动地图路线页、常驻前台与持续语音播报

日期：2027-01-01

## 用户反馈

- 导航运行时到路口只有震动，没有实时语音播报。
- 导航界面只有文字信息，没有路线地图页面。
- 离开导航再返回容易变成高德设置页，或息屏一会儿再打开需要重新搜索、重新规划。
- 希望导航页面常驻前台，避免重复操作。

## 根因

1. **HUD 读取依赖无障碍事件**：`AssistantVolumeAccessibilityService` 原先只在收到高德包的 `AccessibilityEvent` 后启动 1 秒轮询，并在任何非高德、非输入法窗口变化时停止轮询。高德导航 HUD 的 `hudModeDetail`/`mapModeTitle` 文本更新常不产生可依赖的无障碍事件，且 AppControl 操作或系统窗口切换会把轮询停掉；结果只有导航开始时的第一条播报（甚至没有），后续路口只剩高德自身震动。
2. **高德默认进入文字 HUD 模式**：高德手表版 `NaviPage` 本身同时有 `hudModeView` 与 `mapModeView/mapView` 两套视图，`switchModeBtn` 可在两者间切换；自动化只完成到开始导航，从未点击 `switchModeBtn`，所以一直停留在纯文字 HUD。
3. **导航没有前台保活**：高德 Watch 导航页面不会自己常亮，系统 15 秒超时后息屏/AOD；WatchAgent 也没有在导航期间持有屏幕唤醒锁，无 `NavigationSession` 在离开后自动恢复。
4. **主页/表盘不算离开**：系统 Home/SysUI 被当作瞬态窗口过滤，导致“离开高德”状态没有记录，唤醒锁也没有释放或恢复逻辑。

## 实现

### 1. 常驻 HUD 轮询（`AssistantVolumeAccessibilityService.kt`）

- `onServiceConnected` 立即 `startHudPolling()`；`hudPollRunnable` 每 **900ms** 读取一次当前窗口，不再依赖高德发 AccessibilityEvent，也不在非高德窗口切换时停止轮询。
- 仅当 `rootInActiveWindow.packageName == com.autonavi.minimap.watch` 时读取 HUD 节点；非高德窗口且不是输入法/权限弹窗时，调用 `NavigationSession.onLeftAmap()` 并重置 `NavigationAnnouncer`。
- 读取 `hudModeDetail` → `mapModeTitle` → `hudModeTitle`（兼容文字 HUD 与地图导航模式）；设置页检测 `btnAbout/btnService/btnPrivacy`。
- 高德 HUD 未出现时继续保留 `NavigationSession.onReturnedNoHud()`，负责返回无 HUD 时的自动恢复。

### 2. 导航开始自动切到地图路线页（`AppControl.kt`）

- 新增 `amapNavigationStarted(root)`：识别 `hudModeTitle/hudModeDetail/closeBtn/mapModeTitle/mapModeBtn/switchModeBtn`。
- 新增 `finishAmapNaviInMapMode(dest, mode, attempt)`：检测到文字 HUD 的 `switchModeBtn` 时点击一次（最多 2 次尝试，每次间隔 850ms），进入 `mapView/mapModeView` 地图导航页后再结束流程；已在地图模式则直接完成。
- `waitAmapRoute`、`waitAmapPlan` 完成后统一走该函数；提示“已用高德开始X导航去Y，地图模式已打开”。

### 3. 导航会话与常驻前台（新文件 `NavigationSession.kt`）

- 内存状态：`active`、`dest`、`mode`、`leftWhileNavigating`、`restoring`、`restoreAttempts`、`noHudSince`。
- `start(context, dest, mode)`：DeviceController `amap_navigate` 成功后调用；记录目的地/步行或骑行，并申请 `PowerManager.SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP | ON_AFTER_RELEASE`（持有上限 6 小时）。
- `onHudVisible()`：HUD/地图导航页可见时清除离开标记、恢复次数并持有唤醒锁。
- `onLeftAmap()`：检测到 Home/SysUI 或其他非高德前台时置离开标记并释放唤醒锁（幂等，避免反复释放）。
- `onReturnedNoHud(context, settingsPage)`：如果离开过导航且回到高德时无 HUD（包括设置页/首页），自动调用 `AppControl.amapNavigate(dest, mode)` 重新进入同目的地导航并切回地图模式，最多 2 次、最小间隔 4 秒；若未离开过，高德前台无 HUD 持续 2.5 秒则清除会话并释放唤醒锁。
- 设置页且没有可恢复导航时，900ms 轮询会自动执行 `GLOBAL_ACTION_BACK` 退出高德设置页（约 2.2 秒节流）。
- `clear()`：离开导航（HUD 消失满 2.5 秒或结束）时清除状态并释放唤醒锁。

### 4. 语音播报（`NavigationAnnouncer.kt` 保持原有策略）

- 输入来自 900ms 持续轮询的 HUD 文本；动作变化（如“直行”→“左转”）立即播报；距离进入 100/50/20m 档且距上次播报 ≥8 秒时再次播报；相同文本 8 秒内去重。
- 声音走现有 `AnnouncementManager`（navigation 优先级）→ `ProactiveSpeaker` → PCSERVER GPT-SoVITS 小腕音色，而不是高德内置 TTS。

### 5. 其他

- `LocalVoiceCommands.kt` 支持“月明湖怎么走？”这类不带“去/到”的导航指令（仍支持模糊目的地走候选）。
- `DeviceController.kt` 在导航成功后调用 `NavigationSession.start(app, dest, mode)`。

## 真机验证（Galaxy Watch7 SM-L310，Android 16 / Wear OS 7）

- 自动切换地图：`AppControl: amap nav started in HUD mode: switching to route map view` → `click id=.../switchModeBtn` → `finish ok=true msg=已用高德开始步行导航去角社广场，地图模式已打开`；UI 出现 `mapView`、`mapModeTitle=直行 64米`、`mapModeBtn`、`mapTips=点击切换视图`，截图 `docs/data/watchagent-navigation-map-20270101.png`。
- 语音播报：900ms 轮询日志 `NavigationAnnouncer: navigation announce ok=true action='从当前位置出发' ...`、`action='直行' meters=64 bucket=2 text='直行 64米'`；`Announcement: speaking category=navigation` → `ProactiveSpeaker: reply text=导航：直行 64米` → `announcement finished ok=true bytes=67200`。
- 屏幕常亮：`screen_off_timeout=15000`、`stay_on_while_plugged_in=0` 下导航开始后 20 秒 `mWakefulness=Awake`，`dumpsys power` 显示 `SCREEN_BRIGHT_WAKE_LOCK 'WatchAgent:navigation' ... ACQUIRE_CAUSES_WAKEUP ...`。
- 离开/返回：按 HOME 后日志 `home/sysui foreground ... stopping phone-location bridge soon` → `NavigationSession: navigation screen wake lock released` → `left Amap while navigating dest='角社广场'; will restore on return`；唤醒后重新打开高德仍显示地图导航路线页（`mapView`），并重新 `navigation screen wake lock acquired`；关掉导航后 `navigation session cleared` 且唤醒锁释放。
- 收尾恢复：`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、无 `[mock]` test provider、HOME。

## 已知限制与说明

- 高德手表版本体地图仍为约 9–10fps 纯 CPU Canvas 渲染（见 docs/119），本次不改变其帧率；只增加地图导航页入口与 WatchAgent 侧播报/常驻逻辑。
- 唤醒锁只在导航 HUD/地图可见时持有，离开高德或关闭导航即释放；如用户手动长按电源熄屏，系统可能仍进入 AOD，再次点亮后回到高德导航页可继续。
- 真机步行到真实路口的多轮播报未在本次自动化中完整模拟，但配置、持续轮询、地图视图与播报链路均有真机日志与截图证据。
