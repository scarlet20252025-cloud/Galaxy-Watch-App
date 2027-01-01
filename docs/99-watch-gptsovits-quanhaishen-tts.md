# 手表语音助手换泉海参音色：TTS 全部跑在 PCSERVER P106 上（2026-12-30）

## 1. 最终部署结构

```
手表 (wss://10.13.24.1:8766/ws/voice)
  → PCSERVER watch-gateway (server.py --tts-backend gptsovits
        --gptsovits-url http://127.0.0.1:18801)
      ├─ SenseVoice ASR（原有）
      ├─ VoiceAgent / 小腕人格（原有，云 LLM）
      └─ 本机 PCSERVER 上的 GPT-SoVITS HTTP worker（127.0.0.1:18801，P106-090 3GB）
           D:\GPT-SoVITS\venv\Scripts\python.exe tts_http_server.py
           权重 fix2ft_sfxclean-e2.ckpt + quanhaishen_sp_soup_e12e16.pth
```

- **本机（10.113.65.5）不参与 TTS**；所有语音处理都在 SSH 主机 PCSERVER 的 P106 上。
- 网关只把 TTS 后端从 `qwen` 换成 `gptsovits`（`voice_pipeline.py` + `server.py` 新增
  `--tts-backend gptsovits --gptsovits-url <url>` 与 `synth_gptsovits_pcm()`，失败自动回退
  sherpa xiao_ya）。ASR、云 LLM、手表端协议都不变。
- GPT-SoVITS worker 复用 `free_try.py` 当前默认配置：主力权重、C_mid 参数 (0.45/0.75/30)、
  中性参考 + 中性辅助参考、文本改写（AI→诶艾等）、输出 6dB 高频柔化、>40 字按标点切分；
  返回 16k PCM16 原始字节。
- PCSERVER 上新增计划任务 `WatchGPTSovitsTTS`（ONSTART，SYSTEM）→ `D:\GPT-SoVITS\run_tts_server.bat`，
  日志 `D:\GPT-SoVITS\tts.log`。`WatchVoiceGateway` 启动脚本
  `C:\Users\PCserver\watch-gateway\run-voice-server.cmd` 已改；旧脚本与 `voice_pipeline.py`/`server.py`
  均有 `.bak-20261229` 备份。
- PCSERVER 上的 GPT-SoVITS 环境：`D:\Python312` + `D:\GPT-SoVITS\venv`（复用本机 RVC 的
  torch 2.7.1+cu118 包到 `D:\GPT-SoVITS\rvc\site-packages`）+ `D:\GPT-SoVITS\src`（代码与
  pretrained_models）+ `D:\GPT-SoVITS\weights` + `D:\GPT-SoVITS\refs_clean`。
  `D:\GPT-SoVITS\_pkg\setup.log` 为安装记录；安装 tar 包已清理。

## 2. 验证（2026-12-30 00:18，Windows WS 客户端 → wss://10.13.24.1:8766/ws/voice）

- 输入 2.45s「今天天气怎么样？」（16k WAV）：
  - `voice timing standalone wall=00:18:23 asr=0.44s agent=0.01s first_text_s=0.01s`
  - `voice standalone reply sent ... tts=gptsovits pcm_bytes=103040 sentences=1 tts_s=1.99 first_pcm_s=1.99`
  - 回复文本：你在哪个城市呀？告诉我，我帮你查。
- PCSERVER `tts.log`：`TTS 你在哪个城市呀？告诉我，我帮你查。 -> 3.22s audio in 1.99s (103040 bytes)`；
  网关启动 `gptsovits TTS prewarmed in 1.40s`；GPU（P106）用 1551 MiB / 3072 MiB。
- 测试脚本：`E:\肥鱼不乐园\tools\watch_voice_e2e.py`（带 websockets 的 venv，如 `tts-train/venv-sherpa`）。

## 3. 网关侧固定回复缓存与预热（2026-12-30 00:29 补充）

- GPT-SoVITS HTTP worker 自身没有回复缓存，固定确认语（“好呀，调大啦。”等）每轮都会重新合成（约 1.5–2s）。
  在 `server.py` 增加 `Gateway.synth_tts_cached(text)`：对非 Qwen 后端按**精确文本**缓存 PCM（内存字典，上限 256 条）；
  `voice_standalone` 的逐句 TTS 走该缓存，`voice.done` 文本不变。
- GPT-SoVITS 的 sherpa 回退结果**不写入缓存**（避免 worker 临时异常把错误音色固定下来）；正常的 gptsovits PCM 才缓存。
- 启动时 `_prewarm_reply_cache()` 对 gptsovits 同样后台预热固定 33 条：日志
  `gptsovits reply cache prewarmed: 33 phrases in 57.51s`。缓存只在网关内存中，**重启网关 / 切换音色会自动清空**。
- 实测（00:31，`tools/watch_voice_e2e.py`，cmd_only16.wav「今天天气怎么样？」）：
  `transcript 0.20s → voice.reply 0.20s → done 0.20s`，`first_pcm 0.20s`，`pcm_bytes=103040`（命中缓存的
  “你在哪个城市呀？告诉我，我帮你查。”）。未缓存的自由回复仍走 GPT-SoVITS worker，00:28 实测
  `done 1.81s / first_pcm 1.81s / pcm_bytes=106880`（整句合成完再发，worker 无句内分块流式）。

## 4. 注意 / 回退

