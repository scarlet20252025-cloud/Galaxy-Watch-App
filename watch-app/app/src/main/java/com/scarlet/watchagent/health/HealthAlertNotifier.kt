package com.scarlet.watchagent.health

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.util.Log
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R
import com.scarlet.watchagent.voice.AnnouncementManager
import org.json.JSONObject
import java.util.Calendar

/** Evaluates health/device rules and posts respectful, rate-limited alerts. */
object HealthAlertNotifier {
    private const val TAG = "HealthAlert"
    private const val PREFS = "health_state"
    const val CHANNEL_ID = HealthManager.CHANNEL_ALERTS
    private const val CHANNEL_SILENT = "watchagent_health_silent"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID, "健康与设备提醒", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "心率、久坐、低电量等主动提醒"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 150, 250)
            }
            nm.createNotificationChannel(ch)
        }
        if (nm.getNotificationChannel(CHANNEL_SILENT) == null) {
            val silent = NotificationChannel(CHANNEL_SILENT, "健康提醒（仅视觉）", NotificationManager.IMPORTANCE_LOW).apply {
                description = "语音播报时的静默视觉通知"
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(silent)
        }
    }

    private fun notify(ctx: Context, id: Int, title: String, text: String) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val spoken = AnnouncementManager.speakOrQueue(ctx, "小腕健康提醒：$text", "health")
        val channel = if (spoken) CHANNEL_SILENT else CHANNEL_ID
        val pi = PendingIntent.getActivity(
            ctx, id,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(id, n) }.onFailure { Log.w(TAG, "notify failed: ${it.message}") }
        Log.i(TAG, "alert id=$id title=$title text=$text")
    }

    private fun cooldownOk(ctx: Context, key: String, cooldownMs: Long, now: Long): Boolean {
        val last = prefs(ctx).getLong("alert_at_$key", 0L)
        return now - last >= cooldownMs
    }

    private fun markAlert(ctx: Context, key: String, type: String, text: String, now: Long) {
        prefs(ctx).edit()
            .putLong("alert_at_$key", now)
            .putString("last_alert", JSONObject().put("type", type).put("text", text).put("at", now).toString())
            .apply()
    }

    private fun isNight(now: Long): Boolean {
        val h = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return h >= 23 || h < 7
    }

    fun evaluate(ctx: Context) {
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val rules = HealthManager.rules(ctx)
        val snap = HealthManager.snapshot(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val dnd = nm?.currentInterruptionFilter != null &&
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        if (dnd) return
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val charging = bm?.isCharging == true || snap.optBoolean("charging", false)
        val wearing = snap.optBoolean("wearing", false) && !charging

        // 1) Low battery (allowed at night once per cooldown)
        runCatching {
            val battery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val threshold = rules.optInt("battery_low", 20)
            if (battery in 0..threshold && !charging && cooldownOk(ctx, "battery_low", 4 * 3600_000L, now)) {
                val text = "手表电量只剩 $battery% 啦，记得充电呀。"
                notify(ctx, 8101, "小腕的健康提醒 · 电量偏低", text)
                markAlert(ctx, "battery_low", "battery_low", text, now)
            }
        }

        if (isNight(now)) {
            updateSedentaryBaseline(ctx, snap, now)
            return
        }
        // Off-wrist / on the charger: no fresh heart-rate signal means we cannot
        // claim the user is exercising, tachycardic, or sitting still for too long.
        // Reset the stale false-alert state so it cannot suppress or colour later alerts.
        if (charging || !wearing) {
            p.edit()
                .remove("alert_at_hr_high").remove("alert_at_hr_low")
                .remove("alert_at_spo2_low").remove("alert_at_sedentary")
                .remove("last_alert")
                .apply()
            updateSedentaryBaseline(ctx, snap, now)
            Log.i(TAG, "health alerts skipped: charging=$charging wearing=$wearing")
            return
        }
        // Native Samsung Health alert took priority for the same window: do
        // not post our own duplicate for 10 minutes (the relay already spoke it).
        if (now - p.getLong("native_health_any_at", 0L) <= 10 * 60_000L) {
            updateSedentaryBaseline(ctx, snap, now)
            return
        }

        // 2) Heart rate range (only trust a recent reading)
        runCatching {
            if (snap.opt("heart_rate") != null && !snap.isNull("heart_rate")) {
                val hr = snap.optDouble("heart_rate", 0.0)
                val t = if (snap.has("heart_rate_time") && !snap.isNull("heart_rate_time")) snap.optLong("heart_rate_time", 0L)
                        else snap.optLong("updated_at", 0L)
                val fresh = t > 0L && now - t <= 10 * 60_000L
                if (fresh && hr > 0.0) {
                    val high = rules.optInt("hr_high", 120).toDouble()
                    val low = rules.optInt("hr_low", 45).toDouble()
                    if (hr >= high && cooldownOk(ctx, "hr_high", 2 * 3600_000L, now)) {
                        val text = "心率刚才到了 ${hr.toInt()} 次/分，先停下来休息一下、慢慢深呼吸；如果不舒服或者一直降不下来，记得告诉家人或及时就医。"
                        notify(ctx, 8102, "小腕的健康提醒 · 心率偏快", text)
                        markAlert(ctx, "hr_high", "hr_high", text, now)
                    } else if (hr <= low && cooldownOk(ctx, "hr_low", 2 * 3600_000L, now)) {
                        val text = "心率刚才只有 ${hr.toInt()} 次/分。如果不舒服或者一直偏低，记得及时告诉家人或就医。"
                        notify(ctx, 8103, "小腕的健康提醒 · 心率偏慢", text)
                        markAlert(ctx, "hr_low", "hr_low", text, now)
                    }
                }
            }
        }

        // 3) Low SpO2 (if Health Connect provides a recent reading)
        runCatching {
            if (snap.opt("spo2") != null && !snap.isNull("spo2") && now - snap.optLong("updated_at", 0L) <= 30 * 60_000L) {
                val spo2 = snap.optDouble("spo2", 100.0)
                if (spo2 > 0 && spo2 < 90.0 && cooldownOk(ctx, "spo2_low", 4 * 3600_000L, now)) {
                    val text = "血氧测到 ${spo2.toInt()}%，如果觉得不舒服请先休息复测，持续偏低或胸闷气短请及时就医。"
                    notify(ctx, 8104, "小腕的健康提醒 · 血氧偏低", text)
                    markAlert(ctx, "spo2_low", "spo2_low", text, now)
                }
            }
        }

        // 4) Sedentary reminder (daytime, worn only, with a per-day baseline reset)
        runCatching {
            val steps = if (snap.opt("steps") != null && !snap.isNull("steps")) snap.optInt("steps", -1) else -1
            if (steps >= 0) {
                val h = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
                if (h in 8..21) {
                    val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
                    val savedDay = p.getString("sed_day", "")
                    val lastSteps = p.getInt("sed_last_steps", -1)
                    val changeAt = p.getLong("sed_change_at", 0L)
                    if (savedDay != day || lastSteps < 0 || steps < lastSteps || steps > lastSteps || changeAt <= 0L) {
                        p.edit().putString("sed_day", day).putInt("sed_last_steps", steps).putLong("sed_change_at", now).apply()
                    } else {
                        val mins = rules.optInt("sedentary_minutes", 90)
                        val quietFor = now - changeAt
                        if (quietFor >= mins * 60_000L && cooldownOk(ctx, "sedentary", 2 * 3600_000L, now)) {
                            val text = "已经约 ${mins} 分钟没怎么动啦，起来走两步、活动活动肩膀吧。"
                            notify(ctx, 8105, "小腕的健康提醒 · 动一动", text)
                            markAlert(ctx, "sedentary", "sedentary", text, now)
                        }
                    }
                }
            }
        }
    }

    private fun updateSedentaryBaseline(ctx: Context, snap: JSONObject, now: Long) {
        val steps = if (snap.opt("steps") != null && !snap.isNull("steps")) snap.optInt("steps", -1) else -1
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
        if (steps >= 0) {
            prefs(ctx).edit().putString("sed_day", day).putInt("sed_last_steps", steps).putLong("sed_change_at", now).apply()
        } else {
            prefs(ctx).edit().putString("sed_day", day).putLong("sed_change_at", now).apply()
        }
    }
}
