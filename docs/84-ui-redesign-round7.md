# UI 重做：主动横幅避让 + 审批页顶部渐隐（2026-12-26 19:32–19:35）

目标 `goal-ae16af96-62f0-4b81-9afc-01180e0c4894` 第 5 轮，修复上轮巡检记录的两个重叠问题。

## 修改

1. **主动横幅避让语音卡**
   - 原位置 `Alignment.TopCenter + top = headerTop+headerButton+6dp`（约 80dp），会盖住首页「说句话」卡片顶部。
   - 改为 `Alignment.BottomCenter + bottom=20dp + 左右 44dp` 的细长琥珀 snackbar：字号 10sp、单行省略、左右边距 44dp、padding 6dp；不再遮住首页主要入口；点击仍跳转目标页。
2. **审批列表/详情顶部 TimeText 重叠**
   - 在 `ApprovalsScreen` 与 `ApprovalDetailScreen` 的 `TimeText` 下方各加 34dp 高的顶部渐隐（Background 92% → 70% @0.65 → 透明），滚动内容进入 TimeText 区域时被压暗，避免「19:28」压在正文上的硬重叠。
   - 顺手把 `ApprovalDetailScreen` 参数列表后误并到一行的 `val view` 排版修正。

## 构建与验证

- `:app:assembleDebug` BUILD SUCCESSFUL（1m）；APK 通过 ADB 安装成功（`Success`）。
- 本轮后半段再次尝试用 Mock 网关切端点做实拍复验时，自动化点击序列误入会话页，未获得修复后的首页/详情截图；为不打扰用户已将端点保持公网、reverse 恢复 `8765→8765`、停掉 Mock、恢复 15s 息屏并 force-stop WatchAgent。
- **待验证**：修复后的主动横幅位置、审批详情顶部渐隐效果（需要下一轮用更稳健的导航脚本复拍）。

## 说明

- 上一轮记录的其他待办（语音 Orb 实拍、清理空白测试会话）仍未完成。
