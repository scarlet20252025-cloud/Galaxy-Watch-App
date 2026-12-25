# 专业手表 UI 设计研读与本轮重构（2026-12-26 01:11）

用户要求：「求你去学一下专业的手表 UI 前端设计」。本轮放下补丁式修补，按专业资料重新审视并重构了
WatchAgent 的界面层。

## 1. 学了什么

### 1.1 官方 Compose for Wear OS 样例
下载并逐行读了 `android/wear-os-samples` 的 `ComposeStarter`（`MainActivity.kt` 361 行、
`WearAppTheme.kt`、`Color.kt`、`Type.kt`、`AppCardDefaults.kt`、`README.md`；本地副本
`E:/肥鱼不乐园/reference-wear-compose/`）：

- **单一 `:app` 页面由 `Scaffold` / `ScreenScaffold` 统一管理**：`timeText`、`vignette`、
  `positionIndicator` 由框架处理，列表用 `contentPadding` 承接，不让页面自己造时钟和遮罩；
- **`ScalingLazyColumn` / `TransformingLazyColumn`** 负责腕表滚动与缩放，表冠/触摸统一接入
  `scrollState`；列表项由系统缩放到屏幕边缘，页面不写死每个 padding；
- **Typography**：官方默认 `bodyMedium = 16sp`，颜色来自 Material dark `ColorScheme`
  （`background`、`onSurface`、`surfaceContainer`、`primaryContainer` 等），保证对比度；
- **组件语义**：`TitleCard`/`Card`/`Chip`/`CompactChip`/`Button`/`EdgeButton`/`ListHeader`，
  全部由 Material 的 touch target/semantic 属性驱动，不手写可点区域；
- 官方明确建议使用 Material Wear 默认形状（round/non-round 自适应）。

### 1.2 Wear OS 设计原则（结合官方文档与社区实践）
- **Glanceable**：一屏内先给最重要的三件事；次要内容滚动；
- **Tappable**：触摸目标尽量 ≥44–48dp；关键动作不放在圆角/边角；
- **Optimized for wrist**：短交互、单手拇指可达、减少大段文字；深色 OLED 背景、高对比；
- **System conventions**：顶部 `TimeText`、上下 vignette、滚动指示器、边缘滑动返回；
- **Typography**：正文 ≥12–14sp、标题 18–22sp、说明 ≥10–11sp；避免 8–9sp 的“蚂蚁字”。

### 1.3 对照 DSH Watch（`reference-cyuni-dsh-watch/`）
重申其有效做法：`WatchLayout` 圆弦公式、`GlyphButton` 手绘图标、`WhaleTheme`/`DialBackdrop`
静态插画、固定 composer 的聊天页、单一状态机更新所有控件；也保留其不足：DSH Watch 的
设置页和列表主要靠滚动，没有采用 Material3 `ScreenScaffold` 的完整体系。

## 2. 我们旧 UI 的审计（问题 → 修复）

