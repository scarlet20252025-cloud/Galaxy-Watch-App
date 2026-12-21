# 统一管理 App 设计：Galaxy Watch Companion Manager（手机端）

> 目标：把非三星手机配 Galaxy Watch 的“体检、安装引导、权限/保活、配对入口、连接监控”收拢到**一个 Android App**（Kotlin/Compose），不必在多个设置页之间来回找。
> 前提：手机是**一加 Ace 2V，ColorOS 16（Android 16），全套 GMS 可用**；手表是外版 Galaxy Watch 7（Wear OS 7）。

## 1. 先说清边界：能做什么、不能做什么

**能做（普通 App 权限内）**

- 环境体检：GMS/Play 服务/Play 商店、Galaxy Wearable、Galaxy Watch7 插件、Samsung Accessory Service、Samsung Health、Wear OS by Google 的安装/启用状态。
- 权限体检：通知监听、蓝牙/附近设备、位置、自启动/后台（能查多少查多少）、电池优化白名单。
- 一键跳转：Play 商店安装页、系统电池优化页、应用详情页、通知权限页、Galaxy Wearable 的启动入口。
- 配对/安装**向导**：按步骤引导用户清旧组件、装插件、开蓝牙先连、再开 Galaxy Wearable。
- 连接监控：前台服务监听蓝牙 ACL 连接/断开、通知监听读取 Wearable 常驻通知；断连超过 N 分钟本地告警 + 日志。
- 通知过滤：NotificationListenerService 按 App 静音/延迟推送到手表（可选，替代一堆通知管理 App）。
- 手表 ADB 调试助手：显示无线调试步骤、一键复制 `adb pair/connect` 命令；手机端 ADB 客户端（libadb）作为二期。
- **Shizuku 模式（可选增强）**：用户在手机上用无线调试启动 Shizuku 后，App 通过 ADB 级权限执行 `pm grant`、`appops set`、`dumpsys deviceidle whitelist +pkg`、`cmd package` 等。

**不能做（系统安全模型/厂商限制，只能引导或需要 Shizuku/ADB）**

- 不能替用户点 ColorOS 私有“自启动/允许后台活动/超级省电名单”开关（无公开 API）；Shizuku/ADB 也不保证能改 OEM 私有策略，需要真机逐项验证。
- 不能绕过三星对 ECG/血压/不规则心律/睡眠呼吸暂停的**三星手机限定**（Samsung Health Monitor 的厂商校验）。
- 不能在普通 App 里自动完成 Galaxy Wearable 配对（没有公开 SDK/协议），只能调起它并引导。
- 不能替代底层组件：Galaxy Wearable、Watch7 插件、Accessory Service、Samsung Health、GMS 仍然要装；管理 App 只是唯一的**入口/控制台**。

## 2. “一堆管理软件”的真实依赖

| App/组件 | 是否必须 | 作用 |
|---|---|---|
| Google Play 服务（GMS） | 必须（手机已有） | Wear OS 配对/账号/推送基础 |
| Google Play 商店 | 建议 | 安装/更新组件；没有可从 APK 装 |
| Galaxy Wearable | 必须 | 三星手表的配对口 |
| Galaxy Watch7 Plugin | 必须 | 手表型号专用插件（由 Wearable 引导安装） |
| Samsung Accessory Service | 必须 | 三星配件服务（通知/连接等） |
| Samsung Health | 健康功能需要 | 健康数据同步（ECG 等仍需三星手机） |
| Wear OS by Google | 视版本 | 旧组件；国内版可能冲突，安装国际版 |
| Samsung Health Monitor | 非三星基本不用 | ECG/血压（非三星不可用） |
| Google 助理/钱包等 | 可选 | 助手/支付 |

**结论**：需要装 5–6 个组件，但“管理”它们的只有 **Galaxy Wearable** 本身；其余是依赖。管理 App 把检查/设置/监控合到一个界面，减少来回折腾。

## 3. 总体架构

