# 高德手表版空白与卡顿：根因、手机定位共享与性能结论（2027-01-01）

## 1. 空白 = 没有定位，不是渲染/资源/网络
- 高德 `com.autonavi.minimap.watch` 1.1.0 只通过系统 `LocationManager` 取 `gps`/`network`（1s 间隔，无 AMap Location SDK、无 Google Fused）。
- 手表所在网络下 GMS network provider 不可用（last location=null），室内 GPS 无星，高德搜索返回“暂无信息”、地图中心落到 (0,0)（tileCache 出现 `15-16384-16384-*` 179B 空 PNG），界面只剩浅灰网格/一片空白。
- `SecurityGuardSign: init middleTier failed`、`JAVAWatchEngine ... renderService:null` 是伴随噪声，有定位时瓦片/道路/地名均正常。
- 搜索/路线/导航 HUD 页本身帧耗时正常（路线 p50 9ms/p90 26ms）；卡的是地图平移/缩放页。

## 2. 手机→手表定位共享（已真机全链路验证）
- 手机端（`ZeusWatch-Pixel/phone`，非 git）：`PhoneLocation.kt` 用系统 ColorOS `LocationManager`（不调用 Google/Fused）；`WeatherBtService` 改前台服务（`pixel_location_sync` 常驻静默通知，`FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE`），`accept()` 阻塞+异常重建，`LOCQ` 命令返回 `{type:"location",lat,lon,accuracy,time,source:"phone"}`；`BtSync` 传输加同步锁。
- 手表 PixelWeather（`ZeusWatch-Pixel/wear`）：`WearBtSync.requestLocation()` / `WearStore` 独立 `location_payload` / `WearBtService` 保存 location 推送 / `WeatherProvider` 新增 `content://com.scarlet.pixelweather.weather/location`（缺失或超过 60s 异步限频 10s 请求 `LOCQ`；不阻塞 query，不覆盖天气）。
- WatchAgent（本仓库）：
  - `PhoneLocationBridge.kt`：Amap 在前台时每 1s 读 `/location`，把它注入 **gps + network** 两个 test provider（`appops set com.scarlet.watchagent android:mock_location allow`，一次性），并保留真实 provider 对象直到移除；离开 Amap（HOME/SysUI 窗口事件约 1s 内）或 45s 看门狗（独立于 provider 查询）自动移除两个 test provider，恢复真实 gps/network。`onDestroy` 也做清理。
  - `AppControl.kt`：`waitAmapResults` 的 `tv_empty` 判定从约 1.1s 放宽至约 5s（等定位刷新/搜索加载）；30s/22s 超时不变。
  - 无障碍服务把 Amap 前台事件交给桥；已注册。
- 验证日志：
  - 手机 PixelWeather 服务：`isForeground=true foregroundId=7001 types=00000010`；`pm grant ACCESS_BACKGROUND_LOCATION` 后 granted=true（ColorOS 仍可能冻结后台进程，见 §5）。
  - 手表 `/location`：`{"type":"location","lat":23.018608,"lon":113.92357999999999,"accuracy":22.5,"time":1798738734427,"source":"phone"}`。
  - 打开高德：`PhoneLocationBridge: amap foreground...` → `injected phone location as gps+network: lat=23.01861 lon=113.92358 acc=22 source=phone`；高德“我的位置”显示广州角社广场周边道路（`docs/data/watchagent-phone-location-map-20270101.png`）；HOME 后 `home/sysui foreground...` → `stopping...` → `gps/network providers restored`，`dumpsys location` 中 `[mock]` 计数 0。
  - 官方原版高德全流程（真实手机定位）：`amap_navigate 天安门广场 walk` → 搜索结果 3 条 → 路线页（footNaviEtaBg）→ 方案页 → 首次提示“同意”→ `finish ok=true msg=已用高德开始步行导航去天安门广场`（约 7.3s）；回到首页 4s 内 test provider 全部清理。
  - 之前重打包 v1 高德（复用帧 Bitmap）在手机定位下搜索出现“暂无信息/一直加载”，无法完成自动导航；已卸载并回滚安装官方原版 APK（`watch-apps/amap-watch-2026.10.11.apk`，sha256 `1009c268…`），隐私声明已同意、权限已重授。**最终保留官方原版高德**。

## 3. 高德性能：Java 层优化到顶仍约 9–10fps
- 完整报告见 `docs/data/amap-perf-report-20270101.md`（含命令/数据/回滚）。摘要：
  - 基线拖动 9.14/9.17/9.25 fps（37–39 帧/4s，帧间隔约 109ms，CPU 单核 61–71%）。
  - AOT speed：9.11/9.12 fps（无变化）；冷启动中位 731ms → 555ms。
  - 重打包 v1（复用 320×320 ARGB_4444 帧 Bitmap）：9.10/9.24 fps（不变），HeapTaskDaemon 87%→43%、CPU 略降；v2（lockHardwareCanvas）9.14/9.20 fps；v3（跳过全部文本布局绘制）9.51/9.48 fps（仅快 ~3%）。
  - 100Hz 注入触摸仍 9.44fps；CPU 仅 0.5–0.8 核，帧间隔稳定 90–125ms → 瓶颈在 native `libGNaviWatch.so` 的渲染调度或固定 ~100ms/帧预算，需 perfetto/simpleperf + native 逆向才能突破；Java 层已无更多收益。
- 最终保留的系统优化：AOT speed；动画 scale 0/0/0（`window/transition/animator`，回滚改回 0.5）。v1 重打包因搜索回归且无 fps 收益已不保留。
- 注意：重装清掉了高德旧数据（仅一条最近搜索 + 4.8MB 瓦片缓存），现已重新同意声明/授定位等权限；AppControl 节点 id 未变（全流程已复测通过）。

## 4. 手机端注意事项
- 手机需安装新版像素天气（带前台定位服务）并保持蓝牙连接；首次需同意蓝牙/定位权限。
- ColorOS 会在 App 退后台约 15–30s 后冻结整个进程（前台服务也挡不住），后台期间手表 `LOCQ` 可能拿不到新位置；长时间脱离手机前景使用需在系统设置给「像素天气」开启「允许后台运行/关闭应用速冻」以及定位「始终允许」（`ACCESS_BACKGROUND_LOCATION` 已通过 ADB 授予 granted=true，但 ColorOS 冻结仍需手动加白名单）。
- 屏幕/息屏时 ColorOS 也可能限制定位；手表拿不到新 payload 时会继续使用最近一次缓存位置（旧 location），直到刷新成功。

## 5. 关联提交
- `37624c0`：定位桥外部移除后自动重注册 + 文档 118（当时仅 network）。
- 本提交：定位桥 gps+network 注入、及时/可靠清理（HOME 事件 + 看门狗 + 独立清理线程）、AppControl 搜索结果等待放宽、文档 118/119 与性能报告归档。
- 未在 git 中：`ZeusWatch-Pixel` 手机/手表端（前台服务、`PhoneLocation.kt`、`LOCQ`、`/location` provider）。
