package com.scarlet.watchagent.voice

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Arbitration between assistant speech, proactive announcements and native
 * notifications.
 *
 * Priority (highest first):
 *   1. user-initiated voice session / phone call (never interrupted; ongoing
 *      announcements are stopped when a new user voice turn starts);
 *   2. queued announcements (reminders > native/health), spoken when idle;
 *   3. direct speech if idle.
 *
 * Rules:
 *   - Do Not Disturb always disables proactive speech (caller then posts a
 *     normal notification and lets the system handle DND).
 *   - No speech while user voice is active; announcements are queued (max 4,
 *     max age 3 min) and flushed after the voice session returns to idle.
 *   - Duplicate identical announcements within 15 s are dropped.
 *   - The assistant's own reminder/health notifications are posted silently
 *     when speech is accepted, so there is no double sound; if speech is
 *     unavailable they fall back to the normal high-importance notification.
 */
object AnnouncementManager {
    private const val TAG = "Announcement"
    private const val PREFS = "announcement_settings"
    private const val KEY_ENABLED = "announce_enabled"
    private const val KEY_RELAY = "relay_enabled"
    private const val MAX_QUEUE = 4
    private const val MAX_AGE_MS = 3 * 60 * 1000L
    private const val DEDUPE_MS = 15_000L

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Queued>()
    private val lastSpoken = ConcurrentHashMap<String, Long>()
    private var flushScheduled = false
    private var current: String? = null
    @Volatile private var appCtx: Context? = null

    private data class Queued(val text: String, val category: String, val at: Long)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun announcementsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) {
            clearQueue()
            stopSpeaking()
        }
    }

    fun relayEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_RELAY, true)

    fun setRelayEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_RELAY, enabled).apply()
    }

    fun hasNotificationAccess(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.split(':').any { it.startsWith(ctx.packageName + "/") }
    }

    fun openNotificationAccessSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun isDnd(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    fun isUserVoiceBusy(): Boolean {
        if (VoiceRuntime.phoneMode.value) return true
        val phase = VoiceRuntime.state.value.phase
        return phase != VoicePhase.IDLE && phase != VoicePhase.ERROR
    }

    /** Speak now or queue behind an active user voice session. Returns false when speech is unavailable (disabled / DND). */
    fun speakOrQueue(ctx: Context, text: String, category: String = "notification"): Boolean {
        val app = ctx.applicationContext
        appCtx = app
        val body = text.trim()
        if (body.isEmpty()) return false
        if (!announcementsEnabled(app)) return false
        if (isDnd(app)) return false
        val now = SystemClock.elapsedRealtime()
        val prev = lastSpoken[body]
        if (prev != null && now - prev < DEDUPE_MS) return true
        synchronized(queue) {
            if (current == body) return true
            if (isUserVoiceBusy() || ProactiveSpeaker.isSpeaking()) {
                val exists = queue.any { it.text == body }
                if (!exists) {
                    if (queue.size >= MAX_QUEUE) queue.removeFirst()
                    queue.addLast(Queued(body, category, System.currentTimeMillis()))
                }
                scheduleFlush()
                Log.i(TAG, "queued category=$category (busy) text=${body.take(40)} size=${queue.size}")
                return true
            }
        }
        startSpeak(app, body, category)
        return true
    }

    private fun startSpeak(app: Context, body: String, category: String) {
        lastSpoken[body] = SystemClock.elapsedRealtime()
        synchronized(queue) { current = body }
        Log.i(TAG, "speaking category=$category text=${body.take(50)}")
        ProactiveSpeaker.speak(app, body) { ok ->
            Log.i(TAG, "speak done ok=$ok category=$category")
            synchronized(queue) { if (current == body) current = null }
            scheduleFlush()
        }
    }

    private fun scheduleFlush() {
        if (flushScheduled) return
        flushScheduled = true
        main.postDelayed({ flushScheduled = false; flushQueue() }, 1200L)
    }

    fun flushQueue() {
        val ctx = appCtx ?: return
        if (!announcementsEnabled(ctx) || isDnd(ctx)) return
        if (isUserVoiceBusy() || ProactiveSpeaker.isSpeaking()) {
            synchronized(queue) { if (queue.isNotEmpty()) scheduleFlush() }
            return
        }
        val now = System.currentTimeMillis()
        while (true) {
            val next = synchronized(queue) {
                while (queue.isNotEmpty() && now - queue.first().at > MAX_AGE_MS) queue.removeFirst()
                // reminders first, then health, then native notifications
                val best = queue.minWithOrNull(compareBy({ priority(it.category) }, { it.at })) ?: return
                queue.remove(best)
                best
            }
            startSpeak(ctx, next.text, next.category)
            return
        }
    }

    private fun priority(category: String): Int = when (category) {
        "navigation" -> 0
        "reminder" -> 0
        "task" -> 1
        "health" -> 1
        else -> 2
    }

    fun stopSpeaking() {
        ProactiveSpeaker.stop()
        synchronized(queue) { current = null }
    }

    /** A new user-initiated voice turn always wins over proactive speech. */
    fun onUserVoiceStarted() {
        if (ProactiveSpeaker.isSpeaking()) Log.i(TAG, "user voice started: stopping proactive speech")
        stopSpeaking()
    }

    fun clearQueue() {
        synchronized(queue) { queue.clear(); current = null }
    }
}
