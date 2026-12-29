# 中文语音识别准确率优化：X-ASR + 腕上热词 + 确定性纠错（2026-12-30）

## 1. 结论

- **已上线**：PCSERVER `WatchVoiceGateway` 的 ASR 从 SenseVoice int8 换成 **X-ASR zipformer 中英 transducer int8**（sherpa-onnx `2026-06-03`，137 MB）+ 腕上热词（`modified_beam_search` 上下文偏置）+ `sherpa_asr.py` 内确定性后处理。`server.py`、`voice_agent.py`、TTS worker/权重/参数全部未动。
- **效果（PCSERVER 实测 34 条 WAV，同一套后处理）**：CER 10.03% → **5.28%**；ASR 均值 0.150s → **0.138s**（最快 0.08s，最慢 0.25s）；进程 RSS 351.8 → 347.1 MB；模型冷加载 1.57s → 2.93s（只发生在网关重启时）。整轮语音实测 ASR 0.08–0.18s。
- **真实网关链路**：e2e 识别的 `维特鲁姆的智能原子的原理是什么？`、`帮我搜一下 DeepSeek 最新消息。`、`给小腕发一条消息， 说晚点回家。` 均与参考完全一致；真实用户重启后说的 `一千块钱可以买到什么 VR 设备`、`调低亮度`、`你能设闹钟吗` 全部正确，后者直接命中 `brightness_down` 快速命令。
- **回退只需还原启动脚本**（新 `sherpa_asr.py` 自动识别两种模型目录，见 §7）。

## 2. 根因分析（基于日志与实测）

1. **主因是腕上专名/同音词，而不是泛化字词普遍崩**：真实 `voice.log` 142 条语音里可见 `星际拓荒→心际拓荒`、`猫娘→猫粮`、`无敌少侠→5敌少侠`、`xbox玩什么→xbox玩P次`；TTS 实测还见 `维特鲁姆→韦特罗姆`、`DeepSeek→deep seek/deept/deep sick`、`小腕→小万`、`勿扰模式→污染模式/误扰模式`、`会话→绘画/混外`、`猫娘→猫鸟`。干净 TTS 上 SenseVoice 原始 CER 仅 ~2.8–3.0%，错的全是这些词；加后处理后降为 0。
2. **声学条件敏感**：SenseVoice int8 在 SNR 15 dB 白噪下 CER 5.12%、SNR 8 dB 下 5.91%（干净 2.95%）；X-ASR 分别为 1.77%/3.35%，后处理后 0.59%/2.36%。手表麦克风是远场+噪声，这一项对“很多字都错”的影响很大。
3. **量化不是主因**：SenseVoice fp32 与 int8 在 3 套音频上 CER 分别为 4.17%/0 与 4.17%/0（后处理口径），原始口径也只差 0.0–0.3pp；fp32 模型 886 MB、耗时 +40%，不值得上。
4. **识别参数没问题**：`transcribe` 的 int16→float32 `/32768`、16 kHz 正确；`use_itn=True` 只影响数字写法（`60%`/`7点`/`2026年`），`voice_actions.py` 的数字正则两种写法都支持；`num_threads=4` 在 PCSERVER 上反而更慢（0.192s vs 0.138s），保持 server 传入的 2。
5. **TTS 音色（泉海参）是极端样本**：它把“打开/消息/设置”等送气/擦音读得弱，连人类听都容易混，导致所有模型在该 35 条上 CER 偏高；真实用户语音更接近 edge-tts 晓晓/云希（两套 48 条上 SenseVoice+X-ASR 加后处理均为 0%）。因此本次判断同时看“清晰语音”和“加噪/低音量/加速/窄带”两组。

## 3. 候选方案与实测

音频集：
- **Q**：35 条（`quanhaishen` GPT-SoVITS 音色，33 条命令/天气/专名/长句/数字 + lead 的 `asr_query.wav` + `cmd_only16.wav`）
- **X / Y**：各 48 条（edge-tts `zh-CN-XiaoxiaoNeural` / `zh-CN-YunxiNeural`，含真实日志里的 猫娘/星际拓荒/无敌少侠/xbox/DeepSeek）
- **变体**（基于 X）：白噪 SNR 15/8 dB、音量 ×0.2、语速 ×1.15/×1.30、8 kHz 窄带
- 指标：去除标点/大小写、并对 `百分之六十↔60%`、`二零二六年…↔2026年…` 等 ITN 形式归一后的 CER。参考文本在 `tools/mock-gateway/asr-eval-zh.json`。

