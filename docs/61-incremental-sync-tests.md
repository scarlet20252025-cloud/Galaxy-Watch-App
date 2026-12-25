# Agents Anywhere 风格增量同步单元测试（2026-12-26，第 9 轮）

用户休息中：本轮仍只做 PC 侧代码/测试，不触碰、不唤醒手表，保持静音。

## 1. 新增 `tools/mock-gateway/test_incremental_sync.py`（2 项）

直接实例化 `server.Gateway`（子类捕获 `broadcast` / `send`，用 `FakeClient` 捕获 `message.upsert` 帧），
验证 `apply_dsh_state()` 的增量投影逻辑：

1. **初始快照 → 会话增量 → 按订阅过滤消息 → 审批差量 → 结构变化触发全量快照**：
   - 首次 state → 仅广播一份完整 `snapshot`（含 s1/s2）；
   - s1 的 preview 变化并新增消息 m2 → 广播 `session.delta`，且 `message.upsert(m2)` 只写给
     `watch_targets[c1]=="s1"` 的客户端 c1；订阅 s2 的 c2 收不到；
   - 新增 s2 消息 m3 → 只写给 c2，c1 收不到；
   - 新增审批 a1 → 广播 `approval.requested`（不带消息 upsert）；
   - 新增会话 s3 → 结构变化，广播全量 `snapshot`（含 s1/s2/s3）；
   - 删除一条消息 → 结构变化，广播全量 `snapshot`。
2. **无变化**：`changed=False` 的 state → 不广播、不写客户端帧。

日志输出可见计数：
`DSH incremental: session_delta=1 message_upsert=1`、
`DSH incremental: session_delta=0 message_upsert=1`、
`DSH incremental: session_delta=0 message_upsert=0 approvals=1`。

## 2. 全量回归（PC 侧）

```
python -m unittest test_incremental_sync test_voice_actions test_dsh_voice test_voice_pipeline -v
Ran 32 tests in ~0.8s / OK
```

（其中 `test_incremental_sync` 2 项、`test_voice_actions` 10 项、`test_dsh_voice`+`test_voice_pipeline` 20 项。）

## 3. 设备状态

- 手表未做任何 ADB 操作：`STREAM_MUSIC` 仍静音（`Muted:true, streamVolume:0`）、
  `com.scarlet.watchagent` 已 force-stop、屏幕 15s 息屏；
- 本地真实 DSH 控制面网关（job `bash-57eda877cfad4f2a`）运行中；远端语音网关为最新版本；
- 上一轮构建的 `session_model` 手表 APK 仍待用户醒来后安装；本轮无新增手表安装。
