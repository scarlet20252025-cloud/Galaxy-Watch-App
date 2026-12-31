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
 * Bluetooth channel and exposes it as the Android "network" location provider
 * (test provider) while Amap Watch is in the foreground.
 *
 * - Phone side: PixelWeather phone app answers RFCOMM "LOCQ" and pushes
 *   {"type":"location",lat,lon,accuracy,time,source:"phone"}.
 * - Watch PixelWeather: WearBtService stores it and serves it from
 *   content://com.scarlet.pixelweather.weather/location; querying it also asks
 *   the phone for a fresh fix (LOCQ).
 * - This bridge reads that provider and feeds LocationManager's "network" test
 *   provider, so Amap (which uses gps + network) has a location indoors even
 *   when Google network location is unavailable. Real GPS is left untouched.
 *
 * Requires one-time `appops set com.scarlet.watchagent android:mock_location allow`
 * (or WatchAgent selected as mock location app in developer options).
 * The test network provider is removed again ~45s after leaving Amap.
 */
object PhoneLocationBridge {
    private const val TAG = "PhoneLocationBridge"
    private const val AMAP_PKG = "com.autonavi.minimap.watch"
    private val LOCATION_URI: Uri = Uri.parse("content://com.scarlet.pixelweather.weather/location")
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "phone-location-bridge").apply { isDaemon = true }
    }
    @Volatile private var active = false
    @Volatile private var lastAmapAt = 0L
    @Volatile private var providerAdded = false
    @Volatile private var lastInjectAt = 0L
    @Volatile private var lastLogAt = 0L
    private var appContext: Context? = null

    fun onAmapForeground(context: Context) {
        val app = context.applicationContext
        appContext = app
        lastAmapAt = System.currentTimeMillis()
        if (!active) {
            active = true
            Log.i(TAG, "amap foreground: starting phone-location bridge")
            handler.post { poll(app) }
        }
    }

    fun onOtherForeground(pkg: String) {
        if (pkg == "com.android.systemui" || pkg == "android") return
        // Keep the bridge alive briefly so quick page switches inside Amap
        // don't tear down/rebuild the test provider constantly; poll() stops
        // it after 45 seconds without an Amap foreground event.
        if (active && System.currentTimeMillis() - lastAmapAt > 10 * 60_000L) stop()
    }

    private fun poll(app: Context) {
        if (!active) return
        if (System.currentTimeMillis() - lastAmapAt > 45_000L) {
            stop()
            return
        }
        worker.execute {
            val loc = readLocation(app)
            if (loc != null) inject(app, loc)
            handler.postDelayed({ poll(app) }, 3500L)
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
        if (!providerAdded && !ensureNetworkTestProvider(lm)) return false
        val loc = Location(LocationManager.NETWORK_PROVIDER).apply {
            latitude = lat
            longitude = lon
            this.accuracy = acc.toFloat()
            this.time = time
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        return try {
            lm.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
            lm.setTestProviderLocation(LocationManager.NETWORK_PROVIDER, loc)
            markInjected(json, lat, lon, acc)
            true
        } catch (e: IllegalArgumentException) {
            // Something external (e.g. another test harness / shell) removed our
            // test provider override. Re-add it and retry once.
            Log.w(TAG, "network provider no longer test provider (${e.message}); re-adding")
            providerAdded = false
            if (!ensureNetworkTestProvider(lm)) return false
            try {
                lm.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
                lm.setTestProviderLocation(LocationManager.NETWORK_PROVIDER, loc)
                markInjected(json, lat, lon, acc)
                true
            } catch (e2: Exception) {
                Log.w(TAG, "setTestProviderLocation retry failed: ${e2.javaClass.simpleName}: ${e2.message}")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "setTestProviderLocation failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun ensureNetworkTestProvider(lm: LocationManager): Boolean {
        return try {
            lm.addTestProvider(
                LocationManager.NETWORK_PROVIDER,
                true, false, false, false, false, false, false,
                Criteria.POWER_LOW, Criteria.ACCURACY_COARSE,
            )
            providerAdded = true
            Log.i(TAG, "test network provider added")
            true
        } catch (e: Exception) {
            Log.w(TAG, "addTestProvider(network) failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun markInjected(json: JSONObject, lat: Double, lon: Double, acc: Double) {
        lastInjectAt = System.currentTimeMillis()
        val now = System.currentTimeMillis()
        if (now - lastLogAt > 15_000L) {
            lastLogAt = now
            Log.i(TAG, "injected phone location as network: lat=${"%.5f".format(lat)} lon=${"%.5f".format(lon)} acc=${acc.toInt()} source=${json.optString("source")}")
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

    /** Stop polling and restore the real network provider. */
    fun stop() {
        if (!active && !providerAdded) return
        active = false
        val app = appContext
        Log.i(TAG, "stopping phone-location bridge")
        worker.execute {
            if (providerAdded && app != null) {
                runCatching {
                    app.getSystemService(LocationManager::class.java)?.removeTestProvider(LocationManager.NETWORK_PROVIDER)
                }.onFailure { Log.w(TAG, "removeTestProvider failed: ${it.message}") }
            }
            providerAdded = false
            lastInjectAt = 0L
            Log.i(TAG, "phone-location bridge stopped; network provider restored")
        }
    }

    fun stopNow(context: Context) {
        appContext = context.applicationContext
        stop()
    }
}
