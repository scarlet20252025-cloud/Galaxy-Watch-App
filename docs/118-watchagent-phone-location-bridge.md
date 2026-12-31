# 手机定位共享给手表高德（蓝牙中转）

日期：2027-01-01

## 背景
高德地图手表版只通过 Android `LocationManager` 的 `gps` / `network` provider 获取当前位置；室内没有 GPS 信号，而系统 `network` provider 由 Google GMS 提供（当前不可用，也不使用 Google 定位），所以高德地图把中心放在 (0,0)，界面只剩网格/按钮（“一片空白”）。解决方案：手机（ColorOS 自带国内定位）→ 蓝牙 → 手表 → 作为系统 `network` 定位提供者提供给高德。

## 链路
1. **手机 PixelWeather**（`ZeusWatch-Pixel/phone`，weather-source 实现）：`WeatherBtService` RFCOMM 请求 UUID 监听 `PWRQ`（天气刷新）和 `LOCQ`（定位请求）；收到 `LOCQ` 在后台线程通过系统 `LocationManager`（GPS/NETWORK/PASSIVE lastKnown；过期则 `requestLocationUpdates` 单次最多 4s）读取位置，`BtSync.push` 推 JSON：`{"type":"location","lat":..,"lon":..,"accuracy":..,"time":毫秒,"source":"phone"}`，失败 `{"type":"location","ok":false}`。App 设置页新增“定位共享（手表地图）”授权区块；Manifest 加 FINE/COARSE/BACKGROUND 定位权限；`BtSync.transfer` 加 `@Synchronized` 避免与天气推送竞争。APK `phone/build/outputs/apk/debug/phone-debug.apk` 约 52.3MB（未安装）。
2. **手表 PixelWeather**（`ZeusWatch-Pixel/wear`，weather-watch 实现）：`WearBtSync.requestLocation()` 向手机写 4 字节 `LOCQ`；`WearBtService` 收到 `type=="location"` 存 `WearStore.location_payload`/`location_at`（不覆盖天气）；`WeatherProvider` 新增 `content://com.scarlet.pixelweather.weather/location`（列 `payload`，无则 0 行；缓存缺失或超过 60s 时限频 ≥10s 异步触发 `LOCQ`）。APK `wear/build/outputs/apk/debug/wear-debug.apk`（42.6MB，已安装）。
3. **WatchAgent**（本仓库，lead 实现）：`device/PhoneLocationBridge.kt`
   - `AssistantVolumeAccessibilityService.onAccessibilityEvent` 在 `com.autonavi.minimap.watch` 前台时调用 `PhoneLocationBridge.onAmapForeground()`；离开后约 45s 自动停止。
   - 每 3.5s 查询 `/location`；读到合法 lat/lon 时：首次 `LocationManager.addTestProvider("network", ...)`，随后 `setTestProviderEnabled` + `setTestProviderLocation`；**只覆盖 network，保留真实 GPS**（户外真 GPS 有 lastKnown 时高德优先用 gps）。离开高德 45s 后 `removeTestProvider("network")` 还原。
   - 需要一次性 `adb shell appops set com.scarlet.watchagent android:mock_location allow`（或开发者选项选择模拟位置应用）；Manifest 声明 `ACCESS_MOCK_LOCATION`。
   - 调试入口（debug-only）：`DebugActionReceiver` `location_bridge_inject`（lat/lon 为 `--ed` double）+ `location_bridge_stop`，用于不依赖手机时验证注入；测试后已 stop，已确认 network provider 恢复（无 `[mock]`）。
   - 不调用任何 Google 定位服务。

## 已验证（手表）
- 安装新版 WatchAgent + 手表 PixelWeather；`appops set ... mock_location allow` 成功。
- 打开高德后日志 `PhoneLocationBridge: amap foreground: starting phone-location bridge`；
- `location_bridge_inject 39.9087,116.3975` → `test network provider added` → `injected phone location as network`；`dumpsys location` 显示高德（10204）向 `network` 注册了 BALANCED 请求；高德地图立即显示北京道路底图（截图 `watch-apps/perf/bridge-map.png`，非空白）。
- `location_bridge_stop` → `network provider restored`；`dumpsys location` 无 `[mock]`。

## 待完成/限制
- **手机尚不可 ADB 连接**（192.168.3.39 无线调试未开/端口 offline），新版手机 PixelWeather（含 LOCQ 定位回传）未安装，因此“手机→蓝牙→手表 `/location`→高德显示”全链路真机验证未做；需用户在手机开无线调试并提供 IP:端口。开通后：`adb -P 5041 install -r phone-debug.apk`，授予定位权限（弹窗或 `pm grant ... ACCESS_FINE_LOCATION/ACCESS_COARSE_LOCATION`），打开手机 App 保持蓝牙连接，再在手表打开高德，检查 `PixelPhoneLocation` / `PixelWeatherBt` / `/location`。
- ColorOS 省电策略可能限制后台定位；如息屏取不到位需将本 App 定位设为“始终允许”或打开 App。
- 手机位置精度/来源依赖手机当前定位；手表真实 GPS 户外仍优先（我们只覆盖 network）。
- 系统 `ACCESS_MOCK_LOCATION` appop 是敏感授权，已通过 ADB 为 `com.scarlet.watchagent` 开启并记录；若要撤回：`appops set com.scarlet.watchagent android:mock_location default`（定位桥会失效）。

## 真机全链路验收（2027-01-01 01:17–01:21）
- 手机 OnePlus PHP110 已开无线调试 `192.168.3.39:41809`；安装新版 `phone-debug.apk` 成功，`pm grant` 授予 FINE/COARSE/ BLUETOOTH_CONNECT/POST_NOTIFICATIONS，打开手机 PixelWeather 保持 `com.scarlet.pixelweather/.WeatherBtService` 运行；手机系统定位有真实网络定位 `network 23.02,113.92`（ColorOS 系统定位，无 Google 调用）。
- 手表安装新版 `wear-debug.apk`（含 `/location` + `LOCQ` + weather 容错/空态改动）并打开一次 PixelWeather 让 `.wear.WearBtService` 前台运行；`content query content://com.scarlet.pixelweather.weather/location` 返回：
  `{"type":"location","lat":23.018608,"lon":113.92358,"accuracy":22.5,"time":1798737453033,"source":"phone"}`
- 打开高德（patched 版）后无障碍事件触发定位桥，日志 `PhoneLocationBridge: amap foreground: starting phone-location bridge` → `test network provider added` → `injected phone location as network: lat=23.01861 lon=113.92358 acc=22 source=phone`；高德“我的位置”页正常显示广州角社广场周边道路/蓝点（截图 `watch-apps/perf/phone-loc-map.png`），无任何测试 mock。
- 发现并修复：若外部（如 `adb shell cmd location providers remove-test-provider network`）把我们的 test provider 移除，`providerAdded` 状态会残留导致 `IllegalArgumentException: network provider is not a test provider`；修复为捕获后自动重新 `addTestProvider` + 重试一次，并已重装验证。
- 注意：此功能要求手机端保持新版 PixelWeather 及其 `WeatherBtService` 运行、手机与手表蓝牙连接、手机已有定位；ColorOS 可能在后台杀 App/限制定位，必要时给该 App 后台/始终定位权限。手表侧离开高德 45s 后自动移除 network test provider 还原系统 provider。
