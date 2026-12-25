# 29 · 把手表本地 TTS 换成接近 `soft-child-design-2` 音色：技术评估与方案

日期：2026-12-25
范围：Galaxy Watch 7（SM-L310，Android 16 / Wear OS 7，armeabi-v7a 32 位用户空间，2GB RAM）上的本地 TTS 换音色。
本轮只做只读检查与资料调研：**没有修改 watch-app 共享源码、没有启动训练、没有下载大模型、没有动正在运行的网关/ADB**。

---

## 0. 结论先行

| 顺序 | 方案 | 预计人时 | 风险 | 对现有可用性的影响 | 音色接近 `soft-child-design-2` 的可能 |
|---|---|---|---|---|---|
| **第 1 步（今天）** | **C0：换官方预编译 32 位中文 TTS Engine APK**，试听 theresa / keqing / eula / chaowen / huayan / aishell3 等 | 0.5–1 小时 | 低 | 替换系统 TTS 引擎期间短暂不可用，可回滚 | 不一定（音色是别人训的，需试听；theresa 这类少女/二次元音色最值得先听） |
| **第 2 步（同日，PC 上 30 分钟）** | **ZipVoice 零样本克隆的 PC 试听**（sherpa-onnx 2.0.4 + ZipVoice distill int8 + 参考 wav 就是 `soft-child-design-2.wav`） | 0.5–1 小时 | 低（不占 GPU、不动手表） | 无 | **最高**（和 Qwen 用同一个参考音频，不训练） |
| **第 3 步（仅当第 2 步音质/相似度满意）** | **B3：手表上跑 ZipVoice**（自建 TextToSpeechService 或 watch-app 内集成 sherpa-onnx AAR） | 1–2 人日 | 中高（armv7 32 位 RTF/内存未知；本机无 Android SDK） | 新增服务/可选引擎，可保留现有 xiao_ya 回退 | 同第 2 步 |
| **兜底（只有当 1/2/3 都不满足）** | **A：Piper/VITS 微调**（用现有 Qwen speech-only 运行时合成数据） | 人工 0.5–1 人日 + 机器等待 1–4 天（4050）或云端 12–28 小时 | 高（6GB 显存、训练量、数据质量、sherpa 前端兼容） | 训练在 PC，不影响手表；部署时才换 APK | 中等偏高但不保证（二次合成 + 小模型损失） |
| 不建议 | **D：魔改 Samsung TTS** | 数天–数周 | 极高（闭源、私有资源格式、签名/系统集成） | 可能破坏系统 TTS | 不适用 |

**明确不做**：在手表上直接跑 Qwen3-TTS 0.6B（模型 1.17GB + 需要 2.75GiB 独显 / 4GiB 内存，32 位 armv7 2GB 不可能）；Supertonic（31 种语言里没有中文）；把 xiao_ya 的 ONNX 里某个权重“改一改”变声（VITS 音色由整个模型决定，无可调嵌入）。

---

## 1. 本地检查结果

### 1.1 `coopanion-soft-voice` 与音色资产

仓库：`E:\MC\gpt\coopanion-soft-voice`（21GB，主要是 `.runtime` 里多份 release 副本和 `.venv`）。

