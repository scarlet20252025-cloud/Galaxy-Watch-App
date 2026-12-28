# WatchAgent 消息同步、会话阅读与语音字幕稳定显示（2026-12-29）

## 问题现象

1. 在手表上发送指令（例如“仓库上传”），退出再回来后看不到自己刚发的记录。
2. 会话详情可读文字区域太小，消息大量被顶栏/输入条/审批胶囊挤占。
3. 语音助手的回复字幕在文字到达或播放回复时“乱跳字”。

## 根因

### 1. 发送记录消失：三层原因叠加

- **DSH 只返回最新批次**：中继 `/api/session` 不带 `through` 时只返回最新一批消息（`session/page` 的最新一页）。会话忙碌时这一批甚至只有一条空的 assistant 占位。旧 `dsh_bridge._poll_once` 每次快照只放最新批次，于是上一轮的用户消息在下一次同步时就从快照中消失。
- **历史只在点“加载更早消息”时才取**：没有在进入会话时自动补齐；`applySnapshot` 又会整体替换消息列表。
- **本地乐观消息只在内存**：`AgentStore.localEchoIds` 在进程被杀/重新进入后清空；旧逻辑 120 秒后还会过期。

### 2. 会话阅读区过小

- 标题/状态大卡片占列表顶部约 50dp；
- 顶栏按钮/助手胶囊、底部 composer + 32dp 底部安全间隙 + 34dp 待审批胶囊叠加后，正常会话可视消息区只剩约 100dp，有待审批时仅约 60dp；
- 气泡最大宽度 206dp、2dp 边框和较宽内边距；列表边缘的 `edgeScale` 会把消息缩小并降到 0.72 透明度；
- 活动卡默认展开最近一步，占额外行高。

### 3. 语音字幕乱跳

- 旧字幕用**每行居中**排版；文字变长或每轮 partial 更新时整段重新换行、重新居中；
- 文本超过可用高度时字号从 12.5sp 逐步缩到 7.5sp，整段几何突然变化；
- 新增/修正的后缀用 accent 颜色渐变高亮，引起视觉跳动；
- 回复播放期间若提前进入下一轮监听、收到 partial transcript，`activeSubtitle` 可能切换到用户转写文本而丢掉回复。

## 修复

### A. 消息同步（客户端持久化 + 网关乐观回显 + DSH 历史缓存）

1. `tools/mock-gateway/dsh_bridge.py`
   - 新增每会话消息缓存 `_msg_cache`（按 `seq` 合并、按 `seq` 排序，默认保留最近 60 条，目标缓存 30 条）。
   - `ensure_history(sid, target=30, max_pages=32)`：利用中继 `through=beforeSeq` 一页页向前翻，直到缓存足够或没有更早记录，并记录 `_history_cursor` 供手表“加载更早消息”继续翻页。
   - `_poll_once` 使用合并后的缓存生成快照消息和会话 `preview`，会话 `has_more/before_seq` 取历史游标。
   - `fetch_history` 把翻到的旧消息也合并进缓存。
2. `tools/mock-gateway/server.py`
   - 处理 `watch.session` 时立即回一份快照，同时异步调用 `dsh.ensure_history(sid, 30)`；有新历史时 `async_refresh()` 并把新快照发给该客户端。
   - `session.prompt`（DSH 模式）发送成功后立即把用户消息作为**乐观回显**写入 `pending_echoes` 与 `self.messages`，并给正在看该会话的客户端发 `message.upsert`；当 DSH 历史出现相同 session+文本的用户消息时自动移除回显（15 分钟过期兜底）。
   - 真机日志验证：重启网关后打开当前会话，`DSH history hydrated: session-a47141bd-c messages=31 pages=8`，随后 `messages=52` 的完整快照/29 条 upsert 到达手表，会话重新显示历史消息。
3. 手表端 `AgentStore.kt` / `AgentRuntime.kt`
   - 未含 DSH 完整回显的本地用户消息以 `PendingEcho(id, sessionId, text, time, at)` 写入 `agent_runtime.xml` 的 `local_echoes_v1`（15 分钟有效），快照合并时用 `trim()` 文本去重；收到匹配的 `dsh-*` 用户消息时移除。
   - App 重启时在 `AgentRuntime.ensureStarted()` 中恢复这些消息，因此即使网关/DSH 暂时没有回显，退出重进仍能看到自己发出的记录。
4. 验证
   - mock 网关下从手表输入并发送 `sync_ok_001` → mock 日志 `prompt from watch`、prefs 出现 `local_echoes_v1`。
   - 杀掉并重启 mock 网关（内存清空，s1 快照不含该消息）后 force-stop + 重启 App：`sync_ok_001` 仍显示（`docs/data/watchagent-echo-restored-20261229.png`）。
   - 网关单元测试：乐观回显在 DSH 未回显时保留在快照中；DSH 出现同文本用户消息后回显被清除且只保留真实记录。

### B. 会话阅读布局（`AgentApp.kt` / `WatchMetrics.kt` / 新 `CircularReaderView.kt`）

