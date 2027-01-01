# 125 · 健康监测佩戴/充电保护、手机拍照上传与 phone 独立通道

日期：2027-01-01

## 1. 健康误报：没戴手表却说“心率过高/久坐”

### 现象与根因
- 手表放在无线充电座上未佩戴时，旧快照仍有 `heart_rate: 121` 且 `heart_rate_time` 被刷新成当前时间。`HealthManager.readSensors()` 在充电/离腕时仍可能拿到 Health Services 或传感器缓存的旧心率；`refreshBlocking()` 随后把 `heart_rate_time` 写成 `System.currentTimeMillis()`，使旧值看起来“新鲜”。
- `HealthAlertNotifier` 之前允许 2 小时内心率触发 `hr_high`，心电/久坐也没有佩戴或充电判断；久坐基线还缺少跨天重置，第二天步数回零时会立刻达到 90 分钟阈值。
- 语音服务端 `context.health` 也会把陈旧心率交给 LLM，导致“心率过高/久坐”的误报。

### 修复
- `HealthManager.kt`
  - 新增 `isCharging(ctx)`；充电时跳过 Health Services / `Sensor.TYPE_HEART_RATE` 的心率读取，被动心率 `updatePassiveHeartRate()` 也忽略充电期间的推送。
  - `snapshot()` 输出 `charging`、`wearing`、`heart_rate_fresh`、`heart_rate_age_sec`；只有非充电、心率在 10 分钟内才视为 `wearing=true`。充电或过期时 `heart_rate`、`heart_rate_time`、`resting_hr`、`spo2` 输出 `null` 并进入 `missing`；`last_alert` 仅在佩戴中（或低电量）才展示。
- `HealthAlertNotifier.kt`
  - 充电或 `wearing=false` 时跳过全部健康告警（仍允许低电量提醒），同时清掉旧的心率/久坐冷却与 `last_alert`，避免旧误报阻塞后续真实告警。
  - 心率新鲜度收紧为 10 分钟；血氧要求 30 分钟内有效；久坐提醒只在佩戴且非充电时运行，并按 `sed_day` 每天重置基线，未佩戴/夜间也重置基线。
- 语音提示词（PCSERVER 已部署）
  - `watch_persona.py` 与 `voice_agent.py` 新增佩戴/充电保护：`charging=true` 或 `wearing=false` 时绝不断言“当前心率过高/过低”或“正在久坐”，应如实说手表可能在充电/没戴/暂时测不到；只有 `wearing=true` 且 `heart_rate` 非空时才分析当前心率。

### 真机验证（2027-01-01 17:29–17:33）
- 手表在无线充电座（85%）：日志 `heart rate sensor read skipped while charging`，`refresh snapshot: {"steps":6639,"available":true,"source":"sensors"}`（无心率值）。
- 通过 debug `health_rule_set hr_high=120` 触发立即健康检查：
  - `HealthManager: snapshot flags: charging=true wearing=false hrFresh=false hrAgeSec=-1`
  - `HealthAlert: health alerts skipped: charging=true wearing=false`
  - prefs 中旧 `last_alert` 已被清除，未再产生新告警。
- 语音服务端 `watch_persona.py` / `voice_agent.py` 已上传 PCSERVER 并重启 `WatchVoiceGateway`，公网语音 Hub `backend:true`。

## 2. 小腕中枢：拍照、相册图片上传与聊天界面打磨

