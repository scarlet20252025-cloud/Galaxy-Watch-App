# 非三星手机连接问题：社区症状与应对（2026-12）

> 背景：B 站评论区（2026-03~05）集中反馈非三星手机配 Galaxy Watch 的连接问题：
> - “手机蓝牙连上了，Galaxy Wearable 里无论如何也连不上；这时打开 Wear OS by Google 选择三星表，跳转到 Wearable 就自动连上了”；
> - “实测连接非三星手机，2–3 个月蓝牙会断一次，然后要重置手表才能继续连接”；
> - “只能全家桶才稳”“不同品牌就是会断”“三星手机就好了”。
> 这些是**真实存在的社区体验**，但也有反例（“watch5 没见过断连”“全家桶很稳”）。对这个问题的态度应是：**能通过软件把恢复流程自动化、把断连概率压低；不能保证和同品牌一样稳。**

## 1. 两类症状的可能原因

**A. 系统蓝牙已连，但 Galaxy Wearable 显示未连接**
- “蓝牙已配对/ACL 已连”与“Wearable 的会话已建立”是两个状态；后者经过 GMS/Wear OS by Google 组件与三星 Wearable 插件。
- 常见于：系统蓝牙先连上、后台服务没起来、Wearable 状态机卡住、Google Play 服务/Wear OS 组件版本不同步。
- 社区 workaround：打开 **Wear OS by Google（国际版）** 的设备列表 → 选三星表 → 跳到 Galaxy Wearable → 自动连上。本质是让 Wear OS 组件重新发起连接流程，把 Wearable 的会话状态拉回来。

**B. 用一段时间后断连，需要重置手表**
- 可能原因：配对/密钥信息损坏；Galaxy Wearable 数据或缓存损坏；系统更新/安全补丁导致服务版本不匹配；ColorOS 后台限制导致 Wearable 长时间被杀；蓝牙缓存/配对记录异常。
- **重置手表是最后手段**，不是第一步。应按“软重启 → 重开 Wearable → 重启蓝牙 → 重新配对（不清数据）→ 清缓存 → 重置手表”的顺序处理。

## 2. 恢复 SOP（按代价从低到高）

```text
0. 采集状态（给管理 App 用）：
   - 系统蓝牙是否已连手表（BluetoothAdapter/ACL 广播）
   - Galaxy Wearable 进程/通知/常驻状态
   - Wear OS by Google 是否安装/运行、最近 logcat
   - 记录时间线（什么时候断的、最近装了什么、是否更新过系统）
1. 轻量恢复（不丢配对数据）：
   - 手机/手表蓝牙关开一次；手表亮屏
   - 打开 Galaxy Wearable 看是否恢复
   - 社区 workaround：打开 Wear OS by Google（国际版）→ 选手表 → 跳转到 Wearable
2. 重启服务（Shizuku/ADB；不清数据）：
   - force-stop Galaxy Wearable、Wear OS by Google、Play 服务
   - 重新打开 Wearable（Play 服务重启需要 10–30 秒）
3. 重新配对（通常不需要重置手表）：
   - 手机蓝牙设置 → 取消配对手表
   - 手表 设置 → 蓝牙 → 取消配对/忘记手机
   - 打开 Galaxy Wearable → 重新添加手表（保留手表应用/数据）
4. 清缓存（谨慎，别清数据）：
   - 只清 Galaxy Wearable / Wear OS by Google / 插件的缓存，不清存储数据
   - 重启手机与手表
5. 重置手表（最后手段）：
   - 先用 `adb logcat` / 管理 App 保留日志
   - 重置会清空手表数据，重新配对会重新装插件
```

**注意**：`pm clear` Galaxy Wearable 的应用数据会丢失配对/账号信息，只能在接受重新配对时使用；不要作为“一键修复”的默认动作。

## 3. 管理 App 可以怎么处理

在 [08 的管理 App设计](08-manager-app-design.md) 基础上增加“连接诊断/修复”模块：

- **状态检测**：区分“蓝牙 ACL 已连 / Wearable 会话已连 / Wear OS 组件在跑 / 通知监听是否读到 Wearable 常驻通知”；连续 N 分钟不一致就判定异常。
- **一键修复**：按 SOP 1→4 的步骤自动执行（普通模式只做能做的：打开 Wearable / Wear OS 入口、重启蓝牙需要 Shizuku 或引导）；每一步执行前显示命令、执行后验证状态。
- **Wear OS 跳转**：需要真机确认 Wear OS by Google（国际版）里设备选择/详情页的 Activity/Intent；用 `dumpsys activity` / `cmd package query-activities` 找出并调起；若不可直达，就打开应用主界面并给出文字步骤。
- **日志取证**：记录断连时刻、前后 logcat 片段、蓝牙状态、最近系统更新、后台是否被杀（UsageStats/Shizuku `dumpsys`）。
- **体检提醒**：每月一次提醒做连接检查；出现异常先走 SOP，不直接重置。
- **自动恢复尝试**：检测到“蓝牙已连、Wearable 未连” → 自动执行 workaround（打开 Wear OS → 触发）并验证；仍失败则提示下一步。

