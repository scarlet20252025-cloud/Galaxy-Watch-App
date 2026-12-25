# 手表 App 推荐调研（2026-12-25）

> 设备约束：外版 Galaxy Watch 7 44mm 蓝牙版（SM-L310）、Wear OS 7 / Android 16（SDK 36）、**ABI 只有 armeabi-v7a（32 位用户空间）**；无 LTE；Play 商店已冻结（可用 `pm enable --user 0 com.android.vending` 恢复）；用户在一加 Ace 2V（ColorOS 16 国行，有 GMS）上，身处中国大陆。
> **只做推荐，未安装、未修改设备。** 标注：`官方`＝厂商/媒体明确支持；`社区实测`＝同款 Watch 7 的 2026 年实测记录；`APK 数据`＝仅核对包/ABI，未运行；`不确定`＝需实测。

## 1. 高德地图（用户点名）

- **没有找到高德官方面向国际版 Wear OS 的独立 App**。高德 2021 年的「智能手表版」是**手机端导航同步到手表**的形态（手机发起步行/骑行导航，手表显示转向、距离、到达并震动/语音提醒）；当时适配小米 Watch S1、华为 Watch GT2 系列等（[央广网 2021-12-29](https://tech.cnr.cn/techph/20211229/t20211229_525701868.shtml)）。
- **国行三星手表应用商店**里有「高德地图」渠道版（与微信、支付宝、网易云音乐、QQ 音乐、Keep 等同在一批，[什么值得买](https://post.smzdm.com/p/a5ro2kwx)）；但外版手表没有该商店，需要另找 APK 侧载。
- **外版可试的 APK**：「高德地图手表版」**1.1.0（Build 1100）**，包名 `com.autonavi.minimap.watch`，12.1 MB，**armeabi-v7a**，Android 8.0+（minSdk 26 / targetSdk 28），提取自 OPPO Watch X（[AppShare](https://sharess.app/page/app/detail?id=%2FEx8AXyObxL2w%2FLwcMqOeg%3D%3D)）。32 位 ABI 符合要求、targetSdk 28 在 Android 16 上仍可安装，但**在 Wear OS 7 + 外版三星 Watch 7 上没有公开成功实测**；是否需要手机端高德/中国账号/OPPO 渠道校验**不确定**。
- 替代：**WanqiMap**（Wear OS 4+ 开源骑行导航，手表端高德 SDK 算路 + HUD；需自己申请高德 Key；2 star，v1.0 Release 无预编译 APK，需自行编译；[GitHub](https://github.com/lishijiedev/WanqiMap)）；**DragonRadar**（Wear OS 高德骑行导航，17 star，新版不开源；[GitHub](https://github.com/qtopie/DragonRadar)）。最省事替代：手机高德/百度导航 + 手表接收通知（只有文字/转向，不是完整地图）。

## 2. 其他值得看的 App

| App（功能） | 兼容性判断 | 获取渠道 / 版本 | 依赖 / 限制 | 来源 |
|---|---|---|---|---|
| **支付宝手表版**（付款码、乘车码） | `APK 数据`：armeabi-v7a，Android 10+；可装性较高，外版三星未实测 | AppShare 10.6.35（36.9 MB）等；三星国行商店也有 | 中国支付宝账号；优先选 Wear OS/三星渠道版，儿童手表提取版界面不一定合适 | [AppShare](https://sharess.app/page/app/detail?id=Tb6OGg9Xn3K_1QAKvPMR3_NXAY6vJcfkaSeBgzuAezO4_A%3D%3D) |
| **讯飞输入法手表版**（中文语音/手写/拼音） | `APK 数据`：armeabi，11.1 MB，Android 15+；理论可装，可在设置里设为默认输入法 | AppShare 9.0.9133 | 无 GMS/账号 | [AppShare](https://sharess.app/page/app/detail?id=u1iSMbHnWcKDbbqXlHsOa-OSR9M-TSresIy8_lpogWZqfA%3D%3D) |
| **网易云音乐手表版**（在线/离线听歌、每日推荐） | `社区实测`：同款 Watch 7 在 Wear OS 6 上通过洋葱商店安装可用（播客不可用）；ABI 未核实 | 洋葱商店 / 第三方记录 3.0.32、3.0.39 | 网易云中国账号；VIP 跟手机 | [实测博客](https://mrdrinking.pages.dev/galaxy-watch-zhe-teng-ji/) · [洋葱商店](https://onionapk.com/store) |
| **微信手表版**（独立收发消息、快捷回复、付款码） | `官方(国行)` + `不确定(外版侧载)`：Watch8 Classic 2026-02 更新上线 1.0.6；外版 Watch 7 + 一加未验证，32 位需查包 | 三星国行应用商店 / 社区侧载 | 手机微信扫码；社区称外版需手机装 Wear OS by Google 并重启；一加+外版未验证 | [IT之家](https://www.ithome.com/0/921/931.htm) · [知乎外版教程](https://zhuanlan.zhihu.com/p/585464806) |
| **百度地图手表版**（手机导航路线显示到手表） | `官方机制(国行)`：手机必须装**三星渠道版**百度地图并保持连接；外版需「交换应用」；外版+一加需实测 | 三星国行商店/提取；[手机版下载](https://newclient.map.baidu.com/client/miniapp/landing?m=slide&oem=samsung) | 必须连手机；国内服务 | [WearOS 工具箱](https://help.wearosbox.com/faq/app/baidumap.html) |
| **哔哩终端**（第三方 B 站客户端） | `社区实测`：同款 Watch 7 可用（UI 适配手表）；原版停更，有社区分支 | [官网](https://biliterminal.cn/) · [GitHub](https://github.com/huanli233/BiliClient) | B 站账号；ABI 需查 | 同左 |
| **洋葱商店**（手表端第三方应用商店） | `社区实测`：Watch 7 可用；One UI 8 上安装可能需 Shizuku/App Ops | [onionapk.com/store](https://onionapk.com/store) v1.0.3 | 允许未知来源；注意仅从官网获取 | 同左 |
| **Telegram / TGwear** | `社区实测`：Watch 7 可用；官网版 UI 需调分辨率，TGwear 更适配 | Telegram 官网 / [TGwear](https://github.com/TGwear/TGwear/releases) | 中国大陆需代理（手表上配代理麻烦，不推荐日常） | 实测博客同上 |

**趣味/工具**：Material Notes（本地笔记）、LocalSend（跨设备传文件）、抬腕文件（文件管理）、Gboard Wear OS、RikkaHub（手表上跑 LLM 客户端，自备 API Key）；喝水/番茄钟没有查到 32 位兼容的成熟第三方，直接用系统计时器/秒表/录音机即可（[实测博客](https://mrdrinking.pages.dev/galaxy-watch-zhe-teng-ji/)）。

## 3. 最值得先试（5 个以内）

1. **支付宝手表版** — 最有希望装上就能用，armeabi-v7a 明确（先核对 ABI）。
2. **讯飞输入法手表版** — 依赖最少，解决中文输入。
3. **网易云音乐手表版** — 同款 Watch 7 有实测，音乐需求覆盖较好。
4. **高德地图手表版 1.1.0（OPPO 提取版）** — 用户最想要，但需验证能否打开/搜索/算路/登录；失败就退回手机导航 + 通知。
5. **微信手表版 1.0.6** — 价值最高、外版+一加最麻烦，放最后。

## 4. 不建议 / 可能装不上

- **只有 `arm64-v8a` 的 64 位 APK**：SM-L310 用户空间只有 32 位，nv 库必须有 `lib/armeabi-v7a/` 或完全无 native 库（纯 Java/Kotlin）。装前用 zip 工具/Python zipfile 检查 `lib/`。
- **Google 地图 / Keep / 翻译 / 助理**：需要 GMS + 稳定的 Google 网络，大陆网络不通时不可用；Google 地图国内 POI 也差。
- **Spotify / Strava / Komoot**：需海外账号/网络/订阅，部分新版可能仅 64 位，32 位兼容不确定。
- **Keep 健身 / QQ 音乐**：国行三星商店有，外版没有该商店；未查到外版 Watch 7 可侧载的 32 位版本，先别放第一批。
- **手机版微信 / 高德车机版 / 百度手机版 / 微信儿童版**：不要往手表推；很容易 split APK 失败或登录受限。
- **不要装「Wear OS 中国版」组件或动系统分区**：可能锁区/破坏已有外版配对。
- 安装前自查：① 32 位兼容；② 国内 App 包名不是手机版；③ 外版用国内 App 前，手机装 Wear OS by Google（社区方案，需实测）；④ 先看 `adb install` 的报错类型（ABI / 签名 / 兼容）再决定是否继续。

## 5. 当前设备状态提醒

- Play 商店当前已冻结：`adb shell pm enable --user 0 com.android.vending` 可恢复（Play 上很多应用需要 Google 服务和网络）。
- 手表当前无线调试端口重启后会变；配对密钥已保存，可用 mDNS 自动发现（上次重启后自动发现 `adb-RFAY81JN3SL-d5oBWw._adb-tls-connect._tcp`）。
- 以上均**未安装**，按照用户要求“只是推荐和确认功能，不用急着安装”。
