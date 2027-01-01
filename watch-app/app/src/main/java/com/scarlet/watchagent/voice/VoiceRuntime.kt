package com.scarlet.watchagent.voice

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.device.AudioSettings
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
    /** Phone mode ("电话模式"): a continuous call-like voice conversation with the model. */
    private val _phoneMode = MutableStateFlow(false)
    val phoneMode: StateFlow<Boolean> = _phoneMode.asStateFlow()
    private val _phoneMuted = MutableStateFlow(false)
    val phoneMuted: StateFlow<Boolean> = _phoneMuted.asStateFlow()
    /** Whether a silent phone call may proactively start/continue a topic. */
    private val _phoneProactive = MutableStateFlow(true)
    val phoneProactive: StateFlow<Boolean> = _phoneProactive.asStateFlow()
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
        _phoneProactive.value = app.getSharedPreferences("phone_settings", Context.MODE_PRIVATE)
            .getBoolean("proactive_enabled", true)
        if (controller == null) {
            controller = VoiceController(
                app,
                onState = { state ->
                    // Tag states from the conversation-input module so the assistant
                    // orb never appears for them (clean separation of the two modules).
                    val wasConversation = conversationMode
                    val hint = if (!wasConversation && !_phoneMode.value &&
                        (state.phase == VoicePhase.CONNECTING || state.phase == VoicePhase.RECORDING) &&
                        state.transcript.isNullOrBlank()
                    ) proactiveHint() else null
                    val base = when {
                        wasConversation -> state.copy(conversation = true)
                        hint != null -> state.copy(transcript = hint)
                        else -> state
                    }
                    val tagged = if (_phoneMode.value) base.copy(phone = true) else base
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
                    val actName = action.optString("action")
                    if (actName == "phone_mode_on") {
                        Handler(Looper.getMainLooper()).post {
                            if (!_phoneMode.value) startPhoneMode(app)
                            bringCallToFront(app)
                        }
                    } else if (actName == "phone_proactive_on" || actName == "phone_proactive_off") {
                        Handler(Looper.getMainLooper()).post {
                            setPhoneProactive(actName == "phone_proactive_on")
                        }
                    } else if ((actName == "phone_hangup" || actName == "voice_close") && _phoneMode.value) {
                        Handler(Looper.getMainLooper()).post { controller?.requestPhoneHangup() }
                    } else {
                        // A "sequence" action carries ordered steps, e.g.
                        // session_open followed by prompt_current. Execute each in
                        // order; device steps run here, UI/DSH steps go to AgentApp.
                        val steps = if (actName == "sequence")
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
                    }
                },
                onPhoneHangupFinished = { endPhoneMode(playTone = false) },
            )
        }
        AudioSettings.onGainChanged = { pct -> controller?.applyAssistantGain(pct) }
        controller?.setPhoneProactive(_phoneProactive.value)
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
        AnnouncementManager.onUserVoiceStarted()
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { handleWake(app, keyword) }
            return
        }
        ensureStarted(app)
        if (_phoneMode.value) return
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
        AnnouncementManager.onUserVoiceStarted()
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startQuickVoice(app) }
            return
        }
        ensureStarted(app)
        if (_phoneMode.value) return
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
        AnnouncementManager.onUserVoiceStarted()
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startConversationInput(app, sessionId) }
            return
        }
        ensureStarted(app)
        if (_phoneMode.value) return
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

    /** Start a phone-mode call: one tap opens a continuous hands-free voice chat. */
    fun startPhoneMode(context: Context) {
        AnnouncementManager.onUserVoiceStarted()
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startPhoneMode(app) }
            return
        }
        ensureStarted(app)
        val c = controller ?: return
        conversationMode = false
        val p = _state.value.phase
        if (p != VoicePhase.IDLE && p != VoicePhase.ERROR) {
            c.cancelForInterrupt()
        }
        _phoneMuted.value = false
        _phoneMode.value = true
        WakeWordBus.voiceActive = true
        c.setPhoneProactive(_phoneProactive.value)
        c.startPhoneCall()
    }

    fun endPhoneMode(playTone: Boolean = true) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { endPhoneMode(playTone) }
            return
        }
        val wasPhone = _phoneMode.value
        controller?.cancelForInterrupt()
        _phoneMode.value = false
        _phoneMuted.value = false
        conversationMode = false
        audioLevel = 0f
        _state.value = VoiceUiState()
        WakeWordBus.voiceActive = false
        VoiceOverlayController.onVoiceState(_state.value)
        if (playTone && wasPhone) PhoneTones.playHangup()
    }

    fun retryPhoneMode() {
        AnnouncementManager.onUserVoiceStarted()
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { retryPhoneMode() }
            return
        }
        if (!_phoneMode.value) return
        val c = controller ?: return
        val p = _state.value.phase
        if (p != VoicePhase.IDLE && p != VoicePhase.ERROR) return
        _phoneMuted.value = false
        c.setPhoneMuted(false)
        WakeWordBus.voiceActive = true
        c.setPhoneProactive(_phoneProactive.value)
        c.startPhoneCall()
    }

    /** Toggle or disable the long-silence proactive opening in phone mode. */
    fun setPhoneProactive(enabled: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { setPhoneProactive(enabled) }
            return
        }
        _phoneProactive.value = enabled
        appContext?.getSharedPreferences("phone_settings", Context.MODE_PRIVATE)
            ?.edit()?.putBoolean("proactive_enabled", enabled)?.apply()
        controller?.setPhoneProactive(enabled)
        Log.i("VoiceRuntime", "phone proactive set enabled=$enabled")
    }

    fun setPhoneMuted(muted: Boolean) {
        if (!_phoneMode.value) return
        _phoneMuted.value = muted
        controller?.setPhoneMuted(muted)
    }

    private fun bringCallToFront(app: Context) {
        try {
            val intent = Intent(app, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            app.startActivity(intent)
        } catch (t: Throwable) {
            Log.w("VoiceRuntime", "bring call to front failed: ${t.message}")
        }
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
    /** Called by DeviceController after an asynchronous local action (e.g. Amap candidate search) finishes. */
    fun localActionCompleted() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { localActionCompleted() }
            return
        }
        controller?.resumeAfterLocalAsync()
    }

    fun cancel() {
        AnnouncementManager.onUserVoiceStarted()
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { cancel() }
            return
        }
        if (_phoneMode.value) {
            endPhoneMode()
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

    /** Debug-only entry used by DebugActionReceiver to inject a UI/DSH action without voice. */
    fun debugEmitUiAction(action: JSONObject) {
        _actions.tryEmit(action)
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
