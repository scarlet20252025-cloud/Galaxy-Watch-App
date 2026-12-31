# 手表端网易云音乐 / 高德地图安装与语音直接控制

日期：2027-01-01

## 1. 安装

- 设备：Galaxy Watch7 SM-L310（Wear OS 7 / Android 16 / One UI 80000，armeabi-v7a）。
- 网易云音乐手表版：`com.netease.cloudmusic.watch` 3.0.40（32/64 位，minSdk 19，约 16.6 MB），来源 HiWear 资源 3196（转载自微思应用商店）；已安装。
- 高德地图手表版：`com.autonavi.minimap.watch` 1.1.0（32 位，minSdk 26，约 13.6 MB），来源 HiWear 资源 2247；已安装。
- 已同意两个 App 的首次隐私提示；给高德授予了位置、存储、麦克风（运行时权限）等；未登录网易云账号（未索要/保存任何账号或令牌）。
- 临时用于探索的中文测试输入法 ADBKeyboard 已卸载，输入法恢复为三星键盘；探索期用的模拟位置提供者（gps/network test provider）已移除，系统定位保持开启以便高德获取真实定位。本功能代码不调用 Google 地图/GPS/Play 服务。

## 2. 直接控制方式（不用坐标点击/原始触控）

### 网易云音乐
- 打开：`open_app` → `com.netease.cloudmusic.watch`。
- 搜索：利用其导出的 `orpheus://nm/search` 深链直接进入搜索页（`WatchSearchActivity`）。
- 填词与提交：`AccessibilityService` 对 `com.netease.cloudmusic.watch:id/tt` 执行 `ACTION_SET_TEXT`（支持中文，无需输入法/键盘），再 `ACTION_IME_ENTER` 提交；结果页轮询 `a2c` 行，直接 `ACTION_CLICK` 第一条（网易云自身相关度排序）；播放器页检测 `id/pi`、`id/a1p` 后完成。
- 播放/暂停/下一首/上一首/停止：`AudioManager.dispatchMediaKeyEvent` 直接控制活动 MediaSession；`MediaInfo` 读取当前曲目（title/artist/playing）注入语音上下文 `media`。
- 本地语音捷径：`LocalVoiceCommands` 在手表端解析“用网易云播放/放<歌名>”“放一首<歌名>”“我想听<歌名>”等；普通语音模式会直接执行并关闭本轮云端 LLM 回合，再用 `voice.speak`（同一 GPT-SoVITS 音色）播报确认。

### 高德地图
- 该 APK 只导出启动 Activity（无 VIEW 深链/导出 Service/AIDL），因此采用**无障碍语义动作**（不是坐标点击）：全部通过 `AccessibilityNodeInfo` 的 `ACTION_SET_TEXT` / `ACTION_CLICK` / `ACTION_IME_ENTER` 与节点 id 驱动。
- 流程状态机 `AppControl`（每次只允许一个操作，短轮询、全部有超时）：
  1. 启动/回到首页 `searchInput`（若在导航 HUD 先点 `closeBtn`，遇到首次提示点 `btnPositive`）；
  2. `searchInput` 点击聚焦 → `ACTION_SET_TEXT(目的地)` → `ACTION_IME_ENTER`；
  3. 等待 `poiName` 结果（最长 22s；若出现 `tv_empty/暂无信息` 则提示“高德没拿到定位或没搜到目的地”）；点第一个结果行；
  4. 路线页点 `footNaviEtaBg`（步行）或 `rideNaviEtaBg`（骑行，用户说骑车/骑行时）；
  5. 方案页点 `routeType` 行；首次出现的“步行导航使用提示”点 `btnPositive(同意)`；
  6. 以 `hudModeTitle`/`closeBtn` 出现确认已开始导航，回报成功或失败原因（Toast + log）。
- 注意：高德手表版搜索/导航依赖系统 LocationManager 的 gps/network 定位；**无定位就会“定位失败/暂无信息”**，此时语音会提示用户到有信号处或开启定位。测试时临时用本地 test provider 验证过流程，已移除，不会留下假位置。
- 高德手表版仅提供步行/骑行两种方式（无驾车）；默认步行，`骑行/骑车/自行车` → 骑行。

### 语音动作与上下文
- 新增动作：`music_play`（target=歌名/歌手+歌名）、`amap_navigate`（target=目的地，mode=walk/ride）；`voice_actions.py` 快路径支持“用网易云播放…”“放一首…”“我想听…”“用高德导航去/到…”“骑行导航去…”等，`validate_watch_action` 校验参数。
- `DeviceController` 执行这两个动作并调用 `AppControl`；`open_app` 增加网易云/高德/音乐/地图的包名映射。
- 手表端 `LocalVoiceCommands` 同样解析这些口令，作为**服务器端尚未部署时的兜底**，并在普通语音模式直接执行、用 `voice.speak` 确认；电话模式也拦截本地口令：执行动作 → 忽略旧服务器本轮 LLM 回复/PCM → `voice.done` 后在原 socket 上 `startPhoneListening()` 继续通话（6s 超时保底恢复监听）。这样在 PCSERVER 暂不可达时，电话里点歌/导航也能工作，只是没有该轮的语音确认句（界面字幕显示确认文本）。
- 语音上下文新增 `media`（网易云当前曲目/播放状态）。
- 语音服务器（`voice_actions.py`、`voice_agent.py`、`watch_persona.py`）已同步新动作与提示规则，**但当前 PC 在外网（192.168.3.x），无法 SSH 到学校内网 PCSERVER 10.13.24.1，服务端改动尚未部署**；部署后 LLM 可处理更自由的说法。

## 3. 性能与实测

- 单测：`python -m unittest test_voice_actions test_watch_persona test_voice_memory` → **156 tests OK**（含点歌/导航口令、校验、schema 暴露）。
- 真机（SM-L310，ADB `192.168.3.4:42467`）：
  - 网易云：`music_play("晴天 周杰伦")` 从广播到播放完成约 2.9s（打开搜索 1.1s + 写入 0.3s + 结果点击 0.5s + 播放确认）；日志 `netease results=3 click first preview=1 / 晴天 / Jay`，媒体会话确认 `PLAYING`，随后 `media_control pause` 成功。
  - 高德：`amap_navigate("天安门广场", walk)` 在已有定位时约 6s 完成：搜索结果 → 路线页 → 方案 → HUD，日志 `finish ok=true msg=已用高德开始步行导航去天安门广场`；`closeBtn`/`hudModeTitle` 已确认进入导航界面。
  - 空闲时不占用轮询/CPU（状态机只在命令执行期间按 280ms 轮询且有界）。
- 收尾：测试用 mock 定位已移除（系统 provider 恢复真实 gps/network），媒体音量恢复 15/15，屏幕超时 15000、stay_on=0、HOME；高德/网易云测试后已 force-stop；ADBKeyboard 已卸载；输入法恢复三星键盘；系统定位保持开启（高德使用）。

## 4. 未完成/边界

- 服务端部署待网络恢复（PCSERVER SSH 超时）；目前普通语音与电话模式的上述口令由手表本地拦截兜底，自由句式（如“来首周杰伦的晴天”）在服务端旧版本上可能无法路由到新动作。
- 高德无当前定位时无法开始导航（App 自身行为）；不支持驾车路线（该 APK 只提供步行/骑行）；网易云搜索取第一条结果，部分歌曲可能需要登录/VIP，登录需用户自己在手机/手表完成（未索取凭据）。
- 无障碍控制依赖小腕的“系统语音助手音量控制”无障碍服务已开启（此前已启用）；若用户关闭，将无法操作这两个 App，应提示用户。
