# 28 本地 KWS 语音唤醒（sherpa-onnx）：可行性与集成设计

日期：2026-12-25。对象：Galaxy Watch 7 SM-L310（外版，Android 16 / SDK 36，仅 **armeabi-v7a** 32 位用户空间，
480x480，2GB RAM）。工程：`watch-app`，包名 `com.scarlet.watchagent`，Gradle 8.8 / AGP 8.6.1 / Kotlin 2.0.21 /
compileSdk 35 / minSdk 34 / JDK 17，Wear Compose 1.4.0。

本文档不修改 `watch-app/app/src/main` 现有文件；所有结论标注了来源（文档 / 实测 / 估算 / 未验证）。

---

## 0. 结论摘要（TL;DR）

| 项目 | 结论 |
|---|---|
| 可行性 | **可行**。sherpa-onnx 2.0.4 AAR 实测内含 `jni/armeabi-v7a/` 四个 `.so`（32-bit ARM、16KB 页对齐），Kotlin API `com.k2fsa.sherpa.onnx.KeywordSpotter` 完整存在。 |
| 推荐模型 | `sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01` **int8**（纯中文，ppinyin，encoder+decoder+joiner 共 **5.05 MB**，模型文件已下到本机并逐文件 sha256 验证、主机端 3/3 测试音频触发）。 |
| 备选模型 | `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20` int8（中英，phone+ppinyin，共 **5.45 MB**；本机缺 `en.phone` 与 `test_wavs`，中文关键词可用，英文关键词需补 `en.phone`）。 |
| 引擎依赖 | `E:\肥鱼不乐园\kws-models\sherpa-onnx-2.0.4.aar`（58.7 MB）→ 复制到 `watch-app/app/libs/`，Gradle `implementation(files("libs/sherpa-onnx-2.0.4.aar"))`；**必须加 `abiFilters += "armeabi-v7a"`**，否则会把四个 ABI 共约 142MB 的 `.so` 全打进 APK。 |
| 模型部署 | AAR 实测 `KeywordSpotter` 只有 `(AssetManager, KeywordSpotterConfig)` 构造，**模型必须放 `app/src/main/assets/kws/wenetspeech/`**（APK 增量约 5.3 MB；若 `noCompress onnx` 则不压缩）。 |
| 常驻方式 | 新增独立 `WakeWordService`（`foregroundServiceType="microphone"`），与现有 `AgentConnectionService`（`specialUse`）并存。**只能由可见的 `MainActivity` 启动**；重启/被杀后不能自恢复（Android 14+ 规则），要用户重新打开 App。 |
| 耗电 | 属于 Wear OS 官方定义的"高影响"级别（持续 CPU + 麦克风）。**未在 SM-L310 上实测**，预计会明显缩短续航（可能从 1.5–2 天降到不足 1 天）；必须做真机 `batterystats` 实测，并默认设为用户手动开启。 |
| 集成难度 | **中等**：KWS 推理本身约 100 行代码（半天）；主要成本在 microphone FGS 生命周期、与 `VoiceController` 的麦克风/状态协调、以及耗电与误唤醒调参（约 1–2 天）。 |
| 推荐触发链路 | 阶段 1（低风险）：唤醒 → 服务释放麦克风并更新通知/振动 → UI 可见时由 `WakeWordBus` 自动 `voice.start()`；UI 不可见时先提示（通知/亮屏），用户点按后在 `MainActivity` 自动开始录音。阶段 2 才把录音/上传下沉到服务，实现灭屏免手操作。 |

---

## 1. 候选模型对比

官方 KWS 文档：<https://k2-fsa.github.io/sherpa/onnx/kws/index.html>，
预训练模型：<https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html>。

KWS 是"开放词表"的：模型是一个极小的流式 transducer（zipformer），靠 `keywords.txt`
（token 序列 + 可选 `:boosting`、`#threshold`）限制只解码给定唤醒词，**不需要重新训练**。

### 1.1 对比表

| | **wenetspeech 3.3M（推荐）** | **zh-en 3M 2025-12-20（备选）** | gigaspeech 3.3M（不推荐） |
|---|---|---|---|
| 语言 | 中文 | 中文 + 英文 | 英文 |
| 建模单元 | pinyin（声母+韵母，ppinyin） | 英文 CMU phone + 中文 ppinyin（`phone+ppinyin`） | BPE |
| 文件（int8） | encoder 4,807,159 / decoder 181,025 / joiner 65,208 / tokens 1,627 | encoder 4,599,656 / decoder(fp32) 759,829 / joiner int8 86,629 / tokens 1,928 | 约 4.6M+0.16M+0.27M |
| 合计 | **5.05 MB** | **5.45 MB** | ~5 MB |
| 下载源（本次实际用） | ModelScope 官方仓库（带 sha256） | hf-mirror 第三方镜像（`mwalikokelvo`，缺 `en.phone`/`test_wavs`） | 未下载 |
| 关键词文件 | 官方 `keywords.txt` 8 个示例 + 本项目 `keywords_watchagent.txt` | 仅本项目 `keywords_watchagent.txt`（拼音中文） | — |
| 官方测试 wav | 已下 `test_wavs/{3,4,5}.wav`，主机端 3/3 触发 | 无 | — |
| 关键词生成 | `sherpa-onnx-cli text2token --tokens-type ppinyin` | `--tokens-type phone+ppinyin --lexicon en.phone`（英文需 `en.phone`，本机缺） | `--tokens-type bpe --bpe-model` |
| 结论 | **首选**：纯中文、文件最全、已完整验证 | 需要中英混合唤醒词时选；先用中文词可工作 | 不需要 |

官方示例的 `keywords.txt`（wenetspeech）格式（每行 `token ... @原文`，token 与 `@` 之间可以有
`:boost` 和 `#threshold`，注意 `:`/`#` 与数字之间不能有空格）：

```
n ǐ h ǎo j ūn g ē @你好军哥
d àn g ē d àn g ē @蛋哥蛋哥
x iǎo ài t óng x ué @小爱同学
```

本项目定制文件（两个模型目录各一份，内容相同，已校验全部 token 存在于各自 `tokens.txt`）：

`E:\肥鱼不乐园\kws-models\sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01\keywords_watchagent.txt`

```
n ǐ h ǎo x iǎo zh ì @你好小智
x iǎo zh ì x iǎo zh ì @小智小智
n ǐ h ǎo f éi y ú @你好肥鱼
```

> 调参提示：`keywordsScore`（默认 1.5）越大越容易触发、误唤醒越多；`keywordsThreshold`（默认 0.25）
> 越小越容易触发。per-keyword 覆盖写法：`n ǐ h ǎo x iǎo zh ì :2.0 #0.30 @你好小智`。
> 先把三个词都留作候选，用真机环境噪声实测后再删/调。

