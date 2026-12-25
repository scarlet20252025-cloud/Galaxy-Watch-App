# TTS 音色资产（手表本地）

本目录保存 **手表端本地 TTS** 用到的音色模型与参考音色，供后续试听、替换、微调。语音合成只在手表进行，PC 不参与 TTS。

## 1. 当前手表默认音色：小雅（xiao_ya）

- 来源：`sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-piper-zh_CN-xiao_ya-medium.apk`
- 包名：`com.k2fsa.sherpa.onnx.tts.engine`（Next-gen Kaldi / sherpa-onnx TTS Engine）
- APK：89,889,458 字节，sha256 `f295bd6118b659aec5590c37f5086043400b42221e4b0d649dbe0af51313ecf4`
- 下载：`tools/tts/fetch_tts_engine.py`（从 hf-mirror 下载并校验）
- 手机/手表安装命令：

  ```powershell
  adb -s 192.168.137.184:<端口> install -r E:/肥鱼不乐园/tts-engine/xiaoya.apk
  adb -s 192.168.137.184:<端口> shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine
  ```

- `xiao_ya/` 是从 APK 的 `assets/vits-piper-zh_CN-xiao_ya-medium/` 提取的完整音色文件：
  - `zh_CN-xiao_ya-medium.onnx`（63,222,141 字节，VITS/Piper 中文单说话人模型）
  - `zh_CN-xiao_ya-medium.onnx.json`（推理参数与音素映射）
  - `tokens.txt`、`lexicon.txt`、`date.fst`、`number.fst`、`phone.fst`、`MODEL_CARD`
- 采样率 22,050Hz，单说话人，质量 medium。
- **许可提示**：`MODEL_CARD` 写明训练数据来自 BZNSYP / DataBaker，`License: Non-commercial use`。个人自用可以，再分发/商用前请核对原始许可。

更换小雅音色的方式：

1. 直接改这份 ONNX / JSON 后重新打包进引擎 APK（需要重新签名并卸载旧引擎再安装）；或
2. 用 sherpa-onnx / Piper 训练新的中文 VITS/Piper 模型，按同样目录替换；
3. 或在手表上安装其他支持 Android TTS Service 的引擎，再用 `tts_default_synth` 切换。

## 2. 自定义参考音色：soft-child-design-2

- 文件：`soft-child-design-2.wav`（24kHz mono 16-bit PCM，211,244 字节，4.4s）
- 参考文本：`soft-child-design-2.txt`（“今天也辛苦啦，先休息一小会儿，我会乖乖等你。”）
- 来源：用户自己的 `coopanion-soft-voice` 项目合成音色，用于后续音色克隆/训练。
- 现状：
  - coopanion 的 Qwen3-TTS 0.6B（Qwen 声音后端）约 1.1GB、需要 Windows x64/Vulkan，**无法在 32 位 armeabi-v7a / 2GB 的 Galaxy Watch 7 上运行**。
  - 本机已用 sherpa-onnx ZipVoice（int8，约 163MB）做过 PC 端零样本试听，4 线程 RTF ≈ 1.2–1.4（不是实时；手表 armv7 会更慢），未部署到手表。
  - 后续如果要把 `soft-child-design-2` 搬上手表：更现实的路线是用电脑批量合成语料训练一个小型中文 VITS/Piper 模型，再按上面的方式放进手表 TTS 引擎；或继续寻找支持自定义音色的 32 位 TTS 引擎。修改 `voice_agent.py`/TTS 引擎源码时，本目录的 wav 只作参考音色。
- 试听页（本机）：`E:/肥鱼不乐园/tts-train/zipvoice-listening.html`

## 3. 相关文档

- `docs/27-dsh-integration-and-local-tts.md`：本地 TTS 接入过程与 `LocalTts.kt` 实现
- `docs/29-tts-custom-voice-plan.md`：自定义音色方案评估（32 位引擎 / ZipVoice / Piper 训练）
- `docs/36-tts-voice-assets.md`：本轮音色资产入库说明