- 首次开机 TTS worker 加载约 40–60s（BERT/HuBERT 冷加载 + 预热）；网关先启动不影响，预热失败会在
  第一次语音请求时重试。
- 回退 qwen：把 `run-voice-server.cmd` 里 `--tts-backend gptsovits --gptsovits-url http://127.0.0.1:18801`
  改回 `--tts-backend qwen`，停掉 `watch-gateway\tools\mock-gateway\server.py` 与
  `coopanion_tts.py` 进程后 `Start-ScheduledTask WatchVoiceGateway`。
- 停用 GPT-SoVITS worker：`Stop-ScheduledTask WatchGPTSovitsTTS` + 结束 `tts_http_server.py` 进程。

## 5. 2026-12-30 01:20 延迟优化落地：worker 特征/PCM 缓存 + 预热只认 gptsovits 成功

### 5.1 当前部署文件（hash）

- PCSERVER `D:\GPT-SoVITS\scripts\tts_http_server.py`：**缓存版**，sha256 `1D2A5B2A…`。
  `stream=true` 请求返回 400（流式实验未上线）。仓库内同步保留了逻辑一致的源码副本
  `tools/gptsovits/tts_http_server.py`（仅 docstring 按实际状态更新，部署仍以 PCSERVER 文件为准）。
- 稳定原版备份 `tts_http_server.py.bak-orig-20261230`，sha256 `C6827E46…`（与
  `E:\肥鱼不乐园\gptsovits-opt\remote-tts_http_server.py` 相同）。旧实验/备份在
  `D:\GPT-SoVITS\scripts\_experiments_20261230\`。
- 网关 `tools/mock-gateway/server.py`：`synth_tts_cached(text, allow_fallback=True)`；启动预热
  直接 `synth_gptsovits_pcm("你好呀。")`；33 条固定短语预热用 `allow_fallback=False`，
  日志 `reply cache prewarmed: 33/33 phrases in …`，失败 `prewarm failed at phrase N/33` 并退出，
  **不再用 sherpa 结果冒充预热**。qwen 路径、`voice_pipeline.py`、模型/权重/参考音频/改写/采样参数/
  6dB shelf 全部未改。
- 已卸载之前误装的 `loguru`；worker 内 `CUDAGraph=0`（P106 上 `torch_static_cuda_graph`
  实测 decode 0.48s→6.8s，必须走普通推理）。

### 5.2 worker 优化内容（仅工程层，模型与采样参数不变）

1. 参考特征缓存：SSL+VQ `prompt semantic`、prompt 文本 phones/BERT、两路参考 spectrogram、
   v2Pro 的 `sv_emb` 只算一次（模型实际是 `v2Pro`，`sv_emb` 必传）。
2. 目标文本 phones/BERT 精确文本缓存（≤512 条）。
3. 精确文本 PCM LRU 缓存（128 条 / 32MB）；`use_cache:false` 仅测试用。
4. 关闭 tqdm 进度条写入 `tts.log`。

### 5.3 实测（PCSERVER 本机 HTTP，01:02–01:03 缓存版 vs 00:53 原版）

| 文本（未缓存） | 原版 | 缓存版 | 缓存命中 |
| --- | --- | --- | --- |
| 我是小腕呀， | 1.66s | 0.97s | 0.001s |
| 看不到自己的模型指纹呢。 | 1.37–1.48s | 1.20s | 0.001s |
| 肥鱼不乐园里有六个会话：…视频通话， | 3.13–3.21s | 2.50s | 0.001s |
| 好呀，能做的事情有这些：…发消息； | 3.49–3.58s | 2.48s | 0.001s |

- 端到端（`tools/watch_voice_e2e.py`，01:17–01:18）：
  - 固定槽位 `cmd_only16.wav`（网关缓存命中）：transcript 0.52s（ASR 冷启动 0.43s）→
    reply/done 0.53s，first_pcm 0.53s，TTS 0s。
  - 自由回复 `test_intro.wav`（2.88s，5 句、14.18s 音频，全部未命中）：transcript 0.19s →
    首句 reply 1.12s → first_pcm 2.03s（LLM 1.18s + 首句 TTS 0.91s）→ done 6.03s；
    `sentences=5 tts_s=4.91 first_pcm_s=0.91 pcm_bytes=453760`。
  - worker `tts.log` 单句 0.56–1.24s（原版同长度约 1.0–1.6s）。
- 预热：worker 缓存冷时 33/33 用 30.32s；worker 缓存热后网关再重启可秒级完成。
  worker 当前缓存 40 条 PCM / 2.9MB，显存 1649MiB，进程工作集 1.7–2.9GB（含页缓存，稳定无增长）。
- 音质证据：同一固定短语（旧 00:28 录音 vs 新 01:17 缓存版）16k mono，RMS 0.0356 vs 0.0346、
  峰值 0.248 vs 0.313、有声帧占比 0.66 vs 0.70（随机采样导致差异，无削波）；e2e 输出
  peak 0.31–0.35。模型、权重、参考、改写、shelf 未变。
- 流式实验（**未上线，已禁用**）：`decode_streaming` 在 P106 上 4.1s 音频总耗时 5.4s（RTF 1.3），
  比整段 2.5s 慢；且 `infer_panel_naive(streaming_mode=True)` 不包 `no_grad` 时 autograd 图导致
  显存/RAM 膨胀（PyTorch 报 9.77GiB 分配）→ WDDM 换页变慢、最终 worker OOM。修复后仍因总耗时
  不可接受而关闭（`ENABLE_STREAMING=False`）。

### 5.4 回退与注意

- 回退 worker 到原版：
  `Copy-Item D:\GPT-SoVITS\scripts\tts_http_server.py.bak-orig-20261230 D:\GPT-SoVITS\scripts\tts_http_server.py -Force`；
  `schtasks /End /TN WatchGPTSovitsTTS`，结束残留 `tts_http_server` 进程，
  `schtasks /Run /TN WatchGPTSovitsTTS`；等 `http://127.0.0.1:18801/health` 返回 `ok:true`；
  最后重启 `WatchVoiceGateway` 并等 `reply cache prewarmed: 33/33`。