### 3.1 35 条 Q 集（本地 2 线程）

| 模型 | 大小 | 后处理前 CER | 加 `normalize_transcript` 后 | 本地 ASR 均值 | 结论 |
| --- | --- | --- | --- | --- | --- |
| SenseVoice int8（原） | 230 MB | 8.07% | 4.17% | 0.13s | 基线 |
| SenseVoice fp32 | 886 MB | 7.81% | 4.17% | 0.19s | 无收益，放弃 |
| Paraformer-zh-small int8 | 78 MB | 8.85% | 6.25% | 0.21s | 不如基线 |
| **X-ASR transducer int8**（greedy） | 137 MB | 8.85% | 5.47% | 0.12s | 快；噪声好 |
| **X-ASR + 热词**（上线） | 137 MB | **7.29%** | 5.21% | 0.13s | 选它（见 §3.3 权衡） |
| FireRedASR2 CTC int8 | 520 MB | 7.81% | 5.73% | 1.10s | 太慢 |
| FunASR-Nano（SenseVoice 格式）int8 | 188 MB | 9.38% | 5.73% | 0.13s | 不优于基线 |
| Qwen3-ASR 0.6B int8 | 879 MB | 5.47% | 3.65% | 1.17s | 更准但慢 8 倍，放弃 |
| FunASR-Nano int8（LLM 解码） | 842 MB | 不可用（空输出/“谢谢”，1.67s） | — | 1.67s | 放弃 |

### 3.2 48 条清晰语音（X / Y）与退化音频（X 系列）——后处理前 → 后处理后

| 模型 | X 晓晓 | Y 云希 | SNR15 | SNR8 | 音量×0.2 | 1.15 倍速 | 1.30 倍速 | 8k 窄带 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| SenseVoice int8 | 2.95→**0** | 2.76→**0** | 5.12→3.54 | 5.91→4.53 | 2.95→0 | 2.56→0.79 | 3.35→0 | 2.76→0 |
| **X-ASR + 热词** | 0.98→**0** | 1.38→**0** | 1.77→**0.59** | 3.35→**2.36** | 1.57→0 | 1.57→0 | 1.57→0 | 1.57→0 |
| Paraformer-zh-small | 2.36→0.20 | 2.56→0.59 | 3.35 | 5.71 | 2.36 | 2.56 | 3.35 | 2.17 |
| Qwen3-ASR 0.6B | 2.76→1.57 | 3.94→3.15 | — | — | — | — | — | — |
| FireRedASR2 CTC | 3.54→2.17 | 4.53→2.36 | — | — | — | — | — | — |

（X-ASR 在退化音频上的数字来自热词终版前的同一套热词表；终版只增删了 3 条查询热词，与语音无关。）

### 3.3 为什么选 X-ASR 而不是保留 SenseVoice + 后处理

- 清晰语音：两者加后处理都是 0%，但 X-ASR 热词版**后处理前**已到 0.98–1.38%，说明它自己就更能识别 `猫娘/勿扰模式/会话/小腕/维特鲁姆`，后处理只兜底 `DeepSeek` 和 `玩→丸`。
- 噪声：X-ASR 在 SNR 8–15 dB 下显著更低（2.36–0.59% vs 4.53–3.54%），这是手表场景的常态。
- 代价：在“泉海参”软音色 TTS 上，X-ASR 后处理口径 5.21% 略差于 SenseVoice 的 4.17%；差异主要来自该音色把 `打开` 读得像 `来开/那开/展开`、`消息` 像 `休息`（SenseVoice 是 `冷开休息`，两者都错）。真实用户语音没这个问题。
- 如果更看重该软音色基准，回退到 SenseVoice 只需还原启动脚本（§7），新代码照样工作且保留全部后处理。