| 项目 | 实测 |
|---|---|
| 音色参考音频 | `src\coopanion_soft_voice\assets\soft-child-design-2.wav`；211,244 字节；**24 kHz / 单声道 / 16-bit PCM，4.4 秒** |
| SHA-256 | `4d47133ec965474fb546110c521541d0a6d610f8b84a02b1a575404c6fa63f20`（与 `config.py` 的 `REFERENCE_SHA256` 一致） |
| 参考文本 | `今天也辛苦啦，先休息一小会儿，我会乖乖等你。`（`config.py` 的 `REFERENCE_TEXT`，必须逐字匹配） |
| 采样配置 | `REFERENCE_SHA256` + `seed=44` + `precision=bfloat16`（`config.py: profile()`）；模型 `Qwen/Qwen3-TTS-12Hz-0.6B-Base`，revision `5d83992436eae1d760afd27aff78a71d676296fc` |
| 预计算特征 | `.runtime\reference-cache\2093d0ee…json`，25,202 字节；便携包内 `voice-features.json` 同大小 |
| 现成合成样本 | `.runtime\phrase-cache\` 4 个 WAV（24k/mono/16bit）：`phrase-0` 3.44s、`phrase-1` 4.88s（未登记在 index.json）、`phrase-2` 4.72s、`phrase-3` 4.40s（= 参考 WAV 本身，sha 相同）。已登记的 3 条约 12.6 秒 |

**音色资产格式**（来自 `docs/VOICE_PACKS.md`）：参考音色包是 ZIP，含 `voice.json`（`format=local-voice-pack`、`referenceText`、`language`、`sha256` 等）+ `reference.wav`（WAV/单声道/24000 Hz/PCM 16-bit，3–15 秒），最大 2 MiB。Qwen3-TTS **不训练、不微调**，只是用参考音频做 zero-shot 提取特征。当前 `soft-child-design-2` 是作者已确认的固定参考。

**运行时与“还能不能产出更多音色音频”**：

- 便携版 0.5.10：`.runtime\release-0.5.10-final\coopanion-local-voice-0.5.10-windows-x64\`（zip 1,169,826,944 字节 ≈ 1.17GB）。
  - `models\model-speech-only-Q8.gguf` = 968,588,160 B；`models\codec-speech-only-Q8.gguf` = 201,291,104 B；`native\libqwen.dll` = 47,939,072 B。
  - 依据 `docs/SPEECH_ONLY.md`：0.5.10 是 **speech-only 固定音色** 精简模型，只保留内置 `soft-child-design-2` 特征（删掉了 `spk_enc.*`/`tok_enc.*`），**不能现场分析新的参考 WAV**；换自定义参考需完整运行时或重算特征。
  - 但它**可以合成任意文本**（锁定该音色）。这正是合成训练数据所需的。
- `.venv`：Python 3.10.22；`torch 2.3.1+cu121`、`torchaudio 2.3.1+cu121`、`qwen-tts 0.1.1`、`transformers 4.57.3`、`accelerate 1.12.0`、`onnxruntime 1.18.0`、`librosa 0.10.2`、`soundfile 0.12.1`、`safetensors 0.8.0`。
- `.runtime\clone-model\` 只有 4.3MB（`config.json`/tokenizer 等），**本机没有完整 Qwen3-TTS 0.6B 权重**（大于 200MB 的文件里也没有；`~/.cache` 无大文件）。所以本机**不能**用完整模型提取新的参考音色，但这不影响“用已确认的 soft-child 音色批量合成”。
- 现成批处理入口：`E:\肥鱼不乐园\Galaxy-Watch-App\tools\mock-gateway\coopanion_tts.py`（`E:\…\release-0.5.10-final\…\python\python.exe` 运行）：
  - 单次：`python coopanion_tts.py --runtime <便携目录> --text "…" --output out.wav`
  - 常驻：`--serve`，stdin 每行一个 JSON `{"text":"…","output":"…wav"}`，stdout 每行结果 JSON；内部用 `speech_text.model_speech_pieces()` 分句（每句 ≤60 字）后逐句调 `NativeEngine.synthesize_stream`，写 24k PCM16 WAV。同一进程复用模型，避免重复加载。
- 已有实测（`docs/22-qwen3-tts-backend.md`，2026-12-25）：AMD 核显 4.32s 音频耗时 8.7s（**RTF 2.008**）；相同文本第二次 0.02s（缓存）；显式切 RTX 4050 首次 3.76s 音频耗时 27.6s（CodecDecode 20.3s，反而慢）。**按 RTF≈2 估算：合成 1 小时音频约 2 小时**（AMD 核显）。
- 注意：运行中的网关正在用/可能用该引擎；再起一个进程会多占 ~2.5GB+ 内存和核显。批量合成应安排在空闲时段，并确认没有第二个实例。

### 1.2 本机训练环境

| 项目 | 实测 |
|---|---|
| GPU | NVIDIA GeForce RTX 4050 Laptop（WDDM，6141 MiB 显存）；驱动 617.42，CUDA UMD 13.4；`nvcc` 不在 PATH |
| 当前显存 | nvidia-smi 采样时 **5636 / 6141 MiB 已占用**，GPU 利用率 39%；桌面程序（Firefox、Steam、DSH 等）开着（WDDM 下查询不到具体显存归因）。**训练前必须关浏览器/游戏，并确认显存空闲** |
| 磁盘 | `C:` 171G 用 168G，**余 3.2GB**；`E:` 954G 用 879G，**余 76GB** → 训练环境/Android SDK/缓存/数据全部放 `E:` |
| Python | 系统默认 3.14.8；另有 3.13 / **3.12（`E:\Python312`）** / 3.11 / 3.10 / 3.8；**无 conda** |
| 现有 venv | coopanion 的 `.venv`（见 1.1）；无 piper/lightning。**不要污染它**，新建 `E:\肥鱼不乐园\tts-train\venv*` |
| C/C++ 工具链 | 有 MinGW `g++`/`gcc`（WinLibs UCRT LLVM）、`cmake`、`ninja`；**无 MSVC `cl`**；**无 WSL 发行版**（`wsl.exe` 在但未安装 Linux） |
| Android | `adb` 在 `C:\Windows\System32`；有 JDK 21；**没有 ANDROID_HOME/SDK**（自建 APK/TTS service 需先装 SDK/NDK 到 E 盘） |
| 其他 | **无 ffmpeg**（重采样可用 soundfile/librosa）；`C:\Users\63526\voice-models\vosk-model-small-cn-0.22` 可用于抽检合成数据 |

**可用的训练相关包（PyPI 查询，未安装）**：

- `piper-tts 1.9.2`（2026-12-15 发布）有 **win_amd64 wheel（34.8MB）**；`[train]` 依赖 `torch>=2.5`、`lightning>=2`、`tensorboard`、`jsonargparse`、`onnx`、`pysilero-vad`、`cython`、`librosa`、`scikit-build`；`[zh]` 额外依赖 `g2pW`、`transformers`、`sentence-stream`、`unicode-rbnf`（官方中文/拼音训练支持，另见 PR #483 修复 pinyin 训练挂起）。
- `piper-phonemize 1.1.0` / `piper-phonemize-cross 1.2.1` 只有 macOS/Linux wheel，**没有 Windows wheel** → Windows 原生走 eSpeak 前端有坑（piper 文档提到 Windows 缺 eSpeak phontab 的 workaround，PR #414）。
- `sherpa-onnx 2.0.4` PyPI：win32 5.1MB / win_amd64 2.8MB / win_arm64 2.8MB（Python 3.10/3.12 等），PC 试听不需要 GPU。

**piper 训练文档的关键数字**（`docs/TRAINING.md`，2026-12 版）：

- 训练入口：`python3 -m piper_tts.train fit`（PyTorch Lightning）；用 `--model.warmstart_ckpt` 从现成 Piper checkpoint 微调（**只支持 medium**），损失函数/调度以 epoch 为准；导出：`python3 -m piper_tts.train.export_onnx --checkpoint … --output-file …`，并配合同名 `.onnx.json`。
- 数据量 → 训练时长（官方经验）：从 Piper checkpoint 微调，**0.9–4 小时音频用 2000 epochs**；10–15 小时用 650–850 epochs；从零 15–30 小时。数据不足时模型很怪（issue #134 里另一用户 3 小时数据训“胡桃”声线“非常奇怪”）。
- 速度：A6000 batch32 约 20 s/(音频小时·epoch)；3090 batch24 约 25 s/(音频小时·epoch)；H100 batch48 约 4 s/(音频小时·epoch)+9s 开销；**社区报告 8GB VRAM 可成功**。
- 中文先例（`piper1-gpl` issue #134）：用 IndexTTS2 合成 **45 小时**中文数据 + FunASR 自动加标点，基于 `zh/zh_CN/huayan/medium`，**RTX 3090 训练约 48 小时才 150 epoch**，效果可用但句间过渡仍需改进。→ 中文 Piper 微调是“数据+算力密集型”，不是几分钟能出结果的路线。
- 与 `sherpa-onnx 2.0.4` 的兼容性关键点：PR [#4055](https://github.com/k2-fsa/sherpa-onnx/pull/4055)（2026-10-20 合并）已把 **espeak-ng 和 piper-phonemize 从 sherpa-onnx 核心移除**（改为 lexicon 或外部传入 phoneme codepoints）；TTS Engine APP 仍可选依赖 `piper-phonemize`（GPL）生成音素。**自训模型必须用与最终 APP 相同的文本前端（espeak `cmn` 音素或 lexicon）并在 2.0.4 上实际跑通**，否则导出成功也不能用。

**粗略时间估算（假设在文档里标明为估算，非实测）**：
- 4050 Laptop 6GB 约为 3090 的 1/3–1/5 有效吞吐且 batch 只能更小：0.9h 数据 × 2000 epochs ≈ **1.5–3 天**（3090 基准约 12.5h）；3h 数据 ≈ 5–10 天。显存 6GB < 社区最低 8GB，OOM 风险高。
- 同数据在云 3090（约 12–28 小时）或 4090（更快）上，按 2 元/小时级估算约 30–100 元（以实际租赁价为准）。
- 合成数据（现有 AMD 核显 RTF≈2）：0.9h 音频 ≈ 2 小时，3h 音频 ≈ 6 小时（核显占用，勿与网关并发）。

### 1.3 手表端 / sherpa-onnx TTS Engine 现状

来自 `docs/27-dsh-integration-and-local-tts.md`（真机 2026-12-25）：

- 已装 `com.k2fsa.sherpa.onnx.tts.engine`，APK 文件名 `sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-piper-zh_CN-xiao_ya-medium.apk`（85.7MB）；模型 `vits-piper-zh_CN-xiao_ya-medium`；系统默认 TTS 已切到它；WatchAgent 通过 `TextToSpeech` 朗读；Samsung TTS 未删。
- 2.0.4 的 TTS Engine 源码（`k2-fsa/sherpa-onnx/android/SherpaOnnxTtsEngine`）确认：
  - `TtsEngine.kt` 把 `modelDir` / `modelName` / `lexicon` / `usePhonemize` 等常量写死，每个预编译 APK 由 `scripts/apk/generate-tts-apk-script.py` 填入；
  - 模型从 **APK assets** 读：`OfflineTts(assetManager = assets, config = config)`；
  - **没有**从界面/外部目录换模型的入口；换预训练音色最省事是**直接换对应 APK**（同一 applicationId / 同一系统引擎）。
- 32 位 armeabi-v7a 官方预编译中文 TTS Engine APK（`apk-engine.html` 的完整清单里筛出，均在 `csukuangfj2/sherpa-onnx-apk` 的 `tts-engine-new/2.0.4/` 下）：

  `…-zho-tts-engine-vits-piper-zh_CN-{xiao_ya,huayan,chaowen}-medium.apk`、`…-vits-icefall-zh-aishell3.apk`、`…-vits-zh-ll.apk`、`…-vits-melo-tts-zh_en.apk`、`…-matcha-icefall-zh-{baker,en}.apk`、`…-vits-zh-hf-{abyssinvoker,bronya,doom,echo,eula,fanchen-C,keqing,theresa,zenyatta,fanchen-ZhiHuiLaoZhe,fanchen-wnj,fanchen-unity}.apk`。
  **没有** ZipVoice / PocketTTS / Supertonic 中文的 TTS Engine APK（2.0.4 的 `TtsEngine.kt` 也没有 zipvoice/pocket 字段）。

---

## 2. 路线对比

### A. PC 合成数据 → 训练轻量 VITS/Piper → 导出 ONNX → 真机

- 可行框架：**Piper 1.9.x（`piper_tts.train`，PyTorch Lightning）**。无需从头设计 VITS；`--model.warmstart_ckpt` 可基于 `zh/zh_CN/huayan/medium` 的 Piper medium checkpoint 微调（issue #134 即此路线）。
- 数据：由于本机只有 4.4 秒参考音频，必须用 Qwen3-TTS 合成训练语料。按 Piper 文档，至少 **0.9 小时（约 600 句 × 5.4 秒）**起，推荐 3–10 小时；中文社区先例是 45 小时才自然。合成耗时约 2 小时/音频小时（现有 RTF≈2，AMD 核显）。文本需要覆盖多音字、数字、标点、中英混排（与手表实际播报内容一致最好）。
- 算力：RTX 4050 Laptop 6GB **低于官方/社区验证过的 8GB**，需要把 batch 降到 4–8、可能减小 `segment_size`；训练时间估 **0.9h 数据 × 2000 epochs ≈ 1.5–3 天**，3h 数据更久。本机 C 盘只剩 3.2GB，训练环境必须放 E 盘；无 WSL、无 MSVC；有 MinGW。
- 导出与兼容：`python -m piper_tts.train.export_onnx` 得到 ONNX + JSON；sherpa-onnx 转换需给 ONNX 加 metadata（`model_type=vits`、`comment=piper`、`language`、`voice`、`has_espeak`、`n_speakers`、`sample_rate`）并生成 `tokens.txt`（[Piper 转换文档](https://k2-fsa.github.io/sherpa/onnx/tts/piper.html)）。
- **最大不确定点**：中文文本前端。piper 1.9.2 有 `[zh]` 拼音 G2P（g2pW），但 sherpa-onnx 2.0.4 已移除内置 espeak，TTS Engine 用可选 `piper-phonemize`（espeak）或 lexicon。用 eSpeak `cmn` 训练/Piper 老格式最容易与 2.0.4 对上，但 Windows 上 `piper-phonemize` 没有 wheel；用拼音 G2P 则需要能复现同一音素的推理端。**导出后必须先在 PC 的 sherpa-onnx 2.0.4 用与 TTS Engine 相同前端跑通，再谈装表**。
- 模型体积：Piper medium ONNX 约 60MB（当前 xiao_ya 模型包 60.5MB；int8 量化 14MB；fp16 29.2MB）；部署方式见 B。
- 风险：6GB 显存；训练耗时长；合成数据本身的发音/截断错误会被学进去；最终音色只是“像 Qwen 合成出来的参考音色”，不是 Qwen 原模型；Windows 训练环境缺现成支持。
- 工作量：环境 + 数据脚本 0.5–1 人日；合成机器 2–6 小时（人工抽检 2–4 小时）；训练 1–4 天等待；迭代试听 0.5 人日；部署 0.5–1 人日。
- 是否影响现有可用性：**训练阶段完全不影响**（PC）；部署阶段等同 C0 换模型/换 APK。

### B. 换 / 魔改 sherpa-onnx TTS Engine APK，或自建 Android TextToSpeechService

| 子方案 | 做法 | 工作量 | 风险 / 结论 |
|---|---|---|---|
| B1 | **直接安装官方预编译中文音色 APK（见 C0）** | 0.5–1h | 低；**首选试水** |
| B2 | **改官方 APK**：替换 assets 里同名模型/词表，或改 `TtsEngine.kt` 常量后重编译 | 0.5–1 人日（只换同名 Piper 模型且可复用配置时）；重编译需 Android SDK/NDK（装 E 盘） | assets 改完后要重签名；同包名不同签名需先卸载当前引擎；模型文件名/tokens/配置必须与写死的常量匹配；未实测。**只有自训 Piper 模型时才值得** |
| B3 | **自建 TextToSpeechService APK（或 watch-app 内集成 sherpa-onnx AAR）**，调用 `OfflineTts` 支持 ZipVoice/PocketTTS | 1–2 人日 | 唯一能实现“零样本克隆 + 参考音频”的手表路径；可实现，但 armv7 32 位 RTF/内存未知；本机无 Android SDK；需要 `espeak-ng-data` 复制到 filesystem；ZipVoice 官方 TTS Engine 支持尚未合并（issue #3439）。**放在 PC 试听之后** |
| B4 | 在手表跑 Qwen3-TTS 0.6B | 不可行 | 1.17GB GGUF + 2.75GiB 独显 / 4GiB RAM + Vulkan x64；2GB/armv7 不可能 |

说明：sherpa-onnx 2.0.4 的 TTS Engine APK 已开源（Apache-2.0；Android 目录 `SherpaOnnxTtsEngine`）。若自建 APK 带 `piper-phonemize`（GPL）需注意许可证义务；个人使用影响很小。**本轮不改 watch-app 共享源码**；如果 lead 选择“watch-app 内置 sherpa-onnx 直接播 PCM”，那是另一条改动，需另行决策。

### C. 现成开源中文轻量 TTS 引擎/模型

| 候选 | 体积（压缩包/模型） | 32-bit 中文 TTS Engine APK | 特点 | 结论 |
|---|---|---|---|---|
| **Piper zh_CN xiao_ya**（现用） | 60.5MB（int8 14MB / fp16 29.2MB） | 有（当前） | 目前可用；用户想换 | 基线 |
| Piper zh_CN huayan | 67.3MB | 有 | 女声、偏温柔；Piper medium 微调起点 | **试听** |
| Piper zh_CN chaowen | 60.4MB（int8 14MB） | 有 | 中文新音色；注意其权重许可有争议（issue #380） | **试听**（个人用） |
| VITS zh-hf 系列：theresa / eula / keqing / bronya / zenyatta / fanchen-C 等 | 120.6MB（ONNX 116MB，804 说话人） | 有（每音色一个 APK，theresa APK 149.7MB） | 二次元/游戏角色音色（theresa 为崩坏系列德丽莎）；少女/萝莉型预设是首听对象，实际音色以试听为准；模型内 804 speakers 但 APK 构建时选固定 sid | **首选试听**（theresa、keqing、eula） |
| vits-icefall-zh-aishell3 | 31.6MB 包（ONNX 29MB，16kHz，174 说话人） | 有 | 体积最小、最快（Pi4 RTF 0.156@4线程）；音色偏标准/朗读；音质不一定自然 | 试听备选 |
| vits-zh-ll（5 speakers） | 115MB | 有 | 多说话人 | 试听备选 |
| Matcha icefall zh-baker | 未知（包几十 MB 级） | 有 | 单女声（标贝），音色固定；Matcha 非自回归，速度依赖步数 | 试听备选 |
| Kokoro multi-lang v1.1（中英 103 speakers） | 365MB / int8 147MB（v1.0：ONNX 310MB + voices 26MB + lexicon 14MB） | 无 armeabi-v7a 中文 APK（系统引擎列表无 kokoro zho；arm64 有） | 音色多、有中文说话人（xiaobei/xiaoni/xiaoxiao/xiaoyi）；模型大、Pi4 RTF 3.19 | **不适合 2GB 手表**，仅作 PC 对照 |
| ZipVoice distill int8 zh-en（零样本克隆） | 109.2MB + `vocos_24khz.onnx` 54.2MB = 约 163MB | **无**（TTS Engine APK 不支持；issue #3439 open） | 给参考音频+参考文本即可克隆；CPU only；**社区实测 Pixel 10 Pro RTF≈1.0**（5s 生成 5s）；手机 4-8 核算力强于手表 | **最接近目标的“不训练”路线**；先 PC 试听，再评估 B3 |
| PocketTTS（零样本，无需参考文本） | 英文 int8 98.3MB；中文 zh-en 在 PR #3929（未合并，仅 C++ API） | 无 | M4 Pro 单线程 RTF 0.118（50s→5.9s），很快；中文版尚未进 release | 等上游合并后再看；现在不投入 |
| Supertonic 3（31 语） | int8 约百 MB | arm64 有（多语 APK） | **不支持中文**（31 语列表无 zho） | 排除 |
| Vosk-TTS（alphacep/vosk-tts） | — | 无 | 官方模型以 ASR 为主，TTS 生态小，未发现中文预训练音色/Android 集成 | 不推荐 |
| Qwen3-TTS 0.6B | 1.17GB | 无 | 需 CUDA/Vulkan、大内存；PC 可用 | 手表端不可行；仅作 PC 参考音色/数据源 |

**关于 ZipVoice 在手表上的现实性**：社区实现者（issue #3439）说 Pixel 10 Pro CPU-only RTF≈1.0，并提到参考音频编码占 RTF 的大头（可预计算 speaker embedding 来省时间，但那是另一项工作）。Pixel 10 Pro 是 arm64 + 更强 CPU；手表的 32 位用户空间（armv7）只能用 32 位 ORT，通常比 arm64 慢 1.5–3 倍，再加 2GB 内存，**预计 RTF 3–8**（5 秒回复需要 15–40 秒合成）——训练出来无需训练的音色，但不一定满足对话实时体验。**必须实测**（先看 PC 音质，再上表测 RTF/RSS）。

### D. 魔改 Samsung TTS

- Samsung TTS（`com.samsung.SMT`）是闭源 APK；音色/语言包是私有下载资源，无公开格式文档、无训练工具；GitHub 搜 “samsung tts engine voice” 无成熟项目。
- 换音色=逆向二进制 + 私有格式 + 重签名，且它与系统 TTS 框架、其他三星系统应用的绑定未知；一旦弄坏，当前“Samsung TTS 未删”的回退也受影响。
- 结论：**不值得做**。当前已有 sherpa-onnx 可用，Samsung TTS 保留作回退即可。

---

## 3. 推荐方案与决策树

```
第 1 步（今天，0.5–1h）：预编译中文音色 APK 试听（theresa → keqing → eula → chaowen → huayan → aishell3）
   ├─ 有“能接受”的音色 → 装表设为默认 TTS，结束（零训练）
   └─ 都不满意
        ↓
