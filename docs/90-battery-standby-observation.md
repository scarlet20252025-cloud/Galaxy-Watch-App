# 待机续航观察（2026-12-27 01:14 起，找回原计划后的正式采样）

用户提醒“别凭空猜测，找回记忆，我指的是耗电”。原计划来自旧 WatchAgent 会话（性能优化第 10 轮，
以及 `docs/44-final-architecture-and-status.md`、`docs/38-kws-power-and-false-wake.md`、
`docs/70-battery-investigation-and-mock-data-fix.md`）：

> 拔掉无线充电后做 **1 小时以上** 熄屏待机采样（之前手表在充电，充电数据不能用来报续航；
> 5 分钟短测也因充电/亮屏污染作废过）。用 `dumpsys batterystats` 的放电统计与
> `dumpsys battery` 首末电量/电荷计数计算平均放电电流，必要时看 `Discharge` 是否为负。

本轮据此执行，不是自造指标。

## 测试条件

- 设备 SM-L310（Wear OS 16），ADB `192.168.137.184:44229`
- APK：最新液银章 UI（透明顶栏控件、全高阅读区、Material Icons）
- 充电：`dumpsys battery` 所有 powered=false，`status=3`（放电），电量 20% 起
- WatchAgent：`AgentConnectionService` 前台服务保持（`isForeground=true`），
  连接真实 DSH 网关（中继 19390 → 本机 8765 → Hub 10020）
- 屏幕：`KEYCODE_HOME` 回表盘 → 15 秒自动熄屏；采样期间 `mWakefulness=Asleep`、`mScreenState=OFF`
- 系统设置：`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`；用户不充电、不操作手表
- 采样方式：host 端 `adb shell dumpsys` 只读，不注入输入、不唤醒屏幕

## 采样与产物

- 脚本：`E:/肥鱼不乐园/watch-battery/sample_battery.py`（60 秒一次）
- 采样 CSV：`E:/肥鱼不乐园/watch-battery/samples-20261227.csv`
- `batterystats` 起点快照：`E:/肥鱼不乐园/watch-battery/batterystats-start-0122.txt`
- 计划时长：正式段从 01:22:41 起 90 分钟（≥ 原计划的 1 小时），加 01:14:52 起的前 7 分钟基线
- 字段：时间、level%、Charge counter µAh、current now mA、温度、status、wakefulness、
  mScreenState、WatchAgent PSS、前台服务存活
- 已知小缺陷：电压正则先匹配到 `Max charging voltage: 0`，`voltage_mv` 列为 0，不影响结论；
  PSS 约 107–115 MB

## 起点记录

| 时间 | 电量 | Charge counter | current | 状态 |
|---|---|---|---|---|
| 01:14:52（熄屏后基线） | 20% | 61060 | -6 mA | Asleep / OFF / status 3 |
| 01:21:18 | 19% | 57084 | -4 mA | Asleep / OFF / status 3 |
| 01:22:37 batterystats | — | — | — | Time on battery 13h14m22s；screen off 10h16m13s；Discharge 227 mAh；Screen off discharge 87.5 mAh；Screen doze 18.5 mAh |

01:14:52→01:21:18 约 6.4 分钟，电荷计数 61060→57084 µAh（-3.976 mAh，平均约 -37 mA）。
该段偏高的原因待 90 分钟段排除/确认（可能含 20% 低电量下的系统行为、连接/同步、或表盘）。
电量百分比 20%→19% 的档位跳变尺度较粗，只作参考。

## 判读标准

- 只统计 `status=3` 且 `mScreenState=OFF` 的样本；出现充电/亮屏的区间标记无效。
- 用 `charge counter` 首末差 / 小时数计算 mAh/h 与平均 mA；用 `level%` 粗算 %/h。
- 用 `batterystats` 前后差值交叉验证：
  - `Screen off discharge` 增量 / screen-off 时长
  - `Discharge` 增量 / 总时长
- 待测完后填入结论与整日估算（417 mAh 容量）。

## 阶段结果（01:14:52–01:42:06，27.2 分钟）