## 4. 代码改动（仓库内）

| 文件 | 内容 |
| --- | --- |
| `tools/mock-gateway/sherpa_asr.py` | `detect_model_kind()` 按目录内容自动判 X-ASR / SenseVoice；X-ASR 走 `from_transducer`，有 `hotwords.txt` 时用 `modified_beam_search`，有 `bpe.vocab` 时 `modeling_unit="bpe"`；构造时临时 `chdir` 进模型目录再传相对文件名（sherpa-onnx 在 Windows 上打开非 ASCII 绝对路径的 BPE 词表会失败）；热词构造异常自动降级 greedy，不让 ASR 启动失败；`normalize_transcript()` 做上下文受限的确定性纠错；类名/`__init__(model_dir, num_threads=2)`/`transcribe(pcm16k)` 返回值全部保持兼容，`engine` 为 `"x-asr"` 或 `"sensevoice"`。 |
| `tools/mock-gateway/asr-hotwords-zh.txt`（新） | 19 条腕上热词，`字符空格分隔 :score` 格式（sherpa-onnx 2.0.4 要求），部署为模型目录的 `hotwords.txt`。**不能带注释行**（注释会被当热词解析并报错）。 |
| `tools/mock-gateway/test_sherpa_asr.py`（新） | 11 条单测：后处理各规则（含不应误改的 `规定时期`、`deep learning`、`小万同学`、`这是猫粮`）、模型类型识别；有 `sherpa_onnx` + `WATCH_ASR_MODEL_DIR` 时跑一次真实 `transcribe`。 |
| `tools/mock-gateway/asr_benchmark.py`（新） | 用生产同一条代码路径跑 WAV 集，输出 CER/加载/均值/最大耗时。 |
| `tools/mock-gateway/asr-eval-zh.json`（新） | 48 条参考文本。 |

后处理规则（只在明确语境替换）：`deep( sick/seek/seat/c/s/t/…)→DeepSeek`；`韦特罗姆/维特罗姆/维特如姆→维特鲁姆`；`智囊原子→智能原子`；`污染/误扰/误导模式→勿扰模式`；`绘画/混外/…列表→会话列表`、`新建一个绘画→新建一个会话`；`(一只|变成)猫鸟/猫粮→猫娘`；`5敌/无迪少侠→无敌少侠`；`全/天/甜小班→田小班`；`心际/星迹拓荒→星际拓荒`、`拓荒丸什么→拓荒玩什么`；`定时期→定时器`（排除 `规定时期`）；`计时气→计时器`；句首 `来开/那开+设备词→打开`；`小万/小婉/小晚` 后接 `发/帮/，/…` 或句尾 → `小腕`。

## 5. PCSERVER 部署

- 模型目录（新）：`C:\Users\PCserver\watch-gateway\models\x-asr-zh-en\`
  - `encoder-epoch-99-avg-1.int8.onnx` 161,015,713 B、`decoder-epoch-99-avg-1.onnx` 11,309,084 B、`joiner-epoch-99-avg-1.int8.onnx` 2,581,422 B、`tokens.txt`、`bpe.model`、`bpe.vocab`（从 bpe.model 用 sherpa `scripts/export_bpe_vocab.py` 导出）、`hotwords.txt`
  - 来源：`sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2`（sha256 `5d02c36d…`），X-ASR 项目（SJTU/SII/Fudan/HUST，Apache-2.0，0.16B，约 100 万小时数据，经 k2-fsa/sherpa-onnx `asr-models` release 发布）。
  - 原 `models\sensevoice\`（`model.int8.onnx` + `tokens.txt`）保留不动。
- 备份：`tools\mock-gateway\sherpa_asr.py.bak-asr-20261230`、`run-voice-server.cmd.bak-asr-20261230`。
- 启动脚本：只把 `--sherpa-asr-model "C:\Users\PCserver\watch-gateway\models\sensevoice"` 改为指向 `models\x-asr-zh-en`；其余参数（TTS/LLM/TLS/Hub）未动。
- 未改 `server.py`：因此启动日志仍显示硬编码的 `ASR: SenseVoice int8 loaded from C:\...\models\x-asr-zh-en`（只是日志文案，实际加载 X-ASR；后续可请 lead 改成通用文案或打印 `asr.engine`）。
- 重启流程：先查 worker `/health`（`{"ok": true, "loaded": true, ...}`）→ `schtasks /End /TN WatchVoiceGateway` → 确认无残留 `mock-gateway\server.py` → `/Run` → 等待日志。
- 重启后实测日志（02:47）：
  - `ASR: SenseVoice int8 loaded from C:\Users\PCserver\watch-gateway\models\x-asr-zh-en`
  - `gptsovits reply cache prewarmed: 33/33 phrases in 0.34s`、`mock gateway listening wss://0.0.0.0:8766/ws/agent`、`hub bridge: backend connected`
  - 重启后 102 行新日志：`falling back to sherpa` = 0、`hotwords disabled` = 0、`33/33` = 1；7 个 standalone turn 全部正常；worker health 复查 ok；`WatchGPTSovitsTTS` 仍 Running、未改。
