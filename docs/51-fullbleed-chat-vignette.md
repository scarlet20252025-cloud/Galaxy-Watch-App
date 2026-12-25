# 全屏穿透式对话 + 柔和上下渐隐（2026-12-26 02:04）

用户进一步指出：对话页上下（顶栏/输入条）不应把中间对话切成一小块，也不应硬遮挡；
内容应能自由显示并穿插到这些控件下方，同时很多界面仍然笨拙。

## 本轮改动

### 1. 对话页改为全屏穿透式列表
- `SessionDetailScreen` 根节点恢复为单个 `Box(fillMaxSize)`：
  - `LazyColumn` 直接 `fillMaxSize()`，不再放在固定顶栏下方的缩小视口中；
  - `contentPadding` 仅在首尾留白：顶部 = `headerTop + headerButton + 10dp`（约 58dp），
    底部 = `composerHeight + 10dp`（约 83dp）；中段滚动时消息可出现在顶部/底部控件所在区域，
    由控件下方的渐隐层柔和遮住，而不是被一条硬边界裁断；
  - 返回/会话设置按钮 32dp 悬浮在顶部圆弧安全区；输入条 36dp 悬浮在底部圆弦安全区（下方 36dp
    为圆形留白）；`TimeText` 固定在顶部。
- 新增**柔和渐隐**（不是大块实色）：
  - 顶部：`headerTop+headerButton+16dp` 高，顶部 0.94 不透明背景 → 底部透明；
  - 底部：`composerHeight+6dp` 高，顶部透明 → 控件区域 0.86~0.94 背景；
  - 这样消息在按钮/输入条下方穿过的同时自然淡出，按钮文字保持可读，画面不再出现
    「文字直接压在按钮/时钟上」或「整块黑条」。

### 2. 圆屏基准下的排版（保持不变）
- `WatchMetrics`：`headerButton=32dp` 顶部圆钮、`button=36dp` 输入条高度、
  `bottomGap=36dp` 底部圆弧安全区、`composerWidth≈154dp`（按圆弦）；
- `headerTop≈16dp`、`headerInset≈51dp`（由圆方程计算，两个顶部圆钮完整落在圆内）；
- 首页/设置/会话设置保持滚动头 + `TimeText` + 安全边距；
- 字体：标题 20–22sp、会话标题 16sp、正文 13sp/18sp、说明 11–12sp、标签 10sp。

### 3. 之前已完成的 DSH 原生操作（本轮保留）
- 通过 DSH 内部 RPC 实现真实的重命名/置顶/取消置顶/归档/恢复归档，接入对话设置页与首页分区；
- 已用临时会话验证 create→rename→pin→unpin→archive→unarchive 全部成功；
- 首页按 `置顶 / 工作区 · xxx / 已归档` 分区。

## 真机验证（SM-L310，480×480）

- 最新 APK 已安装；`docs/data/screenshot-fullbleed-chat-20261226.png`：
  - 顶部 32dp 返回/设置圆钮位于圆弧安全区，`TimeText 02:03` 居中；
  - 上半部分可见上一个思考/工具条目的尾巴在顶部渐隐层下自然淡出，不再被硬裁剪；
  - 中间活动卡「深度求索中… · 6 步 ▾ / ✓ ops_bash …」完整显示；
  - 底部输入条（发消息… + 麦克风 + 停止）位于圆内，下方圆弧渐隐，无遮挡；
  - 消息列表铺满全屏，可在控件下方自由穿插滚动。
- 首页 `docs/data/screenshot-sessions-workspace-20261226.png`：工作区分区首屏正常。

## 仍未完成（不掩饰）

- 界面仍用手写 Compose 视图而不是官方 Wear Material3 `Scaffold/ScreenScaffold`（本地缓存仅有 M2 1.4.0，
  当前网络访问不了 Maven）；
- 工作区按 relay 前 8 个会话分组，未做按工作区分页/筛选/折叠；
- 消息长按复制/引用/朗读、搜索会话、审批自动弹出、用量/余额页、HTTPS 配对与证书 pinning 尚未做；
- 「在电脑打开」未找到 DSH 真正的桌面聚焦 RPC（cyuni 插件的 `/api/conversation/open` 实际只返回会话行），
  因此没有伪造该按钮。
