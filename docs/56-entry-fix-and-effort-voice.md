# 一键语音入口修复（singleTop）+ 语音切换思考强度（2026-12-26，第 3 轮）

## 1. 运行中点击通知/Tile/一键语音入口不启动助手 → 已修

问题：App 已在前台时用 `am start --ez start_voice true`（等价于 Tile、表盘复杂功能、
通知 action 的 PendingIntent）只把顶部的 Activity 拉到前台，`onNewIntent` 没有触发
`VoiceRuntime.startQuickVoice`，现象是点了没反应。

修复：
- `AndroidManifest.xml` 的 `MainActivity` 增加 `android:launchMode="singleTop"`；
- 保持 `onNewIntent` 中已有的 `handleStartVoice(intent)`，且 350ms 延迟保证
  `AgentApp` 已发布首个 `watchContext`；
- 冷启动与运行中的入口现在行为一致。

真机验证（03:13，SM-L310，端口 38419）：
- App 正常启动 → 按 HOME/返回首页 → 执行 `am start ... --ez start_voice true`；
- logcat：
  `VoiceController: voice ws open turn=4a461420-...`、
  `WindowManagerGlobal#addView ... VoiceOrbView`、`VoiceOverlay: system overlay shown`；
- 远端 10.13.24.1 `voice.log` 收到的 `voice.start` 中 context 非空：
  `{"screen":"home","session_id":"","session_title":"","workspace":"肥鱼不乐园",...}`；
- 说明 Tile/通知/一键入口在 App 前台/后台都能正确唤起助手，并带上下文。

## 2. 语音助手新增“思考强度”控制（DSH session.model 的 effort）

- `voice_actions.py` 新增 `session_effort` 快速指令（不调用 LLM）：
  - “把思考强度调到高” → `{action: session_effort, target: high}`
  - “思考深度设为均衡” → medium
  - “推理力度改成极致” → ultra
  - “强度关闭” → off
  - 支持 关闭/最低/低/均衡/中/高/更高/最高/极致 → `off/low/low/medium/medium/high/xhigh/max/ultra`；
  - 不在会话中会提示先打开会话；未匹配的“超高”不会误触发。
- LLM `watch_action` 工具自动包含 `session_effort`，system prompt 标明 target 可选值；
- 手表 `AgentApp` 的 action 执行器：取当前会话（或任一运行中会话）的 provider + model，
  调用 `client.setSessionModel(id, provider, model, effort)`；服务端已有 `session.model`
  能力并会把新 effort 通过 session.delta 回写（会话设置页可见）。
- 真机/单测状态：快速指令解析已单测通过；远端 `voice_actions.py`/`voice_agent.py` 已上传并重启
  `WatchVoiceGateway`；手表新版 APK 已安装。`session_effort` 的端到端语音真机测试留待下一轮
  结合真实会话确认（避免在用户当前会话上误改强度）。

## 3. 相关运行状态

- 本地控制面网关：job `bash-85ba12f954af4a9f`（真实 DSH relay，Aap 增量、按工作区新建会话、
  主动横幅逻辑均已生效）。
- 远端语音网关：10.13.24.1 `WatchVoiceGateway`，已加载最新 `voice_actions.py`/`voice_agent.py`
  （session_rename/pin/archive/back/workspace-new/effort 等快速指令与 watch_action）。
- 手表：APK 已安装（singleTop、工作区折叠、按工作区新建、主动横幅、动态输入框、语音分模块）。
