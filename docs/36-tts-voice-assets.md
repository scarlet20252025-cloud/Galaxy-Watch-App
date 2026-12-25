# 手表本地 TTS 音色资产（2026-12-25 入库）

## 1. 当前手表默认音色：小雅（xiao_ya）

- 引擎 APK：`sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-vits-piper-zh_CN-xiao_ya-medium.apk`（89,889,458 B，sha256 `f295bd6118b659aec5590c37f5086043400b42221e4b0d649dbe0af51313ecf4`；未直接放进 Git，用脚本下载）。
- 包名：`com.k2fsa.sherpa.onnx.tts.engine`；Android TTS Service：`com.k2fsa.sherpa.onnx.tts.engine.TtsService`。
- 仓库内音色文件：`assets/tts/xiao_ya/`（从 APK `assets/vits-piper-zh_CN-xiao_ya-medium/` 提取）
  - `zh_CN-xiao_ya-medium.onnx`（63,222,141 B，VITS/Piper 单说话人中文模型）
  - `zh_CN-xiao_ya-medium.onnx.json`、`tokens.txt`、`lexicon.txt`、`date.fst`、`number.fst`、`phone.fst`、`MODEL_CARD`
  - 采样率 22,050Hz，质量 medium。
  - **许可**：`MODEL_CARD` 写明训练数据为 BZNSYP / DataBaker，`License: Non-commercial use`（非商用）。个人自用可以，分发/商用前需核对许可。
- 下载/校验/提取脚本：`tools/tts/fetch_tts_engine.py`（默认保存到 `E:/肥鱼不乐园/tts-engine/xiaoya.apk`，`--extract` 可重新提取到 `assets/tts/xiao_ya/`）。
- 手表安装切换：

  ```powershell
  adb -s 192.168.137.184:<端口> install -r E:/肥鱼不乐园/tts-engine/xiaoya.apk
  adb -s 192.168.137.184:<端口> shell settings put secure tts_default_synth com.k2fsa.sherpa.onnx.tts.engine
  ```

## 2. 自定义参考音色：soft-child-design-2

- `assets/tts/soft-child-design-2.wav`（24kHz mono 16-bit，4.4s，211,244 B）
- `assets/tts/soft-child-design-2.txt`（参考文本：“今天也辛苦啦，先休息一小会儿，我会乖乖等你。”）
- 来源：用户自己的 coopanion-soft-voice 项目；仅作音色克隆/训练参考。
- 现状：Qwen3-TTS 0.6B 无法在 32 位 armv7/2GB 手表运行；PC 上 ZipVoice int8 零样本可试听（RTF 1.2–1.4，4 线程），但未部署手表；若要搬上手表需离线训练小型中文 VITS/Piper 模型并替换 `assets/tts/` 音色。

## 3. 当前语音链路

- PC 不做 TTS（网关 `--tts-backend none`）；手表 `LocalTts.kt` 调系统 `TextToSpeech`，默认引擎已切 sherpa-onnx；实测日志 `LocalTts: TTS ready: engine=com.k2fsa.sherpa.onnx.tts.engine lang=0 voices=3`、`speak result=0`。
- 语音模型：ASR 为 SenseVoice int8（`E:/肥鱼不乐园/voice-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17`），LLM 为 `deepseek-v4.1-flash-1214`（独立 VoiceAgent，不写 DSH），`max_tokens=1000` 避免回答被截断。
- 修改音色/试听可参考 `docs/29-tts-custom-voice-plan.md`；视觉/动画见 `docs/35-visual-assets-and-live-transcript.md`。
