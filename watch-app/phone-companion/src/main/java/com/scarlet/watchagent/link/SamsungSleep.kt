package com.scarlet.watchagent.link

import android.app.Activity
import android.content.Context
import android.util.Log
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.HealthDataStore
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import com.samsung.android.sdk.health.data.request.Ordering
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Phone-side Samsung Health sleep reader (Samsung Health Data SDK v1.1.0),
 * reused from the retired PixelWeather phone app.
 *
 * CN Samsung Health (7.1.4.004) hides the Health Connect sync entry and the
 * watch has no Health Connect service, so the Data SDK with Samsung Health's
 * "Data Read developer mode" enabled is the working local path.  We only read
 * SLEEP here (latest night + 7-day nightly average) and cache the payload for
 * the SLEQ command.  Missing SDK/permission never throws: callers get
 * {"type":"sleep","ok":false}.
 */
object SamsungSleep {
    private const val TAG = "WatchLinkSleep"
    private const val PREFS = "watch_link_sleep"
    private const val KEY_PAYLOAD = "payload"
    private const val KEY_UPDATED_AT = "updated_at"

    /** How long a previously read sleep payload stays usable for local status/debug. */
    const val CACHE_TTL_MS = 10 * 60 * 1000L

    private val PERMISSIONS: Set<Permission> = setOf(Permission.of(DataTypes.SLEEP, AccessType.READ))
    private val mutex = Mutex()

    private fun store(ctx: Context): HealthDataStore =
        HealthDataService.getStore(ctx.applicationContext)

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun failureJson(): JSONObject = JSONObject().apply {
        put("type", "sleep")
        put("ok", false)
    }

    suspend fun hasPermission(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching { store(ctx).getGrantedPermissions(PERMISSIONS).containsAll(PERMISSIONS) }
            .onFailure { Log.i(TAG, "permission check failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(false)
    }

    suspend fun requestPermissions(activity: Activity): Set<Permission> = withContext(Dispatchers.IO) {
        store(activity).requestPermissions(PERMISSIONS, activity)
    }

    /** Last successfully read payload (up to [maxAgeMs] old). Never touches the SDK. */
    fun cached(ctx: Context, maxAgeMs: Long = CACHE_TTL_MS): JSONObject? {
        val p = prefs(ctx)
        val raw = p.getString(KEY_PAYLOAD, null) ?: return null
        if (maxAgeMs in 0 until Long.MAX_VALUE) {
            val at = p.getLong(KEY_UPDATED_AT, 0L)
            if (System.currentTimeMillis() - at > maxAgeMs) return null
        }
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.optBoolean("ok", true) == false) return null
        return o
    }

    /**
     * Reads Samsung Health sleep (latest night + 7-day stats), caches the payload
     * and returns it. Returns {"type":"sleep","ok":false} (never throws) when the
     * SDK is unavailable or the sleep read permission was not granted.
     */
    suspend fun syncNow(ctx: Context): JSONObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = ctx.applicationContext
            try {
                val store = store(app)
                val granted = runCatching { store.getGrantedPermissions(PERMISSIONS) }.getOrElse {
                    Log.w(TAG, "granted query failed: ${it.javaClass.simpleName}: ${it.message}")
                    return@withLock failureJson()
                }
                if (!granted.containsAll(PERMISSIONS)) {
                    Log.i(TAG, "skip sleep read: Samsung Health sleep read permission not granted")
                    return@withLock failureJson()
                }
                val now = Instant.now()
                val builder = DataTypes.SLEEP.readDataRequestBuilder
                    .setInstantTimeFilter(InstantTimeFilter.of(now.minus(7, ChronoUnit.DAYS), now))
                    .setOrdering(Ordering.DESC)
                    .setPageSize(200)
                val points = store.readData(builder.build()).dataList
                val zone = ZoneId.systemDefault()
                val valid = points.filter { it.startTime != null && it.endTime != null }
                val latest = valid.filter { it.endTime!!.isAfter(now.minus(36, ChronoUnit.HOURS)) }
                    .maxByOrNull { it.endTime!! }
                val byDay = HashMap<java.time.LocalDate, Long>()
                for (p in valid) {
                    val st = p.startTime!!
                    val en = p.endTime!!
                    val mins = Duration.between(st, en).toMinutes()
                    if (mins < 40) continue
                    val day = en.atZone(zone).toLocalDate()
                    byDay[day] = (byDay[day] ?: 0L) + mins
                }
                val nights = byDay.values.filter { it >= 120 }
                val payload = JSONObject()
                    .put("type", "sleep")
                    .put("ok", true)
                    .put("source", "phone_samsung_health")
                    .put("updated_at", System.currentTimeMillis())
                if (latest != null) {
                    val lst = latest.startTime!!
                    val len = latest.endTime!!
                    payload.put("sleep_minutes", Duration.between(lst, len).toMinutes())
                        .put("sleep_start_ms", lst.toEpochMilli())
                        .put("sleep_end_ms", len.toEpochMilli())
                    val score = runCatching { latest.getValue(DataType.SleepType.SLEEP_SCORE) }.getOrNull()
                    if (score != null) payload.put("sleep_score", score)
                } else {
                    payload.put("sleep_minutes", JSONObject.NULL)
                        .put("sleep_start_ms", JSONObject.NULL)
                        .put("sleep_end_ms", JSONObject.NULL)
                }
                if (nights.isNotEmpty()) {
                    payload.put("sleep_7d_avg_minutes", nights.average())
                        .put("sleep_7d_nights", nights.size)
                }
                prefs(app).edit()
                    .putString(KEY_PAYLOAD, payload.toString())
                    .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
                    .apply()
                Log.i(TAG, "sleep read records=${points.size} latest=${latest != null} nights=${nights.size}")
                payload
            } catch (t: Throwable) {
                Log.w(TAG, "sleep read failed: ${t.javaClass.simpleName}: ${t.message}")
                failureJson()
            }
        }
    }
}
