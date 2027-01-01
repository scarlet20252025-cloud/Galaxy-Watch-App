# 原生三星天气接入手机定位桥 + 高德导航语音播报（2027-01-01 11:xx）

## 1. 原生手表天气改用手机定位（不再折腾自建像素天气的天气源）
- 用户指示：自建像素天气每次要打开手机天气 App 才能同步太麻烦；改为把手表**原生三星天气**（`com.samsung.android.watch.weather` 1.1.30.60）的定位通过已有手机定位桥修好，不再继续做自建天气源/补功能。
- 实现（WatchAgent）：
  - `AssistantVolumeAccessibilityService.onAccessibilityEvent` 识别 `com.autonavi.minimap.watch` 和 `com.samsung.android.watch.weather` 前台窗口事件，调用 `PhoneLocationBridge.onLocationAppForeground(context, pkg)`。
  - `PhoneLocationBridge` 在原生天气前台时同样每 1s 读取手表 PixelWeather 的 `content://com.scarlet.pixelweather.weather/location`（手机通过蓝牙 LOCQ 返回的真实 ColorOS 位置），注入 **gps + network** 两个 test provider；离开（HOME/其他前台窗口）后停止并移除，45s 看门狗兜底，`onDestroy` 清理。
  - 未改原生天气应用本身，不调用 Google 定位；仍使用 ColorOS 系统定位作为手机侧来源。
- 真机验证：
  - 打开原生天气后日志：`PhoneLocationBridge: location app foreground (com.samsung.android.watch.weather): starting phone-location bridge` → `network test provider added` → `gps test provider added` → `injected phone location as gps+network: lat=23.01858 lon=113.92359 acc=22 source=phone`。
  - 原生天气界面显示：`东莞市, 当前位置`、`16°`、`大部多云`、`体感温度 15°`、`17°/12°`（截图 `docs/data/watchagent-native-weather-phone-location-20270101.png`）。
  - 与高德共用同一手机定位桥；自建像素天气 App 仅保留作手机定位中继（手机端 `WeatherBtService` 前台服务 + 手表 `/location` provider），不再承担原生天气显示。
- 注意：
  - 手机 ColorOS 在 App 退后台约 15–30s 后冻结进程（前台服务也挡不住）；需在手机设置给「像素天气」开启「允许后台运行/关闭应用速冻」以及定位「始终允许」，否则手表只能拿到最近一次缓存位置；`ACCESS_BACKGROUND_LOCATION` 已通过 ADB 授为 granted=true。
  - 天气相关子代理工作（task-2 默认天气源、task-3 wear 补齐）按用户新方向已暂停，不继续。

## 2. 高德导航语音播报（小腕读 HUD）
- 现状：高德手表版 APK 内含嵌入式 TTS 资源/`AudioLauncher`/`TtsManager`，但实机导航（步行，地图/ HUD 两种视图）期间无 `AudioTrack`/`MediaPlayer`/TTS 日志与音频播放记录（其原生语音未触发）。
- 实现（`device/NavigationAnnouncer.kt` + `AssistantVolumeAccessibilityService`）：
  - 无障碍服务在 Amap 前台时每 1s 读取当前窗口节点：地图导航视图取 `mapModeTitle`，HUD 视图取 `hudModeDetail`（兼容旧 `hudModeTitle`）；不把 `hudModeFirstDes/SecondDes` 的剩余距离/ETA 当指令朗读。
  - 文本按去掉距离数字的 action key 去重；同 action 仅在距离跨入 100m/50m/20m 档且距上次 ≥8s 时再播；换 action 立即播。
  - 通过 `AnnouncementManager.speakOrQueue(ctx, "导航：<指令>", "navigation")` 播报：新增 `"navigation"` 最高优先级（与 reminder 同级 0）；沿用现有规则：用户语音会话优先、DND 不播、队列/去重、ProactiveSpeaker（GPT-SoVITS）失败回退本地 TTS。
  - 非输入法前台窗口切换（HOME/其他 App）时停止 HUD 轮询并重置播报状态；输入法（honeyboard 等）不触发停止；`onDestroy` 清理。
- 真机验证日志（2027-01-01 11:30:52）：
  - `NavigationAnnouncer: navigation announce ok=true action='直行' meters=64 bucket=2 text='直行 64米'`
  - `Announcement: speaking category=navigation text=导航：直行 64米`
  - `ProactiveSpeaker: connected, voice.speak sent chars=9` → `reply text=导航：直行 64米` → `announcement finished ok=true bytes=72320` → `Announcement: speak done ok=true category=navigation`
- 说明：播报使用小腕的音色（GPT-SoVITS）而不是高德原生语音；高德 App 本身未改动。后续测试中高德搜索偶发一直“正在加载/暂无信息”（不是定位注入失败：`dumpsys location` 显示高德收到 655 次位置更新），属于高德服务端/网络波动或重试问题，未在本轮代码中强制重试。

## 3. 变更提交
- 仍沿用 `docs/118` 手机定位桥；本文件追加原生天气与导航播报。
