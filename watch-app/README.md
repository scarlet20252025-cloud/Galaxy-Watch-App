# WatchAgent（最小 Wear OS 工程）

> 目的：先把「构建 → adb install → 在 SM-L310 上启动」链路打通；功能会逐步扩展到 Agent 控制面 / 表盘 / 语音。

## 当前版本矩阵（2026-12-25）

| 组件 | 版本 | 说明 |
|---|---|---|
| Gradle | 8.8（本机 `D:/MC/GitHub/gradle-8.8`） | 本机已有；Gradle 9.9.4 下载太慢（~65 KB/s），暂不升级 |
| AGP | 8.6.1 | 与 Gradle 8.8 匹配；**注意** AGP 9.x 的 Gradle 9.9.4 尚未下载 |
| Kotlin / Compose 插件 | 2.0.21 | 与 Wear Compose 1.4.0 匹配；后续计划迁到 2.5.0 / 1.7.2（见 docs/02） |
| Compose BOM | 2024.12.01 | — |
| Wear Compose | 1.4.0（foundation / material） | 后续计划迁到 material3 1.7.2 |
| activity-compose | 1.9.3 | — |
| compileSdk / targetSdk / minSdk | 35 / 35 / 34 | 本机已装 platforms;android-35 + build-tools;35.0.0；设备实际 SDK 36 |
| JDK | 17（`C:/Program Files/Java/jdk-17`） | 不要用系统默认 Java 25 |

> 为什么不用 docs/02 的 AGP 9.5.3 / Gradle 9.9.4 / Kotlin 2.5.0 / Wear Compose 1.7.2：Gradle 9.9.4 下载速度只有约 65 KB/s，预计 30+ 分钟；先用现有工具链打通流程，等下载条件改善后再升级（升级时去掉 `org.jetbrains.kotlin.android`，改用 AGP 9 内置 Kotlin，并重新验证）。

## 构建

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
export JAVA_HOME="C:/Program Files/Java/jdk-17"
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

### 中文路径问题

仓库在 `E:\肥鱼不乐园\...`（非 ASCII 路径），AGP 默认拒绝；`gradle.properties` 里已加：

```properties
android.overridePathCheck=true
```

实测可以正常完成构建；若之后 aapt2/资源编译遇到编码问题，可把工程复制/链接到纯 ASCII 路径构建。

## 安装与启动

手表必须已开启无线调试并连上同一网络（`adb pair` 只需一次）：

```bash
ADB="E:/Android/Sdk/platform-tools/adb.exe"
"$ADB" connect <手表IP>:<无线调试端口>
"$ADB" -s <手表IP>:<无线调试端口> install -r app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s <手表IP>:<无线调试端口> shell am start -n com.scarlet.watchagent/.MainActivity
```

> 不要用 `C:\Windows\System32\adb.exe`（1.0.26，不支持 `adb pair`）。无线调试端口在息屏/重启/开关后会变化；当前我们通过 `android.overridePathCheck` + 保持屏幕常亮（`svc power stayon true` + `settings put system screen_off_timeout 1800000`）来维持连接。

## 当前界面

`MainActivity`：黑底居中显示 “Agent Watch / 最小工程 · SM-L310 / 点我 / 已点击 N 次”。

2026-12-25 实测：安装成功（APK 20,116,652 字节），`topResumedActivity=com.scarlet.watchagent/.MainActivity`，UI dump 文本为 `Agent Watch`、`最小工程 · SM-L310`、`点我`、`已点击 0 次`；截图见 `../docs/data/screenshot-hello-20261225.png`。

## 下一步

1. 把 `MainActivity` 换成 Wear 的 `ScalingLazyColumn` 会话列表/状态页（Mock 数据）。
2. 升级工具链到 docs/02 推荐版本（Gradle 9.9.4 下载完成后）。
3. 添加 `AgentClient`（WSS 控制面）与 `AgentStateStore`（Room/DataStore）。
4. 做 WFF 表盘原型 + `ComplicationDataSourceService`（Agent 状态 / 待审批数）。
5. 语音：`AudioRecord` 16k + Opus + WSS（先半双工）。
