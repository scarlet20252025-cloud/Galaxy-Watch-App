# WatchAgent: system assistant volume & session-voice default forwarding

Date: 2026-12-30

## 1. Voice commands now change the system "AI assistant" volume setting

### Root cause
- On the Galaxy Watch 7 (SM-L310, Wear OS/One UI 8), `STREAM_ASSISTANT` (stream type 11) is not user-mutable for normal apps: AOSP `AudioService.setStreamVolume()` silently returns unless the caller holds the signature permission `MODIFY_AUDIO_ROUTING`. Earlier app-only PCM gain changed loudness but never moved the system "人工智能语音助手" slider.
- The settings key `volume_assistant` lives in `Settings.System` (alongside `volume_assistant_speaker`), but writing it directly with `settings put` does not update the running AudioService. The system Settings app (`com.google.android.apps.wearable.settings`, a privileged app) can adjust stream 11 through its own `StVolumeActivity` (`circleSlider` / `SeslwCircularSeekBar`).

### Implementation
- **New accessibility service** `watch-app/app/src/main/java/com/scarlet/watchagent/device/AssistantVolumeAccessibilityService.kt` (label: "系统语音助手音量控制", config `res/xml/watchagent_assistant_volume.xml`):
  - Opens the system Settings volume list (`com.samsung.android.clockwork.settings.action.SHOW_VOLUME_LIST`).
  - Finds the "人工智能语音助手" row, clicks it through `AccessibilityNodeInfo.ACTION_CLICK` (bypasses the bottom-of-screen touch issue on the clipped last row).
  - In `StVolumeActivity(stream=11)`, uses `ACTION_SCROLL_FORWARD` / `ACTION_SCROLL_BACKWARD` on `SeslwCircularSeekBar` (its accessibility step is 1) until `AudioManager.getStreamVolume(11)` reaches the requested index.
  - Returns to the previous screen via `GLOBAL_ACTION_BACK`; serializes queued requests.
- `DeviceController.volume()` (assistant channel):
  - `volume_up` / `volume_down` → system stream index ±1.
  - `volume_set` → `round(max * pct / 100)`.
  - Calls `AssistantSystemVolume.request(target)`; if the accessibility service is not enabled, falls back to the previous in-app PCM gain and toasts the user.
- `AudioSettings.snapshot()` reports the system `stream_level/stream_pct` as `assistant.pct` when the bridge is connected, and flags `stream_kind="system_stream"` / `system_accessibility=true` (otherwise `in_app_pcm_gain`).

### Enabling
The service must be enabled once by the user: **Settings → Accessibility → 系统语音助手音量控制**. For the test device it was enabled with:
```
adb shell settings put secure enabled_accessibility_services com.scarlet.watchagent/com.scarlet.watchagent.device.AssistantVolumeAccessibilityService
adb shell settings put secure accessibility_enabled 1
```
Turning it off falls back to app gain; system slider stays unchanged.

### Verification (silent, no voice/TTS tests; night-time request)
- Debug receiver `com.scarlet.watchagent.DEBUG_ACTION` (action `volume_up/volume_down/volume_set`, stream `assistant`) on device `192.168.137.184:44173`:
  - before `streamVolume:6` → `volume_up` → after `streamVolume:7`, `volume_assistant_speaker=7`.
  - `volume_set target=50` → `streamVolume:8`, `volume_assistant_speaker=8`.
  - `volume_down` → `streamVolume:7`, `volume_assistant_speaker=7`.
- Settings UI returned to the previous screen after each command (current focus `SysUiActivity` at the end).
- Restored `screen_off_timeout=15000`, `stay_on_while_plugged_in=0`, `volume_assistant=7` to match `volume_assistant_speaker=7`, then `KEYCODE_HOME`.

## 2. Session voice assistant: default send + rewrite + ask when uncertain

Files: `tools/mock-gateway/voice_agent.py`, `tools/mock-gateway/watch_persona.py`, `tools/mock-gateway/test_watch_persona.py`.

### Behaviour
When voice starts in a session detail screen (`context.screen == "conversation"` and `context.session_id` non-empty):
- Clear device/watch/session management commands still go through the existing fast parser (e.g. "音量调大", "打开设置", "允许", "挂断").
- Every other ordinary utterance defaults to a message for the **current session** (`prompt_current`), not a standalone chat answer.
- **Rewrite before sending**: every `prompt_current` text (including inside `session_open + prompt_current` sequences and explicit "跟它说…" commands) is passed through a dedicated LLM message-organizer prompt before validation/execution: reorder clauses logically (context/goal → concrete request → constraints), remove filler/repetition, preserve all facts, names, technical terms, numbers, times and constraints, do not answer or add content. On LLM failure/empty/over-long reply it falls back to the raw text so messages are never lost.
- **Ask if uncertain**: short fragments (≤3 normalized chars), filler-only utterances, or utterances mentioning assistant/watch control topics (小腕、音量、电量、审批、设置、会话列表 etc.) do not send immediately; the assistant replies "这句是要发给当前会话吗？说是，我就整理一下发过去。" with `follow_up=True` and stores the pending raw text. "是/发吧/…" rewrites and sends; "不发/算了/…" cancels; any other utterance replaces the pending question and is handled as a fresh turn.
- After a confident send: reply "好呀，我理顺了，发过去啦。" with `prompt_current` carrying the rewritten text, `follow_up=False`.
- `watch_persona.py` adds the same rules to `CORE_RULES` and a conditional "当前会话语音助手" section in `build_system_prompt` when `screen == conversation`.

### Tests & deployment
- Added 7 silent unit tests in `test_watch_persona.py` (`SessionVoiceDefaultTests`): default rewrite/send, ambiguity ask + yes, decline, control command still executes, sequence rewrite, rewrite-failure fallback, prompt rules presence.
- Full relevant suite: `python -m unittest test_voice_actions test_watch_persona test_sherpa_asr test_session_directory test_incremental_sync` → **123 tests, OK (skipped=1)**.
- Uploaded `voice_agent.py` + `watch_persona.py` to `C:\Users\PCserver\watch-gateway\tools\mock-gateway\`, restarted scheduled task `WatchVoiceGateway`; Hub `/health` shows `backend:true`; log shows `voice agent: standalone direct-LLM module enabled`, 33/33 cached phrases prewarmed.
- **No voice/TTS playback tests were performed** per the user's "现在是深夜保持安静".

## 3. Open notes
- Accessibility service is currently enabled on the test watch; user can disable in Settings if desired (feature then falls back to app gain).
- The assistant still needs a one-time prompt/LLM call to rewrite each session message; this adds ~0.5–1.5s before the message is sent (voice command itself is not blocked by TTS).
