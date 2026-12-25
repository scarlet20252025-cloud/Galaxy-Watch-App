package com.scarlet.watchagent.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Watch-side TTS using the Android TextToSpeech framework (system-selected engine).
 * This keeps speech synthesis off the PC.  The default engine is changed to the
 * installed sherpa-onnx offline TTS engine on the watch; no Samsung TTS required.
 */
class LocalTts(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pending: String? = null
    private var pendingDone: (() -> Unit)? = null
    @Volatile private var currentUtteranceId: String? = null
    @Volatile private var speaking = false
    private var doneCallback: (() -> Unit)? = null
    private val appContext = context.applicationContext

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine != null) {
                    val language = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    engine.setSpeechRate(1.0f)
                    engine.setPitch(1.0f)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId != null && utteranceId == currentUtteranceId) {
                                speaking = true
                                Log.i(TAG, "utterance start id=$utteranceId")
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId != null && utteranceId == currentUtteranceId) {
                                speaking = false
                                Log.i(TAG, "utterance done id=$utteranceId")
                                val cb = doneCallback
                                doneCallback = null
                                main.post { cb?.invoke() }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId == null || utteranceId == currentUtteranceId) {
                                speaking = false
                                val cb = doneCallback
                                doneCallback = null
                                main.post { cb?.invoke() }
                            }
                        }
                    })
                    Log.i(TAG, "TTS ready: engine=${engine.defaultEngine} lang=$language voices=${engine.voices?.size ?: 0}")
                    ready = true
                    pending?.let { text ->
                        val cb = pendingDone
                        pending = null
                        pendingDone = null
                        speak(text, cb)
                    }
                }
            } else {
                Log.w(TAG, "TTS init failed: status=$status")
            }
        }
    }

    /** Speak text and optionally invoke [onComplete] when the utterance ends or fails. */
    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        if (text.isBlank()) {
            onComplete?.invoke()
            return
        }
        if (!ready) {
            pending = text
            pendingDone = onComplete
            return
        }
        val id = "watchagent-${System.currentTimeMillis()}"
        currentUtteranceId = id
        speaking = true
        doneCallback = onComplete
        try {
            val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            Log.i(TAG, "speak result=$result engine=${tts?.defaultEngine} text=${text.take(60)}")
            if (result != TextToSpeech.SUCCESS) {
                speaking = false
                doneCallback = null
                onComplete?.invoke()
            }
        } catch (e: Exception) {
            speaking = false
            doneCallback = null
            Log.w(TAG, "speak failed: ${e.message}")
            onComplete?.invoke()
        }
    }

    fun isSpeaking(): Boolean = speaking || pending != null

    fun stop() {
        pending = null
        pendingDone = null
        doneCallback = null
        speaking = false
        currentUtteranceId = null
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        ready = false
        stop()
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
    }

    companion object {
        private const val TAG = "LocalTts"
    }
}
