# UI 重做：审批渐隐/首页三审批/VoiceOrb 新配色真机复验（2026-12-26 19:40–19:44）

目标 `goal-ae16af96-62f0-4b81-9afc-01180e0c4894` 第 7 轮。手表恢复 ADB 后，安装最新 APK（含最近供应商置顶/8s 乐观超时）并用 Mock TLS 网关复验。

## 验证结果

1. **首页（3 项待审批）**
   - Mock 连接后首页显示 `3 项待审批 · 说“允许”`、`3 项审批待处理`，无遮挡、无提前的黑色遮罩；截图 `docs/data/screenshot-home-3pending-obsidian-20261226.png`。
   - 主动横幅已改到底部；本轮截图时横幅的 10s 展示期已过，未捕获瞬时状态（代码位置已编译安装）。
2. **审批详情顶部渐隐**
   - 打开审批详情并上滑后截图 `docs/data/screenshot-approval-detail-scrim-obsidian-20261226.png`：顶部 `TimeText` 下的正文被渐隐压暗，不再出现时间数字直接压在正文上的硬重叠；按钮 `允许一次` / `拒绝` 正常。
3. **VoiceOrb（墨海配色）真机实拍**
   - `am start --ez start_voice true` 成功拉起系统悬浮窗（logcat：`WindowManager: ... ty=APPLICATION_OVERLAY`、`VoiceController: voice ws open ...`、`command audio source=6`）；
   - 截图 `docs/data/screenshot-voice-orb-obsidian-20261226.png`：近黑背景 + 冷青液态球 + `请说指令…` 文案，配色与墨海 UI 一致。
   - 双击屏幕退出悬浮球成功，随后经设置页切回公网 `wss://39.108.93.52:10020/ws/agent`，首页恢复真实 DSH 连接（`1 个任务运行中`）；停止 Mock、恢复 reverse 8765→8765、恢复 15s 息屏并 force-stop。

## 提交内容

- 真机截图：`docs/data/screenshot-home-3pending-obsidian-20261226.png`、`screenshot-approval-detail-scrim-obsidian-20261226.png`、`screenshot-voice-orb-obsidian-20261226.png`。
- 本轮也安装了上一轮构建的「最近使用供应商置顶 / 8 秒乐观超时」APK，但未单独点测该排序（下轮可验证）。

## 剩余待办

- 主动横幅底部瞬时状态实拍；
- 引导态/空态插画统一、App 图标的 launcher 实拍检查；
- 全页面圆屏巡检收尾（首页/详情/会话设置/全局设置/诊断/审批/Orb 已基本覆盖）。
