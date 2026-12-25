# 会话页“助手”可视化入口 + 静音收尾（2026-12-26，第 6 轮）

## 用户反馈

> “我要睡觉了，你静音一下，你说话现在它是听不见的。以及你刚刚那个会话界面又是如何唤出语音助手的，搞一个人类也能使用的功能窗口。但别太维和别太丑要有优秀的功能嵌入考虑和审美设计”

两个问题：
1. 会话界面里只有输入框的麦克风（对话内语音输入），没有人类能一眼看到的“语音助手”入口；
   之前唤醒助手只能靠唤醒词、首页“说句话”卡片、Tile/通知或 adb 广播，在会话页里不可发现。
2. 需要立即把手表静音，停止测试/语音，避免休息时被打扰。

## 1. 会话页顶部居中“助手”胶囊入口（模拟图中中心按钮的思路）

- 位置：`SessionDetailScreen` 顶部中央，返回（左）与齿轮（右）两个 40dp 按钮之间；
  - 尺寸 58–72dp 宽 × 28dp 高，圆角 14dp，`top = headerTop + 3dp`，在 TimeText 下方、不压表圈；
  - 视觉：深海玻璃底 `#E612384A` + 青色 1dp 描边 `Accent@55%`；左侧新增手绘 `orb`（同心光环）图标 14dp，
    右侧 11sp Medium “助手”；
  - 点击调用 `startQuickVoice`（全局语音助手：全屏 AGSL 语音球 + 独立 VoiceAgent/上下文/动作）。
- 明确区分两个入口：
  - 顶部 **“助手”胶囊** = 全局语音助手（说句话/操作手表和 DSH，会出声、有悬浮球）；
  - 输入条里的**麦克风** = 对话内语音输入（只转写为文字填入输入框，不调用 LLM/TTS，无悬浮球）。
- 空会话提示文案更新为：“暂无消息。在下方打字或点麦克风转文字；点顶部「助手」唤起全局语音助手。”
- 交互：若对话内语音输入正在聆听/识别，点“助手”会先取消转写（`VoiceRuntime.startQuickVoice`
  在 conversation 模式下调用 `cancelForInterrupt`），再启动助手，不会两个麦克风打架。

相关文件：
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/DeepSeaUi.kt`（新增 `orb` 图标）
- `watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt`（`SessionDetailScreen(onOpenAssistant)` + 胶囊 + 提示文案）
- `watch-app/app/src/main/java/com/scarlet/watchagent/voice/VoiceRuntime.kt`（从对话输入切换到助手）

## 2. 构建与状态

- `:app:assembleDebug` 成功；APK 已安装到 `192.168.137.184:38419`。
- 因为用户明确要休息并要求静音，安装后没有在手表上触发语音/播放任何声音；**胶囊的视觉截图与
  点按验证留到下一轮用户醒来后进行**。
- 静音与收尾（03:22–03:26）：
  - Mock 测试网关已停止，恢复真实 DSH 控制面网关（job `bash-57eda877cfad4f2a`）；
  - 手表 `STREAM_MUSIC` 设为静音：`dumpsys audio` 显示 `Muted: true`、`streamVolume:0`；
  - `am force-stop com.scarlet.watchagent`，进程列表无 watchagent；
  - `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、`svc power stayon false`；
  - 手表正在无线充电（低电量），未再触发语音助手/WakeWord/TTS。

## 3. 待下一轮

- 视觉验证“助手”胶囊与返回/齿轮的间距、点击是否唤起 Orb、与麦克风转写的切换；
- 在测试会话上补做语音“允许/拒绝”审批动作的 Mock 端到端（本轮因静音中止）；
- 继续补齐模型选择、消息复制/引用等辅助功能与耗电验收。