### 手机端（phone-companion）
- 新增 `link/DshAttachments.kt`：读取图片 Uri、按 EXIF 处理方向、缩放（长边≤1600px）、JPEG 82% 压缩，若 base64 超过 2MB 自动逐级降质/降尺寸直到 JPEG ≤1.5MB；非图片文件原样上传（≤10MB）；文件名清理与引用文本生成。
- `DshClient.kt`：新增 `file.upload` 请求与 `file.upload.result` 处理，`uploadFile(sessionId,name,base64,callback)`；上传中状态 `uploading/uploadStatus`，45s 超时，断线/心跳失败清空 pending 并回调失败；公网默认地址保持 `wss://39.108.93.52:10020/ws/phone`。
- `DshScreens.kt`：聊天输入栏重做为胶囊输入区（附件菜单 / 输入框 / 排队或插入 / 发送）；附件菜单提供「拍照 / 从相册选图 / 发送文件」；上传中显示进度并禁用重复选择；成功后把 `[图片：<name> · <path>]` 或 `[文件：...]` 插入输入框并 Toast，由用户补充文字后发送；同步打磨顶栏、消息气泡、会话卡片、空状态与审批条。
- `AndroidManifest.xml` + `res/xml/file_paths.xml` + `build.gradle.kts`：新增 `androidx.core.content.FileProvider`（authority `${applicationId}.fileprovider`，仅暴露 `cache/camera/`）与 `IMAGE_CAPTURE` queries；拍照使用系统相机 Intent，不申请 CAMERA/存储权限；显式加 `androidx.core:core-ktx:1.13.1`。
- 已构建 `phone-companion-debug.apk`（约 67.5MB）并安装到手机 `192.168.3.39:41887`（`Success`）。

### 网关/中继
- `dsh_bridge.py`：`DshRelayClient.upload_file()` → `POST /api/upload {id,name,base64}`；`DshBridge.upload_file()` 把 relay 返回的 `bytes` 归一化为 `size`。
- `server.py`：`Gateway.handle_text()` 新增 `file.upload`，校验 `session_id`、单文件名与 base64（≤16MB 字符），在 `asyncio.to_thread` 调 `DshBridge.upload_file()`，回复 `file.upload.result`（`ok, client_msg_id, session_id, name, path, size, error`）；失败回传明确错误。
- 协议测试（本地网关直连，测试文件已删除）：
  ```
  → {"v":1,"type":"file.upload","client_msg_id":"t-f7074f42","payload":{"session_id":"session-a471...","name":"pw_upload_test_1798795887.png","base64":"..."}}
  ← {"v":1,"type":"file.upload.result","payload":{"ok":true,"client_msg_id":"t-f7074f42","session_id":"session-a471...","name":"pw_upload_test_1798795887.png","path":"pw_upload_test_1798795887.png","size":12,"error":""}}
  ```
- 限制：图片为有损 JPEG（透明区铺白）；上传成功后需用户自己点发送；同一时刻只允许一个上传；照片方向依赖 EXIF；公网 Hub 对单帧大小限制尚未实测（首次真机大图上传若被断开需分片或降低上限）。

## 3. 公网 Hub 手机独立通道，消除 `watch_targets` 串流

- `watch_hub.py`：新增 `/ws/phone` 与 `/ws/phone-backend`，phone 通道使用独立客户端/后端与独立 latest/backlog；agent 通道保持不变。`/health` 现在同时返回 agent、phone、voice 状态。
- `server.py` 与 `watchagent-keeper.py`：本地网关以 `--hub-channel agent,phone` 同时桥接两个通道；`DshClient.DEFAULT_ENDPOINT` 改为 `wss://39.108.93.52:10020/ws/phone`。
- 公网 Hub 已部署重启；手机切换 endpoint 至 `/ws/phone` 后验证：
  - `/health`: `agents clients=1`、`phone: backend=true, clients=1`。
  - 网关日志：`hub bridge: enabled -> ... channel= agent` 与 `channel= phone`，两条 backend/local connected。
- 结果：手机和手表各自使用独立 Hub 通道与独立本地 bridge 连接，不再共享 `watch_targets`，同时打开不同会话不会互相串流。

## 4. 验证状态与限制
- 健康修复：真机日志验证充电/未佩戴时 `wearing=false`、心率被跳过、告警跳过且旧误报状态被清理；未做真实佩戴运动/高心率场景回归。
- 手机上传：网关协议端到端验证通过；APK 已安装，但测试时手机处于锁屏界面，未能在 UI 上实际完成一次拍照/相册选择上传，需用户解锁后实机确认。
- 保持：手表 `screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、回到 HOME；未引入新的测试定位 provider。
