# WatchAgent 海盐蓝 UI 主题与视觉整理（DSHgo 参考落地）

日期：2026-12-25 第 13 轮。依据 [docs/23](23-dshgo-design-study.md) 的 DSHgo 参考，把首页/会话/
审批/设置统一到一套深色 + 海盐蓝视觉 token，并做少量细节修正。

## 1. 主题 token：`ui/WatchTheme.kt`

新增 `WatchColors`（internal object）：

| Token | 值 | 用途 |
|---|---|---|
| `Background` / `BackgroundEnd` | `#070C12` → `#0C1420` | 页面垂直渐变（近黑到深海军蓝） |
| `Surface` / `SurfaceRaised` | `#111B26` / `#162432` | 卡片/芯片底色 |
| `SurfaceBorder` | `#203142` | 卡片细边框 |
| `Accent` | `#5BC8F5` | 海盐蓝主强调色 |
| `AccentDim` | `#12384A` | 用户气泡/录音态底色 |
| `Green` / `Amber` / `Danger` | `#34D8B4` / `#F6B64B` / `#EF5B5B` | 已连接 / 待审批 / 错误 |
| `AmberContainer` / `AmberBorder` | `#2E230F` / `#6B4A16` | 待审批横幅 |
| `TextPrimary/Secondary/Muted` | `#EAF2F8` / `#A7B8C8` / `#718394` | 文字层级 |

## 2. 本轮界面改动

- **所有页面**：背景从纯色 `#0B0F14` 改为 `WatchColors.backgroundBrush()` 垂直渐变（近黑→深蓝）。
- **首页连接徽章**：随连接状态着色（青绿=已连接、琥珀=连接中/重连中、灰=断开），背景 13% 透明、1dp 同色描边；仍可点击进入设置。
- **待审批横幅**（首页 & 会话详情）：琥珀底色 + 1dp 琥珀描边 + 前置小圆点；文字布局不变。
- **会话卡片**：1dp 细边框 + 状态前导圆点（空闲灰蓝/运行中主色/待审批琥珀/出错红/离线灰）+ 标题与状态对齐。
- **会话详情**：顶部状态标签加强制圆点；返回栏间距保持 480×480 圆屏安全区。
- **审批列表卡片 / 审批详情内容框**：1dp 细边框与统一卡片底色。
- **快捷指令芯片**：可用时主色细描边，不可用时灰描边。
- **文案修正**：首页底部“手表端只读概览”改为“表盘只读概览”。
- 按钮 `PillButton`、录音面板、消息气泡使用同一套 token；保留「允许一次 / 拒绝」语义不变。

未采用的 DSHgo 具体素材：`fish_*.webp` 插画（单独素材许可，不直接拷贝）；只保留其海盐蓝配色与
状态徽章/卡片层级思路。480×480 圆屏上不使用复杂的启动动画或 WebView 主题切换。

## 3. 构建与真机验证

```bash
cd E:/肥鱼不乐园/Galaxy-Watch-App/watch-app
export JAVA_HOME="C:/Program Files/Java/jdk-17"
"D:/MC/GitHub/gradle-8.8/bin/gradle.bat" --no-daemon --console=plain :app:assembleDebug
E:/Android/Sdk/platform-tools/adb.exe -s 192.168.137.184:35239 install -r app/build/outputs/apk/debug/app-debug.apk
```

2026-12-25 16:07 真机验证：`BUILD SUCCESSFUL`、APK 安装成功、MainActivity 前台；
首页截图 `docs/data/screenshot-home-seasalt-20261225.png` 可见：渐变背景、带描边的已连接徽章、
带圆点和描边的「2 项审批等你决定」横幅、带状态圆点的「修手表配对脚本」会话卡片。
本机安装的是外版 44mm 蓝牙版 SM-L310（480×480；`mCurrentFocus` 为 WatchAgent MainActivity）。

## 4. 后续

- 继续做性能/耗电基线测量（屏幕关闭、保持蓝牙连接、记录 `dumpsys battery` 与 `batterystats`）。
- 接入真实 LLM（OpenAI-compatible 钩子已有，目前仍是占位回复）。
- 考虑在首页或表盘增加轻量的 Agent 状态可视化（自制几何状态图形，不用 DSHgo 受许可约束的图片）。
