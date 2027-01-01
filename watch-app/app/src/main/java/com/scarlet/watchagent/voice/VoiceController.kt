package com.scarlet.watchagent.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.scarlet.watchagent.device.AudioSettings
import com.scarlet.watchagent.device.MediaInfo
import com.scarlet.watchagent.device.LocalVoiceCommands
import com.scarlet.watchagent.health.HealthManager
import com.scarlet.watchagent.health.ReminderManager
import com.scarlet.watchagent.network.AgentRuntime
import com.scarlet.watchagent.weather.PixelWeather
import java.io.ByteArrayOutputStream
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
    /** True for the in-conversation "voice input" (transcribe-only) module, which
     * is deliberately separate from the wake-word/quick-voice assistant orb. */
    val conversation: Boolean = false,
    /** True for the full-screen phone-call mode (hides the orb overlay). */
    val phone: Boolean = false,
)

/**
 * Voice MVP: tap to start PCM16 capture, stream binary frames over /ws/voice, then play
 * the echoed response from the gateway. Keep this simple and half-duplex; Opus/AEC later.
 */
class VoiceController(
    private val context: Context,
    private val onState: (VoiceUiState) -> Unit,
    private val onFinalTranscript: ((String) -> Unit)? = null,
    private val onVoiceAction: ((JSONObject) -> Unit)? = null,
    private val onPhoneHangupFinished: (() -> Unit)? = null,
) {
    private val main = Handler(Looper.getMainLooper())

    private var socket: WebSocket? = null
    private var recordThread: Thread? = null
    @Volatile private var recordGeneration = 0
    @Volatile private var localAsyncPending = false
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var vadEngine: VadEngine? = null
    private var vadInitFailed = false

    /** Lazily load the Silero VAD once; if it fails, callers fall back to relaxed energy VAD. */
    private fun ensureVad(): VadEngine? {
        if (vadEngine != null) return vadEngine
        if (vadInitFailed) return null
        return try {
            VadEngine(context).also { it.init() }.also { vadEngine = it }
        } catch (t: Throwable) {
            vadInitFailed = true
            Log.w(TAG, "Silero VAD init failed, fallback to energy VAD: ${t.message}")
            null
        }
    }
    @Volatile private var stopRequested = false
    /**
     * Set by a single tap (or a second tap on the composer mic) while the input
     * is still open. The capture loop then ends the utterance through the normal
     * voice.end path; it never closes the socket the way stopRequested does.
     */
    @Volatile private var finishInputRequested = false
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
    @Volatile private var followUpRequested = false
    @Volatile private var followUpMode = false
    @Volatile private var followUpCount = 0
    @Volatile private var turnCancelled = false
    @Volatile private var transcriptOnly = false
    @Volatile private var phoneCall = false
    @Volatile private var phoneMuted = false
    @Volatile private var localPhoneSkipTurn = false
    @Volatile private var phoneProactive = true
    @Volatile private var phoneConnectTonePlayed = false
    @Volatile private var phoneHangupPending = false
    @Volatile private var phoneHangupCompleted = false
    @Volatile private var replyExpected = false
    @Volatile private var assistantSoftwareGain = 1.0f
    // Server-side TTS playback + early command listening (echo-filtered).
    private val replyPcm = ByteArrayOutputStream()
    @Volatile private var replyPlaying = false
    @Volatile private var playbackStop = false
    @Volatile private var playbackThread: Thread? = null
    @Volatile private var replyEnvelope: FloatArray? = null
    @Volatile private var listenAfterPlayback = false
    @Volatile private var playbackEndedSignal = false
    @Volatile private var silentAfterPlayback = false
    /** True while the short pre-made ACK is playing: never treat its echo as user speech. */
    @Volatile private var suppressBargeInWhilePlaying = false
    private var pendingPlaybackPcm: ByteArray? = null
    private var pendingPlaybackEnv: FloatArray? = null
    // Progressive playback: server streams 16k PCM chunks while Qwen is still
    // synthesizing. Playback starts on the first chunk instead of waiting for
    // voice.done; old servers that send everything at once still work.
    private val playbackQueue = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
    @Volatile private var streamPlaybackStarted = false
    @Volatile private var streamInputEnded = false
    @Volatile private var replyHeaderReceived = false
    @Volatile private var streamBytesWritten = 0L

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
        // Voice service is deployed on PCSERVER (10.13.24.1:8766); control-plane
        // (DSH sessions) stays on the local gateway. Override via prefs if needed.
        val custom = context.getSharedPreferences("agent_runtime", Context.MODE_PRIVATE)
            .getString("voice_endpoint", null)
        if (!custom.isNullOrBlank()) {
            return when (custom) {
                "ws://10.13.24.1:8766/ws/voice" -> "wss://10.13.24.1:8766/ws/voice"
                else -> custom
            }
        }
        return DEFAULT_VOICE_ENDPOINT
    }

    private fun authToken(): String =
        context.getSharedPreferences("agent_runtime", Context.MODE_PRIVATE)
            .getString("auth_token", "") ?: ""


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
        stopReplyPlayback()
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = false
        speechDetected = false
        noSpeech = false
        followUpRequested = false
        followUpMode = false
        followUpCount = 0
        turnCancelled = false
        transcriptOnly = false
        phoneCall = false
        phoneMuted = false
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
        stopReplyPlayback()
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        followUpRequested = false
        followUpMode = false
        followUpCount = 0
        turnCancelled = false
        transcriptOnly = false
        lastTranscript = null
        lastReply = null
        silentAfterPlayback = false
        listenAfterPlayback = true
        phoneCall = false
        phoneMuted = false
        suppressBargeInWhilePlaying = true
        this.sessionId = sessionId
        turnId = UUID.randomUUID().toString()
        // Pre-made acknowledgement PCM (no TTS synthesis, no watch-side engine).
        val ack = loadAssetPcm("voice/ack_wozai.pcm")
        pendingPlaybackPcm = ack.takeIf { it.isNotEmpty() }
        pendingPlaybackEnv = pendingPlaybackPcm?.let { buildEnvelope(it) }
        post(VoiceUiState(phase = VoicePhase.ACKNOWLEDGING, label = "已唤醒，正在应答…", transcript = null, reply = null))
        // Connect and open the mic immediately; the ACK plays locally while the
        // command listener filters the ACK echo and starts on the user's voice.
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "请说指令…", transcript = null, reply = null))
        openVoiceSocket()
    }

    /**
     * One-tap entry (Tile / complication / notification / in-app button):
     * no wake word and no acknowledgement prompt — connect, listen with VAD,
     * and let the reply / follow_up flow work exactly like a wake turn.
     */
    fun startQuickCommand() {
        if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) return
        stopReplyPlayback()
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        followUpRequested = false
        followUpMode = false
        followUpCount = 0
        turnCancelled = false
        transcriptOnly = false
        lastTranscript = null
        lastReply = null
        silentAfterPlayback = false
        listenAfterPlayback = false
        phoneCall = false
        phoneMuted = false
        suppressBargeInWhilePlaying = false
        pendingPlaybackPcm = null
        pendingPlaybackEnv = null
        this.sessionId = ""
        turnId = UUID.randomUUID().toString()
        post(VoiceUiState(
            phase = VoicePhase.CONNECTING,
            label = "请说指令…",
            transcript = null,
            reply = null,
        ))
        openVoiceSocket()
    }

    /**
     * In-conversation voice input (DSH session composer): transcribe only.
     * Never calls the standalone VoiceAgent, never speaks TTS; the final text is
     * delivered to the session composer as an editable draft.
     */
    fun startConversationInput(sessionId: String) {
        if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) return
        stopReplyPlayback()
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        followUpRequested = false
        followUpMode = false
        followUpCount = 0
        turnCancelled = false
        transcriptOnly = true
        lastTranscript = null
        lastReply = null
        silentAfterPlayback = false
        listenAfterPlayback = false
        phoneCall = false
        phoneMuted = false
        suppressBargeInWhilePlaying = false
        pendingPlaybackPcm = null
        pendingPlaybackEnv = null
        this.sessionId = sessionId
        turnId = UUID.randomUUID().toString()
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "语音输入：连接…", transcript = null, reply = null))
        openVoiceSocket()
    }

    /**
     * Phone-call mode: a continuous, hands-free conversation with the voice model.
     * Unlike quick voice, every reply automatically re-opens the microphone on the
     * same socket, silence never closes the call, and speech during playback
     * interrupts the assistant (barge-in). Mute and hang-up are controlled from
     * VoiceRuntime / the in-app call screen.
     */
    fun startPhoneCall() {
        if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) return
        stopReplyPlayback()
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        followUpRequested = false
        followUpMode = true
        followUpCount = 0
        turnCancelled = false
        transcriptOnly = false
        phoneCall = true
        phoneMuted = false
        localPhoneSkipTurn = false
        localAsyncPending = false
        phoneConnectTonePlayed = false
        phoneHangupPending = false
        phoneHangupCompleted = false
        replyExpected = false
        lastTranscript = null
        lastReply = null
        silentAfterPlayback = false
        listenAfterPlayback = true
        suppressBargeInWhilePlaying = false
        playbackEndedSignal = false
        pendingPlaybackPcm = null
        pendingPlaybackEnv = null
        this.sessionId = ""
        turnId = UUID.randomUUID().toString()
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "正在接通…", transcript = null, reply = null))
        openVoiceSocket()
    }

    fun setPhoneMuted(muted: Boolean) {
        phoneMuted = muted
        Log.i(TAG, "phone muted=$muted")
    }

    /** Whether the call may open a topic after a long silence. */
    fun setPhoneProactive(enabled: Boolean) {
        phoneProactive = enabled
        Log.i(TAG, "phone proactive=$enabled")
    }

    /** Phone mode: speak the farewell first, then play a drop tone and hang up. */
    fun requestPhoneHangup() {
        if (!phoneCall) return
        phoneHangupPending = true
        Log.i(TAG, "phone hangup requested; will end after reply finishes")
        if (!replyExpected && replyDone && !replyPlaying) completePhoneHangup()
    }

    /** Re-open the microphone for a follow-up turn decided by the AI. */
    private fun startFollowUp() {
        if (released) return
        followUpRequested = false
        followUpCount += 1
        followUpMode = true
        listenAfterPlayback = true
        silentAfterPlayback = false
        pendingPlaybackPcm = null
        pendingPlaybackEnv = null
        // Fallback when the reply had no server PCM (e.g. TTS failed/none).
        val oldSocket = socket
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        turnCancelled = false
        lastTranscript = null
        // Keep lastReply: the orb can still show the assistant's question while
        // listening for the follow-up, until the first partial transcript arrives.
        turnId = UUID.randomUUID().toString()
        post(VoiceUiState(phase = VoicePhase.CONNECTING, label = "请继续说…", transcript = null, reply = null))
        openVoiceSocket()
        try {
            oldSocket?.close(1000, "followup")
        } catch (_: Exception) {
        }
    }

    /**
     * Force-stop the current voice turn (TTS playback, pending WebSocket, mic).
     * Does not post a VoiceUiState: VoiceRuntime.cancel() posts IDLE for a user
     * cancel, while a wake-word interrupt passes the state into a new wake turn.
     */
    /** Resume phone-mode listening after an async local action finished (e.g. Amap candidate search). */
    fun resumeAfterLocalAsync() {
        main.post {
            if (!localAsyncPending) return@post
            localAsyncPending = false
            if (!phoneCall) {
                localPhoneSkipTurn = false
                return@post
            }
            if (socket == null || turnCancelled || released) return@post
            if (!serverDone) {
                Log.i(TAG, "local async action finished; waiting for server voice.done")
                return@post
            }
            localPhoneSkipTurn = false
            Log.i(TAG, "local async action finished; resume phone listening")
            startPhoneListening()
        }
    }

    fun cancelForInterrupt() {
        turnCancelled = true
        stopRequested = true
        recordGeneration++
        localAsyncPending = false
        stopReplyPlayback()
        pendingPlaybackPcm = null
        pendingPlaybackEnv = null
        val oldSocket = socket
        socket = null
        try {
            oldSocket?.close(1000, "interrupted")
        } catch (_: Exception) {
        }
        try {
            recordThread?.interrupt()
        } catch (_: Exception) {
        }
        releaseTrack()
        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null
        phase = VoicePhase.IDLE
        normalClose = false
        serverDone = true
        replyDone = true
        followUpRequested = false
        followUpMode = false
        phoneCall = false
        phoneMuted = false
        localPhoneSkipTurn = false
        phoneHangupPending = false
        phoneHangupCompleted = false
        replyExpected = false
    }

    /** Build the voice.start payload for a fresh socket or a reused follow-up turn. */
    private fun buildStartMessage(): String {
        val ctx = if (transcriptOnly) JSONObject() else try {
            JSONObject(VoiceRuntime.currentWatchContext()?.toString() ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        if (!transcriptOnly) refreshDeviceContext(ctx)
        val start = JSONObject()
            .put("v", 1)
            .put("type", "voice.start")
            .put("turn_id", turnId)
            .put("session_id", sessionId)
            .put("format", "pcm16")
            .put("sample_rate", SAMPLE_RATE)
            .put("channels", 1)
            .put("mode", if (transcriptOnly) "transcribe" else "assistant")
        if (phoneCall) {
            start.put("phone", true)
            ctx.put("phone_mode", true)
            ctx.put("phone_proactive", phoneProactive)
        }
        start.put("context", ctx)
        return start.toString()
    }

    private fun openVoiceSocket() {
        replyHeaderReceived = false
        streamPlaybackStarted = false
        streamInputEnded = false
        streamBytesWritten = 0L
        playbackQueue.clear()
        val url = voiceUrl()
        val request = try {
            val builder = Request.Builder().url(url)
            val token = authToken()
            if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
            builder.build()
        } catch (e: Exception) {
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音地址无效（点按重试）"))
            return
        }
        socket = com.scarlet.watchagent.network.PublicNet.clientFor(url).newWebSocket(request, listener)
    }

    fun stop() {
        when (phase) {
            VoicePhase.CONNECTING -> {
                stopRequested = true
                try {
                    socket?.close(1000, "cancelled")
                } catch (_: Exception) {
                }
                post(VoiceUiState(phase = VoicePhase.IDLE, label = if (transcriptOnly) "语音输入已取消" else "按住说话（16k PCM）"))
            }
            VoicePhase.RECORDING -> {
                stopRequested = true
                post(VoiceUiState(phase = VoicePhase.WAITING, label = if (transcriptOnly) "语音输入：识别中…" else "等待回复…"))
                if (transcriptOnly) {
                    // Safety: never leave the conversation composer locked if the
                    // transcribe-only server answer is lost on the network.
                    armTranscriptOnlyWatchdog()
                }
            }
            else -> Unit
        }
    }

    /**
     * Early end of the current input (single tap on the voice orb, or tapping
     * the composer mic again while it is listening). Unlike [stop] this does
     * not set stopRequested and never closes the socket: the capture loop
     * flushes what has been recorded, sends `voice.end` and the turn continues
     * to transcript/reply as usual. Returns true when the tap was consumed by
     * an input phase (ACKNOWLEDGING / CONNECTING / RECORDING).
     */
    fun requestFinishInput(): Boolean {
        val p = phase
        if (p != VoicePhase.ACKNOWLEDGING && p != VoicePhase.CONNECTING && p != VoicePhase.RECORDING) {
            Log.i(TAG, "finish input ignored phase=$p")
            return false
        }
        finishInputRequested = true
        Log.i(TAG, "finish input requested phase=$p bytesSent=$bytesSent speech=$speechDetected")
        return true
    }

    /** Safety: never leave the conversation composer locked if the transcribe-only
     * server answer is lost on the network. */
    private fun armTranscriptOnlyWatchdog() {
        if (!transcriptOnly) return
        val tid = turnId
        main.postDelayed({
            if (transcriptOnly && turnId == tid && phase == VoicePhase.WAITING) {
                Log.w(TAG, "transcript-only timeout; releasing conversation input")
                normalClose = true
                try { socket?.close(1000, "timeout") } catch (_: Exception) {}
                post(VoiceUiState(phase = VoicePhase.IDLE, label = "语音输入超时", transcript = lastTranscript, reply = null))
            }
        }, 8000L)
    }

    /**
     * Overwrites the fields the gateway uses to decide whether a device action
     * can succeed. Built at send time so it also works from the wake-word
     * overlay when AgentApp's UI (and its context provider) is not composed,
     * and so a permission granted between turns is seen immediately.
     */
    private fun refreshDeviceContext(ctx: JSONObject) {
        val app = context.applicationContext
        runCatching { ctx.put("can_write_settings", Settings.System.canWrite(app)) }
        val nm = app.getSystemService(NotificationManager::class.java)
        runCatching { ctx.put("notification_policy_access", nm?.isNotificationPolicyAccessGranted == true) }
        runCatching { ctx.put("overlay", Settings.canDrawOverlays(app)) }
        runCatching {
            val raw = Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            ctx.put("brightness", ((raw * 100 + 127) / 255).coerceIn(0, 100))
        }
        runCatching {
            ctx.put("dnd", nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        // Pixel Weather (watch) exposes its synced snapshot through a read-only
        // ContentProvider. Include it so "天气怎么样" is answered for the city
        // the watch already shows instead of asking the user where they are.
        runCatching {
            val weather = PixelWeather.read(app)
            if (weather != null) ctx.put("pixel_weather", weather)
        }
        Log.i(
            TAG,
            "voice context device: canWrite=${ctx.optBoolean("can_write_settings")}" +
                " policy=${ctx.optBoolean("notification_policy_access")}" +
                " overlay=${ctx.optBoolean("overlay")} brightness=${ctx.opt("brightness")}" +
                " dnd=${ctx.optBoolean("dnd")}",
        )
        Log.i(TAG, "voice context pixel_weather: ${ctx.optJSONObject("pixel_weather")?.toString() ?: "none"}")
        runCatching {
            val audio = AudioSettings.snapshot(app)
            ctx.put("audio_volume", audio)
            Log.i(TAG, "voice context audio_volume: $audio")
        }
        runCatching {
            HealthManager.refreshAsync(app)
            val health = HealthManager.snapshot(app)
            ctx.put("health", health)
            ctx.put("device_info", HealthManager.deviceInfo(app))
            ctx.put("reminders", ReminderManager.listSorted(app))
            Log.i(TAG, "voice context health: $health")
        }
        runCatching {
            val media = MediaInfo.current(app)
            if (media != null) {
                ctx.put("media", media)
                Log.i(TAG, "voice context media: $media")
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "voice ws open turn=$turnId stopRequested=$stopRequested pending=${pendingPlaybackPcm?.size}")
            if (stopRequested) {
                webSocket.close(1000, "cancelled")
                return
            }
            webSocket.send(buildStartMessage())
            startRecording(webSocket)
            val pending = pendingPlaybackPcm
            if (pending != null) {
                val env = pendingPlaybackEnv ?: buildEnvelope(pending)
                pendingPlaybackPcm = null
                pendingPlaybackEnv = null
                startPlayback(pending, env)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== socket) return
            val obj = try {
                JSONObject(text)
            } catch (_: Exception) {
                return
            }
            when (obj.optString("type")) {
                "voice.ready" -> {
                    if (phoneCall && !phoneConnectTonePlayed) {
                        phoneConnectTonePlayed = true
                        Log.i(TAG, "phone connected: playing connect tone")
                        PhoneTones.playConnect()
                    }
                }
                "voice.partial" -> {
                    val partial = obj.optString("text").trim()
                    val current = lastTranscript.orEmpty()
                    // Accept extensions and server-confirmed same-or-larger corrections.
                    // Ignore shorter partials during speech: they made the subtitle
                    // jump backwards; the final voice.transcript is authoritative and
                    // may correct everything at the end of the turn.
                    val acceptPartial = partial.isNotEmpty() && partial != current &&
                        (current.isEmpty() || partial.length >= current.length)
                    if (acceptPartial) {
                        lastTranscript = partial
                        Log.i(TAG, "voice.partial: $partial")
                        post(
                            VoiceUiState(
                                phase = if (phase == VoicePhase.IDLE) VoicePhase.RECORDING else phase,
                                label = if (transcriptOnly) "语音输入…" else if (followUpMode) "请继续说…" else "请说指令…",
                                transcript = partial,
                                reply = null,
                            ),
                        )
                    }
                }
                "voice.transcript" -> {
                    lastTranscript = obj.optString("text")
                    // Fast local routing for NetEase/Amap commands: execute on the
                    // watch and confirm through the same server TTS (voice.speak),
                    // without waiting for the cloud LLM or letting it answer.
                    if (!transcriptOnly) {
                        val local = LocalVoiceCommands.parse(lastTranscript.orEmpty())
                        if (local != null) {
                            lastReply = local.confirmation
                            val isAsync = local.action.optString("action") == "amap_search_options"
                            if (phoneCall) {
                                // Inside a phone call, keep the socket alive: execute locally, ignore the
                                // server's/LLM's reply for this turn, then resume listening after it ends.
                                localPhoneSkipTurn = true
                                localAsyncPending = isAsync
                                Log.i(TAG, "local voice command intercepted (phone): ${local.action} async=$isAsync")
                                main.post {
                                    onVoiceAction?.invoke(local.action)
                                    onState(VoiceUiState(
                                        phase = VoicePhase.RECORDING,
                                        label = "我在听…",
                                        transcript = lastTranscript,
                                        reply = local.confirmation,
                                    ))
                                }
                                main.postDelayed({
                                    if (localPhoneSkipTurn && phoneCall && socket === webSocket) {
                                        Log.w(TAG, "phone local command timeout, resume listening")
                                        localPhoneSkipTurn = false
                                        localAsyncPending = false
                                        startPhoneListening()
                                    }
                                }, if (isAsync) 30000L else 6000L)
                                return
                            }
                            Log.i(TAG, "local voice command intercepted: ${local.action}")
                            val cur = webSocket
                            socket = null
                            normalClose = true
                            stopRequested = true
                            serverDone = true
                            replyDone = true
                            followUpRequested = false
                            replyExpected = false
                            try { cur.close(1000, "local-command") } catch (_: Exception) {}
                            main.postDelayed({
                                runCatching { recordThread?.interrupt() }
                                stopReplyPlayback()
                                releaseTrack()
                                phase = VoicePhase.IDLE
                                onState(VoiceUiState(
                                    phase = VoicePhase.IDLE,
                                    label = "已完成",
                                    transcript = lastTranscript,
                                    reply = local.confirmation,
                                ))
                                onVoiceAction?.invoke(local.action)
                                if (local.confirmation.isNotBlank()) {
                                    ProactiveSpeaker.speak(context.applicationContext, local.confirmation) { ok ->
                                        Log.i(TAG, "local voice confirmation spoken ok=$ok")
                                    }
                                } else {
                                    Log.i(TAG, "local voice command will be answered by action callback: ${local.action}")
                                }
                            }, 90L)
                            return
                        }
                    }
                    main.post {
                        onState(
                            VoiceUiState(
                                phase = phase,
                                label = if (transcriptOnly) "语音输入：识别中…" else if (phase == VoicePhase.WAITING) "等待回复…" else "收到转写",
                                transcript = lastTranscript,
                                reply = if (transcriptOnly) null else lastReply,
                            ),
                        )
                    }
                }
                "voice.reply.append" -> {
                    val delta = obj.optString("delta")
                    if (localPhoneSkipTurn) return
                    if (delta.isNotEmpty()) {
                        lastReply = (lastReply ?: "") + delta
                        post(VoiceUiState(
                            phase = if (phase == VoicePhase.IDLE) VoicePhase.PLAYING else phase,
                            label = if (phase == VoicePhase.PLAYING) "正在接收回复…" else "收到回复",
                            transcript = lastTranscript,
                            reply = lastReply,
                        ))
                    }
                }
                "voice.action" -> {
                    if (localPhoneSkipTurn) { Log.i(TAG, "voice action ignored during local phone command"); return }
                    val action = obj.optJSONObject("action")
                    if (action != null) {
                        Log.i(TAG, "voice action: ${action.toString().take(160)}")
                        main.post { onVoiceAction?.invoke(action) }
                    }
                }
                "voice.reply" -> {
                    if (localPhoneSkipTurn) { Log.i(TAG, "voice.reply ignored during local phone command"); return }
                    replyExpected = true
                    lastReply = obj.optString("text")
                    followUpRequested = phoneCall || obj.optBoolean("follow_up", false)
                    val action = obj.optJSONObject("action")
                    if (action != null) {
                        Log.i(TAG, "voice action: ${action.toString().take(160)}")
                        main.post { onVoiceAction?.invoke(action) }
                    }
                    Log.i(TAG, "voice.reply received follow_up=$followUpRequested: ${(lastReply ?: "").take(40)}")
                    stopReplyPlayback()
                    playbackQueue.clear()
                    streamPlaybackStarted = false
                    streamInputEnded = false
                    streamBytesWritten = 0L
                    replyHeaderReceived = true
                    serverDone = false
                    replyDone = false
                    synchronized(replyPcm) { replyPcm.reset() }
                    // Server (10.13.24.1) synthesizes TTS and streams PCM after this.
                    // No watch-side TTS engine is used anymore.
                    Log.i(TAG, "voice.reply (server TTS) follow_up=$followUpRequested: ${(lastReply ?: "").take(40)}")
                    post(VoiceUiState(
                        phase = VoicePhase.PLAYING,
                        label = "正在接收回复…",
                        transcript = lastTranscript,
                        reply = lastReply,
                    ))
                }
                "voice.done" -> {
                    if (localPhoneSkipTurn) {
                        localPhoneSkipTurn = false
                        serverDone = true
                        replyDone = true
                        if (localAsyncPending) {
                            Log.i(TAG, "phone local async command still running: skip server reply, wait for action")
                            return
                        }
                        Log.i(TAG, "phone local command done: skip server reply and resume listening")
                        main.post {
                            if (phoneCall && !turnCancelled && socket === webSocket) startPhoneListening()
                        }
                        return
                    }
                    if (transcriptOnly) {
                        serverDone = true
                        normalClose = true
                        try {
                            webSocket.close(1000, "done")
                        } catch (_: Exception) {
                        }
                        val text = lastTranscript.orEmpty().trim()
                        main.post {
                            if (text.isNotEmpty()) onFinalTranscript?.invoke(text)
                            onState(VoiceUiState(phase = VoicePhase.IDLE, label = "语音输入完成", transcript = text, reply = null))
                        }
                        return
                    }
                    if (obj.has("follow_up")) {
                        followUpRequested = obj.optBoolean("follow_up", followUpRequested)
                    }
                    if (phoneCall) followUpRequested = true
                    val finalReply = obj.optString("text")
                    if (finalReply.isNotEmpty() && finalReply != lastReply) {
                        lastReply = finalReply
                        main.post {
                            onState(VoiceUiState(
                                phase = phase,
                                label = if (phase == VoicePhase.PLAYING) "正在播放回复…" else if (phase == VoicePhase.RECORDING) "请说指令…" else "收到回复",
                                transcript = lastTranscript,
                                reply = lastReply,
                            ))
                        }
                    }
                    serverDone = true
                    val pcmLen = synchronized(replyPcm) { replyPcm.size() }
                    if (pcmLen > 0) {
                        // Keep this socket open and reuse it for the next command
                        // turn (early listening). Opening a second socket here raced
                        // with the old socket's close/EOF callbacks and left
                        // stopRequested=true, producing "语音连接失败".
                        main.post { handleReplyDone() }
                    } else if (phoneCall) {
                        // Phone mode: silence/noise or a TTS-less turn must not hang
                        // up. Keep the socket alive and simply listen again.
                        main.post { handleReplyDone() }
                    } else {
                        normalClose = true
                        try {
                            webSocket.close(1000, "done")
                        } catch (_: Exception) {
                        }
                        main.post { handleReplyDone() }
                    }
                }
                "voice.error" -> {
                    val msg = obj.optString("message", "语音服务错误")
                    post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音出错：$msg（点按重试）"))
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket !== socket) return
            if (bytes.size == 0) return
            if (localPhoneSkipTurn) return
            val data = bytes.toByteArray()
            synchronized(replyPcm) { replyPcm.write(data) }
            if (replyHeaderReceived && !transcriptOnly && phase == VoicePhase.PLAYING) {
                // Start playing as soon as the first PCM chunk arrives; later
                // chunks are queued to the playback thread as they stream in.
                startStreamingPlaybackIfNeeded()
                playbackQueue.offer(data)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "voice ws failure same=${webSocket === socket} phase=$phase stop=$stopRequested err=${t.javaClass.simpleName}:${t.message}")
            if (webSocket !== socket) return
            localPhoneSkipTurn = false
            if (normalClose) {
                if (webSocket === socket) releaseTrack()
                return
            }
            if (webSocket === socket) {
                if (phase != VoicePhase.IDLE) {
                    post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音连接失败（点按重试）", transcript = lastTranscript, reply = lastReply))
                }
                stopRequested = true
                releaseTrack()
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "voice ws closed: $code $reason")
            if (webSocket !== socket) return
            localPhoneSkipTurn = false
            if (!normalClose && (phase == VoicePhase.ACKNOWLEDGING || phase == VoicePhase.CONNECTING || phase == VoicePhase.RECORDING || phase == VoicePhase.WAITING)) {
                if (phoneCall) {
                    post(VoiceUiState(phase = VoicePhase.ERROR, label = "通话已断开，点重试", transcript = lastTranscript, reply = lastReply))
                } else {
                    post(VoiceUiState(phase = VoicePhase.IDLE, label = "按住说话（16k PCM）", transcript = lastTranscript, reply = lastReply))
                }
            }
            stopRequested = true
            releaseTrack()
        }
    }

    private fun handleReplyDone() {
        if (turnCancelled || released) return
        if (phase == VoicePhase.IDLE || phase == VoicePhase.ERROR) return
        val pcm = synchronized(replyPcm) { replyPcm.toByteArray().also { replyPcm.reset() } }
        replyDone = true
        if (phoneCall && phoneHangupPending) {
            Log.i(TAG, "phone hangup pending: let farewell finish, do not reopen mic")
            if (pcm.isNotEmpty() && !streamPlaybackStarted) {
                val env = buildEnvelope(pcm)
                replyEnvelope = env
                listenAfterPlayback = false
                startPlayback(pcm, env)
            }
            finishStreamingPlaybackInput()
            if (pcm.isEmpty() && !streamPlaybackStarted) completePhoneHangup()
            return
        }
        if (pcm.isNotEmpty() && socket != null) {
            startEarlyListeningWithPlayback(pcm)
        } else if (phoneCall && socket != null) {
            startPhoneListening()
        } else if (followUpRequested && followUpCount < 6) {
            startFollowUp()
        } else {
            finishIfDone()
        }
        finishStreamingPlaybackInput()
    }

    /** Begin streaming AudioTrack playback at the very first received PCM chunk. */
    private fun startStreamingPlaybackIfNeeded() {
        if (streamPlaybackStarted) return
        streamPlaybackStarted = true
        streamInputEnded = false
        streamBytesWritten = 0L
        playbackStop = false
        replyPlaying = true
        if (audioTrack == null) startTrack()
        applyAssistantGain(AudioSettings.assistantGainPct(context))
        try {
            audioTrack?.play()
        } catch (e: Exception) {
            Log.w(TAG, "stream AudioTrack play failed: ${e.message}")
        }
        playbackThread = Thread({
            val track = audioTrack
            var firstLogged = false
            try {
                while (!playbackStop) {
                    val chunk = playbackQueue.poll(50, TimeUnit.MILLISECONDS)
                    if (chunk != null) {
                        if (chunk.isEmpty()) break
                        if (!firstLogged) {
                            firstLogged = true
                            Log.i(TAG, "stream playback first chunk bytes=${chunk.size}")
                        }
                        var off = 0
                        while (off < chunk.size && !playbackStop) {
                            val n = minOf(1600, chunk.size - off)
                            writePcmScaled(track, chunk, off, n)
                            off += n
                        }
                        streamBytesWritten += chunk.size
                    } else if (streamInputEnded) {
                        break
                    }
                }
                val totalFrames = (streamBytesWritten / 2).toInt()
                while (!playbackStop && replyPlaying) {
                    val head = try { track?.playbackHeadPosition ?: 0 } catch (_: Exception) { 0 }
                    if (head >= totalFrames - 80) break
                    Thread.sleep(20)
                }
            } catch (e: Exception) {
                Log.w(TAG, "stream playback error: ${e.message}")
            }
            val stopped = playbackStop
            if (!stopped) {
                replyPlaying = false
                Log.i(TAG, "stream playback finished bytes=$streamBytesWritten")
                main.post { onPlaybackFinished() }
            }
        }, "reply-playback").also { it.start() }
    }

    private fun finishStreamingPlaybackInput() {
        if (!streamPlaybackStarted) return
        streamInputEnded = true
        playbackQueue.offer(ByteArray(0))
    }

    /**
     * Server TTS finished: start local PCM playback AND immediately open a new
     * command socket while the reply is still playing. The recorder suppresses
     * playback echo until the user's voice (barge-in) is detected.
     */
    private fun startEarlyListeningWithPlayback(pcm: ByteArray) {
        if (released || turnCancelled) return
        val fu = followUpRequested || phoneCall
        followUpRequested = false
        if (fu && !phoneCall) followUpCount += 1
        followUpMode = fu
        listenAfterPlayback = fu
        silentAfterPlayback = false
        suppressBargeInWhilePlaying = false
        val sock = socket ?: return
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        turnCancelled = false
        lastTranscript = null
        playbackEndedSignal = false
        val env = buildEnvelope(pcm)
        replyEnvelope = env
        replyHeaderReceived = false
        turnId = UUID.randomUUID().toString()
        // Reuse the same reply WebSocket: send voice.start for the next turn and
        // listen while the reply PCM is still playing. This avoids the old-socket
        // EOF/close race that previously set stopRequested=true on a new socket.
        try {
            sock.send(buildStartMessage())
        } catch (t: Throwable) {
            Log.w(TAG, "reuse socket voice.start failed: ${t.message}")
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音连接失败（点按重试）"))
            return
        }
        startRecording(sock)
        if (!streamPlaybackStarted) {
            startPlayback(pcm, env)
        }
        post(VoiceUiState(
            phase = VoicePhase.PLAYING,
            label = if (phoneCall) "小腕正在说…" else if (fu) "正在播放回复…可直接说话" else "正在播放回复…",
            transcript = null, reply = lastReply,
        ))
    }

    /** Phone mode has no playback (noise/silence turn): reuse the same socket and listen again. */
    private fun startPhoneListening() {
        if (released || turnCancelled) return
        val sock = socket ?: return
        stopReplyPlayback()
        playbackQueue.clear()
        streamPlaybackStarted = false
        streamInputEnded = false
        streamBytesWritten = 0L
        replyHeaderReceived = false
        stopRequested = false
        finishInputRequested = false
        normalClose = false
        serverDone = false
        replyDone = true
        bytesSent = 0
        commandMode = true
        speechDetected = false
        noSpeech = false
        turnCancelled = false
        lastTranscript = null
        followUpMode = true
        listenAfterPlayback = true
        silentAfterPlayback = false
        suppressBargeInWhilePlaying = false
        playbackEndedSignal = false
        replyEnvelope = null
        replyPlaying = false
        turnId = UUID.randomUUID().toString()
        try {
            sock.send(buildStartMessage())
        } catch (t: Throwable) {
            Log.w(TAG, "phone reuse socket voice.start failed: ${t.message}")
            post(VoiceUiState(phase = VoicePhase.ERROR, label = "语音连接失败（点按重试）"))
            return
        }
        startRecording(sock)
        post(VoiceUiState(phase = VoicePhase.RECORDING, label = "我在听…", transcript = null, reply = null))
    }

    private fun loadAssetPcm(name: String): ByteArray {
        return try {
            context.assets.open(name).use { it.readBytes() }
        } catch (t: Throwable) {
            Log.w(TAG, "asset $name missing: ${t.message}")
            ByteArray(0)
        }
    }

    private fun buildEnvelope(pcm: ByteArray): FloatArray {
        val frames = (pcm.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        val env = FloatArray(frames)
        for (i in 0 until frames) {
            val off = i * CHUNK_BYTES
            env[i] = rms16At(pcm, off, minOf(CHUNK_BYTES, pcm.size - off)).toFloat()
        }
        return env
    }

    /** Play server/PCM audio via AudioTrack; playback position drives echo ref. */
    private fun startPlayback(pcm: ByteArray, env: FloatArray) {
        stopReplyPlayback()
        if (audioTrack == null) startTrack()
        applyAssistantGain(AudioSettings.assistantGainPct(context))
        replyEnvelope = env
        replyPlaying = true
        playbackStop = false
        try {
            audioTrack?.play()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack play failed: ${e.message}")
        }
        playbackThread = Thread({
            var off = 0
            val track = audioTrack
            try {
                while (off < pcm.size && !playbackStop) {
                    val n = minOf(1600, pcm.size - off)
                    writePcmScaled(track, pcm, off, n)
                    off += n
                }
                val totalFrames = pcm.size / 2
                while (!playbackStop && replyPlaying) {
                    val head = try { track?.playbackHeadPosition ?: 0 } catch (_: Exception) { 0 }
                    if (head >= totalFrames - 80) break
                    Thread.sleep(20)
                }
            } catch (e: Exception) {
                Log.w(TAG, "playback error: ${e.message}")
            }
            val stopped = playbackStop
            if (!stopped) {
                replyPlaying = false
                main.post { onPlaybackFinished() }
            }
        }, "reply-playback").also { it.start() }
    }

    private fun stopReplyPlayback() {
        playbackStop = true
        replyPlaying = false
        streamInputEnded = true
        playbackQueue.offer(ByteArray(0))
        playbackThread = null
        releaseTrack()
    }

    private fun completePhoneHangup() {
        if (phoneHangupCompleted) return
        phoneHangupCompleted = true
        phoneHangupPending = false
        replyExpected = false
        Log.i(TAG, "phone hangup now: playing hangup tone and ending call")
        PhoneTones.playHangup()
        main.postDelayed({
            if (!released && phoneCall) onPhoneHangupFinished?.invoke()
        }, 280L)
    }

    private fun onPlaybackFinished() {
        if (turnCancelled || released) return
        replyPlaying = false
        replyExpected = false
        if (phoneCall && phoneHangupPending) {
            Log.i(TAG, "phone hangup: farewell playback finished")
            completePhoneHangup()
            return
        }
        if (listenAfterPlayback) {
            playbackEndedSignal = true
            main.post {
                if (!turnCancelled && phase == VoicePhase.PLAYING) {
                    onState(VoiceUiState(
                        phase = VoicePhase.RECORDING,
                        label = if (phoneCall) "我在听…" else if (followUpMode) "请继续说…" else "请说指令…",
                        transcript = lastTranscript, reply = lastReply,
                    ))
                }
            }
        } else {
            // Reply is done and it did not ask for a follow-up: close the early
            // listen turn quietly (no "未听到指令" prompt).
            silentAfterPlayback = true
            noSpeech = true
            stopRequested = true
        }
        closeTrackAfterDrain()
    }

    private fun startRecording(webSocket: WebSocket) {
        val gen = ++recordGeneration
        val previousThread = recordThread
        if (previousThread != null && previousThread !== Thread.currentThread()) {
            runCatching { previousThread.interrupt() }
            Log.i(TAG, "new recording generation=$gen (cancelling previous thread)")
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, CHUNK_BYTES * 2)
        // Keep VOICE_RECOGNITION: VOICE_COMMUNICATION on SM-L310 (Wear OS 7)
        // delivered near-silent mic samples (rms ~12-120) and commands were lost.
        val source = MediaRecorder.AudioSource.VOICE_RECOGNITION
        val recorder = try {
            AudioRecord(
                source,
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
        if (commandMode) {
            val available = AcousticEchoCanceler.isAvailable()
            var enabled = false
            if (available) {
                try {
                    echoCanceler?.release()
                    echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.also {
                        it.enabled = true
                        enabled = it.enabled
                    }
                } catch (_: Exception) {
                }
            }
            Log.i(TAG, "command audio source=$source AEC available=$available enabled=$enabled")
        }
        val threadEchoCanceler = echoCanceler
        post(VoiceUiState(phase = VoicePhase.RECORDING, label = if (transcriptOnly) "语音输入：请说话…" else if (commandMode) (if (followUpMode) "请继续说…" else "请说指令…") else "● 录音中 0.0s · 松开停止"))
        val sileroVad = if (commandMode) ensureVad() else null
        sileroVad?.reset()
        recordThread = Thread {
            val buffer = ByteArray(CHUNK_BYTES)
            var lastUpdate = 0L
            val preRoll = java.util.ArrayDeque<ByteArray>()
            val captureStart = System.currentTimeMillis()
            var listenStart = captureStart
            var ttsGuardUntil = 0L
            var speechStartAt = 0L
            var lastVoiceAt = 0L
            var onsetStreak = 0
            var vadDebugTick = 0
            var noiseFloor = 80.0
            var bargeStreak = 0
            var echoGain = 1.0
            var playbackFrames = 0
            var manualEndpoint = false
            var phoneIdlePrompt = false
            try {
                while (!stopRequested && gen == recordGeneration) {
                    val n = recorder.read(buffer, 0, buffer.size)
                    if (n <= 0) continue
                    val chunk = buffer.copyOf(n)
                    val now = System.currentTimeMillis()
                    if (phoneCall && phoneMuted) {
                        finishInputRequested = false
                        preRoll.clear()
                        bargeStreak = 0
                        onsetStreak = 0
                        speechDetected = false
                        lastVoiceAt = 0L
                        listenStart = now
                        VoiceRuntime.audioLevel = 0f
                        continue
                    }
                    if (finishInputRequested) {
                        finishInputRequested = false
                        manualEndpoint = true
                        // While the pre-made "我在" ACK is still playing the mic only
                        // hears its echo; end the input without uploading that echo.
                        val echoOnly = commandMode && replyPlaying && suppressBargeInWhilePlaying
                        if (echoOnly) {
                            preRoll.clear()
                        } else {
                            // Flush the current chunk and, before VAD onset, the buffered
                            // pre-roll so tapping right after speaking never drops audio.
                            try {
                                if (commandMode && !speechDetected) {
                                    while (preRoll.isNotEmpty()) {
                                        val c = preRoll.removeFirst()
                                        webSocket.send(c.toByteString())
                                        bytesSent += c.size
                                    }
                                }
                                webSocket.send(chunk.toByteString())
                                bytesSent += n
                            } catch (_: Exception) {
                            }
                        }
                        VoiceRuntime.audioLevel = 0f
                        Log.i(TAG, "command endpoint: manual tap bytes=%d speech=%b echoOnly=%b".format(bytesSent, speechDetected, echoOnly))
                        break
                    }
                    if (commandMode) {
                        if (playbackEndedSignal) {
                            playbackEndedSignal = false
                            listenStart = now
                            preRoll.clear()
                            onsetStreak = 0
                            bargeStreak = 0
                            playbackFrames = 0
                            speechDetected = false
                            sileroVad?.reset()
                            ttsGuardUntil = now + 350L
                        }
                        // Early listening while the server TTS reply (or the pre-made
                        // ACK) is still playing. SM-L310 has no AcousticEchoCanceler;
                        // instead, gate mic frames against the known playback envelope
                        // (audioTrack playbackHeadPosition → reference RMS) and require
                        // a clear energy jump before treating it as user barge-in.
                        if (replyPlaying) {
                            // Short pre-made ACK / prompt: never barge-in on its echo.
                            // Drop every mic frame while it plays; listening starts the
                            // moment the pre-made audio has finished (no TTS synthesis
                            // wait, and the prompt can never leak into the transcript).
                            if (suppressBargeInWhilePlaying) {
                                preRoll.clear()
                                bargeStreak = 0
                                VoiceRuntime.audioLevel = 0f
                                continue
                            }
                            val rmsNow = rms16(chunk, n)
                            val env = replyEnvelope
                            val head = try { audioTrack?.playbackHeadPosition ?: 0 } catch (_: Exception) { 0 }
                            val idx = ((head * 2) / CHUNK_BYTES).toInt()
                            // Use a recent-window max: mic/reverb lags a few frames and
                            // the tail of a TTS clip is often silent, which otherwise
                            // made the gate mistake the last echo frames for speech.
                            var ref = 0.0
                            if (env != null && env.isNotEmpty()) {
                                val lo = (idx - 3).coerceAtLeast(0)
                                val hi = idx.coerceAtMost(env.size - 1)
                                var mx = 0f
                                for (j in lo..hi) if (j in env.indices) mx = maxOf(mx, env[j])
                                ref = mx.toDouble()
                            }
                            // Calibrate speaker→mic coupling from observed echo. The
                            // xiao_ya TTS is strongly amplified on the watch speaker:
                            // measured echo was ~2.6x the PCM envelope while barge-in
                            // used to fire at only 2x, so the assistant kept cutting
                            // itself off and uploading its own voice. Use peak-hold
                            // echoGain (fast attack, capped) and a 3-frame sustained
                            // above-threshold requirement; only genuinely loud user
                            // speech interrupts playback.
                            playbackFrames++
                            val ratio = if (ref > 1.0) rmsNow / ref else 0.0
                            if (ref >= 150.0 && ratio in 0.15..6.0) {
                                echoGain = maxOf(echoGain, minOf(ratio, 5.0))
                            }
                            val threshold = maxOf(echoGain * maxOf(ref, 150.0) * 1.25 + 500.0, 900.0)
                            if (playbackFrames >= 3 && rmsNow > threshold) bargeStreak++ else bargeStreak = 0
                            if (playbackFrames % 5 == 0) {
                                Log.d(TAG, "playback echo rms=%.0f ref=%.0f gain=%.2f threshold=%.0f".format(
                                    rmsNow, ref, echoGain, threshold))
                            }
                            if (bargeStreak >= 3) {
                                Log.i(TAG, "barge-in during playback rms=%.0f ref=%.0f gain=%.2f threshold=%.0f".format(
                                    rmsNow, ref, echoGain, threshold))
                                stopReplyPlayback()
                                // Only frames from this moment are sent: echo-suppressed
                                // frames were never accumulated in preRoll, so the
                                // watch's own voice cannot be uploaded.
                                preRoll.clear()
                                speechDetected = true
                                speechStartAt = now
                                lastVoiceAt = now
                                try { webSocket.send(chunk.toByteString()); bytesSent += n } catch (_: Exception) {}
                                bargeStreak = 0
                                sileroVad?.reset()
                                main.post {
                                    onState(VoiceUiState(
                                        phase = VoicePhase.RECORDING,
                                        label = "● 正在聆听指令…",
                                        transcript = lastTranscript,
                                        reply = lastReply,
                                    ))
                                }
                            } else {
                                // Drop suppressed echo frames instead of keeping them
                                // in preRoll (previously the ACK '我在' echo leaked into
                                // the transcript when barge-in flushed preRoll).
                                preRoll.clear()
                                VoiceRuntime.audioLevel = 0f
                            }
                            continue
                        }
                        val rms = rms16(chunk, n)
                        val sileroSpeech = if (sileroVad != null) {
                            val shorts = ShortArray(n / 2) { i ->
                                ((chunk[2 * i + 1].toInt() shl 8) or (chunk[2 * i].toInt() and 0xff)).toShort()
                            }
                            sileroVad.accept(shorts, shorts.size)
                        } else {
                            false
                        }
                        VoiceRuntime.audioLevel = normalizeRms(rms)
                        if (++vadDebugTick >= 10) {
                            vadDebugTick = 0
                            Log.d(TAG, "vad rms=%.0f silero=%b speech=%b".format(rms, sileroSpeech, speechDetected))
                        }
                        if (!speechDetected) {
                            if (now < ttsGuardUntil) {
                                preRoll.clear()
                                onsetStreak = 0
                                continue
                            }
                            preRoll.addLast(chunk)
                            while (preRoll.size > PREROLL_CHUNKS) preRoll.removeFirst()
                            // Primary onset: Silero neural VAD (separates voice from
                            // steady noise); fallback only if Silero failed to load:
                            // low adaptive energy threshold (350 RMS, cap 900) so soft
                            // speech is never blocked by an over-aggressive gate.
                            if (rms < 1500.0) {
                                noiseFloor = noiseFloor * 0.94 + rms * 0.06
                            }
                            val onsetThreshold = minOf(900.0, maxOf(ONSET_RMS, noiseFloor * 1.8))
                            // Require a minimal energy floor even when Silero fires:
                            // ambient hiss (rms ~200) occasionally flickers Silero for
                            // two frames and used to create spurious turns in phone mode.
                            val sileroFloor = maxOf(420.0, minOf(600.0, noiseFloor * 1.6))
                            val onsetHit = if (sileroVad != null) {
                                sileroSpeech && rms >= sileroFloor
                            } else {
                                rms >= onsetThreshold
                            }
                            if (onsetHit) onsetStreak++ else onsetStreak = 0
                            if (onsetStreak >= 3) {
                                speechDetected = true
                                speechStartAt = now
                                lastVoiceAt = now
                                Log.i(TAG, "command onset rms=%.0f silero=%b noise=%.0f th=%.0f preRoll=%d streak=%d".format(rms, sileroSpeech, noiseFloor, sileroFloor, preRoll.size, onsetStreak))
                                while (preRoll.isNotEmpty()) {
                                    val c = preRoll.removeFirst()
                                    webSocket.send(c.toByteString())
                                    bytesSent += c.size
                                }
                                main.post {
                                    onState(
                                        VoiceUiState(
                                            phase = VoicePhase.RECORDING,
                                            label = "● 正在聆听指令…",
                                            transcript = lastTranscript,
                                            reply = lastReply,
                                        ),
                                    )
                                }
                            } else if (phoneCall && phoneProactive && now - listenStart >= PHONE_IDLE_PROMPT_MS) {
                                phoneIdlePrompt = true
                                Log.i(TAG, "phone idle prompt: no speech for %.0f ms".format(now - listenStart))
                                break
                            } else if (!phoneCall && now - listenStart >= NO_SPEECH_TIMEOUT_MS) {
                                noSpeech = true
                                Log.i(TAG, "command listen timeout: no speech (%.0f ms)".format(now - listenStart))
                                break
                            }
                        } else {
                            webSocket.send(chunk.toByteString())
                            bytesSent += n
                            // Keep-alive: Silero speech plus at least low mic energy
                            // (>=200 RMS) or clearly loud near-mic RMS (>=600). Requiring
                            // the tiny energy floor prevents isolated Silero probability
                            // blips from ambient hiss keeping the turn alive forever;
                            // soft near-mic speech (observed 500-550 RMS) still passes.
                            val keepThreshold = minOf(900.0, maxOf(KEEP_RMS, noiseFloor * 1.4))
                            val voiceFrame = if (sileroVad != null) {
                                (sileroSpeech && rms >= 200.0) || rms >= 600.0
                            } else {
                                rms >= keepThreshold
                            }
                            if (voiceFrame) lastVoiceAt = now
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
                                            transcript = lastTranscript,
                                            reply = lastReply,
                                        ),
                                    )
                                }
                            }
                        }
                    } else {
                        VoiceRuntime.audioLevel = normalizeRms(rms16(chunk, n))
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
                                        transcript = lastTranscript,
                                        reply = lastReply,
                                    ),
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                VoiceRuntime.audioLevel = 0f
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
                try {
                    if (gen == recordGeneration) {
                        echoCanceler?.release()
                        echoCanceler = null
                    } else {
                        threadEchoCanceler?.release()
                    }
                } catch (_: Exception) {
                }
                if (gen == recordGeneration && !released && !turnCancelled && phase != VoicePhase.ERROR) {
                    if (commandMode) {
                        val manual = manualEndpoint
                        val tooShort = if (manual) {
                            // An explicit finish with at least a little audio is always
                            // sent; only a tap with nothing recorded closes the turn.
                            bytesSent <= 0
                        } else if (phoneCall && phoneIdlePrompt) {
                            // Phone idle: no user speech, request a proactive line
                            // from the server on the same socket instead of closing.
                            false
                        } else {
                            noSpeech || !speechDetected || bytesSent < MIN_VOICE_BYTES
                        }
                        if (tooShort) {
                            try {
                                webSocket.close(
                                    1000,
                                    when {
                                        manual -> "manual-empty"
                                        noSpeech -> "no-speech"
                                        else -> "too-short"
                                    },
                                )
                            } catch (_: Exception) {
                            }
                            post(
                                VoiceUiState(
                                    phase = VoicePhase.IDLE,
                                    label = if (manual || silentAfterPlayback) "按住说话（16k PCM）" else if (noSpeech) "未听到指令 · 说唤醒词再试" else "按住说话（16k PCM）",
                                    transcript = lastTranscript,
                                    reply = lastReply,
                                ),
                            )
                        } else {
                            if (manual) Log.i(TAG, "command endpoint: voice.end after manual tap bytes=$bytesSent")
                            post(VoiceUiState(phase = VoicePhase.WAITING, label = if (transcriptOnly) "语音输入：识别中…" else "等待回复…", transcript = lastTranscript, reply = lastReply))
                            if (transcriptOnly) armTranscriptOnlyWatchdog()
                            try {
                                val endMsg = JSONObject()
                                    .put("v", 1)
                                    .put("type", "voice.end")
                                    .put("turn_id", turnId)
                                if (phoneCall && phoneIdlePrompt) {
                                    endMsg.put("idle", true)
                                    Log.i(TAG, "phone idle voice.end turn=$turnId")
                                }
                                webSocket.send(endMsg.toString())
                            } catch (_: Exception) {
                            }
                        }
                    } else if (bytesSent == 0 || (bytesSent < MIN_VOICE_BYTES && !manualEndpoint)) {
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

    private fun normalizeRms(rms: Double): Float {
        val linear = ((rms - 180.0) / 2200.0).coerceIn(0.0, 1.0)
        return kotlin.math.sqrt(linear).toFloat()
    }

    private fun rms16At(data: ByteArray, offset: Int, len: Int): Double {
        var sum = 0.0
        var count = 0
        var i = offset
        val end = minOf(data.size, offset + len)
        while (i + 1 < end) {
            val s = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xff)).toShort().toInt()
            sum += s.toDouble() * s
            count++
            i += 2
        }
        return if (count == 0) 0.0 else kotlin.math.sqrt(sum / count)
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
        if (turnCancelled) return
        if (!serverDone || !replyDone) return
        if (phase == VoicePhase.IDLE || phase == VoicePhase.ERROR) return
        if (followUpRequested && followUpCount < 6) {
            // AI asked a clarifying question / wants more input: reopen the
            // microphone without requiring another wake word.
            startFollowUp()
            return
        }
        post(
            VoiceUiState(
                phase = VoicePhase.IDLE,
                label = "按住说话（16k PCM）",
                transcript = lastTranscript,
                reply = lastReply,
            ),
        )
    }

    /**
     * Live-apply the in-app voice-assistant gain (0..100) to the TTS AudioTrack.
     * 70 % is the 1.0x baseline; below it quietens, above it boosts. STREAM_ASSISTANT
     * is not user-mutable on this watch, so we scale PCM samples ourselves.
     */
    fun applyAssistantGain(pct: Int) {
        val linear = (pct.coerceIn(0, 100) / AudioSettings.ASSISTANT_REFERENCE_PCT).coerceIn(0f, 1.5f)
        assistantSoftwareGain = linear
        Log.i(TAG, "assistant gain applied pct=$pct linear=$linear hasTrack=${audioTrack != null}")
    }

    /** Write one PCM slice with the current assistant PCM gain (no-op fast path at 1.0x). */
    private fun writePcmScaled(track: AudioTrack?, src: ByteArray, off: Int, len: Int) {
        if (track == null || len <= 0) return
        val gain = assistantSoftwareGain
        if (gain in 0.995f..1.005f) {
            track.write(src, off, len)
            return
        }
        val out = ByteArray(len)
        if (gain > 0f) {
            var i = 0
            while (i + 1 < len) {
                val sample = ((src[off + i + 1].toInt() shl 8) or (src[off + i].toInt() and 0xff)).toShort().toInt()
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                out[i] = (scaled and 0xff).toByte()
                out[i + 1] = ((scaled shr 8) and 0xff).toByte()
                i += 2
            }
            if ((len and 1) == 1) out[len - 1] = src[off + len - 1]
        }
        track.write(out, 0, len)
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
        val gainPct = AudioSettings.assistantGainPct(context)
        assistantSoftwareGain = AudioSettings.assistantLinearGain(context)
        runCatching { track.setVolume(1f) }
        Log.i(TAG, "AudioTrack ready: usage=${track.audioAttributes.usage} contentType=${track.audioAttributes.contentType} stream=${track.audioAttributes} assistantGain=$gainPct% linear=$assistantSoftwareGain")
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
        playbackStop = true
        streamInputEnded = true
        try {
            playbackQueue.offer(ByteArray(0))
        } catch (_: Exception) {
        }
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
        recordGeneration++
        localAsyncPending = false
        stopReplyPlayback()
        try {
            vadEngine?.release()
        } catch (_: Exception) {
        }
        vadEngine = null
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
    }

    companion object {
        private const val TAG = "VoiceController"
        private const val DEFAULT_VOICE_ENDPOINT = "wss://39.108.93.52:10021/ws/voice"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_BYTES = 3200 // 100 ms of 16 kHz mono PCM16
        private const val MIN_VOICE_BYTES = SAMPLE_RATE * 2 * 3 / 10 // ignore < 0.3 s accidental presses
        private const val WAKE_PROMPT = "我在"
        private const val ONSET_RMS = 350.0
        private const val KEEP_RMS = 180.0
        private const val PREROLL_CHUNKS = 3
        private const val NO_SPEECH_TIMEOUT_MS = 8000L
        private const val PHONE_IDLE_PROMPT_MS = 20_000L
        private const val SILENCE_END_MS = 600L
        private const val MAX_COMMAND_MS = 15000L
    }
}
