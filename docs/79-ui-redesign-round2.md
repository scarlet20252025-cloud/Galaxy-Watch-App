# UI 重做第二轮：页面转场、聊天模型胶囊、审批页与新图标（2026-12-26 18:45–18:52）

目标 `goal-ae16af96-62f0-4b81-9afc-01180e0c4894`（25 轮）已建立并保持 active，后续继续从设计系统到全部页面/动效/图标收尾。

## 本轮完成

1. **页面级转场**：`AgentApp` 的 `when(screen)` 包进 `AnimatedContent`：淡入 180ms + 纵向位移（约 1/28 屏高，220ms），旧页淡出 120ms + 反向位移 160ms；与返回手势不冲突（不做大水平滑动）。
2. **聊天页常驻模型胶囊**：composer 正上方 34dp 胶囊 `模型 · Flash · 最高 ⌄`（AccentDim 底 + 模型 glyph + 下箭头）；点按直接进入会话设置；当 `pendingApprovals > 0` 时同一位置切换为琥珀色「待审批 · N 项 ›」，点按进审批页（只保留一行辅助胶囊）。消息底部留白同步增加 44dp；「回到最新」上移避免重叠。
3. **消息排版**：正文 14→15sp / 行高 20sp；角色标签 10→11sp；系统消息 12sp；composer 文本 14.5sp、背景换到 `SurfaceRaised` 92% 不透明；助手入口胶囊背景换新色。
4. **审批页重做**：
   - 列表：44dp 返回圆钮 + 标题 + 数量；空态图形 + 两行说明；审批卡 20dp 圆角、琥珀圆点 + 工具名 + 时间 + 2 行摘要 + 「查看详情并决定」箭头。
   - 详情：44dp 返回 + 琥珀「需要确认」；工具名 + 16sp 摘要；详情卡；**纵向 52dp「允许一次」（琥珀实底深色字）+ 48dp「拒绝」（SurfaceRaised + Danger 字）**；去掉绿色允许按钮，符合琥珀=审批的语义。
5. **App 图标重绘**（`res/drawable/ic_launcher.xml`）：近黑圆底 + 冷青轨道/核心球 + 青绿卫星点 + 琥珀小点，呼应「墨海」设计语言。
6. **短会话标题/活动卡不再被顶栏压住**：只有存在真实消息（`ordered.isNotEmpty()`）时才自动滚底；纯 live 步骤卡/空会话保持在 `contentPadding` 之下。

## 真机截图

- 首页：`docs/data/screenshot-ui-home-obsidian-20261226.png`（已覆盖为新版）
- 聊天页（模型胶囊 + 重新排版步骤卡）：`docs/data/screenshot-ui-chat-model-capsule-20261226.png`
- 会话设置首屏/模型列表：`docs/data/screenshot-ui-session-settings-obsidian-20261226.png`、`docs/data/screenshot-ui-models-obsidian-20261226.png`

## 验证

`:app:assembleDebug` 成功（多次 BUILD SUCCESSFUL）；ADB 安装成功；uiautomator 确认聊天页出现 `模型 · Flash · 最高`，会话设置确认 `当前模型 / 思考 · 最高 / deepseek-v4.1-flash-1214 / 切换模型 / 162 个 / 阿里云大肥鱼 / 当前 / 2 个模型 / qwen4-max`。

## 后续（goal 继续推进）

- 全局设置页把「能力/诊断」降到二级「关于与诊断」页，首屏只留状态卡 + 分组行 + 危险操作。
- 聊天活动卡在 live-only 会话中的圆屏安全区复查；消息气泡与滚动边缘的微动效。
- 语音 Orb 调色对齐墨海（底色/强调色/审批琥珀），以及引导/空态插画统一。
- Provider 搜索/最近使用、模型胶囊在运行中显示「下次回复生效」及切换后的乐观反馈与触觉。
- 全页面截图巡检（Home/Detail/SessionSettings/Settings/Approvals/Overlay）。
