# 模糊导航目的地候选选择 + 语音被打断修复（2027-01-01 12:xx）

## 1. 问题
1. 用户说“导航附近的湿地公园”：ASR 将“湿地”听成“实地”；且该句没有“去/到”，旧快路径不命中，LLM 只打开地图并回复“没法定位你的实时位置”；随后直接报“等不到高德搜索结果，可能定位失败或者网络不通”。
2. 电话/连续对话时助手说话经常说到一半就被下一条回复截断。

## 2. 模糊目的地：本地搜索候选 → 播报选项 → 说“第几个”确认
- 全部在手表本地完成，不依赖 PCSERVER 部署（当前校网外 SSH 不可达）：
  - `LocalVoiceCommands` 新增规范化（“实地公园/失地公园/湿的公园”→“湿地公园”）；解析“导航附近的X/导航到附近的X/带我去附近的X/去X怎么走”；带附近/周边/最近/旁边或纯类别词（湿地公园/公园/医院…）视为模糊目的地，返回 `amap_search_options`（target=清洗后的关键词）。
  - `PoiSearch`：从手表 PixelWeather `/location` provider 读取手机定位，用公开免 Key 的 **OpenStreetMap Overpass API**（overpass-api.de，失败回退 overpass.kumi.systems）做 `around:20000` 名称/公园搜索，按距离排序去重取前 4；20km 内“湿地公园”实测：燕岭湿地公园、荔香湿地公园、银山湿地公园。
  - `DeviceController`：收到 `amap_search_options` 先走 PoiSearch；失败才回退高德 App 内搜索（避免高德搜索卡住把候选流程拖死）；结果存入 `LocalNavigationCandidates`（10 分钟有效）并用小腕 TTS 播报：“附近找到第1个，燕岭湿地公园；第2个，荔香湿地公园；第3个，银山湿地公园。你要去第几个呀？”；`amap_search_cancel` 可清空。
  - 下一轮 `LocalVoiceCommands` 在候选有效时识别“第一个/第1个/选第二个/就第三个吧/1…”或“算了/不去了/取消”，选择后返回 `amap_navigate(target=候选名, mode)`，确认语“好呀，去第1个《燕岭湿地公园》，正在用高德给你规划步行路线～”。
  - 电话模式异步：`VoiceController.localAsyncPending` 等候选搜索与播报完成后再恢复聆听（`VoiceRuntime.localActionCompleted()` → `VoiceController.resumeAfterLocalAsync()`），不会被服务端旧回复或 `voice.done` 提前打断。
  - 失败提示改为“高德搜索暂时没响应，可能是搜索服务忙，稍后再试一次呀。”/“没搜到…换个说法再试试呀。”，不再误报“定位失败/网络不通”。
- 验证日志：
  - `local_voice_parse 导航附近的湿地公园 -> {"action":"amap_search_options","target":"湿地公园","mode":"walk"}`
  - `local_voice_parse 导航附近的实地公园 -> {"action":"amap_search_options","target":"湿地公园","mode":"walk"}`
  - `amap_search_options result ok=true msg=找到3个地点 names=3`
  - `amap candidates speak: 附近找到第1个，燕岭湿地公园；第2个，荔香湿地公园；第3个，银山湿地公园。你要去第几个呀？`
  - `ProactiveSpeaker: connected, voice.speak sent chars=45` → `reply text=附近找到第1个，燕岭湿地公园；…`
  - `local_voice_parse 第一个 -> {"action":"amap_navigate","target":"燕岭湿地公园","mode":"walk"} | 好呀，去第1个《燕岭湿地公园》…`
- 已知限制（重要）：高德手表版 App 自身搜索从 11:32 起持续停在“正在加载,请稍后...”（清数据/重装/网络探活均正常，`dumpsys location` 显示高德已收 655 次位置更新；ping m5/www/restapi/aos.amap.com 均通），怀疑高德服务端/风控对频繁请求限流，本轮无法从客户端修复其云端搜索；PoiSearch 已保证**选项搜索与播报**不依赖高德搜索；用户选定后的实际导航仍要等高德 App 搜索恢复，若超时会给出上述友好提示。显式 `amapuri://route/plan` Intent 高德手表版未注册，无法绕过搜索直接起导航。

