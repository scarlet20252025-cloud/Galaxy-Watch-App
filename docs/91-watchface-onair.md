# 91 · ON AIR 像素电台表盘（WFF v2）

## 概览

- 模块：`watch-app/watchface-onair`
- 包名：`com.scarlet.watchagent.watchface.onair`
- 显示名：`ON AIR · 像素电台`
- 形式：Wear OS Watch Face Format **v2**（无代码 APK，`hasCode=false`），活动模式 + 低功耗 AOD。
- 主题：FM 82.4 深夜放送 / 日系都市流行 / 像素复古收音机。

## 定稿设计（C2 弧形仪表版）

- 生成预览：`docs/data/watchface-onair-generated-preview-20261228.png`（`fm-gen-altC2.png`，1024×1024）。
- 上半：`FM 82.4 · 深夜放送` 微标签、`ON AIR` 标题与电波、`PIXEL GIRLS RADIO`、四位举牌像素女孩（2 1 : 4 1）、奶油网点底、橙色圆环、城市天际线；右上角为**深棕+琥珀描边的像素心率牌**（红心+心电折线+`106`+`BPM`）和**像素方形音符吊牌**（像素链节、深棕像素音符）。
- 下半：贴合圆底的 **像素弧形仪表 ribbon**，三块信息牌：左为翻牌式日期 `12-28` + 琥珀星期牌 `周一 MON`；中为奶油胶囊电池表（分格电量条 + 闪电 + `89%`）；右为深棕步数牌（像素球鞋 + `7654`）。
- 背景已做**圆角像素化**（48 色无抖动量化，480×480 画布），动态数值用**清晰的粗体位图字体**（Arial Bold / Arial Narrow Bold / 微软雅黑粗体；用户允许清晰字体，不强制像素化）。

## 像素素材转换流程

1. 生图 API（用户提供）从 `fm-gen-v5.png` 迭代：底部改为弧形像素 HUD（`fm-gen-altC.png`），右上角重建（`fm-gen-altC2.png`），用户定稿。
2. 像素脚本清理动态数值：`fm-gen-C2-clean.png`（清除四张卡片数字、心率 `106`、日期、星期、电量、步数，保留静态图标与文字）。
3. 1024 → 480：LANCZOS 缩放 + 48 色 `MEDIANCUT` 量化（`dither=NONE`）→ `bg-480-v6.png`（圆形透明遮罩）。
4. 清晰动态字形由本机字体生成到 `watchface-gen/fonts_clear/`（`td_*` 时间 30×38、`ds_*` 日期/步数 12×26、`ml_*` 浅色、`md_*` 深色 16×26、`wc_*` 星期双行 36×38、`tl_*` AOD 时间 32×40）。
5. `watchface-onair/src/main/res/raw/watchface.xml` 绑定动态字段：

| 字段 | 表达式 / 数据源 | 位置（480 坐标） |
|---|---|---|
| 小时十位/个位 | `floor([HOUR_0_23]/10)`、`[HOUR_0_23]%10` | 四张举牌卡片中心，x=70/168/294/383，y≈210–214 |
| 分钟十位/个位 | `floor([MINUTE]/10)`、`[MINUTE]%10` | 同上 |
| 日期 | `[MONTH_Z]`-`[DAY_Z]` | x=73，y=363；`angle=13°`（贴合倾斜日期牌） |
| 星期 | `[DAY_OF_WEEK]` → `wc_1..7`（周日…周六 / SUN…SAT） | x=137，y=369；`angle=8°` |
| 心率 | `round([HEART_RATE])`，浅色字 | x=345，y=59（心电牌内） |
| 电量 | `[BATTERY_PERCENT]` + `%`，深色字 | x=221，y=391（电池表下方） |
| 步数 | `[STEP_COUNT]`，浅色窄体 | x=362，y=363；`angle=-12°`（右侧步数牌） |
| AOD | 浅色 `HH:MM` + 橙线 + `MM-DD` | 居中，黑底 |

## 构建

```bash
cd watch-app
gradle --no-daemon :watchface-onair:assembleDebug
```

产物：`watch-app/watchface-onair/build/outputs/apk/debug/watchface-onair-debug.apk`（约 553 KB）。

## 状态

- 2026-12-28：C2 定稿预览经用户确认“可以，就这版”；像素化底图 + 清晰字体 + WFF XML 已更新并构建成功（`BUILD SUCCESSFUL in 21s`）。
- 480 动/静态预览：`docs/data/watchface-onair-preview-480-20261228.png`（`preview-480-v7.png`）。
- 手表当前无线调试离线，待重新连上后安装真机验收；模块已在 `watch-app/settings.gradle.kts` 注册。
- 素材归属：生成图由用户提供 API（buliangrenai，gpt-image-2.6）生成；动态字形由本机系统字体渲染；清洁与量化脚本位于 `E:/肥鱼不乐园/watchface-gen/`。
