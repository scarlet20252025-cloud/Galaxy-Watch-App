# 去掉像素天气依赖：小腕中枢（原 WatchAgent Link）与按需蓝牙客户端

日期：2027-01-01（代码与 APK 已构建；小腕中枢尚未安装，PixelWeather 尚未卸载）

## 背景

用户要求：像素天气用不到就删掉；若 WatchAgent 依赖它做蓝牙通信，必须改掉（手表上多一个常驻后台服务耗电）。

原依赖：
- 手表 PixelWeather（`com.scarlet.pixelweather`）的 `WearBtService` 常驻监听 RFCOMM UUID_PUSH；
- 手机 PixelWeather 的 `WeatherBtService` 提供定位（`LOCQ`）和 Samsung Health 睡眠；
- 手表 PixelWeather ContentProvider `/location`、`/sleep`、`/current` 供 WatchAgent 读取。

## 新架构

```
手表 WatchAgent（无常驻监听）
  └─ 高德/三星天气前台时：PhoneLocationBridge → WatchPhoneLink.streamLocation
        RFCOMM 连接手机 UUID_REQUEST，发 LOCS，手机每秒回一行 JSON（长度前缀）
        → 仍是 gps+network test provider 注入，离开即关闭流并移除 provider
  └─ 健康刷新时（90 秒防抖）：WatchPhoneLink.fetchSleep → 发 SLEQ 读一次，10 分钟缓存

小腕中枢 APK：com.scarlet.watchagent.link（watch-app/phone-companion）
  └─ 低重要性前台 LinkService：RFCOMM 监听 UUID_REQUEST（仅定位/睡眠/心跳）
        LOCQ 单次定位 / LOCS 每秒定位流 / SLEQ Samsung Health 睡眠 / PING
  └─ 平台 LocationManager（gps/network/passive，lastKnown + 监听），不使用 Google/Fused；
     睡眠用 Samsung Health Data SDK（复制自原手机像素天气）；无任何天气功能或网络请求。
```

## 改动文件

- 新增 `watch-app/phone-companion/` 模块：`LinkProtocol.kt`、`PhoneLocation.kt`、`SamsungSleep.kt`、`LinkService.kt`、`MainActivity.kt`、`BootReceiver.kt`、Manifest、最小资源、`libs/samsung-health-data-api.aar`；`settings.gradle.kts` include `:phone-companion`。
- 新增 `watch-agent/device/WatchPhoneLink.kt`：RFCOMM 客户端，`streamLocation`（LOCS 流 + 8 秒连接看门狗 + 断线通知）、`fetchLocationOnce`（LOCQ）、`fetchSleep/fetchSleepAsync/cachedSleep`（SLEQ，10 分钟缓存/90 秒防抖）。仅在与手机通信时连接，不创建任何前台服务或监听 socket。
- 重写 `device/PhoneLocationBridge.kt`：不再查询 ContentProvider；改为消费 `WatchPhoneLink` 的定位流；保留原有 gps+network test provider 注入、重注册、45 秒 watchdog、`debugInject` 与停止清理逻辑。
- 修改 `health/HealthManager.kt`：`readPhoneSleep` 读取 `WatchPhoneLink` 缓存并后台刷新，不再访问 PixelWeather provider。
- 清理残余依赖：`PoiSearch.kt` 改用系统 lastKnown + `WatchPhoneLink.fetchLocationOnce`；`VoiceController.kt` / `AgentApp.kt` 移除 `pixel_weather` 上下文（语气问答改由云端按需追问城市）；`DeviceController.kt` “天气”映射改为原生三星天气 `com.samsung.android.watch.weather`；Manifest 移除 `com.scarlet.pixelweather.weather` 查询；删除 `weather/PixelWeather.kt`。
- 构建产物：
  - `watch-app/phone-companion/build/outputs/apk/debug/phone-companion-debug.apk`（约 4.25 MB）
  - `watch-app/app/build/outputs/apk/debug/app-debug.apk`（约 109.9 MB，含导航修复与新蓝牙客户端）

## 手机部署步骤（待用户提供手机 ADB / 开无线调试）

