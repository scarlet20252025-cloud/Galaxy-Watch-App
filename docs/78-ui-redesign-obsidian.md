# WatchAgent 视觉重做「墨海 / Obsidian Glacier」与会话设置模型选择器（2026-12-26）

## 方向

- 受众：每天在 480×480 圆屏上查看/控制 DSH 会话的人；首屏必须 2 秒内回答「现在连上了吗、在跑什么、当前用哪个模型」。
- 调性：**近黑 OLED + 分层石墨表面 + 单一冰川蓝强调色 + 琥珀只给审批**；参考 One UI Watch 9 的「纯黑 + 超大数字 + 一根弧线」、Apple HIG 的「背景服务内容」、Wear OS M3 Expressive 的弹簧反馈。
- 唯一记忆点：会话设置页的 **当前模型 Hero 卡** + 模型行左 4dp 强调条/✓/「当前使用」四重选中编码。
- 模式：operate（工具型紧凑布局），不是展示页。

## Token（`WatchTheme.kt` / `DeepSeaUi.kt`）

| 角色 | 值 |
|---|---|
| Background / End | `#05070A` / `#0B1118` |
| Surface / Raised / Border | `#11161D` / `#1A222D` / `#2A3542` |
| Accent / AccentDim | `#7DD3FC` / `#0E3247` |
| Green / Amber / Danger | `#4FE0B5` / `#F7C56B` / `#FF8580` |
| TextPrimary / Secondary / Muted | `#F6FAFD` / `#BECAD6` / `#8D9CAB` |

- 背景只保留近黑渐变 + 一处右上冷青光晕 + 左下极淡暖光 + 极细表圈环/4 个金色刻度；删除旧版鲸尾弧线/三条波浪/60 刻度。
- 顶栏圆形按钮统一 **44dp 触控**、圆面 + 1dp 描边 + **按压缩放 0.88（120ms）**；`PillButton` 按压 0.94、22dp 胶囊、1dp 高光描边；`RoundMicButton` 同样 44dp。
- 全局 `SettingsScreen` 增加 `SectionLabel`（连接状态/连接通道/公网配对/语音通道/语音唤醒/诊断），卡片圆角 18–22dp、弱化边框。
- Home「说句话」卡改为冷青渐变卡片，副标题缩短避免在 226dp 圆屏换行。

## 会话设置页信息架构（`SessionSettingsScreen` 重写）

1. **顶栏**：返回 44dp · 标题「会话设置」18sp SemiBold · 说话 44dp。
2. **上下文**：会话标题 15sp 单行 + 工作区/状态两个小 chip（TagChip）。
3. **当前模型 Hero**（首屏可见）：
   - 在线状态圆点 +「当前模型」+ 右侧「思考 · 最高」；
   - 模型名 15sp SemiBold（长 id 自动两行，完整显示 `deepseek-v4.1-flash-1214`）；
   - provider 显示名（如「阿里云大肥鱼」），不再显示裸 provider id。
4. **切换模型**（首屏底部可见标题，向下滚动即列表）：
   - 标题行显示「N 个」（本机 28 个 provider / 162 个模型）；
   - **当前 provider 始终排序第一并默认展开**，其他 provider 是 46dp 折叠行（名称 + 模型数 + 旋转箭头）；点开时手风琴切换；
   - 模型行 48dp：选中项 **暗青底 + 强调色描边 + 左 4dp 色条 + 右侧圆形 ✓ +「当前使用 · 点按调整强度」**；
   - 点有强度档位的模型 → 在该模型正下方就地展开强度 chips（**每行最多 3 个等宽 42dp 胶囊，最多两行**，不横向滚动，避免圆屏边缘返回手势误触）；点强度即调用 `onSetModel`（无保存按钮、无第三层跳页）；
   - 当前模型的强度 chips 常驻展开（改强度一步完成）；点其它模型则先展开该模型的强度再切换，语义明确；
   - 空/离线/加载态：卡片显示「未连接电脑 / 正在读取模型列表… / 轻点加载」并可点按重试。
5. **会话管理**分组：重命名、置顶/取消置顶、归档/恢复归档、复制会话 ID、连接与配对设置；统一 48dp 行 + 26dp 圆形图标 + 右箭头；重命名就地展开输入框；停止生成作为危险态独立按钮。
6. 选中/展开/图标全部用 `animateColorAsState`/`animateFloatAsState`（180–200ms）。

## 顺带修复

- 详情页空会话标题被顶部按钮遮挡：根因是 `LazyColumn.scrollToItem(0)` 忽略 `contentPadding`，把唯一标题项拖到屏幕最上；现在**只在 `totalItemsCount > 1` 时自动滚底**，空会话首项落在 `contentPadding` 之下。
- `WatchMetrics.headerButton` 40→44dp，圆屏函数重新计算 `headerTop`/`headerInset`，顶栏按钮更易点按且不压表圈。
- 首页会话行显示模型名（`deepseek-v4.1-flash-1214`）。

## 素材与调研

- 设计调研：`docs/77-ui-redesign-research.md`（249 行：One UI Watch 9 / Apple HIG / M3 Expressive 原则、模型选择器对比、token、五态、10 个官方来源）。
- 参考图 7 张在仓库外 `E:/肥鱼不乐园/ui-refs/`（One UI 9 指南针/睡眠表盘/响应式动图/圆形卡片、One UI 8 UI、WatchChat 海报、DSH Watch 鲸鱼插画）；未塞进 Git 以免增加 13MB 体积。

## 真机截图

- 首页：`docs/data/screenshot-ui-home-obsidian-20261226.png`
- 会话详情：`docs/data/screenshot-ui-detail-obsidian-20261226.png`
- 会话设置首屏（当前模型 Hero 完整可见）：`docs/data/screenshot-ui-session-settings-obsidian-20261226.png`
- 模型列表（当前 provider 展开、选中 deepseek-v4.1-flash-1214、强度 chips）：`docs/data/screenshot-ui-models-obsidian-20261226.png`

验证：`:app:assembleDebug` 成功（BUILD SUCCESSFUL）；ADB 安装成功；`uiautomator` 文本确认首屏含「当前模型 / 思考 · 最高 / deepseek-v4.1-flash-1214」，滚动后含「切换模型 / 162 个 / 阿里云大肥鱼 / 当前 / 2 个模型 / qwen4-max / deepseek-v4.1-flash-1214 / 当前使用 · 点按调整强度 / 思考强度」。

## 后续

- 聊天页可再加一枚常驻「模型 · 强度」胶囊直达模型区（调研建议 #5）；页面级共享轴转场（AnimatedContent）尚未加，当前动效集中在按钮按压、选中色、箭头旋转与既有聚焦缩放/语音 Orb。
- 162 个模型的 provider 折叠仍靠滚动找；后续可加 provider 搜索/最近使用置顶。
