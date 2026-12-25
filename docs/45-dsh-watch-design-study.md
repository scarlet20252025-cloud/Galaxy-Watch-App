# DSH Watch 深度研读：核心设计思想与本次 UI 落地（2026-12-25）

参考项目：`https://github.com/cyuni1996/dsh-watch`（MIT，Kotlin，本机只读副本
`E:/肥鱼不乐园/reference-cyuni-dsh-watch/`；桌面插件 `plugin/*.js` 与手表 `src/app/**` 全套已下载）。
本轮不是只看 README，而是逐函数读了 `MainActivity.kt`（2168 行）、`WhaleTheme.kt`、
`WatchLayout.kt`、`WatchScrollView.kt`、`BridgeClient.kt`、`GlyphButton.kt`、`TideMotion.kt`、
`BackMotion.kt`、`plugin/index.js`、`sessions.js`、`speech.js`、`pair.js`、`install.js`、`HELP.zh.md`。

## 1. 它真正强的不是「界面好看」，而是五层闭环

### 1.1 桌面插件 + 手表应用是一套产品，不是两个独立 App

- 电脑侧插件 `plugin/index.js` 在 DSH 里注册「手表连接」设置页：选择局域网监听地址、生成
  10 位一次性配对码（5 分钟有效、成功一次即失效）、设备授权列表与撤销；`install.js` 还能直接
  调用系统 ADB 跑无线调试安装向导并安装内置 APK（`packaging/prebuilt/dsh-watch.apk`）。
- 手表侧只做纯客户端：`BridgeClient` 里写死 TLS 证书指纹 pinning（首次握手只取证书指纹、
  不发送凭据；之后每次校验 `SHA-256(证书) == pin`），请求 `Authorization: Bearer <token>`，
  状态接口带 `ETag` / `If-None-Match`，304 时不重解析。
- 安全/生命周期细节：读写用不同超时客户端；**所有写请求 `retryOnConnectionFailure(false)`，
  绝不静默重试有副作用的请求**；前台切后台时取消所有请求并清空连接池（避免 TLS close_notify
  在生命周期线程卡死）；`foreground/requests` 有锁保护。
- 对比我们：目前还是本机 `adb reverse` + 明文 `ws://127.0.0.1:8765`，没有配对码/证书指纹/设备
  授权/撤销；这是下一步要补的连接层差距（先记录，见 §4）。

### 1.2 状态驱动，而不是事件驱动地拼接界面

- `MainActivity` 持有单一 `state: JSONObject`（会话、消息、审批、设置、busy、canInterrupt、
  waitingOnApproval…），`updateControls()` 一处根据状态算出：标题、状态文案与颜色、录音/发送
  按钮形态、输入框 hint、banner 错误、模型栏、自动朗读触发、审批弹窗。避免每个控件各自更新
  导致状态不一致。
- 状态优先级明确：录音中 > 识别中 > 未连接 > 需重新配对 > 证书异常 > 同步重试 > 重连中 >
  连接中 > 同步中 > 待确认 > 发送中 > 回复中 > 在线。
- 回复进行中时发送按钮变成「停止方块」，调用 `/api/interrupt`；这正是我们这轮在
  `SessionDetailScreen` 里采用的 `send → stop` 模式。
- 对轮询/SSE：`PollPolicy` 决定前台频率、后台停止；网络回调触发立即刷新；本地错误与远端错误
  合并成 banner；`pollFailures >= 2` 才显示断线，防止单次抖动闪屏。

### 1.3 对话体验的细节密度

- 消息按气泡显示，长按回复弹出操作：复制、朗读（电脑端合成音频）、引用、把最近的问题放回输入框；
  自己消息可复制/放回输入框；未读/底部「↓ 最新消息」浮动按钮；消息列表自动跟随底部，除非
  用户上滑阅读历史；会话详情支持重命名/置顶/归档/恢复/在电脑打开。
- 输入框：`BasicTextField` 同款胶囊容器 + 麦克风 + 发送/停止；外置键盘 `IME_ACTION_SEND`；
  草稿按电脑/会话保存（`computers.putState("draft:$sessionId", ...)`），切会话不丢草稿。
