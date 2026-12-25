# 会话时间线、正在处理/深度求索中、工具步骤与遮挡修复（2026-12-25 夜）

用户反馈两个问题：
1. 部件被遮挡；对话分不清前后上下顺序，处理任务时整页空白、没有「正在处理 / 深度求索中」和步骤记录；
2. 要参考 DSH Watch 的交互、协调清晰、性能第一。

## 1. 根因（先定位再改）

- **DSH 中继返回的 assistant 消息可以没有正文，只有 `thinking` 和 `tools`**：
  `/api/session?id=` 中最后几条消息形如
  `{role:"assistant", text:"", thinking:"…", tools:["ops_bash"]}`；
  旧 `dsh_bridge._map_message` 只保留 `text`，手表拿到空文本，于是画出**空白气泡**；
  任务进行中时看起来就是「一个空白页，什么都没有」。
- **步骤记录被丢弃**：`/api/session` 还返回 `steps` 数组（`kind:"tool"`，含 `name/label/detail/status/isError/time/seq`，
  以及 `kind:"message"` 标记）。旧桥接完全没读取 `steps`，也没有 `activity` 字段。
- **顺序混乱**：旧 UI 直接按存储顺序渲染、不按 `seq` 排序；用户消息与 Agent 气泡只有底色差别、
  缺少角色/时间标签，且空 assistant 气泡夹在中间，难以判断上下关系。
- **遮挡**：
  - 首页顶栏在 `ScalingLazyColumn` 内部，滚动后按钮/标题滑出屏幕，内容跑到 `TimeText` 下；
  - 会话详情旧版自动滚动用 `animateScrollToItem(lastIndex)` 且只看 items 数量，
    长消息/步骤卡变化时没滚到底或把卡片顶部裁掉；步骤卡 4 行时高度超过视口，顶部活动行被裁；
  - 底部 composer 与模型 footer 紧贴表盘下沿，无安全边距；
  - 旧的「↓ 最新」标签是覆盖在消息列表上的半透明 chip，会压住正文。

## 2. 服务端改动（`tools/mock-gateway/dsh_bridge.py`）

- `_map_message` 新增：`seq`、`thinking`（折叠后截 180 字符）、`tools`（最多 8 个名字，每个 40 字符）。
- 新增 `_map_step`：把 `detail.steps` 里的 `kind:"tool"` 映射为紧凑步骤
  `{seq, kind, label, detail(≤160), status, is_error, time}`；**不发送 result 全文**
  （DSH 的 tool result 可能几 KB，省流量/省手表解析/避免隐私外泄）。
- `_poll_once` 为每个会话计算：
  - `last_user_seq`：最后一条 user 消息的 seq；
  - `steps`：`detail.steps` 中 `kind=="tool"` 且 `seq>=last_user_seq` 的最近 8 条（当前轮）；
  - `activity`：
    - 有待审批 → `等待审批`
    - 运行中且有 running/pending 工具 → `正在执行 <tool>`
    - 运行中且最后 assistant 有 thinking → `深度求索中…`
    - 运行中且最后 assistant 有正文 → `正在回复…`
    - 运行中其它 → `正在处理…`
    - 空闲 → 空字符串（UI 显示「步骤记录」）
- 对同一轮结束后的空闲会话仍保留最近 8 条步骤（显示「步骤记录 N 步」），因此任务完成后仍能查看刚才的步骤。
- 消息 payload 仍走原 `/ws/agent` snapshot/delta；`new_key` 变化才广播，SSE 事件唤醒 + 10s 兜底轮询不变。

## 3. 手表端改动

### 3.1 数据模型与协议
- `model/AgentModels.kt`：
  - `ChatMessage` 新增 `seq: Long`、`thinking: String`、`tools: List<String>`；
  - 新增 `AgentStep(seq, kind, label, detail, status, isError, time, role, thinking, text, tools)`；
  - `AgentSession` 新增 `activity: String`、`steps: List<AgentStep>`。
- `network/AgentProtocol.kt`：`messageFromJson`/`sessionFromJson` 解析上述字段，字符串数组做空值过滤。

### 3.2 会话详情（时间线重做）
- **固定顶栏**：返回圆钮、会话标题（单行省略）、状态点 + 状态文本（未连接 / activity / 会话状态）、
  设置圆钮；不参与滚动，永远不被 `TimeText`/背景遮挡。
- **消息按 `seq` 升序排序**（`messages.sortedBy { it.seq }`），解决顺序错乱（旧 mock `seq=0` 也稳定）。
- **角色与前后关系明确**：
  - 右侧青色气泡配标签 `你 · 23:55`；
  - 左侧深蓝气泡配标签 `Agent · 23:55`；
  - 气泡背景提高不透明度 + 1dp 描边，长消息换行行高 17sp；
  - 系统消息居中灰色小字。
