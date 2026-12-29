package com.scarlet.watchagent.debug

import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.IBinder
import android.util.Log

/**
 * Debug-only loopback source: plays a recorded command through the watch
 * speaker so the voice WS/streaming playback path can be tested without a
 * human speaking next to the watch.
 */
class VoiceEchoService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Thread({
            try {
                val am = getSystemService(AudioManager::class.java)
                val stream = AudioManager.STREAM_MUSIC
                am.setStreamVolume(stream, am.getStreamMaxVolume(stream), 0)
                val raw = assets.open("voice/cmd_only.wav").use { it.readBytes() }
                // Canonical 44-byte WAV header followed by 16 kHz mono PCM16.
                val pcm = if (raw.size > 44) raw.copyOfRange(44, raw.size) else raw
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(16000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(6400)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                Log.i("VoiceEcho", "echo playback start bytes=${pcm.size}")
                var off = 0
                while (off < pcm.size) {
                    val n = minOf(1600, pcm.size - off)
                    track.write(pcm, off, n)
                    off += n
                }
                Thread.sleep(500)
                track.stop()
                track.release()
                Log.i("VoiceEcho", "echo playback done")
            } catch (e: Exception) {
                Log.w("VoiceEcho", "echo playback failed: ${e.message}")
            }
            stopSelf()
        }, "voice-echo").start()
        return START_NOT_STICKY
    }
}
