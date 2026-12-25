# 常驻通知「查看审批」直达 + 深链导航（2026-12-26 04:30）

## 目标

有审批待处理时，用户从手表通知栏点一下就能进入审批页，而不是只能先打开 App 再找横幅；
同时给其他通知/深链预留统一的页面跳转入口。

## 实现

- `VoiceRuntime.kt`：新增 `navRequest: StateFlow<String?>`、`requestNavigation(target)`、`clearNavigation()`；
  页面请求保存在 StateFlow 中，冷启动时也不会丢。
- `MainActivity.kt`：
  - 新增 `EXTRA_OPEN_TARGET = "open_target"`；
  - `onCreate` / `onNewIntent` 调 `handleOpenTarget(intent)`，读取 `open_target`（`approvals`/`settings`/`home`）后调用 `VoiceRuntime.requestNavigation` 并清除 extra。
- `AgentConnectionService.kt`：
  - `buildNotification(text, pending)` 在 `pending > 0` 时追加一个 **「查看审批」** action，
    PendingIntent 带 `MainActivity.EXTRA_OPEN_TARGET=approvals`；
  - `startAsForeground` / `refreshNotificationText` 传入当前待审批数，通知文本与 action 同步按需出现。
- `AgentApp.kt`：新增 `LaunchedEffect(Unit)` 收集 `VoiceRuntime.navRequest`，映射：
  `approvals -> Screen.Approvals`、`settings -> Screen.Settings`、`home -> Home`，处理完调用 `clearNavigation()`。

## 验证

- `:app:assembleDebug`：BUILD SUCCESSFUL in 43s；安装 Success。
- 真机深链验证（无语音、无审批）：
  `adb shell am start -n com.scarlet.watchagent/.MainActivity --es open_target approvals`
  → UI dump 显示 `['← 返回', '0 待审批', '目前没有待审批请求。后台收到新请求后会在这里出现。']`，
  证明 `open_target` → `VoiceRuntime.navRequest` → `Screen.Approvals` 链路正常。
- 通知 action 的 PendingIntent 与深链使用同一 extra，逻辑一致；有真实待审批时点通知上的「查看审批」
  会走同一入口（未在真实审批事件下点按验证，当前 DSH 审批策略为 never ask）。

## 文件

- 修改：`VoiceRuntime.kt`、`MainActivity.kt`、`AgentConnectionService.kt`、`AgentApp.kt`
- 新增：`docs/68-notification-approval-action.md`
