package com.scarlet.watchagent.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.scarlet.watchagent.network.AgentRuntime
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

enum class VoicePhase { IDLE, ACKNOWLEDGING, CONNECTING, RECORDING, WAITING, PLAYING, ERROR }

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val label: String = "按住说话（16k PCM）",
    val transcript: String? = null,
    val reply: String? = null,
)

/**
 * Voice MVP: tap to start PCM16 capture, stream binary frames over /ws/voice, then play
 * the echoed response from the gateway. Keep this simple and half-duplex; Opus/AEC later.
 */
class VoiceController(
    private val context: Context,
    private val onState: (VoiceUiState) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val localTts = LocalTts(context)
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    private var recordThread: Thread? = null
    private var audioTrack: AudioTrack? = null
    @Volatile private var stopRequested = false
    @Volatile private var phase = VoicePhase.IDLE
    @Volatile private var turnId: String = ""
    @Volatile private var sessionId: String = ""
    @Volatile private var bytesSent = 0
    @Volatile private var released = false
    @Volatile private var lastTranscript: String? = null
    @Volatile private var lastReply: String? = null
    @Volatile private var commandMode = false
    @Volatile private var speechDetected = false
    @Volatile private var noSpeech = false
    @Volatile private var normalClose = false
    @Volatile private var serverDone = false
    @Volatile private var replyDone = true

    private fun post(update: VoiceUiState) {
        // Keep the previous ASR/TTS lines until the new turn replaces them. Besides being
        // useful context, this prevents the voice button from shifting while recording.
        val ui = update.copy(
            transcript = update.transcript ?: lastTranscript,
            reply = update.reply ?: lastReply,
        )
        phase = ui.phase
        main.post { onState(ui) }
    }

    private fun voiceUrl(): String {
        val base = AgentRuntime.store.endpoint
        val idx = base.indexOf("/ws/agent")
        return if (idx >= 0) base.substring(0, idx) + "/ws/voice" else base
    }

    fun toggle() {
        if (released) return
        when (phase) {
            VoicePhase.RECORDING -> stop()
            VoicePhase.IDLE, VoicePhase.ERROR -> start()
            else -> {}
        }
    }

    /** Push-to-talk entry: records while the user holds the on-screen button. */
    fun start(sessionId: String = "") {
        if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) return
        localTts.stop()
        stopRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = false
        speechDetected = false
        noSpeech = false
        this.sessionId = sessionId
        turnId = UUID.randomUUID().toString()
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "连接语音…", transcript = null, reply = null))
        openVoiceSocket()
    }

    /**
     * Wake-word entry: play a fixed acknowledgement first, then enter the
     * command-listening state. The wake word and the prompt are never uploaded;
     * only the assistant's spoken command is sent after endpointing.
     */
    fun startWakeCommand(sessionId: String, prompt: String = WAKE_PROMPT) {
        if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) return
        localTts.stop()
        stopRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        lastTranscript = null
        lastReply = null
        this.sessionId = sessionId
        turnId = UUID.randomUUID().toString()
        val token = turnId
        post(VoiceUiState(phase = VoicePhase.ACKNOWLEDGING, label = "已唤醒，正在应答…", transcript = null, reply = null))
        // Fallback in case the TTS callback never fires; usually it fires right after the prompt.
        main.postDelayed({
            if (turnId == token && phase == VoicePhase.ACKNOWLEDGING) beginCommandSocket(token)
        }, 2500)
        localTts.speak(prompt) {
            if (turnId == token && phase == VoicePhase.ACKNOWLEDGING) {
                // Leave a short guard gap so the prompt's speaker tail is not captured.
                main.postDelayed({
                    if (turnId == token && phase == VoicePhase.ACKNOWLEDGING) beginCommandSocket(token)
                }, 200)
            }
        }
    }

    private fun beginCommandSocket(token: String) {
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "请说指令…", transcript = null, reply = null))
        openVoiceSocket()
    }

    private fun openVoiceSocket() {
        val request = try {
            Request.Builder().url(voiceUrl()).build()
        } catch (e: Exception) {
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音地址无效（点按重试）"))
            return
        }
        socket = http.newWebSocket(request, listener)
    }

    fun stop() {
        when (phase) {
            VoicePhase.CONNECTING -> {
                stopRequested = true
                try {
                    socket?.close(1000, "cancelled")
                } catch (_: Exception) {
                }
                post(VoiceUiState(phase = VoicePhase.IDLE, label = "按住说话（16k PCM）"))
            }
            VoicePhase.RECORDING -> {
                stopRequested = true
                post(VoiceUiState(phase = VoicePhase.WAITING, label = "等待回复…"))
            }
            else -> Unit
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (stopRequested) {
                webSocket.close(1000, "cancelled")
                return
            }
            val start = JSONObject()
                .put("v", 1)
                .put("type", "voice.start")
                .put("turn_id", turnId)
                .put("session_id", sessionId)
                .put("format", "pcm16")
                .put("sample_rate", SAMPLE_RATE)
                .put("channels", 1)
                .toString()
            webSocket.send(start)
            startRecording(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = try {
                JSONObject(text)
            } catch (_: Exception) {
                return
            }
            when (obj.optString("type")) {
                "voice.ready" -> {}
                "voice.transcript" -> {
                    lastTranscript = obj.optString("text")
                    main.post {
                        onState(
                            VoiceUiState(
                                phase = phase,
                                label = if (phase == VoicePhase.WAITING) "等待回复…" else "收到转写",
                                transcript = lastTranscript,
                                reply = lastReply,
                            ),
                        )
                    }
                }
                "voice.reply" -> {
                    lastReply = obj.optString("text")
                    Log.i(TAG, "voice.reply received: ${(lastReply ?: "").take(40)}")
                    serverDone = false
                    replyDone = false
                    // Text is synthesized locally on the watch (Sherpa-ONNX TTS engine),
                    // no PC-side TTS and no server PCM dependency. Strip Markdown so
                    // "**", backticks and bullets are not read aloud. Keep the turn
                    // active until the utterance finishes so the KWS mic stays paused.
                    localTts.speak(toSpeechText(lastReply ?: ""), onComplete = {
                        replyDone = true
                        main.post { finishIfDone() }
                    })
                    main.post {
                        onState(
                            VoiceUiState(
                                phase = VoicePhase.PLAYING,
                                label = "正在播放回复…",
                                transcript = lastTranscript,
                                reply = lastReply,
                            ),
                        )
                    }
                }
                "voice.done" -> {
                    serverDone = true
                    normalClose = true
                    try {
                        webSocket.close(1000, "done")
                    } catch (_: Exception) {
                    }
                    closeTrackAfterDrain()
                    main.post { finishIfDone() }
                }
                "voice.error" -> {
                    val msg = obj.optString("message", "语音服务错误")
                    post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音出错：$msg（点按重试）"))
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size == 0) return
            if (audioTrack == null) {
                startTrack()
                main.post {
                    onState(
                        VoiceUiState(
                            phase = VoicePhase.PLAYING,
                            label = "正在播放回复…",
                            transcript = lastTranscript,
                            reply = lastReply,
                        ),
                    )
                }
            }
            val data = bytes.toByteArray()
            audioTrack?.write(data, 0, data.size)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "voice ws failure: ${t.message}")
            if (normalClose) {
                releaseTrack()
                return
            }
            if (phase != VoicePhase.IDLE) {
                post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音连接失败（点按重试）", transcript = lastTranscript, reply = lastReply))
            }
            stopRequested = true
            releaseTrack()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "voice ws closed: $code $reason")
            if (!normalClose && (phase == VoicePhase.ACKNOWLEDGING || phase == VoicePhase.CONNECTING || phase == VoicePhase.RECORDING || phase == VoicePhase.WAITING)) {
                post(VoiceUiState(phase = VoicePhase.IDLE, label = "按住说话（16k PCM）", transcript = lastTranscript, reply = lastReply))
            }
            stopRequested = true
            releaseTrack()
        }
    }

    private fun startRecording(webSocket: WebSocket) {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, CHUNK_BYTES * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
            )
        } catch (e: Exception) {
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "无法创建录音器（点按重试）", transcript = null, reply = null))
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "录音器初始化失败（检查麦克风权限）"))
            return
        }
        try {
            recorder.startRecording()
        } catch (e: Exception) {
            recorder.release()
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "无法开始录音（点按重试）"))
            return
        }
        post(VoiceUiState(phase = VoicePhase.RECORDING, label = if (commandMode) "请说指令…" else "● 录音中 0.0s · 松开停止"))
        recordThread = Thread {
            val buffer = ByteArray(CHUNK_BYTES)
            var lastUpdate = 0L
            val preRoll = java.util.ArrayDeque<ByteArray>()
            val captureStart = System.currentTimeMillis()
            var speechStartAt = 0L
            var lastVoiceAt = 0L
            var onsetStreak = 0
            var vadDebugTick = 0
            try {
                while (!stopRequested) {
                    val n = recorder.read(buffer, 0, buffer.size)
                    if (n <= 0) continue
                    val chunk = buffer.copyOf(n)
                    val now = System.currentTimeMillis()
                    if (commandMode) {
                        val rms = rms16(chunk, n)
                        if (++vadDebugTick >= 10) {
                            vadDebugTick = 0
                            Log.d(TAG, "vad rms=%.0f speech=%b".format(rms, speechDetected))
                        }
                        if (!speechDetected) {
                            preRoll.addLast(chunk)
                            while (preRoll.size > PREROLL_CHUNKS) preRoll.removeFirst()
                            // Require two consecutive loud frames (200 ms) so a single
                            // click or speaker transient does not end the listening window.
                            if (rms >= ONSET_RMS) onsetStreak++ else onsetStreak = 0
                            if (onsetStreak >= 2) {
                                speechDetected = true
                                speechStartAt = now
                                lastVoiceAt = now
                                Log.i(TAG, "command onset rms=%.0f preRoll=%d streak=%d".format(rms, preRoll.size, onsetStreak))
                                while (preRoll.isNotEmpty()) {
                                    val c = preRoll.removeFirst()
                                    webSocket.send(c.toByteString())
                                    bytesSent += c.size
                                }
                                main.post { onState(VoiceUiState(phase = VoicePhase.RECORDING, label = "● 正在聆听指令…")) }
                            } else if (now - captureStart >= NO_SPEECH_TIMEOUT_MS) {
                                noSpeech = true
                                Log.i(TAG, "command listen timeout: no speech (%.0f ms)".format(now - captureStart))
                                break
                            }
                        } else {
                            webSocket.send(chunk.toByteString())
                            bytesSent += n
                            if (rms >= KEEP_RMS) lastVoiceAt = now
                            val silence = now - lastVoiceAt
                            if (silence >= SILENCE_END_MS) {
                                Log.i(TAG, "command endpoint: silence=%d ms bytes=%d last_rms=%.0f".format(silence, bytesSent, rms))
                                break
                            }
                            if (now - speechStartAt >= MAX_COMMAND_MS) {
                                Log.i(TAG, "command endpoint: max duration bytes=%d last_rms=%.0f".format(bytesSent, rms))
                                break
                            }
                            if (now - lastUpdate >= 300) {
                                lastUpdate = now
                                val secs = (now - speechStartAt) / 1000.0
                                main.post {
                                    onState(
                                        VoiceUiState(
                                            phase = VoicePhase.RECORDING,
                                            label = "● 正在聆听指令 %.1fs".format(secs),
                                        ),
                                    )
                                }
                            }
                        }
                    } else {
                        webSocket.send(chunk.toByteString())
                        bytesSent += n
                        if (now - lastUpdate >= 250) {
                            lastUpdate = now
                            val secs = bytesSent / (SAMPLE_RATE * 2.0)
                            main.post {
                                onState(
                                    VoiceUiState(
                                        phase = VoicePhase.RECORDING,
                                        label = "● 录音中 %.1fs · 松开停止".format(secs),
                                    ),
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
                if (!released && phase != VoicePhase.ERROR) {
                    if (commandMode) {
                        if (noSpeech || !speechDetected || bytesSent < MIN_VOICE_BYTES) {
                            try {
                                webSocket.close(1000, if (noSpeech) "no-speech" else "too-short")
                            } catch (_: Exception) {
                            }
                            post(
                                VoiceUiState(
                                    phase = VoicePhase.IDLE,
                                    label = if (noSpeech) "未听到指令 · 说唤醒词再试" else "按住说话（16k PCM）",
                                    transcript = lastTranscript,
                                    reply = lastReply,
                                ),
                            )
                        } else {
                            post(VoiceUiState(phase = VoicePhase.WAITING, label = "等待回复…", transcript = lastTranscript, reply = lastReply))
                            try {
                                webSocket.send(
                                    JSONObject()
                                        .put("v", 1)
                                        .put("type", "voice.end")
                                        .put("turn_id", turnId)
                                        .toString(),
                                )
                            } catch (_: Exception) {
                            }
                        }
                    } else if (bytesSent < MIN_VOICE_BYTES) {
                        // A scroll gesture starting on the voice button cancels the press
                        // quickly. Drop sub-0.3s recordings instead of creating chat noise.
                        try {
                            webSocket.close(1000, "too-short")
                        } catch (_: Exception) {
                        }
                        post(VoiceUiState(phase = VoicePhase.IDLE, label = "按住说话（16k PCM）", transcript = lastTranscript, reply = lastReply))
                    } else {
                        try {
                            webSocket.send(
                                JSONObject()
                                    .put("v", 1)
                                    .put("type", "voice.end")
                                    .put("turn_id", turnId)
                                    .toString(),
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }.apply { start() }
    }

    private fun toSpeechText(raw: String): String {
        var s = raw.replace(Regex("```[\\s\\S]*?```"), " 代码已显示在屏幕上。")
        s = s.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
        s = s.replace(Regex("[*`#>_~]"), "")
        s = s.replace(Regex("(?m)^\\s*[-+]\\s+"), "")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun rms16(data: ByteArray, len: Int): Double {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < len) {
            val s = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xff)).toShort().toInt()
            sum += s.toDouble() * s
            count++
            i += 2
        }
        return if (count == 0) 0.0 else kotlin.math.sqrt(sum / count)
    }

    private fun finishIfDone() {
        if (!serverDone || !replyDone) return
        if (phase == VoicePhase.IDLE || phase == VoicePhase.ERROR) return
        post(
            VoiceUiState(
                phase = VoicePhase.IDLE,
                label = "按住说话（16k PCM）",
                transcript = lastTranscript,
                reply = lastReply,
            ),
        )
    }

    private fun startTrack() {
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    // Route TTS replies through the Assistant volume category instead of
                    // the media/voice-call stream (Wear OS volume settings: 语音助手).
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, CHUNK_BYTES * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack = track
        Log.i(TAG, "AudioTrack ready: usage=${track.audioAttributes.usage} contentType=${track.audioAttributes.contentType} stream=${track.audioAttributes}")
        try {
            track.play()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack play failed: ${e.message}")
        }
    }

    private fun closeTrackAfterDrain() {
        main.postDelayed({
            try {
                audioTrack?.stop()
            } catch (_: Exception) {
            }
            try {
                audioTrack?.release()
            } catch (_: Exception) {
            }
            audioTrack = null
        }, 300)
    }

    private fun releaseTrack() {
        try {
            audioTrack?.stop()
        } catch (_: Exception) {
        }
        try {
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }

    fun release() {
        released = true
        stopRequested = true
        localTts.shutdown()
        try {
            recordThread?.interrupt()
        } catch (_: Exception) {
        }
        try {
            socket?.close(1000, "release")
        } catch (_: Exception) {
        }
        socket = null
        releaseTrack()
        try {
            http.dispatcher.cancelAll()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "VoiceController"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_BYTES = 3200 // 100 ms of 16 kHz mono PCM16
        private const val MIN_VOICE_BYTES = SAMPLE_RATE * 2 * 3 / 10 // ignore < 0.3 s accidental presses
        private const val WAKE_PROMPT = "我在，请说。"
        private const val ONSET_RMS = 400.0
        private const val KEEP_RMS = 200.0
        private const val PREROLL_CHUNKS = 3
        private const val NO_SPEECH_TIMEOUT_MS = 6000L
        private const val SILENCE_END_MS = 650L
        private const val MAX_COMMAND_MS = 8000L
    }
}
