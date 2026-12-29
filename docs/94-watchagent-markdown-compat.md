# WatchAgent 会话 Markdown 兼容显示（2026-12-29）

## 问题

手表对话页与全屏阅读器直接绘制 DSH 消息原文。DSH 回复是 Markdown（`##` 标题、`**粗体**`、`` `行内代码` ``、围栏代码块、`- ` 列表、`[text](url)` 链接、表格 `| --- |` 等），在 226dp 圆屏上就会出现 `##`、`**`、反引号、管道符等原始符号，格式大小不一、阅读混乱。
真机原始页面见 `docs/data/watchagent-markdown-before-20261229.png`（原始 `- **DSH 只返回最新批次消息**：中继 \`/api/session\`…`、17 个圆点页码挤满底部）。

## 修复（`ui/MarkdownFormat.kt`）

新增轻量 Markdown 兼容层，DSH 原文不再直接上屏：

- **块级**
  - `#`–`######` 标题 → 去掉 `#`；气泡内加粗，阅读器/纯文本仅保留标题文字与空行
  - 围栏代码块（```` ``` ````/`~~~`）→ 去围栏与语言名，保留缩进；气泡内等宽字体 + 浅底
  - `-`/`*`/`+` 列表与 `1.` 列表 → `• ` / 保留编号；`- [x]`、`- [ ]` 与行内 `[x]`/`[ ]` → `☑` / `☐`
  - `>` 引用 → `│ ` 前缀（不显示 `>`）
  - `---` / `***` 分隔线 → 去除
  - 表格（带分隔行）→ 去掉 `|` 与分隔行；表头一行（加粗），每行数据转成 `列名：值 · 列名：值`
  - HTML `<br>` → 换行；其他 HTML 标签去除；常见 HTML 实体解码
  - 连续空行合并为单个段落间隔
- **行内**
  - `**粗体**` / `__粗体__`（以及 `***`、`*斜体*`、`_斜体_`、`~~删除线~~`）→ 去标记并按样式渲染
  - `` `行内代码` `` → 去反引号，气泡内等宽 + 浅底
  - `[文字](url)` → 仅显示文字（空文字回退 URL）；`<https://…>`/`<mailto:…>` → 去尖括号；`![alt](url)` → `[图片：alt]`
  - `\*` 等反斜杠转义 → 还原字符
  - 嵌套样式递归处理；`_` 强调需词边界，避免误伤 `session_id` 这类标识符
- **应用位置**
  - `AgentApp.kt` `MessageBubble`：消息正文改用 `MarkdownFormat.toAnnotated()`（Compose `AnnotatedString` 富文本）；系统消息同样清理；长消息“点开 · 全屏阅读”判定改用清理后的可见文本长度
  - `CircularReaderView.kt`：`sourceText = MarkdownFormat.toPlainText(text)`，全文按清理后的纯文本做圆弦自适应分页；长消息页码圆点超过 7 页时改为 `当前页 / 总页数` 文本，不再溢出圆屏
  - 首页 `SessionRow` 预览改用 `MarkdownFormat.toPreview()`（去 Markdown、压成单行）
  - 长按复制仍保留原始 Markdown 文本，方便转发/复用；显示层不改变 DSH 原始数据
  - 语音助手字幕本次未改（仍是上一轮的分页稳定模式）

## 真机验证（SM-L310，480×480）

debug-only `MarkdownPreviewActivity`（`app/src/debug/`，可用 `am start -n com.scarlet.watchagent/.debug.MarkdownPreviewActivity --es mode bubble|reader` 复现）展示含标题/粗体/行内代码/链接/任务列表/引用/代码块/表格的样例：

- 日志 `MarkdownFormat.toPlainText()` 输出（节选）：
  ```
  1. 消息同步：发完退出再回来仍有记录
  查下来是三层原因叠加，已一起修掉：
  • DSH 只返回最新批次消息：中继 /api/session 不带 through 时只返回最新一页，…
  • docs/93-watchagent-message-sync-reading.md 是完整记录。
  ☑ 修好同步
  ☐ 还没做
  │ 引用：through 参数很关键
  val x = 1 + 2
  项目 · 状态
  项目：同步 · 状态：完成
  项目：阅读 · 状态：已优化
  ```
  `RAW_LEFT=[]`（`**`、反引号、`##`、`](`、```` ``` ````、`| ---` 均无残留）。
- 截图：
  - 气泡富文本：`docs/data/watchagent-markdown-bubble-20261229.png`（标题加粗、列表 •、☑/☐、引用 │、行内代码/代码块等宽、表格转键值）
  - 阅读器第 1/2 页：`docs/data/watchagent-markdown-reader1-20261229.png`、`watchagent-markdown-reader2-20261229.png`
- 安装后真实公网会话正常连接并加载历史（`watchagent` 连接公网 Hub，`watch.session -> session-a47141bd-…`）。

## 涉及文件

- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/MarkdownFormat.kt`（新增）
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt`
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/CircularReaderView.kt`
- `watch-app/app/src/debug/java/com/scarlet/watchagent/debug/MarkdownPreviewActivity.kt`（新增，仅 debug）
- `watch-app/app/src/debug/AndroidManifest.xml`
