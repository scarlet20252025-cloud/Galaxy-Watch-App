# 手表精简记录（2026-12-25，第一轮）

> 设备：外版 Galaxy Watch 7 44mm 蓝牙版（SM-L310，`fresh7blue`），Android 16 / SDK 36（Wear OS 7），251 个包，`/data` 22G 可用 21G。
> 原则：先基线 → 只冻结可逆项 → 逐包记录 → 验证 → 留恢复脚本。全部使用 `pm disable-user --user 0`（APK 仍在只读系统分区，可一键 `pm enable` 恢复）。

## 参考来源（已核对）

- [CleanYourWatch](https://github.com/pedrohrsilva/cleanyourwatch)：`pm disable-user`、自动快照/恢复、安全黑名单；实测 Watch 6 禁用 25 个包后 RAM 1351.5 → 1209.1 MB（-10.5%）。只读其“分类/包名/安全做法”，**没有直接运行脚本**，因为它的预设面向较旧机型，包名需按本机实际清单核对。
- [akssmax/watch-debloat](https://github.com/akssmax/watch-debloat)：Quick/Medium/Advanced 分级、dry-run、当前表盘/键盘/连接组件保护；说明无线调试配对端口与连接端口不同、重启后端口会变。
- [galaxy-watch-safe-debloat](https://github.com/saimvibecoder/galaxy-watch-safe-debloat)：先 dry-run、逐包确认、受保护清单（健康、手机连接、通知、SOS、Find My Watch、FOTA）。
- [B 站 BV1mr421T7EL](https://www.bilibili.com/video/BV1mr421T7EL)（用户提供的截图，Galaxy Watch 4 清单）：只作候选参考——里面若干条（`providers.userdictionary`、`blockednumber`、`wearable.setupwizard`、`service.health`、`dynsystem` 等）按本机情况明确排除或保留。

## 基线（精简前）

- `pm list packages`：251（基线文件：`docs/data/packages-baseline-20261225.txt`；带路径版本：`docs/data/packages-with-path-baseline-20261225.txt`）
- 已禁用（原本）：`com.google.android.gms.supervision`、`com.samsung.android.wearable.setupwizard`
- 电池：71%，wireless charging，`health=2`，`mSavedBatteryAsoc=100`
- 当前表盘：`com.samsung.android.watch.watchface.stretchindex`（`dumpsys wallpaper`）
- 默认输入法：`com.samsung.android.honeyboard/.service.HoneyBoardService`
- 内存占用靠前的进程（`dumpsys meminfo`）：wearable.settings 114 MB、wearable.sysui 108 MB、systemui 104 MB、wear.shealth 103 MB、**com.android.vending 99.5 MB + vending:background 69.4 MB**、wearable.music 87 MB、media.sessions 86 MB、**wearable.assistant 77 MB**、stretchindex 表盘 77 MB、**bixby.agent 74.9 MB**、**wearable.samsungaccount 71 MB**、**sree 68.7 MB**、gms 68.6 MB、budscontroller 66.9 MB、calendar 66.7 MB。

## 第一轮冻结（37 个包，均返回 `new state: disabled-user`）

清单：`tools/debloat/watch7-batch1.txt`；逐包日志：`docs/data/debloat-batch1-apply-20261225.txt`。

| 类别 | 包 |
|---|---|
| 应用商店 / 广告 / 演示 | `com.android.vending`、`com.google.android.apps.wearable.retailattractloop`、`com.android.adservices.api`、`com.google.android.partnersetup` |
| 慈善 / 表盘推广 | `com.samsung.sree`、`.classic`、`.countdown`、`.digital`、`.spin` |
| Google 地图 | `com.google.android.apps.maps` |
| 语音助手（不是 TTS/语音服务） | `com.samsung.android.bixby.agent`、`com.samsung.android.bixby.wakeup`、`com.google.android.wearable.assistant` |
| 三星账号 / 云 / 支付 / 商店 / 换机 | `com.samsung.android.wearable.samsungaccount`、`com.samsung.android.scloud`、`com.samsung.android.samsungpay.gear`、`com.sec.android.app.samsungapps`、`com.sec.android.easyMover`、`com.samsung.android.wear.smartswitchassistant` |
| 预装第三方 / 智能家居 | `com.microsoft.office.outlook`、`com.samsung.android.oneconnect` |
| 遥测 / 诊断 / 个性化 | `com.samsung.android.dqagent`、`com.sec.android.diagmonagent`、`com.samsung.android.watch.runestone.app` |
| 工厂 / 测试 / 隐藏菜单 | `com.sec.android.app.hwmoduletest`、`com.sec.android.app.wlantest`、`com.sec.android.app.servicemodeapp`、`com.samsung.android.providers.factory`、`com.sem.factoryapp`、`com.sec.facatfunction`、`com.sec.android.app.factorykeystring`、`com.sec.hiddenmenu` |
| CTS 测试桩 | `com.android.cts.ctsshim`、`com.android.cts.priv.ctsshim` |
| 装饰字体 | `com.monotype.android.font.chococooky`、`com.monotype.android.font.cooljazz`、`com.monotype.android.font.rosemary` |

**明确保留（按用户要求 / 保护清单）**

- 语音/TTS/输入：`com.samsung.SMT`、`com.google.android.tts`、`com.samsung.android.honeyboard`、`com.samsung.android.wear.voicerecorder`、`com.samsung.android.intellivoiceservice`、`com.google.android.wearable.app`
- 媒体管理/媒体会话/播放：`com.samsung.android.wearable.music`、`com.samsung.android.wear.musictransfer`、`com.samsung.android.wearable.media.sessions`、`com.samsung.android.mediacontroller`、`com.samsung.android.video.wearable`、`com.samsung.android.gallery.watch`
- 健康：`com.samsung.android.service.health`、`com.samsung.android.wear.shealth`、`com.samsung.android.shealthmonitor`、`com.google.android.wearable.healthservices`
- 连接/电话/通知/安全/表盘引擎：`com.google.android.gms`、`com.google.android.gsf`、`com.google.wear.services`、`com.samsung.android.secondconnection`、`com.samsung.android.clientconnection`、`com.sec.android.app.bluetoothagent`、`com.samsung.wear.watchface.runtime`、`com.samsung.android.watch.watchface.complicationhelper`、`com.samsung.android.watch.watchface.companionhelper`、`com.google.android.wearable.protolayout.renderer`、`com.samsung.android.watch.findmywatch`、`com.samsung.android.app.find`、`com.samsung.android.watch.safety_assistance`、`com.samsung.android.wearable.setupwizard`（原本已禁用）、`com.samsung.android.wearable.setupwizard.fota`、`com.wssyncmldm`
- 辅助功能：`com.google.android.marvin.talkback`（无续航收益，保留）

**B 站 Watch 4 清单里被排除/未照抄的**

| 包 | 处理 | 原因 |
|---|---|---|
| `com.android.providers.userdictionary` | 保留 | 输入法用户词典，删了可能影响输入 |
| `com.android.providers.blockednumber` / `com.samsung.android.wear.blockednumber` | 保留 | 来电/短信拦截 |
| `com.samsung.android.service.health` | 保留 | 传感器/健康数据依赖 |
| `com.samsung.android.wearable.setupwizard` | 保留（已禁用） | 重置/初始化向导 |
| `com.android.dynsystem` | 本机不存在 | — |
| `com.android.hotspot2.osulogin` | 保留 | 公共 Wi-Fi 登录 |
| `com.google.android.marvin.talkback` | 保留 | 无障碍 |
| `com.samsung.android.wear.musictransfer` / `gallery.watch` / `video.wearable` | 保留 | 用户要求保留媒体管理 |
| `com.android.calllogbackup`、`com.samsung.android.providers.factory` 等 | 前者不存在；factory 已冻结（见批次） | 按本机包名处理 |

## 精简后实测（未重启前，2026-12-25 13:43）

- 包状态：`pm list packages -d | wc` = **39**（原 2 个 + 本轮 37 个）；启用包 213 个。
- 内存（`dumpsys meminfo` 顶部）：此前占用靠前的 **vending (Play 商店 2 进程)、Assistant、Bixby agent、samsungaccount、sree、媒体会话等已从进程列表消失**；当前靠前的是 system 185.7 MB、wearable.sysui 137.0 MB、**com.scarlet.watchagent 116.9 MB（刚启动的测试 App）**、systemui 106.4 MB、wear.shealth 97.5 MB、com.google.wear.services 92.4 MB、gms.persistent 85.9 MB、settings 82.8 MB、当前表盘 stretchindex 78.1 MB、media.sessions 76.1 MB 等。
- 最小 APK：`adb install` 成功，`topResumedActivity=com.scarlet.watchagent/.MainActivity`，UI dump 文本 `Agent Watch` / `最小工程 · SM-L310` / `点我` / `已点击 0 次`；截图：`docs/data/screenshot-hello-20261225.png`。
- **尚未重启验证**（重启后无线调试端口会变化，需重新读取 IP:端口）。

## 重启验证（2026-12-25 13:45）

- 已通过 `adb reboot` 重启；重启后无线调试端口变化，ADB mDNS 自动发现新端口（`192.168.137.184:44357`），配对密钥持久，新端口可直接 `adb connect`。
- 重启后包状态：禁用 **38**、启用 **214**。对比发现 **`com.google.android.wearable.assistant` 被系统重新启用**（其余 36 个新冻结 + 2 个原有禁用保持）。
- 已再次 `pm disable-user --user 0 com.google.android.wearable.assistant` + `am force-stop`，禁用数恢复 **39**，进程列表中不再出现；若后续重启它再次自动恢复，改为 `pm uninstall --user 0`（恢复用 `cmd package install-existing --user 0 <包名>`）。
- 系统设置持久化：`screen_off_timeout=1800000`、`stay_on_while_plugged_in=7`；电池 79%、wireless charging、`mSavedBatteryAsoc=100`；`com.scarlet.watchagent` 仍已安装（重启后未自动启动，属正常）。
- 重启后 RAM 前列（`dumpsys meminfo`，KB，仅参考）：system 214,384；wearable.sysui 175,848；wearable.settings 132,619；gms.persistent 125,816；systemui 111,660；wear.shealth 111,196；gms 98,880；wearable.assistant 94,700（重新启用期间）；gms.unstable 85,760；stretchindex 表盘 79,720；wear.services 76,696；wcs.extension 75,412；watch.weather 71,600；wearable.app 69,280；messaging 69,040。**禁用包（vending、bixby、samsungaccount、sree 等）未再出现**。

## 恢复方法

- 恢复全部第一轮：`tools/debloat/restore-watch7-batch1.sh <手表IP:端口>`（内部 `pm enable --user 0`）
- 单个恢复：`adb -s <IP:端口> shell pm enable --user 0 <包名>`
- 恢复后建议重启手表。

## 待验证 / 下一步

- [x] `adb reboot` 重启验证：系统正常启动、ADB 可重新连接、`watchagent` 仍在、禁用包保持（Assistant 例外，已重新冻结）。
- [ ] 用户侧确认：与一加 Ace 2V 的 Galaxy Wearable 连接、通知、表盘、输入法、充电正常。
- [ ] 观察耗电（至少一晚待机）；后续可进行第二轮（视需要再冻结健康/三星应用/多余表盘，或把 Assistant 改为 `uninstall --user 0`）。
- [x] 记录禁用 39 个（原 2 + 本轮 37）；恢复方法见上。
- [ ] 注意：ADB 无线调试端口在重启/息屏后可能变化；配对密钥已保存在本机，重启后 mDNS 可自动发现新端口，或重新读取 IP:端口。

## Google Play 再次出现（2026-12-25 18:24）

- 用户反馈“Google Play 怎么又复活了”。检查：`pm list packages -d` 仍包含 `com.android.vending`，
  `dumpsys package com.android.vending` 显示 `enabled=3`（DISABLED_USER）+ `lastDisabledCaller: shell`，
  即仍是禁用状态、并非真正 uninstall（`pm disable-user` 只对 User 0 改变启用状态，APK 仍安装在系统分区，
  系统/Play 更新、Launcher 刷新或 OTA 动作可能让它重新露出来）。
- 处理：执行 `adb shell pm uninstall --user 0 com.android.vending` 成功；随后 `pm list packages -d`
  数量 39→38，`dumpsys` 显示 `User 0 ... installed=false`。
- 恢复方法（如将来需要）：`adb shell cmd package install-existing --user 0 com.android.vending`。
- 其余 38 个禁用包状态未变。

## Google Assistant 再次自动恢复（2026-12-26 04:37）

- 检查 `pm list packages -d`（37 个）发现 `com.google.android.wearable.assistant` 又不在禁用列表中，
  但 `pm list packages` 仍能查到它（系统重新启用了）；`com.android.vending` 已彻底不在包列表（Play 仍移除）。
- 处理：执行 `adb shell pm uninstall --user 0 com.google.android.wearable.assistant` 成功；
  随后 `pm list packages | grep -E 'com.google.android.wearable.assistant|com.android.vending'`
  两者都不存在（`both absent`），`pm list packages -d` 保持 37。
- 恢复方法：`adb shell cmd package install-existing --user 0 com.google.android.wearable.assistant`。
- 说明：这是之前记录过的“Assistant 重启后自动恢复”问题的最终处理（从 disable 改为 uninstall --user 0）；
  同时 Voice Assistant 已由 WatchAgent 的语音助手/KWS 替代，不需要 Google Assistant。
