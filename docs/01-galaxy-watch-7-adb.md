# Galaxy Watch 7 规格、ADB 与到手验收

> 调研日期：2026-12-20。价格按闲鱼二手行情，官方规格以三星页面/评测为准。

## 1. 硬件速查

| 项目 | 40mm | 44mm |
|---|---|---|
| 屏幕 | 1.3" Super AMOLED，432×432 | **1.5" Super AMOLED，480×480** |
| 电池 | 300mAh | **425mAh** |
| 尺寸/重量 | 40.4×40.4×9.7mm，28.8g | 44.4×44.4×9.7mm，33.8g |
| SoC | Exynos W1000（3nm，1×Cortex-A78 + 4×Cortex-A55），Mali-G68 MP2 | 同左 |
| 内存/存储 | 2GB LPDDR5 + **32GB** | 同左 |
| 连接 | Wi-Fi 2.4/5GHz（802.11 a/b/g/n）、蓝牙 5.3、NFC、双频 GPS | 同左；LTE 版为 eSIM |
| 传感器 | BioActive（PPG/ECG/BIA）、体温、气压计、陀螺仪等 | 同左 |
| 防护 | 5ATM + IP68（无 MIL-STD-810H，那是 Ultra） | 同左 |
| 系统 | 出厂 Wear OS 5 → Wear OS 6（One UI 8 Watch）→ 2026-12 起推送 Wear OS 7 / One UI 9 Watch | 同左 |

- 峰值亮度 2000 尼特，蓝宝石水晶玻璃，铝合金表体，右侧两枚实体键。
- 续航：官方标称最长约 40 小时（44mm）；省电模式实测约 40h，AOD 常开约一天出头。**40mm 电池小 1/3，强烈建议买 44mm**。
- 二手参考价：闲鱼约 **470 元**（2026-12 用户实盘）。买到的是蓝牙版还是 LTE 版，以手表「设置 → 关于手表」里的型号为准。
- 来源：三星中国商城规格页 <https://www.samsung.com.cn/watches/galaxy-watch/galaxy-watch7-44mm-green-bt-sm-l310nzgachc>；Notebookcheck 44mm LTE 评测 <https://www.notebookcheck.net/Samsung-Galaxy-Watch-7-LTE-44-mm-review-Samsung-smartwatch-makes-a-giant-leap-in-performance.901186.0.html>；Tom's Guide 评测 <https://www.tomsguide.com/wellness/smartwatches/samsung-galaxy-watch-7-review>；One UI 9 推送报道 <https://www.androidauthority.com/galaxy-watch-7-one-ui-9-watch-stable-update-3746510>。

## 2. 联网能力（蓝牙版）

| 方式 | 说明 |
|---|---|
| Wi-Fi 直连 | 2.4GHz / 5GHz 双频，可独立上网（不需要手机） |
| 蓝牙共享手机网络 | 与手机配对后通过蓝牙 PAN 借用手机网络；实际 1–2 Mbps 量级，延迟高、易抖动 |
| 手机热点 | 手机开热点，手表连 Wi-Fi；外出不带 LTE 时的最佳折中 |

- **eSIM**：蓝牙版没有；只有 LTE 版才有。外版 LTE 版硬件支持 eSIM，但国内运营商（联通/移动/电信）按国行入网白名单开通，外版 LTE 一般开不了；国行 LTE 版支持中国联通 eSIM 一号双终端（<https://www.ithome.com/0/779/192.htm>）。
- **ADB 无线调试必须走 Wi-Fi**（或手机热点），不能走蓝牙。
- 对语音项目：主链路用 Wi-Fi 或手机热点；蓝牙共享做省电备用，不扛长连接实时音频。

## 3. 无线 ADB 步骤

前提：电脑和手表在**同一个 Wi-Fi**（或同一个手机热点）下。

1. 手表：**设置 → 关于手表 → 软件信息 → 连续点「软件版本」5–7 次**，按提示确认（可能要输入锁屏 PIN），打开开发者选项。
2. **设置 → 开发者选项 → 打开「ADB 调试」和「无线调试」**。
3. 点进「无线调试」：页面上方显示「IP 地址和端口」；点「使用配对码配对设备」得到配对用的 IP:端口 + 6 位配对码。
4. 电脑（Windows PowerShell / Git Bash 均可）：

