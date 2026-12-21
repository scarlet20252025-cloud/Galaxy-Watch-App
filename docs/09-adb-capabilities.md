# ADB 在 Galaxy Watch 7 上能改到什么程度（优化 / 自定义）

> 结论：**无 root 的 ADB shell 已经能改“包、权限、设置、默认应用、监控与调试”，足够支撑精简、保活、监控和一个高度定制的手表 App；但改不了内核/系统分区/hosts/调频/系统 UI 资源。** 再往上就是解锁 Bootloader + root（XDA 有 GW7 先例），代价是 Knox/OTA/部分健康与支付功能风险。

## 1. 权限层级

| 层级 | 身份 | 能做什么 | 做不到 |
|---|---|---|---|
| 0 系统设置 UI | 用户 | 日常开关、Samsung Health、开发者选项 | 批量/自动化 |
| 1 **ADB shell**（无线调试） | `shell` uid | 装/禁/卸用户级软件包、授权、appops、settings、Doze 白名单、AOT 编译、ime/默认角色、启停 Activity、截图录屏、logcat/dumpsys/perfetto | 改 `/system`、内核、hosts、build.prop、CPU 调频；`adb root` 在量产机被拒 |
| 2 **Shizuku**（用 ADB 启动） | 复用 shell 能力 | 在手表/手机 App 里以代码调用第 1 层能力 | 不会比 shell 多权限 |
| 3 **Root + 解锁 BL** | root | 系统分区、内核、thermal、hosts、GSI/ROM、替换系统 App | 触发 Knox、OTA/健康/支付可能失效；高门槛高成本 |

## 2. 优化方向（无 root，全部可逆）

### 2.1 精简与存储
```bash
adb shell pm uninstall --user 0 <pkg>        # 用户级移除，可恢复
adb shell pm disable-user --user 0 <pkg>     # 禁用
adb shell cmd package install-existing <pkg> # 恢复
adb shell pm trim-caches 999G                # 清缓存
```
注意保护名单（键盘、表盘引擎、连接服务、安全/OTA）见 [06 文档](06-debloat-and-battery.md)。

### 2.2 后台 / 耗电
```bash
adb shell appops set <pkg> RUN_IN_BACKGROUND allow
adb shell appops set <pkg> RUN_ANY_IN_BACKGROUND allow
adb shell dumpsys deviceidle whitelist +<pkg>     # 只给自研常驻 App，别乱加
adb shell settings put global wifi_scan_always_enabled 0
adb shell settings put global ble_scan_always_enabled 0
```
- **不要**改开发者选项的“后台进程限制”，也不要批量限制系统/健康 App。
- 调试完关掉 ADB/无线调试（Wi-Fi 保持活跃更耗电）。
- 手表息屏降频、Doze、Wear OS 7 的 FGS 限制都在，ADB 改不了系统策略，只能适配（见 [02 文档](02-wear-os-dev.md)）。

### 2.3 性能 / 响应
```bash
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5
adb shell settings put global animator_duration_scale 0.5
adb shell cmd package compile -m speed -f <pkg>   # AOT 编译，加速启动（升级后需重跑）
```
不要指望这些“超频”；W1000 + 2GB 的性能瓶颈主要是后台常驻与内存换页，少装常驻 App 收益更大。

### 2.4 显示 / 交互
```bash
adb shell settings put system screen_off_timeout 15000
adb shell settings put system screen_brightness 80        # 0-255 或 0-100 视系统
adb shell wm density 240                                  # 改 DPI，慎用；wm density reset 恢复
adb shell wm size 480x480                                 # 改分辨率，慎用；wm size reset 恢复
```
改 DPI/分辨率可能破坏圆屏布局；出问题用 ADB 执行 `wm density reset`、`wm size reset`。

### 2.5 网络（不 root 的去广告方式）
- 改 hosts 需要 root；无 root 用 **Private DNS（DoT）**：
```bash
adb shell settings put global private_dns_mode hostname
adb shell settings put global private_dns_specifier dns.example.com
```
（需要有可用的 DoT 服务；国内网络条件下是否可达要实测。）
- 或装 VPN 类 App；但 VPN 常驻耗电，且与调试/局域网访问可能冲突。