| 维度 | 旧实现问题 | 本轮修复 |
|---|---|---|
| 圆屏安全区 | 按钮 34dp 偏小、顶部标题夹在两按钮间只剩 64dp、输入条底部被表圈裁切 | `WatchMetrics` 按 `WatchLayout` 公式计算 `headerTop/headerInset/composerWidth`；顶部按钮 36dp 整圆在屏内；输入条下方 36dp 圆形安全空区 |
| 排版 | 大量 9sp/10sp；标题 11–12sp；层级弱 | 重新定标：屏幕标题 20–22sp、会话标题 16sp、正文 13sp/行高 18sp、卡片标题 14sp、正文说明 11–12sp、标签 10sp；不再使用 ≤9sp 正文 |
| 颜色/对比 | 半透明卡片叠在很亮的插画上；对比度不稳 | 新设计令牌：背景 `#040B12`、Surface `#0F1F2C`、边框 `#23445A`、主文字 `#F2F8FC`、次文字 `#B8CAD8`、弱化 `#8AA0B2`（对 Surface 约 5.2:1 以上）；Accent `#7FD4FF` |
| 背景装饰 | 鲸尾弧线+亮光+密集刻度，文字后有噪声 | 删掉鲸尾线条；降低光晕/刻度透明度；保留表圈刻度暗示和底部波纹；插画不再抢文字 |
| 首页 | 固定在滚动列表里的顶栏，标题/计数挤成两行，且按钮在圆角处 | 改为官方样例式的**滚动列表头**：TimeText 固定顶部 → 空 20dp → 「会话」20sp + 连接状态胶囊 → 「说句话」主卡片（38dp 麦克风圆）→「新建 / 设置」42dp 圆角按钮 → 审批横幅 → 最近会话卡片；首屏能看到全部主操作 |
| 会话详情 | 顶栏夹着标题；消息气泡 12sp；无 clear 角色层级；底部模型行占空间 | 顶栏只保留返回/设置两个圆钮（不透明顶部渐变 scrim，消息从下面滚过）；**标题和状态放进滚动内容**（16sp，最多两行，不再被截断）；消息 13sp/18sp、最大宽 184dp，`你/Agent + 时间`标签、用户右侧青蓝气泡/Agent 左侧深蓝气泡；活动卡 12sp 标题、折叠态 1 步、点开 4 步；composer 36dp 高、底部 36dp 安全空区，完全在圆内 |
| 设置页 | 标题「连接与设置」在圆顶按钮间折行；卡片信息字号 9–12sp；按钮 32dp | 标题改为「设置」18sp；返回/新建 38dp 圆钮在滚动头（带40dp 顶部留白）；卡片 14sp 标题+11sp 说明+10sp 辅助信息；按钮 44dp 高；端点合并为一张分组卡片 |
| 动效/性能 | 无 | 仍无持续动画；静态渐变/Canvas；步骤卡默认折叠只画 1 行，展开最多 4 行；不增加轮询/重组源 |

## 3. 真机验证（SM-L310，480×480，density 340）

- 首页 `docs/data/screenshot-wearos-home-20261226.png`：时钟 01:11 在上方居中；「会话」标题、
  已连接胶囊、说句话卡片、新建/设置按钮全部完整显示在第一屏内，未压圆边。
- 会话详情 `docs/data/screenshot-wearos-detail-20261226.png`：返回/设置圆钮在顶部安全区，
  消息从 scrim 下穿过；活动卡「正在执行 ops_bash · 8 步 ▾」+ 当前步骤；输入框/麦克风/停止按钮
  在圆内完整可见。
- 设置页 `docs/data/screenshot-wearos-settings-20261226.png`：标题单行居中，返回/新建按钮在圆内，
  状态卡 13sp 标题 + 10sp 端点/诊断信息，重新连接/断开 44dp 按钮。
- `:app:assembleDebug` 构建成功（Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21），已安装真机。

## 4. 尚未达到“官方 Material3 全量”的差距

- 依赖缓存里没有 `androidx.wear.compose:compose-material3`（只有 M2 1.4.0），且当前网络无法访问
  Maven/Google 仓库；本轮使用 M2 组件（`ScalingLazyColumn`、`TimeText`）加自建设计令牌完成。
  后续网络可用时可迁移到官方 M3 `ScreenScaffold`/`AppScaffold`/`TitleCard`/`EdgeButton`。
- 未使用官方 `PositionIndicator`/滑动返回 `SwipeToDismissBox`；当前用系统返回键与 `BackHandler`。
- DSH Watch 的核心功能差距仍在：会话抽屉（搜索/置顶/归档/重命名/在电脑打开）、消息长按菜单
  （复制/引用/朗读）、模型与思考强度选择页、用量/余额页、审批自动弹出、HTTPS 证书 pinning
  与一次性配对码。这些是下一批，不应以本轮 UI 改版冒充完成。

## 5. 性能取舍

- 所有布局都是静态声明，无 `rememberInfiniteTransition` 或后台动画；背景 Canvas 只在尺寸变化时
  绘制一次（Compose 会缓存 DrawScope 调用结果，随帧无额外分配）。
- 消息列表、设置列表只用 `ScalingLazyColumn` 的可见项合成；步骤默认折叠为 1 行。
- 未增加网络请求/轮询；activity/steps 仍由原 WebSocket snapshot 广播；
- 大文本渲染用 13sp 系统默认字体，无自定义字体文件加载。
