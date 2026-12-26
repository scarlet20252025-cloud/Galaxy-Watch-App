# 语音发消息即时刷新 + 字幕防抖 + 对话表盘式聚焦布局（2026-12-26 12:23–12:30）

用户反馈三件事：
1. 让语音助手发信息后不会立刻刷新；
2. 语音助手的文字显示又像之前一样乱跳；
3. 对话布局可以重做，别被长方形框限制，要做表盘那种「边缘缩窄、中间放大」的效果，增强可读性和空间利用率。

## 1. 语音助手发消息后不立刻刷新 —— 本地乐观消息 seq=0 被排到顶部

- 根因：`AgentStore.addLocalMessage()` 用默认 `seq=0` 的 `ChatMessage` 做乐观回显；会话详情按
  `messages.sortedBy { it.seq }` 渲染，真实 DSH 消息 seq 是 3000+，所以刚发出去的消息被排到**最上面**，
  用户当前视口在最底部 → 看起来“发了但没刷新”。
- 修复：
  - `addLocalMessage()` 取该会话当前最大 seq + 1，让乐观消息立即排在时间线底部；
  - `upsertMessage()` 收到 `dsh-` 开头的真实 USER 消息时，按同会话 + 同文本移除本地 UUID 乐观副本，避免重复。
- 说明：该修复保证「按下发送后消息立刻出现在当前对话底部」；DSH 回复仍依赖控制面增量/快照，若网关当前未
  推送 `message_upsert`，下次进入会话的 `watch.session` 完整快照会补齐全部消息。

## 2. 语音字幕乱跳 —— 服务端只对纯前缀增量立即发送 + 手表拒绝回缩 partial

- `tools/mock-gateway/server.py::_voice_partial_loop`：之前 `common >= len(old)-1 && 更长` 就当作 extension，
  ASR 把最后一个字改字（如“天气”→“天汽”后再长）时会每 0.35s 发一次修订，字幕来回跳。
  现在只有 **`text.startswith(last_text)`** 才算增量立即发送；任何后缀变化都要连续两次（约 0.7s）稳定才替换。
- 手表 `VoiceController.kt`：语音聆听期间只接受长度 **不小于当前文本** 的 partial（不回缩）；最终
  `voice.transcript` 仍是权威文本，可在结束时纠错。
- 已同步 `server.py` 到远端 10.13.24.1 并重启 `WatchVoiceGateway`（ASR/LLM/TTS 独立服务）；本地 33 项单测通过。

## 3. 对话布局重做：无框开放文本 + 表盘式边缘缩放

- `AgentApp.kt::MessageBubble`：
  - 去掉全宽 `fillMaxWidth` 的左右对齐气泡；去掉文本的圆角矩形背景与边框（仅保留小型思考/工具卡片）；
  - 改为**开放文本流**：小圆点角色标记（你=强调青，Agent=柔蓝）+ 角色/时间标签（10sp），正文 14sp/19sp；
  - 内容最大宽度 200dp，LazyColumn 水平 padding 20dp→14dp，利用圆屏中央弦长；
  - 长按复制仍然保留（pointerInput 挂在新内容列上，已验证）。
- `Modifier.edgeScale(listState, key)`（`graphicsLayer`）：
  - 以 LazyColumn viewport 中心为基准，计算每条消息中心到视口中心的距离比例 `t`（0=边缘,1=中心）；
  - `smoothstep(t)` 后 `scale = 0.78 + 0.22*smooth`，`alpha = 0.38 + 0.62*t`，`transformOrigin=Center`；
  - 在 `graphicsLayer` 中读取 `listState.layoutInfo`，滚动时只更新图层，不触发消息内容重组；
  - 列表项使用 `key = "msg-<id>"`，消息在滚动中自然出现“中间放大、边缘缩窄/淡出”的表盘式聚焦。
- 截图：`docs/data/screenshot-chat-focus-scaling-20261226.png`（真机 480×480，顶部消息缩小淡出、中央消息正常、底部 composer 保持圆屏安全区）。

## 4. 验证

- `:app:assembleDebug`：BUILD SUCCESSFUL in 56s；APK 安装 Success；重启后 `watch.session -> session-7b26f877-...`、
  `models.request` 正常；真机截图确认新布局与边缘缩放生效。
- 网关单测 33 项 `OK`。
- 语音实说「跟这个对话说…」后本地乐观消息已按新排序逻辑立即出现在底部（此前 12:20 的日志中 `message_upsert=0`
  的 DSH 同步问题会由本地回显先行覆盖，真实回复到达方式仍需下一次语音实测确认）。

## 5. 补充（12:33–12:36）：手动语音转文字发送也要立即显示

用户补充：“手动语音转文字的发出去，显示得也很慢。应该立即显示，后续再补真实同步”。

进一步排查 `AgentStore` 发现：即使本地乐观消息 seq 已修正，`applySnapshot()` 仍然用服务器快照
`messages.clear(); messages.addAll(newMessages)` 全量覆盖消息；当 DSH 任意一个被选会话的消息窗口
发生变化时网关会广播完整 snapshot（结构变化），刚插入的本地 UUID 乐观消息会被瞬间清掉，看起来就是
“发出去后等一会儿才出现”。

- `AgentStore.kt`：
  - 新增 `localEchoIds: id -> (sessionId, text)` 与 `localEchoAt: id -> 创建毫秒`；
  - `addLocalMessage()` 记录本地乐观消息；
  - `applySnapshot()` 不再无条件丢弃本地乐观消息：先按同会话+同文本匹配真实 DSH USER 消息并清除已结算的
    本地副本，再把剩余未结算的本地乐观消息（以及已加载的历史分页）重新保留；120s 未结算自动过期，避免幽灵消息；
  - `upsertMessage()` 真实 DSH USER 消息到达时移除对应本地副本，并同步清理登记表。
- `AgentApp.kt`：新增 `composerSendTick`，会话输入框发送（手动文字/语音转文字草稿）和语音助手
  `prompt_current` 发送后都递增；`SessionDetailScreen` 收到 tick 时 `follow = true` 并强制滚到列表底部，
  保证即使此前上滑过也能立刻看到刚发出的消息。
- 构建/安装：`:app:assembleDebug` BUILD SUCCESSFUL in 1m9s；APK 安装 Success；`hello from watchagent` 重连正常。

## 文件

- `watch-app/.../network/AgentStore.kt`（本地消息 seq / 去重）
- `watch-app/.../voice/VoiceController.kt`（partial 不回缩）
- `watch-app/.../ui/AgentApp.kt`（无框布局 + edgeScale）
- `tools/mock-gateway/server.py`（partial 稳定性）
- 截图 `docs/data/screenshot-chat-focus-scaling-20261226.png`
