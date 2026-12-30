package com.scarlet.watchagent.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Speaks assistant-voice announcements without opening the microphone.
 *
 * Protocol: connect to /ws/voice, send {type:"voice.speak", text}, receive
 * voice.reply + PCM16 16k binary frames + voice.done.  The same server TTS
 * voice as phone mode is used; on network/TTS failure the watch's local TTS
 * engine is used as a fallback so reminders still get announced offline.
 * Audio focus is requested with USAGE_ASSISTANT so other media ducks.
 */
object ProactiveSpeaker {
    private const val TAG = "ProactiveSpeaker"
    private const val DEFAULT_ENDPOINT = "wss://39.108.93.52:10021/ws/voice"
    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var localTts: LocalTts? = null
    private val lock = Any()

    fun isSpeaking(): Boolean = synchronized(lock) { session != null }

    fun speak(context: Context, text: String, onDone: (Boolean) -> Unit): Boolean {
        val app = context.applicationContext
        synchronized(lock) {
            if (session != null) stopLocked()
            val s = Session(app, text, onDone)
            session = s
            s.start()
        }
        return true
    }

    fun stop() { synchronized(lock) { stopLocked() } }

    private fun stopLocked() {
        val s = session
        session = null
        s?.cancel()
        runCatching { localTts?.stop() }
    }

    private fun clearSession(s: Session) {
        synchronized(lock) { if (session === s) session = null }
    }

    private fun fallback(context: Context, text: String, cb: (Boolean) -> Unit) {
        Log.i(TAG, "server TTS unavailable, falling back to local TTS")
        main.post {
            val tts = localTts ?: LocalTts(context).also { localTts = it }
            tts.speak(text) { cb(true) }
        }
    }

    private fun voiceUrl(context: Context): String {
        val custom = context.getSharedPreferences("agent_runtime", Context.MODE_PRIVATE)
            .getString("voice_endpoint", null)
        if (!custom.isNullOrBlank()) {
            return when (custom) {
                "ws://10.13.24.1:8766/ws/voice" -> "wss://10.13.24.1:8766/ws/voice"
                else -> custom
            }
        }
        return DEFAULT_ENDPOINT
    }

    private fun authToken(context: Context): String =
        context.getSharedPreferences("agent_runtime", Context.MODE_PRIVATE)
            .getString("auth_token", "") ?: ""

    private class Session(val ctx: Context, val text: String, val onDone: (Boolean) -> Unit) {
        private val main = Handler(Looper.getMainLooper())
        private val queue = LinkedBlockingQueue<ByteArray>()
        @Volatile private var socket: WebSocket? = null
        @Volatile private var cancelled = false
        @Volatile private var finished = false
        @Volatile private var started = false
        @Volatile private var inputEnded = false
        @Volatile private var totalBytes = 0L
        @Volatile private var track: AudioTrack? = null
        private var writer: Thread? = null
        private var focusRequest: AudioFocusRequest? = null
        private val timeout = Runnable {
            if (!finished && !cancelled) {
                Log.w(TAG, "server announcement timeout started=$started")
                if (!started) {
                    cleanupSocket()
                    ProactiveSpeaker.clearSession(this)
                    ProactiveSpeaker.fallback(ctx, text, onDone)
                } else finish(false)
            }
        }

        fun start() {
            main.postDelayed(timeout, 15_000L)
            val url = voiceUrl(ctx)
            val builder = runCatching { Request.Builder().url(url) }.getOrNull()
            if (builder == null) { fallbackNow(); return }
            val token = authToken(ctx)
            if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
            val ws = runCatching {
                com.scarlet.watchagent.network.PublicNet.clientFor(url).newWebSocket(builder.build(), listener)
            }.getOrNull()
            if (ws == null) { fallbackNow(); return }
            socket = ws
        }

        private fun fallbackNow() {
            if (finished || cancelled) return
            finished = true
            main.removeCallbacks(timeout)
            ProactiveSpeaker.clearSession(this)
            ProactiveSpeaker.fallback(ctx, text, onDone)
        }

        private val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val msg = JSONObject()
                    .put("v", 1).put("type", "voice.speak")
                    .put("turn_id", "speak-" + UUID.randomUUID().toString().take(8))
                    .put("text", text)
                webSocket.send(msg.toString())
                Log.i(TAG, "connected, voice.speak sent chars=${text.length}")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (obj.optString("type")) {
                    "voice.reply" -> Log.i(TAG, "reply text=${obj.optString("text").take(40)}")
                    "voice.error" -> { if (!started) fallbackNow() else finish(false) }
                    "voice.done" -> {
                        inputEnded = true
                        queue.offer(ByteArray(0))
                        if (totalBytes == 0L && !started) fallbackNow()
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size == 0) return
                val data = bytes.toByteArray()
                if (!started) {
                    started = true
                    totalBytes = 0L
                    startWriter()
                }
                totalBytes += data.size
                queue.offer(data)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "ws failure started=$started err=${t.javaClass.simpleName}:${t.message}")
                if (!started) fallbackNow() else finish(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!finished && !cancelled && !started) fallbackNow()
            }
        }

        private fun startWriter() {
            val minBuf = AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            runCatching {
                val am = ctx.getSystemService(AudioManager::class.java)
                val fr = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                focusRequest = fr
                am?.requestAudioFocus(fr)
            }
            val t = runCatching {
                AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(
                        AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, 6400))
                    .setTransferMode(AudioTrack.MODE_STREAM).build()
            }.getOrNull()
            if (t == null) { finish(false); return }
            track = t
            runCatching { t.play() }
            writer = Thread({
                var written = 0L
                try {
                    while (!cancelled) {
                        val chunk = queue.poll(80, TimeUnit.MILLISECONDS) ?: if (inputEnded) break else continue
                        if (chunk.isEmpty()) break
                        var off = 0
                        while (off < chunk.size && !cancelled) {
                            val n = minOf(1600, chunk.size - off)
                            val w = t.write(chunk, off, n)
                            if (w <= 0) break
                            off += w
                            written += w
                        }
                    }
                    val frames = (written / 2).toInt()
                    var guard = 0
                    while (!cancelled && guard < 250) {
                        val head = runCatching { t.playbackHeadPosition }.getOrDefault(0)
                        if (head >= frames - 80) break
                        Thread.sleep(20); guard++
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "play error: ${e.message}")
                }
                val ok = !cancelled && written > 0
                runCatching { t.stop() }
                finish(ok)
            }, "proactive-playback").also { it.start() }
        }

        private fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            cleanupTrack()
            cleanupSocket()
            ProactiveSpeaker.clearSession(this)
            Log.i(TAG, "announcement finished ok=$ok bytes=$totalBytes")
            main.post { onDone(ok) }
        }

        private fun cleanupTrack() {
            val t = track
            track = null
            runCatching { t?.pause(); t?.flush(); t?.release() }
            val am = ctx.getSystemService(AudioManager::class.java)
            focusRequest?.let { runCatching { am?.abandonAudioFocusRequest(it) } }
            focusRequest = null
        }

        private fun cleanupSocket() {
            runCatching { socket?.close(1000, "announce-done") }
            socket = null
        }

        fun cancel() {
            if (cancelled) return
            cancelled = true
            main.removeCallbacks(timeout)
            queue.offer(ByteArray(0))
            cleanupSocket()
            cleanupTrack()
        }
    }
}