自定义关键词时的 `text2token` 用法（来自官方文档；本机没有 `sherpa-onnx-cli`，所以本次是手写并逐 token 校验）：

```bash
sherpa-onnx-cli text2token \
  --tokens sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01/tokens.txt \
  --tokens-type ppinyin \
  keywords_raw.txt keywords.txt
```

zh-en 模型（若用英文词）：

```bash
sherpa-onnx-cli text2token \
  --tokens sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20/tokens.txt \
  --tokens-type phone+ppinyin \
  --lexicon sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20/en.phone \
  keywords_raw.txt keywords.txt
```

`keywords_raw.txt` 每行 `原文 @显示名`，英文原文不能含空格（用 `_`）。

---

## 2. 下载路径与验证

完整记录见 `E:\肥鱼不乐园\kws-models\VERIFY.md`，可复跑校验脚本：

```bash
python E:/肥鱼不乐园/kws-models/verify_kws.py     # 文件大小/sha256/关键词 token/AAR 结构，最后一次 ALL CHECKS PASSED
python E:/肥鱼不乐园/kws-models/test_kws_host.py   # 主机端 sherpa-onnx 2.0.4 推理测试，3/3 wavs triggered
```

### 2.1 本机文件（都在 git 仓库外）

```
E:\肥鱼不乐园\kws-models\
├─ sherpa-onnx-2.0.4.aar                               58,720,237 B
│    sha256 af2f5401ab54a16d706b83d8cc10faf6c68afe33a03123b72eac4519687f0866
├─ sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01\
│    encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx   4,807,159 B
│    decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx   181,025 B
│    joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx   65,208 B
│    tokens.txt  1,627 B；keywords.txt 286 B；keywords_raw.txt 101 B
│    keywords_watchagent.txt（本项目）；test_wavs\（3 个 wav + test_keywords.txt）
├─ sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20\
│    encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx   4,599,656 B
│    decoder-epoch-13-avg-2-chunk-16-left-64.onnx         759,829 B
│    joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx      86,629 B
│    tokens.txt 1,928 B；LICENSE；keywords_watchagent.txt（本项目）
├─ verify_kws.py / test_kws_host.py / VERIFY.md
└─ _py\（隔离安装的 sherpa-onnx 2.0.4 Python 包，仅验证用，可删）
```

逐文件 sha256 表见 `VERIFY.md`。

### 2.2 下载过程中的坑（失败 URL 与替代）

| 尝试 | 结果 |
|---|---|
| GitHub Releases 直连：`https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.tar.bz2` | 本机对 github.com 连接间歇性超时；通的一次 ~50 KB/s，下到 8.99MB / 32.89MB 超时；`curl -C -` 续传无进展。**未拿到完整 tar**。 |
| `https://hf-mirror.com/csukuangfj/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20/...` | 404（该模型无官方 HF 仓库） |
| hf-mirror `moeru-ai/sherpa-onnx-kws-zipformer-{zh-en,wenetspeech}...` | 仓库里只有 wasm 打包文件（`install/bin/wasm/preload.data`），不是 ONNX 模型 |
| hf-mirror `MigoXV/icefall-kws-zipformer-zh-en-3M-2025-12-20` | 只有 icefall 训练权重（`model.safetensors`）与 `tokens.txt`，无解码用 ONNX |
| ModelScope 搜 zh-en 模型（`csukuangfj`/`pkufool`/`k2-fsa`） | `record not found` |
| **替代①** ModelScope `pkufool/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01` | **成功**，且 API 给出每个文件的 `Sha256`/`Size`（本次 sha256 比对用这个）；下载约 12 MB/s |
| **替代②** hf-mirror `mwalikokelvo/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20/kevo-wake-model/` | **成功**拿到 encoder int8 / decoder fp32 / joiner int8 / tokens；**缺 `en.phone`**（3.2MB，英文关键词转换需要）与 `test_wavs` |
| **替代③** hf-mirror 官方 HF 仓库 `csukuangfj2/sherpa-onnx-libs`（CI 自动推送） | **成功**拿到 `android/aar/sherpa-onnx-2.0.4.aar`（见下） |

### 2.3 AAR 实测确认（解决"32 位 armeabi-v7a 能不能用"）

1. **ABI**：`sherpa-onnx-2.0.4.aar` 内有
   `jni/arm64-v8a`、`jni/armeabi-v7a`、`jni/x86`、`jni/x86_64`，每个 4 个 `.so`：
   `libonnxruntime.so`、`libsherpa-onnx-c-api.so`、`libsherpa-onnx-cxx-api.so`、`libsherpa-onnx-jni.so`。
2. **v7a 文件大小**：libonnxruntime 15,359,592；c-api 4,778,492；cxx-api 993,852；jni 5,062,524。
3. **ELF 架构**：v7a 的 `.so` 均为 ELFCLASS32、e_machine=40（EM_ARM）→ 可在 SM-L310 的 32 位用户空间加载。
4. **16KB 页对齐**：所有 `.so` 的 PT_LOAD `p_align=16384`（满足 Android 15+ 16KB page size 要求）。
5. **Kotlin API**：`classes.jar` 里有 `com.k2fsa.sherpa.onnx.KeywordSpotter`、`KeywordSpotterConfig`、
   `OnlineStream`、`FeatureConfig`、`OnlineModelConfig`、`OnlineTransducerModelConfig`；
   Kotlin metadata `mv={1,7,0}`（Kotlin 2.0.21 编译器能读旧 metadata）。
6. **关键限制**：2.0.4 这份 AAR 的 `KeywordSpotter` **只有一个公开构造**
   `KeywordSpotter(AssetManager, KeywordSpotterConfig)`（`javap` 实测）。GitHub master 源码里
   `assetManager: AssetManager? = null` 的版本在 AAR 里不是同样形态。→ **模型文件只能放 `assets/`**，
   没有"从文件路径加载"的构造。
7. **API 形状**（`javap`）：

```kotlin
KeywordSpotterConfig(
    featConfig: FeatureConfig,            // FeatureConfig(sampleRate, featureDim, dither)
    modelConfig: OnlineModelConfig,
    maxActivePaths: Int = 4,
    keywordsFile: String = "keywords.txt",
    keywordsScore: Float = 1.5f,
    keywordsThreshold: Float = 0.25f,
    numTrailingBlanks: Int = 2,
)
OnlineModelConfig(
    transducer: OnlineTransducerModelConfig, // encoder, decoder, joiner（相对 assets 的路径）
    tokens: String, numThreads: Int, debug: Boolean,
    provider: String, modelType: String, modelingUnit: String, bpeVocab: String, ...
)
OnlineStream.acceptWaveform(samples: FloatArray, sampleRate: Int)   // 仅 float 重载
KeywordSpotter.createStream(keywords: String = ""): OnlineStream
KeywordSpotter.isReady(stream) / decode(stream) / getResult(stream): KeywordSpotterResult / reset(stream) / release()
KeywordSpotterResult(keyword: String, tokens: Array<String>, timestamps: FloatArray)
```

