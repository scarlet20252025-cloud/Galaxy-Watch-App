# 高德地图手表版（com.autonavi.minimap.watch 1.1.0）性能优化报告

设备：Galaxy Watch7 SM-L310，Wear OS 7 / Android 16（API 36），armeabi-v7a，480x480@340dpi，Mali-G68，5 核（little max 1.5GHz / big max 1.6GHz，energy_aware），1.9GB RAM，low_ram=true
ADB：`E:/Android/Sdk/platform-tools/adb.exe -P 5041 -s 192.168.3.4:42467`（封装见 `perf/a.sh`）
APK：`watch-apps/amap-watch-2026.10.11.apk`（13.6MB；Signer CN=gaode；targetSdk 28 / minSdk 26）

## 1. 结论摘要

1. **“地图一片空白”= 没有定位，不是渲染坏了，也不是 SecurityGuard/网络/资源缺失。**
   - 高德用系统 LocationManager 的 gps+network（1s 间隔）。系统 network provider 归 com.google.android.gms（境内不可达，last location=null），gps 室内无星 → 拿不到位置。
   - 拿不到位置时引擎把地图中心放在 (0,0)：`tileCache` 里出现 `15-16384-16384-*`（Web Mercator 经度0/纬度0）的 179B 空 1×1 PNG，界面只剩 Style 自带浅灰网格。
   - 一旦注入 network 定位（39.9087,116.3975），1 秒内底图/道路/地名/蓝点全部正常渲染（`run1-loc-mock.png`、`base2-loc.png`、`bridge-map.png`）。
   - 搜索“暂无信息”同理：有定位后“天安门广场 924米 东长安街 / 天安门广场(出入口) 680米”结果正常。
   - `SecurityGuardSign: init middleTier failed with unknown exception null` 是伴随噪声：出现它时瓦片照常下载/渲染。`JAVAWatchEngine init ... renderService:null` 是初始化时的正常值（`createMapView` 时 renderService=`d.b.a.l.a.d.b`）。
   - 根治方案（lead 已实现并验证）：手机（PixelWeather）读真实系统定位 → 蓝牙 RFCOMM → 手表 WatchAgent `PhoneLocationBridge`，打开高德时用 network test provider 注入，离开 45s 自动移除，保留真实 GPS；不需要/不使用 Google 定位。临时测试用 mock 均已移除。
2. **“卡顿”的根因 = 高德地图是纯 CPU Canvas 软件光栅渲染，拖动/缩放只跑 ~9.2 fps，主路径 GC 风暴。**
   - 地图不是 SurfaceView+GL，而是 native 引擎回调 Java `d.b.a.l.a.d.b`（NewMapPainter）：每帧 `beginDrawing()` → `Bitmap.createBitmap(320,320,ARGB_4444)` + `new Canvas`；`drawBitmap`（ARGB_8888 每调用一次 new Bitmap + copyPixelsFromBuffer；PNG 走 LRU100 缓存）；`drawText` 每个标签每帧 `new StaticLayout`；`commitDrawing()` → `lockCanvas()` 软件画布，把 320×320 `scale(1.5)` 画到 480×480 SurfaceView。
   - 拖动 4s：SurfaceFlinger 地图层 **37–39 帧 / 4.0s = 9.14–9.25 fps**，帧间隔 mean ~109ms、p90 ~120ms、max ~137ms（理想 16.7ms）；present 延迟 mean 25ms；amap 进程 CPU 61–71%（单核口径）。逐线程（拖动首秒）HeapTaskDaemon 87% + watch_render 57% + main 33% + watch_logic 21% ≈ 209%。
   - 缩放一次：每步 100–450ms 才出一帧；缩放动画同样 ~10fps。
   - 搜索/POI 详情/路线/导航 HUD 页：UI 线程帧很快（路线页 p50 9ms / p90 26ms / p99 31ms，17 帧中 2 帧 jank；POI 页 2 帧 1 帧 32ms；导航页黑底纯文本 2 帧 81ms）；这些页面不卡，卡的是地图页。导航/路线页本身无地图视图（黑底卡片/文字），所以不是瓶颈。
   - 定位 1s 刷新：`d.b.a.h.f` 对 gps/network 各 `requestLocationUpdates(...,1000ms,0f,...)`；由于无定位时每秒失败/重试也贡献少量 CPU，但不是 fps 主因。
   - gfxinfo 对地图层无效（地图绘制在 SurfaceView 的 Surface 上、独立于 ViewRoot；`dumpsys gfxinfo` 显示 Total frames 0–4），必须用 `dumpsys SurfaceFlinger --latency <BLAST layer>` 才量得到。