第 2 步（同日，PC 上 30–60min）：ZipVoice int8 + soft-child-design-2.wav 在 PC 试听
   ├─ 音质/相似度明显好（主观 + 多句盲听） → 第 3 步
   └─ 音质差/不自然 → 转第 4 步（或先试 其他开源模型）
        ↓
第 3 步（1–2 人日，需要 lead 决定是否改代码/新 APK）：手表上验证 ZipVoice
   - 方案 3a：新建 TextToSpeechService APK（sherpa-onnx 2.0.4 AAR + ZipVoice + 参考 wav），与现有引擎可切换
   - 方案 3b：watch-app 内集成 sherpa-onnx AAR 直接播 PCM（会改共享源码，需 lead 另批）
   - 验收：RTF ≤ 2、内存增量 ≤ 200MB、首响可接受；否则放弃
        ↓
第 4 步（兜底，成本最高）：Piper/VITS 微调（建议云 GPU；或本机 4050 低配试水）
   - 先 0.9h 数据、2000 epochs 验证；不要一上来做 45h
```

**第 2 步为什么重要**：它成本最低（不需要 GPU、不需要 Android SDK、不需要训练），却直接决定“不训练能否达到目标音色”。如果 ZipVoice 克隆 `soft-child-design-2.wav` 的效果不好，那么为同一参考音频去训 Piper 也不会神奇地变好（Piper 训练反而引入小模型损失）；应优先换参考/换方案，而不是硬训。

**验收基线（真机）**（建议 lead 在改任何东西前先记录）：当前 xiao_ya 的“首响延迟 / 一句 5 秒文本的合成耗时 / WatchAgent 常驻内存 / 系统 TTS 设置”；任何新方案都要对比这组数。参考：`docs/27` 里 WatchAgent 本地 TTS 已能正常绑定，内存和耗电基线见该文档。

---

## 4. 最小命令清单（供 lead 在合适窗口执行；本轮均未执行）

### 4.1 第 1 步：预编译 APK 试听（真机）

```powershell
# 0) 先备份当前引擎与系统设置（回滚用）
adb shell pm path com.k2fsa.sherpa.onnx.tts.engine
adb pull <上一步输出的 apk 路径> E:\watch-tts-apks\xiao_ya-backup.apk
adb shell settings get secure tts_default_synth

