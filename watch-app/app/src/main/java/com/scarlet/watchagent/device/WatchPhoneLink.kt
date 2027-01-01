package com.scarlet.watchagent.device

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-demand RFCOMM client for the minimal WatchAgent Link phone companion
 * (package com.scarlet.watchagent.link). The watch connects ONLY while it needs
 * data: a live location stream while Amap / Samsung Weather is in the foreground,
 * or a one-shot sleep read (10-minute cache). No listening service or foreground
 * service is kept on the watch for this.
 *
 * Wire protocol (same framing as the retired PixelWeather UUID_PUSH channel):
 *  - The watch connects to UUID_REQUEST (the phone listens there).
 *  - It writes one 4-byte ASCII command: LOCS / LOCQ / SLEQ / PING.
 *  - The phone replies on the SAME socket with 4-byte big-endian length + UTF-8 JSON.
 *    LOCS keeps pushing one location frame per second until the socket closes.
 *
 * The caller must hold BLUETOOTH_CONNECT at runtime (declared in AndroidManifest).
 * All socket I/O happens on background threads; callbacks are invoked on the
 * link's reader thread, so callers should offload slow work.
 */
object WatchPhoneLink {
    private const val TAG = "WatchPhoneLink"
    private val UUID_REQUEST: UUID = UUID.fromString("7a1e3d0f-6c2d-4e8b-ad2f-7b3c4e5f6a70")
    private const val CMD_LOCATION_STREAM = "LOCS"
    private const val CMD_LOCATION_ONCE = "LOCQ"
    private const val CMD_SLEEP = "SLEQ"
    private const val MAX_FRAME_BYTES = 1 shl 20
    private const val CONNECT_TIMEOUT_MS = 8_000L
    /** Minimum gap between background sleep fetch attempts triggered by snapshots. */
    private const val SLEEP_RETRY_DEBOUNCE_MS = 90_000L

    private const val PREFS = "watch_phone_link"
    private const val KEY_SLEEP_PAYLOAD = "sleep_payload"
    private const val KEY_SLEEP_AT = "sleep_at"
    const val SLEEP_CACHE_TTL_MS = 10 * 60 * 1000L

    /** A live location stream returned by [streamLocation]; close it to stop RFCOMM. */
    interface LocationStream : Closeable {
        val isActive: Boolean
    }

    private val sleepLock = Any()
    private val sleepFetchInFlight = AtomicBoolean(false)

    @Volatile
    private var lastSleepAttemptAt = 0L

    // ------------------------------------------------------------- permissions

