# 77 · WatchAgent UI 重做：调研、设计规范与可落地 Token（2026-12-26）

> 范围：只做调研与设计规范，不改 `watch-app` 代码；设备 Galaxy Watch 7（480×480、340dpi、约 225.9dp 宽，圆屏）；仅 Wear Compose M2 1.4.0（无 `material3`）。参考图在 `E:/肥鱼不乐园/ui-refs/`（不进仓库），hex/sp/dp/弹簧参数可直接抄进 `WatchTheme.kt`。

## 0. 结论（给实现者先看）

1. 新视觉叫「墨海」：近黑底 `#05070A` + 一张卡一层级 + 冷青唯一品牌强调 `#7FD4FF` + 琥珀只给审批 `#FFC66D`；删掉全屏鲸尾、波纹、60 刻度（`DeepSeaBackground` 的装饰），最多留一个 8% 的中心径向光。
2. 会话设置页第一屏必须同时回答三问：**现在用什么**（Hero：模型显示名 + provider + 强度胶囊）、**还能用什么**（当前供应商展开的模型行）、**强度选哪个**（行内展开 chips）。
3. 切换模型/强度**即时生效**（沿用现有 `onSetModel`），去掉「保存」；选中态四重编码：`AccentContainer` 底 + 左 4dp 色条 + 右侧 ✓ + 文字「当前」。
4. 聊天页常驻一个 32dp 模型胶囊 `模型名 · 强度 ▾`（composer 上方），一次点击直达模型区，不再去设置里找模型。
5. 动效只用 M3 Expressive 弹簧：空间运动 ζ=0.6/k=800 或 ζ=0.8/k=380，颜色/透明度 ζ=1.0/k=1600；每屏最多 1 个持续动画，空闲 0 动画。
6. 1.4.0 实测无 `TransformingLazyColumn` / `ScreenScaffold` / `EdgeButton` / `MotionScheme`：继续 `ScalingLazyColumn` + `PositionIndicator` + `TimeText`。

## 1. 三家官方体系：可执行结论

### 1.1 Samsung One UI 8/9 Watch