# 1) 下载候选 APK（本机直连 huggingface.co 超时；hf-mirror 可达，已 HEAD 验证 200）
mkdir E:\watch-tts-apks -Force
curl.exe -L -o E:\watch-tts-apks\theresa.apk "https://hf-mirror.com/csukuangfj2/sherpa-onnx-apk/resolve/main/tts-engine-new/2.0.4/sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-zh-hf-theresa.apk"
# 其余同理：把文件名里的 theresa 换成 keqing / eula / vits-piper-zh_CN-chaowen-medium / vits-piper-zh_CN-huayan-medium / vits-icefall-zh-aishell3
# 完整前缀：sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-<模型名>.apk

# 2) 覆盖安装（同包名；若签名不一致会报 INSTALL_FAILED_UPDATE_INCOMPATIBLE，需先卸载原引擎，系统设置会重置）
adb install -r E:\watch-tts-apks\theresa.apk
adb shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine

# 3) 试听：让 WatchAgent 说同一组句子
# 回滚：adb install -r E:\watch-tts-apks\xiao_ya-backup.apk（或官方 xiao_ya APK）
```

预期花费：下载 150MB 以内，每装一个 APK 1–2 分钟，听 2–3 句即可判断。**不要**改动网关。注意覆盖安装/卸载对正在使用的系统 TTS 有短暂影响。

### 4.2 第 2 步：ZipVoice PC 试听（不占 GPU，不动手表）

```powershell
# 独立环境，放 E 盘（C 盘只剩 3.2GB）
E:\Python312\python.exe -m venv E:\肥鱼不乐园\tts-train\venv-sherpa
E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe -m pip install --cache-dir E:\肥鱼不乐园\tts-train\pip-cache sherpa-onnx==2.0.4