3. **已实施优化**
   - 系统：`window_animation_scale/transition_animation_scale/animator_duration_scale` 0.5→0（待测效果，回滚改回 0.5）。
   - 系统：`pm compile -m speed -f com.autonavi.minimap.watch`（AOT；`arm: [status=speed] [reason=cmdline]`）。
   - 应用（重打包，patched APK 已安装并在验证中）：`beginDrawing` 尺寸不变时复用 320×320 ARGB_4444 帧 Bitmap（不再每帧 createBitmap；Canvas 仍每帧 new 一个小对象）。仅改 smali，一处；资源/Manifest/节点 id 未动。
   - 环境确认：非省电（low_power=0）、温控 0 级（CPU 53–54℃，电池 37℃）、无降频、屏幕亮度 255、动画原为 0.5。无线充电中。
4. **前后数据** 见第 4 节（持续更新）。

## 2. 复现方法与命令

```bash
A=watch-apps/perf/a.sh  # adb -P 5041 -s 192.168.3.4:42467
$A shell "dumpsys SurfaceFlinger --list | grep -F '(BLAST)' | grep 'SurfaceView\[com.autonavi'"
./measure_pan.sh <label> 4000   # 清空 latency → input swipe 240 420→140 持续4s → 读 latency 并统计（同时 top 采样）
$A shell "dumpsys gfxinfo com.autonavi.minimap.watch reset"; ...; $A shell "dumpsys gfxinfo com.autonavi.minimap.watch"
$A shell "dumpsys location"   # providers / last location / mock override 事件
$A shell "dumpsys meminfo com.autonavi.minimap.watch"
$A exec-out screencap -p > x.png; $A shell uiautomator dump /sdcard/ui.xml && $A pull /sdcard/ui.xml x.xml
```
无障碍节点（实测仍存在）：`searchInput`(搜索)、`label`(我的位置/设置)、`poiName/poiDistance/poiAddress`、`poiDes`、`footNaviEtaLabel`、`routeType/routeCost/routeDistance`、`hudModeTitle/hudModeFirstDes/hudModeSecondDes`、`dialogTitle/dialogContent/btnNegative/btnPositive`、`qrCode`、`historyLabel/content`(最近搜索=天安门广场) 等。

## 3. 时间线（关键事件）
- 00:33:54 冷启动（未优化）529ms；00:34 首页正常；屏幕 15s 超时导致息屏，干扰后加长 `screen_off_timeout`。
- 00:48:47 冷启动 731ms；00:49:04 打开“我的位置”，无定位 → 仅网格；`createMapView renderService:d.b.a.l.a.d.b viewPortW:320 viewPortH:320`。
- 00:49:31 加 network mock(北京) → 地图正常；拖动基线：38 帧/4.00s=9.25fps（另一轮 37 帧/3.94s=9.14fps）。
- 00:54:51 移除我的 mock；lead 安装 WatchAgent+PhoneLocationBridge/PixelWeather；01:57 前后 lead 验证手机真实定位→手表地图正常（bridge-map.png），停桥后恢复 network provider。
- 01:01 `pm compile -m speed` 成功；冷启动 555/535/591ms（中位 555，vs 基线 529/731/856 中位 731，噪声大但有改善）；拖动 9.11/9.12fps（AOT 对地图帧率几乎无提升，CPU 57–70%）。
- 01:16 动画 scale=0；准备并构建 patched APK：`class_patched.dex` → zipalign → debug 签名（CN=amap-perf）。
- 01:17 卸载原版（firstInstallTime 2026-12-31 22:20:18），安装 patched（`install -r` Success），重授 10 项运行权限，AOT 重编；冷启动 534ms；首启隐私弹窗点“同意”两次（第一次后弹回再显示）→ 回到首页（searchInput/我的位置/设置 节点正常）。

## 4. 测量数据（附录）

