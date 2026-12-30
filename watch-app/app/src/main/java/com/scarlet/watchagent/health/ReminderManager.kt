package com.scarlet.watchagent.health

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R
import com.scarlet.watchagent.voice.AnnouncementManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Local reminders (one-shot or daily) delivered as watch notifications even when voice mode is not active. */
object ReminderManager {
    private const val TAG = "ReminderManager"
    private const val PREFS = "watchagent_reminders"
    private const val KEY = "items"
    private const val CHANNEL = "watchagent_reminders"
    private const val CHANNEL_SILENT = "watchagent_reminders_silent"
    const val ACTION_REMIND = "com.scarlet.watchagent.action.REMINDER"
    const val EXTRA_ID = "reminder_id"
    const val EXTRA_TEXT = "reminder_text"
    const val EXTRA_REPEAT = "reminder_repeat"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): JSONArray {
        val raw = prefs(ctx).getString(KEY, "[]") ?: "[]"
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    private fun save(ctx: Context, arr: JSONArray) {
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun listSorted(ctx: Context): JSONArray {
        val arr = list(ctx)
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .sortedBy { it.optLong("at_ms", 0L) }
        val out = JSONArray()
        for (it in items) out.put(it)
        return out
    }

    private fun fmtTime(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    fun add(ctx: Context, text: String, target: String? = null, delaySec: Long? = null,
            repeat: String = "once"): JSONObject? {
        val body = text.trim()
        if (body.isEmpty()) return null
        val now = System.currentTimeMillis()
        val rep = if (repeat == "daily") "daily" else "once"
        val at: Long = when {
            delaySec != null && delaySec > 0 -> now + delaySec * 1000L
            !target.isNullOrBlank() -> {
                val m = Regex("^(\\d{1,2})[:：](\\d{2})$").find(target.trim())
                if (m == null) return null
                val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
                if (h !in 0..23 || min !in 0..59) return null
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= now + 3000L) add(Calendar.DAY_OF_YEAR, 1)
                }
                cal.timeInMillis
            }
            else -> return null
        }
        val item = JSONObject()
            .put("id", UUID.randomUUID().toString().take(8))
            .put("text", body.take(80))
            .put("target", fmtTime(at))
            .put("repeat", rep)
            .put("at_ms", at)
        val arr = listSorted(ctx)
        arr.put(item)
        save(ctx, arr)
        schedule(ctx, item.getString("id"), item.getString("text"), at, rep)
        Log.i(TAG, "added id=${item.getString("id")} text=$body at=${fmtTime(at)} repeat=$rep")
        return item
    }

    /** Cancel matching reminders. Returns number removed. */
    fun cancel(ctx: Context, target: String?): Int {
        val q = (target ?: "").trim()
        val all = q.isEmpty() || q in listOf("all", "全部", "所有", "所有提醒", "全部提醒", "全部取消")
        val arr = list(ctx)
        val kept = JSONArray()
        var removed = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val text = item.optString("text")
            val match = all || id == q || text == q || text.contains(q, ignoreCase = true) || q.contains(text, ignoreCase = true)
            if (match) {
                cancelAlarm(ctx, id)
                removed++
            } else kept.put(item)
        }
        if (removed > 0) save(ctx, kept)
        Log.i(TAG, "cancel target=$q removed=$removed")
        return removed
    }

    fun cancelAll(ctx: Context) {
        val arr = list(ctx)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { cancelAlarm(ctx, it.optString("id")) }
        save(ctx, JSONArray())
    }

    fun rescheduleAll(ctx: Context) {
        val arr = list(ctx)
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val at = item.optLong("at_ms", 0L)
            if (at > 0) schedule(ctx, item.optString("id"), item.optString("text"), at, item.optString("repeat", "once"))
        }
    }

    private fun alarmIntent(ctx: Context, id: String, text: String, repeat: String): Intent =
        Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_REMIND)
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_REPEAT, repeat)

    private fun pending(ctx: Context, id: String, text: String, repeat: String, flags: Int): PendingIntent {
        return PendingIntent.getBroadcast(
            ctx, id.hashCode(), alarmIntent(ctx, id, text, repeat),
            flags or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun schedule(ctx: Context, id: String, text: String, atMs: Long, repeat: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(ctx, id, text, repeat, PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
        }.onFailure { Log.w(TAG, "schedule failed: ${it.message}") }
    }

    private fun cancelAlarm(ctx: Context, id: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(ctx, id, "", "once", PendingIntent.FLAG_NO_CREATE)
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    /** Called by ReminderReceiver. */
    fun onAlarm(ctx: Context, id: String, text: String, repeat: String) {
        notifyReminder(ctx, id, text)
        val arr = list(ctx)
        val kept = JSONArray()
        var foundItem: JSONObject? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") == id) foundItem = item else kept.put(item)
        }
        val item = foundItem
        if (item != null) {
            if (repeat == "daily" || item.optString("repeat") == "daily") {
                val now = System.currentTimeMillis()
                var next = item.optLong("at_ms", now) + 24 * 3600_000L
                while (next <= now + 1000L) next += 24 * 3600_000L
                item.put("at_ms", next)
                item.put("target", fmtTime(next))
                kept.put(item)
                schedule(ctx, id, text, next, "daily")
            }
            save(ctx, kept)
        }
    }

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "小腕提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "到点提醒"
                    enableVibration(true)
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_SILENT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SILENT, "小腕提醒（仅视觉）", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
    }

    private fun notifyReminder(ctx: Context, id: String, text: String) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val spoken = AnnouncementManager.speakOrQueue(ctx, "小腕提醒：$text", "reminder")
        val channel = if (spoken) CHANNEL_SILENT else CHANNEL
        val pi = PendingIntent.getActivity(
            ctx, id.hashCode(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("小腕提醒")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(8200 + (id.hashCode() and 0xff), n) }
        Log.i(TAG, "reminder fired id=$id text=$text")
    }
}
