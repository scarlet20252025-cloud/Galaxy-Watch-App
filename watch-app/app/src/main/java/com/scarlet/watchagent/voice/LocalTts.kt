package com.scarlet.watchagent.voice

import android.content.Context
import android.media.AudioAttributes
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
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pending: String? = null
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
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {}
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {}
                    })
                    Log.i(TAG, "TTS ready: engine=${engine.defaultEngine} lang=$language voices=${engine.voices?.size ?: 0}")
                    ready = true
                    pending?.let { text ->
                        pending = null
                        speak(text)
                    }
                }
            } else {
                Log.w(TAG, "TTS init failed: status=$status")
            }
        }
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        if (!ready) {
            pending = text
            return
        }
        try {
            val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "watchagent-${System.currentTimeMillis()}")
            Log.i(TAG, "speak result=$result engine=${tts?.defaultEngine} text=${text.take(60)}")
        } catch (e: Exception) {
            Log.w(TAG, "speak failed: ${e.message}")
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        ready = false
        pending = null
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