- 语音输入定位不同：DSH Watch 是「点麦克风→电脑 DSH 转写→文字入草稿→用户可编辑再发送」，
  不做常驻唤醒；我们的 WatchAgent 已经有常驻 KWS + 实时字幕 + 预置「我在」+ 追问自动续听，
  这是互补优势，不回退。
- 模型栏：标题栏下方一行 `modelName · 思考强度 ⌄`，点开列出电脑端 `/api/models` 的模型与
  effort，支持「跟随电脑」；选中即保存到电脑端，下次发送生效。
- 余额、自动朗读、字号/色调/历史密度/装饰与动效（设置页）；隐藏装饰时用极简纯色，给低电/省电预留。
- 文案与可访问性：所有图标都有 `contentDescription`，按钮有说明；状态文案短而稳定。

### 1.4 专为圆屏/小屏做的自绘控件

- `WatchLayout` 按 `widthPixels/heightPixels/density/isScreenRound` 计算每个页面统一的安全区、
  顶栏、底部 composer、模型栏宽度；避免各页各写一套 padding。
- `WatchTheme` + `DialBackdrop`：整屏静态插画，中心安静、四周 60 个表圈刻度（5 的倍数加长、
  4 个象限金色），叠加纵向暗色 wash，保证文字可读；背景 bitmap 只解码一次并缓存（不随轮询重绘）。
- `GlyphButton`/`GlyphDrawable`：全部图标是自绘 glyph（无 icon 库依赖），按状态换色调；
  `TideMotion` 只在「录音中/待确认/回复中/欢迎」四个 cue 播放动画，空闲不耗电。
- `WatchScrollView`：腕表滚轮/触摸滚动统一封装；`BackMotion` 负责左滑返回/退出。
- 表盘/面板历史栈 `panelHistory`，二级页面左滑或返回键回退，状态保持（`PanelSnapshot`）。
- 我们当前用 Compose + 系统 `ScalingLazyColumn`，圆屏安全区没做得这么细；但本轮已把最显眼的
  设计语言搬过来（见 §2），后续可在 Compose 里复刻 `WatchLayout` 的尺寸常量。

### 1.5 连接/首次安装的「向导思维」

- 桌面插件向用户展示二维码/地址/配对码，并在设置页显示当前设备列表、最后在线、撤销；
- 手表端连接页分：局域网扫描 → 手动连接 → 外网 HTTPS → 配对码输入；已有设备日常重连免码；
- 安装向导自动完成 ADB 无线调试配对 + 安装 APK；签名冲突有明确提示；
- 错误分类：授权失效（需重新配对）、证书异常、同步重试、连接中、电脑未运行等，各自有指引。

## 2. 本轮在 WatchAgent 已落地的改造（对应文件）

| DSH Watch 设计点 | WatchAgent 落地 |
|---|---|
| 深海鲸鱼暗色主题 + 表圈刻度 + 静态插画中心安静 | `ui/DeepSeaUi.kt` 重写 `DeepSeaBackground`：三段深海渐变、右上青色流光、中心柔光、鲸尾弧线、三层波纹、60 刻度表圈（5 加长、4 象限金色），全部 Canvas 静态绘制 |
| 手绘 glyph 无 icon 依赖 | `GlyphIcon`/`RoundIconButton` 重写，新增 `menu/add/refresh/gear/back/send/stop/mic` 矢量线稿；移除 material-icons 依赖 |
| 顶栏三按钮（左返回/中标题+状态/右设置） | `SessionDetailScreen` 改为 34dp 圆形按钮 + 居中标题/状态点 + 右侧设置 |
| 固定底部 composer，发送↔停止切换 | `SessionDetailScreen`：胶囊输入框 `发消息…` + 麦克风快捷语音 + 发送按钮（生成中变方块并调 `session.cancel`）；`IME_ACTION_SEND` |
| 模型/在线状态 footer | composer 下方 `默认模型 · 在线`，点击打开连接与设置 |
| 列表自动滚到最新 + 历史入口 | `LaunchedEffect(messages.size)` 自动滚到底部；顶部 `↑ 加载更早消息`（`hasMore/beforeSeq` 分页） |
| 状态颜色语义 | 会话状态点（运行=青、待批=琥珀、空闲=灰蓝、错误=红）沿用 `stateColor`；连接状态胶囊 |
| 设置页信息密度 | `SettingsScreen` 重写：连接状态卡（端点/RTT/重连次数/上次在线/错误）、重新连接/断开、说句话/新会话、端点预设、唤醒开关、`capabilities` 能力卡、最近 4 条诊断、底部说明；`ScalingLazyColumn` 支持表冠 |
| 审批提示在会话顶部 | 会话详情顶部琥珀色审批横幅，点击进入审批列表 |
| 小屏空状态/可访问性 | 空消息提示、中文 `contentDescription`、按钮禁用态降透明/降色 |
| 去图标库依赖 | 删除 `androidx.compose.material.icons.*` 导入，APK 不再打包 icon 资源，构建更稳 |

