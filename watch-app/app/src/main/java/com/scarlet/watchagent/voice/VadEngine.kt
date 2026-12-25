package com.scarlet.watchagent.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Silero neural VAD (via the sherpa-onnx AAR already bundled for KWS).
 * Primary voice-activity detector for command listening: unlike an energy
 * threshold it separates human speech from steady/TV/fan noise, while a low
 * threshold (0.35) keeps soft near-mic speech detectable.
 */
class VadEngine(context: Context) {
    private val appContext = context.applicationContext
    private var vad: Vad? = null
    private val pending = ShortArray(WINDOW_SIZE)
    private var pendingLen = 0

    fun init() {
        val silero = SileroVadModelConfig(
            model = "vad/silero_vad.onnx",
            threshold = THRESHOLD,
            minSilenceDuration = 0.3f,
            minSpeechDuration = 0.1f,
            windowSize = WINDOW_SIZE,
            maxSpeechDuration = 15f,
        )
        val config = VadModelConfig(
            sileroVadModelConfig = silero,
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        )
        vad = Vad(appContext.assets, config)
        Log.i(TAG, "Silero VAD ready: model=vad/silero_vad.onnx threshold=0.35")
    }

    /**
     * Feed 16 kHz mono PCM16. Buffers arbitrary chunk sizes into the 512-sample
     * (32 ms) windows expected by Silero; returns true if any window in this
     * call was classified as speech.
     */
    fun accept(pcm16: ShortArray, samples: Int): Boolean {
        val v = vad ?: return false
        var pos = 0
        var speech = false
        while (pos < samples) {
            val take = minOf(WINDOW_SIZE - pendingLen, samples - pos)
            System.arraycopy(pcm16, pos, pending, pendingLen, take)
            pendingLen += take
            pos += take
            if (pendingLen == WINDOW_SIZE) {
                val frame = FloatArray(WINDOW_SIZE) { pending[it] / 32768.0f }
                // Use the per-window speech probability instead of isSpeechDetected():
                // the latter can stay latched until completed segments are popped,
                // which prevented the endpoint timer from ever expiring.
                val prob = v.compute(frame)
                if (prob >= THRESHOLD) speech = true
                pendingLen = 0
            }
        }
        return speech
    }

    fun reset() {
        pendingLen = 0
        try {
            vad?.reset()
        } catch (_: Exception) {
        }
    }

    fun release() {
        pendingLen = 0
        try {
            vad?.release()
        } catch (_: Exception) {
        }
        vad = null
    }

    companion object {
        private const val TAG = "VadEngine"
        const val SAMPLE_RATE = 16000
        private const val WINDOW_SIZE = 512
        private const val THRESHOLD = 0.35f
    }
}