# 取官方示例脚本（稀疏克隆，避免整库）
git -c http.version=HTTP/1.1 clone --depth 1 --filter=blob:none --sparse https://github.com/k2-fsa/sherpa-onnx.git E:\肥鱼不乐园\tts-train\sherpa-onnx
cd E:\肥鱼不乐园\tts-train\sherpa-onnx
git sparse-checkout set python-api-examples

# 模型：ZipVoice distill int8 109.2MB + vocos 54.2MB（GitHub Releases 本机可达）
curl.exe -L -o E:\肥鱼不乐园\tts-train\zipvoice.tar.bz2 "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2"
tar -xf E:\肥鱼不乐园\tts-train\zipvoice.tar.bz2 -C E:\肥鱼不乐园\tts-train
curl.exe -L -o E:\肥鱼不乐园\tts-train\vocos_24khz.onnx "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos_24khz.onnx"

# 试听（参考音频/文本就用 coopanion 的资产；参数名以 offline-tts.py --help 为准）
E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe python-api-examples\offline-tts.py `
  --zipvoice-encoder="E:\肥鱼不乐园\tts-train\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia\encoder.int8.onnx" `
  --zipvoice-decoder="E:\肥鱼不乐园\tts-train\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia\decoder.int8.onnx" `
  --zipvoice-data-dir="E:\肥鱼不乐园\tts-train\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia\espeak-ng-data" `
  --zipvoice-lexicon="E:\肥鱼不乐园\tts-train\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia\lexicon.txt" `
  --zipvoice-tokens="E:\肥鱼不乐园\tts-train\sherpa-onnx-zipvoice-distill-int8-zh-en-emilia\tokens.txt" `
  --zipvoice-vocoder="E:\肥鱼不乐园\tts-train\vocos_24khz.onnx" `
  --reference-audio="E:\MC\gpt\coopanion-soft-voice\src\coopanion_soft_voice\assets\soft-child-design-2.wav" `
  --reference-text="今天也辛苦啦，先休息一小会儿，我会乖乖等你。" `
  --num-steps=4 --output-filename="E:\肥鱼不乐园\tts-train\zipvoice-softchild-test.wav" `
  "今天也辛苦啦，先休息一小会儿，我会乖乖等你。我们慢慢来，好不好？"
