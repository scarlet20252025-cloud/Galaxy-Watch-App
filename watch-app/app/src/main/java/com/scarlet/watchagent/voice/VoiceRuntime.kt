package com.scarlet.watchagent.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.scarlet.watchagent.device.DeviceController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Process-wide voice state/controller so wake-word turns no longer depend on
 * MainActivity being in the foreground or on the DSH session UI. The standalone
 * VoiceAgent gateway ignores session_id entirely.
 */
object VoiceRuntime {
    private const val WAKE_PROMPT = "我在"
    private var controller: VoiceController? = null
    private var appContext: Context? = null
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()
    /** Final texts from the in-conversation voice input module (never from the assistant). */
    private val _conversationDraft = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val conversationDraft: SharedFlow<String> = _conversationDraft.asSharedFlow()
    /** Structured watch-control actions returned by the assistant (voice.reply.action). */
    private val _actions = MutableSharedFlow<JSONObject>(extraBufferCapacity = 8)
    val actions: SharedFlow<JSONObject> = _actions.asSharedFlow()
    /** Pending screen request from a notification/deep link (approvals/settings/home). */
    private val _navRequest = MutableStateFlow<String?>(null)
    val navRequest: StateFlow<String?> = _navRequest.asStateFlow()
    fun requestNavigation(target: String) {
        _navRequest.value = target
    }
    fun clearNavigation() {
        _navRequest.value = null
    }
    /** Latest watch UI/DSH context attached to assistant voice.start requests. */
    @Volatile var watchContext: JSONObject? = null
    /**
     * Optional lazy builder supplied by AgentApp. Building the context JSON on
     * every session/message update wastes main-thread work; instead build it
     * only when voice actually starts or a proactive hint is needed.
     */
    @Volatile var watchContextProvider: (() -> JSONObject?)? = null

    fun currentWatchContext(): JSONObject? = watchContextProvider?.invoke() ?: watchContext
    /** True while the mic belongs to the conversation voice-input module, not the assistant orb. */
    @Volatile private var conversationMode = false
    /** Live normalized microphone level (0..1), updated from the audio capture thread. */
    @Volatile var audioLevel: Float = 0f

