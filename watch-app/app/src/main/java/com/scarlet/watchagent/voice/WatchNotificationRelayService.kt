package com.scarlet.watchagent.voice

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.scarlet.watchagent.MainActivity
import java.util.concurrent.ConcurrentHashMap

/**
 * Relays native watch notifications to the assistant voice.
 *
 * Conflict rules:
 *  - Own notifications are ignored (no speech loop); our own reminder/health
 *    alerts already go through AnnouncementManager with silent notifications.
 *  - Native Samsung Health alerts are spoken by the assistant and marked in a
 *    shared pref so HealthAlertNotifier skips its own duplicate health alert
 *    for 10 minutes; the native health notification is dismissed after
 *    speaking so the user does not get two sound cues.
 *  - Native alarm/reminder/calendar notifications may be spoken without being
 *    dismissed; messages/media/calls/ongoing notifications are left alone.
 *  - DND or an active user voice session => no speech; native notifications
 *    stay untouched.
 *  - All native notifications are deduplicated by key/content for 60 seconds.
 */
class WatchNotificationRelayService : NotificationListenerService() {
    private val lastKeyAt = ConcurrentHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "notification listener connected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val ctx = applicationContext
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        val n = sbn.notification ?: return
        if (!AnnouncementManager.relayEnabled(ctx)) return
        if (AnnouncementManager.isDnd(ctx)) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val category = n.category ?: ""
        if (category == Notification.CATEGORY_CALL || category == Notification.CATEGORY_TRANSPORT ||
            category == Notification.CATEGORY_SERVICE || category == Notification.CATEGORY_PROGRESS) return
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isOngoing && category != Notification.CATEGORY_ALARM) return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (n.priority < Notification.PRIORITY_DEFAULT && category != Notification.CATEGORY_ALARM) return

        val isHealth = pkg == "com.samsung.android.wear.shealth" || pkg.contains("shealth")
        val allowedPackages = setOf(
            "com.samsung.android.wear.shealth", "com.samsung.android.shealthmonitor",
            "com.samsung.android.shealthmonitors", "com.samsung.android.app.reminder",
            "com.samsung.android.watch.alarm", "com.samsung.android.calendar"
        )
        val isImportantCat = category == Notification.CATEGORY_ALARM || category == Notification.CATEGORY_REMINDER ||
            category == Notification.CATEGORY_EVENT
        if (!isHealth && pkg !in allowedPackages && !isImportantCat) return

        val now = System.currentTimeMillis()
        val last = lastKeyAt[sbn.key] ?: 0L
        if (now - last < 60_000L) return
        lastKeyAt[sbn.key] = now

        val body = when {
            isHealth -> "小腕健康提醒：${listOf(title, text).filter { it.isNotBlank() }.joinToString("，")}"
            title.isNotBlank() && text.isNotBlank() -> "$title：$text"
            else -> listOf(title, text).first { it.isNotBlank() }
        }.take(180)

        if (isHealth) {
            markNativeHealthAlert(ctx, "$title $text", now)
        }
        val accepted = AnnouncementManager.speakOrQueue(ctx, body, if (isHealth) "health" else "native")
        if (accepted && isHealth) {
            // Spoken by 小腕: dismiss the native health notification so there is
            // only one cue and one piece of content in front of the user.
            runCatching { cancelNotification(sbn.key) }
        }
        Log.i(TAG, "native notification pkg=$pkg health=$isHealth accepted=$accepted text=${body.take(50)}")
    }

    private fun markNativeHealthAlert(ctx: Context, content: String, now: Long) {
        val p = ctx.getSharedPreferences("health_state", Context.MODE_PRIVATE)
        val e = p.edit().putLong("native_health_any_at", now)
        val type = when {
            content.contains("心率") || content.contains("心跳") || content.contains("heart") -> "hr"
            content.contains("血氧") || content.contains("spo2") || content.contains("oxygen") -> "spo2"
            content.contains("久坐") || content.contains("活动") || content.contains("步") -> "sedentary"
            content.contains("睡眠") || content.contains("睡") -> "sleep"
            else -> "general"
        }
        e.putLong("native_alert_at_$type", now).apply()
        Log.i(TAG, "native health alert type=$type")
    }

    companion object {
        private const val TAG = "NotifyRelay"
    }
}