- One UI 8 Watch（2025-07，Watch8）：UI 为小屏重排，tiles 从 10+ 页压到 3 个默认页；新增 Now Bar、按应用分组的通知、Blur/Ambient Gradient 与更细的微动效（[Design Story](https://design.samsung.com/global/contents/galaxy-watch-8/index.html)、[Newsroom](https://news.samsung.com/global/samsung-galaxy-watch8-series-ultra-comfort-from-sleep-to-workout)）。
- One UI 9 Watch（2026-09，Watch9）：按圆屏重构信息架构；Compass 用从屏幕中心向外的径向布局、按重要性排列；Responsive UI 依屏幕尺寸与字号增减信息量；设置/表盘编辑**减少菜单层级**（[Design Story](https://design.samsung.com/global/contents/view/one-ui-9-watch)）。
- 图证：`ui-refs/samsung-oneui9-compass.jpg`、`samsung-oneui9-sleep.jpg` —— 纯黑底 + 一根蓝/橙弧 + 白色超大数字 + 小标签，全屏只用一个强调色。
- 取：一屏一个焦点、按重要性从中心排布、层级 ≤2、少色高对比、卡片承载信息而非装饰。
- 不取：多色 Ambient Gradient（工具型 App 的颜色要留给状态语义）。

### 1.2 Apple watchOS 26（HIG + WWDC25）

- 设计系统：watchOS 26 全面采用 Liquid Glass；**只用于控件/导航层，不进内容层**；自定义控件要节制，只留给最重要的功能元素（[Materials](https://developer.apple.com/design/human-interface-guidelines/materials)）。基于 watchOS 10+ 构建的 App 会自动换新工具栏/控件样式，自定义样式须自审可读性（[WWDC25 334](https://developer.apple.com/videos/play/wwdc2025/334/)）。
- 字体：SF Compact；默认 16pt、最小 12pt；避免 Light/Thin；40–42mm 档：Body 16/18.5、Caption 14/16.5、Title 3 19/21.5、Title 2 28/30.5；小字号正字距（12pt +0.23pt），大字号负字距（28pt −0.34pt）（[Typography](https://developer.apple.com/design/human-interface-guidelines/typography)）。225.9dp ≈ 40–42mm，**正文不应低于 14–15sp**。
- 布局：一行最多 2–3 个控件，文字按钮最多并排 2 个且尽量占满宽（[Layout](https://developer.apple.com/design/human-interface-guidelines/layout)）；列表限制行数、先展示最相关项并给「更多」入口；watchOS 列表是 elliptical 滚动样式（[Lists](https://developer.apple.com/design/human-interface-guidelines/lists-and-tables)）。
- 颜色：watchOS 背景色用来承载信息或建立情境，**不做纯装饰**，长时间停留的页面避免全屏彩色背景；不能只靠颜色区分状态（[Color](https://developer.apple.com/design/human-interface-guidelines/color)）。
- 取：单屏短交互、最多两层、正文 15sp、大标题负字距、状态 = 颜色+文字。
- 不取：在内容层堆玻璃/模糊（OLED 圆屏耗电，且无 GPU 模糊依赖）。

### 1.3 Google Wear OS / Material 3 Expressive

- 原则：拥抱圆屏（EdgeButton 下半圆贴合表圈、3-slot tile）；用完整布局组件（TransformingLazyColumn 边缘收缩 + ScrollIndicator）；动态色可取自表盘（也可坚持品牌色）；可变字体做动态字重；motion 用弹簧与形状形变（[M3 Expressive for Wear OS](https://android-developers.googleblog.com/2025/08/introducing-material-3-expressive-for-wear-os.html)、[Wear 设计指南](https://developer.android.com/design/ui/wear/guides/get-started/apply)）。
- 官方 Wear M3 字号（`TypescaleTokens.kt`，已核对）：BodyLarge 16/18 +0.3；BodyMedium 14/18 +0.2；BodySmall 12/16 +0.4 Medium；BodyExtraSmall 11/14 +0.4；LabelLarge 20/22；TitleLarge 20/22 +0.2；DisplaySmall 24/28。
- M3 Expressive 弹簧：spatial fast ζ0.6/k800、default ζ0.8/k380、slow ζ0.8/k200；effects ζ1.0/k3800、1600、800；standard spatial ζ0.9/k1400、700、300（[Motion specs](https://m3.material.io/styles/motion/overview/specs)）。
- M2 1.4.0 已有常量（反编译 AAR 实测）：`ButtonDefaults` 32/48/52/60dp（ExtraSmall/Small/Default/Large）；`ChipDefaults.Height=52dp`、`CompactChipHeight=48dp`，compact chip 自带 8dp 触控补偿。**按钮高度用 48/52dp，不要再造 36/40dp 小按钮。**
- 取：圆屏贴合、列表中心放大 + PositionIndicator、48/52dp 触控、弹簧。
- 不取：dynamic color（会稀释「蓝/青 + 琥珀」语义）、TransformingLazyColumn（1.4.0 没有，见 §7）。

### 1.4 三家共同红线（不要做）

- 不要紫/多色渐变、大面积玻璃光泽、每张卡都「渐变 + 描边 + 阴影」叠加（Liquid Glass 不进内容层）。
- 不要全屏装饰插画/刻度/波纹长期停留（Apple：背景色要有信息意义）；当前 `DeepSeaBackground` 的鲸尾弧线、60 刻度、四象限金线全部删除。
- 不要同一颜色多种语义、不要仅靠颜色表状态；不要 3 个以上并排控件；不要 ≤10sp 正文、Light 字重；不要装饰性循环动画（空闲 0 动画，OLED/电量）、三层导航（设置 → 模型 → 强度）、把全部供应商平铺进长列表。

## 2. 小圆屏「模型 / 思考强度选择器」：真实产品与模式选型

| 产品 | 当前值展示 | 列表组织 | 强度呈现 | 生效/反馈 | 教训 |
|---|---|---|---|---|---|
| watchOS「设置」/ HIG 列表 | 行尾当前值 + chevron | inset 分组列表，表冠滚动 | 子页选择 | 选完即返回并回显 | 行尾值必显；限制行数；相关项优先 |
| Wear OS / M3 列表 | 选中项高亮 + check，中心项放大 | 纵向列表 + PositionIndicator | 独立项或 chips | 即选即生效 | 用 ScalingLazyColumn；左右滑留给返回 |
| Samsung 手表设置（One UI 9） | 右侧值 / 开关 | 单层分组大卡片，减层级，字号响应式 | — | 即时 | 不要三层下钻；文字大、图标大 |
| ChatGPT App | 输入框旁模型名 | 点模型名 → 模型列表 + 推理等级；「More models」收长尾 | 与模型同一浮层 | 关闭即生效，下一条消息起 | 当前值贴在输入区；长尾折叠 |
| Claude App | 发送键旁显示「模型 + effort」 | 点模型名 → 模型列表（More models）；同菜单 Effort → 档位 | Low/Medium/High/xhigh/Max；默认档标 Default | **随时可改，从下一次回复生效** | 模型与 effort 分开但同入口；打推荐标记；提示高 effort 更慢更费额度 |
| DSH Watch | 顶栏下方 `模型名 · 思考强度 ⌄`（10sp） | 单页：`跟随电脑` + 全量模型 + 当前模型强度；无供应商分组 | `模型默认` + 档位（轻量/均衡/深入/更深入/最高/极致） | 底部「保存」→ toast「已保存，下次发送生效」；保存中禁用+「正在保存…」；失败保留选择 | 单页完成模型+强度；但 ✓ 前缀弱、无分组折叠、多一步保存、字号小 |
| WatchChat | 底部细栏 `跟随电脑 · 默认 ⌄`（10sp） | 同上（同源代码） | 同上 | 同上 | 当前值只是 10sp 小字，正是「看不到当前模型」要避免的 |

**选型（推荐）**：会话设置页内「Hero 卡 + 当前供应商展开 + 其余折叠 + 强度行内 chips + 即时生效」，不弹 sheet、不做第三层。
- 不用横向 provider chips（圆屏左右边缘是系统返回手势，横滑误触；供应商少，折叠更稳）；不用单一 segmented（各模型 efforts 0–7 档不等，≤3 档可一排 3 个等宽 48dp 胶囊，>3 档用 `FlowRow` 两行 chips；「模型默认」永远第一个）。
- 当前选择四重编码：进入页面自动滚到当前模型；选中行 = `AccentContainer` 底 + 左 4dp 色条 + 尾侧 24dp ✓ 圆 + 「当前」11sp。
- 即时生效：点模型先用当前合法 effort（不合法则 `""`=模型默认）发 `setSessionModel` 并乐观更新；该模型有 efforts 时行下展开 chips，再点 chip 二次发送；运行中加注「下次回复生效」。
- 长列表：当前供应商永远排第一并展开；其他折叠为一行 `供应商名 · N 个模型`，点击就地展开；当前供应商超过 5 个模型时其内部也可滚。

## 3. 参考项目对比与公开资料

### 3.1 cyuni1996/dsh-watch vs cyuni1996/chatgpt-watch

- 同源代码（Kotlin，单 `MainActivity.kt` 120–130KB，自绘 View）；模型页几乎相同（`drawModels()`）：`模型与思考` 单页、`跟随电脑`、模型列表、当前模型下 `思考强度`（`模型默认`+档位）、底部 `保存`；`selectedModel=""` 即跟随电脑；保存中 `modelsSaving` 禁用全部行并显示「正在保存…」，失败保留选择并 toast，成功 pop + toast；无模型/当前不可选各有 11sp 提示。→ **结构可借鉴，分组/一步生效/选中编码要超越。**
- chatgpt-watch 有 53 秒实机演示（[v0.13.0 watch-demo.html](https://github.com/cyuni1996/chatgpt-watch/releases/download/v0.13.0/watch-demo.html)）与 README 操作速查：底部细栏切换模型/强度、顶栏下滑看额度、发送↔停止、长按消息菜单；dsh-watch 有「饭碗」余额入口、表冠滚动、自动朗读、字号/色调/历史密度设置。
- 视觉上两者都靠全屏主题插画（WhaleTheme 深海鲸 / DragonTheme 银紫龙娘）+ 半透明卡片（见 `ui-refs/cyuni-dsh-watch-whale-chat.webp`、`cyuni-chatgpt-watch-poster.jpg`）。我们只借「自绘 glyph + 圆弦安全区 + 固定 composer + 发送↔停止」，**不借插画和玻璃卡片**——与「墨海」相反，且其当前模型只是 10sp 小字。
- [dsh-watch](https://github.com/cyuni1996/dsh-watch)、[chatgpt-watch](https://github.com/cyuni1996/chatgpt-watch)（均 MIT）；本机只读副本 `E:/肥鱼不乐园/reference-cyuni-dsh-watch/`、`reference-chatgpt-watch/`、`reference-wear-compose/`。

### 3.2 官方链接（可公开访问）与本地素材

- Apple：watchOS 设计基础 [Designing for watchOS](https://developer.apple.com/design/human-interface-guidelines/designing-for-watchos)、[Typography](https://developer.apple.com/design/human-interface-guidelines/typography)、[Materials](https://developer.apple.com/design/human-interface-guidelines/materials)、[watchOS 26 WWDC 文字稿](https://developer.apple.com/videos/play/wwdc2025/334/)。
- Google：[M3 watches](https://m3.material.io/foundations/watches)、[M3 Expressive for Wear OS](https://android-developers.googleblog.com/2025/08/introducing-material-3-expressive-for-wear-os.html)、[Wear 设计指南](https://developer.android.com/design/ui/wear/guides/get-started/apply)。
- Samsung：[One UI Watch 入口](https://developer.samsung.com/one-ui-watch)、[One UI 9 Watch Design Story](https://design.samsung.com/global/contents/view/one-ui-9-watch)、[One UI 8 Watch Design Story](https://design.samsung.com/global/contents/galaxy-watch-8/index.html)。
- 产品机制：[Claude 模型/effort/thinking 说明](https://support.claude.com/en/articles/8664678-change-the-model-effort-and-thinking-settings)；ChatGPT 帮助页（`help.openai.com/en/articles/20001354-choosing-a-model-in-chatgpt`，JS 页，仅引用要点）。
- 本地素材（`E:/肥鱼不乐园/ui-refs/`）：`samsung-oneui9-compass.jpg`、`samsung-oneui9-sleep.jpg`、`samsung-oneui9-responsive.webp`、`samsung-oneui9-circular-cards.webp`、`samsung-oneui8-ui.jpg`、`cyuni-chatgpt-watch-poster.jpg`、`cyuni-dsh-watch-whale-chat.webp`。Wear 官方博客配图（blogger CDN）本机直连超时、Apple HIG intro 图 404，未落地，链接见上。

## 4. 新主题 Token（「墨海」）

### 4.1 颜色（对比度为对 `#10151B` 或注明底色的实测值）

| Token | Hex | 用途 / 对比度 |
|---|---|---|
| `Bg` | `#05070A` | 页面底；`TextPrimary` 18.9:1 |
| `BgGlow` | `#0C1A22` | 可选：仅顶部 55% 半径的 8% 径向光；不需要就不用 |
| `Surface` | `#10151B` | 卡片底；`TextPrimary` 17.2:1 |
| `SurfaceRaised` | `#171E26` | 按钮、输入框、折叠行 |
| `SurfacePressed` | `#1D2630` | 按压/次级容器 |
| `Border` | `#232C35` | 1dp 低对比描边（仅外层卡片） |
| `BorderStrong` | `#33414D` | Hero 描边、聚焦 |
| `Accent` | `#7FD4FF` | 品牌/主操作/选中；对 `Bg` 12.3:1 |
| `AccentContainer` | `#12323F` | 选中底、用户气泡；`Accent` 字 8.2:1 |
| `AccentInk` | `#04222E` | 亮青实底上的文字/✓ |
| `Teal` | `#4FD8C0` | 运行中/成功；对 `Bg` 11.4:1 |
| `Amber` | `#FFC66D` | 审批；对 `AmberContainer` 10.2:1 |
| `AmberContainer` | `#2B2113` | 审批卡底 |
| `AmberBorder` | `#6A4E1F` | 审批卡描边 |
| `AmberInk` | `#1F1400` | 琥珀实底上的文字 11.7:1 |
| `Danger` | `#FF7B72` | 错误/拒绝；对 `Bg` 8.0:1 |
| `DangerContainer` | `#2A1415` | 错误卡底 |
| `TextPrimary` | `#F4F8FB` | 主文本 |
| `TextSecondary` | `#A9B8C4` | 次文本；对 `Surface` 9.0:1 |
| `TextMuted` | `#8394A3` | 辅助/标签；对 `Surface` 5.9:1 |
| `AgentBubble` | `#10151B` | 助手气泡（同 `Surface`，不另设色） |

规则：蓝=品牌与主交互；青=运行/成功；琥珀=审批；红=错误/拒绝。颜色不重复承担两种语义。

### 4.2 排版（字体用系统默认；provider/id 用 `FontFamily.Monospace`）

| Role | Size/Line | Weight | Tracking | 用途 |
|---|---|---|---|---|
| `ScreenTitle` | 22/28sp（首页）；18/24sp（二级页） | SemiBold | 0 | 首页「会话」22sp；带返回钮的二级页 18sp；英文模型名可 -0.2sp |
| `SectionTitle` | 17/22sp | SemiBold | +0.1sp | 分区标题、审批工具名 |
| `ModelHero` | 20/26sp | SemiBold | 0 | 当前模型显示名，最多 2 行 |
| `Body` | 15/21sp | Regular | +0.2sp | 消息正文、审批详情、设置说明 |
| `RowTitle` | 15/20sp | Medium | +0.1sp | 模型行、会话行、设置行标题 |
| `BodySmall` | 12/16sp | Medium | +0.4sp | 卡片副标题、说明 |
| `Label` | 11/14sp | Medium | +0.4sp | 状态胶囊、分组标签、行尾值 |
| `Mono` | 11/14sp | Regular | +0.3sp | provider / model id / 端点 |
| `Button` | 14/18sp | SemiBold | +0.2sp | 胶囊按钮文字 |
| `Micro` | 10/13sp | Medium | +0.3sp | 仅角标/计数/时间，不承载关键信息 |

### 4.3 形状、间距、触控

- 圆角：Hero 28dp；卡片 24dp；列表行 18dp；输入框 26dp（52dp 高的胶囊）；chips 24dp（48dp 高）；按钮/圆钮全圆（`CircleShape`）。
- 间距：4/6/8/10/12/16/20/24/28dp；屏幕侧边 24dp（沿用 `WatchMetrics.pageSide`，固定控件另加弦长 inset）；`TimeText` 下 8dp；内容宽约 178dp；卡片内边距 12×14dp；块间距 10dp。
- 触控：可点区最小 48dp；模型行 56dp，设置行 52dp，顶栏圆钮 44dp（主操作 48dp）；图标 20dp 线性、1.8dp 圆头；描边 1dp（选中 1.5dp），**不用阴影/elevation**。

### 4.4 动效（时长单位 ms；弹簧参数即 Compose `spring(dampingRatio, stiffness)`）

| 场景 | API | 参数 |
|---|---|---|
| 按压 | `collectIsPressedAsState` + `animateFloatAsState` + `graphicsLayer` | 0.97 缩放；`spring(0.6f, 800f)`，按下约 80ms |
| 颜色/选中 | `animateColorAsState` | `spring(1f, 1600f)`（effects；不要回弹） |
| 展开折叠 / 行高变化 | `animateContentSize` + `AnimatedVisibility` | `spring(0.8f, 380f)`；淡入 `tween(160)` |
| 页面切换（共享轴感） | `AnimatedContent` | 淡入 160ms + 纵向 8dp 位移；`spring(0.8f, 380f)`，总长 ≤220ms；不做大幅水平滑（与返回手势冲突） |
| 首屏入场 | `AnimatedVisibility`/逐项 `animateFloatAsState` | 最多 4 项，淡入 150ms + 上移 6dp，stagger 30ms，只首次 |
| 运行/加载 | `rememberInfiniteTransition` | 呼吸 alpha 0.4↔1（900ms）；骨架 shimmer 1200ms；仅 active 时组合 |
| 触觉 | `LocalHapticFeedback` / `LocalView.performHapticFeedback` | 选择 `CLOCK_TICK`；审批 `CONFIRM` / `REJECT`；不做全量点击震动 |

不变量：空闲页面 0 个无限动画；同一屏最多 1 个持续动画（运行点或骨架二选一）；时长不超过 220ms 的过渡优先。

## 5. 会话设置页信息架构（核心改造）

### 5.1 首屏线框（225.9dp 圆屏，示意层级）

```
00:26                    ← TimeText（系统固定）
(←)      会话设置           ← 44dp 返回钮居中标题 18sp
┌───────────────────────────┐  Hero：28dp 圆角，Accent 1dp 30% 描边
│ 当前模型            ● 在线 │  11sp Label + 11sp 状态（点+文字）
│ DeepSeek V4.1 Flash       │  20sp/26 SemiBold，最多 2 行
│ DeepSeek        [均衡 ▾]  │  provider 11sp Mono + 48dp 强度胶囊
│ 下次回复生效               │  仅 WORKING 时出现（11sp）
└───────────────────────────┘
▾ DeepSeek              4 个   ← 当前供应商默认展开，11sp
  ┌───────────────────────────┐
  │ DeepSeek V4.1 Flash  ✓当前 │  ← 选中：AccentContainer + 左 4dp 条 + 1.5dp 描边
  └───────────────────────────┘
   强度 [默认] [低] [均衡] [高]   ← 就地展开，48dp chips，FlowRow 换行
  □ DeepSeek R1           3 档
▸ 其他供应商 · 2 个模型        ← 折叠行 48dp；点开不跳页
  ...后续：置顶/停止生成、会话管理、连接设置
```

### 5.2 数据与交互规则

- Hero 数据与显示：`session.model` 为空 → 「跟随电脑（默认模型）」；`session.effort` 为空 → 胶囊显示「模型默认」或只显示 provider；Hero 永不因模型列表加载失败而消失（用 session 自带值）。行副标题只放 `provider` 或 `N 档强度`（**不再重复模型名**，现在 `group.name + " · 可选强度"` 是噪声）；模型名取 `m.name`（空则 `m.id`），最多 2 行省略，provider 1 行，id 不单独展示，`contentDescription` 拼全 `provider/model/effort`。
- 模型点击：立即 `onSetModel(provider, id, 若 effort 在新模型列表中则保留，否则 "")`；若 `efforts` 非空则在该行下展开 chips；若为空显示 11sp「该模型无需设置强度」。强度 chip：`默认` 映射 `""`；激活条件 `session.effort == value`，`默认` 在 `effort` 为空或不在列表时激活。chip 点击即 `onSetModel(provider, id, value)`。
- 强度语义标签沿用现有 `effortLabel`（关闭/低/均衡/高/更高/最高/极致），选中后在 Hero 下加一行 11sp 提示：`均衡 · 平衡质量与速度`（低=快、省额度；高=复杂任务；更高/最高/极致=更慢更贵）。
- 选中反馈：先乐观更新本地选中态（不等待回包），160ms 内色块+✓ 到位并 `CLOCK_TICK`；服务端回包后以 session 为准；失败回滚 + 内联错误卡 + 「重试」。运行中切换只提示「下次回复生效」。
- 不设「保存」按钮；返回聊天页时模型胶囊已是最新值。折叠状态用 `remember(session.id)`，进入时展开当前供应商、`scrollToItem` 当前模型。

### 5.3 状态设计（必须各出一张真机截图）

- **加载**：Hero 保留当前值；模型区 3 条 56dp 骨架（`Surface`，shimmer 1200ms）；不在屏幕中央放 spinner。
- **失败**：列表区换成内联卡（`DangerContainer` + 1dp `Danger` 30% 边）：`读取模型失败` 12sp + 原因 11sp（≤2 行）+ 48dp「重试」胶囊；不弹连续 toast。
- **离线**：Hero 副标题「离线 · 显示上次选择」；有缓存则列表 `alpha 0.45` 且不可点，顶部 48dp 胶囊「连接后可切换」→ 连接设置；无缓存则列表区只显示 11sp「离线，暂无本机缓存模型」。
- **空**：48dp 自绘图标（空心圆+斜线）+「电脑端没有可用模型」12sp +「重新读取」48dp 胶囊；不显示空白区。
- **当前不可选**：Hero 正常显示，下方 11sp `Amber`「当前模型不在可用列表」；列表不预选；不自动改会话。
- **保存中**：该行 ✓ 换 16dp 环形进度，行仍可读，禁止重复提交同一模型。

## 6. Home / 聊天 / 全局设置 / 审批页

### 6.1 Home

- 背景：纯 `Bg`；删除 `DeepSeaBackground` 的波纹、60 刻度、四象限金线与右侧青光（最多保留 8% `BgGlow`）。
- 顶栏：`TimeText` → 8dp → 居中「会话」22sp SemiBold；状态胶囊 `● 已连接` 11sp（6dp 绿点 + 文字，不只靠颜色）+ RTT 11sp Mono；去掉现在胶囊的双层描边。
- 主操作「说句话」：48dp 高、宽 ≤176dp 的胶囊/卡（24dp 圆角）；左侧 36dp 麦克风圆（`Accent` 15% 底 + `Accent` 图标）；标题 15sp SemiBold、副标 11sp「点按即说 · 不常驻」；去掉 22dp 大圆角 + 亮青 1dp 描边（现在视觉最重）。
- 次操作：「新建」「设置」各 48dp 高、间距 8dp、24dp 圆角；图标 18dp + 14sp Medium；「新建」用 `SurfaceRaised` + `Accent` 文字；禁止第三个并排按钮。
- 工作区：标题 11sp Label + 计数 11sp；会话行 56dp/18dp 圆角，标题 15sp Medium 单行、副标 11sp `TextMuted`、状态 6dp 点 + 文案；未选中行只用 `Surface`，不加描边。
- 审批横幅：`AmberContainer`/`AmberBorder`，56dp 高、18dp 圆角，20dp 图标 +「需要你确认」13sp Medium + 数量；点进审批页。

### 6.2 聊天页

- 顶栏：返回/设置 44dp 圆钮（`SurfaceRaised` 实底，不透明）；标题留在滚动内容里，保持 docs/49「无顶部黑块」。
- 消息：正文 15/21sp（现在 13sp 偏小）；用户气泡 `AccentContainer` 右对齐、右下 6dp 角；助手气泡 `AgentBubble` 左对齐、左下 6dp 角；其余角 20dp；最大宽 176dp；系统消息 12sp `TextSecondary` 无气泡；不加阴影/渐变。
- 活动卡：12sp 标题（`正在执行 ops_bash · 8 步`）+ 11sp 当前步骤；默认 1 行、点开 ≤4 行；运行中 6dp `Teal` 呼吸点（900ms）。
- Composer：52dp 高胶囊（`SurfaceRaised`），文字 15sp；右侧 44dp 圆钮三态：麦克风（空闲）/ 发送（有字）/ 停止（运行中，`Danger` 15% 底 + `Danger` 图标）；同一时刻只显示一个。
- **模型胶囊（新增）**：composer 上方 6dp、外层 48dp 触控、内层 32dp 药丸：`Flash · 均衡 ▾` 11sp Medium，`Accent` 文字 + `AccentContainer` 底；点击直达模型区（聚焦当前供应商）。审批横幅（WAITING_APPROVAL）替换模型胶囊那一行（避免堆叠），点进审批详情。

### 6.3 全局设置

- 首屏：`TimeText` 下 8dp，标题 18sp SemiBold，返回 44dp。
- 第一张卡：连接状态（8dp 点 +「在线」15sp SemiBold + 端点 11sp Mono ≤2 行 + RTT/重连/上次在线 11sp）。
- 行项目：52dp 高、24dp 圆角、左 36dp 图标容器、标题 15sp Medium、行尾当前值 11sp `TextMuted` + 16dp chevron；一行一个可点区。
- 危险操作（断开）：独立分组，`Danger` 文字按钮；二次点按 3 秒内有效并 `REJECT` 触觉；不用大实底红按钮。能力/诊断降级到「关于与诊断」二级页，不在首屏堆 10–12sp 多行长文本。

### 6.4 审批页

- 顶部 9dp `Amber` 点 +「需要你确认」11sp Label（`Amber`）；工具名 15sp SemiBold；summary 15sp；detail 12sp 可滚（代码/参数 `Mono` 11sp，>6 行折叠）。
- 动作：`允许一次`（52dp，`Amber` 实底、`AmberInk` 文字，圆角 26dp）在上；`拒绝`（52dp，`SurfaceRaised` 底 + `Danger` 文字）在下；间距 8dp；没有第三个按钮。
- 全页唯一允许大面积琥珀的页面；其他页面 Amber ≤5% 面积；绝不用红色表示「允许」；操作后 160ms 收起 + `CONFIRM` / `REJECT` 触觉。

## 7. M2 1.4.0 可落地组件与动画（已核对 AAR）

- **可用**：`ScalingLazyColumn`/`ScalingLazyListState`、`TimeText`、`PositionIndicator`（`PositionIndicatorKt`）、`SwipeToDismissBox`、`Chip`/`CompactChip`/`ToggleChip`（52/48dp）、`Button`（52dp）。
- **不可用**：`material3` 全部（`ScreenScaffold`/`AppCard`/`EdgeButton`/`TitleCard`）、`TransformingLazyColumn`（foundation 1.4.0 `jar tf` 无此类）、M3 专属的 `MotionScheme`/`MaterialExpressiveTheme`（Wear M2 自己的 `MaterialTheme` 可用）。

| 需求 | 1.4.0 落地方式 |
|---|---|
| 设置/模型列表 | `ScalingLazyColumn` + 外层 `Box` 的 `PositionIndicator(state)`；行高固定 56dp 时 `autoCentering = null`；`contentPadding` 用 `WatchMetrics.pageSide`；进入时 `scrollToItem(当前模型 index)` |
| 卡片 | `clip(RoundedCornerShape(24.dp)).background(Surface).border(1.dp, Border, shape)`；Hero 28dp；不用 elevation/shadow |
| 选中模型/强度 | `selectable(selected, role = Role.RadioButton, interactionSource)` + `animateColorAsState`；语义补 `stateDescription = "当前"` |
| 展开/折叠 | 状态用 `mutableStateMapOf<String, Boolean>()`；`AnimatedVisibility(enter = fadeIn(tween(160)) + expandVertically(spring(0.8f, 380f)), exit = fadeOut(tween(120)) + shrinkVertically())`，或 item 内 `animateContentSize(spring(0.8f, 380f))` |
| 列表状态切换 | `AnimatedContent(targetState = modelsState)` 或 `Crossfade(180ms)`；骨架/失败/离线/空四态切换不改变 Hero |
| 按压 | `val pressed by interactionSource.collectIsPressedAsState()`；`animateFloatAsState(if (pressed) 0.97f else 1f, spring(0.6f, 800f))` + `graphicsLayer { scaleX = it; scaleY = it }` |
| 触觉 | `LocalHapticFeedback.current.performHapticFeedback(HapticFeedbackType.LongPress)` 兜底；`LocalView.current.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)` 做选择；审批用 `CONFIRM`/`REJECT`（API 30+） |
| 持续动画 | `rememberInfiniteTransition` 只在 loading/running 分支组合；shimmer 用 `animateColorAsState` 或 `infiniteRepeatable(tween(1200))` |
| 模型胶囊 | 外层 48dp `Box`，内层 `clip(CircleShape).background(AccentContainer).clickable(interactionSource, indication = null)`；图标/箭头自绘 glyph |
| 多行 chips | `FlowRow(horizontalArrangement = spacedBy(8.dp), verticalArrangement = spacedBy(8.dp))`（foundation 1.7，`@OptIn(ExperimentalLayoutApi::class)`）；不想加 opt-in 就按 3 个一行手动 `chunked(3)` 画 Row |
| 文本 | `Text(fontSize, lineHeight, letterSpacing, fontWeight, fontFamily)`；provider/id 用 `FontFamily.Monospace`；不引入新字体文件 |

不要：不引入 `material3`（离线缓存没有，见 docs/48 §4）；不给 `ScalingLazyColumn` 每个 item 写死 padding；不用 `androidx.compose.foundation.lazy.LazyColumn`（无圆屏缩放/表冠适配）。

## 8. 验收清单（真机 480×480）

- [ ] 会话设置进入：`TimeText` 不压字；44dp 返回钮完整在圆内；Hero 的模型显示名完整（≤2 行）+ provider + 强度胶囊 + 在线点；首屏至少再露出当前供应商 1 行模型。
- [ ] 当前模型行四重编码齐全；点选 200ms 内出现反馈 + `CLOCK_TICK`；失败可回滚并重试。
- [ ] 全部可点区域 ≥48dp；正文 ≥15sp；标签 ≥11sp；`TextMuted` on `Surface` ≥4.5:1（本 token 5.9:1）。
- [ ] 加载/失败/离线/空/当前不可选五态各有 UI；离线时没有任何可点的模型行。
- [ ] 聊天页不进设置就能看到当前模型+强度；一次点击到模型区；运行中显示「下次回复生效」。
- [ ] 空闲页面无持续动画；无 >2 个并排文字按钮；审批页之外 Amber 面积 ≤5%。
- [ ] 不新增依赖；`./gradlew :app:assembleDebug` 通过（本文件不改代码，真机验收由实现轮完成）。