    @Synchronized
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        appContext = app
        VoiceOverlayController.ensure(app)
        if (controller == null) {
            controller = VoiceController(
                app,
                onState = { state ->
                    // Tag states from the conversation-input module so the assistant
                    // orb never appears for them (clean separation of the two modules).
                    val wasConversation = conversationMode
                    val hint = if (!wasConversation &&
                        (state.phase == VoicePhase.CONNECTING || state.phase == VoicePhase.RECORDING) &&
                        state.transcript.isNullOrBlank()
                    ) proactiveHint() else null
                    val tagged = when {
                        wasConversation -> state.copy(conversation = true)
                        hint != null -> state.copy(transcript = hint)
                        else -> state
                    }
                    _state.value = tagged
                    // VoiceController now owns the microphone during TTS playback too
                    // (early listening/barge-in with echo gate), so pause KWS for every
                    // active phase including PLAYING to avoid two AudioRecords fighting.
                    WakeWordBus.voiceActive = tagged.phase != VoicePhase.IDLE &&
                        tagged.phase != VoicePhase.ERROR
                    if (tagged.phase != VoicePhase.RECORDING) audioLevel = 0f
                    VoiceOverlayController.onVoiceState(tagged)
                    // Clear the conversation flag once the turn ends (or errors) so it
                    // can never leave the composer's text field locked in "listening".
                    if (wasConversation && (state.phase == VoicePhase.IDLE || state.phase == VoicePhase.ERROR)) {
                        conversationMode = false
                    }
                },
                onFinalTranscript = { text ->
                    if (text.isNotBlank()) _conversationDraft.tryEmit(text)
                },
                onVoiceAction = { action ->
                    // A "sequence" action carries ordered steps, e.g.
                    // session_open followed by prompt_current. Execute each in
                    // order; device steps run here, UI/DSH steps go to AgentApp.
                    val steps = if (action.optString("action") == "sequence")
                        action.optJSONArray("steps") else null
                    if (steps != null) {
                        for (i in 0 until steps.length()) {
                            val step = steps.optJSONObject(i) ?: continue
                            DeviceController.handle(app, step)
                            _actions.tryEmit(step)
                        }
                    } else {
                        // Device/system controls execute process-wide, so they
                        // also work from the wake-word overlay without the app UI.
                        DeviceController.handle(app, action)
                        _actions.tryEmit(action)
                    }
                },
            )
        }
    }

    /** Proactive status line shown in the assistant orb while it listens. */
    private fun proactiveHint(): String? {
        val c = currentWatchContext() ?: return null
        val pending = c.optInt("pending_approvals", 0)
        val running = c.optInt("running_sessions", 0)
        return when {
            pending > 0 -> "有 $pending 项待审批，说“允许”"
            running > 0 -> "有 $running 个任务运行中"
            else -> null
        }
    }

    /** Called by WakeWordService on a KWS hit; always dispatches to the main thread. */
    fun handleWake(context: Context, keyword: String) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { handleWake(app, keyword) }
            return
        }
        ensureStarted(app)
        conversationMode = false
        val c = controller ?: return
        val phase = _state.value.phase
        if (phase == VoicePhase.PLAYING) {
            // The wake word is the only allowed interrupt while the assistant is
            // speaking: stop TTS, then start a fresh wake -> prompt -> input turn.
            c.cancelForInterrupt()
        } else if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) {
            return
        }
        // Stop KWS from grabbing the mic while the prompt/command turn owns it.
        WakeWordBus.voiceActive = true
        val state = VoiceUiState(
            phase = VoicePhase.ACKNOWLEDGING,
            label = "已唤醒：$keyword，正在应答…",
        )
        _state.value = state
        VoiceOverlayController.onVoiceState(state)
        c.startWakeCommand("", WAKE_PROMPT)
    }

    /**
     * One-tap entry used by the Wear OS Tile, watch-face complication, notification
     * action and the in-app quick button. It never enables the always-on KWS.
     */
    fun startQuickVoice(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startQuickVoice(app) }
            return
        }
        ensureStarted(app)
        val c = controller ?: return
        val wasConversation = conversationMode
        conversationMode = false
        val phase = _state.value.phase
        if (phase == VoicePhase.PLAYING ||
            (wasConversation && phase != VoicePhase.IDLE && phase != VoicePhase.ERROR)) {
            // Switching from the in-conversation voice input to the assistant:
            // stop recording/transcription, then open the assistant orb.
            c.cancelForInterrupt()
        } else if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) {
            return
        }
        WakeWordBus.voiceActive = true
        val state = VoiceUiState(phase = VoicePhase.CONNECTING, label = "请说指令…")
        _state.value = state
        VoiceOverlayController.onVoiceState(state)
        c.startQuickCommand()
    }

    /**
     * In-conversation voice input (separate module from the assistant):
     * tap the composer mic -> record -> live partial transcript appears in the
     * composer field -> final text becomes an editable draft, not a VoiceAgent chat.
     */
    fun startConversationInput(context: Context, sessionId: String) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startConversationInput(app, sessionId) }
            return
        }
        ensureStarted(app)
        val c = controller ?: return
        val phase = _state.value.phase
        if (conversationMode && (phase == VoicePhase.CONNECTING || phase == VoicePhase.RECORDING || phase == VoicePhase.WAITING)) {
            // Tapping the mic again while listening ends the utterance early:
            // flush what was recorded and send voice.end (no cancel / no socket
            // close) so the transcript still arrives and fills the draft.
            finishInput()
            return
        }
        if (phase == VoicePhase.PLAYING) {
            c.cancelForInterrupt()
        } else if (phase != VoicePhase.IDLE && phase != VoicePhase.ERROR) {
            return
        }
        conversationMode = true
        WakeWordBus.voiceActive = true
        val state = VoiceUiState(phase = VoicePhase.CONNECTING, label = "语音输入：连接…", conversation = true)
        _state.value = state
        VoiceOverlayController.onVoiceState(state)
        c.startConversationInput(sessionId)
    }

    fun startPushToTalk(sessionId: String) {
        conversationMode = false
        controller?.start(sessionId)
    }

    fun stop() {
        controller?.stop()
    }

    /**
     * Single tap on the voice orb / tapping the composer mic again while
     * listening: end the current input early through the normal voice.end path
     * (never the cancel path). No-op outside ACKNOWLEDGING/CONNECTING/RECORDING.
     */
    fun finishInput() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { finishInput() }
            return
        }
        controller?.requestFinishInput()
    }

    /** Force exit from the floating orb's cancel button: stop TTS/mic/socket and hide. */
    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { cancel() }
            return
        }
        controller?.cancelForInterrupt()
        conversationMode = false
        val idle = VoiceUiState()
        audioLevel = 0f
        _state.value = idle
        WakeWordBus.voiceActive = false
        VoiceOverlayController.onVoiceState(idle)
    }

    fun setUiState(state: VoiceUiState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { setUiState(state) }
            return
        }
        _state.value = state
        VoiceOverlayController.onVoiceState(state)
    }

    fun resetState() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { resetState() }
            return
        }
        if (_state.value.phase == VoicePhase.IDLE || _state.value.phase == VoicePhase.ERROR) {
            audioLevel = 0f
            _state.value = VoiceUiState()
            VoiceOverlayController.onVoiceState(_state.value)
        }
    }
}
