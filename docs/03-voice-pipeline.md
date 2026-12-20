# 唤醒词与实时语音链路（调研 2026-12-20）

> 结论：可行。**首版推荐按住说话（半双工）+ WSS/Opus 到自建服务器**；端侧唤醒词用 **sherpa-onnx KWS**，在前台服务里跑（Android 14+ 只能由用户在前台启动，开机自启会被拒）；Wi-Fi 优先；AEC/barge-in 二期；Porcupine 免费层已停用，预算内不可用。

## 1. 离线唤醒词（KWS）选型

| 方案 | 模型/资源 | 资源数据（公开） | 中文与许可 |
|---|---|---|---|
| **sherpa-onnx KWS**（推荐） | 3.3M 参数；fp32≈14–20MB，int8≈5MB；有 [arm64 APK](https://k2-fsa.github.io/sherpa/onnx/kws/apk.html)、[Kotlin/JNI API](https://github.com/k2-fsa/sherpa-onnx/blob/master/sherpa-onnx/kotlin-api/KeywordSpotter.kt) | 无 Wear/手机公开实测 | 中英 3M 模型；`keywords.txt` 换词免重训（需转 token）；代码 Apache-2.0，**权重许可需确认**（[issue #4235](https://github.com/k2-fsa/sherpa-onnx/issues/4235)） |
| openWakeWord | 3 个模型≈3.5MB | Android 移植 [18ms/80ms 帧](https://libraries.io/npm/react-native-openwakeword) | [预训练仅英文](https://github.com/dscripka/openWakeWord)，中文要自训；Apache-2.0 |
| Porcupine | ≈1MB | [Pi3 上 <4% 单核](https://picovoice.ai/docs/faq/porcupine/) | 有中文；闭源；[免费层 2026-06-30 停用](https://github.com/Picovoice/porcupine/issues/1574)，商用约 $6k/年 |
| Vosk | 中文小模型≈50MB | 约 300MB 内存 | 是 ASR 不是 KWS；Apache-2.0 |

microWakeWord 只面向 ESP32/TFLite Micro，Android 只有 HA Companion 集成，不选。

**选 sherpa-onnx 的理由**：开源、中文、3M 级、ARM64 集成成熟、换唤醒词不改模型。

## 2. Wear OS 常驻可行性

- 手表系统：Galaxy Watch 7 已升 Wear OS 6（Android 16）（[Android Authority](https://www.androidauthority.com/galaxy-watch-7-wear-os-6-one-ui-8-3606549/)）；更晚可能收到 Wear OS 7（Android 17）。
- **麦克风前台服务**：Android 14+ 必须声明 `foregroundServiceType="microphone"` + `FOREGROUND_SERVICE_MICROPHONE` 权限；**只能由用户打开应用后在前台启动**，[开机广播/后台自启会被拒](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)。配合 Ongoing Activity + 电池优化白名单。
- 熄屏持续录音可行（Google 自家热词、录音 App 都这么做），但有 [Doze 下 wakelock 失效的 issue](https://issuetracker.google.com/issues/228086086)，长时后台需真机验证。
- **耗电无第三方公开的 Wear 实测**：Google Assistant 在 GW4 上曾出现 [2 小时掉 20%](https://9to5google.com/2022/05/30/galaxy-watch-4-battery-unpair-google-assistant) 的报道，媒体也建议关热词省电；425mAh 下必须自测。第三方只能跑 CPU，耗电预计高于系统热词。
- 协处理器/系统热词**没有公开第三方 API**；没有找到长期维护的 Wear 本地 KWS 项目。[hermes-wear](https://github.com/Dadmin88/hermes-wear) 有可选的前台唤醒词；[orbit-voice](https://github.com/guberm/orbit-voice)、[SayOVA](https://github.com/DevEmperor/SayOVA) 是按键/点击触发。

## 3. 实时语音链路

- 16kHz/16bit PCM = 256kbps；**Opus 16–24kbps 足够**（24kbps/20ms≈60B/帧，[推荐位率](https://wiki.xiph.org/Opus_Recommended_Settings)）。
- **WSS + Opus**：OkHttp 即可，Android 端约 1–2 天；缺点是 TCP 队头阻塞，丢包时延迟尖峰。
- **WebRTC**：UDP/SRTP、FEC/PLC、AEC、抖动缓冲齐全，但要 libwebrtc + 信令/ICE，Android 端约 1–2 周，包体和耗电更高；自建单机、半双工没必要（[对比](https://www.cartesia.ai/learn/webrtc-vs-websocket)）。gRPC 对音频没有优势。
- **AEC**：Android 只在 `VOICE_COMMUNICATION` 采集路径“要求”厂商实现（[非强制](https://source.android.com/docs/core/audio/implement-pre-processing)）；播放也要用 `USAGE_VOICE_COMMUNICATION` 才能消掉自家声音；手表麦克风贴近扬声器，回声强。**首版半双工 + 服务端 VAD，播放时点按打断**。
- 参考实现：hermes-gadget-wear 用 [24kbps/20ms Opus](https://github.com/QuantumInkDev/hermes-gadget-wear/blob/main/docs/audio-measurements.md)。

## 4. 蓝牙共享 vs Wi-Fi

- [Wear OS 网络文档](https://developer.android.com/training/wearables/data/network-communication)：**蓝牙连着手机时，流量默认经手机代理**；手机不可用时才走 Wi-Fi/蜂窝。需要直连时主动请求 Wi-Fi（可用 [Horologist network awareness](https://google.github.io/horologist/network-awareness/)）。
- 24kbps 对蓝牙带宽不是问题，风险在**延迟与切换**：Sigmetrics'19 测到蓝牙代理下单向延迟可达数十秒、BT↔Wi-Fi 切换 60s+（2019 年数据，机制仍在）。
- 建议：对话时主动请求并保持 Wi-Fi（2.4GHz 省电、5GHz 抗干扰），平时靠蓝牙；断线重连；**不要用 Data Layer 传音频**。

## 5. 两套落地路径

**A（推荐）手表 KWS + 服务器全链路**：手表前台服务/录音 → sherpa KWS → VAD → Opus → WSS；服务器 Opus 解码 → 流式 ASR → LLM → 流式 TTS → Opus；手表播放。含鉴权/心跳/重连/取消。1 人工时：PoC 3–5 天，MVP 3–5 周，稳定 8–12 周。风险：续航、误唤醒、FGS 被杀、权重许可、蓝牙抖动、AEC。

**B（先跑通/省电）手表只做音频终端**：手表只留录音+播放+WSS；由界面按钮触发（Tile 只负责拉起界面），或手机侧 KWS（手机麦克风经蓝牙通知手表）；服务器做 VAD/ASR/LLM/TTS。1 人工时：PoC 2–4 天，MVP 2–4 周（手机 KWS 再加 1–2 周）。风险：没有免手唤醒（按键版）或依赖手机；常开流耗电/流量/隐私。

**推荐顺序**：先按 **B** 一周内打通，再上 **A** 的端侧 KWS；首版半双工、Wi-Fi 优先；AEC/barge-in 放二期；不用 Porcupine。

## 6. 风险清单

1. 续航：常驻麦 + CPU + 网络，先测一周；
2. FGS 只能前台启动，被杀后不能自启；
3. sherpa-onnx 权重许可需确认；
4. 蓝牙代理延迟抖动/断线；
5. AEC 依赖厂商，barge-in 可能不可用；
6. 中文误唤醒/漏唤醒缺 Wear 实测，需自采数据调阈值。