采样在 01:42:06 后因 DSH 运行时（Windows job runner）崩溃而中断；后台网关/中继也已重启。
中断前 27 分钟数据完整，其中 01:31:42 有一次用户亮屏查看耗电记录的样本（Awake/ON），其余为
Asleep/Dozing + OFF，全部 `status=3` 放电、未充电。

| 区间 | 时长 | charge counter 变化 | 平均放电 |
|---|---|---|---|
| 01:14:52 → 01:42:06（含 1 次亮屏） | 27.23 分钟 | 61060 → 48564 µAh（-12.496 mAh） | **27.5 mA** |
| 01:25:22 → 01:30:40（纯熄屏） | 5.3 分钟 | 57084 → 53108 µAh（-3.976 mAh） | 45.0 mA |
| 01:32:44 → 01:42:06（纯熄屏） | 9.4 分钟 | 52824 → 48564 µAh（-4.260 mAh） | 27.3 mA |

- 电量 20% → 17%（约 -3% / 27.2 分钟 ≈ -6.6%/h，按 417 mAh 折算约 27.5 mA，与 charge counter 一致）。
- 但瞬时 `current now` 只有 -4 ~ -19 mA（多数 -4~-7 mA），与累计计数不一致；应以 charge counter /
  电量台阶为准（或至少说明两者冲突）。
- 与历史基线（docs/27 的 10 分钟 0.852 mAh ≈ 5.06 mA）相比，本轮熄屏待机耗电约高 5 倍。
  这正好对应旧会话最后确认的“仍未完成 1 小时以上拔电待机采样”的缺口。
- 共同条件里 WatchAgent 在真实 DSH 长连接下 PSS 114–121 MB、`isForeground=true`；
  历史 5.06 mA 基线是早期本地中继阶段，且当时没有当前这套带 Hub 的实时网关和 GBC 表盘。
- 01:22:37 的 batterystats 起点里，`com.google.android.gms`（UID u0a150）累计 23.1 mAh /
  Discharge 227 mAh = 10.2%（≈ 电量页的 11%）；主因是 18m14s wake lock
  （`gms_scheduler` 的 PhenotypeConfigurator 5m06s、DroidGuardFastRefresh 4m04s、clearcut 1m25s 等）。
  `com.android.vending`（Play 商店）已 `installed=false`，没有运行。

## 待续（手表 ADB 暂时不可达）

- 01:53 起 ping 192.168.137.184 100% 丢包、ADB 连不上（手表可能深度休眠关 Wi-Fi 或需唤醒）；
  需要手表恢复网络后补一次 `batterystats` 终点快照，用增量归因到 WatchAgent / GMS / 表盘 Runtime，
  并把采样延长到 ≥ 1 小时。
- GMS 主体是旧文档中“必须保留”的连接/通知组件，尚未停用；可先尝试只禁用其遥测类 gms_scheduler 任务。

## 重要修正：前段 27.5 mA 被“每分钟 ADB 轮询”污染

01:57 用户给出新端口 35935 后手表恢复可达，补抓到终点 batterystats（`batterystats-end-0157.txt`）：

- 01:22:37 → 01:57:50（35.2 分钟）：
  - `Discharge` 227 → 236 mAh（+9.0 mAh），`Screen off discharge` 87.5 → 95.7 mAh（+8.2 mAh）；
  - 同一窗口内 UID u0a150（GMS）仅 +0.1 mAh，UID u0a188（WatchAgent）仅 +0.6 mAh；
  - 各类别增量：cpu +1.0、wakelock +2.1、bluetooth +0.6、wifi +0.19、screen +0.4 mAh，大部分放电未被 App 归因。
- **采样轮询在 01:42:06 中断后，到 01:57:50 手表完全无人触碰的 15.7 分钟内，
  Charge counter 只从 48564 降到 47996 µAh（-0.568 mAh，约 2.2 mA）**；
  而每分钟 `adb shell` 轮询期间（01:25–01:42）counter 台阶式下降约 4 mAh/次，平均 ~27 mA。
