package com.scarlet.watchagent.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    /** Live normalized microphone level (0..1), updated from the audio capture thread. */
    @Volatile var audioLevel: Float = 0f

    @Synchronized
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        appContext = app
        VoiceOverlayController.ensure(app)
        if (controller == null) {
            controller = VoiceController(app) { state ->
                _state.value = state
                // Keep the same KWS engine listening during TTS playback so the wake
                // word can interrupt the reply; it is paused while the voice turn
                // owns the microphone (listening / connecting / thinking / error).
                WakeWordBus.voiceActive = state.phase != VoicePhase.IDLE &&
                    state.phase != VoicePhase.PLAYING &&
                    state.phase != VoicePhase.ERROR
                if (state.phase != VoicePhase.RECORDING) audioLevel = 0f
                VoiceOverlayController.onVoiceState(state)
            }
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

    fun startPushToTalk(sessionId: String) {
        controller?.start(sessionId)
    }

    fun stop() {
        controller?.stop()
    }

    /** Force exit from the floating orb's cancel button: stop TTS/mic/socket and hide. */
    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { cancel() }
            return
        }
        controller?.cancelForInterrupt()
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
