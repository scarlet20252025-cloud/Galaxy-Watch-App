# 手势控制 PC 研究笔记（WatchAgent / Galaxy Watch 7 场景）

> 研究日期：2026-12-26 · 性质：**只读研究**（除本文件外未修改任何文件；未安装软件、未改系统设置）
> 目标设备：Galaxy Watch 7（SM-L310，本地实测 Android 16 / SDK 36、armeabi-v7a；用户口径 "Wear OS 7"） + Windows 11 PC（本机 `NT 10.0.26100.0`）
> 证据标签：**[A]** 已抓取官方/项目正文并逐条核对 · **[B]** 搜索结果 / 项目页 / 本地文档可见，未逐条抓正文 · **[C]** 推断 / 估算 / 待实机验证
> 本地依据：`Galaxy-Watch-App/README.md`（2026-12-25 状态）、`Galaxy-Watch-App/docs/01-galaxy-watch-7-adb.md`、`Galaxy-Watch-App/docs/44-final-architecture-and-status.md`、`Galaxy-Watch-App/tools/mock-gateway/server.py`

---

## 0. 结论速览（TL;DR）

1. **不是"只能走官方"**。真正硬约束只有几处：① 手表端的表冠/触摸/侧键只能通过 Wear OS 官方输入事件拿到（前台、有焦点）；② 要操作**管理员窗口 / UAC 安全桌面 / 锁屏**，普通进程的 `SendInput` 不够，需要管理员、UIAccess 签名应用或硬件 HID；③ 自定义内核驱动/UIAccess 有签名门槛；④ 用 WinRT `InputInjector` 需要受限 capability。传输层、PC 执行层有大量替代路线。
2. 对 WatchAgent 最现实的是 **路线 A：手表前台"遥控模式" → 现有 PC 网关 WebSocket → 被控 PC 的 `SendInput` 执行器**。可复用现有 `/ws/agent`、`AgentClient`、specialUse 前台服务；改动集中在"手势采集页 + PC 输入执行模块 + 鉴权"。
3. 体验上限最高的是 **路线 B：BLE HID / ESP32-S3 HID 桥**：PC 原生识别为鼠标键盘，免 PC 软件、能进 UAC 安全桌面。但 **Galaxy Watch 7 能否直接做 HID 外设必须实测**：Android 官方 `BluetoothHidDevice` 是 HID Device profile（社区资料多指经典蓝牙 BR/EDR），BLE HOGP 外设要自建 GATT（可参考 kshoji 库）；Wear OS 后台保持连接与耗电未知。
4. **表冠 / 滑动 / 侧键只能在手表前台采集**：Wear OS 把旋转事件派发给获得焦点的组件，后台拿不到；后台只能靠 IMU 自检抬腕/敲击——但 Android 9+ 后台传感器受限、耗电高。Wear OS 7 的"单手手势"（Pixel 上 double-pinch / wrist turn）目前**仅 Pixel Watch 3 及更新设备可用** [A]，Galaxy Watch 7 不能默认它可用。
5. 现有网关控制面协议 `hello` 里**没有鉴权字段**（`server.py` 文档头；默认监听 `127.0.0.1:8765`，`--host 0.0.0.0` 才直连）。一旦新增"输入执行"，等于开放远程点击/打字，**必须先补 token/配对、源 IP 白名单、显式开启、动作白名单和限速**。
6. 建议顺序：**A（1–2 天 PoC，验证移动/点击/滚轮/切换窗口）→ B 可行性探测（手表 HID profile 探针；不支持就上 ESP32-S3 桥）→ C（MediaPipe 视觉手势，作为 PC 本机扩展输入源）**。

---

## 1. 术语表

| 术语 | 含义 / 在本场景中的作用 |
|---|---|
| 手势控制（gesture control） | 把连续动作（手、表冠旋转、滑动、敲击）识别成离散或连续输入，再映射成鼠标/键盘/快捷命令 |
| IMU | 惯性测量单元：加速度计 + 陀螺仪（+ 磁力计）；抬腕、翻转、敲击检测的基础 |
| RotaryInput | Wear OS 的旋转输入：表冠、物理旋转表圈、触摸表圈；Compose 用 `onRotaryScrollEvent` / 可滚动容器消费 [B] |
| One-handed gesture | Wear OS 7 的单手手势框架（主要动作 = Pixel 上的 double-pinch；关闭动作 = wrist turn），Compose API 为 `Modifier.oneHandedGesture` [A] |
| HID | Human Interface Device，人机接口设备（鼠标、键盘等）；操作系统按标准报告描述符识别，免专用驱动 |
| HOGP | HID over GATT Profile：BLE 上的 HID 标准（Bluetooth SIG）；Windows 由 `hidovergatt` 传输层接收 [B] |
| HID Report Descriptor | 描述 HID 设备报告格式（按键位图、X/Y 位移、滚轮等）的字节串；BLE HID 鼠标常见 5 字节报告 [B]/[C] |
| BLE GATT | BLE 的通用属性协议（服务/特征/通知）；自定义协议可绕开 HID 标准，但需要两端都写代码 |
| SendInput | Win32 合成键盘/鼠标输入的官方 API（`INPUT` 结构、串行插入输入流）；本项目的核心执行 API [A] |
| UIPI | 用户界面特权隔离：应用只能向**同级或更低完整性**的进程注入输入；`SendInput` 被 UIPI 阻塞时返回 0 且 `GetLastError` 不提示 [A] |
| UIAccess | 受信任的辅助功能应用属性（签名 + 受信位置 + `uiAccess="true"` 清单）；可绕过 UIPI 的部分限制，有签名/安装门槛 [B] |
| UAC / 安全桌面 | 提权确认界面运行在安全桌面；普通用户进程的合成输入不能操作它 [B]/[C] |
| Session 0 | Windows 服务会话，与交互式桌面隔离；服务直接 `SendInput` 到用户桌面不可行（Vista+）[B] |
| UIA | UI Automation：读控件树、对控件执行 Invoke/ValuePattern 等；不是移动鼠标，受权限与控件实现限制 [B] |
| PTP / Precision Touchpad | Windows 精确式触摸板：硬件需符合 HID PTP 规范 + 系统内置驱动；Win11 有 `TouchpadGesturesController` 等新 API [A] |
| 输入注入（input injection） | 合成触摸/笔/鼠标/键盘/游戏手柄事件；WinRT 的 `InputInjector` 需要 `inputInjectionBrokered` 受限能力 [A] |
| FGS | Android 前台服务；必须声明类型与权限（如 `connectedDevice`、`specialUse`），Wear OS 保活依赖它 [B] |
| Health Services | Wear OS 的健康数据 API（心率、步数等）；持续传感器场景官方建议走它 [B] |
| HID++ | Logitech 的私有 HID 扩展协议；Logi Options+ 手势映射依赖自家生态，不对第三方开放 [C] |
| 软件 KVM | 通过局域网把一套键鼠共享给多台电脑（Barrier / Deskflow / Mouse Without Borders）[B] |

---

## 2. 方案一：摄像头 / 视觉手势

### 2.1 典型链路

```
摄像头帧 → 手部检测/关键点（MediaPipe Hands / Hand Landmarker，21 个 3D 关键点）
        → 手势分类（捏合、张开、握拳、V 字、滑动）
        → 状态机/滤波器（滞回、指数平滑、去抖、激活阈值）
        → 映射（屏幕绝对坐标 或 相对位移）
        → 鼠标/键盘注入（SendInput / pyautogui / AutoHotkey / Windows-MCP）
```

### 2.2 关键工程点

- **绝对坐标 vs 相对位移**：绝对映射（手掌中心 → 屏幕归一化坐标）直观但抖；相对映射（每帧位移 × 灵敏度）更接近鼠标、更稳，适合 30–60 fps 的摄像头采样。
- **点击判定**：拇指-食指捏合距离阈值 + 滞回（按下/释放阈值不同）+ 冷却时间；拖拽 = 捏合保持 + 移动；滚轮 = 手掌上下滑动或两指上下。
- **防误触**：先要"激活手势"（张开手掌 1 秒）、加死区、平滑滤波；手离开画面时释放所有按键。
- **性能**：MediaPipe Hands 的设计目标就是端上实时；PC（CPU 或 GPU）上 30–60 fps 可行，分辨率、模型复杂度、是否用 Tasks Hand Landmarker 决定 CPU 占用 [B]/[C]。
- **隐私/光照/遮挡**：摄像头常开、背光/夜间/背景手干扰；作为"主鼠标"体验有限，适合演示、辅助或特定场景。

### 2.3 参考项目

