package com.scarlet.watchagent.device

import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Shares the phone's location with the watch through the on-demand WatchAgent
 * Link phone companion and exposes it as the Android location providers while
 * Amap / Samsung Weather is in the foreground.
 *
 * Amap's search waits for a fix from the GPS/network providers. In China the
 * system network provider (GMS) is unavailable and indoors GPS has no signal,
 * so Amap sits forever on "正在加载" or shows a blank map at (0,0). This bridge
 * opens a short-lived RFCOMM location stream to the phone companion
 * (WatchPhoneLink.streamLocation -> LOCS, one JSON frame per second) only
 * while Amap or Samsung Weather is visible, and overrides both "gps" and
 * "network" with test providers. The stream is closed and the providers are
 * removed again when leaving those apps (~1s after HOME) or by the 45s watchdog.
 * Real providers are restored automatically afterwards.
 *
 * Requires one-time `appops set com.scarlet.watchagent android:mock_location allow`
 * and the runtime BLUETOOTH_CONNECT permission. No Google location/play services
 * and no PixelWeather ContentProvider are used.
 */
object PhoneLocationBridge {
    private const val TAG = "PhoneLocationBridge"
    private const val WATCHDOG_MS = 45_000L
    /** Minimum gap between RFCOMM stream (re)connect attempts. */
    private const val RECONNECT_MIN_INTERVAL_MS = 5_000L
    /** A connected stream that sends nothing for this long is treated as stalled. */
    private const val STALL_MS = 20_000L

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "phone-location-bridge").apply { isDaemon = true }
    }
    @Volatile private var active = false
    @Volatile private var polling = false
    @Volatile private var lastAmapAt = 0L
    @Volatile private var networkAdded = false
    @Volatile private var gpsAdded = false
    @Volatile private var lastInjectAt = 0L
    @Volatile private var lastLogAt = 0L
    @Volatile private var lastStreamStartAt = 0L
    @Volatile private var lastFrameAt = 0L
    private var appContext: Context? = null

    private val streamLock = Any()
    private var stream: WatchPhoneLink.LocationStream? = null
    /** Serializes test-provider mutation between the injection worker and stop() cleanup. */
    private val injectLock = Any()

    /** Latest location JSON received from the phone; coalesces frames if injection is slow. */
    private val pending = AtomicReference<JSONObject?>(null)
    private val injectScheduled = AtomicBoolean(false)

    private val pollRunnable = Runnable {
        val app = appContext ?: return@Runnable
        poll(app)
    }

    fun onLocationAppForeground(context: Context, pkg: String) {
        val app = context.applicationContext
        appContext = app
        lastAmapAt = System.currentTimeMillis()
        if (!active) {
            active = true
            Log.i(TAG, "location app foreground ($pkg): starting phone-location bridge")
        }
        ensureStream(app)
        if (!polling) {
            polling = true
            handler.post(pollRunnable)
        }
    }

    fun onAmapForeground(context: Context) {
        onLocationAppForeground(context, "com.autonavi.minimap.watch")
    }

    fun onOtherForeground(pkg: String) {
        // Only home/watch-face (SysUI) means the user left Amap. Keyboard
        // windows (honeyboard) and the notification shade must not tear the
        // location providers down while Amap is still active. Other app
        // switches are handled by the 45 s watchdog in poll().
        if (pkg != "com.samsung.android.wearable.sysui" && pkg != "com.android.systemui") return
        if (active) {
            lastAmapAt = minOf(lastAmapAt, System.currentTimeMillis() - 44_000L)
            Log.i(TAG, "home/sysui foreground ($pkg): stopping phone-location bridge soon")
        }
    }

    private fun poll(app: Context) {
        if (!active) {
            polling = false
            return
        }
        if (System.currentTimeMillis() - lastAmapAt > WATCHDOG_MS) {
            Log.i(TAG, "watchdog: no location app foreground for > ${WATCHDOG_MS}ms; stopping")
            stop()
            polling = false
            return
        }
        // Schedule the next tick BEFORE anything that might block: if injection
        // or a socket call ever wedges, the watchdog still fires and cleans up.
        handler.postDelayed(pollRunnable, 1000L)
        ensureStream(app)
    }

    /**
     * Opens the RFCOMM location stream when needed and reconnects it if the
     * previous stream died while a location app is still active. Frames are
     * injected on the worker thread; this method only touches Handler/lock state.
     */
    private fun ensureStream(app: Context) {
        if (!active) return
        val now = System.currentTimeMillis()
        val current: WatchPhoneLink.LocationStream? = synchronized(streamLock) { stream }

        if (current != null && current.isActive) {
            // Detect a half-open link (connected but silent for a long time).
            if (lastFrameAt > 0 && now - lastFrameAt > STALL_MS) {
                Log.w(TAG, "location stream silent for ${now - lastFrameAt}ms; reconnecting")
                synchronized(streamLock) { if (stream === current) stream = null }
                runCatching { current.close() }
                lastFrameAt = 0L
            } else {
                return
            }
        } else if (current != null) {
            // Dead stream: drop it before reconnecting.
            synchronized(streamLock) { if (stream === current) stream = null }
            runCatching { current.close() }
            Log.i(TAG, "previous location stream is no longer active; reconnecting")
        }

        if (now - lastStreamStartAt < RECONNECT_MIN_INTERVAL_MS) return
        lastStreamStartAt = now

        if (!WatchPhoneLink.hasConnectPermission(app)) {
            Log.w(TAG, "BLUETOOTH_CONNECT not granted; cannot open phone location stream")
            return
        }
        val created = WatchPhoneLink.streamLocation(app) { json ->
            if (!active) return@streamLocation
            lastFrameAt = System.currentTimeMillis()
            pending.set(json)
            scheduleInject(app)
        }
        if (created == null) {
            Log.w(TAG, "phone link unavailable (no paired phone / bluetooth off); will retry in ${RECONNECT_MIN_INTERVAL_MS}ms")
            return
        }
        lastFrameAt = System.currentTimeMillis()
        synchronized(streamLock) { stream = created }
        Log.i(TAG, "phone location stream requested via WatchPhoneLink (LOCS)")
    }

    /** Injects the newest pending frame on the single worker thread. */
    private fun scheduleInject(app: Context) {
        if (!injectScheduled.compareAndSet(false, true)) return
        worker.execute {
            try {
                val json = pending.getAndSet(null)
                if (json != null) inject(app, json, onlyWhenActive = true)
            } catch (t: Throwable) {
                Log.w(TAG, "inject failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                injectScheduled.set(false)
                if (pending.get() != null && active) scheduleInject(app)
            }
        }
    }

    /**
     * Injects one location into the gps/network test providers. With
     * [onlyWhenActive] the bridge must still be active once the lock is held, so
     * a stop() cleanup can never be followed by a late re-add from the worker.
     */
    private fun inject(app: Context, json: JSONObject, onlyWhenActive: Boolean = false): Boolean {
        if (json.optBoolean("ok", true) == false) return false
        val lat = json.optDouble("lat", Double.NaN)
        val lon = json.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN() || lat < -90 || lat > 90 || lon < -180 || lon > 180) return false
        val acc = json.optDouble("accuracy", 50.0).let { if (it.isNaN() || it <= 0) 50.0 else it }
        val rawTime = json.optLong("time", System.currentTimeMillis())
        val time = if (rawTime in 1_000_000_000L..9_999_999_999L) rawTime * 1000L else rawTime
        val lm = app.getSystemService(LocationManager::class.java) ?: return false
        synchronized(injectLock) {
            if (onlyWhenActive && !active) return false
            ensureProviders(lm)
            var ok = false
            if (networkAdded) ok = setProvider(lm, LocationManager.NETWORK_PROVIDER, lat, lon, acc, time) || ok
            if (gpsAdded) ok = setProvider(lm, LocationManager.GPS_PROVIDER, lat, lon, acc, time) || ok
            if (ok) markInjected(json, lat, lon, acc)
            return ok
        }
    }

    private fun ensureProviders(lm: LocationManager) {
        if (!networkAdded) networkAdded = addTest(lm, LocationManager.NETWORK_PROVIDER, satellite = false)
        if (!gpsAdded) gpsAdded = addTest(lm, LocationManager.GPS_PROVIDER, satellite = true)
    }

    private fun addTest(lm: LocationManager, name: String, satellite: Boolean): Boolean {
        return try {
            lm.addTestProvider(
                name,
                true,
                satellite,
                false,
                false,
                satellite,
                satellite,
                satellite,
                if (satellite) Criteria.POWER_HIGH else Criteria.POWER_LOW,
                if (satellite) Criteria.ACCURACY_FINE else Criteria.ACCURACY_COARSE,
            )
            Log.i(TAG, "$name test provider added")
            true
        } catch (e: Exception) {
            Log.w(TAG, "addTestProvider($name) failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun setProvider(lm: LocationManager, name: String, lat: Double, lon: Double, acc: Double, time: Long): Boolean {
        val loc = Location(name).apply {
            latitude = lat
            longitude = lon
            this.accuracy = acc.toFloat()
            this.time = time
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        return try {
            lm.setTestProviderEnabled(name, true)
            lm.setTestProviderLocation(name, loc)
            true
        } catch (e: IllegalArgumentException) {
            // Provider override was removed externally; re-add and retry once.
            Log.w(TAG, "$name no longer a test provider (${e.message}); re-adding")
            if (name == LocationManager.GPS_PROVIDER) gpsAdded = false else networkAdded = false
            val added = addTest(lm, name, satellite = name == LocationManager.GPS_PROVIDER)
            if (name == LocationManager.GPS_PROVIDER) gpsAdded = added else networkAdded = added
            if (!added) return false
            try {
                lm.setTestProviderEnabled(name, true)
                lm.setTestProviderLocation(name, loc)
                true
            } catch (e2: Exception) {
                Log.w(TAG, "$name retry setTestProviderLocation failed: ${e2.javaClass.simpleName}: ${e2.message}")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "$name setTestProviderLocation failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun markInjected(json: JSONObject, lat: Double, lon: Double, acc: Double) {
        lastInjectAt = System.currentTimeMillis()
        val now = System.currentTimeMillis()
        if (now - lastLogAt > 15_000L) {
            lastLogAt = now
            Log.i(TAG, "injected phone location as gps+network: lat=${"%.5f".format(lat)} lon=${"%.5f".format(lon)} acc=${acc.toInt()} source=${json.optString("source")}")
        }
    }

    /** Debug/testing hook: inject one location without waiting for Amap. */
    fun debugInject(context: Context, lat: Double, lon: Double) {
        val app = context.applicationContext
        appContext = app
        val json = JSONObject().put("lat", lat).put("lon", lon).put("accuracy", 30.0)
            .put("time", System.currentTimeMillis()).put("source", "debug")
        worker.execute { inject(app, json) }
    }

    /** Stop the location stream and restore the real providers. */
    fun stop() {
        val wasActive = active
        active = false
        polling = false
        handler.removeCallbacks(pollRunnable)
        pending.set(null)

        val current: WatchPhoneLink.LocationStream? = synchronized(streamLock) {
            val s = stream
            stream = null
            s
        }
        if (current != null) {
            Log.i(TAG, "closing phone location stream")
            runCatching { current.close() }
        }
        lastFrameAt = 0L
        // Let the next foreground event reconnect immediately.
        lastStreamStartAt = 0L

        if (!wasActive && !networkAdded && !gpsAdded) return
        val app = appContext
        Log.i(TAG, "stopping phone-location bridge")
        // Never queue cleanup behind the single worker thread: a blocked
        // injection there must not leave mock providers behind.
        Thread({
            synchronized(injectLock) {
                if (app != null) {
                    val lm = app.getSystemService(LocationManager::class.java)
                    if (networkAdded) runCatching { lm?.removeTestProvider(LocationManager.NETWORK_PROVIDER) }
                    if (gpsAdded) runCatching { lm?.removeTestProvider(LocationManager.GPS_PROVIDER) }
                }
                networkAdded = false
                gpsAdded = false
                lastInjectAt = 0L
            }
            Log.i(TAG, "phone-location bridge stopped; gps/network providers restored")
        }, "phone-location-cleanup").start()
    }

    fun stopNow(context: Context) {
        appContext = context.applicationContext
        stop()
    }
}