- 回退网关：`git checkout -- tools/mock-gateway/server.py`，重启 `WatchVoiceGateway`。
- 警告：P106 为 3GB 卡，禁止同时跑第二个 GPU 推理进程；worker 内存异常增大时先查是否误开流式
  或 Accel/CUDA Graph。每次重启网关/worker 都要确认 worker `/health` 后再重启，避免 sherpa 回退。

## 6. 2026-12-30 02:20 音质与情绪改进（不动权重）

- **16k 重采样抗混叠**：worker 的 `resample_to_16k` 从 `np.interp` 线性插值换成
  `scipy.signal.resample_poly` 多相 FIR 低通（先低通再 32k→16k，去掉 8–16k 折叠混叠）。
- **自动语气参考**：`/tts` 未指定 `emotion`（或 `emotion:"auto"`）时，按回复文本自动选
  `REFS` 语气（question/excited/happy/gentle/neutral，规则见 worker `detect_emotion`）。
  网关不改，仍 POST 纯文本；worker 返回头 `X-Emotion` 记录所用语气，日志带 `emo=...`。
- **实测（本机 5 句×6 语气 raw 32k → 4 种 16k 后处理，DNSMOS 均值、越高越好）**：

| 后处理 | OVRL | SIG | BAK | P808 |
|---|---|---|---|---|
| 旧：shelf-6 + np.interp | 2.999 | 3.338 | 3.935 | 3.645 |
| 新：shelf-6 + resample_poly（已上线） | **3.019** | **3.356** | **3.947** | **3.661** |
| shelf-3 + resample_poly | 3.016 | 3.355 | 3.943 | 3.657 |
| 无 shelf + resample_poly | 1.770 | 2.706 | 1.912 | 2.357 |

  谱质心 1331→1341 Hz；无 shelf 会让高频噪声 DNSMOS 崩到 1.77 → **6dB 柔化必须保留**。
  自动语气在各句选中的参考：问句→question（F0std 36.0 vs neutral 29.8）、感叹/开心→excited
  （37.9）、温柔→gentle（32.3）、问候/感谢→excited/happy。