真机已验证（SM-L310，480×480，2026-12-25 23:42–23:44，已安装最新 APK）：
- 首页：表圈刻度 + 鲸尾暗纹 + 居中「会话」+ 圆形刷新/设置按钮 + 状态胶囊 + 「说句话」玻璃卡 +
  会话卡片（截图 `docs/data/screenshot-deepsea-home-20261225.png`）。
- 会话详情：顶栏返回/标题/运行状态 + 设置；消息气泡；底部胶囊输入框 + 麦克风 + 发送/停止；
  自动滚动到最新；截图 `docs/data/screenshot-deepsea-detail-20261225.png`。
- 设置页：连接状态卡 + 重连/断开/说句话/新会话按钮；截图
  `docs/data/screenshot-deepsea-settings-20261225.png`。

## 3. 我们比 DSH Watch 强、必须保留的差异

- 常驻本地 KWS（你好小智等）、实时部分转写字幕、预制「我在」ACK、追问 `follow_up`
  自动续听、播放中提前监听 + 能量回声门控、双击强制退出、悬浮球 AGSL 液态玻璃；
- 远端 ASR/LLM/TTS 独立语音链路（10.13.24.1:8766），语音不写 DSH 会话；
- DSH 控制面 WebSocket 快照+增量+事件推送、审批 allow_once/deny、历史分页；
- 这些不要为了「像 DSH Watch」而削弱。

## 4. 仍需补齐的差距（下一步优先级）

1. **安全连接**：实现类似 DSH Watch 的 HTTPS + 证书指纹 pinning + 一次性配对码 + token 撤销，
   替换当前本机明文 ws://127.0.0.1:8765（或至少在 LAN 路径加 TLS/Token）。
2. **模型/思考强度选择**：服务端 `/api/models` 已可用，手表端加模型选择页与 `session.model` 命令
   （`AgentClient.setSessionModel` 已存在）；目前在设置页只显示 `capabilities`。
3. **会话抽屉升级**：搜索标题/内容、全部/置顶/归档筛选、重命名/归档/恢复/在电脑打开、
   加载更多会话（当前只轮询前 8 个）；草稿按会话保存。
4. **消息长按菜单**：复制、引用（写回草稿）、放回输入框、朗读（复用服务端 TTS/或仅界面）；
   `↓ 最新消息` 浮动按钮；未读指示。
5. **审批体验**：新审批自动弹出审批详情（DSH Watch `maybeShowApproval`），而不是只显示横幅；
   审批 token 一次性/防重放（我们协议已有 request_id）。
6. **连接与安装向导**：桌面端一个脚本/插件页生成配对码、展示手表设备列表、一键 ADB 安装+
   撤销授权；手表端扫描局域网/手输地址/配对码页面。
7. **可访问性与省电外观**：字号/装饰开关、隐藏插画模式、后台停止轮询/动画、低电自动降级。
8. **余额/用量页**：DSH Watch 有饭碗图标与用量页；我们目前无对应 DSH API（待确认 relay /api
   是否返回 usage），暂未做。

结论：这轮真正学到的核心是「单一状态机驱动全部控件、固定 composer 的聊天页、
专为小屏自绘的视觉语法与安全/生命周期闭环」，而不是单纯换颜色。已据此完成首页/会话/设置
三页的深海主题重做并通过真机安装；安全连接、模型选择、抽屉管理、长按消息菜单是下一批。
