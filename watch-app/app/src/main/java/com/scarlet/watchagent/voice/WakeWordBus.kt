package com.scarlet.watchagent.voice

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Process-wide bridge between WakeWordService and the Compose UI. */
object WakeWordBus {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val events = _events.asSharedFlow()

    /** True while a voice turn (RECORDING/WAITING/PLAYING) owns the microphone. */
    @Volatile
    var voiceActive: Boolean = false

    fun emit(keyword: String) {
        _events.tryEmit(keyword)
    }
}