- **不再出现空气泡**：
  - `text` 为空但 `thinking/tools` 存在的 assistant 消息（处理中的占位消息）显示为「思考卡片」：
    最多 2 行 thinking + 「工具：ops_bash」，点按可展开 full 文本；
  - 有正文的 assistant 消息若带 `thinking/tools`，下方显示 `💭 思考 · 🔧 ops_bash ▾`，
    点按展开/收起（`remember(message.id)` 本地状态，不产生网络/后台开销）。
- **实时活动卡 `LiveActivityCard`**：
  - 位于消息列表末尾（时间线最新处），标题行：状态色圆点 + `activity`（或空闲时「步骤记录」）+
    `共 N 步`；
  - 显示最近 3 条工具步骤（`takeLast(3)`，避免卡片高于视口而被裁），每条：
    `✓/◌/✕` 状态、工具名、一行 detail；点按单条可展开完整 detail（≤160 字符）；
  - 运行中图标 `◌`、完成 `✓`、错误 `✕`，颜色分别 Accent / Green / Danger；
  - **不使用持续动画**（静态圆点 + 文本），性能第一；状态更新仍由现有 snapshot 推送驱动，
    `new_key` 无变化不重发、不额外轮询。
- **滚动逻辑重写**：
  - 只观察 `listState.interactionSource.collectIsDraggedAsState()`：用户手一拖 `follow=false`，
    流式更新不会抢走阅读位置；松手后若已在底部则恢复 `follow=true`；
  - 初始/新消息/步骤变化：`snapshotFlow { totalItemsCount }` + `LaunchedEffect(ordered.size, steps.size, activity)`
    在 `follow` 时滚到底部锚点；底部锚点置底，长消息从下往上自然显示；
  - 不再使用覆盖正文的「↓ 最新」浮层；「↓ 回到最新消息」放进 composer 上方**独立一行**，
    只有用户上滑离开底部后才出现，点击回到底部并恢复 follow。
- **底部安全边距**：composer 外层 `bottom = 14.dp`，模型 footer 在 480×480 屏幕内完整可见；
  顶部按钮 `top = 20.dp`，标题不压表圈刻度。

### 3.3 首页遮挡修复
- 顶栏（新建/刷新圆钮、标题+计数、设置圆钮）从 `ScalingLazyColumn` 中**移出为固定头部**；
  下面的列表从「连接状态胶囊」开始滚动，`TimeText` 只在顶部显示时间，不会与滚动内容相叠。
- 列表 `contentPadding bottom=30.dp`，最后一张会话卡不贴底；时钟与固定顶栏无重叠。

## 4. 真机验证

- 编译器：`:app:assembleDebug` 连续多次通过（Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21 / JDK 17）。
- 已安装到 SM-L310（`192.168.137.184:38419`），重启 App 后自动打开第一个真实会话：
  - 空闲会话截图 `docs/data/screenshot-timeline-steps-20261226.png`：
    固定顶栏「RCV变声器工具音源调… / 空闲」+ 「步骤记录 共 8 步」卡片，
    可见 3 条步骤（computer_click / ops_bash / computer_get_window_state），
    底部 composer 与 `deepseek-v4.1-flash-1214 · 在线` 完整可见，未被遮挡。
  - 处理中（较早一次运行态）：顶栏显示「正在执行 ops_bash」，卡片中运行步骤带 `◌` 且最新一条在底部；
    gateway 日志 `DSH sync ... messages=57`；真实会话消息来自 `/api/session` 的
    thinking/tools/steps（已用 Python 直接请求 19390 中继确认字段结构）。
  - 首页截图 `docs/data/screenshot-deepsea-home-20261225.png`：固定头部 + 时钟 + 列表，无叠压。
- 说明：本次验证时另一条 DSH 会话（变声器）处于空闲；本会话正在运行，通过中继读取到
  `steps` 最新一条 running `ops_bash` 与 `activity=正在执行 ops_bash`，同一桥接/协议路径。

## 5. 性能取舍与后续

- 本轮未加任何常驻动画/定时器/额外轮询；只增大 snapshot JSON 少量字段：
  每条消息多 `thinking≤180`、`tools`；每个会话多 ≤8 条工具步骤（每条 label≤60/detail≤160），
  不传工具 result 全文。对 8 个会话、每会话快照，新增 payload 约几 KB，远小于原 messages 40 条正文。
- 渲染层：仅 `LazyColumn` 可见项组合；思考/步骤展开是本地 `remember` 状态；`derivedStateOf` +
  `snapshotFlow` 避免无意义重组；自动滚动只在 follow 时执行。
- 还没做（明确记录，避免误报）：
  - 模型/思考强度选择页、历史搜索/置顶/归档/重命名、消息长按复制/引用、审批自动弹窗、
    用量/余额页（DSH Watch 的这些核心功能仍待移植）；
  - `steps` 仅显示最近 3 条、服务端只送最近 8 条当前轮工具步骤；完整历史步骤未持久化；
  - plan/team/queue/usage 字段尚未进协议。
