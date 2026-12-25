# 常驻通知主动状态 + 工作区折叠箭头动效（2026-12-26，第 4 轮）

## 1. 常驻前台服务通知随手表/DSH 状态动态变化

`AgentConnectionService` 原先通知文本固定为“已连接网关，保持后台值守”。现在：

- `AgentStore` 新增 `onNotificationSummary` 回调，每次摘要刷新（连接变化、快照、审批增删、会话状态变化）触发；
- `AgentConnectionService` 监听回调并在主线程更新通知文本：
  - 有待审批 → **`N 项审批待处理 · 说“允许”`**
  - 有运行中/待审批会话 → **`已连接 · N 个任务运行中`**
  - 未连接 → `未连接网关`
  - 否则 → `已连接网关，保持后台值守`
- 通知仍保留“说句话” action（现在通过 `singleTop` 的 `onNewIntent` 能可靠启动助手）；`setOnlyAlertOnce(true)` + 静默，不会反复响铃。
- 真机验证（03:16，SM-L310）：
  `dumpsys notification --noredact` 查到
  `android.title=String (WatchAgent)`、
  `android.text=String (已连接 · 2 个任务运行中)`，与当前运行中会话数一致。

结合首页卡片、语音球上下文提示和主动审批横幅，助手在应用内与应用外都能“主动表达状态”。

## 2. 工作区折叠箭头带旋转动效

- `WorkspaceSectionHeader` 的箭头改为统一 `down` 图标 + `animateFloatAsState` 旋转：
  展开 0°、折叠 180°，`tween(180, FastOutSlowInEasing)`；点击标题折叠时箭头平滑翻转，而不是生硬换图标。
- 保留上一轮的折叠状态持久化（`collapsed_workspaces`）。

## 3. 构建与验证

- 手表 APK 已编译并安装到 `192.168.137.184:38419`；
- 本地控制面网关（真实 DSH，job `bash-85ba12f954af4a9f`）与远端 PCSERVER 语音网关均保持运行；
- 运行状态：首页/详情/设置/审批页、常驻通知、语音助手、会话内语音输入均可用。

## 4. 待继续

- `session_effort` 端到端声学真机回归（当前快速解析与代码路径已通过，因避免改动当前会话未在真实会话上开口测试）；
- 真实/模拟审批的“允许/拒绝”语音动作端到端（mock 横幅与跳转已验证，声学注入受环境噪声影响）；
- 模型切换语音、工作区搜索、更多聊天消息操作（复制/引用/朗读）与整日耗电验收。
