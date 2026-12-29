package com.scarlet.watchagent.weather

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject

/**
 * Reads the weather snapshot that the Pixel Weather watch app (package
 * `com.scarlet.pixelweather`) exposes through its read-only ContentProvider
 * (`content://com.scarlet.pixelweather.weather/current`) and maps it to the
 * compact object sent to the voice gateway under the `pixel_weather` key.
 *
 * Every failure (provider missing, weather not synced yet, malformed JSON) is
 * logged and reported as null so voice turns never block or crash because of it.
 */
object PixelWeather {
    private const val TAG = "PixelWeather"
    private const val AUTHORITY = "com.scarlet.pixelweather.weather"
    private const val COL_PAYLOAD = "payload"
    private val CURRENT: Uri = Uri.parse("content://$AUTHORITY/current")
    /** The phone syncs weather at most every few minutes; a short cache keeps the
     * provider off the main thread during rapid voice state updates. */
    private const val CACHE_TTL_MS = 30_000L

    @Volatile private var cached: JSONObject? = null
    @Volatile private var cachedAtMs = 0L

    /** Current compact weather context or null when unavailable. */
    fun read(context: Context): JSONObject? {
        val now = SystemClock.elapsedRealtime()
        val hit = cached
        if (hit != null && now - cachedAtMs <= CACHE_TTL_MS) return hit
        val fresh = readFromProvider(context.applicationContext) ?: return null
        cached = fresh
        cachedAtMs = now
        return fresh
    }

    private fun readFromProvider(app: Context): JSONObject? {
        return try {
            app.contentResolver.query(CURRENT, arrayOf(COL_PAYLOAD), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    Log.w(TAG, "pixel weather provider returned no row (not synced yet?)")
                    return null
                }
                val index = cursor.getColumnIndex(COL_PAYLOAD)
                if (index < 0) {
                    Log.w(TAG, "pixel weather provider is missing the '$COL_PAYLOAD' column")
                    return null
                }
                val raw = cursor.getString(index)
                if (raw.isNullOrBlank()) {
                    Log.w(TAG, "pixel weather provider returned an empty payload")
                    return null
                }
                parse(raw)
            } ?: run {
                Log.w(TAG, "pixel weather provider unavailable (no cursor; app missing or not synced)")
                null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "pixel weather query failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** Maps the full payload JSON to the agreed compact voice-context fields. */
    fun parse(raw: String): JSONObject? = try {
        val src = JSONObject(raw)
        val out = JSONObject()
            .put("loc", src.optString("loc", ""))
            .put("temp", src.optDouble("temp", 0.0))
            .put("cond", src.optString("cond", ""))
            .put("hi", src.optDouble("hi", 0.0))
            .put("lo", src.optDouble("lo", 0.0))
            .put("unit", src.optString("unit", "C"))
            .put("updatedAt", src.optLong("updatedAt", 0L))
        Log.i(
            TAG,
            "pixel_weather: loc=${out.optString("loc")} temp=${out.opt("temp")}${out.optString("unit")}" +
                " cond=${out.optString("cond")} hi=${out.opt("hi")} lo=${out.opt("lo")}" +
                " updatedAt=${out.optLong("updatedAt")}",
        )
        out
    } catch (t: Throwable) {
        Log.w(TAG, "pixel weather payload parse failed: ${t.javaClass.simpleName}: ${t.message}")
        null
    }
}