```

同一天可加测：PocketTTS 英文 int8（98.3MB，`sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2`），仅作为速度/音质对照（中文需等 PR #3929 合并）。检查 `--reference-audio` 必须 24k/mono PCM16（参考 WAV 正好符合）。

### 4.3 若走第 4 步（Piper）：数据准备

1. 选 600–2000 句文本（目标 0.9–3 小时音频；平均 5–6 秒/句），来自日常对话 + WatchAgent 播报风格；覆盖多音字（“长沙/长大/银行/行政/重来/重复/还/了”）、数字、日期、百分数、中英混排。数字转汉字或先统一文本规范化。不要只用参考那一句重复。
2. 用现有 `coopanion_tts.py --serve` 批量合成（不要与运行中的网关/第二个引擎并发）：

```powershell
$rt = "E:\MC\gpt\coopanion-soft-voice\.runtime\release-0.5.10-final\coopanion-local-voice-0.5.10-windows-x64"
& "$rt\python\python.exe" "E:\肥鱼不乐园\Galaxy-Watch-App\tools\mock-gateway\coopanion_tts.py" --runtime $rt --serve
# 然后在 stdin 逐行输入： {"text": "…", "output": "E:/肥鱼不乐园/tts-train/wavs/0001.wav"}
# stdout 每行返回 {"ok": true, "wav": "...", "seconds": 5.2, "elapsedMs": ..., "pieces": 1}
# 记录 文本→wav 的映射；失败句打日志并跳过/重试；结束发 {"type":"quit"}
```

3. 抽检 20–30 句（Vosk / 人耳）：剔除截断、重复、吞字、明显数字读错；必要时调整文本读法或丢弃。
4. 统一转 22050Hz（训练采样率；用 soundfile/librosa，本机无 ffmpeg）→ `E:\肥鱼不乐园\tts-train\piper\wavs\*.wav`；写 `metadata.csv`：每行 `文件名|文本`（例如 `0001.wav|今天也辛苦啦，先休息一小会儿，我会乖乖等你。`），UTF-8 **不带 BOM**（PR #464 专门修 BOM）。统计总时长，低于 0.9 小时不要开训。

### 4.4 Piper 训练最小命令（模板；执行前先 `--help` 核对当前版本参数）

```powershell
# 新环境（不要用 coopanion 的 .venv）
E:\Python312\python.exe -m venv E:\肥鱼不乐园\tts-train\venv-piper
$py = "E:\肥鱼不乐园\tts-train\venv-piper\Scripts\python.exe"
& $py -m pip install --cache-dir E:\肥鱼不乐园\tts-train\pip-cache --upgrade pip
& $py -m pip install --cache-dir E:\肥鱼不乐园\tts-train\pip-cache "piper-tts[train,zh]==1.9.2"

# 先确认 CUDA/显存与命令参数（训练前关浏览器/游戏，目标空闲 ≥5GB）
& $py -c "import torch; print(torch.__version__, torch.cuda.is_available(), torch.cuda.get_device_name(0))"
& $py -m piper_tts.train fit --help

# 最小微调（0.9h 数据 / 2000 epochs；6GB 若 OOM：batch 降到 4/2，必要时减小 segment_size）
& $py -m piper_tts.train fit `
  --data.voice_name softchild `
  --data.csv_path E:\肥鱼不乐园\tts-train\piper\metadata.csv `
  --data.audio_dir E:\肥鱼不乐园\tts-train\piper\wavs `
  --model.sample_rate 22050 `
  --data.espeak_voice cmn `
  --data.cache_dir E:\肥鱼不乐园\tts-train\piper\cache `
  --data.config_path E:\肥鱼不乐园\tts-train\piper\softchild-medium.onnx.json `
  --data.batch_size 8 `
  --model.warmstart_ckpt <huayan-medium.ckpt> `
  --trainer.max_epochs 2000