8. **AAR 来源差异提醒**：GitHub Release v2.0.4 页面标注的 AAR 是 55.4MB、sha256 `1a0408dd...`；
   HF 镜像上的这份是 58,720,237 B、sha256 `af2f5401...`（同一个 2.0.4 tag，但产物不同）。
   本文档结论基于 HF 这份；如果主代理重新从 GitHub Release 下载，应先重跑一次类似检查。
   另外 AAR 四个 ABI 的 `.so` 未压缩合计约 **142 MB**，Android 默认会全部打包 → 必须 `abiFilters`（见 §5.1）。

### 2.4 模型加载与主机端推理验证

- 主机端用 `pip install --target E:\肥鱼不乐园\kws-models\_py sherpa-onnx==2.0.4`，加载 wenetspeech int8
  三件套 + 官方 `test_keywords.txt` 跑 `4.wav / 5.wav / 3.wav`：分别识别出 `蒋友伯/女儿`、
  `周望军/落实`、`文森特卡索/法国`，**3/3 触发**。说明模型、tokens、keywords 文件三者匹配，
  int8 模型可加载推理（ONNX 文件本身没有损坏）。
- 注意：ONNX 文件在 x64 上跑通只是"数据完整"证据；**32 位 ARM 上的真实 RTF/耗时必须在手表上测**。

---

## 3. 总体架构

```
MainActivity（用户可见时）
  ├─ AgentConnectionService (specialUse FGS, 通知 id 1001) —— 现有，不改
  └─ WakeWordService (microphone FGS, 通知 id 1002) —— 新增
        ├─ AudioRecord 16kHz mono PCM16（VOICE_RECOGNITION 源）
        ├─ KwsEngine：KeywordSpotter + OnlineStream，每 100ms 喂一次
        ├─ 命中 → WakeWordBus.emit(keyword) + 释放 AudioRecord（让给 VoiceController）
        │          + 通知/OngoingActivity 更新为"已唤醒" + 振动
        └─ 语音回合结束（WakeWordBus.voiceActive == false）后重新打开麦克风
AgentApp（Compose）
  ├─ 收集 WakeWordBus.events → 当前可见且在会话详情时 voice.start(currentSessionId)
  ├─ voice 状态回调里更新 WakeWordBus.voiceActive = (phase != IDLE)
  └─ 设置页："语音唤醒"开关（仅可见 Activity 中启动/停止 WakeWordService）
```

**为什么用独立的 microphone 服务而不是塞进 `AgentConnectionService`**：
- `AgentConnectionService` 的 `specialUse` 保活从 App 启动就要一直存在；而麦克风常驻应该由用户显式开启、可单独关闭。
- 两个 FGS 类型可以并存；Android 对每个服务单独校验类型权限。缺点只是通知栏多一条（OngoingActivity 只挂 KWS 这条）。
- 如果把 `specialUse|microphone` 合进一个服务，则每次启动都要满足 microphone 的"可见 Activity"前提，会牵连现有的连接保活逻辑；不建议本轮合并。

---

## 4. Wear OS / Android 14+ 平台约束（必须遵守）

