# 小腕中枢 2.0：远程 DSH 管理、三星健康多维读取与手表桥接

日期：2027-01-01

## 定位

独立的 Android 手机 App **小腕中枢**（包名 `com.scarlet.watchagent.link`，显示名「小腕中枢」，不再叫“手机伴侣”）把此前的蓝牙桥升级为一体化控制台：

1. **远程管理 DSH**：手机直接连 DeepSeek Harness 网关，看会话、发消息、审批、切模型；
2. **三星健康**：手机端通过 Samsung Health Data SDK 读取多维健康数据并展示；
3. **手表桥接**：按需响应手表 RFCOMM 请求（定位流、睡眠），手表不再常驻监听蓝牙；
4. **设置/权限**：一站式授权与连接配置，后台前台服务保活。

## 远程 DSH

- 新增 `DshClient.kt`：OkHttp WebSocket，复用网关 `/ws/agent` v1 协议：
  - 握手 `hello` → `snapshot`；认证 `Authorization: Bearer <token>`；`POST /pair` 配对码换令牌；
  - 连接目标：公网 `wss://39.108.93.52:10020/ws/agent` 或局域网 `wss://<PC-IP>:8765/ws/agent`（设置页/配对页可改）；TLS 指纹 pin 与 WatchAgent 相同（自签 LAN 证书允许任意主机名但验证 SHA-256）；
  - 支持：会话目录（`session_index` + 实时 `sessions` 合并，本地搜索，过滤归档）、打开会话并订阅 `watch.session`、消息 `snapshot`/`message.upsert`/`history.page`（加载更早）、发送 `session.prompt`（排队/插入 `mode=queue|steer`）、停止 `session.cancel`、新建 `session.create`（选工作区）、重命名、置顶、归档、模型目录 `models.request`/`models.list` 与 `session.model`（模型+思考强度）、审批 `approval.requested/resolved/approval.respond`（允许一次/拒绝）；
  - 断线自动重连（1/2/4/8/15 秒退避）、20 秒 ping、90 秒无消息看门狗；审批请求本地通知（`hub_dsh_events` 渠道，点击回 App）；
  - 令牌仅存本机私有 `SharedPreferences("hub_dsh")`，不写日志。
- 新增 `DshScreens.kt`：Compose 界面——未连接时配对/令牌页；已连接时“会话 / 审批 / 模型”三个分栏；聊天页含消息气泡（思考/工具可展开）、审批条、加载更早、发送/排队-插入切换、重命名/切模型/停止/置顶/归档菜单。
- 已真机验证（局域网）：手机连接 `wss://192.168.3.36:8765/ws/agent`，网关日志 `client connected ('192.168.3.39', ...) → hello from watchagent-phone last_seq 0`；App 显示 19 个会话、后端 dsh；打开会话成功拉取消息。
- 已真机验证（公网 Hub，多客户端升级后）：手机连接 `wss://39.108.93.52:10020/ws/agent`，与手表同时在线；Hub `/health` 返回 `"backend":true,"client":true,"clients":2`；网关日志 `hello from watchagent last_seq 13` 与 `hello from watchagent-phone last_seq 0`；App 总览显示已连接/19 会话/后端 dsh（截图 `docs/data/hub-public-20270101.png`）。

### 已知限制（v1）

- **公网 Hub 已升级为多客户端（2027-01-01）**：ECS `/root/watchagent-hub/watch_hub.py`（备份 `watch_hub.py.bak-20270101`）现把 agent 通道改为 `clients` 字典：backend 帧广播给所有客户端，客户端帧经 `backend_write_lock` 串行写入 backend，`/health` 增加 `clients` 计数；voice 通道保持单客户端。部署后 `systemctl is-active watchhub=active`，`/health` 实测 `clients=2`。局域网也可通过 `wss://<PC-IP>:8765/ws/agent` 直连（keeper 监听 `0.0.0.0:8765`）。
- **共享后端订阅注意**：Hub 多客户端共用同一条本地网关后端连接，网关的 `watch_targets` 按连接只保存一个会话 id；若手表和手机**同时打开不同会话**，`message.upsert` 定向会跟随最近一次 `watch.session`，同时聊天可能串流。当前单设备操作/另一设备在首页时正常；彻底隔离需要 Hub 为 phone 增加独立通道与独立本地 WS 连接（后续可做）。
- 尚未接入：文件浏览/上传、终端、队列条目编辑/撤回、真实 token 级流式输出、子代理/多智能体、提问卡与“本对话全部允许”、远程切换 DSH Web UI、会话正文搜索/删除（relay 也无）、应用内语音听写。后续可通过网关 WS 转发 relay HTTP 端点补齐。
- 网关 `/pair` 返回全局 token（无逐设备撤销），令牌明文存 SharedPreferences；后续可迁移 Keystore/EncryptedSharedPreferences 并支持多设备 token。

## 三星健康

