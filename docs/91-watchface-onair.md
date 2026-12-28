# 91 · ON AIR 像素电台表盘（WFF v2）

## 概览

- 模块：`watch-app/watchface-onair`
- 包名：`com.scarlet.watchagent.watchface.onair`
- 显示名：`ON AIR · 像素电台`
- 形式：Wear OS Watch Face Format **v2**（无代码 APK，`hasCode=false`），活动模式 + 低功耗 AOD。
- 主题：FM 82.4 深夜放送 / 日系都市流行 / 像素复古收音机。
- 画布：1024×1024。

## 定稿设计（v19，v18 的完美像素化版）

- 预览：`docs/data/watchface-onair-v19-preview-20261228.png`（四态：`docs/data/watchface-onair-v19-states-20261228.png`）
- 背景（`docs/data/watchface-onair-v19-bg-20261228.png`）由用户之前提供的生图 API（`buliangrenai.com/v1`，`gpt-image-2.6`）基于 C2 无角色稿重新生成，按“干净硬边像素艺术、无噪点、无模糊、无渐变肌理”的要求重绘：
  - 暖奶油黄昏天空、落日、扁平云层、紫灰色像素天际线与水面倒影；
  - 左上 `ON AIR` 像素字 + 3 道电波 + `PIXEL GIRLS RADIO`；
  - 顶部 `FM 82.4 · 深夜放送`；
  - 右上深棕心电牌（红心 + 动态心率位 + BPM）与琥珀色音乐吊牌；
  - 底部弧形复古电台控制台：左日期暗牌、琥珀星期牌、奶油电量胶囊、右步数牌、旋钮、底部调谐刻度；
  - 外圈橙色描边与刻度环。
- 完美像素化：v18 生图（93,038 色、带细碎色阶/噪点）下采样到 512（2px 网格）→ BOX 平均 → 24 色 MEDIANCUT 量化（无 dither）→ NEAREST 放回 1024；全图像素严格落在 2×2 网格、仅 24 色，天空与倒影的噪点变为干净扁平色块。前景遮挡层按像素化后的背景重新生成。
- 举牌少女：使用 aniclock 的独立数字像素素材（每格 180×400，1024 画布），五格 x=66 / 266 / 466(冒号) / 578 / 778，y=335，各留 20px 间距；只按当前时间绘制一次。
- 前景遮挡层：`fg_console.png` 在角色层之后绘制，控制台顶栏遮住角色腿部。
- 日期、星期、心率、电量、步数由 WFF 动态部件叠加；日期/星期/步数旋转贴合新面板角度。

## 动态字段与坐标（1024 画布）

| 字段 | 数据源 / 表达式 | 位置与说明 |
|---|---|---|
| 小时十位/个位 | `floor([HOUR_0_23]/10)`、`[HOUR_0_23]%10` | x=66/266, y=335；BitmapFont `clock_digit` 180×400 |
| 冒号 | 静态 `clk_colon` | x=466, y=335, 92×400 |
| 分钟十位/个位 | `floor([MINUTE]/10)`、`[MINUTE]%10` | x=578/778, y=335 |
| 日期 | `[MONTH_Z]-[DAY_Z]` | `PartText` x=146,y=757,w=122,h=46, angle=13, pivot 0.5 |
| 星期 | `[DAY_OF_WEEK]` → `wc_1..7`（日/一/…/六） | x=300,y=766,w=64,h=74, angle=8 |
| 心率 | `round([HEART_RATE])`，浅色字 | x=731,y=131,w=110,h=46, 居中 |
| 电量图标 | 横向像素电池 96×96（素材 #13349 顺时针旋转 90°，6× 放大） | x=454,y=742；0/5–5/5 由同一素材派生 |
| 电量百分比 | `[BATTERY_PERCENT]%`，紧凑深色粗体（数字 26×46、% 39×46） | 下方 `PartText` x=459,y=823,w=117,h=46 居中 |
| 闪电图标 | 现成素材 #73133，32×32 | x=555,y=774（电池右侧） |
| 步数 | `[STEP_COUNT]`，浅色窄体 | x=717,y=761,w=130,h=46, angle=-12；左侧 `sneaker_icon.png` 48×48（CC0 #1988） |
| AOD | 浅色 `HH:MM` + 橙线 + `MM-DD` | 居中，黑底 |

### 电量与充电动态

- 最低档始终为 `bat_1`（1/5），不会常驻空槽。
- 极低电量（`[BATTERY_PERCENT] <= 15`）每 2 秒交替：`[SECOND] % 4 < 2` 时叠加 `bat_0` 空槽，否则显示 `bat_1`。
- 正常电量按阈值叠加：`>=40` → bat_2；`>=60` → bat_3；`>=80` → bat_4；`>=95` → bat_5。
- 充电时（`[BATTERY_CHARGING_STATUS]`）闪电每 2 秒缓慢明暗交替：`[SECOND] % 4 >= 2` 时叠加 25% 透明度的 `bolt_icon_dim.png`。

## 构建

```bash
cd watch-app
gradle --no-daemon :watchface-onair:assembleDebug --console=plain
```

产物：`watch-app/watchface-onair/build/outputs/apk/debug/watchface-onair-debug.apk`（约 3.1 MB）。

## 素材与许可

- 背景：用户提供 API（buliangrenai.com/v1，gpt-image-2.6）基于本对话 C2 设计生成。
- 电池 #13349、闪电 #73133、运动鞋 #1988：Pixel Art Atlas 1.4m / Angais / CC0（经 pixfang.online 检索）。
- 动态字形：由本机系统字体渲染为位图字体（用户允许清晰字体，不强制像素化）。
- 举牌少女数字：aniclock（charlie0129/aniclock）素材，仅作风格参考与角色数字使用。

## 状态

- 2026-12-28：用户确认“v18可以采用”，并要求先做完美像素化；v19 像素化背景已同步，`gradle --no-daemon :watchface-onair:assembleDebug --console=plain` → `BUILD SUCCESSFUL`。
- 待安装：提交时手表 ADB 离线，尚未安装到真机，闪烁表达式/充电态/新面板坐标的真机渲染待连上后验证。