### 2.6 观测与诊断
```bash
adb shell dumpsys battery
adb shell dumpsys batterystats --reset
adb shell dumpsys batterystats --charged | head -80
adb shell dumpsys meminfo
adb shell top -n 1 | head
adb shell logcat -d | tail -200
adb shell perfetto ...          # 抓 trace（版本支持情况实测）
adb exec-out screencap -p > screen.png
adb shell screenrecord /sdcard/demo.mp4   # 若手表支持
```

## 3. 自定义方向（不 root）

| 目标 | 做法 | 风险/说明 |
|---|---|---|
| 装任意 APK / 自研 App / 第三方表盘 | `adb install -r app.apk`；注意 32/64 位 ABI（见 02） | 最常用的定制入口 |
| 改默认输入法 | `adb shell ime list -s`；`ime enable <id>`；`ime set <id>` | 保留原键盘并准备好恢复，避免无法输入 |
| 改默认应用/助手/主屏角色 | `adb shell cmd role add-role-holder --user 0 android.app.role.ASSISTANT <pkg>`（HOME/SMS 同理） | 需要 App 声明对应 role；Wear OS 7 上助手/主屏行为要真机验证；主屏改坏可用 ADB 恢复 |
| 给 App 授权 | `pm grant <pkg> android.permission.RECORD_AUDIO`；`appops set <pkg> SYSTEM_ALERT_WINDOW allow` 等 | 运行时权限/特殊访问；ADB 可代授，省去手点 |
| 通知监听 | 系统设置里授权，或用 `settings put secure enabled_notification_listeners pkg/.Service` | 用于自己的管理/通知过滤 App；格式需按版本实测 |
| 无障碍自动化 | `settings put secure enabled_accessibility_services pkg/.Service` + `accessibility_enabled 1` | 可让 Tasker/AutoInput/自研 App 做自动化；权限敏感、耗电，慎用 |
| 自定义 Tile / Complication | 自己的 App 用 Wear OS API 提供（Wear Compose + Tile/ComplicationDataSource 库） | 这是 Wear OS 官方扩展点，不需要 root |
| 默认表盘 | 系统界面/第三方工具切换；`am broadcast` 的 SET_WATCH_FACE 细节随版本变化 | 换掉当前表盘前留一个原厂兜底 |
| 改字体缩放/动画/DPI | `settings put system font_scale 0.9`、动画 0.5x、`wm density` | 仅轻度定制；改 DPI 要能恢复 |
| 默认助手替换 | 自研语音 App 声明 ASSIST role，用 `cmd role` 设为默认，长按 Home 触发 | 与系统/Google 助手可能冲突；需要实测 |
| 第三方桌面 | 用 `cmd role` 设为 HOME 或 `cmd package set-home-activity` | 高风险：可能黑屏/进不了桌面，必须有 ADB 恢复手段 |
| 自定义系统 UI/字体包/Overlay | `pm install` 后 `cmd overlay enable`（能装的 overlay 受签名/分区限制） | 非 root 能改的有限，别指望改状态栏/系统资源 |
| 关掉/替换预装 App | 见 06 文档 | 绝不动保护名单 |

## 4. 做不到的（需要 root 或根本不行）

