# 表盘资源、Watch Face Format 规则与 Agent 表盘设计（2026-12-24）

> 目标：给 Galaxy Watch 7（Wear OS 7、480×480 圆屏）做与 Agent 状态联动的表盘；先搞清楚规则、可用资源和设计方案。
> 结论：**2026-01 起，Wear OS 表盘必须以 Watch Face Format（WFF，XML）安装，旧式 Kotlin `WatchFaceService` 表盘不再合规**；WFF 本身不能联网/跑代码，Agent 动态数据必须走「复杂功能（Complication）数据源」；表盘只做“瞥一眼 + 点进 App”，审批不放表盘上直接完成。

## 1. 硬规则（先看这个）

- Google 文档明确：**As of January 2026, the Watch Face Format is required for installing watch faces on all Wear OS devices**（[WFF 概览](https://developer.android.com/training/wearables/wff)）。
- 已发布的 Play 表盘要在 **2026-01-14** 前迁移到 WFF；用 Watch Face Studio 的需要 **1.8.7 或以上**重新提交（[Android Developers Blog 2025-06-12](https://android-developers.googleblog.com/2025/06/upcoming-changes-to-wear-os-watch-faces.html)）。
- 所以我们的表盘必须是 **WFF XML 包**（不是 Kotlin WatchFaceService”，也不是旧 APK 表盘）。
- WFF 是声明式 XML：可以用表达式/条件/数据源/图片/动画帧，但**不能运行任意代码、不能联网**。动态 Agent 数据只能通过：
  1. **Complication（复杂功能）**：表盘声明 `ComplicationSlot`，由我们 App 的 `ComplicationDataSourceService` 提供 `SHORT_TEXT`、`MONOCHROMATIC_IMAGE`、`RANGED_VALUE`、`GOAL_PROGRESS` 等数据；
  2. WFF 自带数据源（时间、日期、电量、步数、心率、天气等，不需要额外数据源）；
  3. WFF v4 的“用户选择照片”、WFF v2 的 Flavor/Weather（与 Agent 无关）。
- 官方表盘设计规则（[设计指南](https://developer.android.com/design/ui/wear/guides/surfaces/watch-faces)，2025-07 更新）：
  - 时间必须显眼；表盘要有表现力、实用、可自定义；用复杂功能承载“瞥一眼”的关键信息；
  - **黑色为主背景**（省电、OLED 友好）；元素留在屏幕边框内；
  - 两种模式：交互模式 + **AOD 常亮模式**，**AOD 被照亮像素 ≤ 15%**；图形简单、深色背景、避免过度刷新。
- 校验工具：`google/watchface` 提供 XSD/validator、内存占用评估/优化器；Android Studio 也有 linter；见第 2 节。

## 2. WFF 版本与能力（截至 2026-12）

来源：[WFF 版本说明](https://developer.android.com/training/wearables/wff/features)（页面 2026-12-04 更新）。

| 版本 | 新增要点（与本项目相关） |
|---|---|
| v1 | 基础表盘格式（时间/日期/文本/图片/表达式/复杂功能槽） |
| v2 | **Flavors（用户可选的预设配置）**、GoalProgress / WeightedElements 复杂功能类型、**Weather**、心率系统数据源 |
| v3 | 文本自动缩放、混合模式、加权描边限制、更多时区数据源 |
| v4 | **用户选择照片**（Wear OS 6 引入的 Photos 功能）、进入/退出环境模式过渡、颜色变换/分组着色、`Reference` 单源配置 |
| v5 | Group/ComplicationSlot 混合模式、Text 行距/垂直对齐、TextCircular 自动缩放/垂直对齐、Font `minSize`、Stroke 边角渲染、ListOption 嵌套设置与**动态复杂功能** |

> 版本兼容：不同 WFF 版本对应不同 Wear OS 版本（以 features 页/wear-os-samples 为准）。GW7 已经到 Wear OS 7；MVP 建议先用 **v1/v2 能力**（复杂功能 + 表达式 + 可选 Flavors），兼容面最大，再按需要上 v4 照片/v5 细节。

## 3. 资源与工具（按优先级）

### 3.1 官方样本：android/wear-os-samples/WatchFaceFormat（Apache-2.0）

[WatchFaceFormat 示例](https://github.com/android/wear-os-samples/tree/main/WatchFaceFormat) 内含 7 个可直接构建的表盘：

| 示例 | 内容 | 用途 |
|---|---|---|
| SimpleDigital | 基础数字表盘 | 起步模板 |
| SimpleAnalog | 基础指针表盘 | 指针 + 复杂功能 |
| **Complications** | 声明 `ComplicationSlot`、`supportedTypes`、不同复杂功能类型的渲染 | **我们 Agent 表盘的核心参考** |
| Flavors | WFF v2 用户配置预设 | 做主题/风格切换 |
| Weather | WFF v2 天气数据 | 可选（我们不必须） |
| PhotosMask / PhotosMulti | Wear OS 6 照片功能 | 可选（用户自定义背景） |

- 源码结构：`watchface/src/main/res/raw/watchface.xml` + `res/xml/watch_face_info.xml`（`Preview` 必选，`Editable` 等）+ `AndroidManifest.xml`；Gradle 构建；`adb install` 或 Play 上传。
- 调试：Android Studio linter；`adb logcat --pid=$(adb shell pidof -s com.google.wear.watchface.runtime)` 看 WFF 运行时错误；validator/内存工具见下。
- 文档：[WFF 概览](https://developer.android.com/training/wearables/wff)、[Setup](https://developer.android.com/training/wearables/wff/setup)、[XML 参考](https://developer.android.com/training/wearables/wff/watch-face)、[Debug](https://developer.android.com/training/wearables/wff/debug)、[内存优化](https://developer.android.com/training/wearables/wff/memory-usage)、[Flavors](https://developer.android.com/training/wearables/wff/user-configuration/flavor)、[Weather](https://developer.android.com/training/wearables/wff/weather)。

### 3.2 校验与优化工具：google/watchface（Apache-2.0）

[github.com/google/watchface](https://github.com/google/watchface)：

- **XSD 规范**：`third_party/wff/specification/documents/...`，各版本差异大（当前 validator 示例用到格式版本 5）；
- **格式校验器**：构建 `wff-validator.jar`，用法 `java -jar wff-validator.jar <format-version> <watchface.xml>...`；
- **内存占用评估（Memory footprint evaluator / play-validations）** 与 **WFF optimizer**：官方建议上线前检查运行时内存，优化 XML/资源；
- 需要时可把 validator 接入我们的 CI（XML 一改就跑）。

### 3.3 设计工具：Samsung Watch Face Studio 1.9.9

[Samsung Watch Face Studio](https://developer.samsung.com/watch-face-studio) 最新 **1.9.9（2026-08-03）**（[Release Note](https://developer.samsung.com/watch-face-studio/release-note.html)）：

- 图形化设计 WFF 表盘、导出 WFF 包；支持 Target SDK 35、WFF 优化、Photo slot（1.9.5 起）、Edge Complication slot（1.8.7 起）；
- 迁移上架 Play 要求 **≥ 1.8.7**；
- 适合快速出视觉稿/可交互原型；最终与自研复杂功能数据源联调时仍按 WFF 包接入我们的 App。

### 3.4 借鉴“表盘 + 数据源 + 手机伴侣”的完整开源例子

**[mhmdjvdghd/SE1-Monitor](https://github.com/mhmdjvdghd/SE1-Monitor)**（★0，Apache-2.0，2026-12-19 更新）：一个在 Galaxy Watch 6 上显示 Ubuntu VPS 指标的完整方案——

- 手机伴侣：配置 endpoint/token，轮询 HTTPS API，把指标经 Data Layer 推给手表；
- 手表 App：接收 Data Layer 数据、本地缓存、提供 **7 个 Complication Provider**；
- 表盘 APK：**Watch Face Format v1**，AMOLED 深色，实时指标 + 交互/AOD 两套布局；
- 服务端：Python 标准库 + systemd + HTTPS + Bearer token。

这个结构和我们的「Agent 状态 → 手表缓存 → 复杂功能 → 表盘」几乎一一对应，值得对照其数据源/表盘 XML 与打包结构（注意它只有 0★、WFF v1、项目新，别当质量背书）。

### 3.5 设计与素材

- 表盘设计指南：<https://developer.android.com/design/ui/wear/guides/surfaces/watch-faces>
- 复杂功能设计：<https://developer.android.com/design/ui/wear/guides/surfaces/complications>（边界/安全区：[WFF Complication Bounding Areas](https://developer.android.com/reference/wear-os/wff/complication/bounding?version=4)）
- 图标：Material Symbols / Material Icons（Apache-2.0）；字体：Google Fonts（多数 OFL）；注意把字体/图标许可随项目保留。
- 官方样本里的图片资源是 Apache-2.0，可作为占位但上线前换成自己的视觉；WFF v4 的 Photos 功能可让用户选自己的照片做背景（与 Agent 状态无关）。

## 4. 面向 Agent 的表盘设计方案（WFF）

前提：**表盘只显示从 App 缓存来的 Agent 状态，不直接连 Agent/服务器；点击只能打开 App；审批在 App/通知里做。**

### 方案 A：Agent Pulse（推荐 MVP，状态导向）

```
              ┌──────────────┐
              │   12:45      │   ← 大号时间（数字，最高对比度）
              │   Fri 24 Dec │
              │              │
              │  ◉ 空闲/工作 │   ← 插槽1：Agent 状态（图标/短文本）
              │  3 待批复    │   ← 插槽2：待审批数量（短文本，红色）
              │  ▁▃▅ 进度环  │   ← 可选插槽3：任务进度 RANGED_VALUE
              └──────────────┘
                 点状态 → 打开 Agent 待办/审批页
```

- **WFF 元素**：`ComplicationSlot` × 2–3；文本 `Text`/`Template`；`Condition`/`Expression`；`Ellipse`/`RoundLine` 画状态环（可选）。
- **数据映射**：
  - 状态：`SHORT_TEXT`（标题=Agent，文本=空闲/工作中/待审批/离线）或 `MONOCHROMATIC_IMAGE`（图标由我们 App 生成/提供）；
  - 待审批数：`SHORT_TEXT`（例如“3 待批”；0 时显示“—” 或 `EMPTY`）；
  - 进度：`RANGED_VALUE` 或 `GOAL_PROGRESS`（可选）。
- **交互**：复杂功能的 `tap_action`（PendingIntent）→ `AgentActivity` 带 deep link（如 `agent://approvals`）；表盘上不做批准/拒绝。
- **AOD**：只留时间 + 一个状态点（≤15% 像素），其余隐藏。
- **WFF 版本**：v1 即可；想加主题预设再用 v2 Flavors（注意 Flavor 是用户选的，不是按状态自动切）。

### 方案 B：Mission Control（待办优先，指针 + 两窗）

```
              ┌──────────────┐
              │   ◔ 分针/时针 │   ← 指针表盘（时间依然显眼）
              │              │
              │   [ 2 待批 ] │   ← 顶部槽：待审批数量
              │   [ 1 运行 ] │   ← 底部槽：运行中的会话数/名称
              │   最近: 完成 │   ← 可选：短文本（不超过 8–10 字）
              └──────────────┘
                  点任一槽 → 对应列表页
```

- 适合喜欢传统表盘的人；待审批数量用高对比（琥珀/红），运行中用中性色；
- 只放 **2 个复杂功能 + 1 行短文本**，避免信息过载；AOD 只显示指针/小圆点。
- `Flavors`（v2）可以给“浅色/深色/极简”等预设，但不要把 Flavor 当作实时状态绑定。

### 方案 C：Voice Orb（语音入口）

```
              ┌──────────────┐
              │   12:45      │
              │              │
              │    ( ● )     │   ← 中心 Orb：状态图标（MONOCHROMATIC_IMAGE）
              │   正在聆听   │   ← 状态短文本
              │   点按说话   │   ← 点击打开 App 的语音页
              └──────────────┘
```

- 只能做**静态/低频状态指示**：WFF 不是实时渲染引擎，不能画实时音频波形/连续动画；实时波形、按住说话、ASR 结果留在 App（Compose）里。
- 点击 Orb 打开语音页（PendingIntent）；若需要“长按表冠/按钮”触发，由 App 声明按钮/默认助手行为，不是表盘负责。

### 方案 D：Minimal Agent（极简省电）

- 只有时间 + 日期 + 电量 + 一个“状态点”复杂功能；接近纯黑，AOD 几乎不变；适合日常续航优先。
- 可作为“默认表盘”，A/B/C 作为可选表盘/预设。

### 方案对比

| 方案 | 复杂功能槽 | 主要数据 | 交互 | AOD | 适合 |
|---|---|---|---|---|---|
| A Agent Pulse | 2–3 | 状态、待批数、进度 | 点状态打开待办 | 时间 + 1 点 | **MVP 首选** |
| B Mission Control | 2 | 待批、运行中 | 点槽打开列表 | 指针/点 | 指针表盘爱好者 |
| C Voice Orb | 1 | 状态图标/文本 | 点 Orb 说话 | 时间 + 点 | 语音入口 |
| D Minimal | 1 | 状态点 | 点开 App | 极简 | 续航优先 |

## 5. 数据流（表盘侧）

```
Agent/网关 → WSS/JSON → 手表 App（AgentClient）→ 本地缓存（Room/DataStore）
      → ComplicationDataSourceService（SuspendingComplicationDataSourceService）
      → 系统按需请求 onComplicationRequest() → 返回 ComplicationData
      → WFF 表盘 ComplicationSlot 呈现；用户点按 → PendingIntent → AgentActivity
```

- 官方复杂功能数据源：[Complications 概览](https://developer.android.com/training/wearables/complications)、[向复杂功能提供数据](https://developer.android.com/training/wearables/complications/exposing-data)：  
  继承 **`SuspendingComplicationDataSourceService`**，实现 `onComplicationRequest()`；依赖 `androidx.wear.watchface:watchface-complications-data-source-ktx:1.3.0`。系统在复杂功能变为活动或经过固定时间后请求；系统决定展示方式，数据源只给原始值/类型。
- 表盘 `ComplicationSlot` 的 `supportedTypes`（样本示例）：`SHORT_TEXT`、`SMALL_IMAGE`、`MONOCHROMATIC_IMAGE`、`RANGED_VALUE`、`GOAL_PROGRESS`、`WEIGHTED_ELEMENTS`、`PHOTO_IMAGE`、`EMPTY`。
- 数据源应在无数据/离线时返回 `EMPTY` 或明确的“离线”文本；不要在数据源里做长网络请求（用本地缓存，网络由 AgentClient 负责）。
- 详细通信协议见 [15 文档](15-agent-communication-capabilities.md)。

## 6. 实施步骤（MVP）

1. 复制 `android/wear-os-samples/WatchFaceFormat/Complications` 作为起点，保留其 `watch_face_info.xml`/Preview/Manifest 结构；改成 480×480 圆屏的 Agent Pulse 布局（先 v1，只加 2 个槽）。
2. 在手表 App 里实现 `SuspendingComplicationDataSourceService`（Agent Status / Pending Count），注册 provider metadata；从本地缓存读数；tap 指向 `AgentActivity`。
3. 用 `wff-validator.jar <version> watchface.xml` 校验；再用内存评估/优化工具；装到 GW7，手动选表盘并把两个槽设成 Agent 数据源。
4. 测：无数据、离线、切换状态、待批数变化、点击跳转、AOD 15% 限制、后台刷新频率、与 App 的电池影响。
5. 之后再评估：Flavors（v2）、Photos（v4）、动态复杂功能/Text 细节（v5）；上架 Play 前确认 WFF 合规与 target SDK 35+。

## 7. 易踩的坑

- **WFF 不能联网/不能执行任意代码**：不要在 XML 里指望拉取 Agent 状态；必须走复杂功能数据源。
- **2026-01 后别再发旧式 Kotlin 表盘 APK**；Watch Face Studio 版本要 ≥1.8.7 才能提交。
- **AOD 像素 ≤15%**：AOD 放太多文字/亮色会被拒/耗电；在 AOD 只保留最必要的信息。
- **复杂功能刷新由系统调度**，不是秒级实时；不要用它做实时语音波形/倒计时秒表。
- **不要从表盘直接审批**：点击打开 App 或通知里给 Allow once / Deny（见 15 文档），避免误触与安全问题。
- 字体/图标/图片资源的许可要随项目保留；官方 samples 是 Apache-2.0，别直接拿版权素材。