依据（官方中文文档）：
[前台服务类型](https://developer.android.google.cn/develop/background-work/services/fgs/service-types)、
[针对从后台启动前台服务的限制](https://developer.android.google.cn/develop/background-work/services/fgs/restrictions-bg-start)、
[显示正在进行的活动（OngoingActivity）](https://developer.android.google.cn/training/wearables/notifications/ongoing-activity)、
[节省电量和电量](https://developer.android.google.cn/training/wearables/apps/power)。

### 4.1 microphone 前台服务

- Manifest：`android:foregroundServiceType="microphone"`，并新增
  `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />`
  （`FOREGROUND_SERVICE`、`RECORD_AUDIO` 项目已有）。
- `startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)`（minSdk 34 必须传 type）。
- 运行时前提：`RECORD_AUDIO` 已授予。未授予时创建服务会抛 `SecurityException`。

### 4.2 "仅在使用时"权限带来的启动限制（Android 14+）

官方原文要点：`RECORD_AUDIO` 受"仅在使用时"限制；应用在后台时创建 `microphone` FGS 会因
"当前没有权限"抛 `SecurityException`；`checkSelfPermission` 也绕不过。
**因此必须在有可见 Activity 时调用 `startForegroundService()`**（`MainActivity.onCreate/onStart/onResume`
或用户在设置页点开关时）。不能从 `BOOT_COMPLETED`、表盘复杂功能、`AlarmManager`、`WorkManager`
等后台入口启动。豁免情形（系统组件、通知交互、其他可见 App 的 PendingIntent 等）不适用于开机自启场景。

推论（设计硬约束）：
- **App 重启/进程被杀后，KWS 不会自己恢复**；用户再次打开 App 才会重新启动服务。
- 服务 `onStartCommand` 返回 `START_NOT_STICKY`，避免系统在后台重建服务时拿不到麦克风。
- 服务运行中若用户全局关闭了麦克风（Android 12+ 隐私开关），`AudioRecord.read` 可能返回静音/0，
  服务无法自愈；界面上应提示"系统麦克风已关闭"。

### 4.3 Doze / 唤醒锁 / 音频焦点

- 前台服务在 Doze 下仍运行，但麦克风采集本身让音频外设/CPU 保持活跃：**不需要额外 `PARTIAL_WAKE_LOCK`**，
  加了只会更耗电（Wear OS 功耗指南把"保持唤醒锁定"列为中等影响、建议避免）。
- 录音不需要请求 AudioFocus（AudioFocus 是播放侧概念）。**冲突来自播放**：
  - `LocalTts` 用 `USAGE_ASSISTANT` 播报（系统 TTS 引擎） → 会被手表自己的麦克风听到，**必须在这期间暂停 KWS**，
    否则 TTS 刚念出"你好小智"就会自触发。方案：`WakeWordBus.voiceActive` 在 `VoicePhase != IDLE` 时置 true，
    KWS 循环检测后停止采集；或更简单——命中后直接释放麦克风，等语音回合结束（`IDLE`）再重新打开。
  - 与现有 `VoiceController` 的 `AudioRecord` 竞争：同一进程两个 `AudioRecord` 同时录音不可靠。
    所以唤醒时 KWS **先停掉并释放 AudioRecord**，再让 `VoiceController.start()` 打开自己的录音。
  - 系统来电/其他助手占用麦克风时 `AudioRecord` 可能初始化失败或读到空数据：循环重试即可。
- 麦克风源：建议 `MediaRecorder.AudioSource.VOICE_RECOGNITION`（与现有 `VoiceController` 一致，不启用 AEC）；
  若发现 TTS 残留自触发，可改为 `VOICE_COMMUNICATION` 并依赖系统 AEC（需实测）。
- 采样：固定 **16 kHz、单声道、PCM16**；sherpa-onnx 特征为 80 维 fbank。
  每 100 ms 送 1600 samples（`ShortArray(1600)` → `FloatArray` 归一化到 [-1,1]）。

### 4.4 Wear OS 7 的 OngoingActivity（长期任务可见性）

官方文档（中文版原文）："从 Wear OS 7 开始，解决方案是将持续性通知与 `OngoingActivity` 或
实时动态通知配对……对于可能持续超过一分钟的体验……使用持续性活动或实时动态通知"，
并注明这是 Wear OS 应用质量指南 **WO-V4** 的要求。持续监听的唤醒服务属于长期活动，
建议通知使用 `setOngoing(true)` + `OngoingActivity.Builder(context, NOTIFICATION_ID, builder)`
（`setStaticIcon` / `setAnimatedIcon` / `setTouchIntent`）→ `build().apply(context)` → `startForeground(...)`。
依赖：`implementation("androidx.wear:wear-ongoing:1.1.1")`。官方示例还要求
`androidx.core:core:1.20.0`，但本项目 compileSdk 35，core 1.20.0 可能要求更高 compileSdk；
建议先只加 `wear-ongoing:1.1.1`，沿用现有传递进来的 `androidx.core:core`，编译报缺失再加 `core-ktx`（如 1.15.0）并验证。
**如果 OngoingActivity 依赖编译出问题，可以去掉它**：常驻通知本身仍能工作，只是不满足 WO-V4（表盘不显示活动图标）。

---

## 5. 集成设计

### 5.1 Gradle 改动（`watch-app/app/build.gradle.kts`）

```kotlin
android {
    defaultConfig {
        // 关键：AAR 自带 4 个 ABI，不裁剪会把 ~142MB .so 全打进 APK（手表只需要 32 位 v7a）
        ndk {
            abiFilters += "armeabi-v7a"
        }
    }
    // 可选：让 onnx 不压缩，AssetManager 走 mmap 直接读，首次加载更快（APK 会大 ~5MB）
    androidResources {
        noCompress += "onnx"
    }
}

dependencies {
    // 把 E:\肥鱼不乐园\kws-models\sherpa-onnx-2.0.4.aar 复制到 watch-app/app/libs/
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // 可选（Wear OS 7 OngoingActivity，见 §4.4）
    implementation("androidx.wear:wear-ongoing:1.1.1")
}
```

把模型复制到：

```
watch-app/app/src/main/assets/kws/wenetspeech/
    encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx
    decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx
    joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx
    tokens.txt
    keywords_watchagent.txt
```

> 注意：AGP 8 的 `androidResources` 块与 `defaultConfig.ndk.abiFilters` 在 Kotlin DSL 中写法如上；
> 如果 AGP 报 `noCompress` 语法错误，改为 `androidResources { noCompress += listOf("onnx") }`。
> 加入 AAR 后请先只做 `./gradlew :app:assembleDebug` 验证一次（不写业务代码），
> 确认 AAR 与 Kotlin 2.0.21/AGP 8.6.1 的兼容性，再继续第 5.3 节。

### 5.2 Manifest（`watch-app/app/src/main/AndroidManifest.xml`）

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />

<service
    android:name=".service.WakeWordService"
    android:exported="false"
    android:foregroundServiceType="microphone" />
```

其余权限（`RECORD_AUDIO`、`FOREGROUND_SERVICE`、`POST_NOTIFICATIONS`）已存在，不用重复加。

### 5.3 Kotlin 代码

#### 5.3.1 `voice/WakeWordBus.kt`（进程内事件 + 语音回合状态）

```kotlin
package com.scarlet.watchagent.voice

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Process-wide bridge between WakeWordService and the Compose UI. */
object WakeWordBus {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val events = _events.asSharedFlow()

    /** True while the voice turn (RECORDING/WAITING/PLAYING) owns the microphone. */
    @Volatile
    var voiceActive: Boolean = false

    fun emit(keyword: String) {
        _events.tryEmit(keyword)
    }
}
```

#### 5.3.2 `voice/KwsEngine.kt`（sherpa-onnx 2.0.4 封装）

```kotlin
package com.scarlet.watchagent.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Wraps sherpa-onnx KeywordSpotter (AAR 2.0.4).
 * Files are read from assets/kws/wenetspeech because the AAR only exposes
 * KeywordSpotter(AssetManager, KeywordSpotterConfig).
 */
class KwsEngine(context: Context) {
    private val assets = context.applicationContext.assets
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null

    fun init() {
        val dir = "kws/wenetspeech"
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0f),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$dir/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "$dir/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    joiner = "$dir/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                ),
                tokens = "$dir/tokens.txt",
                numThreads = 1,
                debug = false,
                modelType = "zipformer2",   // 与官方 Kotlin KWS demo 一致
            ),
            keywordsFile = "$dir/keywords_watchagent.txt",
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
            maxActivePaths = 4,
            numTrailingBlanks = 2,
        )
        val k = KeywordSpotter(assetManager = assets, config = config)
        spotter = k
        stream = k.createStream()
    }

    /**
     * Feed 100 ms of 16 kHz mono PCM16. Returns the matched keyword (non-blank)
     * and resets the stream, or null when nothing matched.
     */
    fun accept(pcm16: ShortArray, samples: Int): String? {
        val k = spotter ?: return null
        val s = stream ?: return null
        val f = FloatArray(samples) { pcm16[it] / 32768.0f }
        s.acceptWaveform(f, SAMPLE_RATE)
        while (k.isReady(s)) {
            k.decode(s)
            val r = k.getResult(s)
            if (r.keyword.isNotBlank()) {
                k.reset(s)
                return r.keyword
            }
        }
        return null
    }

    fun release() {
        try { stream?.release() } catch (_: Exception) {}
        stream = null
        try { spotter?.release() } catch (_: Exception) {}
        spotter = null
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}
```

> 若编译报 `OnlineModelConfig` 没有命名参数 `modelType`（不同 AAR 小版本字段名可能变化），
> 用 `javap` 查看实际字段后按位置传参，或删掉 `modelType`（C++ 侧 KWS 测试不要求它；官方 Kotlin demo 设为了 "zipformer2"）。
> `KeywordSpotterResult` 在 2.0.4 里为 `keyword: String`、`tokens: Array<String>`、`timestamps: FloatArray`。

#### 5.3.3 `service/WakeWordService.kt`（microphone FGS + 循环推理）

```kotlin
package com.scarlet.watchagent.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R
import com.scarlet.watchagent.voice.KwsEngine
import com.scarlet.watchagent.voice.WakeWordBus

/**
 * Always-on local KWS. START ONLY FROM A VISIBLE ACTIVITY (Android 14+ rule:
 * microphone FGS cannot be started from the background). Returns START_NOT_STICKY
 * so the system never restarts it without a visible Activity.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "语音唤醒", NotificationManager.IMPORTANCE_LOW).apply {
                description = "本地唤醒词监听（麦克风常驻）"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground("正在加载唤醒模型…")
        if (!running) {
            running = true
            worker = Thread({ listenLoop() }, "kws-listener").also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun listenLoop() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO not granted; stop")
            stopSelf()
            return
        }
        val engine = KwsEngine(this)
        try {
            engine.init()
        } catch (t: Throwable) {
            Log.e(TAG, "KwsEngine init failed", t)
            stopSelf()
            return
        }
        val buf = ShortArray(1600) // 100 ms @ 16 kHz
        var cooldownUntil = 0L
        try {
            while (running) {
                // Do not open the mic while a voice turn owns it (VoiceController / TTS playback).
                if (WakeWordBus.voiceActive || System.currentTimeMillis() < cooldownUntil) {
                    Thread.sleep(150)
                    continue
                }
                val recorder = openRecorder()
                if (recorder == null) {
                    Thread.sleep(1000)
                    continue
                }
                updateNotification("正在监听唤醒词…")
                var hit: String? = null
                try {
                    recorder.startRecording()
                    while (running && !WakeWordBus.voiceActive) {
                        val n = recorder.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        val k = engine.accept(buf, n)
                        if (k != null) {
                            hit = k
                            break
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "listen loop error: ${t.message}")
                    Thread.sleep(500)
                } finally {
                    try { recorder.stop() } catch (_: Exception) {}
                    try { recorder.release() } catch (_: Exception) {}
                }
                if (hit != null) {
                    Log.i(TAG, "wake word: $hit")
                    WakeWordBus.emit(hit)          // UI 可见时 AgentApp 会自动 voice.start()
                    vibrate()
                    updateNotification("已唤醒：$hit")
                    cooldownUntil = System.currentTimeMillis() + COOLDOWN_MS
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            engine.release()
        }
    }

    private fun openRecorder(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(
            KwsEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                KwsEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min * 2, 6400),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "AudioRecord create failed: ${t.message}")
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return null
        }
        return rec
    }

    private fun vibrate() {
        try {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("语音唤醒")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
        // Wear OS 7: OngoingActivity pairing for long-running activities (WO-V4).
        try {
            OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_launcher)
                .setTouchIntent(open)
                .build()
                .apply(applicationContext)
        } catch (t: Throwable) {
            Log.w(TAG, "OngoingActivity unavailable: ${t.message}")
        }
        return builder.build()
    }

    private fun startAsForeground(text: String) {
        startForeground(
            NOTIFICATION_ID,
            buildNotification(text),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "WakeWordService"
        private const val CHANNEL_ID = "wake_word"
        private const val NOTIFICATION_ID = 1002
        private const val COOLDOWN_MS = 3000L
        const val ACTION_STOP = "com.scarlet.watchagent.action.STOP_WAKE_WORD"

        /** MUST be called while an Activity of this app is visible (Android 14+). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, WakeWordService::class.java),
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, WakeWordService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
```

说明与注意点：
- `startForeground` 必须在 5 秒内调用；这里在 `onStartCommand` 一进来就调，模型加载放到后台线程，
  不会 ANR。模型加载失败时 `stopSelf()`。
- 服务被用户从通知滑动/系统回收时 `onDestroy` 里 `running=false` + 中断线程，`listenLoop` 会释放 AudioRecord 与引擎。
- `vibrate()` 的 API 31 分支写法仅为示例，项目 minSdk 34 可直接用 `VibratorManager`；需要 `VIBRATE` 权限才生效（可选加 `<uses-permission android:name="android.permission.VIBRATE"/>`）。
- 若暂时不想加 `wear-ongoing` 依赖，把 `buildNotification` 里 `try { OngoingActivity... } catch` 整块删掉即可，
  其余代码不变。

#### 5.3.4 UI 衔接（改 `ui/AgentApp.kt`，由主代理执行）

现有的 `AgentApp`（第 103–125 行附近）用 `remember { VoiceController(context) { voiceState = it } }`。
最小改动：

```kotlin
import androidx.compose.runtime.LaunchedEffect
import com.scarlet.watchagent.voice.WakeWordBus

// 1) 在 voice 状态回调里同步"语音回合占用麦克风"标志
val voice = remember {
    VoiceController(context) { state ->
        voiceState = state
        WakeWordBus.voiceActive = state.phase != VoicePhase.IDLE
    }
}

// 2) 收集唤醒事件：UI 可见（composition 存活）时自动开始一轮录音
//    注意：voice.start() 的默认 sessionId=""，在会话详情页请用当前 session.id
LaunchedEffect(Unit) {
    WakeWordBus.events.collect { keyword ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            voiceState = VoiceUiState(phase = VoicePhase.ERROR, label = "已唤醒，但缺麦克风权限")
        } else if (voiceState.phase == VoicePhase.IDLE || voiceState.phase == VoicePhase.ERROR) {
            voiceState = VoiceUiState(label = "已唤醒：$keyword")
            voice.start("")   // 会话详情页应改为 voice.start(current.id)
        }
    }
}
```

设置页（`SettingsScreen`）新增"语音唤醒"开关：
- 开启：`WakeWordBus` 无需重置；`WakeWordService.start(context)`（此时 Activity 可见，合法）。
- 关闭：`WakeWordService.stop(context)`。
- 用 `SharedPreferences`（如 `agent_runtime` 里存 `wakeword_enabled`）记住开关；`MainActivity.onStart()` 中
  若已开启且权限已授予，调用 `WakeWordService.start(this)`（Activity 可见，合法，重启 App 能恢复监听）。
- 首次开启弹出说明："会持续占用麦克风并明显增加耗电；仅在本 App 打开时才能启动"。

**关于"唤醒后是否自动亮屏"**：
- 阶段 1 推荐**不**从服务直接 `startActivity`：Android 10+ 对后台启动 Activity 有 BAL 限制，
  从 FGS 里直接拉起 Activity 并不可靠（未在本机实测，需 `SYSTEM_ALERT_WINDOW` 或用户交互）。
  UI 可见时走 `WakeWordBus` 自动录音；UI 不可见时只发 OngoingActivity 通知 + 振动，
  用户点按通知（`PendingIntent`，属于用户交互，合法）进入 `MainActivity` 后自动开始录音。
  若确实要在点击通知后自动录音：`MainActivity` 解析 `intent.getBooleanExtra("auto_voice", false)`，
  在 `AgentApp` 里用一次性 flag 触发 `voice.start()`（或直接调用 `WakeWordBus.emit("manual")`）。
- 阶段 2（可选，真正灭屏免手）：把 `VoiceController` 的录音/WebSocket 上传逻辑从 Compose 层
  下沉为进程单例（`AgentRuntime.voice`），由 `WakeWordService` 在命中后直接调用 `start()`，
  并在 `VoicePhase` 回到 `IDLE` 后恢复 KWS。届时不需要拉起 Activity；这属于较大重构，等阶段 1 跑通再评估。

#### 5.3.5 `MainActivity`（可选，仅当要实现"点通知进入后自动录音"）

```kotlin
// MainActivity.onCreate
val autoVoice = intent?.getBooleanExtra("auto_voice", false) == true
// 传给 AgentApp：setContent { AgentApp(autoVoice = autoVoice) }
```

并在 `WakeWordService` 的通知 `PendingIntent` 中加 `.putExtra("auto_voice", true)`；
`AgentApp` 首次组合时 `if (autoVoice) voice.start("")`（或在 `LaunchedEffect(autoVoice)` 中）。

---

## 6. 常驻耗电估算与优化（必须实测校准）

- 设备电池：Galaxy Watch 7 典型 300 mAh（约 1.16 Wh）；"轻度使用 1.5–2 天" ≈ 1.5–2.5%/小时。
- Wear OS 官方功耗指南把 **"保持较高的 CPU 使用率" 列为"高"影响**、"保持唤醒锁定" 为"中"影响、
  "开启屏幕" 为 "高"影响（<https://developer.android.google.cn/training/wearables/apps/power>）。
- 本方案是"持续 16 kHz 麦克风采集 + 每 100 ms 一次 3.3M int8 zipformer 推理"：
  - 麦克风 ADC + DMA + 唤醒：估 1.5–3 mA；
  - 推理 CPU：每次推理耗时在 SM-L310 的 32 位用户空间上**未测**。以同类 3.3M int8 KWS 在
    Cortex-A 级核心上的经验，每 1 秒音频的推理 CPU 时间约 0.05–0.2 秒（RTF 0.05–0.2），
    即平均占 1 个核心 5–20%；对应整机额外平均电流粗猜 **10–40 mA**（3.8V 下 40–150 mW）。
  - 若按 15 mA 额外电流算：300 mAh / 15 mA ≈ 20 小时——即**可能从 1.5–2 天续航降到不足 1 天**。
  - 以上数字都是估算，**不能作为验收依据**；必须用下面的方法在真机上测。
- 真机测量步骤：
  1. `adb shell dumpsys batterystats --reset`（清空统计）；
  2. 关闭所有其他 App，记录 1 小时待机（灭屏、不佩戴或静置）的 `dumpsys batterystats | grep -A20 "com.scarlet.watchagent"`、
     `adb shell dumpsys battery` 的 `level` 变化；
  3. 开启 `WakeWordService` 后再测 1 小时；
  4. 比较两次的 mAh/小时 与 CPU 时间；同时 `adb shell top -p $(pidof com.scarlet.watchagent)` 观察 CPU%。
  5. 判据建议：若常驻 KWS 使整机 1 小时掉电超过 8–10%（即续航 < 12 小时），默认策略必须改为
     "仅用户主动开启"或"仅充电时开启"。
- 优化方向：`numThreads=1`（避免多核争抢）、关闭 `debug`、用 chunk-8 的 zh-en 模型（延迟 160ms 但推理次数更多，需实测权衡）、
  仅在屏幕亮起/抬腕时高频推理（需搭配 `SensorManager` 或 `ACTION_SCREEN_ON` 监听，把常驻监听改成分时监听）、
  提供"仅充电时监听"策略。

---

## 7. 误唤醒控制

1. **唤醒词选择**：3–4 字、非日常高频词（`小智小智` 比 `小智` 更安全；避免"你好"单独）。
2. **阈值参数**：`KeywordSpotterConfig.keywordsScore=1.5f`、`keywordsThreshold=0.25f` 是官方默认；
   误唤醒多 → 提高 score（如 2.0）、提高 threshold（如 0.35）、或给每个词单独写 `#0.35`。
   漏唤醒多则反向调。先用 wenetspeech 的 `test_wavs`（主机端）确认基准，再在手表上录音评估。
3. **冷却时间**：命中后至少 3 秒不再触发（示例已做），并**释放麦克风**直到语音回合结束。
4. **TTS 自触发**：`VoicePhase.PLAYING` 期间 `WakeWordBus.voiceActive=true`，KWS 循环自动停采集；
   `LocalTts` 播完回到 `IDLE` 后由 `AgentVoice` 重新打开麦克风（下一次循环）。这是本方案必须做的，
   否则"你好小智"的 TTS 回复会立即再次唤醒。
5. **环境噪声**：不建议在送入 KWS 前加硬性 RMS 门限（会漏掉轻声唤醒）；可在误唤醒日志里
   记录 `keyword` 与时间，结合 `timings`（推理耗时）做离线分析。
6. **可观测性**：`Log.i(TAG, "wake word: $hit")` + 可选把最近 20 次唤醒写入
   `SharedPreferences`/文件，方便使用者判断误唤醒率。
7. **用户开关**：设置页显式开关 + 通知栏常驻项；夜间/睡眠时可关闭（后续可加时段策略）。

---

## 8. 分步集成清单（给主代理）

| 步骤 | 内容 | 验收 |
|---|---|---|
| 0 | 复制 `E:\肥鱼不乐园\kws-models\sherpa-onnx-2.0.4.aar` → `watch-app/app/libs/`；复制 `sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01\{encoder,decoder,joiner int8, tokens.txt, keywords_watchagent.txt}` → `watch-app/app/src/main/assets/kws/wenetspeech/`（文件名必须与 §5.3.2 一致） | 文件存在、大小与 `VERIFY.md` 一致 |
| 1 | 改 `app/build.gradle.kts`：加 AAR 依赖、`abiFilters += "armeabi-v7a"`、（可选）`noCompress += "onnx"`、（可选）`wear-ongoing:1.1.1` | `./gradlew :app:assembleDebug` 通过；`unzip -l app-debug.apk | grep lib/` 只有 `lib/armeabi-v7a/libsherpa-onnx-jni.so` 等 4 个 v7a 库，没有 arm64/x86_64 |
| 2 | 改 `AndroidManifest.xml`：加 `FOREGROUND_SERVICE_MICROPHONE`、`.service.WakeWordService`（`foregroundServiceType="microphone"`）；按需加 `VIBRATE` | Manifest 合并通过 |
| 3 | 新增 `voice/WakeWordBus.kt`、`voice/KwsEngine.kt`、`service/WakeWordService.kt`（§5.3.1–5.3.3） | 单独编译通过（不动既有文件） |
| 4 | 改 `ui/AgentApp.kt`：`voice` 回调同步 `WakeWordBus.voiceActive`；`LaunchedEffect` 收集 `WakeWordBus.events` 自动 `voice.start(sessionId)`；设置页加"语音唤醒"开关；`SharedPreferences` 持久化 | 安装后：设置开 → `dumpsys activity services com.scarlet.watchagent` 出现 `WakeWordService` 且 `isForeground=true`、`types` 含 `FOREGROUND_SERVICE_TYPE_MICROPHONE`；设置关 → 服务消失 |
| 5 | 改 `MainActivity.kt`：`onStart` 时若开关已开启且权限已授予 → `WakeWordService.start(this)`（必须可见）；解析 `auto_voice` extra 并传给 `AgentApp`（阶段 1 可选） | 冷启动 App 后服务自动启动；按 HOME 回表盘后服务仍在；杀进程后重新打开 App 能恢复监听 |
| 6 | 真机验证：① 对表说"你好小智"→ 日志 `wake word: 你好小智`、震动、会话详情页自动进入录音并走通现有 `/ws/voice`；② 播放 TTS 回复期间不重复唤醒；③ 灭屏后 KWS 仍监听（`adb logcat -s WakeWordService`）；④ 通知点开回到 App | 全部通过 |
| 7 | 耗电实测（§6）与误唤醒调参；根据实测决定是否默认关闭/仅充电开启 | 有 `batterystats` 数字对比，写回本文档或新文档 |
| 8 | 可选：OngoingActivity（§4.4）；阶段 2 把 VoiceController 下沉到服务实现灭屏免手录音 | 按需 |

### 真机验证命令速查

```bash
adb shell dumpsys activity services com.scarlet.watchagent | grep -A8 WakeWordService
adb logcat -s WakeWordService KwsEngine VoiceController
adb shell dumpsys batterystats --reset
adb shell dumpsys batterystats | grep -A25 "com.scarlet.watchagent"
adb shell dumpsys battery
adb shell top -p $(adb shell pidof com.scarlet.watchagent) -n 1
adb shell am force-stop com.scarlet.watchagent   # 之后重新打开 App 验证监听恢复（只能手动恢复）
```

---

## 9. 风险与回退

| 风险 | 等级 | 说明 / 缓解 |
|---|---|---|
| 重启/进程被杀后无法自动恢复监听 | **高** | Android 14+ 禁止后台启动 microphone FGS。只能用户重新打开 App（或点通知→Activity 交互豁免）。UI 上要明确提示"每次重启需打开 App 才能恢复唤醒"。 |
| 常驻耗电显著、续航骤降 | **高** | 未在 SM-L310 实测；默认关闭、用户手动开启；测 `batterystats`；必要时改为仅充电/亮屏时监听。 |
| TTS/播放自触发、与 VoiceController 抢麦克风 | 中 | 唤醒后先释放 AudioRecord；`voiceActive` 期间停止采集；TTS 播完再恢复。 |
| APK 体积暴涨（四个 ABI 的 .so ~142MB） | 中 | **必须** `abiFilters += "armeabi-v7a"`；集成后检查 `lib/` 只有 v7a。裁剪后原生库约 26MB + 模型约 5.3MB。 |
| AAR 2.0.4 与 Kotlin 2.0.21/AGP 8.6.1 兼容性 | 中 | AAR 的 Kotlin metadata 为 mv 1.7，理论兼容；需实际 `assembleDebug` 验证。若失败，可尝试更旧的 AAR（如 1.12.x）或自行用 NDK 构建 v7a 库。 |
| AAR 来源不一致（GitHub 55.4MB vs HF 58.7MB） | 中 | 本次验证的是 HF 那份（sha256 `af2f5401...`）；若换 GitHub release 那份需重验 `.so`/类。 |
| 模型只能放 assets（无文件路径构造） | 低 | 已按此设计；APK 增大 5.3MB，可接受。若以后要在线更新模型，需要自己改 AAR 或在 `assets` 里放占位并用外部存储 + 其他加载方式（不推荐）。 |
| `wear-ongoing`/`androidx.core` 版本冲突 | 低 | 可先不加 OngoingActivity（通知仍工作）；编译报错再处理依赖版本。 |
| Samsung 省电策略/后台限制 | 中 | 需要真机长测（灭屏 30 分钟、充电/省电模式）；`dumpsys deviceidle` 观察。 |
| 用户全局关闭麦克风（隐私开关） | 低 | 服务无法采集时只会有静音；UI 提示并用 `AppOpsManager`/`AudioManager` 检查 `OP_RECORD_AUDIO` 状态。 |
| Google Play 审核 | 低（自用） | 常驻录音需明确告知+可见指示；自用侧载不受 Play 政策约束。 |

回退方案：删除 §5 新增的三个文件、Manifest 中的 `WakeWordService`/权限、Gradle 依赖与 assets 目录即可恢复现状；现有 `AgentConnectionService`/`VoiceController` 逻辑不受影响（只要不合并 FGS 类型）。

---

## 10. 参考

- sherpa-onnx KWS 文档：<https://k2-fsa.github.io/sherpa/onnx/kws/index.html>
- KWS 预训练模型：<https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html>
- sherpa-onnx README（支持平台：arm32 Android ✔）：<https://github.com/k2-fsa/sherpa-onnx>
- Android CI（AAR 打包四 ABI 并推送 `csukuangfj2/sherpa-onnx-libs`）：<https://github.com/k2-fsa/sherpa-onnx/blob/master/.github/workflows/android.yaml>
- sherpa-onnx Android KWS demo（`MainActivity.kt`）：<https://github.com/k2-fsa/sherpa-onnx/tree/master/android/SherpaOnnxKws>
- Android 前台服务类型：<https://developer.android.google.cn/develop/background-work/services/fgs/service-types>
- 从后台启动 FGS 的限制：<https://developer.android.google.cn/develop/background-work/services/fgs/restrictions-bg-start>
- Wear OS OngoingActivity：<https://developer.android.google.cn/training/wearables/notifications/ongoing-activity>
- Wear OS 电量和能效：<https://developer.android.google.cn/training/wearables/apps/power>
- ModelScope wenetspeech KWS 仓库：<https://www.modelscope.cn/models/pkufool/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01>
- hf-mirror `csukuangfj2/sherpa-onnx-libs`（AAR 镜像）：<https://hf-mirror.com/csukuangfj2/sherpa-onnx-libs>
- hf-mirror zh-en 第三方镜像：<https://hf-mirror.com/mwalikokelvo/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20>

---

## 11. 集成记录（2026-12-25，主代理）

已按 §5 集成到 `watch-app` 并在 SM-L310 真机验证：

- 复制 `sherpa-onnx-2.0.4.aar` 到 `watch-app/app/libs/`，复制 wenetspeech 5 个模型/词表文件到
  `watch-app/app/src/main/assets/kws/wenetspeech/`；Gradle 增加 `abiFilters += "armeabi-v7a"`、
  `implementation(files("libs/sherpa-onnx-2.0.4.aar"))`、`androidResources.noCompress += "onnx"`。
  APK 55MB；仅打包 `lib/armeabi-v7a/`（4 个 sherpa/onnx `.so` + 1 个 androidX path `.so`），
  assets 5 个 KWS 文件齐全。**未引入 wear-ongoing 依赖**，`WakeWordService` 只发普通常驻通知。
- 新增 `voice/WakeWordBus.kt`、`voice/KwsEngine.kt`、`service/WakeWordService.kt`；
  `AndroidManifest.xml` 增加 `FOREGROUND_SERVICE_MICROPHONE`、`VIBRATE` 和
  `WakeWordService`（`foregroundServiceType="microphone"`）。
- `AgentApp.kt`：设置页新增“语音唤醒”开关（`agent_runtime` 的 `wakeword_enabled`），
  开启时调用 `WakeWordService.start()`；`WakeWordBus.events` 收集后自动
  `voice.start(currentSessionId, autoStopMs = 6000L)`；`WakeWordBus.voiceActive` 在语音回合期间
  暂停 KWS 采集。`VoiceController` 增加 `autoStopMs` 参数（唤醒触发无按键释放，6 秒后自动停录）。
  `MainActivity.onStart()` 在开关开启且已授权麦克风时恢复启动 `WakeWordService`。
- 真机验证（2026-12-25 17:33–17:35）：
  - `dumpsys activity services`：`WakeWordService isForeground=true foregroundId=1002 types=0x80`；
  - logcat：`KwsEngine: KWS ready: model=kws/wenetspeech`；
  - 通过电脑扬声器播放“你好小智，今天天气怎么样？”（SAPI 合成仅作测试声源，非产品 TTS）两次触发：
    `WakeWordService: wake word: 你好小智`；自动录音 5.90 秒 → 网关 Vosk 转写
    `你好 小子 你好 小子` → 发到测试会话 `session-ff11e8d4-...` → 真实 DSH 回复
    `你好，在呢。这是语音测试吗？我听得到了。` → 手表 `LocalTts: speak result=0 ...`；
  - 第一次触发因音频音量/识别只得到“法”，DSH 回复“没看懂这个「法」……”；之后调大系统音量正常触发。
- 尚未验证/限制：
  - 常驻 KWS 的耗电未做受控放电测试；需在开启唤醒前后分别跑 `batterystats`。
  - 自动录音固定 6 秒（无端点检测/VAD）；若命令较长需延长 `autoStopMs` 或后续接入 VAD。
  - 语音唤醒后由 UI 的 `WakeWordBus` 收集器启动录音；屏幕熄灭/应用退后台时是否还能自动开始录音、
    是否会被系统限制未实测（服务本身有 microphone FGS，但 Compose collector 可能暂停）。
  - 识别关键词在 Vosk 中会被转成“你好 小子”，发到 DSH 的文本包含唤醒词；后续可在 ASR 后做唤醒词剥离。

---

## 12. 流程纠正：唤醒 → 固定应答 → 指令聆听（2026-12-25 17:50，取代 §11 的旧流程）

用户明确纠正：“语音唤醒不直接输入任务，只是回复一段固定语音之后进入一个指令接手等待状态而已”。
因此 §11 中“唤醒即录音 6 秒并把整段音频（含唤醒词）发给 DSH”的行为已作废，改为标准三段式：

1. **KWS 检测到唤醒词**（KWS 永远只负责唤醒，不把唤醒词音频/文本当命令）；
2. **固定应答**：手表本地 TTS 说固定提示语 `我在，请说。`（`VoiceController.WAKE_PROMPT`）。
   提示播放期间麦克风关闭，播放完成（`LocalTts` 的 `onDone` 回调）+ 200ms 保护间隔后才打开下一阶段，
   防止把唤醒词或提示语音回录进命令；
3. **指令聆听状态**（`VoicePhase.RECORDING`，UI 显示“请说指令…”）：
   - 客户端能量 VAD：预录 300ms（3 × 100ms 块），起说阈值 `ONSET_RMS=450`，维持阈值 `KEEP_RMS=220`；
   - 说满后静音 900ms 结束（`command endpoint: silence=... ms`），最长 12 秒强制结束；
   - 6 秒内无语音则放弃本轮（`no-speech`，不发送 `voice.end`、不写 DSH，回到待唤醒）；
   - 只有**命令音频**被发到 `/ws/voice`；唤醒词和提示语从未发送。
4. **处理/回复**：Vosk 转写命令 → DSH → 回复文本 → 手表本地 sherpa TTS 朗读；TTS 读完才回到 IDLE，
   期间 `WakeWordBus.voiceActive=true` 暂停 KWS，避免 TTS 自己触发唤醒。
5. 唤醒时若不在会话详情页，优先使用当前会话；为空时选 `sessions` 第一条作为目标会话。

涉及改动：

- `VoiceController.kt`：新增 `VoicePhase.ACKNOWLEDGING`、`startWakeCommand(sessionId, prompt)`、
  `LocalTts` 完成回调、`commandMode` 能量 VAD（预录/起说/维持/静音结束/无语音/最长时长）、
  `finishIfDone()`（TTS 读完才置 IDLE）、`normalClose` 防误报错；手动“按住说话”原逻辑保留。
- `LocalTts.kt`：`speak(text, onComplete)`，`onDone/onError` 触发回调，`isSpeaking()`。
- `AgentApp.kt`：`WakeWordBus.events.collect` 改为调用 `voice.startWakeCommand(targetSession, "我在，请说。")`，
  不再用 `autoStopMs=6000` 的整段录音。

**真机验证（2026-12-25 17:50，测试会话 `session-ff11e8d4-...`）**

```
17:50:31.891 WakeWordService: wake word: 你好小智
17:50:31.903 LocalTts: speak result=0 ... text=我在，请说。
17:50:34.826 VoiceController: command onset rms=694 preRoll=3
17:50:41.603 VoiceController: command endpoint: silence=992 ms bytes=227200
网关: voice pipeline dsh=1 asr=vosk transcript='今天 天气 怎么样'
      reply='可以查，但我不知道你在哪个城市。告诉我城市名，我马上报今天天气。'
17:50:47.871 LocalTts: speak result=0 ... text=可以查，但我不知道你在哪个城市。告诉我城市名，我马上报今天天气。
测试会话消息: user '今天 天气 怎么样' / assistant '可以查，但我不知道你在哪个城市。告诉我城市名，我马上报今天天气。'
```

→ 转写中**不再包含唤醒词**（此前为“你好 小子 你好 小子”），命令文本与回复都正确。
说明：VAD 阈值按本次实测（PC 扬声器播放，命令起始 rms=694）设定，实际佩戴/环境噪声下可能需要再校准；
无语音 6s 超时、固定提示延迟、以及提示播放期间 `voice.done` 后 TTS 仍在说话的状态都由上述逻辑处理。
