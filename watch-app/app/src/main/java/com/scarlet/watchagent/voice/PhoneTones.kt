package com.scarlet.watchagent.voice

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Short call-progress beeps for phone mode, mirroring a real handset:
 * a double beep when the call connects, and a low call-drop tone after the
 * goodbye speech finishes (or when the user hangs up with the button).
 */
object PhoneTones {
    private const val TAG = "PhoneTones"
    private const val STREAM = AudioManager.STREAM_VOICE_CALL
    private const val VOLUME = 90
    private val main = Handler(Looper.getMainLooper())

    fun playConnect() {
        play(ToneGenerator.TONE_PROP_BEEP2, 500, "connect")
    }

    fun playHangup() {
        play(ToneGenerator.TONE_CDMA_CALLDROP_LITE, 600, "hangup")
    }

    private fun play(toneType: Int, durationMs: Int, label: String) {
        main.post {
            try {
                val tone = ToneGenerator(STREAM, VOLUME)
                tone.startTone(toneType, durationMs)
                main.postDelayed({ runCatching { tone.release() } }, (durationMs + 350).toLong())
                Log.i(TAG, "phone tone $label stream=$STREAM type=$toneType duration=${durationMs}ms")
            } catch (t: Throwable) {
                Log.w(TAG, "phone tone $label failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }
}
