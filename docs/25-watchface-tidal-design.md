# Agent Pulse · 海盐蓝潮汐表盘（2026-12-25 第 14 轮）

用户反馈原表盘还是“黑底白字 + 时间”，只用了最基础的 `DigitalClock + ComplicationSlot`。
本轮把 WFF v2 表盘升级为“Agent Pulse · Tidal”：深海军蓝径向渐变 + 细环 + 青蓝/青绿潮汐弧线 +
品牌眉题 + 两个半透明胶囊承载 Agent 状态/待审批计数；AOD 保持纯黑细体时间。

## 1. 设计结构

| 层级 | WFF 元素 | 说明 |
|---|---|---|
| 背景 | `PartDraw → Ellipse → Fill → RadialGradient` | 中心 `#143A52` → `#0A1B28` → `#04070C`；隐藏于 AOD |
| 细环 | `PartDraw → Ellipse → Stroke` | 半径 195 / 183 的 1–1.5px 半透明环 |
| 潮汐弧 | `PartDraw → Arc → Stroke(cap=ROUND)` | 上左青色弧、右下青绿弧、左侧短弧；隐藏于 AOD |
| 眉题 | `PartText → Text → Font(letterSpacing=0.18)` | `AGENT PULSE`，12sp，`#7FD6F5` |
| 胶囊 | `PartDraw → RoundRectangle(fill+stroke)` | 状态槽：234×56 圆角 28；待批槽：162×46 圆角 23，琥珀细边 |
| 时间 | `DigitalClock → TimeText` | 112sp MEDIUM `#F2F8FD`（交互）；AOD 112sp THIN 白色，装饰层 alpha=0 |
| 复杂功能 | `ComplicationSlot(slotId=1,2)` | 状态文字 30sp、`#9AD9F5`（中性海盐蓝，离线时不误用绿色）；待批 24sp、`#F6B64B` |

装饰层全部放在 `<Group alpha="255">` 中，并用 `<Variant mode="AMBIENT" target="alpha" value="0"/>`
在 AOD 隐藏；复杂功能槽同样在 AOD 隐藏；AOD 只有时间。

## 2. 资源与校验

- `watch-app/watchface/src/main/res/raw/watchface.xml`（已按 WFF v2 schema 的元素书写：`RadialGradient`、
  `Arc`、`RoundRectangle`、`Font letterSpacing` 均为 v2 支持项）
- `watch-app/watchface/src/main/res/drawable/preview.png`：同步重绘的 450×450 预览图
  `docs/data/watchface-agent-pulse-tidal-preview-20261225.png`
- `watch-app/app/src/main/AndroidManifest.xml`：两个复杂功能服务的 `UPDATE_PERIOD_SECONDS` 从 `300`
  改为 `0`（不按固定周期唤醒；状态变化时由 `ComplicationDataSourceUpdateRequester` 请求更新），
  减少无意义的周期唤醒（是否影响最坏刷新延迟需继续观测量）。

## 3. 构建与真机验证

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
export JAVA_HOME="C:/Program Files/Java/jdk-17"
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain :watchface:assembleDebug
E:/Android/Sdk/platform-tools/adb.exe -s 192.168.137.184:35239 install -r watchface/build/outputs/apk/debug/watchface-debug.apk
E:/Android/Sdk/platform-tools/adb.exe -s 192.168.137.184:35239 shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation set-watchface --es watchFaceId com.scarlet.watchagent.watchface
```

- `:watchface:assembleDebug` BUILD SUCCESSFUL；`set-watchface` 返回 `Favorite Id=[4] Runtime=[2]`；
- 真机截图 `docs/data/screenshot-agent-pulse-tidal-20261225.png`：可见深蓝径向渐变、双细环、
  青色/青绿弧线、`AGENT PULSE` 眉题、大号时间与两个胶囊槽；
- 系统日志 `DWF:WearComplicationProvider` 正常加载 `[11] AgentStatusComplicationService` /
  `[12] AgentPendingComplicationService`，无 XML 解析/渲染错误；
- 截图底部显示 `离线 / —` 是数据源在 App 未保持连接时返回的状态；App 前台并连接网关后，
  数据源日志会显示 `空闲/待审批` 与待批数量（如 3 项待批），表盘按系统限流延迟刷新。

## 4. 后续

- 若需要“空闲/工作中/待审批/出错/离线”不同颜色，当前 `SHORT_TEXT + 单一 tintColor` 不支持动态着色；
  可改为 `MONOCHROMATIC_IMAGE` 返回不同图标或在 WFF 槽位内用多个 `<Complication>`/表达式分支，
  或维持中性海盐蓝 + 待批琥珀的重点设计。
- 继续搭配 App 的前台/连接保活策略，避免表盘在后台显示离线。
- 下一步：真实 LLM 接入、性能/耗电基线复测（先恢复常亮设置，再按需开始短时测量）。
