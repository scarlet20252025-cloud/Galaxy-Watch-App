# 语音筛选会话：session_search（2026-12-26 04:27）

参考 DSH Watch「搜索历史会话」能力，先做语音驱动的轻量版：说一句话，首页按标题/工作区/预览筛选会话，不新增常驻搜索框，避免占用小屏空间。

## 服务端（PC + 远端语音网关）

- `tools/mock-gateway/voice_actions.py`：
  - `ALLOWED_ACTIONS` 增加 `session_search`；
  - 快速指令（不走 LLM）：
    - `搜索会话 <关键词>` / `查找 <关键词>` / `筛选会话 <关键词>` / `找一下关于 <关键词> 的会话` → `{"action":"session_search","target":"<关键词>"}`；
    - `清除搜索` / `取消搜索` / `清空筛选` / `清除筛选` → `{"action":"session_search","target":""}`；
    - 排除 `设置/审批/待审批/首页` 等已被其它指令占用的关键词。
- `tools/mock-gateway/voice_agent.py`：系统提示补充 `session_search(target=会话标题/关键词，空字符串表示清除筛选)`，LLM `watch_action` 也能调用。
- 单测 `test_voice_actions.py::test_session_search` 覆盖「搜索会话 天气」「找一下关于手表的会话」「清除搜索」「搜索设置」。
- 已 `scp` 同步 `voice_actions.py`、`voice_agent.py` 到远端 `C:\Users\PCserver\watch-gateway\tools\mock-gateway\`，并重启计划任务 `WatchVoiceGateway`；远端日志显示 `sherpa TTS prewarmed in 1.47s`、`mock gateway listening ws://0.0.0.0:8766/ws/agent`。

## 手表端

- `AgentApp` 新增 `searchQuery` 状态；语音动作执行器处理 `session_search`：设置筛选词、清空当前会话、返回首页。
- `HomeScreen`：
  - 当筛选词非空时，在连接状态下方显示可点击的「搜索：<关键词> ×」标签，点按清除；
  - 首页只展示标题/工作区/preview 包含关键词的会话，置顶/工作区/归档分区基于过滤后的列表重新计算；
  - 无匹配时显示「没有匹配「xx」的会话，点上方搜索标签清除。」。
- 通过语音「清除搜索」也会把 `searchQuery` 置空，回到全部会话。

## 验证

- 网关单测：`Ran 33 tests ... OK`（新增 1 项，原 32 项不回归）。
- `:app:assembleDebug`：BUILD SUCCESSFUL in 42s；APK 安装 Success；`reverse` 已恢复并启动 App。
- 未在手表上做语音实说测试（夜间静音）；`session_search` 的 UI 状态与清除标签需用户醒来后用语音「搜索会话 手表」验证；服务端解析和手表构建已通过。

## 文件

- 修改：`voice_actions.py`、`voice_agent.py`、`test_voice_actions.py`、`ui/AgentApp.kt`
- 新增：`docs/67-voice-session-search.md`