- **部署**：已上传 `D:\GPT-SoVITS\scripts\tts_http_server.py`（备份
  `tts_http_server.py.bak-before-quality-20261230`）并重启 `WatchGPTSovitsTTS` + `WatchVoiceGateway`
  （33/33 预热完成，health OK）。试听/对照包：`E:\作业\交付\泉海参手表语音-音质与情绪改进-20261230\`。
- **重新训练不影响当前模型**：权重是独立文件（`fix2ft_sfxclean-e2.ckpt` + `quanhaishen_sp_soup_e12e16.pth`），
  新训练写新文件不改它们；切权重后必须重启 worker + 网关以清 PCM/回复缓存（缓存只存当前权重产物）。

## 7. 2026-12-30 02:37 按用户听感回退自动语气

- 用户反馈：“旧语气好一点，音质我听不出什么区别。但是跟我在手表里听到的不一样”。
- 处理：worker 默认 emotion 改回 `neutral`（`emotion="auto"` 仅在请求显式给出时启用，规则保留）；
  保留抗混叠 `resample_poly`；重启 `WatchGPTSovitsTTS` + `WatchVoiceGateway`，33/33 预热完成。
- “手表里听到的不一样”的原因已定位：02:24 左右用户对表说话时正好赶上 worker 重启，
  网关日志 `gptsovits TTS failed ([WinError 10061] 目标计算机积极拒绝) → falling back to sherpa`，
  那一轮听到的是 sherpa xiao_ya 的回退音色，不是泉海参。02:37 复测日志确认
  `tts=gptsovits`，无回退。
- 回退提交：worker 默认中性（本文件提交 x）。显式 emotion 仍可用（后续做 A/B 时再评估）。

## 8. 2026-12-30 17:15 英文发音与 Happy Happy Happy 训练版上线

- **根因**：训练文本 `1-get-text.py` 用 zh 的 `clean_text`，中文前端直接删掉句里的英文词/字母
  （实测：“开心的时候说Happy Happy Happy” → “开心的时候说”；“然后ABCDEFG” → “然后”），
  模型训练时没见过英文音素；推理端 `get_phones_and_bert(all_zh)` 却按中英混合切分出英文音素。
- **修复**：新增 `E:\GPT-SoVITS-data\scripts\prep_en_text.py`（LangSegmenter 同款切分：zh 段中文音素+中文 BERT、
  en 段英文音素+零 BERT，与推理端一致），经 `prepare_en.sh` 生成 180 条混合特征；
  训练集 `quanhaishen_en.list`（原 clean-180，含 `qhs_sp_0004`/`qhs_sp_0005` 的 Happy Happy Happy 原声）。
- **训练**：GPT 从 fix2ft_sfxclean-e2 续训 4 轮（未换）；SoVITS 从 soup 初始化 3 轮 →
  `quanhaishen_en_e3_s540.pth`。另做 en2（202 条，36 条英文，追加 qhs_full_0012 等）候选：GPT 6 轮、SoVITS e1/e2（第 3 轮资源骤慢停）。
- **上线**：旧 GPT `fix2ft_sfxclean-e2.ckpt` + 新 SoVITS `quanhaishen_en_e3_s540.pth`；
  PCSERVER worker 默认与 weight.json 已更新并重启两个计划任务（33/33 预热）。
  备份 `tts_http_server.py.bak-before-en-20261230`。英文 ASR 对比（旧→新）：`happy happy happy` 均识别成功，
  `A B C D E F G` 旧被识别成英文句/新 `ABCDEFG`，中文控制句基本持平（1 句轻微退化）；DNSMOS OVRL 3.021→3.007。
- 交付包：`E:\作业\交付\泉海参GPT-SoVITS-英文与Happy训练版-20261230.zip`（含权重与旧→新试听）。

## 9. 2026-12-30 18:33 修复“手表里偶尔沙沙”：worker 增加 DNSMOS 质量选样

- 用户反馈：手表里泉海参声音偶尔沙沙，试听无问题（不是 sherpa 回退；日志 17:33 以后全是 tts=gptsovits）。
- 诊断：审计网关预热的 33 条固定回复音频，DNSMOS OVRL 范围 2.21–3.22（均值 2.89），
  最低如「能再说具体一点吗？」OVRL 2.21 / SIG 2.73——是 GPT-SoVITS 单次采样抽到噪声较大的 roll；
  网关又按文本缓存固定回复，坏 roll 会被一直复用。同一句重采 6 次 OVRL 2.67–2.96，单次波动确实存在。
- 修复：worker 的 `synth_pcm16k` 在未命中缓存时生成 **GPT_BEST_OF=2** 个候选，用 DNSMOS P.835
  （`D:\GPT-SoVITS\dnsmos\sig_bak_ovr.onnx`，onnxruntime CPU）算 OVRL 取较干净的一版
  （OVRL≥3.35 提前停止）；`/health` 增加 `best_of`/`dnsmos` 字段；缓存仍按文本存最终选中的 PCM。
- 结果：重启 worker 后重置 gateway 缓存并重预热 33/33（81s，best-of-2 使其变慢）：
  33 条 OVRL 均值 2.887→2.970，最低 2.21→2.62；「能再说具体一点吗？」2.21→2.68。
  未命中缓存的自由回复单句合成多花约 1 次采样（约 +0.7–1.5s）；固定短语命中缓存无影响。
- 备份：worker 旧版 `tts_http_server.py.bak-before-bestof-20261230`（见 PCSERVER scripts 目录）

## 10. 2026-12-31 01:39 新素材（25664292732 / 31404786599）入训 + blend30 上线

- 用户新增两份视频素材：`E:\Downloads\25664292732-1-192.mp4`（1:08）与 `E:\Downloads\31404786599-1-192.mp4`（2:04）。
  经提取双声道 44.1k→bs368→anvuew dereverb→85/15 blend→VAD→Whisper→DNSMOS/sv：第一份 8 条/27.7s（采用 4 条），第二份 14 条/96.2s（采用 6 条）。
- 训练集 `quanhaishen_en4.list` = 214 条（clean-180 + 英文补充 24 + 新素材 10）；混合语言特征（prep_en_text）。
  GPT 从 fix2ft_sfxclean-e2 续训 4 轮（评测不采用）；SoVITS 从 soup 初始化、lr 2e-5、3 轮 → `quanhaishen_en4_e1/e2/e3_s214/428/642.pth`。
- 评测（7 句，sv/OVRL）：soup 0.781/3.089；en_e3（上一版）0.765/3.063；en4_e3 0.781/2.800；
  权重插值 blend30（0.3 soup + 0.7 en4_e3）0.786/3.019（本轮上线）；blendE2_70（soup+en4_e2）sv 0.804/OVRL 2.899（备选）。
- 上线 `quanhaishen_en4blend30.pth`（worker 默认 + weight.json 更新，重启两个计划任务，best-of-2 质量选样生效，33/33 预热 83.9s）。
  交付 `E:\作业\交付\泉海参GPT-SoVITS-新素材与相似度版-20261231.zip`。
- 后台继续把 en4 SoVITS 从 e3 续训到 e6（`s2_en4_train2.log`），下轮评 e4–e6。

## 11. 2026-12-31 02:01 en4 续训 e4–e6 评测，e6 上线

- 从 en4_e3 继续（lr 2e-5）到 e6：`quanhaishen_en4_e4_s856.pth`、`e5_s1070`、`e6_s1284`。
- 7 句评测（sv / OVRL / SIG / P808）：soup 0.7845 / 3.023 / 3.376 / 3.753；blend30（上一版上线）0.7858 / 2.920 / 3.318 / 3.619；
  en4_e4 0.7944 / 2.863；en4_e5 0.7903 / 2.921；**en4_e6 0.7910 / 3.050 / 3.376 / 3.721** → e6 相似度高于 soup 与 blend30，质量与 soup 持平。
- 上线 `quanhaishen_en4_e6_s1284.pth`：worker 默认 + weight.json 更新，重启两个计划任务，best-of-2 质量选样生效，
  33/33 预热 80.2s。交付 `E:\作业\交付\泉海参GPT-SoVITS-e6续训版-20261231.zip`。

## 12. 2026-12-31 02:24 en4 续训 e7/e8，3-roll 评测后 e8 上线

- 续训：`quanhaishen_en4_e7_s1498.pth`、`en4_e8_s1712.pth`。
- 3-roll（7 句×3=21）sv / OVRL / SIG / P808：soup 0.7901 / 3.009 / 3.326 / 3.635；en4_e6 0.7750 / 2.973 / 3.298 / 3.717；
  en4_e8 0.7858 / 2.970 / 3.309 / 3.707。单 roll 噪声约 ±0.02，e6 此前单测偏高。
- 上线 `quanhaishen_en4_e8_s1712.pth`：worker 默认 + weight.json 更新，重启两个计划任务（health best_of=2 dnsmos=true），
  33/33 预热 79.9s。交付 `E:\作业\交付\泉海参GPT-SoVITS-e8续训版-20261231.zip`。

## 13. 2026-12-31 02:52 音效回归修复：清洗集 cl187_e1 上线

- 用户反馈 happy happy happy 后又有“吃东西音效”、三句完全不像原音、新旧版无区别。
- 定位：en4 额外英文片段中 `qhs_sp_0109/0250/0348` 三条带吃东西音效（sfx 模板命中 0.86–0.93），它们进了 en2–en4 训练集与 e6/e8 权重。
- 清洗集 `quanhaishen_cl187.list` = clean-180（0 命中）+ 新素材中干净/文本可靠的 7 条（0 命中），共 187 条，不含 24 条额外片段
  （英文由 clean-180 中 12 条英文台词 + 混合语言音素覆盖）。
- 训练：soup 初始化、lr 2e-5、4 轮 → `quanhaishen_cl187_e1..e4_s187..748.pth`。
  单 roll 7 句：cl187_e1 sv 0.7814 / OVRL 3.071（最高）/ sfx 0；soup 0.7786/3.010；en4_e8 0.8048/3.008。
- 上线 `quanhaishen_cl187_e1_s187.pth`（worker 默认 + weight.json，重启两任务，33/33 预热 82.7s）。交付
  `E:\作业\交付\泉海参GPT-SoVITS-去音效清洗版-20261231.zip`。单 roll 噪声 ±0.02–0.03，客观指标已进入平台。

## 14. 2026-12-31 03:21 cl208（clean-180 + 21 条无音效英文补充 + 7 新素材）训练，cl208_e3 上线

- cl187（180+7，无英文补充）单 roll sv 掉到 0.7689；本轮 cl208 = clean-180 + 21 条已确认无音效的英文补充（原 24 条去掉
  qhs_sp_0109/0250/0348）+ 7 条新素材干净片段 = 208 条（34 条混合英文），0.35 低阈值音效复扫 0 命中。
- SoVITS：soup 初始化、lr 2e-5、4 轮：cl208_e1..e4（s208/416/624/832）。
  7 句单 roll：soup 0.7924/2.979；en4_e8 0.7845/3.061；cl187_e1 0.7689/3.021；cl208_e1 0.7836/2.996；e2 0.7787/3.016；
  **cl208_e3 0.7866/3.045（上线）**；e4 0.7763/3.007。全部 sfx=0。
- 上线 `quanhaishen_cl208_e3_s624.pth`：worker 默认 + weight.json 更新，重启两任务，33/33 预热 81.1s。
  交付 `E:\作业\交付\泉海参GPT-SoVITS-cl208-e3版-20261231.zip`。

## 15. 2026-12-31 03:30 英文单字母台词换 Happy 原句参考

- 用户反馈“happy happy happy 三句跟原音完全不一样”：训练语料里没有任何 A B C D E F G 朗读素材（搜索全部转写/清单 0 条），happy 只在 qhs_sp_0004/0005 自然出现 2 次。
- 参考对照（4 参考 × 4 句 × 2 rolls，cl208_e3）：含单字母的 t3/t4 用 qhs_sp_0004 当参考：sv .7879→.8056 / .7772→.8315；
  OVRL 2.870→3.101 / 2.945→3.029；happy 句四种参考无差别。
- worker `tts_http_server.py`：新增 REFS["english"]=qhs_sp_0004.wav（refs_clean/english_happy.wav）+ `_pick_emotion`：中性 emotion 且文本里
  有 ≥2 个独立拉丁单字母时路由 english；`POST /tts "A B C D E F G"` → X-Emotion: english，85120 bytes。重启后 33/33 预热 76.67s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-英文单字母参考路由-20261231.zip`。

