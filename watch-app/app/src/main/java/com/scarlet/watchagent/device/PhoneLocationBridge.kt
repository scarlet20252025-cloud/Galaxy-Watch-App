package com.scarlet.watchagent.device

import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Shares the phone's location with the watch through the PixelWeather
 * Bluetooth channel and exposes it as the Android location providers while
 * Amap Watch is in the foreground.
 *
 * Amap's search waits for a fix from the GPS/network providers. In China the
 * system network provider (GMS) is unavailable and indoors GPS has no signal,
 * so Amap sits forever on "正在加载" or shows a blank map at (0,0). This bridge
 * reads the phone's real location (via PixelWeather /location -> RFCOMM LOCQ)
 * and overrides both "gps" and "network" with test providers only while Amap
 * is visible; they are removed again when leaving Amap (~1s after HOME) or by
 * the 45s watchdog. Real providers are restored automatically afterwards.
 *
 * Requires one-time `appops set com.scarlet.watchagent android:mock_location allow`.
 * No Google location/play services are used.
 */
object PhoneLocationBridge {
    private const val TAG = "PhoneLocationBridge"
    private val LOCATION_URI: Uri = Uri.parse("content://com.scarlet.pixelweather.weather/location")
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "phone-location-bridge").apply { isDaemon = true }
    }
    @Volatile private var active = false
    @Volatile private var lastAmapAt = 0L
    @Volatile private var networkAdded = false
    @Volatile private var gpsAdded = false
    @Volatile private var lastInjectAt = 0L
    @Volatile private var lastLogAt = 0L
    private var appContext: Context? = null

    fun onLocationAppForeground(context: Context, pkg: String) {
        val app = context.applicationContext
        appContext = app
        lastAmapAt = System.currentTimeMillis()
        if (!active) {
            active = true
            Log.i(TAG, "location app foreground ($pkg): starting phone-location bridge")
            handler.post { poll(app) }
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
        if (!active) return
        if (System.currentTimeMillis() - lastAmapAt > 45_000L) {
            stop()
            return
        }
        // Schedule the next tick BEFORE the provider query: if the query IPC
        // ever blocks, the watchdog still fires and cleans up test providers.
        handler.postDelayed({ poll(app) }, 1000L)
        worker.execute {
            val loc = readLocation(app)
            if (active && loc != null) inject(app, loc)
        }
    }

    private fun readLocation(app: Context): JSONObject? {
        return runCatching {
            app.contentResolver.query(LOCATION_URI, arrayOf("payload"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val raw = c.getString(0)
                    if (!raw.isNullOrBlank()) JSONObject(raw) else null
                } else null
            }
        }.onFailure { Log.w(TAG, "read location provider failed: ${it.message}") }.getOrNull()
    }

    private fun inject(app: Context, json: JSONObject): Boolean {
        if (json.optBoolean("ok", true) == false) return false
        val lat = json.optDouble("lat", Double.NaN)
        val lon = json.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN() || lat < -90 || lat > 90 || lon < -180 || lon > 180) return false
        val acc = json.optDouble("accuracy", 50.0).let { if (it.isNaN() || it <= 0) 50.0 else it }
        val rawTime = json.optLong("time", System.currentTimeMillis())
        val time = if (rawTime in 1_000_000_000L..9_999_999_999L) rawTime * 1000L else rawTime
        val lm = app.getSystemService(LocationManager::class.java) ?: return false
        ensureProviders(lm)
        var ok = false
        if (networkAdded) ok = setProvider(lm, LocationManager.NETWORK_PROVIDER, lat, lon, acc, time) || ok
        if (gpsAdded) ok = setProvider(lm, LocationManager.GPS_PROVIDER, lat, lon, acc, time) || ok
        if (ok) markInjected(json, lat, lon, acc)
        return ok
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

    /** Stop polling and restore the real providers. */
    fun stop() {
        if (!active && !networkAdded && !gpsAdded) return
        active = false
        val app = appContext
        Log.i(TAG, "stopping phone-location bridge")
        // Never queue cleanup behind the single worker thread: a blocked
        // provider query there must not leave mock providers behind.
        Thread({
            if (app != null) {
                val lm = app.getSystemService(LocationManager::class.java)
                if (networkAdded) runCatching { lm?.removeTestProvider(LocationManager.NETWORK_PROVIDER) }
                if (gpsAdded) runCatching { lm?.removeTestProvider(LocationManager.GPS_PROVIDER) }
            }
            networkAdded = false
            gpsAdded = false
            lastInjectAt = 0L
            Log.i(TAG, "phone-location bridge stopped; gps/network providers restored")
        }, "phone-location-cleanup").start()
    }

    fun stopNow(context: Context) {
        appContext = context.applicationContext
        stop()
    }
}
