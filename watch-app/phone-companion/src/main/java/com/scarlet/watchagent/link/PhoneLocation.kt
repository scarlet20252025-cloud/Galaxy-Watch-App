package com.scarlet.watchagent.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads the phone's own location through the platform LocationManager (no
 * Google Play Services / FusedLocationProvider). Used to answer LOCQ and to
 * feed the LOCS live stream.
 *
 * The platform providers are gps / network / passive. Callers must not call
 * [read] on the main thread: it may block for a few seconds while requesting
 * a single fresh fix when the last-known location is stale.
 */
object PhoneLocation {
    private const val TAG = "WatchLinkLocation"
    /** Last-known fixes up to this age are used directly without requesting an update. */
    private const val FRESH_MS = 2 * 60 * 1000L
    /** Upper bound for one-shot update requests when no fresh last-known fix exists. */
    private const val UPDATE_TIMEOUT_MS = 4_000L

    data class Fix(val lat: Double, val lon: Double, val accuracy: Float, val time: Long) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", "location")
            put("lat", lat)
            put("lon", lon)
            put("accuracy", accuracy.toDouble())
            put("time", time)
            put("source", "phone")
        }
    }

    fun hasFinePermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasPermission(context: Context): Boolean {
        val fine = hasFinePermission(context)
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun failureJson(): JSONObject = JSONObject().apply {
        put("type", "location")
        put("ok", false)
    }

    /**
     * Blocking one-shot helper for LOCQ. Returns a JSON payload:
     * {"type":"location","lat":..,"lon":..,"accuracy":..,"time":..,"source":"phone"}
     * or {"type":"location","ok":false} when no fix is available.
     */
    fun read(context: Context): JSONObject {
        val fix = bestFix(context.applicationContext)
        return fix?.toJson() ?: failureJson()
    }

    private fun bestFix(context: Context): Fix? {
        if (!hasPermission(context)) {
            Log.w(TAG, "no location permission")
            return null
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val fine = hasFinePermission(context)

        val providers = buildList {
            if (fine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        val now = System.currentTimeMillis()
        val known = providers.mapNotNull { p -> lastKnown(lm, p) }
        val fresh = known.filter { now - it.time in 0..FRESH_MS }
        // Newest fresh fix wins; ties broken by better accuracy.
        fresh.maxWithOrNull(compareBy<Location> { it.time }.thenByDescending { it.accuracy })?.let {
            Log.d(TAG, "using fresh lastKnown (${it.provider}) age=${now - it.time}ms acc=${it.accuracy}")
            return Fix(it.latitude, it.longitude, it.accuracy, it.time)
        }

        // Nothing fresh: ask for one single update, prefer network (fast) then GPS when permitted.
        val requested = requestSingleFix(lm, fine)
        if (requested != null) {
            Log.d(TAG, "single update (${requested.provider}) acc=${requested.accuracy}")
            return Fix(requested.latitude, requested.longitude, requested.accuracy, requested.time)
        }

        // Fall back to the newest stale last-known fix rather than failing outright;
        // the timestamp lets the watch decide whether it is still usable.
        val stale = known.maxByOrNull { it.time } ?: return null
        Log.d(TAG, "using stale lastKnown (${stale.provider}) age=${now - stale.time}ms")
        return Fix(stale.latitude, stale.longitude, stale.accuracy, stale.time)
    }

    private fun lastKnown(lm: LocationManager, provider: String): Location? = try {
        lm.getLastKnownLocation(provider)
    } catch (t: Throwable) {
        Log.w(TAG, "lastKnown $provider failed: ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private fun requestSingleFix(lm: LocationManager, fine: Boolean): Location? {
        val candidates = buildList {
            if (fine && enabled(lm, LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (enabled(lm, LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        if (candidates.isEmpty()) return null

        val first = AtomicReference<Location?>()
        val latch = CountDownLatch(1)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (first.compareAndSet(null, location)) latch.countDown()
            }

            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        val looper = Looper.getMainLooper()
        var requested = 0
        for (provider in candidates) {
            try {
                lm.requestLocationUpdates(provider, 0L, 0f, listener, looper)
                requested++
            } catch (t: Throwable) {
                Log.w(TAG, "request $provider failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        if (requested == 0) return null
        return try {
            if (latch.await(UPDATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) first.get() else null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            try {
                lm.removeUpdates(listener)
            } catch (t: Throwable) {
                Log.w(TAG, "removeUpdates failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun enabled(lm: LocationManager, provider: String): Boolean = try {
        lm.isProviderEnabled(provider)
    } catch (t: Throwable) {
        Log.w(TAG, "provider $provider check failed: ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    /**
     * Live location source for the LOCS command. Registers platform listeners on
     * gps/network/passive (min interval [intervalMs]) and exposes the best current
     * fix for each 1-second push. Must be closed when the socket ends.
     */
    class Stream(context: Context, private val intervalMs: Long = 1000L) : Closeable {
        private val app: Context = context.applicationContext
        private val lm: LocationManager? = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        @Volatile private var latest: Fix? = null
        @Volatile private var registered = false
        @Volatile private var closed = false

        private val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val t = if (location.time > 0) location.time else System.currentTimeMillis()
                latest = Fix(location.latitude, location.longitude, location.accuracy, t)
            }

            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }

        @Synchronized
        fun start(): Boolean {
            if (closed) return false
            val lm = lm ?: return false
            if (!hasPermission(app)) {
                Log.w(TAG, "LOCS: no location permission")
                return false
            }
            val fine = hasFinePermission(app)
            val providers = buildList {
                if (fine) add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
            var ok = false
            for (provider in providers) {
                try {
                    lm.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
                    ok = true
                } catch (t: Throwable) {
                    Log.w(TAG, "LOCS: request $provider failed: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
            registered = ok
            return ok
        }

        /** Non-blocking best current fix; {"type":"location","ok":false} when nothing is available. */
        fun snapshot(): JSONObject {
            val l = latest
            val k = lastKnownBest(app, lm)
            val best = when {
                l == null -> k
                k == null -> l
                k.time > l.time -> k
                else -> l
            }
            return best?.toJson() ?: failureJson()
        }

        @Synchronized
        override fun close() {
            closed = true
            registered = false
            try {
                lm?.removeUpdates(listener)
            } catch (t: Throwable) {
                Log.w(TAG, "LOCS: removeUpdates failed: ${t.javaClass.simpleName}: ${t.message}")
            }
            latest = null
        }
    }

    private fun lastKnownBest(context: Context, lm: LocationManager?): Fix? {
        if (lm == null || !hasPermission(context)) return null
        val fine = hasFinePermission(context)
        val providers = buildList {
            if (fine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        val best = providers.mapNotNull { p -> lastKnown(lm, p) }.maxByOrNull { it.time } ?: return null
        val t = if (best.time > 0) best.time else System.currentTimeMillis()
        return Fix(best.latitude, best.longitude, best.accuracy, t)
    }
}