## 16. 2026-12-31 03:38 best-of-2 选样加入说话人相似度（ERes2NetV2）

- worker `_speaker_sim_init()`：加载 `GPT_SoVITS/pretrained_models/sv/pretrained_eres2netv2w24s4ep4.ckpt` + ERes2NetV2，
  对 `refs_clean` 所有参考求质心；`_speaker_sim(pcm)` 计算 16k PCM 的余弦。
- `synth_pcm16k` 的 best-of-2 score 从纯 DNSMOS 改为 `sv + 0.15*OVRL`，提前停条件加 sv>=0.80；日志/响应头加 X-Sv/X-Pick/X-Quality。
  实测 “今天也辛苦啦…” → sv=0.8808 pick=0 q=2.842 rolls=2；e2e 网关 reply 0.44s cached，PCM 110720；33/33 预热恢复。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-相似度选样上线-20261231.zip`。

## 17. 2026-12-31 03:50 GPT 在 cl208 上微调 8 轮：3-roll 复验否决

- 从 fix2ft_sfxclean-e2 在 cl208 上微调 8 轮：cl208_gpt-e2/e4/e6/e8；SoVITS 固定 cl208_e3。
- 单 roll 初筛 e4 看似 sv .7720→.7863、OVRL 2.949→3.041；3-roll 复验（21 wav/组）：
  gpt_old .7836/2.972 vs e4 .7821/2.930 → 不通过，不替换。happy 句 e4 有改善（t1 .7133→.7443、OVRL 2.759→2.943），
  但 ABC/中文句变差（t4 .8284→.8004、c2 .7966→.7684），净负。
- 另测 happy 标点/大小写变体（Happy！×3、逗号等）sv .753~.770 无显著差异，不改写。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-GPT-cl208复验-20261231.zip`；线上仍 old GPT + cl208_e3。