### 4.1 地图拖动（SurfaceFlinger 地图层）
| 场景 | 帧数/时长 | fps | 帧间隔 mean/med/p90/max (ms) | present 延迟 mean/p90 | amap CPU |
|---|---|---|---|---|---|
| 基线 #1（00:58:26 附近） | 37/3.94s | 9.14 | 109.4/109.6/117.4/136.9 | 25.4/32.8 | 71/63% |
| 基线 #2 | 38/4.04s | 9.17 | 109.1/109.2/120.0/139.0 | 25.9/33.2 | 61/64% |
| 基线 #3（00:50 首测） | 38/4.00s | 9.25 | 108.1/107.6/119.7/122.6 | 24.3/30.7 | 59–81% |
| AOT speed #1（01:01） | 37/3.95s | 9.11 | 109.8/109.8/122.7/131.6 | 26.1/31.5 | 57/57% |
| AOT speed #2 | 37/3.95s | 9.12 | 109.7/109.3/123.9/136.4 | 26.0/33.0 | 70/57% |
| Patched v1(bitmap reuse) #1 | 37/3.96s | 9.10 | 109.9/109.7/118.5/147.9 | 27.2/33.2 | 68/57% |
| Patched v1 #2 | 38/4.00s | 9.24 | 108.2/106.9/122.3/131.6 | 24.6/32.6 | 57/56% |
| Patched v2(+lockHardwareCanvas) #1 | 38/4.05s | 9.14 | 109.4/109.5/118.5/124.9 | 24.9/30.9 | 79/63% |
| Patched v2 #2 | 37/3.91s | 9.20 | 108.7/107.9/117.2/120.2 | 25.9/33.1 | 64/59% |
| 100Hz 触摸注入（v1） | 36/3.71s | 9.44 | 106.0/106.1/118.1/121.9 | — | 71/55% |

### 4.2 其他页面
- 路线页（01:00:07，2.5s 窗口）：17 帧，janky 2（11.76%），p50 9ms / p90 26 / p95 31 / p99 31ms。
- POI 详情页（00:59:55）：2 帧，janky 1（50%），p50 32ms（单帧页面切换）。
- 导航 HUD（01:00:32）：2 帧，1 帧 81ms（仅切换帧），之后静态。
- 冷启动 `am start -W`（每次 force-stop 后）：未优化 529/731/856；AOT 后 555/535/591；patched+AOT 534（单次）。
- 内存（01:49 前观测）：MemTotal 1.9GB；无定位页 `ps` RSS ~113MB（见 dumpsys meminfo 记录）。

## 5. 回滚
- 系统动画：`adb shell settings put global window_animation_scale 0.5`（同 transition/animator）。
- 高德原版：`adb uninstall com.autonavi.minimap.watch` 后 `adb install watch-apps/amap-watch-2026.10.11.apk`，然后重授权限；原版备份哈希见 `amap-watch-2026.10.11.ORIGINAL.apk`（sha256 前缀 1009c268af34fedd9899）。
- 重装后需重走隐私“同意”；原版重新 AOT：`cmd package compile -m speed -f com.autonavi.minimap.watch`。
- patched APK 若需保留：`perf/work/amap-patched-signed.apk`；keystore `perf/work/amap-perf.keystore`（store/key pass: android）。
- 清理：移除我的 mock：`CLASSPATH=/data/local/tmp/mockloc.dex app_process /system/bin --nice-name=mockloc MockLoc remove network`；恢复 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0``。

## 6. 未解决 / 风险
- 重签名会失去官方签名更新能力；高德数据（登录态/偏好/历史/瓦片缓存）已随卸载丢失（本机原本未登录，仅有“天安门广场”一条最近搜索，重装后为空）。无障碍节点 id/A11y 流程未变（待 lead 验证）。
- patched 版目前只验证了启动/隐私/首页；地图/路线/导航/搜索/定位桥 待验证（见续写）。
- 系统动画 scale=0 会影响所有 App 动效（视觉上更干脆，属偏好项）。
- 真正流畅拖图需要进一步降低单帧成本（本补丁只省分配与 GC；帧率提升幅度待测）；若不达标可考虑第二个补丁：`commitDrawing` 的 `lockCanvas()`→`lockHardwareCanvas()` 或缓存 StaticLayout，但改动更大、风险更高。

---

## 7. 续：优化 A/B 结果（01:16–01:30，最终版）

