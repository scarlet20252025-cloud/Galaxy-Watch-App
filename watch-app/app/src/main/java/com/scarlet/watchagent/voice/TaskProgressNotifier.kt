package com.scarlet.watchagent.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R

/**
 * Visible progress + final report for a voice-delegated DSH work task.
 * The notification is silent (TTS is the voice report); it exists so the user
 * can see the analysis state even when the app UI is not on that session.
 */
object TaskProgressNotifier {
    private const val CH_PROGRESS = "watchagent_task_progress"
    private const val CH_REPORT = "watchagent_task_reports"
    private const val ID_PROGRESS = 7301
    private const val ID_REPORT = 7302

    private fun ensureChannels(nm: NotificationManager) {
        if (nm.getNotificationChannel(CH_PROGRESS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_PROGRESS, "小腕分析进度", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "正在分析任务时的静默进度通知"
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        if (nm.getNotificationChannel(CH_REPORT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_REPORT, "小腕分析结果", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "分析完成后的文字结果（语音播报由小腕另行播放）"
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
    }

    private fun openAppIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun update(ctx: Context, title: String, activity: String, steps: Int, elapsedSec: Int) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(nm)
        val t = title.ifBlank { "当前会话" }.take(18)
        val bits = mutableListOf<String>()
        if (activity.isNotBlank()) bits.add(activity.take(24))
        if (steps > 0) bits.add("第 ${steps} 步")
        if (elapsedSec >= 60) bits.add("%d 分 %d 秒".format(elapsedSec / 60, elapsedSec % 60))
        val text = bits.joinToString(" · ").ifBlank { "正在准备分析…" }
        val n = Notification.Builder(ctx, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("小腕正在分析《$t》")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent(ctx))
            .build()
        runCatching { nm.notify(ID_PROGRESS, n) }
    }

    fun cancel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(ID_PROGRESS) }
    }

    fun report(ctx: Context, title: String, summary: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(nm)
        runCatching { nm.cancel(ID_PROGRESS) }
        val t = title.ifBlank { "当前会话" }.take(18)
        val body = summary.ifBlank { "分析完成啦，点开查看详细内容。" }.take(600)
        val n = Notification.Builder(ctx, CH_REPORT)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("小腕分析完了 · 《$t》")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(ctx))
            .build()
        runCatching { nm.notify(ID_REPORT, n) }
    }
}