- 删除会话列表内的标题/状态大卡片与重复待审批条（底部已有审批胶囊）；列表裁切在顶栏下方，文字不再顶到按钮后面。
- 消息外层整行 `combinedClickable`：轻点进入全屏阅读器，长按复制；修复气泡上的 pointerInput 在部分场景不触发的问题。
- 助手消息全宽显示，用户消息右对齐且最宽 214dp；横向列表边距 6dp；气泡圆角 15dp、边框 1.5dp、内边距 8×5dp、字号 15sp / 行高 20sp；移除 `edgeScale` 的缩放与淡出。
- 活动卡折叠态只保留一行（活动文案 + “N 步 ▾”），点击整行才展开最近 3 步。
- `WatchMetrics`：composer 上下内边距 6→4dp、最小输入高度 21→20dp，压缩输入条，多留一行文字。
- 新增 **`CircularReaderView`**：全屏圆形自适应分页阅读器。
  - 固定 15sp 字号、左对齐；每行按该行圆心位置的圆弦宽度计算可用宽度，不裁到表圈；
  - 每页最多容纳基于内容区高度的整数行；文本自动分页；顶部返回按钮 + 时钟；底部圆点显示页码；
  - 轻点左右区域、上下/左右滑动或点击屏幕左右半边翻页；
  - 修复长消息阅读面积小的问题，长文本可整页阅读。
- 真机截图：`docs/data/watchagent-reading-session-20261229.png`、`watchagent-reader-page1-20261229.png`、`watchagent-reader-page2-20261229.png`。

### C. 语音助手字幕显示模式（`VoiceOrbView.kt`）

- 字幕从“整段居中 + 自动缩小字号 + 后缀高亮”改为**固定几何、固定 12.5sp 字号、固定行距（1.30x）的分页/尾页显示**：
  - 圆环下方固定区域（`0.625h..0.92h`），每行按圆弦宽度换行；每页最多 4 行；底部小圆点表示页数（>7 页显示 `n/m`）。
  - **回复**（phase=PLAYING）：固定显示当前回复，轻点左/右半屏翻页（约 300ms 延迟以区分双击退出）；新回复到达重置到第 1 页；不再因为字幕变长而改字号或重新居中。
  - **识别转写**（RECORDING/CONNECTING/WAITING 且 transcript 非空）：仅显示当前转写内容的最后一页（固定字号/固定位置），不会再出现旧回复与部分识别结果来回切换；播放回复期间收到下一轮 partial 不会覆盖回复。
  - 去掉后缀 accent 颜色渐变高亮、删除旧的 `drawCircularSafeSubtitle` 与自动缩放循环。
- 模拟验证：debug-only `VoicePreviewActivity`（`watch-app/app/src/debug/`，仅 debug 构建；`--es mode reply|partial|short|transcript|grow`）在真机渲染确定性状态：
  - `reply` 与 `partial`（播放回复中到达下一轮识别片段）两帧的字幕区域文字、字号、位置完全一致（截图 `watchagent-voice-reply-stable-20261229.png` / `watchagent-voice-partial-during-play-20261229.png`）；
  - 多页回复翻页正常（`watchagent-voice-reply-page2-20261229.png`）；
  - 长转写显示尾页稳定（`watchagent-voice-transcript-tail-20261229.png`）；`grow` 连续增长帧字号/位置不变。
- 注：本次仅验证显示模式与状态切换；未改动语音识别/TTS 后端，未重新测试真实语音通话全链路。

### D. 顺带修复守护脚本抖动（`tools/watchagent-keeper.py`）

- `find_dsh_port` 支持缓存端口、已有 relay 的 `--dsh-port` 提示、DSH 进程监听端口与中继端口归属判断；DSH 忙碌时不会误报“port not found”。
- `start_relay` / `start_gateway` 启动后通过 `wait_port` 等待实际监听再返回，避免 4 秒巡检在网关尚未绑定端口时重复拉起第二个网关。
- 真机守护日志不再出现重复的 `DSH Web port not found` / 双启 gateway。

## 本轮涉及文件

- 手表 App
  - `watch-app/app/src/main/java/com/scarlet/watchagent/network/AgentStore.kt`
  - `watch-app/app/src/main/java/com/scarlet/watchagent/network/AgentRuntime.kt`
  - `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt`
  - `watch-app/app/src/main/java/com/scarlet/watchagent/ui/WatchMetrics.kt`
  - `watch-app/app/src/main/java/com/scarlet/watchagent/ui/CircularReaderView.kt`（新增）
  - `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceOrbView.kt`
  - `watch-app/app/src/debug/AndroidManifest.xml`、`watch-app/app/src/debug/java/com/scarlet/watchagent/debug/VoicePreviewActivity.kt`（新增，仅 debug）
- 本机链路
  - `tools/mock-gateway/dsh_bridge.py`
  - `tools/mock-gateway/server.py`
  - `tools/watchagent-keeper.py`

## 验证记录（2026-12-29）

- 构建：`cd watch-app && gradle --no-daemon :app:assembleDebug --console=plain` → `BUILD SUCCESSFUL`。
- 安装到 `192.168.137.184:37729`（Galaxy Watch7 / SM-L310）。
- 真实会话：重启网关后进入会话，网关日志 `DSH history hydrated ... messages=31 pages=8`，随后同步 `messages=52`，真机会话恢复历史；截图见 `docs/data/watchagent-reading-session-20261229.png`。
- 阅读器：mock 静态消息轻点气泡 → 全屏阅读器；长文本分 2 页，轻点右侧翻页成功（`watchagent-reader-page1-20261229.png` / `watchagent-reader-page2-20261229.png`）。
- 消息持久化：mock 网关重启清空内存后，App 重启仍显示本地持久化的发送记录（`watchagent-echo-restored-20261229.png`）；网关乐观回显合并/去重单元测试通过。
- 语音字幕：debug 预览 Activity 四张模拟截图；`partial` 不覆盖正在播放的回复。
- 收尾：恢复真实公网 endpoint `wss://39.108.93.52:10020/ws/agent`、移除 adb reverse、清除测试 `local_echoes_v1`；按用户要求全部完成后关闭手表 Wi-Fi。
