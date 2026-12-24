# Wear OS 开发栈与系统限制（调研 2026-12-20）

> 面向 Galaxy Watch 7（Wear OS 5→7，Exynos W1000，2GB RAM，32GB，蓝牙版）的独立手表 App。
> 权威资料筛选与「拾词」APK 分析补充见 [13 文档](13-wearos-dev-guidelines.md)。
> 结论：Kotlin + Compose for Wear OS 单 Activity；麦克风必须走 `microphone` 类型前台服务且只能在前台启动；**国行 Watch 7 实测运行 32 位 armeabi-v7a**（若带 native 库，必须同时打包 arm64-v8a 与 armeabi-v7a）；不要依赖 GMS/FCM。

## 1. 版本与工程配置（截至 2026-12）

| 组件 | 当前版本 |
|---|---|
| Android Studio | Rabbit 3（2026.2.3 Patch 1） |
| Android Gradle Plugin | **9.5.3**（9.6 仍是预览版，要求 Gradle ≥ 9.6，最高支持 API 37） |
| Gradle | **9.9.4** |
| Kotlin | **2.5.0** |
| Compose for Wear OS | **1.7.2**（1.8 还在 beta） |

- 来源：[Studio 发布说明](https://developer.android.com/studio/releases)、[AGP 发布说明](https://developer.android.com/build/releases/gradle-plugin)、[Kotlin 2.5.0](https://blog.jetbrains.com/kotlin/2026/12/kotlin-2-5-0-released)、[Wear Compose 版本](https://developer.android.com/jetpack/androidx/releases/wear-compose)。
- 独立 App：单个 `:app` 模块；清单声明 `android.hardware.type.watch` 与 `com.google.android.wearable.standalone=true`（[独立应用](https://developer.android.com/training/wearables/apps/standalone-apps)）。
- 建议配置：**minSdk 34 / targetSdk 36 / compileSdk 37**。
  - Wear OS 5 = API 34；Wear OS 6 = API 36；Wear OS 7 = API 37。
  - Google Play 自 2026-08-31 起要求 Wear OS 新应用/更新 target API 35+（[Play 要求](https://developer.android.com/google/play/requirements/target-sdk)）。
- **64 位要求**（2026-09-15 起）：含 native 代码的新应用/更新必须提供 64 位；纯 Kotlin 无 `.so` 不受限，但要检查依赖里的 `.so`（[官方博客](https://developer.android.com/blog/posts/get-your-wear-os-apps-ready-for-the-64-bit-requirement)）。
- **ABI 特别提醒**：有项目实测**国行 Watch 7 为 32 位 armeabi-v7a**（[mihomo-watch-proxy](https://github.com/yansheng1014/mihomo-watch-proxy)）。上架需同时带 arm64-v8a + armeabi-v7a；侧载必须包含 v7a。到手先跑：
  ```bash
  adb shell getprop ro.product.cpu.abilist
  ```
- Watch 7 的 Wear OS 7（API 37）2026-12-15 起在韩国向蓝牙版 beta 用户推送（[Android Authority](https://www.androidauthority.com/galaxy-watch-7-one-ui-9-watch-stable-update-3746510)）。

## 2. 开发者选项与无线 ADB

- 三星官方步骤：「设置 > 关于手表 > 软件信息」连点「软件版本」5 次；开发者选项里分别打开 **ADB 调试** 与 **无线调试**。官方步骤未要求登录三星账号（[Samsung Developers](https://developer.samsung.com/sdp/blog/en/2025/09/25/easy-steps-to-capture-and-collect-logs-from-galaxy-watch)）。
- Wear OS 4 起用 TLS 配对码（[折腾记](https://mrdrinking.pages.dev/galaxy-watch-zhe-teng-ji/)）。手表与电脑同一 Wi-Fi：先 `adb pair IP:配对端口` 输入配对码，再 `adb connect IP:连接端口`。**两个端口不同**；重启无线调试或换网络后要重新 connect，配对通常一次即可；adb 需要 ≥ 30.0.0（[无线调试](https://developer.android.com/training/wearables/get-started/debug-wifi)）。
- 常见问题：路由器 AP 隔离时改用手表/手机热点；连接端口会变化；旧版 adb 不认识 `pair`。
- **国行限制**：无 Play 商店，但可 ADB 侧载（[三星社区](https://www.samsungmembers.cn/thread-1605130-109-147.html)）；GMS API 大多静默失败、无法登录 Google 账号（[中国版说明](https://help.wearosbox.com/faq/os/wearos/wearos-le.html)）；有项目实测 VpnService 被禁用（[mihomo-watch-proxy](https://github.com/yansheng1014/mihomo-watch-proxy)）。**不要依赖 GMS / FCM / Google 语音**，全部用自有 HTTPS/WebSocket。未找到 Knox 阻止 ADB 侧载的官方说明。
- **外版**：有完整 GMS / Play 商店，可用 Google 助手、Gboard、钱包、Maps 等，也可走 FCM 推送；但 Google 服务能否使用还取决于配对手机端有没有 GMS 与网络环境。极限省电时可禁不必要的 Google 应用，**保留 `com.google.android.gms` / `com.google.android.gsf` 核心**。开发上仍建议自有 HTTPS/WebSocket，避免绑定 Google 生态。

## 3. 后台与常驻录音

- 必须用 **microphone 类型前台服务**：声明 `FOREGROUND_SERVICE_MICROPHONE` + `RECORD_AUDIO`。Android 14+ **只能在可见 Activity 时启动**；从后台或 `BOOT_COMPLETED` 启动会抛 `SecurityException`（[FGS 后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)、[FGS 类型](https://developer.android.com/develop/background-work/services/fgs/service-types)）。
- 熄屏：三星称无 FGS 时约 60 秒后暂停录音；需要 FGS + `PARTIAL_WAKE_LOCK` 才能持续（[Samsung Developers 2026-04](https://developer.samsung.com/galaxy-watch/blog/en/2026/04/23/continuous-heart-rate-tracking-on-galaxy-watch-even-with-the-screen-off)）。
- 耗电：有 24/7 录音项目实测约**每 5 分钟 1%（≈12%/小时）**（[omi4WearOS](https://github.com/neurocis/omi4WearOS)）。425mAh 电池下必须实测。
- 需要常驻通知；超过 1 分钟的会议录音，WO-V4 要求配合 OngoingActivity 或 Live Update（[WO-V4](https://developer.android.com/docs/quality-guidelines/wear-app-quality)）。
- 三星「休眠应用」机制：约 3 天未使用会限制 FGS，须在系统里设为“不受限制”（[三星机制](https://developer.samsung.com/mobile/app-management.html)）；One UI 6 起，符合规范的 target 34 FGS 受保证。
- Doze 会挂起网络并忽略 wakelock；Wear OS 通常没有电池优化入口（[社区实测](https://stackoverflow.com/questions/73219673/battery-optimization-not-available-on-wearos)），需 `adb shell dumpsys deviceidle whitelist +包名` 加白（[Doze](https://developer.android.com/training/monitoring-device-state/doze-standby)）。
- Wear OS 7 后台音频强化：后台音频交互必须运行 FGS（[Wear OS 7 变更](https://developer.android.com/training/wearables/versions/7/changes)）。

## 4. 音频 API 要点

- `AudioRecord`：16kHz 单声道 PCM16；先 `getMinBufferSize` 校验，不支持就改 48kHz 重采样；`setPreferredDevice` 选择输入设备（[AudioRecord](https://developer.android.com/reference/android/media/AudioRecord)）。
- **AEC 不能假定可用**：`AcousticEchoCanceler.isAvailable()` 只在部分设备 true（[AEC](https://developer.android.com/reference/android/media/audiofx/AcousticEchoCanceler)）；`AudioSource.VOICE_COMMUNICATION` 可让平台启用 AEC/AGC（[AudioSource](https://developer.android.com/reference/android/media/MediaRecorder.AudioSource)）。同时外放 TTS 并录音时，首版走半双工；全双工必须真机测。
- 输出：Wear OS 媒体输出建议蓝牙耳机/音箱；内置扬声器可放 TTS，但官方定位为非媒体场景（[Wear 音频](https://developer.android.com/training/wearables/apps/audio)）。蓝牙输出 A2DP/BLE；耳机麦克风走 SCO/BLE；API 31+ 用 `AudioManager.setCommunicationDevice()`（`startBluetoothSco` 已弃用）。
- 若 targetSdk 设到 37，访问**局域网**服务器还需 `ACCESS_LOCAL_NETWORK` 权限（[Wear OS 版本说明](https://developer.android.com/training/wearables/versions)）。

## 5. 参考项目

- 官方：[wear-os-samples](https://github.com/android/wear-os-samples)。
- [android-wear-voice](https://github.com/0xConnorRhodes/android-wear-voice)：Kotlin + Compose，扭腕或默认助理触发，WorkManager 上传。
- [hermes-wearos](https://github.com/borealBytes/hermes-wearos)：Wear OS 5 / Galaxy Watch 实测，自托管网关、tap-to-talk + 本地 VAD + 流式回复。
- [koememo](https://github.com/Bardielz/koememo)：中文多模块，Galaxy Watch5 上验证，FGS 录音。
- [omi4WearOS](https://github.com/neurocis/omi4WearOS)：16k PCM + Silero VAD + Opus，24/7 录音实测。

## 6. 推荐技术栈与避坑

**推荐**：Kotlin 2.5 + Compose for Wear OS 1.7.2 + 单 Activity；`AudioRecord` 16k → VAD/Opus → WebSocket 到自建 LLM/TTS；`AudioTrack`/Media3 播放；microphone FGS + `PARTIAL_WAKE_LOCK` + OngoingActivity + 常驻通知；minSdk 34 / target 36 / compile 37；ABI 同时包含 armeabi-v7a、arm64-v8a。

1. **国行 Watch 7 是 32 位**：先 `getprop ro.product.cpu.abilist`，CI 同时产出两种 ABI。
2. **mic FGS 只能在可见时启动**：进程被杀后按持久化状态恢复，不能靠空 Intent 重启。
3. **息屏保活不受保证**：白名单 + 永不休眠 + 通知 + OngoingActivity 都要做，真机连续测 30 分钟以上。
4. **Doze 会断长连接**：用 `adb shell dumpsys deviceidle force-idle` 验证；音频用 Opus。
5. **不要依赖 GMS/FCM/Google 语音**；也别指望替换系统唤醒词——常驻监听约 12%/小时，建议会话内 VAD + 按键/Tile/默认助理触发（第三方助理角色需真机确认）。