## 4. 能力边界（要诚实）

- 能：检测、按社区验证过的流程恢复、日志取证、减少误判、避免动不动重置手表、必要时用 Shizuku 做标准 Android 层操作。
- 不能：修复三星 Galaxy Wearable / Wear OS 组件内部 bug；改变三星与非三星手机的适配策略；不 root 改不了蓝牙协议栈；不能保证断连永远不发生。
- **root 也不能修 Wearable 的 bug**；为了这个去 root 不划算（见 [09 的 Root 评估](09-adb-capabilities.md#7-root-评估2026-12galaxy-watch-7)）。
- 社区里“2–3 个月断一次需重置”是长期个案；你的外版表 + 一加 ColorOS 16 + 完整 GMS 的组合是否同样，需要实际佩戴一段时间验证。

## 5. 到手后的验证清单

- [ ] 配对成功当天：记录蓝牙已连/未连时 Wearable 的表现；模拟断开（关手表蓝牙/手机蓝牙/重启 Wearable），走一遍 SOP 看哪一步有效
- [ ] 找出 Wear OS by Google 的设备页 Intent（真机抓，别凭猜）
- [ ] 验证 ColorOS 电池白名单 + Shizuku 重启服务是否有效、是否影响通知/健康
- [ ] 连续 7 天记录断连次数与时间线；30 天后复查
- [ ] 全程不需要重置手表；若某步导致配对丢失，记录并修正 SOP

## 6. 日常使用建议

- 保持 GMS/Play 服务/Galaxy Wearable/Watch7 插件最新；外版手表配一加按 [07 文档](07-phone-pairing.md) 设置。
- 不要频繁手动开关蓝牙；不要对 Wearable 用“强制停止”当日常操作。
- 记录每次系统更新后的连接表现；更新后先做一次体检。
- 遇到断连先看“蓝牙已连 vs Wearable 未连”，再按 SOP；避免第一反应重置手表。

## 7. 官方更新有没有修复这些问题？（2026-12-22 查证）

**结论：没有找到官方承认或更新日志中明确“修复非三星手机连接问题”的条目；目前官方仍只给排障步骤，社区也仍有断连报告。**

- **Samsung 官方排障页**（[TSG10007320](https://www.samsung.com/us/support/troubleshoot/TSG10007320)，2026-09-03 更新）仍建议：允许 Google Play services 的全部权限、更新 Galaxy Wearable、确认两端蓝牙开启、重启两台设备；没有“已修复”的说明。
- **One UI 9 Watch**（[Galaxy Watch7 蓝牙版 2026-12-15 韩国先行](https://www.notebookcheck.net/Samsung-Galaxy-Watch-7-finally-gets-Wear-OS-7-but-most-owners-will-have-to-wait.1479679.0.html)，随后 [LTE/Ultra 海外推送](https://www.androidauthority.com/watch-ultra-wear-os-7-one-ui-9-3748578)）新增的是三星手机专属功能：Heart Health Score、增强睡眠呼吸暂停、Modes and Routines 同步、Kids Mode 等；[2026-12-19 报道](https://tech4you.club/articles/galaxy-watchs-new-one-ui-9-update-adds-more-samsung-phone-only-features)明确指出非三星手机的核心 Wear OS 体验 “largely unchanged”——重点是加独占功能，不是修非三星连接。
- **社区现状**：2026-10-21 三星 EU 社区仍有 [Galaxy Watch 7 + Sony Xperia 5 IV 用户](https://eu.community.samsung.com/t5/wearables/galaxy-watch7-losing-bluetooth-connection-with-sony-xperia-5-iv/td-p/15560997)报告断连后难重连、耗电异常、重置手表 3 次；三星支持归因于 Sony 后台软件兼容问题，未给永久方案。
- **One UI 9 排障建议**（[SamUpdater 2026-12-14](https://samupdater.com/fix-galaxy-watch-not-connecting-one-ui-9/)）：重点不在 Wearable 本身，而是给它/插件 **Google Play services 全权限**、**Watch7 Manager 插件（`com.samsung.wearable.watch7plugin`）设为“不限制电池”**、给足附近设备/后台权限；插件声明了 companion device presence + connected-device FGS，但没声明电池优化豁免，容易被 ColorOS/One UI 的电池策略限制。
- **实用结论**：照常装安全更新/系统更新（兼容性与安全补丁值得），但**不要指望某个版本自动治好断连**；手机侧权限 + 插件保活 + 恢复 SOP + 管理 App 的自动诊断才是更实际的对策。
