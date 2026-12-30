package com.scarlet.watchagent.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.AudioManager
import android.util.Log
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom call-progress chimes for phone mode.
 *
 * The old ToneGenerator beeps (TONE_PROP_BEEP2 / TONE_CDMA_CALLDROP_LITE) sounded
 * harsh and dated on the watch speaker. These are short music-box style chimes
 * synthesized as 24 kHz PCM:
 *  - connect: a soft rising C5-E5-G5 arpeggio
 *  - hangup:  a mirrored falling G5-E5-C5 arpeggio
 * Played on the voice-call audio usage so they follow the in-call loudness.
 */
object PhoneTones {
    private const val TAG = "PhoneTones"
    private const val SAMPLE_RATE = 24000
    private const val STREAM = AudioManager.STREAM_VOICE_CALL
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "phone-tone").apply { isDaemon = true }
    }

    private data class Note(val freq: Double, val startMs: Int, val amp: Double)

    fun playConnect() {
        // Rising arpeggio: bright, friendly "connected" cue.
        val notes = listOf(
            Note(523.25, 0, 0.52),    // C5
            Note(659.25, 105, 0.52),  // E5
            Note(783.99, 210, 0.58),  // G5
        )
        play(notes, 650, "connect")
    }

    fun playHangup() {
        // Mirror falling arpeggio: softer and a little slower, clearly "ended".
        val notes = listOf(
            Note(783.99, 0, 0.48),    // G5
            Note(659.25, 115, 0.48),  // E5
            Note(523.25, 230, 0.52),  // C5
        )
        play(notes, 760, "hangup")
    }

    private fun play(notes: List<Note>, totalMs: Int, label: String) {
        executor.submit {
            var track: AudioTrack? = null
            try {
                val pcm = synth(notes, totalMs)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((totalMs + 80).toLong())
                Log.i(TAG, "phone chime $label notes=${notes.size} duration=${totalMs}ms stream=$STREAM")
            } catch (t: Throwable) {
                Log.w(TAG, "phone chime $label failed: ${t.javaClass.simpleName}: ${t.message}")
                runCatching {
                    val fallback = ToneGenerator(STREAM, 70)
                    if (label == "connect") fallback.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
                    else fallback.startTone(ToneGenerator.TONE_CDMA_CALLDROP_LITE, 300)
                    Thread.sleep(450)
                    fallback.release()
                }
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
            }
        }
    }

    /** Synthesizes a bell/music-box chime: sine carrier + gentle 2nd/3rd harmonics + fast soft attack, long decay. */
    private fun synth(notes: List<Note>, totalMs: Int): ShortArray {
        val sr = SAMPLE_RATE
        val total = sr * totalMs / 1000
        val acc = DoubleArray(total)
        val ringMs = 440
        for (n in notes) {
            val start = n.startMs * sr / 1000
            val len = min(sr * ringMs / 1000, total - start)
            if (len <= 0) continue
            val f = n.freq
            for (i in 0 until len) {
                val t = i.toDouble() / sr
                val attack = 1.0 - exp(-t / 0.006)
                val decay = exp(-t / 0.165)
                val fade = (len - i).coerceAtMost(sr * 30 / 1000).toDouble() / (sr * 30 / 1000)
                val env = attack * decay * min(1.0, fade)
                val w = 2.0 * PI * f * t
                val tone = sin(w) + 0.18 * sin(2.0 * w) + 0.06 * sin(3.0 * w) +
                           0.22 * sin(2.0 * PI * (f * 1.004) * t)
                acc[start + i] += n.amp * env * tone
            }
        }
        var peak = 0.0
        for (v in acc) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        val gain = if (peak > 0.82) 0.82 / peak else 1.0
        val out = ShortArray(total)
        for (i in 0 until total) {
            val v = (acc[i] * gain).coerceIn(-1.0, 1.0)
            out[i] = (v * 32767.0).toInt().toShort()
        }
        return out
    }
}
