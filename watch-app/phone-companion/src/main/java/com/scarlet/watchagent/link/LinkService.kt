package com.scarlet.watchagent.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.util.Collections

/**
 * Low-priority foreground service that owns the RFCOMM server socket on
 * UUID_REQUEST. It only answers requests initiated by the watch (the watch
 * connects on demand): LOCQ / LOCS / SLEQ / PING. There is no weather logic.
 *
 * The service is started by MainActivity (when BLUETOOTH_CONNECT is granted)
 * and by BootReceiver after reboot; it is not bound to any activity.
 */
class LinkService : Service() {
    @Volatile private var running = false
    private var server: BluetoothServerSocket? = null
    private var acceptThread: Thread? = null
    private val sockets: MutableSet<BluetoothSocket> = Collections.synchronizedSet(HashSet())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        // Keep the remote DSH WebSocket alive while the hub service runs in the
        // background (approval notifications / session updates).
        DshClient.init(this)
        DshClient.startIfConfigured()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must happen within 5 s of startForegroundService(), even when the service is
        // restarted by the system with a null intent. If it fails (e.g. permission was
        // revoked), stop instead of leaving a background service without a notification.
        if (!startForegroundCompat()) {
            Log.w(TAG, "could not start foreground (permission revoked?); stopping service")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            runCatching { startServer() }
                .onFailure { Log.w(TAG, "start server failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
        return START_STICKY
    }

    private fun startForegroundCompat(): Boolean {
        return try {
            ensureChannel()
            val open = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_link)
                .setContentTitle("小腕中枢运行中")
                .setContentText("手表桥与 DSH 远程连接保持后台运行")
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build()
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            Log.d(TAG, "foreground started (id=$NOTIFICATION_ID)")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "手表连接与数据同步",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持蓝牙监听，让手表可按需获取手机定位与睡眠数据"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun startServer() {
        acceptThread = Thread({
            var loggedNoAdapter = false
            while (running) {
                try {
                    val adapter = LinkProtocol.adapter(this)
                    if (adapter == null || !adapter.isEnabled) {
                        if (!loggedNoAdapter) {
                            Log.w(TAG, "bluetooth unavailable/disabled; waiting")
                            loggedNoAdapter = true
                        }
                        try { Thread.sleep(3000L) } catch (_: InterruptedException) { break }
                        continue
                    }
                    loggedNoAdapter = false
                    if (server == null) {
                        server = adapter.listenUsingRfcommWithServiceRecord(
                            LinkProtocol.SERVICE_REQUEST,
                            LinkProtocol.UUID_REQUEST,
                        )
                        Log.d(TAG, "rfcomm listener ready")
                    }
                    // Blocking accept: a timed accept(60_000) stops delivering new
                    // connections after the first timeout on ColorOS (observed on
                    // PHP110), so the old PixelWeather phone used a blocking accept too.
                    val socket: BluetoothSocket? = try {
                        server?.accept()
                    } catch (e: IOException) {
                        if (!running) break
                        Log.w(TAG, "accept: ${e.message}")
                        // Drop the possibly broken listener and rebuild it on the next loop.
                        try { server?.close() } catch (_: IOException) {}
                        server = null
                        try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
                        continue
                    }
                    if (socket != null) {
                        Log.d(TAG, "accept returned socket")
                        sockets.add(socket)
                        handle(socket)
                    }
                } catch (t: Throwable) {
                    if (!running) break
                    Log.w(TAG, "server loop error: ${t.javaClass.simpleName}: ${t.message}")
                    try { server?.close() } catch (_: IOException) {}
                    server = null
                    try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
                }
            }
            try { server?.close() } catch (_: IOException) {}
            server = null
        }, "WatchLinkAccept").apply { isDaemon = true; start() }
    }

    private fun handle(socket: BluetoothSocket) {
        Thread({
            try {
                Log.d(TAG, "handle socket connected")
                val input = DataInputStream(socket.inputStream)
                val cmd = ByteArray(LinkProtocol.CMD_LENGTH)
                input.readFully(cmd)
                val name = String(cmd, Charsets.UTF_8)
                Log.i(TAG, "command=$name")
                when (name) {
                    LinkProtocol.CMD_LOCATION_ONCE -> {
                        val payload = runCatching { PhoneLocation.read(applicationContext) }
                            .onFailure { Log.w(TAG, "LOCQ read failed: ${it.javaClass.simpleName}: ${it.message}") }
                            .getOrElse { PhoneLocation.failureJson() }
                        LinkProtocol.writeFrame(socket.outputStream, payload)
                        Log.d(TAG, "LOCQ reply ${payload.toString().take(160)}")
                        sleepQuietly(250L)
                    }
                    LinkProtocol.CMD_LOCATION_STREAM -> streamLocation(socket)
                    LinkProtocol.CMD_SLEEP -> {
                        val payload = runCatching {
                            runBlocking(Dispatchers.IO) { SamsungSleep.syncNow(applicationContext) }
                        }.onFailure {
                            Log.w(TAG, "SLEQ read failed: ${it.javaClass.simpleName}: ${it.message}")
                        }.getOrElse { SamsungSleep.failureJson() }
                        LinkProtocol.writeFrame(socket.outputStream, payload)
                        Log.d(TAG, "SLEQ reply ${payload.toString().take(200)}")
                        sleepQuietly(250L)
                    }
                    LinkProtocol.CMD_PING -> {
                        LinkProtocol.writeFrame(socket.outputStream, JSONObject().put("type", "pong"))
                    }
                    else -> Log.w(TAG, "unknown command: $name")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "handle failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                sockets.remove(socket)
                try { socket.close() } catch (_: IOException) {}
            }
        }, "WatchLinkHandle").apply { isDaemon = true; start() }
    }

    /**
     * LOCS: pushes one location JSON frame per second on the same socket until the
     * watch disconnects or the service stops. Uses a real platform location stream
     * (gps/network/passive); when permission is missing every frame is ok:false.
     */
    private fun streamLocation(socket: BluetoothSocket) {
        val app = applicationContext
        val out = socket.outputStream
        val stream = PhoneLocation.Stream(app)
        var started = stream.start()
        Log.i(TAG, "LOCS stream start: permission=${PhoneLocation.hasPermission(app)} registered=$started")
        var frames = 0
        try {
            while (running && socket.isConnected) {
                if (!started && PhoneLocation.hasPermission(app)) {
                    started = stream.start()
                    if (started) Log.i(TAG, "LOCS stream listener (re)started")
                }
                val payload = runCatching { stream.snapshot() }
                    .onFailure { Log.w(TAG, "LOCS snapshot failed: ${it.javaClass.simpleName}: ${it.message}") }
                    .getOrElse { PhoneLocation.failureJson() }
                LinkProtocol.writeFrame(out, payload)
                frames++
                if (frames == 1 || frames % 30 == 0) {
                    Log.d(TAG, "LOCS frames=$frames last=${payload.toString().take(120)}")
                }
                try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
            }
        } catch (t: Throwable) {
            Log.i(TAG, "LOCS stream ended: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            stream.close()
            Log.i(TAG, "LOCS stream stopped frames=$frames")
        }
    }

    private fun sleepQuietly(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    override fun onDestroy() {
        running = false
        try { server?.close() } catch (_: IOException) {}
        acceptThread?.interrupt()
        synchronized(sockets) {
            for (s in sockets) {
                try { s.close() } catch (_: IOException) {}
            }
            sockets.clear()
        }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WatchLinkService"
        private const val CHANNEL_ID = "watchagent_link"
        private const val NOTIFICATION_ID = 7101

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, LinkService::class.java))
            }.onFailure { Log.w(TAG, "service start skipped: ${it.javaClass.simpleName}: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, LinkService::class.java)) }
        }
    }
}
