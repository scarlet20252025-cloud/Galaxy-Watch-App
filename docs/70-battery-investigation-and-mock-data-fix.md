# 耗电核查 + 修复断连时假审批数据（2026-12-26 12:14–12:17）

## 用户反馈

「刚打开没几分钟就掉两格电是不是太快了，你做负优化了？」

## 实测数据（拔电后约 6 分钟，12:14）

- `dumpsys battery`：level **98%**，status=3（放电），温度 31.0°C，电压 4349mV；之前整夜无线充电。
- `dumpsys batterystats --charged`：
  - Time on battery **5m43s**
  - Screen on time **4m36s（80.5%）**，screen off 1m06s
  - Discharge 3.41mAh；`Estimated power use`：computed drain **2.55mAh**，其中
    **screen 1.38mAh（54%）**、cpu 0.98mAh、wakelock 0.39mAh、bluetooth 0.19mAh、wifi 0.07mAh。
- `dumpsys cpuinfo`（12:13–12:14 窗口，亮屏/刚打开应用）：
  - **com.samsung.wear.watchface.runtime 26%**（12:16 再采一次升到 **56%**：37% user + 19% kernel）
  - system_server 17%、surfaceflinger 15%、graphics composer 3.4%
  - **com.scarlet.watchagent 1.1%～1.2%**
  - WatchAgent UID u0a188 总估算 0.959mAh，其中 0.931mAh 是亮屏时系统按前台归属的 screen 成本，
    CPU 自身仅 0.028mAh。
- 结论：这几分钟掉电的主因是**亮屏（80% 时间）+ 当前金色太阳表盘运行时（Samsung watchface.runtime）
  高 CPU**，不是 WatchAgent 的 60s ping / FGS / 通知等改动。按 417mAh 与约 36mA 估算连续亮屏使用
  约 11 小时，属于智能手表正常水平；表盘运行时 56% CPU 表示该表盘很可能有较重的动画/秒针/渐变绘制。

## 顺带发现并修复：断连时的「假审批」来自 MockData

- 现象：12:14 手表通知显示「2 项审批待处理 · 说“允许”」但真实网关/中继 approvals 都是 0；
  当时 `AgentStore` 初始 `useMockInitially=true`，断连/刚启动时会把 `MockData` 的 4 个会话、2 个审批
  当作真实数据，连前台通知也被写成待审批。
- 修复：`network/AgentRuntime.kt` 改为 `AgentStore(useMockInitially = false)`（并在 `AgentStore` 注释
  说明）；断连时 store 为空，连接成功后只由真实 snapshot 填充。
- 验证：重新构建 `BUILD SUCCESSFUL in 28s`、安装 Success、重连真实网关（`hello from watchagent last_seq 0`）。
  随后 `dumpsys notification`：`actions=1`、`android.text=String (已连接 · 2 个任务运行中)`，不再出现假审批；
  `dumpsys cpuinfo`：WatchAgent 1.2%、watchface.runtime 56%（表盘仍是主要 CPU 消耗）。

## 建议用户后续

1. 若觉得掉电快：换一个静态/极简表盘（或关闭 AOD/抬腕常亮），当前表盘 runtime 在高帧重绘时可达 56% CPU。
2. 需要测真实续航时：拔掉充电后避免长时间亮屏操作，放 30–60 分钟看 `dumpsys batterystats` 的
   Discharge / screen on time；之前短测 idle FGS 约 5mA，但尚未做拔电长测。
3. WatchAgent 侧当前在闲时只有单一 FGS、60s ping、SSE 60s 兜底轮询；可继续观察是否异常。
