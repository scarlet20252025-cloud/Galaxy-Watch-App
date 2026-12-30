package com.scarlet.watchagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.scarlet.watchagent.service.AgentConnectionService
import com.scarlet.watchagent.service.WakeWordService
import com.scarlet.watchagent.ui.AgentApp
import com.scarlet.watchagent.network.AgentRuntime
import com.scarlet.watchagent.voice.LocalTts
import com.scarlet.watchagent.voice.VoiceRuntime

class MainActivity : ComponentActivity() {
    private var debugTts: LocalTts? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleDebugTts(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7001)
        }
        try {
            AgentConnectionService.start(applicationContext)
        } catch (_: Exception) {
            // If FGS start is temporarily rejected, the in-process runtime still works.
        }
        // Bind the TTS engine early so its model pre-warm happens while the app is
        // idle instead of delaying the first spoken reply.
        try {
            VoiceRuntime.ensureStarted(applicationContext)
        } catch (_: Exception) {
        }
        runCatching { com.scarlet.watchagent.health.HealthManager.ensureMonitoring(applicationContext) }
        setContent { AgentApp() }
        handleStartVoice(intent)
        handleOpenTarget(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugTts(intent)
        val hasDeepLink = intent.hasExtra(EXTRA_START_VOICE) || intent.hasExtra(EXTRA_OPEN_TARGET)
        handleStartVoice(intent)
        handleOpenTarget(intent)
        // Re-opening from the watch face / app list while the activity is still
        // alive (singleTop) must land on Home, not the last conversation.
        if (!hasDeepLink && intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        ) {
            VoiceRuntime.requestNavigation("home")
        }
    }

    /** Notification/deep-link entry, e.g. "approvals" from the ongoing notification. */
    private fun handleOpenTarget(intent: Intent?) {
        val target = intent?.getStringExtra(EXTRA_OPEN_TARGET)?.takeIf { it.isNotBlank() } ?: return
        intent.removeExtra(EXTRA_OPEN_TARGET)
        VoiceRuntime.requestNavigation(target)
    }

    /** Tile / complication / notification action deep entry: start voice listening once. */
    private fun handleStartVoice(intent: Intent?) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_START_VOICE, false)) return
        intent.removeExtra(EXTRA_START_VOICE)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7002)
            return
        }
        // Let AgentApp publish the first watch/DSH context snapshot so the
        // assistant's proactive hints and state answers are populated even on a
        // cold quick-voice launch.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (!isFinishing && !isDestroyed) {
                try {
                    VoiceRuntime.startQuickVoice(applicationContext)
                } catch (_: Exception) {
                }
            }
        }, 350L)
    }

    /** `am start ... --es debug_tts "文本"` works both cold and while already running. */
    private fun handleDebugTts(intent: Intent?) {
        val text = intent?.getStringExtra("debug_tts")?.takeIf { it.isNotBlank() } ?: return
        val t = debugTts ?: LocalTts(applicationContext).also { debugTts = it }
        t.speak(text)
    }

    override fun onDestroy() {
        debugTts?.shutdown()
        debugTts = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        runCatching { com.scarlet.watchagent.health.HealthManager.ensureMonitoring(applicationContext) }
        // Coming back to the foreground is a reliable moment to retry a dropped link.
        try {
            AgentRuntime.ensureStarted(applicationContext)
            AgentRuntime.client.wakeOrReconnect()
        } catch (_: Exception) {
        }
        // Android 14+ only allows starting a microphone FGS while an Activity is
        // visible. If the user left wake word enabled, restore it on foreground;
        // otherwise make sure a previously-enabled KWS service is stopped.
        val prefs = getSharedPreferences(WakeWordService.PREFS_NAME, MODE_PRIVATE)
        if (prefs.getBoolean(WakeWordService.PREF_WAKE_WORD, false) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                WakeWordService.start(this)
            } catch (_: Exception) {
            }
        } else {
            try {
                WakeWordService.stop(this)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val EXTRA_START_VOICE = "start_voice"
        const val EXTRA_OPEN_TARGET = "open_target"
    }
}