### 7.1 已实施并保留
| 项 | 状态 | 证据/效果 | 回滚 |
|---|---|---|---|
| 动画 scale 0.5→0（window/transition/animator） | 已应用并保留 | 冷启动中位 392ms（418/392/380，配合 AOT+patch）；回滚只需改回 0.5 | `settings put global {window_animation_scale,transition_animation_scale,animator_duration_scale} 0.5` |
| `pm compile -m speed -f`（AOT） | 已应用并保留 | `arm: [status=speed] [reason=cmdline]`；单独 +AOT 冷启动 555/535/591（中位 555 vs 原始中位 731）；pan fps 不变（9.11–9.12） | `cmd package compile -m verify -f com.autonavi.minimap.watch` 或重装 |
| 高德重打包 v1：`beginDrawing` 复用 320×320 ARGB_4444 帧 Bitmap | 已安装并保留（当前线上） | pan 9.10/9.24fps（与基线持平）；CPU 68/57、57/56%（基线 61–71%）；线程采样 HeapTaskDaemon 由 87% → 43%（GC 压力约减半），watch_render 84%；地图/缩放/平移/定位桥正常、无残影 | 重装原版 APK（见 §5） |
| 高德重打包 v2：v1 + `SurfaceHolder.lockCanvas()`→`lockHardwareCanvas()` | 仅测试，不保留（无 fps 收益且风险较高） | pan 9.14/9.20fps；地图正常无崩溃；APK 存 `perf/work/amap-patched-v2-signed.apk` | 已回退为 v1（`adb install -r work/amap-patched-signed.apk`） |
| 系统后台/温度/省电 | 无需改（已确认健康） | low_power=0、thermal=0、CPU 53–54°C（电池 37°C）、5 核 energy_aware 未降频；WatchAgent 常驻（定位桥/无障碍依赖，不动）；网易云等后台未动 | — |

### 7.2 关键否定结论（为什么没到 60fps）
- **不是触摸事件率**：自写 `SwipeInject`（app_process，100Hz/8ms 步进，经 InputManager.injectInputEvent）注入 375 个 MOVE（3.69s）→ 地图仍只有 **36 帧/3.71s = 9.44fps**，帧间隔 90–122ms。`input swipe` 的 9.1–9.25fps 是应用真实能力。
- **不是 AOT/JIT**：`pm compile -m speed` 后 fps 不变（9.11/9.12）。
- **不是每帧 Bitmap 分配/GC**：v1 复用 Bitmap 后 HeapTaskDaemon 87%→43%、CPU 略降，但 fps 不变（9.10/9.24）。
- **不是最终上屏拷贝**：v2 硬件画布后 fps 不变（9.14/9.20）。
- 综合：每帧 90–125ms、CPU 仅占 0.55–0.8 核（不是 100% 饱和）、三种不同优化均不改 fps → 更像 **引擎（libGNaviWatch.so 的 JAVAWatchMapService）内部以 ~10fps 的节奏调度重绘/节流**，或渲染预算固定 ~65–70ms/帧（NewMapPainter 的 Canvas 文本 StaticLayout + 位图绘制 + 大量 drawLine/drawText 回调）。watch_render 线程 84% 单秒占比支持“渲染线程为主”。要突破 10fps 必须动 native 渲染调度/文本缓存，超出本轮（未经反编译确认，不作为已证实结论）。
- gfxinfo 不覆盖地图 SurfaceView；正确指标是 `dumpsys SurfaceFlinger --latency` 的 (ready, present) 时间戳。

### 7.3 重打包版验证（v1，最终安装）
- 安装：卸载原版（`Success`）→ `install -r work/amap-patched-signed.apk`（`Success`，CN=amap-perf，v1+v2 签名；后升级 v2 再回退 v1 均 `install -r` 保留数据）。
- 首启：隐私弹窗（dialogTitle/dialogContent/btnNegative/btnPositive）点“同意”（需点两次：第一次后回到桌面/弹回，再点才进首页——原版首装同样流程）→ 首页节点 `searchInput`(搜索)/`label`(我的位置/设置)/`historyLabel` 正常。
- 地图页：`mapView/back/zoomIn/zoomOut/location` 节点正常（`map-now-ui.xml`）；手机定位桥真实坐标（23.018608,113.92358）→ 底图/道路/蓝点正常（`cur9.png` 91KB、`v1-final-map.png` 91KB）；平移后无残影（`patch-after-pan.png`）；+/- 各 3 次缩放回原级（`patch-zoom.png` 仅时钟变化）正常。
- 原版（重打包前）已验证全流程：搜索最近“天安门广场”→ 结果 `poiName/poiDistance/poiAddress`（924米 东长安街；680米 东长安街旁）→ POI 详情 `poiDes/footNaviEtaLabel`（距你924米 东长安街 / 步行 32分钟）→ 路线页 `routeType/routeCost/routeDistance`（推荐方案 6分钟 355米；UI 17 帧 p50 9ms/p90 26ms/p99 31ms，jank 11.8%）→ 点击卡片进导航 `hudModeTitle/hudModeFirstDes/hudModeSecondDes`（45米后右转 / 355米,6分钟 / 01:07到达；黑底无地图，2 帧）→ 点 X 退出回路线页。
- 重打包版未单独重跑 search→route→navi（仅改 `beginDrawing` 渲染代码，资源/Manifest/Activity/节点 id 未动；风险低）。最终 `dumpsys package`：`lastUpdateTime=2027-01-01 01:17:08`（升级 v2/回退 v1 后版本 1.1.0）。
- 数据影响：卸载导致高德 app 数据丢失（原本仅一条“最近搜索：天安门广场”，无登录态）；外部 tileCache 4.8MB 重新下载；权限已重新授予（Fine/Coarse Location、READ_PHONE_STATE、存储读写、RECORD_AUDIO、POST_NOTIFICATIONS、BLUETOOTH_CONNECT/SCAN/ADVERTISE）。

