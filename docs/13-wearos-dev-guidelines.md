# Wear OS 开发经验与权威资料筛选（2026-12-24）

> 起因：看了 Gitee [Lance21954/word](https://gitee.com/Lance21954/word)（拾词，release [v1.0.2](https://gitee.com/Lance21954/word/releases/tag/v1.0.2)）。
> 说明：该仓库**没有源码，也没有显式的开发规范文档**；下面把它能提供的经验（release 记录 + APK 静态分析）和另外筛出的更好资料分开写。

## 1. Gitee「拾词」仓库：实际有什么、能学什么

### 1.1 仓库实况

- 文件只有：`LICENSE`（MIT）、`wordbooks/README.md`、`wordbooks/index.json`、`wordbooks/*.ldwb`（9 本词书）。
- 分支只有 `master`；完整历史 7 个提交；tags 到 **v2.1.0**（不是只有 v1.0.2）。源码不在仓库里，APK 只放在 Releases 附件。
- 所以“对 Wear OS 开发的经验规范”不在文件里，而在 release 说明和 APK 行为里。

### 1.2 Release 说明里能提炼的经验

| 版本 | 说明中的内容 | 可迁移的经验 |
|---|---|---|
| v1.0.1 | 新增下载词书；学习页返回改为 EdgeButton；更新/下载进度条 | 圆屏返回用 Wear Compose 的 **EdgeButton**；长任务要有进度反馈 |
| v1.0.2 | 修复 Gitee 附件 **gzip 响应导致下载失败**；更新/下载自动重试 3 次 + 延长连接/读取超时 | 下载二进制（APK/词书）要正确处理 `Content-Encoding`；失败要重试 + 超时 + 校验（大小/哈希/zip 签名） |
| v1.0.6 | 动态队列、撤销上一词、期望保持率、4 点学习日、中文查词、例句发音 | 算法/学习策略要可调、可撤销；离线数据也要支持查词和发音 |
| v2.0.2 | Gitee API 限流/不可用时，自动解析 release 网页取版本与 APK；新增**真实页面样本单元测试** | 更新检查要有 API → 网页解析的降级路径，并用真实样本做单测 |
| v2.0.3 | 教材词书分级菜单；目录 v3 加 `edition/book/unit/unitTitle` | 目录/格式要可演进（版本化 schema） |
| v2.1.0 | 主页滚动与卡片紧凑、拼写模式、统计图表等；标注“试验版，谨慎更新” | 圆屏小屏交互需反复真机迭代；实验功能与稳定版要分开 |

### 1.3 v1.0.2 APK 静态分析（8.1 MB，仅静态检查，未上机）

| 项目 | 结果 |
|---|---|
| 包名/版本 | `com.shici.wear` / 1.0.2（versionCode 13） |
| SDK/构建 | minSdk **30**（Wear OS 3）、targetSdk **36**、compileSdk **36**；AGP **8.9.2**；Kotlin + Compose |
| 主要库 | Compose、androidx.wear.compose、Room、FSRS（间隔复习算法） |
| 未见/未依赖 | dex 里没搜到 OkHttp/Ktor/WorkManager/DataStore/Horologist 的包名字符串；从规模看是轻量自实现 |
| 原生产物 | `lib/arm64-v8a` + `lib/armeabi-v7a`（唯一 `.so` 是 `libandroidx.graphics.path.so`）；`native-code` 两种 ABI |
| 资源 | `assets/dict.db.bin` 4.72 MB（内置本地词典/词库）；`baseline.prof`/`baseline.profm`（ProfileInstaller）；`changelog.txt` |
| Manifest | 单一 `MainActivity`；`android.hardware.type.watch`；`com.google.android.wearable.standalone=true`；`uses-library com.google.android.wearable` 与 `wear-sdk` 都是 `required=false`；`FileProvider`；`androidx.room.MultiInstanceInvalidationService`；`ProfileInstallReceiver` |
| 权限 | `INTERNET`、`VIBRATE`、`REQUEST_INSTALL_PACKAGES`（应用内更新）、`READ_EXTERNAL_STORAGE`（maxSdk 32）、`MANAGE_EXTERNAL_STORAGE`（导入自定义词书） |

**值得学：** 单 Activity + Compose + Room + 本地资源；`baseline.prof` 优化启动；同时出 arm64-v8a/armeabi-v7a；standalone 且不强制依赖 Wearable SDK；关于页自更新用 FileProvider。
**不要照抄：**
- `MANAGE_EXTERNAL_STORAGE`（所有文件访问）权限过重，Google Play 审核风险高；导入文件应优先用 **SAF (`ACTION_OPEN_DOCUMENT`) / MediaStore**，只申请真正需要的权限。
- `REQUEST_INSTALL_PACKAGES` 自更新适合个人侧载，上架 Play 时尽量改用 Play In-App Updates。
- 它的 minSdk/target/compile 是它自己的选择；我们的版本按 [02 文档](02-wear-os-dev.md)（当前环境只有 platform 35，M0 需装 37 后再用 compile 37 / target 36 / min 34）。
- 仓库里的 MIT 只覆盖词书数据；APK 未见单独开源许可，别把反编译结果当 MIT 代码复用。

## 2. 更好的资料（按优先级筛选）

### 2.1 必读官方文档（P0）

| 主题 | 链接 | 为什么 |
|---|---|---|
| Wear OS 设计原则 | <https://developer.android.com/training/wearables/principles> | 表盘交互只有几秒、只做关键任务、Tile/通知的定位 |
| Wear OS 应用质量 | <https://developer.android.com/docs/quality-guidelines/wear-app-quality> | 应用质量、兼容、独立运行、通知等要求 |
| Compose for Wear OS | <https://developer.android.com/training/wearables/compose> | 我们的 UI 主线；圆屏组件、EdgeButton、ScalingLazyColumn |
| Wear OS 7 变更 / 版本总览 | <https://developer.android.com/training/wearables/versions/7/changes>、<https://developer.android.com/training/wearables/versions> | 后台音频/FGS 收紧、API 37 访问局域网需 `ACCESS_LOCAL_NETWORK` |
| Play target API 要求 | <https://developer.android.com/google/play/requirements/target-sdk> | 2026-08-31 起 Wear OS 新应用/更新 target 35+ |
| 64 位要求 | <https://developer.android.com/blog/posts/get-your-wear-os-apps-ready-for-the-64-bit-requirement> | 2026-09-15 起含 native 代码需 64 位 |
| 前台服务启动限制 | <https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start> | 麦克风 FGS 只能在前台启动（与我们的语音 App 直接相关） |
| Wear OS 网络通信 | <https://developer.android.com/training/wearables/data/network-communication> | 蓝牙连接手机时流量默认经手机代理；何时走 Wi-Fi/蜂窝；Data Layer 不适合传音频 |
| 无线调试 | <https://developer.android.com/training/wearables/get-started/debug-wifi> | `adb pair`/`adb connect`（GW7 没有数据线） |
| 独立应用 | <https://developer.android.com/training/wearables/apps/standalone-apps> | standalone 声明与不依赖手机运行 |
| 音频/扬声器 | <https://developer.android.com/training/wearables/wearable-sounds> | AudioRecord/AudioTrack、权限、硬件能力 |
| Tiles | <https://developer.android.com/training/articles/wear-tiles> | 入口/待办 Tile |
| Watch Face Format | <https://developer.android.com/training/wearables/wff> | 若做表盘，别用旧 WatchFace API |
| Complications | <https://developer.android.com/training/wearables/watch-faces/adding-complications> | 表盘复杂功能数据源 |
| Wear Widgets（Remote Compose） | <https://developer.android.com/training/wearables/widgets> | Wear OS 7 的新组件形态（Wear OS Samples 的 WearWidget） |

### 2.2 官方示例与工具库（P1，建议直接 clone 读）

- **[android/wear-os-samples](https://github.com/android/wear-os-samples)**（★1425，Apache-2.0，2026-12-21 更新）：官方模块——
  `ComposeStarter`（Compose 起点）、`DataLayer`（表↔手机数据层）、`WatchFaceFormat`、`Complications`、`WearOAuth`（手表登录不用手机 App）、**`WearSpeakerSample`（带扬声器设备的录音/播放与权限处理，和语音项目最相关）**、`WearTilesKotlin`、`WatchFacePush`、**`WearWidget`（Remote Compose）**。
- **[google/horologist](https://github.com/google/horologist)**（★708，Apache-2.0，2026-12-20 更新）：官方补充库——
  - [Network Awareness](https://google.github.io/horologist/network-awareness/)：主动请求/保持 Wi-Fi、网络状态观察（解决“实时语音走蓝牙代理很慢”的问题）；
  - [Audio Settings](https://google.github.io/horologist/audio/) 与 **Media Toolkit**（[文档](https://google.github.io/horologist/media-toolkit/)）：Media3 后台播放、Wear OS 输出路由（要求蓝牙输出等）；
  - Compose Layout/Material、Tiles、DataLayer、Auth。
  - 注意版本：`main`（0.8.x）面向 Wear Compose 1.6.x / Compose 1.9.x；`release-0.7.x` 面向 Wear Compose 1.5.x / Compose 1.8.x；minSdk 26。和我们 docs/02 的 Wear Compose 1.7.2 对齐前要核对依赖。
- **Samples 的 `WearSpeakerSample` + Horologist Audio/Network Awareness**，基本覆盖我们 M3 语音 MVP 里“录音/扬声器/网络”的官方参考；KWS/ASR/TTS 仍按 [03 文档](03-voice-pipeline.md) 自研。

### 2.3 开源 App 源码参考（P1–P2）

| 项目 | 星/许可/语言 | 可学 | 局限 |
|---|---|---|---|
| [Planetpai/Engrave.Recite-Dictionary](https://github.com/Planetpai/Engrave.Recite-Dictionary)（刻词） | ★2 / MIT / Kotlin（2026-11-22 更新） | **有完整源码**的独立 Wear OS 背单词 App：离线优先、SRS 调度、每日提醒、圆屏 UI；README 说明 Wear OS 4/SDK 29、只在 Watch4 测试 | 项目小、只在旧表验证；旧 SDK，需要移植到 Wear OS 7/API 34+ |
| [Gitee Lance21954/word](https://gitee.com/Lance21954/word)（拾词） | 仓库 MIT（仅词书）/ APK 无源码 | release 工程经验 + APK 架构（见上）；自更新/下载降级/单测真实样本 | 无源码；权限过重；只能参考行为 |
| [TutkuAydin/WearVocab](https://github.com/TutkuAydin/WearVocab) | ★0 / 无 License / Kotlin | 手机+手表架构：Room、Retrofit、MVI/MVVM、Data Layer、ScalingLazyColumn、CompactButton、语音反馈 | **无 License，只能读不能抄**；社区项目 |
| 本仓库 docs/11、12 的 bitty.cool、hermes-wear、ClawWatch、WakeHermesClaw、SayOVA 等 | 各自 MIT/AGPL 等 | 手表端 Agent/语音/唤醒/审批的架构参考 | 多为特定项目/设备，不替代官方规范 |

### 2.4 不采信 / 降权的资料

- Android Wear / Wear OS 2 时代教程（ADB over Bluetooth via `adb-hub`、旧 WatchFace API、非 standalone 设计）。
- 把手机 Compose 示例直接套到手表（大屏布局、横向滚动、长文本、触控目标过小）。
- 无 License 的仓库（WearVocab、Nexus-Watch、llmwear 等）只读不抄。
- 只在 OPPO/Android 11 或小米手表上验证过的项目，要按 GW7（Wear OS 7、32 位用户空间、蓝牙版）重新验证。
- 直接照抄 `MANAGE_EXTERNAL_STORAGE`、`REQUEST_INSTALL_PACKAGES` 自更新上架；root 教程（见 [09](09-adb-capabilities.md)）。

## 3. 本项目采纳的开发规范清单

**Manifest/构建**
- [ ] `android.hardware.type.watch`、`com.google.android.wearable.standalone=true`；不强制依赖 Wearable SDK（除非用 Data Layer/Play 服务）。
- [ ] minSdk 34 / targetSdk 36 / compileSdk 37；Kotlin 2.5.0 / AGP 9.5.3 / Gradle 9.9.4 / Wear Compose 1.7.2（见 [02](02-wear-os-dev.md)；装好 SDK platform 37 后）。
- [ ] 纯 Kotlin 不含 `.so`；一旦引入 sherpa-onnx/Opus/Vosk/WebRTC 等 native 库，**同时打包 armeabi-v7a 与 arm64-v8a**（拾词也是双 ABI），GW7 上先 `getprop ro.product.cpu.abilist`。
- [ ] 开 R8、baseline profile（`assets/dexopt/`），别让 APK 膨胀（拾词 8.1MB 是合理参考）。

**权限与后台**
- [ ] 只申请：`INTERNET`、`RECORD_AUDIO`、`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MICROPHONE`、`POST_NOTIFICATIONS`、`VIBRATE`；不要 `MANAGE_EXTERNAL_STORAGE`；导入文件用 SAF/MediaStore。
- [ ] 麦克风前台服务只能在可见 Activity 里启动；OngoingActivity + 常驻通知；必要时 `PARTIAL_WAKE_LOCK`；Doze 白名单只给自己；按 [02](02-wear-os-dev.md) 检查 Wear OS 7 后台音频限制。
- [ ] 若带自更新：FileProvider + 校验 + 失败回退；上架 Play 优先用 Play In-App Updates。

**网络/更新**
- [ ] 实时语音主动请求并保持 Wi-Fi（Horologist Network Awareness）；识别蓝牙代理路径；WSS 心跳 + 指数退避重连。
- [ ] 下载（更新/词书/模型）：处理 gzip 编码、超时、有限重试、进度、大小/hash 校验；API 失败时降级网页解析，单测覆盖真实页面样本（拾词 v1.0.2/v2.0.2 的教训）。
- [ ] 不把 Data Layer 当音频/大文件通道。

**音频**
- [ ] AudioRecord 16k 单声道 PCM16 → Opus 24kbps/20ms → WSS；先半双工；`VOICE_COMMUNICATION` 仅尝试，不假定 AEC 可用（[03](03-voice-pipeline.md)）。
- [ ] 用 `WearSpeakerSample` 的权限/设备检查写法；蓝牙路由走 `AudioManager.setCommunicationDevice()`（API 31+）。

**UI**
- [ ] Wear Compose Material3：`ScalingLazyColumn`、`CompactButton`/`Chip`、`EdgeButton`（滑动返回）、进度条；圆屏 480×480，深色；单屏只做一件事；旋钮滚动/确认。
- [ ] 首屏是“待处理/待审批”，不是长列表；长文本/设置回手机。

**存储/性能**
- [ ] Room（单一数据源）+ 本地文件；离线优先（参考拾词/刻词）；资源放 assets 但要控制体积。
- [ ] Baseline Profile + ProfileInstaller；启动不阻塞主线程；避免在表上做大文件解析（拾词用 4.7MB 本地词典库）。

**测试与发布**
- [ ] 单测覆盖解析/更新/协议边界，含真实页面样本；ADB 安装后 `logcat` + `dumpsys batterystats` 实测；真机测圆屏与熄屏/Doze。
- [ ] 上线前按 Wear OS 应用质量清单过一遍；2026-08-31 后 target 35+，含 native 需 64 位（同时带上 v7a 以兼容 GW7 32 位用户空间）。

## 4. 下一步

1. M0/M3 先把 `WearSpeakerSample` 和 `Horologist network-awareness/audio` 拉下来读，跑通“录音 → 服务器 → 播放”。
2. 用 `Engrave.Recite-Dictionary` 的源码看一个完整 Wear OS 独立 App 的目录结构（Room/调度/提醒/圆屏）。
3. 我们自己的“更新检查/下载”若也放 Gitee/GitHub，直接采用拾词 v1.0.2/v2.0.2 的降级与重试模式，并写真实页面样本单测。