- 改 `/system`、`/vendor`、build.prop、hosts、系统框架资源、开机动画；
- 改 CPU 频率/调度器/温控（Exynos 内核参数）、关核心、超频；
- `adb root`（量产 user build 直接拒绝）；
- 绕过三星对 ECG/血压/Samsung Health Monitor 的手机型号校验；
- 绕过 Knox / 熔断机制；解锁 BL/root 后可能失去 OTA、三星支付、健康高级功能，且不可逆（Knox 熔断）。
- 若真要 root：XDA 有 [Wear OS 6 bootloader unlock and rooting](https://xdaforums.com/t/wear-os-6-bootloader-unlock-and-rooting.4788935) 的 GW7 先例，但本项目默认不采用。

## 5. 对当前项目的建议

- 管理 App（见 [08 文档](08-manager-app-design.md)）需要的“体检、一键授权、Doze 白名单、连接监控”全部落在第 1/2 层，不需要 root。
- 语音 App 开发时，用 ADB 预授权 `RECORD_AUDIO`、通知监听、电池白名单，加快迭代；但 **Wear OS 7 仍要求麦克风 FGS 在可见界面启动**，ADB 授权不能绕过这条。
- 自定义助手：先把自研 App 做成普通 App + 按住说话；`cmd role` 设为默认助手/长按 Home 触发作为二期真机试验，不作为首版依赖。
- 先做基线测量，再谈优化收益；任何“系统级改法”先在手表上留好恢复命令。

## 6. 动手前

1. 备份包列表与设置：`pm list packages -f`、`settings list global/secure/system`；
2. 记住无线 ADB 的配对/连接方式（见 01 文档）；
3. 每次只改一类；改坏了用 ADB 或恢复出厂；
4. 关闭 ADB/无线调试后再测续航，否则测出来的是 Wi-Fi 常开的耗电。

## 7. Root 评估（2026-12，Galaxy Watch 7）

**结论：目前不推荐 root。** 无 root 的 ADB/Shizuku 已覆盖当前项目需求；root 属于发烧友选项，代价高、维护麻烦。

- **已有进展**：XDA 2026-05 有 [Galaxy Watch 7 SM-L310 非 LTE 解锁并 root](https://xdaforums.com/t/wear-os-6-bootloader-unlock-and-rooting.4788935/) 的案例（Wear OS 6）；[US retail Wi-Fi 版确认 bootloader 可解锁](https://xdaforums.com/t/an-update-regarding-my-last-post-galaxy-watch-7-bootloader-unlock.4791095)（SM-L310NZGCXAA）；[BakaSU](https://bakasu.org/guide/install) 提供 Wear OS 管理器；[galaxy-watch-bakasu-boot-build](https://github.com/gohj99/galaxy-watch-bakasu-boot-build) 可用 GitHub Actions 从匹配的 stock boot 镜像 + 三星内核源码构建带 root 的 boot 镜像。
- **难度：中高，不是一键 root。**
  - 必须 OEM unlock + 解锁 bootloader（清数据）；并非所有地区/运营商版都能解锁。
  - 需要与型号、地区、存储、蓝牙/LTE 变体、固件版本完全匹配的 stock boot 镜像；自己处理 AVB 签名密钥、刷入 boot 分区。
  - GW7 用户空间是 32 位（内核 64 位），KernelSU 不支持 32 位用户空间；走 Magisk/BakaSU 路线。有用户 [patched boot.img 后变砖](https://www.reddit.com/r/Magisk/comments/1srxr7l/my_galaxy_watch_7_after_patching_bootimg)。
  - OTA 更新后通常要还原 stock boot 再更新、重新 root；Wear OS 7 / One UI 9 可能让旧方案失效。
- **代价**：解锁/root 会触发 **Knox Warranty Void（永久）**；Samsung Health（部分功能）、Health Monitor、Samsung Pay/Wallet、Secure Folder 等可能不可用（KnoxPatch 之类不保证在手表/最新系统有效），保修失效，安全风险上升。
- **什么时候才值得**：必须改 `/system` 或 hosts（否则用 Private DNS）、改 CPU/温控/内核、彻底移除系统 App、需要内核级调试、刷自定义 ROM/内核。为了装 APK、精简、授权、默认助手、Tile/Complication 去 root——不值。
- **如果仍要做**：先确认自己是哪种型号/地区能否解锁 → 备份数据 → 找对应固件 boot 镜像 → 准备恢复方案（官方固件/恢复模式）→ 解锁 → 刷入 → 验证；所有步骤逐条对照 XDA 最新帖，不要照抄旧教程。