## 18. 2026-12-31 04:05 33 条固定回复离线 best-of-4 预载缓存

- `E:\GPT-SoVITS-data\scripts\prewarm_best.py`：从 gateway 33 条固定回复各生成 4 roll（旧 GPT + cl208_e3、中性参考、C_mid、6dB 柔化），
  按 `sv + 0.15*OVRL` 选优 → `D:\GPT-SoVITS\prewarm_best\{manifest.json,00..32.pcm}`。
- 33 条均值：单 roll sv .7793/OVRL 2.914；在线 best-of-2 .7863/2.957；best-of-4 .7971/2.973。
- worker 新增 `_load_best_pcm_cache()` 启动预载（pcm_cache_entries=34）；网关预热 76.67s → 0.37s（33/33），e2e 正常。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-33条固定回复最优选样-20261231.zip`。

## 19. 2026-12-31 04:25 33 条固定回复逐句挑参考语气（coquettish/happy/question）

- `prewarm_refsearch.py`：每条固定回复试 3 种语气参考（各 2 roll）+ 原中性 4 roll，按 sv+0.15*OVRL 全局选优；
  结果 mean sv .7971→.8165、OVRL 2.974 持平；分布 coquettish 17 / neutral 8 / happy 5 / question 3。
- worker 增加 `_REF_OVERRIDE`（从 manifest 的 emotion 读入）：默认 neutral 请求命中覆盖 → 预载缓存 cache=hit；
  实测 “你在哪个城市呀？…” → emo=happy，115840 bytes；预热 33/33 in 0.51s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-33条固定回复参考优选-20261231.zip`。

## 20. 2026-12-31 04:37 33 条固定回复弱句质量强化（sv+0.25*OVRL 重选）

- 对 12 条 sv<0.79 或 OVRL<2.90 的弱句追加 5 参考×3 roll（165 个新候选），按 sv+0.25*OVRL 重选；
  mean sv .8165→.8136（噪声内），OVRL 2.974→3.027；最差 OVRL 2.668→2.885。
- 重启 worker/网关：33/33 预热 0.36s；交付 `E:\作业\交付\泉海参GPT-SoVITS-33条固定回复质量强化-20261231.zip`。

## 21. 2026-12-31 04:59 固定回复缓存 33 → 80 条

- voice_actions.py 中 47 条静态“好呀…”回复（上一首/暂停/置顶/取消提醒/手电筒…）加入 prewarm：3 参考×2 roll，
  sv+0.15*OVRL 选优；80 条合计 mean sv .8151 / OVRL 3.028。
- gateway server.py 预热清单 33→80（备份 server.py.bak-before-80）；worker manifest 80 条，pcm_cache_entries=81；
  预热 80/80 in 0.46s；POST “好呀，上一首。” → cache=hit emo=coquettish 49280 bytes。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-固定回复扩至80条-20261231.zip`。

## 22. 2026-12-31 05:23 soup 无增益 + 日志高频句片段预热（80→94）

- SoVITS cl208 e1–e4 soup 对比 e3（3 roll×7 句）：sv .7882 vs .7857、OVRL 2.992 vs 2.995 → 噪声内，不换。
- 解析 voice.log 历史回复：自由回复按标点切句 TTS → 高频句子级片段“你在哪个城市呀？”(27)、“告诉我，我帮你查。”(26)、
  “要对它说什么？”(4) 等 14 条未预热；3 参考×2 roll 选优加入 manifest（80→94）；gateway 预热清单同步 94 条。
- 验证：worker pcm_cache_entries=95；POST “你在哪个城市呀？” cache=hit emo=coquettish；预热 94/94 in 0.96s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-高频片段补充预热-20261231.zip`。

## 23. 2026-12-31 05:37 自由回复 best-of-3（第 3 候选换采样参数）

- 对照（33 条固定回复候选）：2 个 C_mid 候选 sv .8093/OVRL 2.959；加 1 个 alt 参数候选（temp .45/top_p .80/top_k 25）
  → sv .8170/OVRL 2.980；coquettish 第二候选 sv .8447/OVRL 2.904（升 sv 但降 OVRL 且语气风险）→ 未用。
- worker `BEST_OF` 默认 2→3，第 3 候选换 top_p .80/top_k 25；/health best_of=3；实测自由句 rolls=3 pick=0 sv=.8487 q=2.937，
  4.66s 音频耗时 7.43s；预热 94/94 in 0.68s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-自由回复三候选-20261231.zip`。

## 24. 2026-12-31 05:42 真实 16 条自由回复对照：coquettish 第 4 候选不采用

- 从 voice.log 随机抽 16 条真实自由回复句，对比 A（现线上 3 中性候选）vs B（+coquettish 第 4 候选）：
  A sv .8033/OVRL 3.064/SIG 3.385/P808 3.885；B sv .8111/OVRL 3.049/SIG 3.383/P808 3.834。
  → sv 仅 +.0078、OVRL/P808 下降，不采用。
- 端到端复测：reply 固定回复缓存命中，FIRST_PCM_S 0.36，PCM 115840。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-真实自由句对照-20261231.zip`。