- [google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe) —— 手部关键点/手势识别的事实标准框架 [B]
- [opencv/opencv](https://github.com/opencv/opencv) —— 采集、图像预处理、光流/肤色等传统后备方案 [B]
- [asweigart/pyautogui](https://github.com/asweigart/pyautogui) —— Python 快速包装鼠标/键盘（Windows 底层用 `user32` 输入 API；没有直接 ctypes `SendInput` 可控）[B]
- [Viral-Doshi/Gesture-Controlled-Virtual-Mouse](https://github.com/Viral-Doshi/Gesture-Controlled-Virtual-Mouse) —— MediaPipe + OpenCV 手势虚拟鼠标（约 890 stars）[B]
- [small-cactus/handTrack](https://github.com/small-cactus/handTrack) —— OpenCV + MediaPipe + PyAutoGUI，捏合点击 [B]

---

## 3. 方案二：触摸板 / 触屏 / 鼠标手势（Windows Precision Touchpad）

### 3.1 硬件与系统分层

- **Precision Touchpad（PTP）**：触摸板硬件按微软 HID PTP 规范报告触点；系统内置驱动处理 2 指滚动/缩放/右键、3 指/4 指系统手势；普通应用不接触原始触点。
- **Win11 新 API（重要）** [A]：
  - `TouchpadGesturesController`（`Windows.UI.Input`，Win11，UniversalApiContract v19）：**前台进程**可注册 3/4/5 指的全局手势（Manipulations 与 Actions）并接管系统默认行为；**后台进程注册的控制器会被忽略**；系统先问前台进程，没有可用控制器才走系统默认处理。需消息泵线程。
  - `PhysicalGestureRecognizer`：以"设备相对单位"识别触摸板指针手势（平移/旋转/缩放/多指平移）。
  - `InjectTouchpadAction`（Win11，`CreateSyntheticPointerDevice2` + `SDCO_TOUCHPAD_GESTURE_ONLY`）：可注入 3/4/5 指 tap/press/release 和惯性停止/结束等全局触摸板动作。
- **触摸注入**：
  - `InitializeTouchInjection` / `InjectTouchInput`（Win32，触摸屏语义）[B]
  - WinRT `InputInjector`（鼠标/键盘/触摸/笔/游戏手柄/快捷键；**需要 `inputInjectionBrokered` 受限能力，MSIX 清单声明**）[A]
  - `SendInput` / `SetCursorPos`（鼠标语义；见方案四）
- **第三方软件**：GestureSign 等 Windows 手势工具用触摸板原始输入/驱动做全局手势映射 [B]（[官网](https://zh.gesturesign.win/)、[Microsoft Store](https://apps.microsoft.com/detail/9n45wqvk2qqw?hl=zh-CN)）。

### 3.2 与 WatchAgent 的关系

- 这条路控制的是"**PC 本机触摸板**"，不是手表；适合做"PC 端本机手势 → 快捷指令"的补充（例如三指上滑 = Win+Tab）。
- 如果想让"手表的手势"走触摸板路径，需要用合成触摸板设备（Win11 `CreateSyntheticPointerDevice2` + `InjectTouchpadAction`）注入触摸板手势——能触发系统手势/注册了 `TouchpadGesturesController` 的应用，但**不是光标相对移动的主流实现**（光标移动仍以 `SendInput` 相对位移最简单）。
- 限制：后台应用无法注册全局触摸板手势（官方文档明说）；2 指手势归系统；需要 Win11；触摸板硬件必须存在（`IsSupported` 判断）。

参考文档：[TouchpadGesturesController](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/touchpadgesturescontroller)、[InjectTouchpadAction](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/injecttouchpadaction)、[PhysicalGestureRecognizer](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/physicalgesturerecognizer)、[InputInjector](https://learn.microsoft.com/en-us/uwp/api/windows.ui.input.preview.injection.inputinjector)（以上均已抓正文 [A]）。

---

## 4. 方案三：可穿戴设备 / 手机 / 手表作为遥控器

### 4.1 手表能采集哪些手势（Wear OS 7 / Galaxy Watch 7）

| 手势 | 采集方式 | 前台/后台 | 说明与限制 | 证据 |
|---|---|---|---|---|
| 表冠旋转 / 旋转表圈 / 触摸表圈 | RotaryInput：`Modifier.onRotaryScrollEvent`（Compose，需 focusable）；Wear Compose 的 `ScalingLazyColumn`/`TransformingLazyColumn` 自动接；View 体系为 `onGenericMotionEvent`(AXIS_SCROLL) | **仅前台、有焦点组件** | 官方只把旋转事件派发给当前焦点组件；系统同时用它做滚动/缩放，App 抢事件容易和系统手势冲突；后台无公开 API | [B]（[旋转输入文档](https://developer.android.com/training/wearables/compose/rotary-input)、[onRotaryScrollEvent](https://developer.android.com/reference/kotlin/androidx/compose/ui/input/rotary/onRotaryScrollEvent.modifier)） |
| 屏幕滑动 / 点按 / 长按 / 双击 | Compose `pointerInput` + `detectDragGestures` / `detectTapGestures` / `combinedClickable` | 仅前台 | 现有 WatchAgent 已有"按住说话 + 滑动取消"逻辑，遥控页必须独立页面避免冲突 | [B]/本地代码 |
| 侧键（上/下/电源） | `onKeyDown`，`KEYCODE_STEM_1/2/3` | 仅前台 | 电源键双击/长按常被系统占用（唤醒、SOS、快捷卡）；能拿到的事件以实测为准 | [B]（[实体按钮文档](https://developer.android.com/training/wearables/user-input/physical-buttons)） |
| 抬腕（wrist raise） | 无第三方"抬腕事件"API；可用动态注册 `ACTION_SCREEN_ON` 广播 + 加速度计自检 | 屏幕亮时/前台 FGS | 系统"抬腕亮屏"不给 App 事件；加速度计常开耗电大；`ACTION_SCREEN_ON` 是动态广播（Android 8+ 静态注册收不到） | [B]/[C] |
| 敲击 / 双击手腕 / 翻转 | 加速度计/陀螺仪自研阈值检测（或轻量 ML） | 前台；后台需 FGS 且受限 | Android 9+ 后台 App 收不到连续传感器事件（见下）；误报、耗电是主要成本 | [B]/[C] |
| 双击捏合 / 转腕（One-handed gestures） | Wear OS 7 Gesture framework + Compose `Modifier.oneHandedGesture`（`androidx.wear.compose.material3.onehandedgesture`，1.7.0-beta01+） | 系统级 | **目前仅 Pixel Watch 3 及更新设备可用**（Primary=double-pinch，Dismiss=wrist turn）；框架对 OEM 开放，**三星是否采用待确认** | [A]（[Google 博客 2026-08-12](https://android-developers.googleblog.com/2026/08/one-handed-gestures-wear-os.html)） |
| 心率等健康传感器 | Health Services（`ExerciseClient` 等） | 按 API | 与"手势"无关；自定义持续传感器采样在 Wear OS 上应优先 Health Services | [B] |

> **版本口径冲突（待确认）**：本地 README 实测手表 `Android 16 / SDK 36`；但 Google 文档把 Wear OS 7 对应 **API 37**（[one-handed gestures 文档](https://developer.android.com/training/wearables/compose/one-handed-gestures) 搜索摘要）。本笔记按"实测 Android 16 / SDK 36"处理，不假设 Wear OS 7 新 API 在本机可用；先跑 §11 第 1 条复核。

**Android 传感器/后台的硬限制（会影响"后台手势"）**

- Android 9（API 28）起，**后台应用不再接收连续传感器事件**（加速度计/陀螺仪等）[B]（[Android 9 行为变更](https://developer.android.com/about/versions/pie/android-9.0-changes-all)；[CodePath 说明](https://guides.codepath.org/android/Listening-to-Sensors-using-SensorManager)）。前台服务是否能穿透要看各版本/Wear OS 策略，**需实测**。
- Android 12+：>200 Hz 采样需要 `HIGH_SAMPLING_RATE_SENSORS` 权限 [B]（[权限文档](https://developer.android.com/reference/android/Manifest.permission#HIGH_SAMPLING_RATE_SENSORS)）。
- Android 14+：前台服务必须声明类型 + 对应权限；`connectedDevice` 适合 BLE/Wi-Fi 长连接；`specialUse` 需要 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；Android 15+ 对 `dataSync`/`mediaProcessing` 等类型有 6 h/24 h 时限 [B]（[FGS 类型](https://developer.android.com/develop/background-work/services/fgs/service-types)）。WatchAgent 现在用的 `specialUse` FGS（`AgentConnectionService`）可继续用。
- 系统级"单手手势"（double-pinch/wrist turn）是 Wear OS 7 能力，但**不是任意自定义手势**，且当前仅 Pixel Watch 3+ [A]。
- 想在手表本地跑手势模型：SM-L310 只有 **32 位 armeabi-v7a** 用户空间（README 实测），带 native 库的模型/推理引擎必须带 armv7 版本，注意内存/电量 [B]。

### 4.2 传输层（手表 → PC）

| 传输 | 做法 | 优点 | 限制 | 证据 |
|---|---|---|---|---|
| Wi-Fi / WebSocket | 手表 OkHttp WS 直连 PC 网关（WatchAgent 现有 `/ws/agent`）；局域网内 1–20 ms RTT | 复用现有协议/连接/鉴权改造空间大；可双向回执 | 需同一局域网/可达路由；手表 Wi-Fi 与手机蓝牙共存时耗电；公网需 TLS | [B]/本地 |
| BLE GATT（自定义） | 手表做 GATT server（`BluetoothGattServer`），PC 用 WinRT GATT 或 Python `bleak` 做 central 订阅 | 低功耗、延迟低（10–40 ms 估算 [C]）、不经路由器 | PC 需 BLE 适配器；配对/重连/后台保活要自己处理；两端协议自研 | [B]/[C] |
| BLE HID（HOGP） | 手表作为 HID 外设（鼠标/键盘）被 PC 配对 | 系统原生输入，免 PC 软件；可进 UAC 安全桌面 | Android 原生支持不确定（`BluetoothHidDevice` 是 HID Device profile，多为经典蓝牙；BLE 需 GATT 自实现）；需实测 | [B]/[C] |
| 手机中继 | 手表 → 手机（Wear Data Layer / 伴侣 App）→ PC | 手表省电（BLE 到手机）；手机可做鉴权/公网 | 多一个 App、多一跳延迟；一加 Ace 2V 需装伴侣 App | [B]/[C] |
| 专用硬件桥 | 手表 → BLE/Wi-Fi → ESP32 → BLE HID/USB HID → PC | 免 PC 软件、可进安全桌面、协议成熟（ESP-IDF 示例） | 多硬件（￥20–50）、配对/供电/固件维护 | [B] |

**BLE HID 标准要点** [B]/[C]：

- HOGP（HID over GATT）：HID Service（UUID 0x1812）+ Report/Report Map/Protocol Mode 等特征；主机按 Report Descriptor 解析鼠标/键盘报告。规范由 Bluetooth SIG 维护。
- Windows 10/11 自带 HID over GATT 传输（微软文档 `HID Transport Overview` 列出 HOGP；`hidovergatt.dll`）[B]（[HID transports](https://learn.microsoft.com/en-us/windows-hardware/drivers/hid/hid-transports)、[Windows 11 Bluetooth 支持](https://learn.microsoft.com/en-us/windows-hardware/drivers/bluetooth/general-bluetooth-support-in-windows)）。
- BLE HID 配对常用 Just Works（无 MITM）；对 PC 来说它等于真实键鼠，**安全级别高但不做应用层鉴权**——谁能连上谁就能控制，需做好配对管理。
- 社区参考：[muzhou07/mibackscreenmouse](https://github.com/muzhou07/mibackscreenmouse) 用 `BluetoothHidDevice` 做"BLE HID 鼠标（HOGP 外设）"（5 字节报告）；其注释称 BLE HOGP，但与 AOSP 经典 HID 的常见说法冲突，**以实测为准**。

### 4.3 对比

| 路线 | 额外硬件 | PC 端软件 | 能进 UAC 安全桌面 | 延迟（量级） | 省电 | 对 WatchAgent 改动 |
|---|---|---|---|---|---|---|
| Wi-Fi WS + SendInput | 无 | 需要（网关/执行器） | 否（需管理员/UIAccess 也只能部分） | 30–100 ms [C] | 前台使用中耗电 | 小（新增页面+消息+执行模块） |
| BLE GATT + SendInput | 无（PC 需 BLE） | 需要 | 否 | 10–40 ms [C] | 中 | 中（新 GATT 协议/配对） |
| BLE HID 直连 | 无（PC 需 BLE） | **不需要** | **是** | 10–40 ms [C] | 需实测 | 大（AIDL/BluetoothHidDevice 或 GATT HOGP 自实现） |
| ESP32 HID 桥 | ￥20–50 | 不需要 | **是** | 10–40 ms [C] | 中 | 中（手表→桥协议） |
| 手机中继 | 无 | 手机伴侣 + PC | 否 | +一跳 [C] | 好（手表 BLE） | 大（新 App） |
| 摄像头视觉（方案一） | 摄像头（PC 自带） | 需要 | 否 | 30–150 ms [C] | 不涉及手表 | 中（PC 独立模块） |

---

## 5. 方案四：纯软件输入注入（Windows）

### 5.1 API 矩阵

| API / 机制 | 能做什么 | 权限/限制 | 适用 | 证据 |
|---|---|---|---|---|
| `SendInput`（`user32`） | 合成鼠标移动/按键/滚轮、键盘按键（`INPUT` 结构） | **受 UIPI**：只能注入到**同级或更低完整性**进程；被阻塞时返回 0 且 `GetLastError` 不提示；不重置键盘状态；事件串行插入 | **首选**：鼠标/键盘流、快捷指令 | [A]（[文档](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-sendinput)） |
| `mouse_event` / `keybd_event` | 旧 API，合成鼠标/键盘 | 微软文档明确 `mouse_event` 已被 `SendInput` 取代 | 不推荐新代码 | [B]（[mouse_event](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-mouse_event)） |
| `SetCursorPos` / `GetCursorPos` | 绝对坐标定位光标 | 仅光标位置，不产生按键；多显示器/DPI 需换算；同会话 | 校准/初始定位/绝对映射 | [B]（[SetCursorPos](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setcursorpos)） |
| 低级钩子 `SetWindowsHookEx(WH_KEYBOARD_LL/WH_MOUSE_LL)` | 监听/拦截/重映射全局键鼠 | 需要消息循环；目标完整性限制/安全软件/反作弊可能干预；注意防注入回环（`dwExtraInfo` 标记） | 热键、重映射、辅助触发 | [B]（[PowerToys 开发者文档](https://microsoft.github.io/PowerToys/modules/keyboardmanager/keyboardeventhandlers/)） |
| UI Automation（UIA） | 读控件树、Invoke/ValuePattern/TextPattern、窗口操作 | 不移动鼠标；受 UIPI 限制（低权限看不到高权限窗口）；自绘/游戏/远程桌面不可靠 | 结构化应用控制、粗粒度快捷指令 | [B]（[UIA 概览](https://learn.microsoft.com/en-us/windows/win32/winauto/entry-uiauto-win32)） |
| WinRT `InputInjector`（`Windows.UI.Input.Preview.Injection`） | 注入鼠标/键盘/触摸/笔/游戏手柄/快捷键 | **需要 `inputInjectionBrokered` 受限能力**（MSIX 清单）；Win10 14393+ | 远程桌面/模拟器/串流场景的受限官方路径 | [A]（[文档](https://learn.microsoft.com/en-us/uwp/api/windows.ui.input.preview.injection.inputinjector)） |
| `InitializeTouchInjection` / `InjectTouchInput` | 触摸屏触摸注入 | 用户态；需要触摸屏能力/进程会话；不是鼠标 | 触摸类交互 | [B] |
| `TouchpadGesturesController` / `InjectTouchpadAction` | 3–5 指触摸板全局手势/注入 | Win11；控制器需前台窗口；需 PTP 硬件 | 本机触摸板手势扩展 | [A] |
| Windows App SDK / WinUI 3 | 本身**没有**全局输入注入 API | — | 只用于开发 app | [C] |
| 写内核 HID 驱动（虚拟 HID） | 让系统以为是真实 HID 设备 | 需要驱动签名（Win10 1607+ 强制；测试签名需关 Secure Boot）；成本高 | 不建议个人项目走 | [B]（[内核签名策略](https://learn.microsoft.com/en-us/windows-hardware/drivers/install/kernel-mode-code-signing-policy--windows-vista-and-later-)） |

### 5.2 现成工具的做法

| 工具 | 做法 | 对我们 | 证据 |
|---|---|---|---|
| **AutoHotkey** | Windows 脚本语言；热键/热字符串 + `SendInput`/`SendPlay`/`SendEvent`/`SendRaw` 发送模式；也可轮询/文件触发 | 把"快捷指令"外包给 AHK 脚本（PC 网关调用 `AutoHotkey.exe script.ahk` 或常驻脚本），开发快；但常驻进程 + 钩子权限/被杀软误报需实测 | [B]（[项目](https://github.com/AutoHotkey/AutoHotkey)、[官网](https://www.autohotkey.com/)） |
| **PowerToys** | Keyboard Manager：低级键盘钩子拦截 + 注入 + `KEYBOARDMANAGER_INJECTED_FLAG`（`dwExtraInfo`）防循环；Mouse Without Borders 做多机键鼠共享 | 可参考"钩子 + 注入防回环"的实现；不适合做手表手势 | [B]（[项目](https://github.com/microsoft/PowerToys)、[文档](https://microsoft.github.io/PowerToys/modules/keyboardmanager/keyboardeventhandlers/)） |
| **Logitech Options+** | 闭源；基于 Logitech HID++ 私有协议的按键/手势映射（如"按住手势键 + 移动"）；只在其生态内生效 | 无法作为开放 API 复用；仅说明"厂商手势"通常走私有 HID 协议 [C] | [C] |
| **BetterTouchTool** | **macOS 专属**（触摸板/鼠标/键盘手势、窗口管理） | Windows 无对应版本；用户提到它时需纠正，Windows 上对应 GestureSign / AHK / Win11 触摸板 API | [B]（[官网](https://folivora.ai/)） |
| **KDE Connect** | 手机/设备 ↔ PC：远程输入（触控板/键盘）、演示遥控、剪贴板、文件传输；经 TLS/TCP 1716 | 现成的"手机遥控 PC"参考，但不支持手表表冠、不针对 WatchAgent | [B]（[KDE Connect](https://github.com/KDE/kdeconnect-kde)、[Android](https://github.com/KDE/kdeconnect-android)） |
| **Deskflow / Barrier** | 软件 KVM：边缘切换 + 局域网传键鼠事件 + 目标机注入（相对位移模型） | 参考"相对位移 + 跨机注入"的工程实现；不是手势识别 | [B]（[Deskflow](https://github.com/deskflow/deskflow)、[Barrier](https://github.com/debauchee/barrier)） |
| **Windows-MCP** | 面向 AI 的 Windows 桌面 MCP 服务器（UIA + 输入模拟 + 截图等；约 13.2k stars，仍在活跃维护） | PC 端已有门禁（`tools/mcp-gate.mjs` + Windows-MCP）可做低代码原型；高频鼠标流不建议走 MCP/JSON-RPC | [B]（[项目](https://github.com/CursorTouch/Windows-MCP)） |
| **pyautogui** | Python 封装；Windows 底层用 `user32` 旧输入 API | 5 分钟 PoC 可以；正式版建议 ctypes 直调 `SendInput` | [B] |

### 5.3 权限与安全边界（Windows）

1. **UIPI**：本进程完整性级别（IL）决定能注入到哪。普通（Medium）进程的 `SendInput` 无法作用于高完整性（High/管理员）窗口，`SendInput` 返回 0 且不报 UIPI 原因 [A]。→ 以管理员启动执行端（High）可覆盖 High/Medium/Sytem?（System 仍不行），但每次 UAC 确认麻烦；UIAccess 签名程序可绕过（需要代码签名 + 安装到受信位置 + 清单 `uiAccess="true"`）[B]。
2. **UAC 安全桌面 / 锁屏**：普通 `SendInput` 不能操作安全桌面（提权确认、Ctrl+Alt+Del 界面）；只有硬件 HID（真实键鼠）或受信任的 UIAccess/系统组件可以 [B]/[C]。
3. **Session 0 隔离**：Windows 服务不能与桌面交互；执行器必须是**当前用户的交互会话进程**（桌面启动、计划任务"仅在用户登录时运行"、或用户态守护）[B]（[Interactive Services](https://learn.microsoft.com/en-us/windows/win32/services/interactive-services)）。
4. **钩子**：低级钩子在会话内全局有效，但会被安全软件/反作弊/EDR 监控；注入循环要用 `dwExtraInfo` 打标记过滤（PowerToys 做法）[B]。
5. **UI Automation**：跨完整性级别不可访问（UIPI 同样适用）；需要目标暴露 UIA 提供者；对 Chromium/Electron、自绘控件、游戏支持不一 [B]。
6. **驱动签名**：不要自己写虚拟 HID 驱动——Win10 1607+ 强制内核签名，Secure Boot 下不能启用测试签名 [B]；需要"虚拟设备"时用标准 HID 硬件（BLE/USB）或已签名组件。
7. **受限能力**：WinRT `InputInjector` 需要 `inputInjectionBrokered`，个人未签名 MSIX 无法声明（需受限能力审批/侧载策略）[A]。
8. **多显示器/DPI**：`SendInput` 绝对坐标是 0..65535 归一化到主屏或虚拟桌面（取决于 `MOUSEEVENTF_ABSOLUTE` + `MOUSEEVENTF_VIRTUALDESK`），Per-Monitor DPI 要处理；相对移动（`MOUSEEVENTF_MOVE`）不受 DPI 影响、更合适 [C]。
9. **游戏/反作弊/受保护进程**：合成输入可能被反作弊识别或 BlockInput 屏蔽；需实测 [C]。

---

## 6. 方案五：硬件 / HID 路线

### 6.1 常见形态

| 形态 | 拓扑 | 说明 | 证据 |
|---|---|---|---|
| USB HID 微控制器 | 手表 → (BLE/Wi-Fi) → 板子 → USB HID → PC | Arduino/ESP32-S3/Raspberry Pi Pico 的 USB HID；或树莓派 Zero USB gadget（`libcomposite`/`hidg`）；系统视为真键鼠，免驱 | [B] |
| ESP32 蓝牙 HID 桥 | 手表 → (Wi-Fi/BLE GATT) → ESP32 → BLE HID（或 Classic HID）→ PC | ESP-IDF `esp_hidd` API + `ble_hid_device_demo` 示例（支持多款 ESP32 目标）；也可 USB HID | [B]（[esp_hidd](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-reference/bluetooth/esp_hidd.html)、[示例](https://github.com/espressif/esp-idf/blob/master/examples/bluetooth/bluedroid/ble/ble_hid_device_demo/README.md)） |
| 手表直接当 BLE HID 外设 | 手表 → BLE HID → PC | Android 官方 `BluetoothHidDevice`（API 28+）注册 HID Device；或 kshoji 的 GATT HOGP 库自实现（API 21+，需 BLE Peripheral） | [B]（[BluetoothHidDevice](https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice)、[kshoji 库](https://github.com/kshoji/BLE-HID-Peripheral-for-Android)） |
| 现成蓝牙键鼠/映射器 | 现成设备 + 手机 App | 例如把手机变成蓝牙键盘的 App；不支持表冠 | [B] |

### 6.2 关键事实

- **独立于 UIPI**：HID 设备走系统输入栈，等价真实键鼠，可以点 UAC 安全桌面、锁屏输入（如蓝牙键盘）；这是"绕过软件限制"最彻底的方式。
- **代价**：必须配对；连接/省电/断线重连；BLE HID 需要 HID Report Descriptor 正确性调通；多一个硬件（ESP32 方案）；手表直接 HID 在 Wear OS 上的 API 可用性未知。
- **Android 官方 `BluetoothHidDevice`** [B]/[C]：API 28+；`BluetoothAdapter.getProfileProxy(..., BluetoothProfile.HID_DEVICE)` → `BluetoothHidDevice.registerApp(sdpSettings, ...)` → `sendReport()`。社区资料多认为它是经典蓝牙 HID profile（BR/EDR）；BLE HOGP 外设通常要 `BluetoothGattServer` 自实现（kshoji 库就是 GATT 实现）。**Galaxy Watch 7 是否暴露 HID_DEVICE profile、是否允许后台保持，需要在手表上实测**（见 §11）。
- **ESP32 方案的优势**：不依赖手表系统的 HID 支持；手表只需发 BLE GATT/Wi-Fi 消息；桥接板做 HID 枚举对 PC 完全透明。缺点是多硬件、需供电、需调试。
- **树莓派 USB gadget**：Zero/4 用 USB 线接 PC，内核 `gadget`/`hidg` 模拟 HID，Wi-Fi 接到手表；适合"体验验证"但体积/供电更麻烦 [C]。

---

## 7. "只能走官方吗"——逐环节拆解

**一句话：不是。** 官方 API 只在"设备集成/安全边界"处不可绕：系统输入事件（表冠、触摸）、管理员/UAC 安全桌面、受限能力与驱动签名。其余（传输、PC 执行、协议）都能用开源/自研替代。逐环节如下：

| 环节 | 官方做法 | 能否绕开 / 替代 | 代价 / 限制 | 证据 |
|---|---|---|---|---|
| 手表表冠/触摸/侧键采集 | Wear OS RotaryInput / Compose 手势 / KeyEvent | **基本不能绕**（没有合法的第三方后台钩子）；只能"前台遥控界面"采集 | 必须 App 前台 + 组件有焦点；用户需要打开遥控页 | [A]/[B] |
| 手表后台抬腕/敲击 | 无官方事件；Wear OS 7 one-handed gesture（仅 Pixel Watch 3+，系统级固定手势） | 自研 IMU 检测（阈值/ML） | Android 9+ 后台传感器限制；FGS + 耗电 + 误报；只能做 1–2 种固定手势，不如表冠精确 | [A]/[B]/[C] |
| 手表→PC 传输 | 无唯一官方通道 | Wi-Fi WS / BLE GATT / 手机中继 / BLE HID | 自选；需自建鉴权、重连、延迟测量 | [B] |
| PC 输入执行（普通应用） | `SendInput`（官方 Win32，无需驱动/签名/管理员） | 可换成 pyautogui/AHK/UIA/Windows-MCP；`InputInjector` 仅受限能力 | 同级进程即可；比自定义驱动简单太多 | [A] |
| PC 输入执行（高权限窗口） | 以管理员运行或 UIAccess 签名应用 | 管理员启动执行端；UIAccess（需签名+受信位置）；计划任务最高权限 | UAC 提示；分发/签名成本；仅硬件 HID 能进安全桌面 | [A]/[B] |
| PC 输入执行（UAC 安全桌面/锁屏） | 无普通 API；需要真实 HID 或系统组件 | **BLE/USB HID 硬件** | 多硬件；配对；不能做"只在远程"的要求（真实键鼠的副作用） | [B]/[C] |
| 触摸/触摸板注入 | `InjectTouchInput`；Win11 `InjectTouchpadAction`+合成指针设备；WinRT `InputInjector` | 鼠标可以用 `SendInput` 完全替代；触摸板手势用 Win11 新 API，或软件直接映射快捷键 | `InputInjector` 要受限能力；`TouchpadGesturesController` 只前台 | [A] |
| 虚拟 HID 驱动 | 标准 HID 类驱动（硬件） | 不要写驱动；用硬件 HID | 自签驱动在 Win10 1607+ 很难；Secure Boot 关闭测试签名不可取 | [B] |
| 键鼠共享/多机 | 系统设置"就近共享"等（不含输入） | Deskflow/Barrier/KDE Connect | 开源，但都不是"手表手势" | [B] |
| 手机/手表当遥控 | 无系统级"手机控 PC"官方协议 | KDE Connect、自研 WS/BLE、厂商 App | 需两端安装；功能自定 | [B] |

**结论**：WatchAgent 的"官方依赖"只在手表端输入事件与个别 Windows 边界上；如果目标是"手势控制 PC（光标、点击、滚轮、切窗、快捷指令）"且接受"先打开手表遥控页"，路线 A 的官方依赖仅为 Wear OS 的 Compose 输入 API + Win32 `SendInput`，两者都是无签名、无驱动的普通开发接口。要把"随时可用 / 能点 UAC"做到极致，才需要升级到 B（HID 硬件/ESP32 桥）。

---

## 8. 开源项目 / 资源清单（含证据级别）

> 说明：链接均已访问/搜索可见；`[A]` = 我抓取了项目页/文档正文，`[B]` = 搜索结果/仓库简介/官方文档链接可见，未逐篇抓正文。

| # | 项目 / 资源 | 一句话说明 | 证据 |
|---|---|---|---|
| 1 | [google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe) | Google 手部关键点/手势识别框架，视觉手势方案的基础 | [B] |
| 2 | [opencv/opencv](https://github.com/opencv/opencv) | 摄像头采集、图像处理与轨迹算法的通用库 | [B] |
| 3 | [asweigart/pyautogui](https://github.com/asweigart/pyautogui) | Python 控制鼠标键盘，做视觉手势 PoC 最省事 | [B] |
| 4 | [CursorTouch/Windows-MCP](https://github.com/CursorTouch/Windows-MCP) | 面向 AI 的 Windows 桌面操控 MCP 服务器（UIA + 输入模拟等；约 13.2k star） | [A]（项目页） |
| 5 | [AutoHotkey/AutoHotkey](https://github.com/AutoHotkey/AutoHotkey) | Windows 自动化脚本语言，热键 + SendInput/SendPlay，可承载"快捷指令" | [B] |
| 6 | [microsoft/PowerToys](https://github.com/microsoft/PowerToys) | Keyboard Manager（低级钩子+注入）与 Mouse Without Borders，实现可参考 | [B] |
| 7 | [deskflow/deskflow](https://github.com/deskflow/deskflow) | 开源软件 KVM：键鼠共享、跨机注入 | [B] |
| 8 | [debauchee/barrier](https://github.com/debauchee/barrier) | 经典开源 KVM（Synergy 分支），键鼠共享参考 | [B] |
| 9 | [KDE/kdeconnect-kde](https://github.com/KDE/kdeconnect-kde) | 手机/PC 互联；手机变触控板/演示遥控/剪贴板 | [B] |
| 10 | [KDE/kdeconnect-android](https://github.com/KDE/kdeconnect-android) | KDE Connect 的 Android 端（可借鉴协议/配对模型） | [B] |
| 11 | [espressif/esp-idf BLE HID 示例](https://github.com/espressif/esp-idf/blob/master/examples/bluetooth/bluedroid/ble/ble_hid_device_demo/README.md) | ESP32 作为 BLE HID 鼠标/键盘的官方示例；[esp_hidd API](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-reference/bluetooth/esp_hidd.html) | [B] |
| 12 | [kshoji/BLE-HID-Peripheral-for-Android](https://github.com/kshoji/BLE-HID-Peripheral-for-Android) | 用 Android GATT Server 实现 BLE HOGP 外设（鼠标/键盘/手柄），API 21+ 需 BLE Peripheral | [A]（README） |
| 13 | [muzhou07/mibackscreenmouse](https://github.com/muzhou07/mibackscreenmouse) | 社区项目：手机 `BluetoothHidDevice` 做"BLE HID 鼠标"（注释称 HOGP；需核实） | [B] |
| 14 | [Viral-Doshi/Gesture-Controlled-Virtual-Mouse](https://github.com/Viral-Doshi/Gesture-Controlled-Virtual-Mouse) | MediaPipe + OpenCV + PyAutoGUI 手势虚拟鼠标（约 890 star） | [B] |
| 15 | [small-cactus/handTrack](https://github.com/small-cactus/handTrack) | OpenCV + MediaPipe + PyAutoGUI 捏合点击手势鼠标 | [B] |
| 16 | [GestureSign 官网](https://zh.gesturesign.win/) / [Store 页](https://apps.microsoft.com/detail/9n45wqvk2qqw?hl=zh-CN) | Windows 全局触屏/触摸板/鼠标手势工具（现成产品做法参考） | [B] |
| 17 | [android/snippets Rotary.kt](https://github.com/android/snippets/blob/6a67b0f48b00e967d9a1ed02a6f952417da36f9e/wear/src/main/java/com/example/wear/snippets/m3/rotary/Rotary.kt) | Wear Compose 旋转输入的官方示例代码 | [B] |

**官方文档 / 资料**（见 §13 完整链接；其中已抓正文核实的）：微软 SendInput、TouchpadGesturesController、InjectTouchpadAction、PhysicalGestureRecognizer、InputInjector；Google 的 Wear OS 单手手势博客、kshoji README。

---

## 9. 结合 WatchAgent 的落地方案

### 9.1 现状盘点（只读自本地文档/源码）

| 事实 | 出处 | 证据 |
|---|---|---|
| 手表：SM-L310，**Android 16 / SDK 36**，仅 32 位用户空间 `armeabi-v7a`，无线 ADB | `Galaxy-Watch-App/README.md`、`docs/01-galaxy-watch-7-adb.md` | [B]（本地实测记录） |
| 手表 App：`com.scarlet.watchagent`（Kotlin 2.0 + Wear Compose 1.4）；`AgentClient`（OkHttp WebSocket）；`AgentConnectionService` specialUse FGS 保活；控制面 `/ws/agent`，协议 v1（`hello` / `snapshot` / `session.prompt` / `approval.respond` / `history.request` / `ping`） | README、`docs/18`、`tools/mock-gateway/server.py` | [B]（本地） |
| 语音面：`/ws/voice`（PCM16 16k 二进制 + JSON 控制帧） | `server.py` 头部注释 | [B]（本地） |
| 网关：`tools/mock-gateway/server.py`，默认 `127.0.0.1:8765`，`--host 0.0.0.0` 才允许手表直连；协议头 `hello` 未见 token 字段 | `server.py`（L894 等） | [B]（本地） |
| 远端语音网关已迁至 `10.13.24.1:8766`（PCSERVER）；本机保留 DSH 中继/SSE | `docs/39`、`docs/44`、README | [B]（本地） |
| 既有耗电基线：仅 FGS 待机 10 分钟 0.852 mAh（≈5.06 mA，417 mAh 约 1.2%/h）；KWS 常开 5 分钟 2.556 mAh（≈30.7 mA，约 13.6 h） | README（第 16、34 轮） | [B]（本地实测） |
| 本机 PC：Windows NT 10.0.26100（Windows 11 24H2）；工作区已有 `tools/mcp-gate.mjs` 门禁 + Windows-MCP | 本机命令 / `AGENTS.md` | [B] |

### 9.2 路线 A（首选）：手表前台遥控模式 → 现有 WS 网关 → PC `SendInput`

**手表端（WatchAgent）改动**

1. 新增 **遥控页**（如 `RemoteControlScreen.kt`，Compose）：
   - 表冠：`Modifier.onRotaryScrollEvent { ev -> accumulate(ev.verticalScrollPixels); true }`；需要 `focusRequester.requestFocus()` + `focusable()`；累积到阈值（如 8–16 px）生成一次 `move dx` 或 `scroll`。如果用 `ScalingLazyColumn` 会与系统滚动冲突，遥控页应自管旋转事件。
   - 触摸：`pointerInput` + `detectDragGestures` 把相对位移映射为鼠标 `dx/dy`；`detectTapGestures` 单击=左键、双击=右键（或长按=右键）；双指拖动=滚轮（用 `awaitEachGesture` 自己做，避免与表冠冲突）。
   - 侧键：`onKeyDown` 捕获 `KEYCODE_STEM_1/2/3`（实际能拿到哪些键要实测；电源双击可能被系统占用）。
   - 可选：前台用 `SensorManager` 加速度计做"翻转静音/双击切换点击模式"，阈值+去抖；不建议后台常开。
   - 屏幕常亮可选（`FLAG_KEEP_SCREEN_ON`）——这是耗电大头，建议超时自动退出（如 60 s 无操作）。
2. 在 `AgentClient` 增加发送方法：`{"v":1,"type":"input.batch","payload":{"seq":N,"events":[{"k":"move","dx":12,"dy":-3},{"k":"button","b":"left","down":true},{"k":"scroll","dy":120},{"k":"shortcut","id":"win+d"}]}}`（或拆成 `input.move` / `input.button` / `input.scroll` / `input.shortcut`）。
   - 位移按 16–30 ms 合并批量发送（约 30–60 包/秒），别逐像素发；到表端 `moving` 停止时发送一次终态；丢包可容忍（移动是相对量，少量丢包无碍；按键按下/抬起要可靠，建议带 `seq` + 确认/超时重发抬起事件，防"按键卡住"）。
3. 协议隔离：复用 `/ws/agent` 最省事；也可新开 `/ws/input`，但需要复用鉴权与心跳。

**PC 端（被控 PC 上）改动**

1. 新增执行模块（例如 `tools/mock-gateway/input_actions.py`，或独立 `watchagent-input-agent.py`）：
   - ctypes 调 `SendInput`：`INPUT_MOUSE` 用 `MOUSEEVENTF_MOVE`（相对）、`LEFTDOWN/LEFTUP`、`RIGHTDOWN/RIGHTUP`、`WHEEL`（±120/格）、`HWHEEL`（横向滚动）、`MOUSEEVENTF_ABSOLUTE`（需要时）；`INPUT_KEYBOARD` 用虚拟键或扫描码。
   - 所有注入的 `dwExtraInfo` 设置固定标记（如 `0x57415443`），供可能的低级钩子过滤回环（PowerToys 同样做法）。
   - 快捷键**白名单**：`Win+D`（显示桌面）、`Win+Tab`（任务视图）、`Alt+Tab`、`Win+E`、`Win+Shift+S`（截图，若系统允许）；禁止 `Win+L`（锁屏）、`Ctrl+Alt+Del`（本来也注入不了）等。快捷键用 `SendInput` 的按键序列（`VK_LWIN` down → `D` down → `D` up → `VK_LWIN` up）。
   - 鼠标移动：相对位移，一次最多 ±200（限速），失焦/断连自动释放所有按键。
   - **执行位置**：必须是"被控 PC"的当前用户交互会话。当前 `--host 0.0.0.0` 网关若跑在 `10.13.24.1`，执行的是那台 PCSERVER，不是本机；要么在被控 PC 上直接跑网关/执行端，要么让远端网关把 `input.*` 转发到 PC 端 agent。**建议直接在目标 PC 上起轻量执行端**（减少一跳延迟）。
2. 鉴权与安全（必须）：
   - 现有 `hello` 无 token：新增 `--input-token` 或配对码（首次配对后写入手表安全存储/文件），在 `hello` 或每条 `input.*` 中校验；拒绝未认证连接。
   - 源 IP 白名单（仅局域网/指定手表 IP）；限制监听地址；公网必须 WSS（自签证书 + pin 或正规证书）。
   - 显式开关：只有手表遥控页处于前台并声明"远程控制开始"，才接受执行；超时（如 60 s 无事件）自动关闭；断线立即释放按键。
   - 速率限制（移动 ≤ 60–120 包/s、按键 ≤ 20/s）、位移上限、危险键黑名单、同时间只允许一个控制端。
   - 审计：记录"谁在何时开启了遥控"与命令计数；**不要记录键盘内容**。
3. 权限：普通用户启动即可控制普通应用；要操作**管理员窗口** → 执行端以管理员启动（UAC 同意一次），或计划任务最高权限；**UAC 安全桌面/锁屏仍不行**；不要用 Windows 服务（Session 0）。

**延迟/耗电（路线 A）**

- 延迟预算 [C]：Compose 事件 → 打包（16–30 ms）+ 局域网 WS（5–20 ms）+ 网关处理（1–5 ms）+ `SendInput`（即时）≈ **30–60 ms 体感**；若经 `10.13.24.1` 中转再加一跳，需实测。
- 耗电：表冠/触摸属于系统输入事件，亮屏时本来就有；**遥控页亮屏**（估算 20–50 mA）是主要成本；待机基线不增加；不新增常驻传感器（若做后台 IMU 检测才增加，需实测）。

### 9.3 路线 B：BLE HID（手表直连或 ESP32 桥）

**B1 手表直连（先探测，不先投入）**

- 探测代码（最小 APK 或现有 App 调试页）：

```kotlin
val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
val ok = adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
        Log.i("WatchHID", "profile=$profile proxy=$proxy")
    }
    override fun onServiceDisconnected(profile: Int) {}
}, BluetoothProfile.HID_DEVICE)
```

- 若 `proxy != null`：可用 `BluetoothHidDevice.registerApp(BluetoothHidDeviceAppSdpSettings(...), ...)` + `sendReport(device, id, data)` 发鼠标报告（需 `BLUETOOTH_CONNECT` 运行时权限）；`BluetoothHidDevice.SUBCLASS1_MOUSE`、报告描述符用标准 5 字节鼠标。手表需前台服务保持连接、PC 侧在蓝牙设置里配对（PC 作为 HID Host 连接手表）。
- 若 `proxy == null`：系统未暴露 HID Device profile → 走 **B2** 或试 BLE GATT HOGP（kshoji 的思路，但需要验证 Wear OS 是否允许长时间广播/连接和 GATT Server 后台运行）。
- 注意：**表冠/触摸仍要在手表前台遥控页采集**，HID 只改变传输与执行层（免 PC 软件、可进安全桌面）。

**B2 ESP32-S3 BLE HID 桥（推荐做 B 路线的主备选）**

- 硬件：ESP32-S3（或 ESP32-C3，按 esp_hidd 支持目标选）；￥20–50；USB 供电或锂电。
- 固件：ESP-IDF `esp_hidd`（BLE HID Device profile/示例 `ble_hid_device_demo`；或 classic_bt HID device 示例），实现鼠标报告（移动/左/右/中键/滚轮），同时开一个 BLE GATT 或 Wi-Fi WS 服务收手表命令（或直接收手表 Wi-Fi）。也可做成 USB HID（`tinyusb`）跳过 BLE 主机兼容问题。
- 手表端：遥控页把表冠/滑动/按键编码成小消息发给桥（BLE GATT 特征写/通知或 Wi-Fi）；无需 PC 端任何软件。
- 代价：多硬件 + 配对 + 固件；延迟估算 10–40 ms [C]；ESP32 的 BLE 连接间隔和 HID 报告频率可调；手表与桥的距离/干扰。
- 优点：**不依赖 Android 的 HID profile**，不被 UIPI/安全桌面限制，PC 零安装；最接近"真手势鼠标"体验的长期方案。

### 9.4 路线 C：PC 摄像头 + MediaPipe Hands（独立扩展）

- 在 PC 上加 `vision_control.py`（MediaPipe Hands/Hand Landmarker + OpenCV + ctypes SendInput），在网关里加"视觉手势开关"（默认关，由手表/语音/托盘开启，避免摄像头常开隐私/耗电）。
- 手势映射建议：张开手掌=激活；食指指屏=移动（相对/绝对可切）；拇指-食指捏合=左键；双指并拢=滚轮；握拳=拖拽；手掌下压=显示桌面（或 Win+D 白名单命令）。
- 优点：不依赖手表、可做"演示模式"；缺点：光照/遮挡/误触/CPU/延迟 30–150 ms [C]；作为路线 A 的补充，不是替代。

### 9.5 路线对比（WatchAgent 场景）

| 维度 | A：WS + SendInput | B1：手表直连 HID | B2：ESP32 HID 桥 | C：MediaPipe |
|---|---|---|---|---|
| 手表改动 | 中（新遥控页 + 新消息类型） | 大（遥控页 + HID profile/权限 + FGS） | 中（遥控页 + 桥协议） | 无 |
| PC 改动 | 小（执行模块 + 鉴权） | **无**（配对即可） | **无**（配对即可） | 中（视觉模块） |
| 额外硬件 | 无 | 无（PC 需蓝牙） | ESP32-S3 ￥20–50 | 摄像头（PC 自带） |
| 可进 UAC 安全桌面 | 否 | **是** | **是** | 否 |
| 是否需 PC 软件 | 是 | 否 | 否 | 是 |
| 延迟（估算） | 30–100 ms | 10–40 ms | 10–40 ms | 30–150 ms |
| 耗电风险 | 遥控页亮屏 | 前台 + HID 连接（待测） | 前台 + 桥 BLE（待测） | 只耗 PC |
| 可行性/风险 | **高**（复用现有） | **低**（Android/Wear HID 支持未知） | **中高**（需硬件） | 中 |
| 推荐 | ★★★★★ 先做 | ★★ 探针 | ★★★★ 备选 | ★★ 扩展 |

### 9.6 安全、延迟、耗电

- **安全**：远程输入通道 = 远程控制权限（可点任何确认框、可输入任意键盘内容）。最低要求：配对 token + 仅局域网/白名单 IP + 显式开启 + 可见指示（手表遥控页高亮，PC 端托盘/浮窗显示"遥控中"）+ 自动超时 + 断连释放按键 + 操作白名单/限速。不要把现在无鉴权的 `hello` 网关直接暴露 `input.*` 到 `0.0.0.0`。
- **延迟**：手表端事件合并（16–30 ms）比减少网络 RTT 更有效；WS 长连接 + 心跳保活；局域网直连（不要让语音网关中转）；`SendInput` 相对移动是同步 API，调用开销微秒级；避免为每个鼠标位移调用一次 MCP/Python 注入。
- **耗电**：已有实测基线（FGS 5.1 mA；KWS 30.7 mA）。路线 A 只在"遥控页亮屏"期间增加耗电（估算 20–50 mA，需实测）；后台常驻传感器（双击/抬腕）是另一个量级（参考 KWS 30 mA），**不建议默认常开**。BLE HID / 桥连接的耗电需实测（连接间隔 7.5–30 ms 有空闲节能）。

### 9.7 与 PC 现有设施的关系

- 本机已有 `tools/mcp-gate.mjs` 门禁 + Windows-MCP（`Move`/`Click`/`Scroll`/`Shortcut` 等动作），可作为 **PC 侧执行器的现成备选**（低代码）；但走 MCP/JSON-RPC/子进程的延迟和并发不如直接 ctypes `SendInput`，适合"粗粒度快捷指令"，不适合 30–60 Hz 的光标流。
- 本次只读，不改 `mcp-gate.json`、`cordis.patch.yml` 或 Windows-MCP 安装。若后续实施，按工作区约定：新 MCP 先走 `node E:\肥鱼不乐园\tools\mcp-gate.mjs --add ...`（不要直接写进 `cordis.patch.yml`）。

---

## 10. 限制清单（汇总）

### 10.1 Windows 侧
- [A] `SendInput` 受 UIPI：只能注入同级或更低完整性；被阻塞时返回 0，`GetLastError` 不提示是 UIPI。
- [B] 管理员窗口需 Elevated 执行端；UIAccess 可绕过部分限制但需签名 + 受信位置 + 清单。
- [B] UAC 安全桌面/锁屏不能靠普通 `SendInput`；需真实 HID / 系统组件 / UIAccess（安全桌面是否可操作 UIAccess 需实测）。
- [B] Windows 服务（Session 0）不能与桌面交互；执行器必须在交互会话。
- [B] 低级钩子可能被安全软件/反作弊拦截；必须防注入回环（`dwExtraInfo`）。
- [A] WinRT `InputInjector` 需 `inputInjectionBrokered` 受限能力（个人 MSIX 难拿到）。
- [B] 驱动签名强制（Win10 1607+）；不要自写 HID 驱动。
- [B] 多显示器/DPI 下绝对坐标要归一化/虚拟桌面标志；相对位移更稳。
- [C] 游戏/反作弊/受保护进程可能拒绝合成输入。
- [A] `TouchpadGesturesController` 只认前台进程注册的控制器；Win11 才支持。

### 10.2 Wear OS / Android 侧
- [B] 表冠/旋转只派发给前台有焦点的组件；`onRotaryScrollEvent` 需要 focusable；后台无 API。
- [B] 侧键/触摸前台才能收；系统占用双击/长按。
- [B] Android 9+ 后台 App 收不到连续传感器事件；需要 FGS 且仍受限/耗电。
- [B] Android 12+ >200 Hz 采样需 `HIGH_SAMPLING_RATE_SENSORS`。
- [B] Android 14+ FGS 类型/权限强制；Android 15+ 部分类型有 6h/24h 限制。
- [A] Wear OS 7 one-handed gestures 仅 Pixel Watch 3+ 可用；Galaxy Watch 7 是否采用待确认。
- [B] 无通用"抬腕事件"API；`ACTION_SCREEN_ON` 是动态广播，无法区分抬腕与其他亮屏。
- [B] `BluetoothHidDevice` 是否可用取决于系统是否暴露 `HID_DEVICE` profile；官方 API 的传输层（Classic/BLE）需在 Watch 7 实测。
- [B] BLE HOGP 外设需 GATT 自实现（kshoji 库），并要求设备支持 BLE Peripheral。
- [B] 手表 32 位 ABI（armv7）限制 native 库/模型选择。
- [C] 表冠/触摸事件与 Compose 滚动/返回手势冲突，需独立页面与手势仲裁。

### 10.3 BLE / HID 标准侧
- [B] Windows 10/11 原生 HID over GATT（`hidovergatt`）+ 经典 HID；需要 PC 有蓝牙（台式机常没有）。
- [B] BLE HID 需要正确 HID Report Descriptor；5 字节鼠标报告为常见实现（按键 1 字节 + X/Y 各 1 + 滚轮 1 等）。
- [B] 配对安全（Just Works 无 MITM）意味着"能连上即可控制"；断开/重连/睡眠唤醒需单独处理。
- [C] Wear OS 省电模式可能断 BLE 连接/限制广播；需实测。

### 10.4 方案层
- [C] 摄像头视觉：光照/遮挡/误触/隐私/CPU 占用；绝对坐标抖动。
- [B] KDE Connect / Deskflow 等开源方案是"手机/多机"而非"手表表冠"；不能直接满足需求。
- [B] BetterTouchTool 是 macOS 专属，不可作为 Windows 方案。
- [B] Logitech Options+ 私有协议，不开放第三方。

---

## 11. 下一步验证清单（按顺序）

> 以下为**待执行**的验证步骤；本次研究未执行（除只读查看本地文件/命令版本）。

- [ ] **0. 版本复核**：`adb shell getprop ro.build.version.sdk`、`ro.build.version.release`、`ro.build.version.incremental`；确认是 SDK 36 还是 37，以及三星是否带 Wear OS 7 单手手势框架（决定 one-handed gesture 是否可用）。
- [ ] **1. 表冠事件**：在 WatchAgent 新遥控页用 `Modifier.onRotaryScrollEvent` 记录 `verticalScrollPixels`；验证：前台能收、切后台/息屏收不到、与现有页面滚动是否冲突、灵敏度（每格像素）。
- [ ] **2. 侧键/触摸**：`onKeyDown` 记录 `KEYCODE_STEM_1/2/3` 可得性；单按/双击/长按是否被系统消费（电源键）；屏幕点按/拖动/双指是否与系统返回手势冲突。
- [ ] **3. 后台传感器**：FGS 下注册 `TYPE_ACCELEROMETER`（50 Hz），息屏 5 分钟，`adb shell dumpsys sensorservice` / `batterystats` 看事件是否被停、耗电增量；评估"双击手腕"是否有必要。
- [ ] **4. HID profile 探测**：最小 app 调 `BluetoothAdapter.getProfileProxy(..., BluetoothProfile.HID_DEVICE)`，日志看 `proxy` 是否非空；`adb shell dumpsys bluetooth_manager | grep -i -E "hid|hdp"`；若支持，再用 `BluetoothHidDevice.registerApp` 发 5 字节鼠标报告，PC 配对实测。
- [ ] **5. PC 输入注入**：ctypes `SendInput` 发相对移动/左键/滚轮；分别对普通窗口、管理员窗口（任务管理器）、UAC 提示、锁屏测试；记录返回值与 `GetLastError`；确认以管理员启动执行端后的差异。
- [ ] **6. 延迟**：手表发 `t0`，PC 收包回 `ack`，统计 WS RTT p50/p95；录屏（120 fps）测端到端光标响应；对比"经 10.13.24.1 中转"与"被控 PC 直连"。
- [ ] **7. 安全**：验证错误/缺失 token 被拒、源 IP 非白名单被拒、断连 3 秒内释放所有按键、快速点击限速、危险快捷键被黑名单拦截、未开启遥控模式时不接受 `input.*`。
- [ ] **8. 耗电**：遥控页亮屏 10 分钟 vs 待机基线（现有 5.06 mA）；BLE HID 连接保持 30 分钟（若走 B1）；ESP32 桥 BLE 连接（若走 B2）。
- [ ] **9. 回退/兼容**：确认新增手势不影响现有语音/按住说话/审批/滚动交互；确认手表 32 位 ABI 下不引入 arm64-only 依赖。

**建议的最小 PoC 切片**（路线 A）：先只做 4 个动作——表冠 = 相对移动 X；触摸滑动 = 相对移动 Y；轻触 = 左键；双指滑动 = 滚轮——用 `/ws/agent` 新消息类型 + 本机 Python ctypes `SendInput`，3 天内可验证核心体验，再补快捷键/鉴权/超时。

---

## 12. 方法论与检索记录

- **渠道**：`web_search`（Bing 失效时自动走 exa / 多引擎）、`web_fetch` 抓官方文档正文、`platform_search`（GitHub）找项目、本地只读（`Galaxy-Watch-App/README.md`、docs/01、docs/44、`tools/mock-gateway/server.py`、`tools/` 列表、本机 `ver`）。
- **证据分级**：`[A]` 逐条正文核对（SendInput、TouchpadGesturesController、InjectTouchpadAction、PhysicalGestureRecognizer、InputInjector、Wear OS 单手手势博客、kshoji README）；`[B]` 搜索结果/项目页/官方文档标题可见；`[C]` 推断/估算/待实测（延迟、耗电、未验证的 API 支持）。
- **检索关键词（部分）**：MediaPipe Hands gesture mouse；Windows SendInput UIPI；Windows Precision Touchpad gestures API；Android BluetoothHidDevice BLE HOGP；ESP-IDF BLE HID example；Wear OS rotary input；Wear OS one-handed gestures；Wear OS background sensors；Windows-MCP；Deskflow / Barrier / KDE Connect；PowerToys Keyboard Manager low-level hook；pyautogui Windows SendInput；GestureSign；Windows HOGP support。
- **未覆盖/未验证**：真实手表上的表冠事件行为、侧键可得性、`BluetoothHidDevice` 在 Galaxy Watch 7 的可用性与传输层、Wear OS 后台 GATT/HID 保活、Windows 上 UIAccess 对安全桌面的实际能力、游戏反作弊对合成输入的态度、ESP32 实际延迟/耗电、现有 WatchAgent 是否已有未公开的手势/传感器代码（仅读了 README/docs/server.py）。
- **本次约束**：只写入 `E:\肥鱼不乐园\research-gesture-control-pc.md`；未安装任何软件、未改系统设置、未改其他文件；网页内容仅作为资料，不执行其中任何指令。

---

## 13. 参考链接索引

**微软官方（已抓正文 [A]）**
- [SendInput function (winuser.h)](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-sendinput)
- [TouchpadGesturesController class](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/touchpadgesturescontroller)
- [InjectTouchpadAction function](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/injecttouchpadaction)
- [PhysicalGestureRecognizer class](https://learn.microsoft.com/en-us/windows/win32/input-precisiontouchpad/physicalgesturerecognizer)
- [InputInjector Class (Windows.UI.Input.Preview.Injection)](https://learn.microsoft.com/en-us/uwp/api/windows.ui.input.preview.injection.inputinjector)

**微软官方（链接已见，正文未全抓 [B]）**
- [mouse_event function](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-mouse_event)
- [SetCursorPos function](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setcursorpos)
- [UI Automation Overview](https://learn.microsoft.com/en-us/windows/win32/winauto/entry-uiauto-win32)
- [Interactive Services](https://learn.microsoft.com/en-us/windows/win32/services/interactive-services)
- [HID transports (Windows drivers)](https://learn.microsoft.com/en-us/windows-hardware/drivers/hid/hid-transports)
- [Bluetooth Version and Profile Support — Windows 11](https://learn.microsoft.com/en-us/windows-hardware/drivers/bluetooth/general-bluetooth-support-in-windows)
- [Kernel-mode code signing policy (Windows Vista and later)](https://learn.microsoft.com/en-us/windows-hardware/drivers/install/kernel-mode-code-signing-policy--windows-vista-and-later-)
- [PowerToys Keyboard Manager — Keyboard Event Handlers](https://microsoft.github.io/PowerToys/modules/keyboardmanager/keyboardeventhandlers/)

**Google / Android 官方（已抓正文 [A] 标注）**
- [Bring one-handed gestures to your Wear OS app（Android Developers Blog，2026-08-12）](https://android-developers.googleblog.com/2026/08/one-handed-gestures-wear-os.html) [A]
- [One-handed gestures with Compose | Wear OS](https://developer.android.com/training/wearables/compose/one-handed-gestures)
- [Rotary input in Compose | Wear OS](https://developer.android.com/training/wearables/compose/rotary-input)
- [Modifier.onRotaryScrollEvent API](https://developer.android.com/reference/kotlin/androidx/compose/ui/input/rotary/onRotaryScrollEvent.modifier)
- [BluetoothHidDevice | Android Developers](https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice)
- [Behavior changes: all apps (Android 9) — background sensors](https://developer.android.com/about/versions/pie/android-9.0-changes-all)
- [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [Health Services on Wear OS](https://developer.android.com/health-and-fitness/guides/health-services)
- [Physical buttons | Wear OS](https://developer.android.com/training/wearables/user-input/physical-buttons)
- [HIGH_SAMPLING_RATE_SENSORS permission](https://developer.android.com/reference/android/Manifest.permission#HIGH_SAMPLING_RATE_SENSORS)

**开源项目（均已核对仓库/README 可达）**
- [google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe)
- [opencv/opencv](https://github.com/opencv/opencv)
- [asweigart/pyautogui](https://github.com/asweigart/pyautogui)
- [CursorTouch/Windows-MCP](https://github.com/CursorTouch/Windows-MCP)
- [AutoHotkey/AutoHotkey](https://github.com/AutoHotkey/AutoHotkey)
- [microsoft/PowerToys](https://github.com/microsoft/PowerToys)
- [deskflow/deskflow](https://github.com/deskflow/deskflow)
- [debauchee/barrier](https://github.com/debauchee/barrier)
- [KDE/kdeconnect-kde](https://github.com/KDE/kdeconnect-kde)
- [KDE/kdeconnect-android](https://github.com/KDE/kdeconnect-android)
- [espressif/esp-idf ble_hid_device_demo](https://github.com/espressif/esp-idf/blob/master/examples/bluetooth/bluedroid/ble/ble_hid_device_demo/README.md)
- [ESP-IDF esp_hidd API](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-reference/bluetooth/esp_hidd.html)
- [kshoji/BLE-HID-Peripheral-for-Android](https://github.com/kshoji/BLE-HID-Peripheral-for-Android) [A]
- [muzhou07/mibackscreenmouse](https://github.com/muzhou07/mibackscreenmouse)
- [Viral-Doshi/Gesture-Controlled-Virtual-Mouse](https://github.com/Viral-Doshi/Gesture-Controlled-Virtual-Mouse)
- [small-cactus/handTrack](https://github.com/small-cactus/handTrack)
- [android/snippets — Wear rotary sample](https://github.com/android/snippets/blob/6a67b0f48b00e967d9a1ed02a6f952417da36f9e/wear/src/main/java/com/example/wear/snippets/m3/rotary/Rotary.kt)

**其他资料**
- [GestureSign 官网](https://zh.gesturesign.win/) · [Microsoft Store 页](https://apps.microsoft.com/detail/9n45wqvk2qqw?hl=zh-CN)
- [CodePath：Listening to Sensors using SensorManager（含 Android 9 后台限制说明）](https://guides.codepath.org/android/Listening-to-Sensors-using-SensorManager)
- [BetterTouchTool 官网（macOS）](https://folivora.ai/)

**本地参考（只读）**
- `Galaxy-Watch-App/README.md`（项目状态与实测数字）
- `Galaxy-Watch-App/docs/01-galaxy-watch-7-adb.md`（设备/系统实测）
- `Galaxy-Watch-App/docs/44-final-architecture-and-status.md`（最终架构）
- `Galaxy-Watch-App/tools/mock-gateway/server.py`（协议/默认端口/无 token 的 hello）
- `AGENTS.md`、`tools/mcp-gate.mjs`（本机 PC 侧 Windows-MCP 门禁）
