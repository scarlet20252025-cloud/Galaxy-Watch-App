package com.scarlet.watchagent.device

import android.content.Context
import android.media.AudioManager
import android.util.Log
import org.json.JSONObject

/**
 * Accurate, channel-aware volume handling for voice commands.
 *
 * Wear OS exposes separate system volume streams (media/system/ring/notification/
 * alarm/voice_call), while the voice assistant's TTS plays on the Assistant usage
 * which maps to the hidden STREAM_ASSISTANT (11). On this watch STREAM_ASSISTANT
 * is NOT a user-mutable stream, so setStreamVolume(11, ...) silently does nothing.
 * The assistant channel is therefore implemented as an in-app AudioTrack gain
 * (0..100 %, persisted), while media/system/ring/notification/alarm/voice_call are
 * controlled through their real AudioManager streams and verified by read-back.
 */
object AudioSettings {
    private const val TAG = "AudioSettings"
    private const val PREFS = "audio_settings"
    private const val KEY_ASSISTANT = "assistant_gain_pct"
    private const val KEY_LAST_NONZERO = "assistant_last_nonzero_pct"
    const val STREAM_ASSISTANT = 11
    /** Default assistant gain: 1.0x software gain (matches the old loudness). */
    const val DEFAULT_ASSISTANT_PCT = 70
    const val ASSISTANT_PCT_STEP = 15
    /** Assistant percentage at which the PCM software gain equals 1.0. */
    const val ASSISTANT_REFERENCE_PCT = 70f

    val VOLUME_STREAMS = listOf(
        "assistant", "media", "system", "ring", "notification", "alarm", "voice_call",
    )

    /** TTS AudioTrack gain changed; registered by VoiceRuntime. */
    @Volatile var onGainChanged: ((Int) -> Unit)? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Canonical stream name; aliases in Chinese/English are accepted, "" defaults to assistant. */
    fun normalizeStream(raw: String): String {
        val n = raw.trim().lowercase()
        return when {
            n.isEmpty() -> "assistant"
            n in setOf("media", "music", "音乐", "媒体", "媒体音量", "音乐音量", "播放", "播放音量", "媒体声音") -> "media"
            n in setOf("system", "系统", "系统音量", "系统声音", "提示音", "提示音音量", "按键音", "按键音音量") -> "system"
            n in setOf("ring", "铃声", "铃音", "来电", "铃声音量", "来电音量", "铃音音量") -> "ring"
            n in setOf("notification", "notify", "通知", "通知音量", "通知声音") -> "notification"
            n in setOf("alarm", "闹钟", "闹钟音量", "闹钟声音") -> "alarm"
            n in setOf("voice_call", "voicecall", "call", "通话", "电话", "通话音量", "电话音量", "通话声音") -> "voice_call"
            n in setOf("assistant", "语音助手", "助手", "小腕", "播报", "播报音量", "tts", "说话", "说话音量", "语音助手音量", "助手音量", "小腕音量", "t t s") -> "assistant"
            else -> n
        }
    }

    fun isKnownStream(name: String): Boolean = normalizeStream(name) in VOLUME_STREAMS

    fun streamIndex(name: String): Int? = when (normalizeStream(name)) {
        "assistant" -> STREAM_ASSISTANT
        "media" -> AudioManager.STREAM_MUSIC
        "system" -> AudioManager.STREAM_SYSTEM
        "ring" -> AudioManager.STREAM_RING
        "notification" -> AudioManager.STREAM_NOTIFICATION
        "alarm" -> AudioManager.STREAM_ALARM
        "voice_call" -> AudioManager.STREAM_VOICE_CALL
        else -> null
    }

    fun assistantGainPct(context: Context): Int =
        prefs(context).getInt(KEY_ASSISTANT, DEFAULT_ASSISTANT_PCT).coerceIn(0, 100)

    fun assistantLastNonZero(context: Context): Int =
        prefs(context).getInt(KEY_LAST_NONZERO, DEFAULT_ASSISTANT_PCT).coerceIn(1, 100)

    /**
     * Linear PCM gain applied in VoiceController before AudioTrack.write.
     * 70 % maps to 1.0x (baseline), 100 % to ~1.43x (louder), 0 % to silence.
     * STREAM_ASSISTANT is not user-mutable on this watch, so this is the only
     * way to make "speak louder/quieter" actually change TTS loudness in both
     * directions within a 0-100 % assistant volume.
     */
    fun assistantLinearGain(context: Context): Float =
        (assistantGainPct(context) / ASSISTANT_REFERENCE_PCT).coerceIn(0f, 1.5f)

    fun setAssistantGain(context: Context, pct: Int): Int {
        val p = pct.coerceIn(0, 100)
        val editor = prefs(context).edit()
        if (p > 0) editor.putInt(KEY_LAST_NONZERO, p)
        editor.putInt(KEY_ASSISTANT, p).apply()
        onGainChanged?.invoke(p)
        Log.i(TAG, "assistant gain set to $p%")
        return p
    }

    private fun pctOf(level: Int, max: Int): Int =
        if (max <= 0) 0 else ((level * 100 + max / 2) / max).coerceIn(0, 100)

    fun currentPct(context: Context, rawStream: String): Int {
        val name = normalizeStream(rawStream)
        if (name == "assistant") return assistantGainPct(context)
        val am = context.getSystemService(AudioManager::class.java) ?: return -1
        val stream = streamIndex(name) ?: return -1
        return try {
            val max = am.getStreamMaxVolume(stream)
            pctOf(am.getStreamVolume(stream), max)
        } catch (_: Throwable) {
            -1
        }
    }

    /** Snapshot exposed in voice.start.context.audio_volume so the model never has to guess. */
    fun snapshot(context: Context): JSONObject {
        val am = context.getSystemService(AudioManager::class.java)
        val out = JSONObject()
        for (name in listOf("media", "system", "ring", "notification", "alarm", "voice_call")) {
            val stream = streamIndex(name)
            if (am == null || stream == null) {
                out.put(name, JSONObject.NULL)
                continue
            }
            runCatching {
                val max = am.getStreamMaxVolume(stream)
                val min = am.getStreamMinVolume(stream)
                val level = am.getStreamVolume(stream)
                out.put(
                    name,
                    JSONObject()
                        .put("level", level)
                        .put("min", min)
                        .put("max", max)
                        .put("pct", pctOf(level, max)),
                )
            }.onFailure {
                out.put(name, JSONObject.NULL)
            }
        }
        val gain = assistantGainPct(context)
        val systemReady = AssistantSystemVolume.isConnected()
        val assistant = JSONObject()
            .put("app_gain_pct", gain)
            .put("default_pct", DEFAULT_ASSISTANT_PCT)
            .put("linear_gain", ((gain / ASSISTANT_REFERENCE_PCT).coerceIn(0f, 1.5f) * 100).toInt() / 100f)
            .put("stream_kind", if (systemReady) "system_stream" else "in_app_pcm_gain")
            .put("system_accessibility", systemReady)
        var sysPct = gain
        runCatching {
            if (am != null) {
                val max = am.getStreamMaxVolume(STREAM_ASSISTANT)
                if (max > 0) {
                    val level = am.getStreamVolume(STREAM_ASSISTANT)
                    sysPct = pctOf(level, max)
                    assistant.put("stream_level", level)
                        .put("stream_max", max)
                        .put("stream_pct", sysPct)
                }
            }
        }
        // When the accessibility bridge is enabled, "assistant volume" means the
        // system STREAM_ASSISTANT slider itself; otherwise report the app gain.
        assistant.put("pct", if (systemReady) sysPct else gain)
        out.put("assistant", assistant)
        return out
    }
}