```
┌──────────── 手机端 App（Kotlin + Compose）────────────┐
│  体检引擎 (CheckEngine)                                │
│  引导器 (SetupWizard)  ── 调起 Galaxy Wearable/设置页  │
│  连接监控 (MonitorService, FGS dataSync)               │
│  通知管理 (NotificationListenerService)                │
│  自动化 (Shizuku/ADB worker, 可选)                     │
│  本地日志/历史 (Room)                                  │
└───────────────┬───────────────────────────────────────┘
                │ 可选：Shizuku（无线调试）；未来 companion 同步
┌───────────────▼───────────────────────────────────────┐
│ 手表端 App（Wear Compose：Agent 对话 + 语音）          │
│  自建服务器（WSS/Opus）：ASR/LLM/TTS                   │
└───────────────────────────────────────────────────────┘
```

- 管理 App 与手表业务 App 解耦：管理 App 解决“手机侧把表连好、保活、看状态”；手表 App 只做 Agent/语音。
- 两边共享的只有服务器鉴权/推送信息，通过本地配置或你自己的服务器同步（后续）。

## 4. 功能模块与 MVP

### M1 体检页（核心，先做）
每个检查项返回 `Pass / Fail / Unknown + 修复动作`，点修复跳转对应界面：

- `com.google.android.gms` / `com.android.vending` 安装且启用；Google 账号可登录（仅检查包，不读取账号）。
- Galaxy Wearable / Watch7 Plugin / Accessory Service / Samsung Health 安装与版本。
- 通知监听是否开启（`NotificationManager.isNotificationListenerAccessGranted`）。
- 附近设备/蓝牙权限（`BLUETOOTH_CONNECT/SCAN`）。
- 电池优化白名单：`PowerManager.isIgnoringBatteryOptimizations(pkg)`。
- 已配对蓝牙设备中是否能看到手表（`BluetoothAdapter.getBondedDevices`）。
- 可显示 ColorOS 版本/Android 版本/内存/手表型号。

### M2 引导与一键跳转
- 每一步一个按钮：卸载旧组件（打开应用详情页）、安装组件（Play Store `market://details?id=` 或三星官网 APK）、开蓝牙/位置、去通知监听授权、去电池优化页、启动 Galaxy Wearable。
- 配对向导按 XDA/工具箱流程（清旧组件 → 蓝牙先连 → Wearable 配对 → 登账号放在最后）。
- 用 `Intent` 深链和 `ACTION_*` 系统页面；没有公开深链的只提供按钮和说明。

### M3 保活（Shizuku 可选）
- 普通模式：请求电池优化白名单（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，需用户确认）；无法自动点 OEM 自启动。
- Shizuku 模式：`pm grant` 补全 Wearable/插件/Health 的运行时权限（逐个包、逐条命令、可审查）；`appops set <pkg> RUN_IN_BACKGROUND allow`；`dumpsys deviceidle whitelist +<pkg>`；`cmd package set-install-location`（如需要）。
- **需要 ColorOS 16 真机验证**：标准 `appops`/Doze 白名单与 OPPO 私有“自启动/允许后台活动”是否等价；不等价时显示“请手点”，不要假装成功。

### M4 连接监控
- 前台服务（`foregroundServiceType="dataSync"`/`connectedDevice`，按实际需要）监听：
  - `BluetoothAdapter.ACTION_STATE_CHANGED`、`BluetoothDevice.ACTION_ACL_CONNECTED/DISCONNECTED`（需 `BLUETOOTH_CONNECT`，真机验证 Wear OS 是否广播）。
  - 通知监听：读取 Galaxy Wearable 的常驻连接通知/手表电量通知。
- 断连超过 N 分钟 → 本地通知 + 记录时间线；提供“打开 Galaxy Wearable”按钮（不能替它重连）。
- 用 Room 记录历史，便于定位“到底什么时候断的”。

