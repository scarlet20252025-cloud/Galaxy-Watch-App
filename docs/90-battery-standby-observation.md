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
