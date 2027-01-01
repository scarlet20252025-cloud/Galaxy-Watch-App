# 126 · 小腕中枢专业化美化（对齐 DSH Go 暗色风格）

日期：2027-01-01

## 参考
用户提供 DSH Go 截图（`E:/肥鱼不乐园/image_20270101_180650.jpg` 聊天主界面、`180646.jpg` 本轮轨迹、`180639.jpg` 附件菜单），要求“继续完善，并美化，做得彻底专业一点”。在保留现有 DSH / 健康 / 桥接功能的前提下，对小腕中枢（phone-companion）做整体视觉与对话体验升级。

## 1. 主题与壳层
- 新增 `link/Theme.kt`：DSH Go 风格的 slate 暗色主题（背景 `#0B0F17`、surface `#141A23`、surfaceVariant `#1C2430`、强调靛蓝 `#A6B0FF`、柔和绿 `#6EE7B7`、琥珀 `#FFC66D`、细边框 `#2A3342`、正文 `#E7EBF3`、次级 `#8D98AA`）；统一 Typography（标题 22sp SemiBold、正文 15sp、元数据 11-12sp）与 Shapes（12/16/20/28dp）。
- `MainActivity.kt`：强制深色平台主题 + `enableEdgeToEdge`（透明状态栏/导航栏、白色系统图标、关闭对比条）；`Scaffold` 使用 `WindowInsets.safeDrawing` + `consumeWindowInsets`，解决旧版顶部浅色状态栏看不清、底部导航被手势条压住的问题。
- `res/values/styles.xml`：manifest 的 `AppTheme` 改为 `Theme.DeviceDefault.NoActionBar` 深色父主题 + 深色 windowBackground，消除冷启动白/浅色闪屏。
- `HubUi.kt`：
  - 总览页改为紧凑品牌区 + 远程 DSH 卡片（状态行只显示一次：绿点“已连接”+ 后端/端点摘要，不再出现“已连接 / 已连接”重复）+ 三个深灰蓝指标小卡片 + 统一 46dp 高度的实心/描边按钮；手表桥接卡片权限项改为柔和胶囊 pill；应用设置入口改为低强调带 chevron 的行。
  - `HubCard` 统一 20dp 圆角、1dp 边框（outline 55%）、16dp 内边距。
  - 底部导航：深色 `#0E131C` + 顶部分隔线，选中项 M3 胶囊指示 + 靛蓝图标文字，未选中 muted；保留 4 个 tab。
  - 设置页与 `HealthUi.kt` 的标题、卡片、圆角、边框和按钮同步协调，数据/逻辑未改。

## 2. DSH 对话页
- 重写 `DshScreens.kt` 的 `DshChatScreen`，新增纯 UI 组件 `DshChatUi.kt`：
  - **顶栏**：左圆形返回（回会话列表）、中间胶囊（会话标题单行省略 + 6dp 绿点“本机 · <workspace>” + 运行中内联 spinner）、右圆形新建会话；点胶囊打开“本对话”底部面板。
  - **消息**：助手消息取消厚重气泡，采用干净正文（15sp/24sp，可选择文本）；用户消息右对齐靛蓝 `primaryContainer` 圆角气泡；系统消息淡色卡片。自研轻量 Markdown 渲染：标题、无序/有序列表、加粗、行内代码、围栏代码块、引用、链接文本、表格行、分隔线。
  - **消息操作栏**：复制、分享（系统分享面板）、时间、过程入口（`思考 · N 步 >` / `N 步 >` / `思考过程 >`，无 thinking/tool 时隐藏）；点击打开 **本轮过程** ModalBottomSheet：显示时间、seq、步骤数、思考摘要、工具步骤列表（工具名/步骤序号/time/seq）、回复字数；只展示网关真实字段，不编造耗时或 Token 用量。
  - **附件底部面板**：DSH Go 风格 drag handle + “添加到对话”标题 + 四个彩色圆角色块（相册/拍照/文件/语音）+ “本对话”分组（模型与思考、发送方式排队/插入）；保留原拍照（FileProvider）、相册、文件、压缩、上传与引用文本逻辑，上传中禁用并显示状态。
  - **语音输入**：使用系统 `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`（zh-CN，无 RECORD_AUDIO 权限依赖；无可用识别服务时 Toast 提示），识别结果追加到输入框。
  - **胶囊输入栏**：左侧圆形 `+`（附件面板）、中间 BasicTextField（占位“给小腕中枢发消息…”，最多 5 行）、内嵌排队/插入切换小胶囊、右侧空文本圆形麦克风/有文本圆形靛蓝发送按钮；悬浮圆角 30dp、细边框、阴影 6dp；IME 避让；上传中进度/禁用。
  - **“本对话”面板**：会话状态 pill、工作区、模型、思考强度、消息数、待审批数（真实字段）；模型与思考入口（复用 `ModelPickerDialog`）；排队/插入切换；新建会话、重命名、置顶/取消置顶、停止运行、归档会话（保留原“更多”菜单全部操作）。
  - 保留全部原功能：历史加载、审批条（允许/拒绝）、空状态、新会话、重命名/停止/归档确认、模型刷新、错误提示、附件上传等。

## 3. 构建与真机验证
- 构建：`:phone-companion:assembleDebug` → `BUILD SUCCESSFUL in 18s`（最终样式修改后；此前子任务构建亦通过）。
- APK：`watch-app/phone-companion/build/outputs/apk/debug/phone-companion-debug.apk`，安装到手机 `192.168.3.39:45799` → `Success`。
- 真机截图（`docs/data/`）：
  - `hub-v2-overview-20270101.png`：深色状态栏白图标、紧凑品牌区、单行连接状态、3 个指标卡、柔和胶囊权限项、靛蓝/描边按钮。
  - `hub-v2-dsh-20270101.png`：胶囊会话顶栏、干净助手正文、复制/分享/时间/“思考 · 2 步 >”操作栏、胶囊输入栏（+ / 排队 / 麦克风）。
  - `hub-v2-attach-20270101.png`：四色附件方块（相册/拍照/文件/语音）、“本对话”模型与思考、排队/插入切换。
- 验证过程仅打开已存在会话并展开附件面板，未发送任何消息；测试后已按返回关闭面板。

## 4. 限制与未做
- 未做 DSH Go 的“朗读/重试/生成”功能：项目无 TTS 依赖/无图片生成后端，不放假按钮；消息操作栏仅提供真实可用的复制、分享与本轮过程。
- 本轮过程没有逐工具耗时条与 Token/首字统计：当前 `DshMessage` 只提供 thinking/tools/time/seq/text，未编造数据。
- 语音输入依赖系统识别 Activity（ColorOS 若未启用则 Toast 提示不可用）。
- 手机截图时用户正在使用手机，未做完整的键盘弹出/IME 避让与语音识别真机回归；底部导航在聊天页仍保留（DSH Go 截图中无底栏），不影响功能。