## 25. 2026-12-31 05:48 94 条预载回复：4 条高噪声条目换质量优先候选

- 94 条中 OVRL<2.88 的 10 条在完整候选池里重挑（sv>=0.78 下 max sv+0.3*OVRL）；54/78/85/89 四条可换：
  89 号 OVRL 2.856→3.179、78 号 2.603→2.858、85 号 2.671→2.882、54 号 2.859→2.946。
- 94 条均值 sv .8128→.8110、OVRL 3.018→3.027；worker/gateway 重启验证 cache=hit，94/94 预热 1.19s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-预载回复降噪微调-20261231.zip`。

## 26. 2026-12-31 06:01 预载固定回复 94 → 117（voice_agent 静态确认/提示/闲聊）

- 新增 23 条 voice_agent 静态回复（确认句、未听清、闹钟/时间问句、早安/晚安/陪伴等），3 参考×2 roll 选优；
  117 条合计 mean sv .8126 / OVRL 3.024；gateway 预热清单同步 117。
- 验证：worker pcm_cache_entries=118；POST 确认句 → cache=hit emo=coquettish 165760 bytes；预热 117/117 in 0.70s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-静态回复扩至117条-20261231.zip`。

## 27. 2026-12-31 06:08 117 条预载回复弱句参数调优（16 弱句 ×4 组参数）

- 对 sv<.78 或 OVRL<2.87 的 16 条试 4 组采样参数并与现有候选比（sv+0.15*OVRL）；8 条换优（98: .835/2.620→.820/3.061；
  88: .832/2.812→.812/3.068；86: .774/2.904→.803/2.960 等）。