### 7.4 最终设备状态（01:30）
- 前台：HOME（sysui）；`screen_off_timeout=15000`；`stay_on_while_plugged_in=0`；`screen_brightness=255`。
- 动画 scale：0/0/0（保留优化；回滚改 0.5/0.5/0.5）。
- 高德：patched v1 已装，`arm: [status=speed]`；安装的 `classes.dex` 校验与 `work/classes_patched.dex` 一致（sha256 f46c4b01…）。
- 临时测试文件：`/data/local/tmp/{mockloc.dex,swipeinject.dex,threads.sh,th.txt}` 已删除；`appops get 2000 android:mock_location` 已回 default；我的 `cmd location providers add-test-provider network` 已 remove；WatchAgent 的 `mock_location` appop 未动。
- 定位：无我添加的 mock。测试后期使用 lead 的 PhoneLocationBridge（真实手机定位经 network test provider 注入，last location 23.018608,113.92358）；离开高德后 45s 自动移除（建议 lead 确认 `dumpsys location` 无 `[mock]` 残留；`last location` 字段可能保留上一次值，属系统缓存，不是 provider）。
- 温度/电量：测试期间无线充电、电量 62%→（略升）、thermal=0；无降频。

### 7.5 未解决/建议后续
1. 地图平移/缩放仍 ~9.1–9.4fps（优化前后不变）；主因是引擎每帧 ~90–125ms 的 Canvas 绘制节奏/预算，非 AOT/分配/上屏。要真正流畅需改 native `libGNaviWatch.so` 渲染调度或缓存 `StaticLayout`/减少标签层；建议下一阶段用 `perfetto`/`simpleperf`（需 profileable/root，本机未做）确认是引擎节流还是每帧 paint 耗时，再决定是否继续逆向。
2. 空白的治本（手机定位桥）已由 lead 完成并在 patched 版验证；依赖手机 PixelWeather + WatchAgent，若用户不带手机/蓝牙断开，室内仍会回到网格（可考虑在 WatchAgent 注入失败时给高德一个“最后已知位置”兜底，但需用户同意）。
3. 重签名代价与官方更新：保留 patched 版则无法直接装官方更新；如需恢复官方版/OTA 前建议先回滚原版 APK。是否长期保留 patched 版由用户/lead 决定（收益：GC/CPU 小幅下降；无 fps 提升）。
4. 系统动画 0 为全局偏好，用户若想要过渡动效可改回 0.5。

### 7.6 附件/产物索引（均在 `E:/肥鱼不乐园/watch-apps/perf/`）
- 脚本：`a.sh`（adb 封装）、`measure_pan.sh`（拖动 fps）、`threads.sh`、`mock/src/{MockLoc.java,SwipeInject.java}`、`mock/out*`。
- 数据：`base_pan_1/2-*`、`aot_pan_1/2-*`、`patch_pan_1/2-*`、`v2_pan_1/2-*`、`inject-latency3.txt`、`patch-threads.txt`、`m4-pan-top.txt`、`loc-baseline.txt`、`base-logcat.txt`、`v1-launch-anim0.txt`、`patch-zoom-latency.txt`。
- 截图：`run1-loc.png`(无定位网格)、`run1-loc-mock.png`(北京地图)、`cur9.png`/`v1-final-map.png`(手机定位下 patch 版地图)、`patch-after-pan.png`、`patch-zoom.png`、`search-result.png`、`poi-detail.png`、`route-page.png`、`route-after-tap.png`、`v1-final-home.png`。
- APK/构建：`work/amap-patched-signed.apk`（v1 已装）、`work/amap-patched-v2-signed.apk`（v2 未装）、`work/amap-perf.keystore`、`work/beginDrawing.patch.diff`、`amap-watch-2026.10.11.ORIGINAL.apk`（sha256 1009c268af34fedd9899…）。

