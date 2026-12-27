# 液银章（Liquid Chrome）主题落地与真机排版迭代（2026-12-27）

用户从 `E:/肥鱼不乐园/ui-learning/templates/liquid-chrome`（液银章，04）选定主题，
要求应用到 WatchAgent 除语音助手浮窗外所有页面，并反复强调排版与图层质量：
图标用素材库、气泡半透明、去掉挡视线的模型胶囊、透明层不要翻动时遮住上层内容。

## 1. 主题与组件

- `WatchTheme.kt`：亮银底（#F7F7FA→#C4C4CF）、墨黑文字/描边、虹彩强调
  （紫 #7B61FF / 青 #2FE6D6 / 粉 #FF6FD8 / 琥珀 #FFC24B）；`holoBrush`、`backgroundBrush()`。
- `DeepSeaUi.kt`：
  - `LiquidChromeBackground`（银渐变 + 四角虹彩 blob + 拉丝高光 + 细外圈）；
  - `Modifier.hardShadow(radius)` 墨黑硬投影（仅用于卡片/按钮，不再用于消息气泡）；
  - `WatchTimeText`：亮底黑字，去掉深色底板；
  - `RoundIconButton` / `RoundMicButton`：白底 2dp 黑边 + 硬投影。
- **图标改用 Material Icons Extended（Rounded）**：
  `watch-app/app/build.gradle.kts` 新增 `androidx.compose.material:material-icons-extended`
  （Compose BOM 2024.12.01 管理版本）。`GlyphIcon(name, …)` 保留旧名称分发到
  `Icons.Rounded.*`：gear→Settings、refresh→Refresh、add→Add、back→ArrowBack、
  send→Send、mic→Mic、stop→Stop、check→Check、orb→AutoAwesome、copy→ContentCopy、
  edit→Edit、pin/pin_off→PushPin、archive/unarchive→Archive/Unarchive、
  down/up→ExpandMore/ExpandLess、chevron_right→ChevronRight。
  旧手绘 Canvas 实现改名为 `HandDrawnGlyphIcon` 仅作参考，不再被 UI 引用。

## 2. 按用户真机反馈修复的排版/图层问题

| 问题 | 处理 |
|---|---|
| 首页语音卡提示折行、`2 项待审批 · 说“允许”` 挤成两行 | 文案缩短为 `N 项待审批` / `N 个任务运行中` / `语音 · 审批 · 设置`，`maxLines=1` + Ellipsis |
| 顶部时间与滚动内容重叠、半透明渐隐层看起来遮住内容 | 首页/设置/会话设置/关于与诊断/审批列表/审批详情：列表整体下移 26dp 并在该处裁切，
不再叠加顶部渐隐层；内容不会滚到时钟下面 |
| 连接文案重复：`已连接 · 已连接网关` | 新增 `connectionLine()`：`statusLine` 已以 `connection.label` 开头时不再重复前缀；
首页、设置、诊断、复制诊断文本统一使用 |
| 设置/诊断页 RTT 行折行难看 | 拆成两行：`RTT … · 重连 N 次` 与 `上次在线 HH:mm:ss`（各自一行） |
| 诊断页标题与两侧圆按钮挤压 | 标题 15sp→14sp、Row 左右 padding 12dp→8dp、letterSpacing -0.5 |
| 会话设置标题紧贴麦克风按钮 | `会话设置` 19sp→17sp，标题与两侧 44dp 按钮留出间距 |
| 会话详情中间常驻“模型 · 默认模型”胶囊挡视线 | **移除该常驻模型胶囊**；会话详情只保留待审批胶囊（有审批时）；
模型/思考强度进入齿轮 → 会话设置 |
| “回到最新消息”横幅挡在对话中央 | 改为右下角 36dp 圆形悬浮按钮（Material ExpandMore 图标，硬投影）；
有待审批胶囊时隐藏，避免同区重叠 |
| 主动提示横幅盖住输入框/审批按钮 | `Screen.SessionDetail` 与 `Screen.ApprovalDetail` 下不显示全局主动横幅
（详情页已有待审批胶囊/审批界面） |
| 消息气泡白底黑边有错位角、太实 | 去掉气泡 `hardShadow`；统一 18dp 圆角；助手气泡
`#F7F7FA` alpha 0.72，用户气泡虹彩渐变 alpha 0.72（0xB8）；保留 2dp 黑边 |
| 页面切换时两个透明页面同时叠在一起 | `AnimatedContent` 改为“旧页面 90ms 淡出 → 新页面延迟 110ms 淡入”的顺序淡入淡出，
不再叠加滑动 |
| 底部半透明渐隐层翻动时盖住消息 | 删除对话页底部渐隐 Box；输入条背景改半透明（Surface alpha 0.88） |
| 审批详情摘要把 IP 末尾折成孤立的 `357` | 摘要最后一段超过 14 字符时，在最后一个空格拆成两行：
正文 18sp + 末段（IP/路径）14sp，均 ExtraBold |

