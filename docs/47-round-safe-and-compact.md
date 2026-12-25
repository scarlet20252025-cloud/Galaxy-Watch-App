# 圆屏安全区（原型表盘基准）与信息区压缩（2026-12-26 00:33）

用户反馈：
1. 「你都没按原型表盘基准设计。按键都被挡住了」——之前按 480×480 矩形排布，左上返回、
   右上设置、底部 composer 的圆角都在圆形屏幕之外，被表圈/物理边框挡住。
2. 「现在这样被遮挡的又太多了，中间真正能显示信息的地方少之又少」——修完安全区后
   顶部时钟+大按钮+模型 footer 把中间消息区压到只剩约 180px。

## 1. 移植 DSH Watch 的圆屏布局基准（`ui/WatchMetrics.kt`）

逐行对照 `reference-cyuni-dsh-watch/WatchLayout.kt`：
- 物理屏幕 `480×480`，`wm density = 340`（density 2.125 → 225.9dp），`FLAG_ROUND`。
- `scale = (width/240).coerceIn(0.8, 1.3)`；`radius = min(w,h)/2 - 4dp`（本机约 108.9dp）。
- `button = max(34dp*scale, 34dp)`（DSH Watch 36dp，这里用 34dp 再省 4px 高）。
- `headerTop`：解圆方程 `y = h/2 - sqrt(r² - (button+24dp)²)`，本机约 19dp；
- `headerInset`：
  `circleInset = w/2 - sqrt((r-button/2)² - (headerTop+button/2-h/2)²) - button/2`，
  再与 `insetForBand(headerTop, headerTop+button) - 10dp` 取大 → 约 49dp；
  这样**顶栏左右两个圆按钮的整个绘制圆都在屏幕圆内**，不会顶到表圈。
- `composerWidth = min(176dp, w - 2*insetForBand(inputBottom-inputHeight, inputBottom))`；
  本机约 158~168dp（之前直接 fillMaxWidth 的 424px 圆角被切掉）。
- `chatBottom=6dp`、`gap=1dp`，输入条宽度/高度按圆弦长限制；麦克风/发送按钮缩到 28dp，
  整个输入胶囊在圆内。
- `pageSide=24dp`、`pageTop=headerTop`、`pageBottom=24dp`（设置页等页面使用）。

时间显示：`TimeText` 固定在屏幕顶部居中（约 0–16dp），顶栏从 19dp 开始，二者不重叠。
首页/会话详情/设置页统一使用这套 metrics，不再各自写 `padding(10dp/20dp)`。

## 2. 释放中间信息区

之前固定占用：
- 顶栏：top 20dp + 按钮 36dp = 56dp → 约 119px
- 底部：composer 36dp + 模型 footer 36dp + bottom 7dp = 79dp → 约 168px
- 中间只剩约 180px（38%）。

本轮改成：
1. **移除会话页的模型 footer**：它占 36dp 高，并且把输入框顶到 y≈182dp，迫使宽度收窄。
   模型名不再在消息页常驻（设置/能力面板保留信息）；输入框直接落在屏幕底部圆弦内。
2. 顶栏按钮 36→34dp，top 20→19dp，顶栏总高约 53dp（113px）；
3. composer 缩成 34dp 输入条 + 1dp 间距 + 6dp 底边距 ≈ 41dp（87px）；
4. 中间聊天区从 180px 增至约 **280px（58%）**，且全部为消息/步骤内容。

## 3. 步骤卡默认折叠

- `LiveActivityCard` 头部一行显示：状态点 + activity（如「正在执行 job_output」）+ `N 步 ▾`；
- **默认只显示最新 1 条工具步骤**（当前正在跑的或最后完成的），点头部展开到 4 条（`▴`），
  再点折叠；每条仍可单独点开看 detail；
- 这样处理任务时消息气泡仍占主要面积，状态和当前步骤一眼可见，完整步骤一按展开。
- 卡片 `padding vertical=5dp`、步骤行 `vertical=1dp`，静态绘制无动画。

## 4. 真机验证（SM-L310，2026-12-26 00:33，最新 APK）

- 会话详情截图 `docs/data/screenshot-round-safe-detail-20261226.png`：
  - 顶部圆按钮（返回/设置）完全在圆内，标题「RCV变声…」、状态「执行中」；
  - 消息区显示思考/工具摘要 + 气泡 +「工具：ops_bash · 联网 · job_output」；
  - 活动卡折叠态：`● 正在执行 job_output   8 步 ▾` + 一行 `◌ job_output {"job_id":"bash-70fc1…`；
  - 底部 composer 输入条 + 麦克风 + 停止按钮完整可见，未被圆边裁切；
  - 中间信息区约 58% 屏幕高度。
- 首页截图 `docs/data/screenshot-round-safe-home-20261226.png`：
  - 加号/设置圆按钮在圆内，标题「会话」+「8 会话」不再折行；
  - 状态胶囊、「说句话」卡、首张会话卡完整；时钟不压顶栏。
- 编译：`:app:assembleDebug` 成功；安装成功。

## 5. 与原型（DSH Watch）的对照结论

- 本轮真正按它的 `WatchLayout` 做了「圆形弦长约束」，而不是只缩 padding；
- 不同点：DSH Watch 固定底部保留模型/思考强度一行（36dp 触摸区）；我们为了信息区把模型行
  移到设置/能力页，会话页只保留输入条；这是针对用户「中间区域太小」的取舍。
- 仍可继续：若你觉得标题被截断太多，可把标题放到可滚动内容顶部（固定顶栏只留按钮），
  或在表盘上方留一行显示完整标题；需要你确认后我再改。


## 6. 修复：底部输入框仍被表圈遮挡（2026-12-26 00:38）

上一版去掉模型 footer 后，`WatchMetrics` 仍用
`inputBottom = h - chatBottom - inputHeight` 计算 composer 宽度（把 inputHeight 又扣了一次），
但实际布局把输入条放在了「距底部 1dp」的位置。结果：按 y≈186dp 圆弦算出的宽度被放到 y≈224dp 处，
底部两个圆角落在圆外，物理表圈正好挡住输入框和麦克风/发送按钮。

修正：
- `bottomGap = sz(40dp)`（本机约 37.6dp），`inputBottom = h - bottomGap`，按真实 band
  `[inputBottom-inputHeight, inputBottom]` 的圆弦重新计算 `composerWidth`（约 157dp≈334px）；
- 布局 `padding(bottom = bottomGap)`，让输入条真实落在 y≈158–192dp；
- 输入条下方保留约 40dp 的弧形空区（对应 DSH Watch 底部模型栏+边距的等效安全高度），
  不再用 1dp 把输入条顶到圆底。

真机验证（`docs/data/screenshot-round-safe-composer-20261226.png`）：
- 输入胶囊完整显示在圆内（约 y=333–404px），左侧「发消息…」、麦克风、停止按钮均可点，
  底部留有约 76px 到圆边；UI dump 输入条 clickable 边界 y=311–413 全部在圆内；
- 会话页中部仍约 250px 显示消息 + 思考/工具摘要 + 折叠步骤卡，无遮挡。
