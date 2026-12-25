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

## 当前界面（2026-12-25）

入口 `com.scarlet.watchagent/.MainActivity` 渲染 `ui/AgentApp.kt`（本地 `MockData`，无网络）：

- **主页**：4 个 Mock 会话（状态 + 摘要 + 工作区 + 时间）+ 待审批横幅；顶部 `TimeText`、`ScalingLazyList` 滚动。
- **会话详情**：消息气泡（用户/Agent/系统）、状态、待审批入口，底部“语音输入（即将接入）”。
- **审批中心 → 审批详情**：显示 tool / summary / detail，「允许一次 / 拒绝」；决定后返回所属会话并更新状态与预览。**真机实测**：点击待审批横幅 → 打开第一条审批 → 点「允许一次」→ 返回会话页，状态由「待审批」变为「运行中」，无崩溃。
- 早先的最小 Hello 页面截图：`../docs/data/screenshot-hello-20261225.png`；新 UI 截图：`../docs/data/screenshot-home-20261225.png`、`screenshot-approvals-20261225.png`、`screenshot-approval-detail-20261225.png`、`screenshot-session-detail-20261225.png`。
- 源码：`model/AgentModels.kt`、`data/MockData.kt`、`ui/AgentApp.kt`。
- 已知：`com.google.android.wearable.assistant` 第一次重启后曾被系统自动重新启用（已重新冻结；若再复发应改用 `pm uninstall --user 0`）。

## 下一步

1. 接入控制面 WebSocket：`AgentClient` + `AgentStateStore`（替换 `MockData`；先本地 mock server，再对接真实网关）。
2. 升级工具链到 docs/02 推荐版本（Gradle 9.9.4 下载完成后）。
3. 做 WFF 表盘原型 + `ComplicationDataSourceService`（Agent 状态 / 待审批数）。
4. 语音：`AudioRecord` 16k + Opus + WSS（先半双工）。
5. 性能优化与真机耗电回归。