- 117 条均值 sv .8126→.8133、OVRL 3.024→3.028；重启验证 pcm_cache_entries=118、预热 117/117 0.64s。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-弱句参数调优-20261231.zip`。

## 28. 2026-12-31 06:11 当前最佳汇总交付

- 当前线上：GPT fix2ft_sfxclean-e2 + SoVITS cl208_e3；best-of-3；参考覆盖 117 条；英文单字母→english 参考。
- 自由回复 10 条真实历史句（3 候选选优）：sv .7907 / OVRL 3.127；固定回复 117 条：sv .8133 / OVRL 3.028。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-当前最佳-20261231\` + `.zip`（试听 mp3×2、权重、指标、manifest、01）。

## 29. 2026-12-31 06:22 预载固定回复 117 → 127（再挖 10 条高频日志句）

- 重拉 voice.log，对仍重复 ≥2 次且未缓存的 10 条句子（“我是小腕呀，陪你聊天，也帮你操作手表。”“好呀，语音助手音量调大啦。”
  “好呀，打开《接管会话并规避敏感信息》啦。”等）做 3 参考×2 roll 选优加入预载；127 条合计 mean sv .8146 / OVRL 3.029。
- 验证 worker pcm_cache_entries=128，预热 127/127 in 0.69s；交付 `E:\作业\交付\泉海参GPT-SoVITS-预载扩至127条-20261231.zip`。

## 30. 2026-12-31 06:35 cl208 低学习率续训 e5/e6：未超过 e3

- 从 cl208 e4 检查点用 lr 1e-5 续训 2 轮（quanhaishen_cl208_lr_e5_s1040 / e6_s1248）；
  3-roll×7 句：cl208_e3 sv .7924/OVRL 3.013/SIG 3.331/P808 3.800；lr_e5 .7767/2.947/3.307/3.727；
  lr_e6 .7823/3.026/3.333/3.668 → 未通过，不换线上。
- 交付 `E:\作业\交付\泉海参GPT-SoVITS-低学习率续训否决-20261231.zip`。

## 31. 2027-01-01 01:48 TTS 延迟突然升高排查与修复（公网 SSH 10022）

- 现象：PCSERVER 语音合成（自由回复）时延偏高。经公网 Hub（wss://39.108.93.52:10021）实测：
  固定回复缓存 first_pcm 0.69s；自由回复（“讲个笑话”）transcript .47s / reply 1.19s / **first_pcm 9.56s** / done 14.38s。
- 根因（与近期改动相关）：
  1) 12-31 05:37 把自由回复候选数 BEST_OF 从 2 改成 3（P106 每候选约 2.5s → +2.5s）；
  2) 每个候选在 4 核 Xeon 上额外算 ERes2NetV2 说话人相似度 + DNSMOS；
  3) `_speaker_sim_init()` 与 DNSMOS 会话是首次非缓存自由回复才懒加载（127 条预载全走缓存不会触发）→ 重启后首条自由回复额外多等。
- 修复（worker `tts_http_server.py`，本地已提交）：
  - `BEST_OF` 默认 3→2；第 2 个候选改用 alt 采样参数（top_p .80 / top_k 25），保留多样性；
  - main() 启动预热里新增 `_speaker_sim_init()` 与一次 `_dnsmos_ovrl(...)`，启动日志出现 `free-reply scorer warmup done`；
  - 重启 WatchGPTSovitsTTS + WatchVoiceGateway，/health `best_of=2`，预载 127/127 in 1.73s。
- 修复后实测（worker 直测）：同句“诶，那我说一个：为什么香蕉从来不去看医生？” 5.34s（原首句 TTS≈8.4s，−3s）；
  “因为它怕被剥皮呀～” 3.06s；“今天也辛苦啦，先休息一小会儿吧。” 4.23s。
- 顺带发现：VoiceAgent 的 LLM 渠道返回 **HTTP 429**（token-plan 1-month quota exhausted，额度 01-21 16:00 UTC 重置），
  此时自由回复会落回静态兜底“语音助手暂时出错了，请稍后再试。”（该句已缓存 0.56s）——与 TTS 延迟无关，需换 Key/渠道才能恢复自由对话。
- 公网 SSH：`ssh -p 10022 -i ~/.ssh/id_ed25519_target -o IdentitiesOnly=yes pcserver@39.108.93.52`（本机校园网断开时用）。

## 32. 2027-01-01 10:27 VOICE_AGENT_API_KEY 更新 + 自由回复恢复

- 用户提供新 key；已在 PCSERVER `C:\Users\PCserver\watch-gateway\.env` 更新 `VOICE_AGENT_API_KEY`（旧文件备份 `.env.bak-before-newkey`，密钥不入库/不入日志）。
- 重启 `WatchVoiceGateway` 后经 Hub 端到端验证：
  - 自由回复“给我讲个笑话吧…”→ 正常回答（哈哈，那我讲一个：有个程序员去买菜…）；transcript .37s、agent .95s、
    first_pcm 6.28s、4 句共 499200 bytes（此时 best_of=2 + 6dB 柔化，未再触发 429）。
  - 固定回复“今天天气怎么样？”→ 拆成两句命中预载片段缓存，first_pcm 0.26s、129920 bytes。
- 剩余可提速选项：自由回复 BEST_OF 1（每句少一半候选，但失去相似度/DNSMOS 选优）；当前默认 2。

## 33. 2027-01-01 11:20 保留相似度选样下的延迟优化：SV+DNSMOS 并行评分 + 早停（score≥1.26）

- PCSERVER 实测 CPU 打分开销：SV 嵌入 0.45s(2s音频)/0.66s(4s音频)，DNSMOS 0.49s(2s音频) → 单候选约 1s 评分。
- worker `synth_pcm16k` 改动（备份 `tts_http_server.py.bak-before-parallel-scoring`）：
  1) 每个候选的 `_dnsmos_ovrl` 与 `_speaker_sim` 丢进 ThreadPoolExecutor(2) 并行（~0.45+0.49→约0.6s）；
  2) 早停：候选 0 的 `score = sv + 0.15*OVRL >= 1.26` 就直接采用、不再生成候选 1
     （真实 16 句 worker 口径对照：停 12/16，sv .8184→.8206、OVRL 3.051→3.028）；
     日志新增 `tries=`；X-Stop 阈值可用环境变量 `GPT_EARLY_STOP_SCORE` 调。
- 实测（5 条全新未缓存句）：耗时 3.50 / 1.28 / 1.51 / 2.50 / 1.67s（平均 2.09s；均值音频 2.42s）；3/5 句 tries=1。
  对比之前（修复后 B2 均值 3.62s/句，音频 2.74s）RTF 1.32→0.86；端到端经 Hub 自由回复 first_pcm：
  9.56s（3候选）→ 6.28s（2候选）→ **3.92s**；done 29.31s→10.48s。
- 保留：SV 相似度仍参与选样（并用于早停决策）；BEST_OF=2（第 2 候选 alt 参数）。

## 34. 2027-01-01 15:36 SV 评分移到 GPU + 在线选样只用 SV（省掉 DNSMOS CPU） + SV≥0.81 早停

- 背景：实测 PCSERVER 上 SV CPU 0.35~0.63s/次、DNSMOS CPU 0.49s/次；GPU 上 SV 4s 音频 0.11s（warmup 后）。
- 改动（备份 `tts_http_server.py.bak-before-gpusv`）：
  1) `_speaker_sim_init` 把 ERes2NetV2 放到 CUDA（不可用回退 CPU）；emb 在 GPU 前向、回 CPU 归一化；
  2) 在线选样只用 SV（`ONLINE_DNSMOS=0` 默认，GPT_ONLINE_DNSMOS=1 可恢复 sv+0.15*OVRL 的旧逻辑）；
  3) 早停条件改为 `sv >= 0.81`（GPT_EARLY_STOP_SV）：真实 16 句 worker 口径：停 11/16，sv .8206 / OVRL 3.028
     与之前 sv+0.15q 选样等效（.8206/3.028）。
- 实测（5 条全新未缓存句，长度 1.6~3.1s 音频）：0.96 / 1.09 / 1.10 / 1.12 / 1.40s（均 1.16s，均音频 2.54s，RTF≈0.46）；
  4/5 句 tries=1（早停）；启动 warmup 28.15→18.50s。
- 端到端经 Hub 自由回复：first_pcm 3.92→**3.67s**（网关 tts first_pcm_s=2.41）；固定回复缓存仍 ~0.3s。
- 历史记录澄清：Qwen3-TTS 0.6B（coopanion）AMD 核显 RTF≈2.0/首包 6s（docs/22）；P106 上 Qwen 首块 1.0–1.3s（docs/98）；
  0.1–0.3s 的是固定回复缓存或 sherpa xiao_ya（不同音色）。
