# WatchAgent 思考过程默认折叠 + 顶栏/输入条透明化（2026-12-29）

## 需求

- 思考过程（`thinking`）与工具步骤默认不要全部展开，要像 DSH 一样默认折叠。
- 会话页顶部返回/助手/设置按钮与底部输入条必须保持透明，不能把中间的消息阅读区裁成一条窄带或遮挡信息。

## 修复

### 1. 思考过程与步骤默认折叠、按轮合并

- `AgentApp.kt` 新增 `collapseProcessMessages(messages, sessionId)`：
  - 同一轮里 `text` 为空的中间 assistant 消息（纯 thinking / 工具占位）不再各自显示为卡片，合并成一个合成过程消息；最终回答消息的 `thinking/tools` 也并入同一个折叠块。
  - 过程块默认只有一行：`💭 思考过程 · 🔧 N 个工具 ▾`，**不显示思考正文，也不展示工具名列表**。
  - 点击该一行才展开：显示合并后的思考文本（多个片段用空行分隔）与 `工具：a · b · c`；再点收起。
  - 没有正文也没有思考/工具的 assistant 空占位不渲染，避免流式过程中堆叠空白卡片。
- `LiveActivityCard` 维持单行折叠（活动状态 + `N 步 ▾`），步骤明细默认不显示，点开才展开最近 3 步。
- 真实会话验证：
  - 默认：UI 树只有 `💭 思考过程 · 🔧 4 个工具 ▾`、`正在执行 ops_bash`、`8 步 ▾` 等折叠行，没有思考正文或工具名。
  - 点击折叠行：标题变为 `▴`，展开思考正文与工具行（`docs/data/watchagent-fold-expanded-20261229.png`）。

### 2. 透明控件与全高滚动区（纠正回滚）

之前为了“避免输入条压住气泡”把 `LazyColumn` 裁成顶栏之下、输入条之上的中间窄条，导致按钮/输入区看起来像不透明挡板并压缩阅读区；本次按用户要求恢复此前约定：

- `LazyColumn` 恢复 `fillMaxSize` 全高滚动；用 `contentPadding(top = headerTop + headerButton + 2dp, bottom = bottomOverlay + 4dp)` 保证首尾可达，消息在滚动时可从透明控件下方穿过。
- `RoundIconButton`（会话顶栏返回/助手/设置，全局）：背景 `Surface.copy(alpha = 0.06f)`（禁用 0.08），边框 `1.5dp`、`Ink.copy(alpha = 0.72f)`。
- 会话页「助手」胶囊：背景 alpha 0.06、边框 1.5dp/0.72。
- 输入条：背景 `Surface.copy(alpha = 0.10f)`（之前 0.35）；保留 2dp 边框与紧凑高度，不再遮挡中间消息。
- 仍不恢复顶部白色 scrim/标题条；TimeText 保持透明黑字。

## 验证

- 真机 SM-L310（480×480）安装 debug APK：
  - 默认截图：`docs/data/watchagent-fold-default-20261229.png`
  - 点击展开截图：`docs/data/watchagent-fold-expanded-20261229.png`
- 展开/收起由 UI 树确认：折叠时只有 `💭 思考过程 · 🔧 N 个工具 ▾`；点击后标题为 `▴` 并出现思考文本与工具名称。

## 涉及文件

- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt`
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/DeepSeaUi.kt`