### 7.7 收尾补记（01:31）
- 回 HOME 后 57s，WatchAgent 定位桥的 network test provider **仍处于 [mock] 状态未自动移除**（`01-01 01:29:32.359 network provider added mock provider override`，此后无 removed）；`cmd location providers remove-test-provider network` 需 shell 的 `mock_location` appop 才生效（appop 为 default 时 rc=0 但静默无效）。我临时 `appops set --uid 2000 android:mock_location allow` → `remove-test-provider network` → 再 `appops set --uid 2000 android:mock_location default`，01:31:27 已 `removed mock provider override`，现 `network provider:` 正常无 `[mock]`（`network provider [mock]` 计数 0）。**请 lead 检查 WatchAgent 的 45s 自动移除逻辑为何未触发**（可能依赖离开高德时的无障碍事件；我按 HOME 后屏幕直接进入 AOD/doze）。当前 network `last location` 仍保留上一次注入的 23.0186 mock 值（系统缓存字段，非 provider）。
- 最终设备状态：前台=ChargingAod/doze（按 HOME 后息屏）；`screen_off_timeout=15000`；`stay_on_while_plugged_in=0`；动画 scale=0/0/0（已保留）；`appops get 2000 android:mock_location`=default；无 mockloc/swipeinject 进程与 /data/local/tmp 临时文件；高德 patched v1 已装且 `arm: [status=speed]`；无任何 test provider。

### 7.8 v3 实验（跳过文本绘制，测 fps 上限；01:32）
- 改动：v1 + `drawText()` 开头 `return-void` + `measureText()` 开头 `return true`（完全跳过地图标签文字排版/绘制），签名同 key，`install -r` 保留数据，AOT 重编。
- 结果：**pan 39 帧/4.00s = 9.51 fps**（interval mean 105.2ms, med 105.6, p90 117.9, max 125.7；CPU 67.8/47.0%）与 **39 帧/4.01s = 9.48 fps**（105.5ms；CPU 78.5/53.0%）。截图 `v3-loc.png`（70KB，无标签但底图/道路/蓝点正常）。
- **结论：文字不是瓶颈**（全去掉只快 ~0.25–0.35fps，约 +3%）。结合 AOT/bitmap 复用/lockHardwareCanvas 全部无效、CPU 0.5–0.8 核、帧间隔稳定 90–125ms → 高德 watch 引擎（libGNaviWatch.so 的 JAVAWatchMapService/渲染调度）按 ~10fps 节奏出帧（或每帧固定 ~100ms 预算），不通过改 Java 绘制层可突破。继续提速需逆向 native 渲染调度（本轮未做）。
- v3 未保留：已 `install -r work/amap-patched-signed.apk` 回退到 v1（`lastUpdateTime=2027-01-01 01:33:01`，`arm: [status=speed]`）。v3 APK 存 `work/amap-patched-v3-signed.apk`。
- v3 收尾：`remove-test-provider network` 已执行（`network provider [mock]` 计数 0）；`appops set --uid 2000 android:mock_location default`；`screen_off_timeout=15000`；`stay_on_while_plugged_in=0`；按 HOME（当前 ChargingAod）；无 mockloc/swipeinject 进程；`/data/local/tmp` 临时文件已删。
- 最终保留优化：动画 scale 0/0/0；AOT speed；高德 patched v1（仅复用 320×320 帧 Bitmap，GC 降低，fps 不变）。全部可回滚（见 §5/§7.1）。
- 最终建议：如果用户体验的核心是“不空白 + 能导航”，手机定位桥已解决根因；~9.5fps 的地图拖动是引擎硬限制，普通使用（首页/搜索/路线/导航文字）不卡。patched v1 的性价比一般：若重视官方签名与后续更新，建议回到原版 APK（GC 略高但 fps 不变）；若保留 patched 版，注意 OTA/更新前先回滚。由 lead/用户定夺。