## 3. 工作区数据来源

- 首页工作区**只来自网关同步的 DSH 会话/工作区**（每行显示 `session.workspace`）。
  真机改用连到当前 DSH 的真实网关（中继 19390 + 本机 8765 + Hub）后，
  首页显示 `工作区 · 肥鱼不乐园` 等真实 DSH 工作区，不再出现 mock 网关的
  `watch-gateway / voice-poc / watch-face` 等手表侧独立数据。
- `AgentRuntime` 仍使用 `AgentStore(useMockInitially = false)`，断连时不会灌入 MockData。
- 折叠功能保留：标题行整行可点，状态持久化到 `collapsed_workspaces`；右箭头旋转动效保留。

## 4. 真机验证（SM-L310，192.168.137.184:44229）

真实 DSH 网关链路（中继 19390 + 本机 8765 + Hub 10020）截图：

- `docs/data/liquid-home-real-dsh.png`：首页（连接成功后）——时间下方不再压字；
  “会话”+虹彩点、单行连接胶囊、黑底语音卡（Material Mic/ChevronRight）、
  “新建/设置”按钮（Add/Settings 图标）。
- `docs/data/liquid-home-workspaces.png`：滚动到工作区——`工作区 · 肥鱼不乐园` 分组、
  真实 DSH 会话卡片，顶部内容在 26dp 处裁切而非压住时钟。
- `docs/data/liquid-settings.png`：设置首屏——Material 图标、去重后的连接文案、
  RTT/上次在线两行。
- `docs/data/liquid-session-settings.png`：会话设置——当前模型 Hero、`deepseek-v4.1-flash-1214`、
  思考·高、工作区标签。
- `docs/data/liquid-models.png`：真实模型列表 162 个、阿里云大肥鱼（当前）、qwen4-max。
- `docs/data/liquid-detail.png` / `liquid-detail-older.png`：对话页——无模型胶囊、
  消息半透明无硬影、右下回最新圆钮、图标为 Material。
- `docs/data/liquid-approvals.png` / `liquid-approval-detail.png`：mock 8770 审批列表（3 条）与详情。

构建：`watch-app` 下 `gradle assembleDebug` → BUILD SUCCESSFUL（两次增量）；`adb install -r` Success。

## 5. 仍待留意

- 真机最终测试状态需恢复：端点 `wss://39.108.93.52:10020/ws/agent`、移除 `adb reverse tcp:8765`、
  停止测试用 mock 网关 8770、恢复屏幕超时；本地真实中继/网关若不再需要则停止。
- 语音助手浮窗（`VoiceOrbView`/`VoiceOverlayController`）本轮未改动，保持原样。

## 6. 用户反馈后的第二轮阅读区/图层调整（2026-12-27 01:0x）