- 新增 `phone-companion/src/main/java/com/scarlet/watchagent/link/health/HealthRepository.kt`（Samsung Health Data SDK v1.1.0，AAR 实测）：
  - 读取维度（顶层 JSON）：`sleep`（复用 SamsungSleep：最近一夜、评分、7 晚平均/夜数、入睡/醒来时间）、`steps`（今日/24h）、`heart_rate`（最新 bpm、最低/最高、时间）、`spo2`（最新、最低/最高）、`exercise`（近 7 天次数/时长/热量/距离与最近条目）、`weight`/`body_composition`（体重、体脂、骨骼肌、BMI、BMR、体水分等）、`activity`（今日/24h 活动热量、距离、活动时间）、`skin_temperature`；`missing` 记录未授权/无数据/不支持原因；`resting_heart_rate` 因 SDK 无对应类型恒为 null；
  - 权限请求/授予检查/同步 API；只有至少一个维度成功才写缓存；失败不覆盖旧缓存；`Dispatchers.IO` + Mutex。
- 新增 `HealthUi.kt`：健康页显示睡眠（昨晚/评分/7 晚平均/有效夜数/入睡醒来）、今日活动与步数、生命体征、身体成分、缺失维度；授权与刷新按钮。
- 已真机验证：先启动三星健康（此前被系统 stopped 导致 `PlatformInternalException: 9004`），在权限弹窗打开“所有权限”并完成；加入 Gson 2.11.0（SDK 运行时依赖）后：
  - `WatchLinkSleep: sleep read records=4 latest=true nights=4`
  - `WatchLinkHealth: syncAll ok=true missing=1`
  - 界面显示：昨晚睡了 4小时3分、睡眠评分 61、7 晚平均 6小时10分、有效夜数 4、入睡 04:28 · 醒来 08:31；`missing=1` 为 SDK 不支持的静息心率。

## 手表桥接与 PixelWeather 清理

- 沿用 `phone-companion` 的 RFCOMM 服务（`LOCQ/LOCS/SLEQ/PING`）与 WatchAgent 的 `WatchPhoneLink` 按需客户端；手机 App 更名后包名不变，旧数据/权限（三星健康、定位、蓝牙）保留。
- 小腕中枢 App 授权页改为 Compose 总览/设置；`LinkService` 前台通知改为“小腕中枢运行中”，并在 onCreate 启动 DSH 连接（后台可收审批通知）；总览页显示桥接服务状态、权限 chips、DSH/健康入口。
- **PixelWeather 已卸载**（手表与手机 `pm uninstall com.scarlet.pixelweather` 均 Success）；验收：
  - 手表前台高德：`WatchPhoneLink: location stream connected; LOCS sent` → `PhoneLocationBridge: injected phone location as gps+network ... source=phone`；手机 `WatchLinkService: command=LOCS`，每秒推送定位。
  - 离开高德后定位流关闭/移除测试 provider；再回高德自动重连。
  - 睡眠：`WatchPhoneLink: SLEQ: sleep updated minutes=243 nights=4`；手机 `command=SLEQ` 回复 `sleep_minutes=243, sleep_score=61, nights=4`。
  - 注意 RFCOMM 并发：高德前台占用 LOCS 期间触发健康刷新，第二个 SLEQ 连接可能未被及时 accept 而失败；退出高德后 SLEQ 正常，健康刷新下一次会重试。
- 清理 `PixelWeather.kt`、语音/UI 中的 `pixel_weather` 上下文、`PoiSearch` 的旧 ContentProvider 查询、Manifest 旧 provider 查询；`DeviceController` 的“天气”改为打开原生三星天气。

## 关键文件

- 手机 App：`watch-app/phone-companion/src/main/java/com/scarlet/watchagent/link/{DshClient.kt,DshScreens.kt,HubUi.kt,HealthUi.kt,MainActivity.kt,LinkService.kt}`、`link/health/HealthRepository.kt`、`build.gradle.kts`、`AndroidManifest.xml`、`res/values/strings.xml`。
- 网关：`tools/watchagent-keeper.py` 网关监听改为 `0.0.0.0:8765`。
- 文档截图：`docs/data/hub-overview-20270101.png`、`hub-dsh-sessions-20270101.png`、`hub-dsh-chat-20270101.png`、`hub-health-sleep-20270101.png`。
- 构建产物：`phone-companion/build/outputs/apk/debug/phone-companion-debug.apk`（约 56 MB）；WatchAgent `app/build/outputs/apk/debug/app-debug.apk`。

## 收尾状态

- 手机：小腕中枢 2.0 已安装，位于前台服务（`LinkService` 常驻通知），已授蓝牙/定位（始终）/通知/三星健康所有权限；健康缓存已写入 4 小时 3 分睡眠；DSH 连接使用 LAN 端点。
- 手表：新版 WatchAgent 已安装（`BLUETOOTH_CONNECT`、`mock_location=allow`、无障碍/通知监听保持），高德定位桥与 SLEQ 均正常；PixelWeather 已卸载；`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、HOME、无 `[mock]` 残留。
- 尚未完成：手表/手机同时打开不同会话的独立订阅隔离（多客户端 Hub 共享 watch_target）、文件/终端/队列编辑/流式 token 等 v1.5 功能、令牌加密存储。
- 新增文件：`Galaxy-Watch-App/tools/mock-gateway/watch_hub.py`（多客户端版）；部署用 `E:/肥鱼不乐园/ecs-hub/watch_hub_multi.py` 与本地自测 `test_hub_multi.py`（2 客户端并发帧 40/40 完整、双向广播通过）；ECS 通过 Workbench CLI（`workbench exec/download/upload`）维护。