1. 安装 `phone-companion-debug.apk`，打开“WatchAgent 手机桥”。
2. 授予蓝牙、定位、通知；在应用设置把位置改为“始终允许”（后台 `LOCS` 必需），电池设为不受限制/允许后台运行（ColorOS）。
3. 三星健康 → 关于/版本号连点开启“数据读取开发者模式”，回伴侣点“授权三星健康睡眠读取”并允许睡眠。
4. 启动连接服务（Activity onStart 自动启动，BOOT_COMPLETED 可选）。
5. 停用并卸载旧手机 PixelWeather（`com.scarlet.pixelweather`）；否则旧 `WeatherBtService` 仍监听同一 UUID_REQUEST 会抢占连接。
6. 手表端授予 `BLUETOOTH_CONNECT`（`pm grant com.scarlet.watchagent android.permission.BLUETOOTH_CONNECT`），保留 `appops set com.scarlet.watchagent android:mock_location allow`；安装新 WatchAgent APK 并验证：
   - 高德/三星天气前台有定位显示；
   - 离开前台后 `[mock]` provider 0 个、定位流关闭；
   - 睡眠问答能读到 Samsung Health 数据（`SLEQ`）。
7. 验证通过后在手表卸载 PixelWeather（`pm uninstall com.scarlet.pixelweather`），确认无 WatchAgent 依赖后再决定是否归档删除工程目录（当前保留 `ZeusWatch-Pixel` 不删，避免丢参考数据）。

## 真机切换验证（2027-01-01 16:38–16:41）

- 手机安装完整版小腕中枢（包名仍为 `com.scarlet.watchagent.link`，显示名“小腕中枢”），授予蓝牙/定位/后台定位/通知与三星健康全部读取权限。
- 停用旧手机 PixelWeather 后，手表安装新版 WatchAgent（`BLUETOOTH_CONNECT`、`mock_location=allow`）：
  - 高德前台：`WatchPhoneLink: phone peer: name=一加 Ace 2V` → `location stream connected; LOCS sent` → `PhoneLocationBridge: injected phone location as gps+network: lat=23.01859 lon=113.92355 acc=22 source=phone`；手机端 `WatchLinkService: command=LOCS`、`LOCS frames=1 last={...source:phone}`。
  - 退出高德（HOME）后约 1 秒定位流关闭并移除测试 provider；高德重新前台时自动重连。
  - 睡眠：`WatchPhoneLink: SLEQ: sleep updated minutes=243 nights=4`，手机端 `WatchLinkService: command=SLEQ` → `SLEQ reply {"ok":true,...sleep_minutes":243,"sleep_score":61,...}`（与三星健康读取的 4 小时 3 分一致）。
- **PixelWeather 已卸载**：`pm uninstall com.scarlet.pixelweather` 在手表与手机均返回 `Success`；卸载后再次打开高德定位流与 SLEQ 读取仍正常。手表端不再有 WearBtService 常驻监听。
- 注意：SLEQ 与 LOCS 并发测试时曾出现 RFCOMM 第二连接未被及时 accept（高德前台期间触发健康刷新导致 SLEQ 失败）；退出高德、定位流关闭后 SLEQ 正常。健康刷新与导航同时进行的极端场景下，手机会在下一次健康刷新重试睡眠读取。
- 收尾：手表 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、HOME、无 `[mock]` provider。

## 验证记录与当前状态

- 2027-01-01 15:45：子代理 `phone-link` 完成代码，两个构建 `BUILD SUCCESSFUL`。
- 2027-01-01 15:47：清理剩余 PixelWeather 引用后 `:app:assembleDebug` 再次 `BUILD SUCCESSFUL`。
- **尚未安装**新 WatchAgent / 小腕中枢（手表现装仍是 15:39 的导航修复 APK，仍通过旧 PixelWeather 读取定位；手机无线调试端口 46888 处于 offline/未开启）。因此**尚未卸载**手表/手机 PixelWeather；待手机 ADB 可用后完成切换与真机验证。

## 权限与风险

- 小腕中枢需 `BLUETOOTH_CONNECT`、`ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`/`ACCESS_BACKGROUND_LOCATION`、`POST_NOTIFICATIONS`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`、`RECEIVE_BOOT_COMPLETED`、三星健康 `health.READ_SLEEP`。
- 手表 WatchAgent Manifest 新增 `BLUETOOTH_CONNECT`；现有 UI 不会请求该运行时权限，需 `pm grant` 或在系统设置授权，否则 `WatchPhoneLink` 找不到手机并静默失败（高德定位桥失效）。
- Samsung Health Data SDK 睡眠读取需要三星健康开发者模式与手机弹窗授权；新包名需重新授权（授权不随旧应用迁移）。
- 手机定位后台受 ColorOS 电池优化影响；Activity 只弹前台定位，后台“始终允许”需手动设置。
- 新小腕中枢只有定位/睡眠，不再提供天气数据；WatchAgent 语音天气不再注入 `pixel_weather`（LLM 可按用户说的城市查询）。原生三星天气依赖定位桥，不受影响。
