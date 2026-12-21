# 精简系统与省电策略（Galaxy Watch 7 / Wear OS）

> 目标：删掉大部分系统预装、换成更合适的第三方/自研 App，并把续航和体验拉满。
> 原则：**先记录基线 → 分批禁用/卸载 → 每批验证 → 随时可回滚**；不要一次删完，不要动保护名单。

## 1. 先记住三条规矩

- 卸载用 `pm uninstall --user 0 <包名>`（只对当前用户移除，系统分区里的 APK 还在，可 `cmd package install-existing <包名>` 恢复）；或 `pm disable-user --user 0 <包名>`（禁用）。
- **不要删**：系统 UI/设置/蓝牙/Wi-Fi/网络栈/电话、输入法（唯一键盘）、表盘引擎（watchface runtime/complicationhelper/companionhelper）、权限控制器、包安装器、安全与紧急呼叫、FOTA 更新、手表与手机连接组件（secondconnection、clientconnection、`com.google.wear.services` 等）。
- 先跑一次包列表快照，再拿社区脚本当参考而不是盲用；**国行没有 GMS/Play 商店，国外清单里的 Google 包很多根本不存在**，包名也随 One UI Watch 版本变化。
  - 参考工具：[watch-debloat](https://github.com/akssmax/watch-debloat)（Bash，Quick/Medium/Advanced 分级、dry-run、自动保护当前表盘与键盘、可 restore）；[galaxy-watch-safe-debloat](https://github.com/saimvibecoder/galaxy-watch-safe-debloat)（Windows PowerShell，逐包确认、快照与恢复脚本、受保护清单）；[CleanYourWatch](https://github.com/pedrohrsilva/cleanyourwatch)（Python，预设 + RAM/CPU 对比测量）。
  - 讨论：XDA [Galaxy Watch 6 & 7 ADB debloat & connecting](https://xdaforums.com/t/galaxy-watch-6-7-adb-debloat-connecting.4613093/)、XDA [Debloating and maximizing battery life](https://xdaforums.com/t/debloating-and-maximizing-battery-life-for-almost-any-galaxy-watch.4757355/)、[Notebookcheck 教程](https://www.notebookcheck.net/How-to-debloat-and-significantly-increase-the-battery-life-on-your-Galaxy-Watch-4-5-or-6.810665.0.html)。
  - 社区实测参考：Galaxy Watch 4 精简后 **241 → 158 个包**，约 360MB RAM 释放（watch-debloat）；Galaxy Watch 6 精简 25 个包后 RAM 使用 **1351.5 → 1209.1 MB（-10.5%）**（CleanYourWatch）。这些是老机型、非受控放电测试，手感和续航收益要自己量。

## 2. 卸载分级

### A 级：纯膨胀，几乎无感（可先删）

| 包/类别 | 说明 | 你会失去 |
|---|---|---|
| `com.samsung.android.bixby.agent` / `bixby.wakeup` | Bixby 助手与语音唤醒（常驻监听） | Bixby；长按 Home 键需改映射 |
| `com.sec.android.diagmonagent`、`com.samsung.android.dqagent` | 三星诊断/数据质量上报 | 无 |
| `com.samsung.android.samsungpay.gear` | 三星 Pay | 手表刷卡支付 |
| `com.samsung.sree.*`（Global Goals） | 公益表盘/小组件 | 这些表盘 |
| `*.retailattractloop`（商店演示循环） | 演示模式 | 无 |
| 附带字体（`com.monotype.android.font.*`） | 几个装饰字体 | 字体 |
| 不用的预装表盘（`com.samsung.android.watch.watchface.*`，**千万别删 `complicationhelper`/`companionhelper` 和当前表盘**） | 30+ 个表盘 | 对应表盘 |
| Knox 企业 MDM、内置 Outlook、Smart Switch 相关 | 多数人不用 | 对应功能（备份/传输需要 Smart Switch 的话保留） |
| Samsung Internet / Samsung Weather / Calculator / Voice Recorder / Music / Music transfer 等 | 按需删；有替代或可回手机 | 对应功能 |
| `com.google.android.wearable.assistant`、Play 商店等（外版/有 GMS 的机器） | 若无用可删/禁 | Google 助手、Play 商店 |

### B 级：按需，删前想清楚

- **Samsung Health 及健康服务**：ECG、BIA、睡眠、血氧等依赖三星私有传感器与健康服务，**第三方无法完全替代**。要这些功能就保留，但把连续监测关掉（见第 4 节）；完全不用才删，约可省几十 MB。
- **Galaxy Store**：要装/更新三星应用和表盘就保留，否则可禁。
- **Samsung Find / Find My Watch**：保留（找表/防盗）。
- **无障碍/TTS（TalkBack、Samsung TTS、Google TTS）**：不用可删，但会影响语音反馈/无障碍；删前确认。
- **Samsung Pay / Google Wallet**：要手表支付才留。
- **LTE/IMS 栈**：仅 WiFi 版可删；**国行蓝牙版**没有 eSIM，可按需；LTE 版必须保留。
- **Smart Switch / 备份还原**：不用备份可删。

### C 级：绝对保留

系统 UI、设置、蓝牙、Wi-Fi、NFC（要用支付/门禁才留；不用可关 NFC 开关）、Telecom/电话、输入法、表盘引擎（`watchface.runtime`、`complicationhelper`、`companionhelper`、`dwf.receiver`、`protolayout.renderer`）、`com.google.wear.services`、`secondconnection`、`clientconnection`、`bluetoothagent`、Samsung account（要用三星账号同步）、包安装器、权限控制器、Safety/Emergency、FOTA 更新（`wssyncmldm`、`setupwizard.fota`）。

### D 级：不建议动

- 来路不明的 `mcfds`、`gru`、`runestone`、`stf`、`aircommandmanager`、`intellivoiceservice`、`knox.samsung` 等——副作用没文档。
- 工厂/测试菜单（`servicemodeapp`、`hwmoduletest`、`wlantest` 等）：平时闲置，删了没收益。
- Android 系统模块（`adservices`、`federatedcompute`、`ondevicepersonalization` 等）：其他组件依赖。

## 3. 第三方替换建议

- **表盘**：优先“静态、深色、少复杂功能、可关 AOD”的表盘（如 Pixel Minimal Watch Face 这类极简款，sideload APK）；**别用重度动画/常亮/Facer 类重表盘**——表盘耗电往往比删几个系统包更明显。保留 1–2 个原厂表盘兜底。
- **键盘**：先不动默认键盘（唯一输入法，删了连 Wi-Fi 密码都输不了）。真要用 Gboard Wear 再装，确认能切换后再考虑禁原键盘。
- **助手**：不用找第三方替代——**用你自己的语音 App（KWS + 实时语音）替代 Bixby**。
- **健康**：Samsung Health 的 ECG/BIA/睡眠难以替代；保留核心，关掉连续心率/睡眠血氧/连续压力/自动运动检测。
- **音乐/播客**：离线播放或手机控制；手表端流媒体费电。
- **浏览器/地图/长文本**：手表上删掉，回手机。
- **启动器/系统级替换**：收益不明、风险高，先不做。

## 4. 省电设置清单（体验优先）

**显示与交互**
- 关闭 Always On Display（常亮）；关闭「抬腕唤醒」或只在需要时开；关闭「触摸屏幕唤醒」。
- 屏幕超时 15 秒；亮度自动/偏低；关闭「触摸灵敏度」。
- 动画缩放 0.5x（体验更跟手，不提升 CPU 性能）；开启「减少动画」。

**健康传感器（Samsung Health）**
- 心率：改为「静止时每 10 分钟」；关闭连续心率。
- 关闭「睡眠期间血氧」、连续压力测量、自动检测运动（按需开）。
- ECG/血压按需手动测。

**网络**
- 平时蓝牙连手机即可；**关掉 Wi-Fi auto**（设置 → 连接 → Wi-Fi → 自动），只在调试/上传时开 Wi-Fi。
- 开发者选项里「充电时自动开 Wi-Fi」关掉；用完关掉 ADB 调试与无线调试（它们会一直让 Wi-Fi 保持活跃，比删包更耗电）。
- 关闭蓝牙/Wi-Fi 扫描（位置扫描）；GPS 只在运动时开。
- 不用「始终开启的连接」（如常开热点）。

**通知与同步**
- 只让高优先级 App 上腕通知；关掉营销/新闻类通知、关闭通知预览。
- 关闭三星云/诊断数据上传；关掉不用的账户同步。
- 打开「睡眠模式/就寝模式」「勿扰」定时；需要极致省电时用「仅手表模式」或「省电模式」。

**后台**
- **不要**调开发者选项的「后台进程限制」、不要限制系统/健康 App 的后台——会延迟通知、断连、丢健康数据。
- 自家 App 需要常驻时：前台服务 + OngoingActivity，并用 `adb shell dumpsys deviceidle whitelist +包名` 加 Doze 白名单（先确认它真的值得常驻）。
- 少装常驻后台的第三方 App（表盘、监测、助手类最多留一个）。

## 5. 实测方法（到手后做）

```bash
ADB="E:/Android/Sdk/platform-tools/adb.exe"
"$ADB" shell pm list packages -f > packages-before.txt      # 基线快照
"$ADB" shell dumpsys battery > battery-before.txt
"$ADB" shell dumpsys batterystats --reset                   # 重置统计（或看 --charged）
# 使用 8 小时 / 一晚待机
"$ADB" shell dumpsys battery
"$ADB" shell dumpsys batterystats --charged | head -80       # 看各进程耗电
"$ADB" shell top -n 1 | head -20                             # 实时 CPU
```

对比：精简前/后各一晚 8h 待机掉电百分比；轻度使用一天的总掉电；再看 RAM（`dumpsys meminfo`）与卡顿感。先小批量（如只删 Bixby + 诊断），验证通知、健康、连接都正常后再下一批。

## 6. 国行 / 外版 / Watch 7 注意

- **外版（非国行）**：有完整 GMS / Play 商店，可正常使用 Google 助手、Gboard、Google 钱包、Google Maps、Keep 等——第三方替换的选择更多；同时预装 Google 全家桶（Play 商店、Assistant、Chromecast、GoogleCamera、SoundCloud 等）也更多。
  - 极限省电时，可禁用/卸载不用的 Google 应用（尤其 **Google Assistant 常驻监听**，和自研语音冲突；以及 Play 商店、Chromecast 等），但**要保留 `com.google.android.gms`（Play 服务）与 `com.google.android.gsf` 核心**，否则 Google 账号、Play 相关和部分依赖 GMS 的系统功能会出问题。
  - 外版同样有三星全家桶（Bixby、Samsung Pay、Galaxy Store、SmartThings 等），按第 2 节分级按需删。
  - 外版 **LTE 版** eSIM 绑定当地运营商，国内一般开不了三大运营商 eSIM；**蓝牙版无 eSIM**，照旧 Wi-Fi / 蓝牙。
  - **ABI 不要想当然**：国行 Watch 7 实测是 32 位 armeabi-v7a，但外版需自己 `adb shell getprop ro.product.cpu.abilist` 确认；App 带 native 库时建议 arm64-v8a + armeabi-v7a 都打包。
  - 闲鱼买外版注意：确认型号后缀/地区版本、是否运营商锁（美版 LTE 尤其）、无前机主账号锁；外版更新通常更快（韩国先行），且没有国行保修。
  - 外版手表配国行手机：Galaxy Wearable 一般可用，但 Google 服务 / FCM 推送是否能用取决于手机端有没有 GMS 和网络环境；开发上仍然推荐自有 WebSocket/HTTPS 直连服务器。
- **国行**：无 GMS / Play 商店，国外清单里的 Google 包多数不存在；`pm list packages` 看到的才是你的。
- 有项目实测国行 Watch 7 是 **32 位 armeabi-v7a**（详见 [02 文档](02-wear-os-dev.md)），装第三方 APK 注意 ABI。
- 精简后系统更新（FOTA）通常不受影响（APK 仍在 /system），但更新前最好恢复所有包；不要在 OTA 过程中禁用更新组件。
- 想回滚单个包：`adb shell cmd package install-existing --user 0 <包名>`；禁用恢复：`adb shell pm enable --user 0 <包名>`。完整回滚=恢复上一次的 restore 脚本，或恢复出厂设置（会清数据）。

## 7. 到手执行顺序

1. 连上无线 ADB，导出 `pm list packages -f` 与 `dumpsys battery` 基线。
2. 跑一个社区脚本的 dry-run（先预览，不执行）；挑出你确认不用的包。
3. 第一批只删 A 级中的“零风险”项（Bixby、诊断、演示、字体、不用表盘）。
4. 重启，验证：通知、来电、Samsung Health 读数、Galaxy Wearable 连接、键盘输入、当前表盘。
5. 按第 4 节调显示/健康/网络/通知设置，测一晚待机。
6. 第二批再删“你确定不用”的 Samsung 应用（Pay、Browser、Weather、Music…）；每批都留 restore 记录。
7. 全部稳定后再开始装自研 App 和第三方表盘，避免变量混在一起。