```bash
ADB="E:/Android/Sdk/platform-tools/adb.exe"

# 配对（端口是配对弹窗里的端口，和无线调试主页面的端口不是同一个）
"$ADB" pair 192.168.x.x:xxxxx
# 输入手表上显示的 6 位配对码

# 连接（端口是无线调试主页面的「IP 地址和端口」）
"$ADB" connect 192.168.x.x:xxxxx

# 确认
"$ADB" devices
"$ADB" shell getprop ro.product.model
"$ADB" shell getprop ro.build.version.release    # Android 版本
"$ADB" shell getprop ro.build.version.sdk        # API level
"$ADB" shell getprop ro.product.cpu.abi
"$ADB" shell dumpsys battery | head -20
```

5. 验证装 App：

```bash
"$ADB" install -r app-debug.apk
"$ADB" shell monkey -p <package.name> 1
```

## 4. 已知坑

- **adb 版本**：`C:\Windows\System32\adb.exe` 是 1.0.26，**不支持 `adb pair`**；用 SDK 里 37.0.3 的 adb（本机 `E:\Android\Sdk\platform-tools\adb.exe`）。
- **端口会变**：无线调试重启/关闭重开后端口会变，配对可能失效；需要重新配对。建议写个脚本，把当前 IP/端口/配对码填进去再跑。
- **AP 隔离**：有些路由器开了客户端隔离，手表和电脑互相不通 → 换手机热点或路由器设置。
- **二手锁**：先确认没有前机主的三星账号/FRP/Knox 锁；国行无 GMS 对自研 App 无影响（只是 Play 服务类功能不可用）。
- **无 USB 口**：Galaxy Watch 7 只能磁吸无线充电，调试只能用无线 ADB；第三方磁吸充电器约 20–50 元（原装 100–200 元）。
- **续航争议**：2026-04 有用户报告系统更新后续航变差（<https://www.notebookcheck.net/Samsung-Galaxy-Watch-users-report-poor-battery-life-after-recent-updates.1273725.0.html>）；二手到手先看系统版本并实测一晚待机耗电。
- **root/刷机**：GW7 有社区 root 先例（XDA「Wear OS 6 bootloader unlock and rooting」），但本项目先不 root，按官方系统做；需要时再评估。

## 5. 到手验收清单（TODO）

- [ ] 开机、充电正常；屏幕无划痕/坏点；表冠/按键手感正常
- [ ] 关于手表 → 型号/存储/系统版本（确认 44mm、32GB、Wear OS 版本）
- [ ] 确认没有账号锁/FRP；能登录自己的三星账号
- [ ] 打开开发者选项 + 无线调试；电脑 `adb pair` / `adb connect` 成功
- [ ] `adb install` 一个最小 APK 成功并能启动
- [ ] 测 Wi-Fi 2.4/5GHz 连接、蓝牙连手机共享网络
- [ ] 装一个前台服务跑一晚，记录耗电（配 `adb shell dumpsys battery`）
- [ ] 跑一次 `adb shell getprop ro.build.version.sdk` 记录 API level，写进 README

## 6. 实机验收记录（2026-12-25）

- 型号：`SM-L310`（`ro.product.model`，44mm 蓝牙版 / 外版），`ro.product.name=fresh7blue`
- 系统：**Android 16**（`ro.build.version.release=16`），**SDK 36**（`ro.build.version.sdk=36`）
- 构建：`BP2A.250325.020.L310XXS2BZF4`
- ABI：**`armeabi-v7a,armeabi`** —— 只有 32 位用户空间；任何 native `.so`（sherpa-onnx KWS、Opus 编码器等）必须提供 `armeabi-v7a` 版本，或改用纯 Kotlin/Java 实现
- 存储：`/data` 22G，已用 700M，可用 21G；包数量 251
- 电池（`dumpsys battery`）：level 54%、wireless powered=true、`mSavedBatteryAsoc=100`（电池健康 100%）
- 无线 ADB（2026-12-25）：手表开「无线调试」→「使用配对码配对设备」得到配对端口+6 位码；电脑用 `adb pair <ip>:<配对端口> <码>` 配对成功后，`adb connect <ip>:<无线调试端口>` 连通（`adb devices -l` 显示 `192.168.137.184:46113 device product:fresh7blue model:SM_L310`）。IP/端口会变，配对密钥保存在本机，端口变了只需重新 `adb connect`，配对弹窗过期需要重新要码。
