# 语音操作单元测试补齐 + 静音状态（2026-12-26，第 7 轮）

用户休息期间不触碰手表、不播放任何声音；本轮只在 PC 侧做无设备验证。

## 1. 新增 `tools/mock-gateway/test_voice_actions.py`（9 项）

覆盖 `parse_fast_command` 与 `VoiceAgent.reply_with_action` 的快路径（不联网、不调用 LLM）：

| 测试 | 覆盖内容 |
|---|---|
| `test_navigation` | 打开设置 / 回到首页 / 打开审批 / 返回 → navigate 的 settings/home/approvals/back |
| `test_approval_requires_pending` | 有 2 项待审批时“允许/拒绝”出 action；0 项时只回复“现在没有待审批的事项”且无 action |
| `test_session_lifecycle` | 新建 / 停止生成 / 当前会话 / 会话设置 / 打开会话按标题命中；不存在的标题无 action |
| `test_workspace_scoped_new_session` | 在工作区X新建会话 / 在工作区 X 里新建一个会话 → target=工作区 |
| `test_rename_pin_archive` | 重命名为测试标题 / 重命名当前会话为我的测试 / 置顶 / 取消置顶 / 归档 / 恢复归档 |
| `test_effort` | 高 / 均衡 / 极致 / 关闭 → high/medium/ultra/off；“超高”不误触发 |
| `test_prompt_and_volume` | 跟当前会话说 你好 / 音量± / 音量调到50 / 退出 |
| `test_wakeword` | 开启/关闭语音唤醒 |
| `test_agent_fast_path_without_llm` | `VoiceAgent(api_key="bogus").reply_with_action("把思考强度调到高", ...)` 无网络直接返回 `session_effort/high` |

运行结果（venv-sherpa Python 3.12）：

```
python -m unittest test_voice_actions -v
Ran 9 tests in 0.006s
OK
```

现有回归（同时重跑）：

```
python -m unittest test_dsh_voice test_voice_pipeline -v
Ran 20 tests in 3.965s
OK
```

合计 **29 项单元测试通过**（PC 侧，不涉及手表）。

## 2. 与设备无关的既有状态（复核）

- 手表：`STREAM_MUSIC` 静音（`Muted: true`，`streamVolume: 0`）；`com.scarlet.watchagent` 已 force-stop，
  `ps` 无进程；屏幕 15s 自动息屏、非常亮。
- 本地控制面网关：真实 DSH 网关运行中（job `bash-57eda877cfad4f2a`）；Mock 网关已停。
- 远端 10.13.24.1 `WatchVoiceGateway` 保持运行，最新 `voice_actions.py`/`voice_agent.py`/`server.py`。
- 已安装 APK 包含：会话页顶部“助手”胶囊入口（`docs/58`）、工作区折叠、按工作区新建、动态输入框、
  主动横幅/通知、singleTop 入口、session_effort 等。

## 3. 醒来后的优先真机验证清单（未完成）

1. 会话页顶部“助手”胶囊的视觉间距与点击 → 语音球是否出现（静音状态下可先看 UI，验证完继续静音）；
2. 解除静音后（用户同意）在 Mock 网关上做语音“允许/拒绝”审批端到端（横幅、approvals list、
   `approval.respond` 转发与计数递减）；
3. 若需要，加模型切换语音（当前仅支持 effort、会话管理、导航、音量、唤醒开关、发送消息等）；
4. 整日耗电/长时稳定性验收（KWS、助手常驻、通知动态更新）。