用户真机反馈：上下留白太多、输出窗口太小太窄；“上面返回、助手、设置那栏别搞白边遮挡，
同样控件也要半透明”；“半透明没搞好，上下完全把中间面板挡住，按钮还变灰”。

- 顶栏按钮：`WatchMetrics.headerButton` 44dp→34dp、`headerTop` 按圆弦重算（约 22dp），
  助手胶囊 28dp→26dp、宽 54–62dp，字号 11sp；`RoundIconButton` 移除黑色硬投影，
  填充改为 `Surface` alpha 0.18（不再出现灰按钮）；会话页助手胶囊同样 alpha 0.18。
- 输入条：`composerPad` 6dp、`composerFieldMin` 21dp，单行高度约 30dp；背景 alpha 0.35；
  对话页底部不再裁剪，内容可滚动到输入条下方。
- 阅读区：取消“固定裁剪的中间视口”，`LazyColumn` 恢复全屏高度，仅用 contentPadding
  让首尾消息避开顶底控件；消息内容可从透明控件下方穿过。
- 消息气泡：宽度上限 190→206dp、列表水平 padding 14→8dp、气泡内边距 11×8→10×6dp、
  行高 20→19sp；去掉每条上方的“Agent · 时间”标签（省一行高度）；
  `edgeScale` 由 0.78–1.0/alpha 0.38–1.0 收敛为 0.92–1.0/alpha 0.72–1.0；
  消息间距 8→5dp；底部 contentPadding 由 `composerHeight+44dp` 减为 `+8dp`。
- 这一轮结果见 `docs/data/liquid-detail-final.png`（整屏阅读、透明顶栏按钮）。


## 7. 第三轮：应用封面、顶部透明与底部裁切（2026-12-27 16:2x）

用户反馈：WatchAgent 的软件封面（启动图标/封面）也要按液银章重做；顶部时间不要用一条框把底下的内容挡住，
应直接透明地显示滚动内容；透明图层遮挡仍未解决——下面的透明输入框会盖住上面的不透明消息框。

- **应用封面**：重写 `watch-app/app/src/main/res/drawable/ic_launcher.xml`（48dp，minSdk 34）。
  拉丝银渐变圆形底（`#FBFBFF → #D7D7E4 → #A7A9BE`）+ 墨黑 2.6dp 外圈与右下硬阴影；
  裁剪在圆内的是紫/青/粉三团液态虹彩；中央黑色对话框 + 三颗白点。启动器、complication、
  Tile 预览共用这一个矢量图标。验证：`docs/data/liquid-icon-20261227.png`。
- **顶部时间透明**：Home / Approvals / ApprovalDetail / SessionSettings / Settings / Diagnostics
  去掉 `ScalingLazyColumn` 外层 `padding(top = 26.dp)` 的裁剪带，把 26dp 移进
  `contentPadding.top`——首屏内容仍从时间下方开始，但滚动后内容可以从无底板的时间文字下方直接穿过；
  删除未使用的 `TopFadeScrim` 渐隐条组件。验证：`docs/data/liquid-home-transparent-top-20261227.png`。
- **底部不再互相遮挡**：SessionDetail 的 `LazyColumn` 不再全高延伸到输入条后面，改用
  `padding(bottom = composerHeight + composerExtra + (有待审批 ? 44dp : 2dp))` 在输入条/待审批胶囊上方裁切，
  `contentPadding.bottom` 改为 6dp。那样半透明输入条不会再压在上面的不透明消息气泡上；
  顶部仍保持通栏，内容从透明时间的下方滚过。验证：`docs/data/liquid-detail-clipped-20261227.png`。
- 构建：`gradle assembleDebug` → `BUILD SUCCESSFUL in 1m 6s`；`adb -P 5041 -s 192.168.137.184:36225 install -r` → `Success`；
  真机 SM-L310 启动器与 WatchAgent 会话页核对通过。随后续航复测因本轮 UI 操作重新计时。