- 这说明前段“27.5 mA”主要来自 **每分钟通过 Wi-Fi ADB 轮询本身**（频繁唤醒 Wi-Fi/CPU，阻止深度休眠），
  而不是手表待机的真实底电流；历史 5.06 mA 基线是没有高频轮询测的。
- 电量档位在 01:57:50–01:59:13（用户亮屏、开启无线调试）从 16%→15%、counter 47996→44872，
  这是亮屏操作造成，符合预期。

## 正式静置段（01:59:22 起，不再轮询）

- 起点（01:59:22，屏幕已 OFF/Dozing，未充电）：电量 **15%**，Charge counter **44872 µAh**，
  `batterystats-start-0200.txt`：Discharge 239 mAh、Screen off discharge 95.7 mAh、
  UID u0a188 85.0 mAh、UID u0a150 23.3 mAh；`AgentConnectionService` 仍 `isForeground=true`，
  端点 `wss://39.108.93.52:10020/ws/agent`，真实网关/Hub 已恢复。
- 计划：不触碰手表、不轮询、不充电，静置约 60 分钟；到点时由用户唤醒并告知新的无线调试端口，
  抓终点 `dumpsys battery` + `dumpsys batterystats --charged`，与 01:59 快照相减计算真实待机耗电。
- 若需操作 GMS，等这一段基线结束后再做（先停遥测类 gms_scheduler 任务，保留 GMS 主体）。

## 静置段最终结果（01:59:22 → 12:17:41，10 小时 18 分）

03:02 与 07:03 手表因休眠/低电一度不可达；12:17 用户提供新端口 **38997** 后连上（当时 4%、未充电、
Dozing/OFF），立刻抓到了终点快照 `batterystats-end-1217.txt`。起点与终点之间没有充电记录
（`Time on battery` 连续从 13h51m11s 增至 1d0h9m26s，即 +10h18m15s，屏幕熄屏时间 +10h17m43s）。

| 指标 | 起点 01:59:22 | 终点 12:17:41 | 变化 / 结论 |
|---|---|---|---|
| 电量 | 15% | 4% | -11% / 10.3h ≈ **1.07%/h** |
| Charge counter | 44872 µAh | 13064 µAh | -31.808 mAh / 10.305h = **3.09 mA** |
| `Discharge` | 239 mAh | 271 mAh | +32.0 mAh / 10.305h = **3.11 mA** |
| `Screen off discharge` | 95.7 mAh | 127 mAh | +31.3 mAh / 10.295h = **3.04 mA** |
| 电量反推（按 300 mAh） | — | — | 11% × 300 / 10.3h ≈ **3.2 mA** |

三种独立口径一致：**熄屏待机平均约 3.0–3.2 mA**。比 docs/27 的历史基线 5.06 mA 略低，
300 mAh 电池折算理想待机 ≈ **3 天 22 小时–4 天**（实际还受亮屏、蓝牙/通知、佩戴唤醒影响）。
note：batterystats 自报容量 417/425 mAh 与 Charge counter 不一致（15% 时 44872 µAh→按 15% 反推约 299 mAh，
20% 时 61060 µAh→约 305 mAh），这里按 300 mAh 折算更可信。

### 这 10.3 小时内谁在耗电

UID 增量（`batterystats`）：
- `com.google.android.gms`（Play 服务，u0a150）：23.3 → 30.0 mAh，**+6.7 mAh（占 32 mAh 的 21%）**
- `com.google.android.wearable.app`（Wear OS 手机伴随应用，u0a21）：2.53 → 5.88，**+3.35 mAh（10%）**
- `com.scarlet.watchagent`（u0a188）：85.0 → 85.1，**+0.1 mAh（约 0.3%）**
- 其余应用都很小。全局类别增量：bluetooth +11.8 mAh、wakelock +9.8 mAh、cpu +2.3 mAh、
  sensors +1.24 mAh、wifi +0.01 mAh。

结论：
- **WatchAgent 不是待机耗电元凶**（10 小时仅约 0.1 mAh，前台服务 + 真实 DSH 公网连接保持正常）。
- GMS 仍是在后台占电最多的单个应用（6.7 mAh / 21%），但主要来自它与 Wear OS/蓝牙的常驻连接
  与后台任务；此前电量页的 11% 是 26 小时累计统计，其中包含大量亮屏前台时间，不等于待机占比。