# 导出
& $py -m piper_tts.train.export_onnx --checkpoint <best.ckpt> --output-file E:\肥鱼不乐园\tts-train\piper\softchild-medium.onnx
```

说明：
- `huayan-medium.ckpt` 需从 `rhasspy/piper-checkpoints`（`zh/zh_CN/huayan/medium`）获取；本机未下载（HF 直连超时，用 hf-mirror 或 GitHub release 镜像）。拿不到 warmstart 时也可用任意 medium checkpoint 先跑通流程，但中文效果更差。
- 中文前端是这条路线最大的坑：`[zh]`（g2pW/拼音）或 eSpeak `cmn` 二选一，**必须和后续 sherpa-onnx 2.0.4 的前端一致**。不兼容时导出物只能给 piper 自身用，不能装表。
- 训练完先做 PC 验证：`sherpa-onnx==2.0.4`（上面的 venv-sherpa）用与 TTS Engine 相同的 phonemize 方式跑 `softchild-medium.onnx`，听是否正常且不崩。

### 4.5 部署（三选一，按前面的决策）

1. **最省事**：重命名训练产物并改官方 APK assets（`vits-piper-zh_CN-xiao_ya-medium/…`）→ 重签名 → 卸载旧引擎 → 安装（B2，未实测）。
2. **干净**：自建 TextToSpeechService APK（B3）；需要 Android SDK 到 E 盘，manifest 注册 `android.permission.BIND_TTS_SERVICE` + `android.intent.action.TTS_SERVICE` + `<meta-data android:name="android.speech.tts">`，`onSynthesizeText` 中调 `OfflineTts.generateWithConfig`（ZipVoice 需要 `GenerationConfig` 里传 `referenceAudio`/`referenceSampleRate`/`referenceText`，见 issue #3439），把 PCM 交给 `SynthesisCallback`。
3. **改 watch-app**：在 `LocalTts.kt` 改为“WebSocket 收到 voice.reply 后调用内置 sherpa-onnx 直接合成 PCM 播放”，绕过系统 TTS；改动共享源码，需 lead 另行批准（本轮不做）。

---

## 5. 风险清单（按 概率 × 影响）

| 风险 | 概率 | 影响 | 缓解 |
|---|---|---|---|
| 预编译音色都不像 soft-child | 高 | 中 | 第 2 步 ZipVoice 试听；至少换掉 xiao_ya 里不喜欢的点 |
| 装新 APK 签名冲突 / 系统 TTS 不可用 | 中 | 中 | 先备份 APK 与 `tts_default_synth`；失败可卸载重装官方包；网关/微信不受影响 |
| ZipVoice 在手表 armv7 太慢（RTF>2）或 OOM | 高 | 高 | 先在 PC 试听确认音质；上表先测 RTF/RSS，不达标就不部署 |
| ZipVoice 参考音频每次编码拖慢首响 | 中 | 中 | 见 issue #3439 的 speaker embedding 缓存方向；或预热参考编码 |
| 自建 APK 缺 Android SDK / 无 WSL | 确定 | 中 | 下载 SDK 到 E 盘；耗时 1–2h；本轮未做 |
| 4050 6GB OOM / 训练多日 | 高 | 高 | 0.9h 数据小步试；云 GPU；不要直接 6GB 上 3h 数据 |
| 合成数据含误读/截断被学进模型 | 中 | 中 | 抽检 + ASR 过滤；文本规范化；多音字人工听 |
| Piper 小模型只能模仿“合成出的参考”，不能完全复刻 Qwen | 高 | 中 | 先接受“接近”而非“相同”；必要时用更长 Qwen 参考/多参考数据 |
| sherpa-onnx 2.0.4 前端与 piper 1.9.2 输出不兼容 | 中 | 高 | 训练前先确认 eSpeak/lexicon 路线；测试通过再投入数据 |
| 模型/音色许可再分发限制 | 低（个人用） | 中 | 不自研分发；theresa/keqing 等二次元角色音色不要公开分发 |

---

## 6. 参考

- sherpa-onnx TTS 预训练模型（VITS 列表与体积）：<https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/vits.html>
- sherpa-onnx 预编译 TTS Engine APK 列表（32 位中文）：<https://k2-fsa.github.io/sherpa/onnx/tts/apk-engine.html>（列表存档里已筛出 armeabi-v7a-zho 条目）
- sherpa-onnx TTS Engine 源码：<https://github.com/k2-fsa/sherpa-onnx/tree/master/android/SherpaOnnxTtsEngine>
- sherpa-onnx ZipVoice 文档：<https://k2-fsa.github.io/sherpa/onnx/tts/zipvoice.html>
- sherpa-onnx PocketTTS 文档：<https://k2-fsa.github.io/sherpa/onnx/tts/pocket.html>
- ZipVoice Android TTS Engine 社区实现讨论（issue #3439，Open）：<https://github.com/k2-fsa/sherpa-onnx/issues/3439>
- PocketTTS zh-en 支持 PR（#3929，Open，仅 C++ API）：<https://github.com/k2-fsa/sherpa-onnx/pull/3929>
- sherpa-onnx 移除内置 espeak-ng/piper-phonemize 的 PR（#4055，已合并）：<https://github.com/k2-fsa/sherpa-onnx/pull/4055>
- sherpa-onnx 从 piper 模型转换的说明：<https://k2-fsa.github.io/sherpa/onnx/tts/piper.html>
- Piper 训练文档：<https://github.com/OHF-Voice/piper1-gpl/blob/main/docs/TRAINING.md>
- Piper 中文模型先例与数据规模（issue #134）：<https://github.com/OHF-Voice/piper1-gpl/issues/134>
- Piper 1.9.2 发布：<https://github.com/OHF-Voice/piper1-gpl/releases/tag/v1.9.2>
- Kokoro 中文/英文预训练模型：<https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/kokoro.html>
- Supertonic 3 支持语言（无中文）：<https://k2-fsa.github.io/sherpa/onnx/tts/supertonic.html>
- Vosk-TTS：<https://github.com/alphacep/vosk-tts>
- 本地背景：`docs/22-qwen3-tts-backend.md`、`docs/27-dsh-integration-and-local-tts.md`、`tools/mock-gateway/coopanion_tts.py`
- coopanion 音色包格式：`E:\MC\gpt\coopanion-soft-voice\docs\VOICE_PACKS.md`、`docs\SPEECH_ONLY.md`、`src\coopanion_soft_voice\config.py`

## 7. 第 2 步实测结果（2026-12-25，PC ZipVoice 零样本试听）

**TL;DR：跑通。** sherpa-onnx 2.0.4（Python 3.12.10，CPU，不占 GPU）用 `soft-child-design-2.wav` 参考音频 + 对应参考文本合成 2 句均成功；PC 上 num_threads=2 的 RTF **1.34–1.60**，num_threads=4 的 RTF **1.21–1.35**，模型加载 3.15 s。输出是正常非静音的 24 kHz PCM16（RMS 0.094–0.105，峰值 0.56–0.68；参考 0.080/0.486）；中位基频 338–348 Hz（2 线程）/ 290–324 Hz（4 线程），参考 328.8 Hz。**音色/自然度需人耳判断**（A/B 页见下）。

### 7.1 环境、网络与下载

- 环境：`E:\肥鱼不乐园\tts-train\venv-sherpa`（`E:\Python312\python.exe`，Python 3.12.10）；`sherpa-onnx==2.0.4` + `sherpa-onnx-core==2.0.4`；补装 `soundfile 0.14.0`（官方示例需要）与 `vosk 0.3.45`（仅 ASR 抽检）。pip cache/TMP 均指向 E 盘（C 盘仅剩 3.2 GB）。
- 网络：本机直连 `github.com` / GitHub Release 很不稳定（0–0.07 MB/s，反复 `Connection reset` / 端口超时），`raw.githubusercontent.com` 与 GitHub API 也偶发 reset。**最终用 `gh-proxy.com` 前缀 + 8 并发 2 MiB Range 分片脚本**（`tts-train\downloads\download_chunked.py`，分片落盘可续传）完成下载，总共约 39 分钟（含重试）。huggingface.co 直连超时；hf-mirror 可用但没有该发布包镜像；ModelScope 也无此模型。
- 示例脚本：`python-api-examples/offline-tts.py`（master，13,850 B，sha256 `8cfe7dae…68bc`）**不含 ZipVoice 参数**（`--help` 只有 vits/matcha/kokoro/kitten），不能用作第 4.2 节原命令；改用 `python-api-examples/zipvoice-tts.py`（3,723 B，sha256 `3b1b7255…2946f`，GitHub API contents 获取）并按同结构写了 `tts-train\run_zipvoice_test.py`。
- 模型文件与校验（与 GitHub API 返回的官方 asset `digest` 一致）：

| 文件 | 字节 | sha256 |
|---|---:|---|
| `downloads\zipvoice.tar.bz2` | 109,162,785 | `77219c8b40f4ee8d73a7f902305ff6c1128ef9b54461c41b4ca6ed890b6c2803` |
| `downloads\vocos_24khz.onnx` | 54,157,409 | `bcb3b970e384161c4d634f0bb9e999ff1c471b34c9bc0b1049a5014065ed3cc0` |
| `downloads\lexicon-en-us.txt` | 6,305,773 | `8b67ae549a465eee78f92ecb74644ad90c3c58ce65f19c68baf85878a10ef73a` |
| 解压后 `encoder.int8.onnx` | 5,570,211 | `f2de9a761a85e5ddd125dee6e05bad1c7ee92c11b83b4d775dab216a6aa41379` |
| 解压后 `decoder.int8.onnx` | 124,657,100 | `3cc2e08a96610d7ea1b227398e97cdbbe0414499741d3aec0b8113db2a2ab251` |
| 解压后 `tokens.txt` | 2,570 | `ce98c1afc5f7a20c2484dffdd68a1fff0a4a2cc707328833750c4476c37cdbda` |
| 解压后 `lexicon.txt` | 1,727,147 | `c94b049d970e971acdc2a7e5e7b23ca594222a9d640e417c711f2ad1e7bb7d46` |

- 中文路径坑：为绕开 C++/libsndfile 的 ANSI 路径风险，创建了 ASCII junction `E:\tts-train-link` → `E:\肥鱼不乐园\tts-train`，runner 通过 junction 访问模型并写 WAV；物理文件仍在 `E:\肥鱼不乐园\tts-train`。该 junction 需保留（或以后把模型移到纯 ASCII 路径）。

### 7.2 实际命令

```powershell
# venv + 依赖
E:\Python312\python.exe -m venv E:\肥鱼不乐园\tts-train\venv-sherpa
E:\肥鱼不乐园\tts-train\venv-sherpa\Scripts\python.exe -m pip install --cache-dir E:\肥鱼不乐园\tts-train\pip-cache sherpa-onnx==2.0.4 soundfile vosk

