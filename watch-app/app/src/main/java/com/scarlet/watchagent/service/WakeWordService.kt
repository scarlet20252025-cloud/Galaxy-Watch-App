package com.scarlet.watchagent.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.IBinder
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R
import com.scarlet.watchagent.voice.KwsEngine
import com.scarlet.watchagent.voice.VoiceRuntime
import com.scarlet.watchagent.voice.WakeWordBus

/**
 * Always-on local KWS. START ONLY FROM A VISIBLE ACTIVITY (Android 14+ rule:
 * microphone FGS cannot be started from the background). Returns START_NOT_STICKY
 * so the system never restarts it without a visible Activity.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "语音唤醒（静默）", NotificationManager.IMPORTANCE_MIN).apply {
                description = "本地唤醒词监听（麦克风常驻）"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground("正在加载唤醒模型…")
        if (!running) {
            running = true
            worker = Thread({ listenLoop() }, "kws-listener").also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        worker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun listenLoop() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO not granted; stop")
            stopSelf()
            return
        }
        val engine = KwsEngine(this)
        try {
            engine.init()
        } catch (t: Throwable) {
            Log.e(TAG, "KwsEngine init failed", t)
            stopSelf()
            return
        }
        val buf = ShortArray(1600) // 100 ms @ 16 kHz
        val preRoll = ArrayDeque<ShortArray>()
        val preRollFrames = 20
        var kwsActive = false
        var lastLoudAt = 0L
        var noiseFloor = 80.0
        var cooldownUntil = 0L
        var lowBatteryPaused = false
        try {
            while (running) {
                // Low-battery guard: always-on KWS is the largest standby drain
                // (~37mA measured). Pause it below 10% unless charging so the
                // watch can still be used / charged instead of dying quietly.
                if (isLowBattery()) {
                    if (!lowBatteryPaused) {
                        lowBatteryPaused = true
                        Log.i(TAG, "KWS paused: low battery (<=${LOW_BATTERY_PERCENT}%)")
                        updateNotification("电量低，已暂停语音唤醒")
                    }
                    Thread.sleep(15000)
                    continue
                } else if (lowBatteryPaused) {
                    lowBatteryPaused = false
                    Log.i(TAG, "KWS resumed: battery recovered/charging")
                    updateNotification("正在监听唤醒词…")
                }
                // Do not open the mic while a voice turn owns it (VoiceController / TTS playback).
                if (WakeWordBus.voiceActive || System.currentTimeMillis() < cooldownUntil) {
                    Thread.sleep(150)
                    continue
                }
                val recorder = openRecorder()
                if (recorder == null) {
                    Thread.sleep(1000)
                    continue
                }
                updateNotification("正在监听唤醒词…")
                Log.i(TAG, "KWS listen start")
                var hit: String? = null
                kwsActive = false
                preRoll.clear()
                engine.newStream()
                try {
                    recorder.startRecording()
                    while (running && !WakeWordBus.voiceActive) {
                        val n = recorder.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        // Low-cost energy gate: only run the zipformer KWS while
                        // sound is present (2s pre-roll + 1.2s hangover). A fresh
                        // KwsEngine stream is created at each gate open; reusing a
                        // reset()ed stream with pre-roll never triggered on host.
                        var sumSq = 0.0
                        for (i in 0 until n) {
                            val v = buf[i].toDouble()
                            sumSq += v * v
                        }
                        val rms = kotlin.math.sqrt(sumSq / n)
                        // Host tests: wake-test-prompt.wav peaks at RMS ~5000 and
                        // still detects with gate 1000; ambient room noise here is
                        // ~150-500 RMS. Gate 700 avoids most ambient wake-up CPU
                        // while wrist-distance speech/self-TTS (~1700+) still opens.
                        val gate = maxOf(700.0, noiseFloor * 2.5)
                        val keepGate = maxOf(250.0, gate * 0.45)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (rms < gate) {
                            // Adapt to room level so ambient noise does not keep
                            // the KWS continuously active.
                            noiseFloor = noiseFloor * 0.92 + rms * 0.08
                        }
                        val loud = rms >= gate
                        if (loud) lastLoudAt = now
                        var k: String? = null
                        if (!kwsActive && loud) {
                            engine.newStream()
                            for (c in preRoll) {
                                k = engine.accept(c, c.size)
                                if (k != null) break
                            }
                            if (k == null) k = engine.accept(buf, n)
                            kwsActive = true
                            Log.i(TAG, "KWS gate open rms=%.0f noise=%.0f preRoll=%d".format(rms, noiseFloor, preRoll.size))
                        } else if (kwsActive) {
                            k = engine.accept(buf, n)
                            if (rms < keepGate && now - lastLoudAt > 1200) {
                                kwsActive = false
                                Log.i(TAG, "KWS gate idle")
                            }
                        }
                        if (preRoll.size >= preRollFrames) preRoll.removeFirst()
                        preRoll.addLast(buf.copyOf(n))
                        if (k != null) {
                            hit = k
                            break
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "listen loop error: ${t.message}")
                    Thread.sleep(500)
                } finally {
                    try { recorder.stop() } catch (_: Exception) {}
                    try { recorder.release() } catch (_: Exception) {}
                }
                if (hit == null) {
                    Log.i(TAG, "KWS listen end (voiceActive=${WakeWordBus.voiceActive})")
                }
                if (hit != null) {
                    Log.i(TAG, "wake word: $hit")
                    // Standalone voice turn: no DSH session / no UI collector needed.
                    VoiceRuntime.handleWake(applicationContext, hit)
                    vibrate()
                    updateNotification("已唤醒：$hit")
                    cooldownUntil = System.currentTimeMillis() + COOLDOWN_MS
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            engine.release()
        }
    }

    private fun isLowBattery(): Boolean {
        return try {
            val bm = getSystemService(BatteryManager::class.java) ?: return false
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            !bm.isCharging && level in 1..LOW_BATTERY_PERCENT
        } catch (_: Exception) {
            false
        }
    }

    private fun openRecorder(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(
            KwsEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                KwsEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min * 2, 6400),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "AudioRecord create failed: ${t.message}")
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return null
        }
        return rec
    }

    private fun vibrate() {
        try {
            val vibrator = getSystemService(VibratorManager::class.java)?.defaultVibrator
            vibrator?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("语音唤醒")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
    }

    private fun startAsForeground(text: String) {
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(text),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed: ${t.message}")
            stopSelf()
        }
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "WakeWordService"
        private const val CHANNEL_ID = "wake_word_silent_v2"
        private const val NOTIFICATION_ID = 1002
        private const val LOW_BATTERY_PERCENT = 10
        private const val COOLDOWN_MS = 3000L
        const val ACTION_STOP = "com.scarlet.watchagent.action.STOP_WAKE_WORD"
        const val PREFS_NAME = "agent_runtime"
        const val PREF_WAKE_WORD = "wakeword_enabled"

        /** MUST be called while an Activity of this app is visible (Android 14+). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, WakeWordService::class.java),
            )
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, WakeWordService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
