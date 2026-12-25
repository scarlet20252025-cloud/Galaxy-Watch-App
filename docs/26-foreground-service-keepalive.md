# 前台服务保活：让控制面连接在后台/灭屏期间不断开（2026-12-25 第 15 轮）

## 问题

之前 App 一退到后台或手表灭屏，`AgentRuntime` 的 WebSocket 连接容易断开，表盘复杂功能
读到 `AgentRuntime.store` 的状态变成「离线 / —」，即使网关本身正常。目标要求控制面
WebSocket 客户端在后台/断线场景下仍可用，因此增加一个前台服务维持进程和连接。

## 实现

- 新增 `watch-app/app/src/main/java/com/scarlet/watchagent/service/AgentConnectionService.kt`
  - `onCreate`：创建低优先级通知渠道 `agent_connection`（无声音、无振动、不显示角标），
    调用 `startForeground(1001, notification, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`，
    随后 `AgentRuntime.ensureStarted(applicationContext)`；
  - `onStartCommand`：再次调用 `ensureStarted`，返回 `START_STICKY`；
  - 通知标题 `WatchAgent`，副标题 `已连接网关，保持后台值守`，点击打开 `MainActivity`；
  - `start(context)` 只能由 `MainActivity.onCreate` 触发（避免从复杂功能/广播后台启动
    FGS 被系统拒绝）。
- `MainActivity.onCreate`：
  - Android 13+ 若没有 `POST_NOTIFICATIONS` 则请求一次；
  - 调用 `AgentConnectionService.start(applicationContext)`，异常则静默吞掉（不影响 UI 内连接）。
- `AndroidManifest.xml`：
  - 新增 `POST_NOTIFICATIONS`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` 权限；
  - 注册 `.service.AgentConnectionService`（`exported=false`、`foregroundServiceType="specialUse"`，
    property `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明为网关 WebSocket 保活）。

## 真机验证（SM-L310，2026-12-25 16:23–16:26）

- 安装并启动后 `dumpsys activity services com.scarlet.watchagent` 显示：

```
ServiceRecord{... com.scarlet.watchagent/.service.AgentConnectionService ...}
isForeground=true foregroundId=1001 types=0x40000000 foregroundNoti=Notification(channel=agent_connection ... ONGOING_EVENT ...)
```

- 系统日志 `Background started FGS: Allowed ... uidState: TOP`，说明从可见 Activity 启动 FGS 成功；
- 按 HOME 回表盘后网关日志仍显示一个客户端在线；灭屏 65 秒（`mWakefulness=Dozing`）后再看网关
  日志没有任何 `client disconnected`，说明前台服务保持进程、WebSocket 未断；唤醒后界面正常。
- 已知系统提示：`ForegroundServiceTypeLoggerModule: ... does not have any types` 是 Samsung
  对 specialUse 类型的提示日志，`isForeground=true` 且 types 实际为 `0x40000000` 已生效。
- 注意：表盘复杂功能仍受系统 `ComplicationDataRateLimitedEvaluator` 调度，显示状态有一定延迟；
  这与保活无关，详见 docs/19。

## 后续

- 可增加设置项让用户暂停/恢复前台保活（目前 App 启动即自动开启）。
- 真正长时间驻留/常亮/耗电需要按 docs/06 做受控基线；本轮先完成连接保活验证。