# 主测试（2 线程、两句；同一进程内再加一次 warm repeat）
cd E:\tts-train-link
E:\tts-train-link\venv-sherpa\Scripts\python.exe run_zipvoice_test.py

# 4 线程速度对照
E:\tts-train-link\venv-sherpa\Scripts\python.exe bench_zipvoice_4threads.py

# F0 / Vosk ASR 抽检
E:\tts-train-link\venv-sherpa\Scripts\python.exe analyze_outputs.py
```

runner 核心配置（与官方 `zipvoice-tts.py` 一致）：`OfflineTtsZipvoiceModelConfig(tokens=…/tokens.txt, encoder=…/encoder.int8.onnx, decoder=…/decoder.int8.onnx, lexicon="…/lexicon.txt,…/lexicon-en-us.txt", vocoder=…/vocos_24khz.onnx)`；`OfflineTtsModelConfig(num_threads=2, provider="cpu")`；`GenerationConfig(num_steps=4, reference_audio=<soft-child wav>, reference_sample_rate=24000, reference_text="今天也辛苦啦，先休息一小会儿，我会乖乖等你。", extra["min_char_in_sentence"]="30")`。

### 7.3 结果

| 输出文件（`E:\肥鱼不乐园\tts-train\`） | 文本 | 音频 s | 生成 s | RTF | 字节 | 说明 |
|---|---|---:|---:|---:|---:|---|
| `zipvoice-softchild-test.wav` | 今天也辛苦啦，先休息一小会儿，我会乖乖等你。 | 3.595 | 5.756 | 1.601 | 172,610 | 2 线程，首句 |
| `zipvoice-softchild-test-2.wav` | 我在呢，你想聊什么都可以，我们慢慢来。 | 3.021 | 4.061 | 1.344 | 145,030 | 2 线程，新句 |
| （warm repeat，未另存） | 同上 | 2.738 | 3.959 | 1.446 | — | 2 线程，同进程重复 |
| `zipvoice-softchild-test-4t-1.wav` | 参考句 | 3.461 | 4.671 | 1.350 | 166,154 | 4 线程 |
| `zipvoice-softchild-test-4t-2.wav` | 新句 | 2.779 | 3.353 | 1.207 | 133,440 | 4 线程 |

- 模型加载：3.152 s（2 线程）/ 3.149 s（4 线程），仅计 `OfflineTts()` 构造时间（不含 Python 启动）。
- 音频属性：24 kHz / 单声道 / PCM16；RMS 0.094–0.105、峰值 0.56–0.68（非静音、无削波）；中位基频 338–348 Hz（2 线程）/ 290–324 Hz（4 线程），参考 328.8 Hz。**这些只说明生成了正常语速的女声，不代表音色/自然度达标。**
- Vosk 小模型 ASR（仅抽检）：参考句输出被识别为「今天 也 辛苦 啦 行星 心想 话 我 会 乖乖 等」；新句为「我 在 吗 你 想 聊 什么 都 可以 我们 妈妈 来」；原参考音频本身也被识别为「今天 辛苦 啦 先 休息 一 想 话 我 会 乖乖 等 呢」。小模型对参考亦有错字，**ASR 结果不能直接当 TTS 质量结论**。
- 完整日志：`logs\zipvoice-test.log`、`logs\zipvoice-test-results.json`、`logs\zipvoice-test-4threads.log`、`logs\zipvoice-analysis.log`；测试脚本：`run_zipvoice_test.py`、`bench_zipvoice_4threads.py`、`analyze_outputs.py`、`downloads\download_chunked.py`。
- 试听页：`E:\肥鱼不乐园\tts-train\zipvoice-listening.html`（参考音频 + 4 个输出，浏览器打开即可 A/B）。原始参考也复制为同目录 `reference-soft-child-design-2.wav`（sha 不变，仅方便同页播放）。

### 7.4 是否值得做手表 ZipVoice TTS service？

- 16 逻辑核 AMD 台式 CPU、仅 2–4 线程，ZipVoice int8 + 4 步的 RTF 已是 1.21–1.60；官方社区在 Pixel 10 Pro（arm64，CPU-only）报 RTF≈1.0（issue #3439）。手表是 **armeabi-v7a 32 位、5×Cortex-A78 ~1.6 GHz、2GB RAM**，且只能用 32 位 ONNX Runtime；据此**预计 RTF 3–8+**（粗略估算，非实测），即 3 秒回复要合成 10–25 秒，**大概率达不到对话级体验**。另有常驻内存压力：模型解压约 190MB（decoder 124.7MB + vocab 54.2MB + encoder 5.6MB + 词典），外加参考音频编码。
- **建议**：
  1. **先人工试听** `zipvoice-listening.html`（1 分钟）。只有 ZipVoice 克隆的听感明显优于现有 xiao_ya 时，才值得往下做；若一般，直接走 4.1 的预编译 APK 换音色。
  2. 若听感好：**先做最小手表可行性验证，不要先花 1–2 人日做完整 TTS service**。需要 Android SDK（装 E 盘）、sherpa-onnx 2.0.4 的 32 位 AAR 与 ZipVoice 模型；记录冷加载、2–4 线程 RTF、RSS、连续多句稳定性。建议阈值：RTF ≤ 2 且内存增量 ≤ 200MB；不达标就放弃。
  3. 官方 TTS Engine 2.0.4 仍不支持 ZipVoice（issue #3439 未合并）；上表必须自建 TextToSpeechService 或改 watch-app（后者需 lead 另行决定）。

## 附：本轮没有做、留给 lead 的验证项

1. 真机记录当前 xiao_ya 的基线（首响、RTF、RSS）；下载并试听 theresa 等 APK（4.1）。
2. ~~PC 跑通 ZipVoice 试听（4.2），判断音色是否值得走 B3。~~ **2026-12-25 已完成，见第 7 节**；下一步只剩人工听感判断 + 手表最小性能验证。
3. 如果考虑训练：确认 `piper-tts[train,zh]==1.9.2` 在 E 盘 venv 的安装、CUDA 可用性、以及 eSpeak/pinyin 前端与 sherpa-onnx 2.0.4 的一致性；先 0.9h 数据小步试。
4. 确认 Android SDK/NDK 是否安装到 E 盘（若走 B3），以及 32 位 ZipVoice 的实测 RTF/RSS。