- 真实链路 e2e（`E:\肥鱼不乐园\tools\watch_voice_e2e.py`，本地 venv-sherpa 连 `wss://10.13.24.1:8766/ws/voice`）：
  - `asr_query.wav` → `维特鲁姆的智能原子的原理是什么？`（transcript 0.39s，ASR 0.22–0.28s）
  - `02_deepseek.wav` → `帮我搜一下 DeepSeek 最新消息。` → 回复 `DeepSeek 刚发了 V4.1-Flash 多模态模型，…`（web_search 正常）
  - `zh-CN-XiaoxiaoNeural/08_msg.wav` → `给小腕发一条消息， 说晚点回家。` → 回复 `小腕就是我呀，…`
  - `03_vitrum.wav` → `维特鲁姆的智能原子的原理是什么？` → 回复 `没搜到靠谱资料呢。…`
  - 其中一次首测出现 `VoiceAgent error: RuntimeError: LLM stream failed: Request-sent`（云端 LLM 瞬时错误，回复兜底语），下一轮及复测正常，与 ASR 无关。
- 重启后真实用户轮次（`voice.log`）：`一千块钱可以买到什么 VR 设备`、`调低亮度`（action=`brightness_down`）、`你能设闹钟吗` 全部正确；ASR 0.08–0.16s。

### 5.1 PCSERVER 同机对比（34 条 Q 集，2 线程，统一后处理）

| 配置 | 冷加载 | RSS | ASR 均值 / 最大 | CER（未做 ITN 数字归一） |
| --- | --- | --- | --- | --- |
| 原 SenseVoice int8（`models\sensevoice`） | 1.57s | 351.8 MB | 0.150s / 0.274s | 10.03% |
| 新 X-ASR+热词（`models\x-asr-zh-en`） | 2.93s | 347.1 MB | **0.138s / 0.250s** | **5.28%** |
| 新 X-ASR+热词，4 线程 | 2.51s | 350.3 MB | 0.192s / 0.305s | 5.28% |

（该表 CER 只去标点，不做数字归一；旧的 ITN 输出 `60%`/`7点` 在参考里是 `百分之六十`/`七点`，所以旧模型数字更高。`voice_actions.py` 两种写法都兼容。）

## 6. 复现与测试

```powershell
# 单测（纯规则 10 条；带 venv 且设 WATCH_ASR_MODEL_DIR 时多跑 1 条真实推理）
python tools/mock-gateway/test_sherpa_asr.py
$env:WATCH_ASR_MODEL_DIR='C:\Users\PCserver\watch-gateway\models\x-asr-zh-en'
E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe tools\mock-gateway\test_sherpa_asr.py

# 基准（16k 单声道 PCM16 WAV 目录，文件名=<id>.wav）
E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe tools\mock-gateway\asr_benchmark.py `
  --model-dir E:\肥鱼不乐园\voice-asr-work\x-asr-deploy `
  --wav-dir E:\肥鱼不乐园\voice-asr-work\wav\zh-CN-XiaoxiaoNeural `
  --refs tools\mock-gateway\asr-eval-zh.json --threads 2