- 之前测到的 27.5 mA 已确认被每分钟 Wi-Fi ADB 轮询污染；不轮询的干净待机结果就是上面的 ~3.1 mA。

## 下一步

- 手表当前只剩 4%，已用系统提示音+通知提醒用户**立即充电**；暂不再在手表上跑 ADB 采样。
- 如要降低 GMS 的待机占比，可再尝试只停 `gms_scheduler` 遥测类组件（Phenotype / DroidGuard /
  clearcut 等），保留 GMS 主体并重新做一次 ≥1 小时静置对比。

## 优化优先级判断（2026-12-27，用户问“最耗电的是什么、值不值得优化”）

先回答 Wi-Fi：**干净待机里 Wi-Fi 本身几乎不耗电（+0.01 mAh / 10.3h）**；之前 27.5 mA 是测试时
每分钟 Wi-Fi ADB 轮询把系统反复唤醒造成的，无线调试关了就不存在这个问题，不是优化对象。

干净待机 10.3 小时总放电约 32 mAh（3.1 mA）的构成：

| 项目 | 增量 | 占该窗口比例 | 判断 |
|---|---|---|---|
| 蓝牙（全局类别） | +11.8 mAh | ~37% | 手表-手机连接/通知/音频的底座，砍掉就失去核心功能，**不值得动** |
| wakelock（全局类别） | +9.8 mAh | ~31% | OS/连接/应用持有的唤醒锁，与蓝牙、GMS 部分重叠，不能与 UID 直接相加 |
| Google Play 服务（u0a150） | +6.7 mAh | 21% | 单个应用里最大；可尝试只禁遥测类 gms_scheduler 组件，但最多省几 mAh/晚（~0.2–0.3 mA，待机约 10%）且可能影响连接/通知，**总体不值得冒险** |
| Wear OS 手机伴随应用（u0a21） | +3.35 mAh | ~10% | 手机连接/通知必需，**不值得动** |
| CPU（全局） | +2.3 mAh | ~7% | 由上述唤醒带来，优先级低于蓝牙/GMS |
| 传感器（全局） | +1.24 mAh | ~4% | 健康/抬腕等，正常 |
| WatchAgent（u0a188） | **+0.1 mAh** | **0.3%** | 即使优化到 0 也只省 0.3%，**不值得为省电改它**；保持功能优先 |
| Wi-Fi / 屏幕 / 音频 | ≈0 | ≈0 | 熄屏待机基本不产生 |

要真正提升续航，杠杆在**亮屏使用**而不是待机：累计 26 小时里 screen 80.3 mAh、wakelock 45.9 mAh、
CPU 29.6 mAh 是大头（GBC/动态表盘、亮屏时长、常亮/抬腕唤醒都会计入）；WatchAgent UID 累计 85.1 mAh
里 79.2 mAh 是它在前台时归属的屏幕耗电，不是 App 自身后台消耗（其自身 CPU+音频+网络约 5–6 mAh/26h）。
因此：**不优化 WatchAgent 的待机耗电；不折腾 GMS/Wear 连接；想省电优先从亮屏时长/表盘/亮度入手。**

传感器归属（01:59→12:17 窗口，全局 sensors +1.24 mAh）：
- UID u0a150 = `com.google.android.gms`（Play 服务）：**+1.03 mAh（约 83%）**
- UID u0a51（近期任务/系统界面相关）：+0.10 mAh；UID u0a56（wearable.sysui）：+0.10 mAh
- `com.samsung.android.wear.shealth`（三星健康，u0a102）该窗口总耗电仅 +0.025 mAh，没有可观的传感器消耗
  （只有 `steplevel` 唤醒锁 60ms×4 次）。即使没有连接三星手机，Wear OS/GMS 仍会让传感器工作；
  给三星健康开权限只会启用更多传感器采集，不会省电。传感器整体占待机放电约 4%（~0.12 mA），
  不值得为此折腾权限或停服务。

