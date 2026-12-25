# 语音助手音量指令修复：STREAM_MUSIC → STREAM_ASSISTANT（2026-12-26 04:04）

## 现象与根因

语音助手回复音频在手表端通过 `AudioTrack` 播放，`AudioAttributes.USAGE_ASSISTANT` 走的是隐藏的
`STREAM_ASSISTANT`（stream index 11），不是 `STREAM_MUSIC`（index 3）。
旧动作执行器 `AgentApp.kt` 的 `volume_up` / `volume_down` / `volume_set` 调的是
`AudioManager.STREAM_MUSIC`，所以用户说“音量小一点/大一点”时只改了媒体流，助手语音响度
听不出变化。

## 修复

`watch-app/app/src/main/java/com/scarlet/watchagent/ui/AgentApp.kt` 的语音动作执行器：

```kotlin
val stream = 11  // hidden STREAM_ASSISTANT (index 11, not public SDK constant)
when (act) {
    "volume_up" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, 0)
    "volume_down" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, 0)
    else -> {
        val pct = a.optString("target").toIntOrNull()?.coerceIn(0, 100) ?: 50
        val max = am.getStreamMaxVolume(stream)
        am.setStreamVolume(stream, (max * pct + 50) / 100, 0)
    }
}
```

说明：`AudioManager.STREAM_ASSISTANT` 是隐藏常量（不在公开 SDK 中，直接引用会编译失败），
所以使用稳定索引 11 并注释来源。`cmd media_session volume --stream 11 --get` 也确认：
`will control stream=11 (STREAM_ASSISTANT)`；设备 `dumpsys audio` 显示
`STREAM_ASSISTANT: Min 0, Max 15, Volume Group AUDIO_STREAM_ASSISTANT`。

## 验证

- `:app:assembleDebug`：BUILD SUCCESSFUL in 49s（JDK 17 / Gradle 8.8）。
- 安装到 `192.168.137.184:38419`：Success。
- 未在用户睡眠时触发语音播报；本次只验证编译/安装/stream 索引，实际“说音量小一点→语音变轻”
  需等用户醒来后在没有静音干扰的情况下复测。
- 仍未改动服务器端 `voice_actions.py` 的返回协议：`volume_up` / `volume_down` / `volume_set`
  与之前一致；只改手表端作用于哪个音频流。

## 补充（04:22）：声明 MODIFY_AUDIO_SETTINGS

`AndroidManifest.xml` 原先没有声明 `android.permission.MODIFY_AUDIO_SETTINGS`。`AudioManager.adjustStreamVolume()`
与 `setStreamVolume()` 修改助手/媒体音量需要该普通权限（否则在部分版本抛 `SecurityException` 或被静默拒绝）。
已补：

```xml
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
```

重新构建安装后 `dumpsys package com.scarlet.watchagent` 应显示
`android.permission.MODIFY_AUDIO_SETTINGS: granted=true`。实际语音“音量大一点/小一点”的出声变化仍需
环境安静时复测。
