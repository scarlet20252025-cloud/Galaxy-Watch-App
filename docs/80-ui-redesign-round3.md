# UI 重做第三轮：设置页瘦身 / 关于与诊断 / 模型搜索与乐观切换 / Orb 调色（2026-12-26 19:00–19:12）

目标 `goal-ae16af96-62f0-4b81-9afc-01180e0c4894` 第 1 轮。延续「墨海 / Obsidian」系统，把设置和模型选择继续收口。

## 1. 全局设置瘦身 + 新页面「关于与诊断」

- `Screen` 新增 `Diagnostics` 路由；`BackHandler`（Diagnostics → Settings）、语音 `navigate` 的 `diagnostics` target、`watchContext.screen="diagnostics"` 全部接入。
- `SettingsScreen` 首屏保留：连接状态卡、重新连接/断开、说句话/新会话、连接通道（三项，带**当前**标记）、公网配对、语音通道（带当前标记）、语音唤醒开关；**原「诊断」大块（能力字符串 + 最近诊断日志）全部移出**，改为「更多 → 关于与诊断」一行。
- 新增 `DiagnosticsScreen`：
  - 44dp 返回/刷新圆钮 + 标题（14sp 单行，修复 18sp 在 480 圆屏折行成「关于与诊 / 断」的问题）；
  - 应用卡：WatchAgent 版本（`v0.1.0`）、`Wear OS · 已连接…`、endpoint、RTT / 重连次数 / 上次在线、lastError（红）；
  - 控制面能力：backend / protocol / events + 支持动作列表（自动换行）；
  - 最近诊断：最多 12 条、9.5sp、2 行截断；
  - 底部「重新连接」+「复制诊断」（写系统剪贴板并 Toast，含版本、endpoint、能力、最近 20 条日志）。
- `SettingsRow` 重写：最小 48dp 高、`selected` 状态（Accent 标题 + 右侧「当前」胶囊）、可选 `›` 箭头；连接通道/语音通道的当前项自动高亮。

## 2. 会话设置：模型搜索 + 乐观切换 + 触觉反馈

- 「切换模型」标题行右侧新增 `搜索` 胶囊（点击展开 `收起` + 搜索输入框，支持按 provider 名称/id 或模型名/id 过滤，`清空` 一键还原）；过滤时全部匹配 provider 自动展开。**真机验证**：输入 `qwen` 后只剩 `阿里云大肥鱼 / 1 个模型 / qwen4-max`。
- 乐观切换：`pendingModel: Triple<provider, model, effort>?`，点击模型/思考强度后 Hero 卡立即显示目标模型/强度（顶部标签显示「切换中…」），4 秒超时回退；收到真实 session 状态且匹配则清除 pending。运行中会话的 provider 行追加 `· 下次回复生效`。
- 触觉反馈：使用 `LocalView.performHapticFeedback(CLOCK_TICK)` 用于 provider/模型/强度点击（`CONFIRM`/`REJECT` 用于审批「允许一次」/「拒绝」）。
- 说明：模型/强度优化切换与触觉已编译并安装，**真机点击切换待后续轮次验证**；搜索过滤已真机验证。

## 3. VoiceOrb 调色对齐 Obsidian

`VoiceOrbView.kt` 硬编码色替换为墨海令牌：`#7DD3FC`（Accent）、`#38BDF8`（AccentStrong）、`#F7C56B`（Amber）、`#4FE0B5`（Green）、`#FF8580`（Danger）、`#F6FAFD`（TextPrimary）；UI 底色改为 `#11161D`（rgba 17,22,29），字幕渐变底色改为 `#05070A`。

## 4. 真机验证

- 编译安装成功；`uiautomator` / 截图确认：
  - 设置页首屏只有状态卡 + 操作 + 通道/配对/语音唤醒，底部「更多 → 关于与诊断」；
  - 诊断页 `关于与诊断` 单行标题、`WatchAgent / v0.1.0`、`Wear OS · 已连接 · 已连接网关`、endpoint、`控制面能力`；
  - 模型搜索真机过滤 `qwen` → `qwen4-max`。
- 截图：`docs/data/screenshot-settings-obsidian-round3-20261226.png`、`docs/data/screenshot-diagnostics-obsidian-20261226.png`、`docs/data/screenshot-model-search-obsidian-20261226.png`。

## 5. 下一轮

- 真机点测模型/强度乐观切换与触觉；审批页 `允许一次`/`拒绝` 触觉实测；
- 全页面截图巡检（Home / Detail / SessionSettings / Settings / Diagnostics / Approvals / VoiceOrb），排查圆屏裁切；
- Provider 最近使用置顶；会话设置管理区（重命名/置顶/归档）与搜索的视觉收尾。