## 3. 说话被打断：重复录音线程 + 回声误触发修复
- 根因证据（watch logcat 11:38）：同一句用户话出现两条相隔 16ms 的 `command endpoint`（两路 `voice.end`）→ 服务端两次回复；第二条 `voice.reply` 到达时 `stopReplyPlayback()` 截断第一条 TTS。原因是 `startRecording()` 每次新建 AudioRecord + 新线程，却从不停止/作废旧线程；新回合重置 `stopRequested=false` 会让旧线程继续读麦克风；旧线程 finally 还会发 `voice.end`/改状态。
- 修复：
  - `recordGeneration` 单调代际：每次 `startRecording()` 递增并中断旧线程；旧线程循环条件 `while (!stopRequested && gen == recordGeneration)`；finally 中仅当代际仍有效才发 `voice.end`/更新状态，录音器各自 stop/release，AEC 按代际释放；`cancelForInterrupt()/release()` 也递增使旧线程静默退出。
  - 防回复结束后的残余回声/环境噪声触发新回合：播放结束信号后设 350ms 静音保护窗；VAD onset 需连续 3 帧（原 2 帧）且 Silero 判定为语音并 `rms >= max(420, min(600, noiseFloor*1.6))`（原 240 门槛会让 rms=246 的噪声反复触发空回合）。
  - 注意：真机日志中 AEC 不可用（`AEC available=false`），因此软件回声门控 + 严格 onset 是必需；已构建/安装生效，后续真人连续对话可再验证误触发频率。

## 4. 真机与构建
- 构建：`gradle --no-daemon ... :app:assembleDebug` → `BUILD SUCCESSFUL in 40s`；安装到 `192.168.3.4:40153` 成功。
- 真机验证日志见上；候选列表由 ProactiveSpeaker 用 GPT-SoVITS 语音播报已确认连接并收到回复文本（完整长句音频仍在播放时记录截断）。
- 收尾：HOME、高德 force-stop、`screen_off_timeout=15000`、`stay_on_while_plugged_in=0`、定位 test provider 已清理（`provider [mock]` 计数 0）。

## 5. PCSERVER 公网 SSH 部署补记（2027-01-01 12:10）
- 当前外网通过公网 FRP SSH 入口（39.108.93.52:10022 → PCSERVER:22）可访问 PCSERVER，无需等回校网。
- 对比哈希发现 PCSERVER 语音网关文件落后且 **x-asr 热词文件缺失**：`voice_agent.py` / `voice_actions.py` / `watch_persona.py` 仍是旧版，`models/x-asr-zh-en/hotwords.txt` 无“湿地公园”。这解释了 ASR 把“湿地”听成“实地”。
- 已在本地把 `sherpa_asr.py` 增加 `实地公园/失地公园/湿的公园 → 湿地公园` 纠错，`asr-hotwords-zh.txt` 增补“湿地公园/燕岭湿地公园/荔香湿地公园/银山湿地公园/导航附近”热词；单测 160 项通过。
- 已通过公网 scp 上传最新 `voice_agent.py`、`voice_actions.py`、`watch_persona.py`、`sherpa_asr.py`、`asr-hotwords-zh.txt`，并把热词写入 `models/x-asr-zh-en/hotwords.txt`；远端备份在 `tools/mock-gateway/bak-20270101-1210/`；上传后哈希与本地逐字节一致，远端 `py_compile` 通过，GPT-SoVITS worker `/health` 正常。
- 因当时手表仍有一条活跃的语音 WebSocket（用户在外使用电话模式/导航），未立刻重启网关；已启动空闲重启看守脚本 `E:/肥鱼不乐园/tools/voice-gateway-restart-when-idle.sh`，等 8766 无活动连接后自动 `schtasks /End` + `/Run WatchVoiceGateway` 并检查 `https://39.108.93.52:10021/health`。
