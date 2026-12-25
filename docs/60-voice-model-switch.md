# 语音切换模型（session_model）+ 上下文模型目录（2026-12-26，第 8 轮）

用户休息中：本轮仅 PC 侧开发/构建/测试，不安装、不启动、不触碰手表，保持静音。

## 1. 新增 `session_model` 语音动作

用户说“把模型切换到 XXX / 切换模型为 XXX / 更换模型到 XXX”时，助手直接调用 `session.model`：

服务端（`tools/mock-gateway/voice_actions.py`、`voice_agent.py`）：

- `ALLOWED_ACTIONS` 新增 `session_model`；
- 快速指令（0 次 LLM 调用）：
  - 正则匹配 `把/当前/会话/模型 + 切换/换/改/调/设置 + 到/为/成 + <模型名或 id>`，以及
    `切换/换/更改/更换 + 模型 + <模型名或 id>`；
  - 从 `context.models`（手表附带的模型目录）中用 `_find_model` 解析：先 id/name 精确，再包含匹配（大小写不敏感）；
  - 命中返回：
    `{"action":"session_model","target":<model id>,"provider":<provider>,"name":<显示名>}`
    和确认语“好的，把当前会话模型切换到<显示名>。”；
  - 没拿到模型列表：提示先打开一次会话设置加载模型；找不到：提示没有找到模型；均不带 action，不误切。
- LLM `watch_action` 工具自动包含 `session_model`；system prompt 说明 target=模型 id/名称、provider 可选、
  可用模型在 `context.models`；`_run_tool` 对缺失目标做校验。

手表端（未安装，APK 已构建）：

- 连接成功后自动调用 `client.requestModels()` 加载模型目录（不必先打开会话设置）；
- `watchContext` 增加 `models` 数组（最多 40 个：id/name/provider/efforts），并纳入上下文刷新 key；
- `AgentApp` 的 action 执行器处理 `session_model`：
  - 优先当前会话（或运行中会话）；
  - 若 `store.models` 命中目标，使用其 provider/id；否则沿用目标与会话当前 provider；
  - 保留当前 effort（若新模型不支持该 effort，则用 `medium`，否则该模型第一个 effort）；
  - 调用 `client.setSessionModel(sid, provider, modelId, effort)`（复用已有 `session.model` 通道）。

## 2. 单元测试

`test_voice_actions.py` 新增 `test_model_switch`：

- “把模型切换到 deepseek-v4.1” → `deepseek-v4.1-flash-1214 / aliyun-dfy / DeepSeek V4.1 Flash`；
- “切换模型为 Kimi K2” → `kimi-k2 / moyuu / Kimi K2`；
- 不存在的模型 → 无 action + “没有找到模型”；
- 上下文无模型列表 → 无 action + 提示加载模型列表。

全量回归：

```
python -m unittest test_voice_actions test_dsh_voice test_voice_pipeline
Ran 30 tests in 3.888s
OK
```

## 3. 部署与静音状态

- 已上传 `voice_actions.py`、`voice_agent.py` 到 10.13.24.1 并重启 `WatchVoiceGateway`（启动日志正常）；
- 手表侧 `:app:assembleDebug` 成功；**本轮未安装 APK、未唤醒屏幕、未播放声音**，新 APK 留待用户醒来后安装验证；
- 手表仍保持 `STREAM_MUSIC` 静音（`Muted:true / streamVolume:0`）、`com.scarlet.watchagent` force-stop、无 watchagent 进程；
- 本地控制面网关（真实 DSH，job `bash-57eda877cfad4f2a`）正常运行。

## 4. 醒来后验证清单

1. 安装本轮构建的 APK（`watch-app/app/build/outputs/apk/debug/app-debug.apk`）；
2. 在测试会话上通过“助手”胶囊/一键语音说“把模型切换到 XXX”，确认网关 `dsh model set` 日志、
   中继 `/api/sessions` 的 `model/provider/effort` 更新，再切回原模型；
3. 会话页“助手”胶囊视觉/点击验证（上一轮已安装但未在静音期验证）；
4. Mock 审批的语音“允许/拒绝”端到端。