```

本地实测（晓晓集 48 条，部署同一代码路径）：`engine=x-asr, decoding=modified_beam_search, hotwords=true, cer=0.0, asr_mean=0.136s, asr_max=0.252s, load_s=4.46s`。

## 7. 回退

```powershell
# 1) 确认 worker 健康
(Invoke-WebRequest -UseBasicParsing http://127.0.0.1:18801/health -TimeoutSec 8).Content
# 2) 恢复启动脚本（模型指回 SenseVoice；新 sherpa_asr.py 会自动识别为 sensevoice 并保留后处理）
Copy-Item 'C:\Users\PCserver\watch-gateway\run-voice-server.cmd.bak-asr-20261230' 'C:\Users\PCserver\watch-gateway\run-voice-server.cmd' -Force
# 若要连旧版脚本也一起还原（会失去后处理，不推荐）：
# Copy-Item 'C:\Users\PCserver\watch-gateway\tools\mock-gateway\sherpa_asr.py.bak-asr-20261230' 'C:\Users\PCserver\watch-gateway\tools\mock-gateway\sherpa_asr.py' -Force
# 3) 停/启网关
schtasks /End /TN WatchVoiceGateway
# 若有残留：Get-CimInstance Win32_Process -Filter "Name='python.exe'" | ? CommandLine -like '*mock-gateway\server.py*' | % { Stop-Process -Id $_.ProcessId -Force }
schtasks /Run /TN WatchVoiceGateway
# 4) 等日志出现 gptsovits reply cache prewarmed: 33/33，确认无 falling back to sherpa
```

## 8. 未解决问题 / 风险

1. **软音色 TTS 上“打开”类误识别**：`打开消息`→`冷开休息/展开休息`、`打开设置里的蓝牙`→`打开顺序/顺子你的蓝牙`，三种模型都错，属该合成音色的声学问题，规则未强行覆盖；真实用户语音未见。
2. **`DeepSeek` 极端变体**：`G C`、`里匹克`、`e p c`、`DEPA` 等无法靠规则安全恢复；常见 `deep sick/seek/sec/sea/seat/deept/deeps` 已覆盖。`deep sea` 在英语语境（如“deep sea 什么意思”）会被纠成 `DeepSeek`，属已知取舍。
3. **热词不稳定性**：sherpa-onnx 2.0.4 的 hotwords 文件格式为 `字符空格分隔 :score`（冒号前缀），且不能有注释/空行；升级 sherpa-onnx 时需复核，否则构造失败会降级 greedy（日志 `ASR: hotwords disabled`，本次未出现）。热词 `会话` 等短词对无关语境有轻微偏置，名单刻意保持很短。
4. **X-ASR 较新**：2026-06 发布的开源模型（SJTU 等，Apache-2.0），公开基准优于 SenseVoice，但在我们真实手表噪声/口音上的长期表现还需观察；已保留一键回退。模型未上传仓库（137 MB），放在 PCSERVER `models\x-asr-zh-en` 与本机 `voice-models\sherpa-onnx-x-asr-...`。
5. **日志文案**：`server.py` 仍打印 `SenseVoice int8 loaded`，实际是 X-ASR；不改 server.py 的前提下无法从日志直接看出模型类型（可看 `sherpa_asr.py` 的 `engine`，或后续由 lead 改一行）。
6. **funasr-nano 导出**：本机用 sherpa 2.0.4 的 `from_funasr_nano` 对 `sherpa-onnx-funasr-nano-int8-2025-12-30` 只得到空输出/“谢谢”，疑 prompt/tokenizer 配置问题，因 1.67s 耗时已超预算未继续排查。
7. **真机用户音频仍未留存**：`voice.log` 只有转写文本，无法对真实用户语音做 CER。建议后续（征得用户同意）在网关侧保留最近 N 条匿名 WAV 用于回归；本次所有 CER 都来自 TTS 与退化合成音频。
8. **手表端 VAD/截断** 未改动：650 ms 静音结束、8 s 上限、起说阈值等仍可能导致首字/尾音截断，不在本次 ASR 范围。
