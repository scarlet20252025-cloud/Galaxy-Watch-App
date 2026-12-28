package com.scarlet.watchagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.scarlet.watchagent.model.RunState
import androidx.core.app.NotificationCompat
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.R
import com.scarlet.watchagent.network.AgentRuntime

/**
 * Keeps the control-plane WebSocket and AgentRuntime alive while the user is away
 * from the app. Started only from the visible MainActivity (never from a
 * complication/broadcast receiver), so it is allowed to become a foreground service.
 */
class AgentConnectionService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var lastText: String = ""
    private val refreshNotification = Runnable { refreshNotificationText() }
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val connectionHeartbeat = object : Runnable {
        override fun run() {
            try {
                AgentRuntime.client.wakeOrReconnect()
            } catch (_: Exception) {
            }
            main.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startAsForeground()
        AgentRuntime.ensureStarted(applicationContext)
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    AgentRuntime.client.wakeOrReconnect()
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
        main.postDelayed(connectionHeartbeat, 30_000L)
        AgentRuntime.store.onNotificationSummary = {
            // Coalesce bursts of snapshot/delta updates into one notification
            // refresh; notification updates are relatively expensive on Wear OS.
            main.removeCallbacks(refreshNotification)
            main.postDelayed(refreshNotification, 600L)
        }
        main.postDelayed(refreshNotification, 800L)
    }

    override fun onDestroy() {
        if (AgentRuntime.store.onNotificationSummary != null) {
            AgentRuntime.store.onNotificationSummary = null
        }
        main.removeCallbacks(refreshNotification)
        main.removeCallbacks(connectionHeartbeat)
        main.removeCallbacksAndMessages(null)
        try {
            networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
        networkCallback = null
        super.onDestroy()
    }

    /** Proactive status in the ongoing notification: approvals / running tasks. */
    private fun refreshNotificationText() {
        val store = AgentRuntime.store
        val pending = store.approvals.size
        val running = store.sessions.count {
            it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL
        }
        val text = when {
            pending > 0 -> "$pending 项审批待处理 · 说“允许”"
            running > 0 -> "已连接 · $running 个任务运行中"
            store.connection != com.scarlet.watchagent.network.ConnectionState.CONNECTED -> "未连接网关"
            else -> "已连接网关，保持后台值守"
        }
        if (text == lastText) return
        lastText = text
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text, pending))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AgentRuntime.ensureStarted(applicationContext)
        AgentRuntime.client.wakeOrReconnect()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后台连接",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持与电脑网关的连接"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun startAsForeground() {
        val pending = AgentRuntime.store.approvals.size
        val notification: Notification = buildNotification("已连接网关，保持后台值守", pending)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(text: String, pending: Int = 0): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val voice = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_START_VOICE, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val approvals = PendingIntent.getActivity(
            this,
            3,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_OPEN_TARGET, "approvals")
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("WatchAgent")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_btn_speak_now, "说句话", voice)
        if (pending > 0) {
            builder.addAction(android.R.drawable.ic_menu_agenda, "查看审批", approvals)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "agent_connection"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AgentConnectionService::class.java))
        }
    }
}