### M5 通知、ADB 助手（后做）
- 通知过滤：按包名/关键字屏蔽/静音，减少手表打扰（注意不要误杀 Wearable 自身通知）。
- 手表 ADB 助手：生成 `adb pair <IP>:<port>`、`adb connect <IP>:<port>` 命令与步骤；二期可在手机端内置 adb 客户端经无线调试直接连手表（Shizuku/自实现）。

### M6 与手表 App 的联动（后续）
- 手机作为网关转发（蓝牙共享网络/手机热点）、推送转发、健康/电量摘要、配置下发。
- 但手表业务走自建 WebSocket/HTTPS，不依赖 GMS/FCM。

## 5. 技术选型

- 语言/UI：Kotlin 2.x + Jetpack Compose Material3（手机端；与手表端分开模块）。
- minSdk 26（Android 8）以上，targetSdk 35/36（按 2026 年 Play 要求）。
- 组件：PackageManager、PowerManager、BluetoothAdapter/BluetoothManager、NotificationListenerService、Foreground Service、WorkManager、Room、DataStore。
- 可选自动化：Shizuku (`dev.rikka.shizuku:api` + provider)；没有 Shizuku 时所有功能降级为“引导页 + 手动授权”，不阻塞。
- 不需要 root。

## 6. 权限清单（普通模式）

- `BLUETOOTH_CONNECT`、`BLUETOOTH_SCAN`（Android 12+）
- `POST_NOTIFICATIONS`、`FOREGROUND_SERVICE` + 对应类型（`dataSync`/`connectedDevice`）
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（上架 Google Play 需谨慎说明；侧载自用没问题）
- `PACKAGE_USAGE_STATS`（可选，需要“使用情况访问”授权，用于前后台诊断）
- `QUERY_ALL_PACKAGES`（仅侧载自用；Play 上架会被限制；可改用 `QUERY_ALL_PACKAGES` 白名单或 `<queries>` 逐个声明目标包）
- 通知监听（用户手动授权）
- 不申请：GPS 精确定位（除非旧版 Android 蓝牙扫描需要）、通讯录、短信、存储全量等。

## 7. 风险与合规

- **Shizuku 授权**：必须用户在无线调试下主动启动并同意；App 只执行其展示给用户看过的命令清单；不静默提权。
- **Play 政策**：`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`QUERY_ALL_PACKAGES` 上架受限；自用/侧载没问题。若申请公开分发，体检/跳转用 `<queries>` + 特殊访问引导即可。
- **OEM 差异**：ColorOS/OriginOS/HyperOS 私有电池策略不统一；把“能否自动”做成逐机型探测结果，不假设成功。
- **误杀风险**：不要用“强制停止/冻结”其他 App；不要改动系统设置里全局的电池/后台限制。
- **健康功能**：不要在 UI 上暗示非三星手机能用 ECG/血压。

## 8. ColorOS 16 真机验证清单（手表到手后）

- [ ] `isIgnoringBatteryOptimizations` 状态与系统“允许后台活动”开关是否一致
- [ ] Shizuku 执行 `appops set`、`deviceidle whitelist +` 后，锁屏 2h 是否仍保持连接
- [ ] ColorOS“自启动/关联启动”开关是否有 ADB/Shizuku 可改的入口；没有则确认引导页路径
- [ ] 蓝牙 ACL 广播在 Android 16 上能否被注册接收（否则改用通知监听）
- [ ] `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 在 ColorOS 16 是否弹出确认页（或直接进列表）
- [ ] Galaxy Wearable 的启动 Intent/深链是否可用
- [ ] 断连告警的延迟与准确性（对照手表侧/路由器日志）

## 9. MVP 验收

- 体检页 9 项检查全部准确显示；每项“修复”按钮能到达正确页面。
- 在“已正确配置”的 Ace 2V 上连续 24h：断连次数与时间线可查询；断连通知及时（≤ 2 分钟）。
- Shizuku 模式下“一键授权/白名单”命令全部可回显、可撤销；失败时明确提示手动路径。
- 不依赖 root、不绕过系统权限对话框。