    fun hasConnectPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Finds the paired phone: prefer BluetoothClass major class PHONE, then a
     * device name that looks like a phone (OnePlus/一加/OPPO/...), then fall back
     * to the first bonded device.
     */
    fun findPhone(ctx: Context): BluetoothDevice? {
        if (!hasConnectPermission(ctx)) {
            Log.w(TAG, "BLUETOOTH_CONNECT not granted; phone link unavailable")
            return null
        }
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) {
            Log.w(TAG, "no bluetooth adapter")
            return null
        }
        if (!adapter.isEnabled) {
            Log.d(TAG, "bluetooth is off")
            return null
        }
        val bonded: Set<BluetoothDevice> = try {
            adapter.bondedDevices
        } catch (t: Throwable) {
            Log.w(TAG, "bonded devices unavailable: ${t.javaClass.simpleName}: ${t.message}")
            emptySet()
        }
        if (bonded.isEmpty()) {
            Log.w(TAG, "no bonded devices (phone must be paired in Bluetooth settings)")
            return null
        }
        val byClass = bonded.firstOrNull { d ->
            try {
                d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE
            } catch (_: Throwable) {
                false
            }
        }
        val byName = bonded.firstOrNull { d -> looksLikePhone(runCatching { d.name }.getOrNull()) }
        val chosen = byClass ?: byName ?: bonded.firstOrNull()
        val chosenName = runCatching { chosen?.name }.getOrNull()
        Log.i(TAG, "phone peer: name=$chosenName byClass=${byClass != null} byName=${byName != null} fallback=${byClass == null && byName == null}")
        return chosen
    }

    private fun looksLikePhone(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase()
        return lower.contains("oneplus") || name.contains("一加") || lower.contains("oppo") ||
            lower.contains("realme") || lower.contains("vivo") || lower.contains("xiaomi") ||
            lower.contains("redmi") || lower.contains("huawei") || lower.contains("honor") ||
            lower.contains("phone") || name.contains("手机") || lower.contains("pixel") ||
            lower.contains("galaxy s") || lower.contains("sm-")
    }

    // ---------------------------------------------------------- location stream

    /**
     * Starts an on-demand location stream (LOCS). Returns immediately; the
     * connection is established on a background thread. [onLocation] is called
     * for every JSON frame received (once per second) on that reader thread.
     * Returns null when there is no permission / no paired phone / no adapter.
     * Reconnect logic (and its cadence) belongs to the caller.
     */
    fun streamLocation(ctx: Context, onLocation: (JSONObject) -> Unit): LocationStream? {
        val app = ctx.applicationContext
        val phone = findPhone(app) ?: return null
        val socket = try {
            phone.createRfcommSocketToServiceRecord(UUID_REQUEST)
        } catch (t: Throwable) {
            Log.w(TAG, "create socket failed: ${t.javaClass.simpleName}: ${t.message}")
            return null
        }
        val stream = StreamImpl(socket)
        Thread({ runLocationStream(socket, stream, onLocation) }, "watch-phone-loc").apply {
            isDaemon = true
            start()
        }
        return stream
    }

    private fun runLocationStream(socket: BluetoothSocket, stream: StreamImpl, onLocation: (JSONObject) -> Unit) {
        try {
            connectWithTimeout(socket)
            val out = socket.outputStream
            out.write(CMD_LOCATION_STREAM.toByteArray(Charsets.UTF_8))
            out.flush()
            Log.i(TAG, "location stream connected; LOCS sent")
            val input = DataInputStream(socket.inputStream)
            while (stream.isActive) {
                val frame = readFrame(input) ?: break
                if (!stream.isActive) break
                try {
                    onLocation(frame)
                } catch (t: Throwable) {
                    Log.w(TAG, "onLocation callback failed: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
            Log.i(TAG, "location stream ended")
        } catch (t: Throwable) {
            if (stream.isActive) Log.w(TAG, "location stream failed: ${t.javaClass.simpleName}: ${t.message}")
            else Log.d(TAG, "location stream closed: ${t.message}")
        } finally {
            stream.finish()
            try { socket.close() } catch (_: IOException) {}
        }
    }

    private class StreamImpl(private val socket: BluetoothSocket) : LocationStream {
        private val closed = AtomicBoolean(false)

        @Volatile
        private var active = true

        override val isActive: Boolean
            get() = active && !closed.get()

        fun finish() {
            active = false
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            active = false
            // Close off the caller's thread: BluetoothSocket.close() can block.
            Thread({
                try { socket.close() } catch (_: IOException) {}
            }, "watch-phone-close").apply {
                isDaemon = true
                start()
            }
        }
    }

    // -------------------------------------------------------------- one-shot IO

    /**
     * Blocking one-shot location (LOCQ). Call from a worker thread. Returns the
     * phone's location JSON (possibly {"type":"location","ok":false}), or null
     * when the phone is unreachable / not permitted.
     */
    fun fetchLocationOnce(ctx: Context): JSONObject? {
        val app = ctx.applicationContext
        val phone = findPhone(app) ?: return null
        var socket: BluetoothSocket? = null
        return try {
            socket = phone.createRfcommSocketToServiceRecord(UUID_REQUEST)
            connectWithTimeout(socket)
            val out = socket.outputStream
            out.write(CMD_LOCATION_ONCE.toByteArray(Charsets.UTF_8))
            out.flush()
            val frame = readFrame(DataInputStream(socket.inputStream))
            if (frame == null) Log.w(TAG, "LOCQ: no response") else {
                Log.i(TAG, "LOCQ: ${frame.toString().take(160)}")
            }
            frame
        } catch (t: Throwable) {
            Log.w(TAG, "LOCQ failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    /** Sleep payload cached from the last successful SLEQ (optionally limited by age). */
    fun cachedSleep(ctx: Context, maxAgeMs: Long = SLEEP_CACHE_TTL_MS): JSONObject? {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = p.getString(KEY_SLEEP_PAYLOAD, null) ?: return null
        if (maxAgeMs in 0 until Long.MAX_VALUE) {
            val at = p.getLong(KEY_SLEEP_AT, 0L)
            if (System.currentTimeMillis() - at > maxAgeMs) return null
        }
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.optBoolean("ok", true) == false) return null
        return o
    }

    /**
     * Blocking one-shot Samsung Health sleep read (SLEQ) with a 10-minute cache.
     * Call from a worker thread. Returns null when the phone is unreachable or
     * replies {"type":"sleep","ok":false}.
     */
    fun fetchSleep(ctx: Context): JSONObject? {
        val app = ctx.applicationContext
        cachedSleep(app)?.let { return it }
        synchronized(sleepLock) {
            cachedSleep(app)?.let { return it }
            lastSleepAttemptAt = System.currentTimeMillis()
            return fetchSleepRemote(app)
        }
    }

    /**
     * Fire-and-forget background sleep refresh used by HealthManager snapshots.
     * Debounced (90 s) and single-flight so UI snapshots cannot spam RFCOMM.
     */
    fun fetchSleepAsync(ctx: Context) {
        val app = ctx.applicationContext
        if (cachedSleep(app) != null) return
        val now = System.currentTimeMillis()
        if (now - lastSleepAttemptAt < SLEEP_RETRY_DEBOUNCE_MS) return
        if (!sleepFetchInFlight.compareAndSet(false, true)) return
        lastSleepAttemptAt = now
        Thread({
            try {
                fetchSleepRemote(app)
            } catch (t: Throwable) {
                Log.w(TAG, "async sleep fetch failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                sleepFetchInFlight.set(false)
            }
        }, "watch-phone-sleep").apply {
            isDaemon = true
            start()
        }
    }

    private fun fetchSleepRemote(app: Context): JSONObject? {
        val phone = findPhone(app) ?: return null
        var socket: BluetoothSocket? = null
        return try {
            socket = phone.createRfcommSocketToServiceRecord(UUID_REQUEST)
            connectWithTimeout(socket)
            val out = socket.outputStream
            out.write(CMD_SLEEP.toByteArray(Charsets.UTF_8))
            out.flush()
            val frame = readFrame(DataInputStream(socket.inputStream))
            when {
                frame == null -> {
                    Log.w(TAG, "SLEQ: no response")
                    null
                }
                frame.optBoolean("ok", true) == false || frame.optString("type") != "sleep" -> {
                    Log.i(TAG, "SLEQ: phone replied not-ok: ${frame.toString().take(160)}")
                    null
                }
                else -> {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_SLEEP_PAYLOAD, frame.toString())
                        .putLong(KEY_SLEEP_AT, System.currentTimeMillis())
                        .apply()
                    Log.i(TAG, "SLEQ: sleep updated minutes=${frame.opt("sleep_minutes")} nights=${frame.opt("sleep_7d_nights")}")
                    frame
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SLEQ failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            try { socket?.close() } catch (_: IOException) {}
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun readFrame(input: DataInputStream): JSONObject? {
        return try {
            val len = input.readInt()
            if (len <= 0 || len > MAX_FRAME_BYTES) {
                Log.w(TAG, "bad frame length $len")
                return null
            }
            val buf = ByteArray(len)
            input.readFully(buf)
            JSONObject(String(buf, Charsets.UTF_8))
        } catch (t: Throwable) {
            Log.d(TAG, "read frame ended: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    private fun connectWithTimeout(socket: BluetoothSocket) {
        val watchdog = Thread({
            try {
                Thread.sleep(CONNECT_TIMEOUT_MS)
                if (!socket.isConnected) {
                    Log.w(TAG, "connect timed out after ${CONNECT_TIMEOUT_MS}ms; closing socket")
                    runCatching { socket.close() }
                }
            } catch (_: InterruptedException) {
            }
        }, "watch-phone-conn-wd").apply {
            isDaemon = true
            start()
        }
        try {
            socket.connect()
        } finally {
            watchdog.interrupt()
        }
    }
}
