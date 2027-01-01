package com.scarlet.watchagent.health

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.MeasureCapabilities
import androidx.health.services.client.data.PassiveListenerConfig
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.scarlet.watchagent.device.WatchPhoneLink

/**
 * Health & device snapshot for the voice companion.
 *
 * Primary source: Health Connect (steps, heart rate, sleep, SpO2, calories,
 * distance, resting HR, HRV, respiratory rate) when the user grants the
 * Health Connect read permissions.  Fallback: direct watch sensors for heart
 * rate (BODY_SENSORS) and today's steps (step counter + daily baseline).
 * All reads are cached in SharedPreferences so voice context building never
 * blocks and the companion always has the latest known snapshot.
 */
object HealthManager {
    private const val TAG = "HealthManager"
    private const val PREFS = "health_state"
    private const val WORK_NAME = "watchagent_health_monitor"
    private const val REFRESH_MIN_INTERVAL_MS = 45_000L
    private const val STALE_MS = 15 * 60 * 1000L

    const val CHANNEL_ALERTS = "watchagent_health_alerts"

    @Volatile private var passiveStarted = false

    val HEALTH_PERMISSIONS: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
    )

    val RUNTIME_PERMISSIONS: Array<String> = arrayOf(
        Manifest.permission.BODY_SENSORS,
        Manifest.permission.ACTIVITY_RECOGNITION,
    )

    private val DEFAULT_RULES = linkedMapOf(
        "hr_high" to 120, "hr_low" to 45, "battery_low" to 20,
        "sedentary_minutes" to 90, "step_goal" to 8000,
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------- permissions
    fun hasRuntimeHealthPermissions(ctx: Context): Boolean {
        return RUNTIME_PERMISSIONS.all {
            ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    @Volatile private var hcProbe: Boolean? = null

    fun healthConnectAvailable(ctx: Context): Boolean {
        hcProbe?.let { return it }
        val ok = runCatching {
            if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) return@runCatching false
            // On Wear OS the SDK status can claim AVAILABLE while the platform
            // HealthConnectManager service is absent; actually touch the client.
            runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }
            true
        }.getOrElse {
            Log.i(TAG, "health connect unsupported on this device: ${it.javaClass.simpleName}: ${it.message}")
            false
        }
        hcProbe = ok
        return ok
    }

    fun healthConnectStatus(ctx: Context): String = runCatching {
        when (HealthConnectClient.getSdkStatus(ctx)) {
            HealthConnectClient.SDK_AVAILABLE -> "available"
            HealthConnectClient.SDK_UNAVAILABLE -> "unavailable"
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "provider_update_required"
            else -> "unknown(${HealthConnectClient.getSdkStatus(ctx)})"
        }
    }.getOrElse { "error:${it.javaClass.simpleName}:${it.message}" }

    fun grantedHealthConnectPermissions(ctx: Context): Set<String> {
        if (!healthConnectAvailable(ctx)) {
            Log.i(TAG, "health connect not available: status=${healthConnectStatus(ctx)}")
            return emptySet()
        }
        return runCatching {
            runBlocking {
                HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()
            }.intersect(HEALTH_PERMISSIONS)
        }.onFailure { Log.w(TAG, "health connect granted query failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(emptySet())
    }

    fun hasAnyHealthPermission(ctx: Context): Boolean {
        return hasRuntimeHealthPermissions(ctx) || grantedHealthConnectPermissions(ctx).isNotEmpty()
    }

    fun hasFullPermissions(ctx: Context): Boolean {
        return hasRuntimeHealthPermissions(ctx)
    }

    fun permissionStatus(ctx: Context): JSONObject {
        val hcSupported = healthConnectAvailable(ctx)
        val body = ContextCompat.checkSelfPermission(ctx, Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED
        val activity = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        return JSONObject()
            .put("health_connect", hcSupported && grantedHealthConnectPermissions(ctx).isNotEmpty())
            .put("health_connect_all", !hcSupported || grantedHealthConnectPermissions(ctx).containsAll(HEALTH_PERMISSIONS))
            .put("health_connect_supported", hcSupported)
            .put("body_sensors", body)
            .put("activity_recognition", activity)
            .put("core_all", body && activity)
    }

    /** Store a sleep duration the user told us in voice. Keeps a small 8-day history for trend averages. */
    fun logManualSleep(ctx: Context, minutes: Int, startMs: Long, endMs: Long): Boolean {
        if (minutes !in 30..1440) return false
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val hist = runCatching { JSONArray(p.getString("manual_sleep_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val next = JSONArray()
        for (i in 0 until hist.length()) {
            val o = hist.optJSONObject(i) ?: continue
            if (now - o.optLong("at", 0L) <= 8L * 24 * 3600_000L) next.put(o)
        }
        next.put(JSONObject().put("at", now).put("minutes", minutes).put("start", startMs).put("end", endMs))
        while (next.length() > 10) next.remove(0)
        p.edit()
            .putInt("manual_sleep_minutes", minutes)
            .putLong("manual_sleep_start", startMs)
            .putLong("manual_sleep_end", endMs)
            .putLong("manual_sleep_at", now)
            .putString("manual_sleep_history", next.toString())
            .apply()
        Log.i(TAG, "manual sleep logged minutes=$minutes start=$startMs end=$endMs")
        return true
    }

    // ----------------------------------------------------------------- rules
    fun rules(ctx: Context): JSONObject {
        val saved = runCatching { JSONObject(prefs(ctx).getString("rules", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val out = JSONObject()
        for ((k, v) in DEFAULT_RULES) out.put(k, if (saved.has(k)) saved.optInt(k, v) else v)
        return out
    }

    fun setRule(ctx: Context, rule: String, value: Int): Boolean {
        val defaults = DEFAULT_RULES[rule] ?: return false
        val normalized = when (rule) {
            "hr_high" -> value.coerceIn(60, 220)
            "hr_low" -> value.coerceIn(30, 100)
            "battery_low" -> value.coerceIn(5, 50)
            "sedentary_minutes" -> value.coerceIn(15, 480)
            "step_goal" -> value.coerceIn(500, 50000)
            else -> defaults
        }
        val r = rules(ctx).put(rule, normalized)
        prefs(ctx).edit().putString("rules", r.toString()).apply()
        Log.i(TAG, "rule $rule=$normalized")
        return true
    }

    // ---------------------------------------------------------------- monitor
    fun monitorEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("monitor_enabled", false)

    fun enableMonitor(ctx: Context) {
        prefs(ctx).edit().putBoolean("monitor_enabled", true).apply()
        scheduleWork(ctx)
        Thread({ startPassiveMonitoring(ctx) }, "health-passive").start()
        refreshAsync(ctx, force = true)
        Log.i(TAG, "monitor enabled")
    }

    fun disableMonitor(ctx: Context) {
        prefs(ctx).edit().putBoolean("monitor_enabled", false).apply()
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME) }
        runCatching {
            HealthServices.getClient(ctx).passiveMonitoringClient.clearPassiveListenerServiceAsync()
        }
        Log.i(TAG, "monitor disabled")
    }

    fun ensureMonitoring(ctx: Context) {
        if (monitorEnabled(ctx)) {
            scheduleWork(ctx)
            if (!passiveStarted) {
                Thread({ startPassiveMonitoring(ctx) }, "health-passive").start()
            }
            if (isStale(ctx, STALE_MS)) refreshAsync(ctx)
        }
    }

    /** Register the Health Services passive listener for background steps & HR. */
    fun startPassiveMonitoring(ctx: Context) {
        if (passiveStarted) return
        passiveStarted = true
        runCatching {
            val pc = HealthServices.getClient(ctx).passiveMonitoringClient
            val caps = pc.getCapabilitiesAsync().get(6, TimeUnit.SECONDS)
            val supported = caps.supportedDataTypesPassiveMonitoring
            val wanted = listOf(DataType.STEPS_DAILY, DataType.DISTANCE_DAILY, DataType.CALORIES_DAILY, DataType.HEART_RATE_BPM)
                .filter { it in supported }.toSet()
            Log.i(TAG, "passive caps supported=$supported wanted=$wanted")
            if (wanted.isEmpty()) return@runCatching
            val config = PassiveListenerConfig.builder().setDataTypes(wanted).build()
            pc.setPassiveListenerServiceAsync(HealthPassiveService::class.java, config).get(12, TimeUnit.SECONDS)
            Log.i(TAG, "passive listener registered")
        }.onFailure {
            passiveStarted = false
            Log.w(TAG, "passive listener registration failed: ${it.message}")
        }
    }

    @Synchronized
    fun updateCachedSnapshot(ctx: Context, mutate: (JSONObject) -> Unit) {
        val p = prefs(ctx)
        val raw = runCatching { JSONObject(p.getString("snapshot", "{}") ?: "{}") }.getOrDefault(JSONObject())
        mutate(raw)
        raw.put("available", raw.length() > 0)
        p.edit().putString("snapshot", raw.toString()).putLong("snapshot_updated_at", System.currentTimeMillis()).apply()
    }

    /** Accumulate Health Services passive step deltas into today's total. */
    fun addPassiveSteps(ctx: Context, deltaSteps: Int) {
        if (deltaSteps <= 0) return
        val today = LocalDate.now().toString()
        val p = prefs(ctx)
        val prevDate = p.getString("passive_steps_date", "")
        val prev = if (prevDate == today) p.getInt("passive_steps_acc", 0) else 0
        val total = prev + deltaSteps
        p.edit().putString("passive_steps_date", today).putInt("passive_steps_acc", total).apply()
        updateCachedSnapshot(ctx) { snap ->
            val existing = if (snap.opt("steps") != null && !snap.isNull("steps")) snap.optInt("steps", 0) else 0
            snap.put("steps", maxOf(existing, total))
            snap.put("source", "health_services")
        }
        Log.i(TAG, "passive steps +$deltaSteps today=$total")
    }

    /** Daily totals delivered by Health Services (STEPS_DAILY, DISTANCE_DAILY, CALORIES_DAILY). */
    fun setPassiveDailyValue(ctx: Context, key: String, value: Double) {
        if (key !in setOf("steps", "distance_m", "calories_kcal")) return
        if (value < 0) return
        updateCachedSnapshot(ctx) { snap ->
            snap.put(key, if (key == "steps") value.toInt() else value)
            snap.put("source", "health_services")
        }
        if (key == "steps") {
            val today = LocalDate.now().toString()
            prefs(ctx).edit().putString("passive_steps_date", today).putInt("passive_steps_acc", value.toInt()).apply()
        }
        Log.i(TAG, "passive daily $key=${value}")
    }

    fun isCharging(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(BatteryManager::class.java)?.isCharging == true
    }.getOrDefault(false)

    fun updatePassiveHeartRate(ctx: Context, bpm: Int) {
        if (bpm < 25 || bpm > 240) return
        if (isCharging(ctx)) {
            Log.i(TAG, "passive heart rate ignored while charging: bpm=$bpm")
            return
        }
        updateCachedSnapshot(ctx) { snap ->
            snap.put("heart_rate", bpm)
            snap.put("heart_rate_time", System.currentTimeMillis())
            snap.put("source", "health_services")
        }
        Log.i(TAG, "passive heart rate=$bpm")
    }

    fun scheduleWork(ctx: Context) {
        runCatching {
            val req = PeriodicWorkRequestBuilder<HealthMonitorWorker>(15, TimeUnit.MINUTES)
                .setInitialDelay(1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }.onFailure { Log.w(TAG, "scheduleWork failed: ${it.message}") }
    }

    fun scheduleImmediateCheck(ctx: Context) {
        if (!monitorEnabled(ctx)) return
        runCatching {
            val req = androidx.work.OneTimeWorkRequestBuilder<HealthMonitorWorker>()
                .setInitialDelay(2, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueue(req)
        }
    }

    private fun readPhoneSleep(ctx: Context): JSONObject? {
        // Phone sleep now comes from the minimal WatchAgent Link phone companion
        // (Samsung Health Data SDK over an on-demand RFCOMM request, SLEQ) instead
        // of the retired PixelWeather ContentProvider. snapshot() may run on the UI
        // thread, so never block here: return the 10-minute cache and refresh it in
        // the background when it is missing or stale (debounced inside WatchPhoneLink).
        return try {
            val fresh = WatchPhoneLink.cachedSleep(ctx)
            if (fresh != null) return fresh
            WatchPhoneLink.fetchSleepAsync(ctx)
            // Fall back to a stale cached payload; snapshot() still rejects sleep
            // whose sleep_end_ms is older than 36h.
            WatchPhoneLink.cachedSleep(ctx, maxAgeMs = Long.MAX_VALUE)
        } catch (t: Throwable) {
            Log.w(TAG, "read phone sleep failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    private fun isStale(ctx: Context, maxAgeMs: Long): Boolean {
        val updated = prefs(ctx).getLong("snapshot_updated_at", 0L)
        return System.currentTimeMillis() - updated > maxAgeMs
    }

    // --------------------------------------------------------------- snapshot
    fun snapshot(ctx: Context): JSONObject {
        val p = prefs(ctx)
        val raw = runCatching { JSONObject(p.getString("snapshot", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val out = JSONObject()
        val perm = permissionStatus(ctx)
        val hasAnyPermission = perm.optBoolean("health_connect") || perm.optBoolean("body_sensors") || perm.optBoolean("activity_recognition")
        val dataKeys = listOf("heart_rate", "resting_hr", "steps", "calories_kcal", "distance_m",
                "sleep_minutes", "sleep_start_ms", "sleep_end_ms", "sleep_7d_avg_minutes", "sleep_7d_nights", "sleep_score",
                "spo2", "hrv_ms", "respiratory_rate", "heart_rate_time")
        val now = System.currentTimeMillis()
        val manualMinutes = p.getInt("manual_sleep_minutes", -1)
        val manualAt = p.getLong("manual_sleep_at", 0L)
        val manualEnd = p.getLong("manual_sleep_end", manualAt)
        val useManual = manualMinutes > 0 && now - manualAt < 36L * 3600_000L
        // Phone sleep bridge: Samsung Health sleep read by the WatchAgent Link phone
        // companion and cached on the watch (WatchPhoneLink, SLEQ over RFCOMM).
        val phoneSleep = readPhoneSleep(ctx)
        val phoneMinutes = phoneSleep?.optInt("sleep_minutes", 0) ?: 0
        val phoneEnd = phoneSleep?.optLong("sleep_end_ms", 0L) ?: 0L
        val phoneFresh = phoneSleep != null && phoneMinutes in 30..1440 && phoneEnd > 0 &&
                now - phoneEnd < 36L * 3600_000L
        val usePhone = phoneFresh
        val charging = isCharging(ctx)
        val hrPresent = hasAnyPermission && raw.has("heart_rate") && !raw.isNull("heart_rate")
        val hrTime = if (raw.has("heart_rate_time") && !raw.isNull("heart_rate_time")) raw.optLong("heart_rate_time", 0L) else 0L
        // A heart-rate sample older than 10 minutes, or any sample while charging
        // (watch on the dock / off the wrist), must not be presented as current HR.
        val hrFresh = hrPresent && !charging && hrTime > 0L && now - hrTime <= 10L * 60_000L
        val wearing = hrFresh
        out.put("available", (raw.optBoolean("available", false) && hasAnyPermission) || useManual || usePhone)
        out.put("permission", perm)
        out.put("updated_at", p.getLong("snapshot_updated_at", 0L))
        out.put("source", raw.optString("source", ""))
        out.put("charging", charging)
        out.put("wearing", wearing)
        out.put("heart_rate_fresh", hrFresh)
        out.put("heart_rate_age_sec", if (hrTime > 0L) ((now - hrTime) / 1000L).coerceAtLeast(0L) else JSONObject.NULL)
        Log.i(TAG, "snapshot flags: charging=$charging wearing=$wearing hrFresh=$hrFresh hrAgeSec=${if (hrTime > 0L) (now - hrTime) / 1000L else -1L}")
        for (key in dataKeys) {
            val hideStaleHr = !hrFresh && (key == "heart_rate" || key == "heart_rate_time" || key == "resting_hr")
            val hideWhileCharging = charging && key == "spo2"
            if (!hideStaleHr && !hideWhileCharging && hasAnyPermission && raw.has(key) && !raw.isNull(key)) out.put(key, raw.get(key))
            else out.put(key, JSONObject.NULL)
        }
        // Manual sleep log (voice: "昨晚睡了6小时") is the reliable sleep source
        // on Wear OS where Samsung Health's sleep history is not exposed to third-party apps.
        if (usePhone && phoneSleep != null) {
            out.put("sleep_minutes", phoneMinutes)
            out.put("sleep_start_ms", phoneSleep.optLong("sleep_start_ms", phoneEnd - phoneMinutes * 60_000L))
            out.put("sleep_end_ms", phoneEnd)
            if (!phoneSleep.isNull("sleep_7d_avg_minutes")) out.put("sleep_7d_avg_minutes", phoneSleep.optDouble("sleep_7d_avg_minutes"))
            if (!phoneSleep.isNull("sleep_7d_nights")) out.put("sleep_7d_nights", phoneSleep.optInt("sleep_7d_nights"))
            if (!phoneSleep.isNull("sleep_score")) out.put("sleep_score", phoneSleep.optInt("sleep_score"))
        } else if (useManual) {
            out.put("sleep_minutes", manualMinutes)
            out.put("sleep_start_ms", p.getLong("manual_sleep_start", manualAt - manualMinutes * 60_000L))
            out.put("sleep_end_ms", manualEnd)
        }
        out.put("sleep_manual", useManual && !usePhone)
        out.put("sleep_phone", usePhone)
        val histRaw = runCatching { JSONArray(p.getString("manual_sleep_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val recent = ArrayList<Int>()
        for (i in 0 until histRaw.length()) {
            val o = histRaw.optJSONObject(i) ?: continue
            if (now - o.optLong("at", 0L) <= 8L * 24 * 3600_000L && o.optInt("minutes", 0) >= 120) recent.add(o.optInt("minutes"))
        }
        if (out.isNull("sleep_7d_avg_minutes") && recent.isNotEmpty()) {
            out.put("sleep_7d_avg_minutes", recent.average())
            out.put("sleep_7d_nights", recent.size)
        }
        val missing = JSONArray()
        for (key in dataKeys) {
            if (out.isNull(key) && key != "heart_rate_time" && key != "sleep_end_ms") missing.put(key)
        }
        out.put("missing", missing)
        out.put("step_goal", rules(ctx).optInt("step_goal", 8000))
        out.put("rules", rules(ctx))
        out.put("monitor_enabled", monitorEnabled(ctx))
        val last = runCatching { JSONObject(p.getString("last_alert", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val showLastAlert = last.length() > 0 && last.optLong("at", 0) > 0 &&
            (wearing || last.optString("type", "") == "battery_low")
        if (showLastAlert) out.put("last_alert", last) else out.put("last_alert", JSONObject.NULL)
        return out
    }

    // ---------------------------------------------------------------- refresh
    fun refreshAsync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        val lastAttempt = prefs(app).getLong("last_refresh_attempt", 0L)
        if (!force && now - lastAttempt < REFRESH_MIN_INTERVAL_MS) return
        prefs(app).edit().putLong("last_refresh_attempt", now).apply()
        Thread({
            runCatching { refreshBlocking(app) }
                .onFailure { Log.w(TAG, "refresh failed: ${it.message}") }
        }, "health-refresh").start()
    }

    @Synchronized
    fun refreshBlocking(ctx: Context): JSONObject {
        val out = JSONObject()
        // Kick a debounced background sleep refresh (SLEQ) so health workers, which
        // do not call snapshot(), also keep the phone sleep cache up to date.
        runCatching { WatchPhoneLink.fetchSleepAsync(ctx) }
            .onFailure { Log.w(TAG, "kick phone sleep fetch failed: ${it.message}") }
        var usedHc = false
        var usedSensors = false
        val granted = grantedHealthConnectPermissions(ctx)
        Log.i(TAG, "refresh start: health_connect_granted=${granted.size}/${HEALTH_PERMISSIONS.size} runtime=${hasRuntimeHealthPermissions(ctx)}")
        if (granted.isNotEmpty()) {
            val hc = runCatching { runBlocking { readHealthConnect(ctx, granted) } }.getOrElse {
                Log.w(TAG, "health connect read failed: ${it.message}")
                null
            }
            Log.i(TAG, "health connect read: granted=${granted.size} keys=${hc?.keys()?.asSequence()?.toList() ?: emptyList<String>()} data=$hc")
            if (hc != null && hc.length() > 0) {
                usedHc = true
                val it = hc.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    out.put(k, hc.get(k))
                }
            }
        }
        val needSensors = (out.opt("heart_rate") == null || out.isNull("heart_rate")) ||
            (out.opt("steps") == null || out.isNull("steps"))
        if (needSensors) {
            val sensors = runCatching { readSensors(ctx) }.getOrDefault(JSONObject())
            if (sensors.length() > 0) {
                if ((out.opt("heart_rate") == null || out.isNull("heart_rate")) && sensors.has("heart_rate")) {
                    out.put("heart_rate", sensors.get("heart_rate"))
                    out.put("heart_rate_time", System.currentTimeMillis())
                    usedSensors = true
                }
                if ((out.opt("steps") == null || out.isNull("steps")) && sensors.has("steps")) {
                    out.put("steps", sensors.get("steps"))
                    usedSensors = true
                }
            }
        }
        if (out.length() == 0) out.put("available", false) else out.put("available", true)
        out.put("source", when {
            usedHc && usedSensors -> "mixed"
            usedHc -> "health_connect"
            usedSensors -> "sensors"
            else -> ""
        })
        val now = System.currentTimeMillis()
        prefs(ctx).edit()
            .putString("snapshot", out.toString())
            .putLong("snapshot_updated_at", now)
            .apply()
        Log.i(TAG, "refresh snapshot: $out")
        return out
    }

    private suspend fun readHealthConnect(ctx: Context, granted: Set<String>): JSONObject {
        val out = JSONObject()
        val client = HealthConnectClient.getOrCreate(ctx)
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant()
        val y = now.minus(1, ChronoUnit.DAYS)
        fun hasPerm(perm: String) = granted.contains(perm)

        if (hasPerm(HealthPermission.getReadPermission(StepsRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = StepsRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, now)
                )).records
                out.put("steps", recs.sumOf { it.count }.toInt())
            }.onFailure { Log.w(TAG, "steps read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = HeartRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(y, now)
                )).records
                var best: HeartRateRecord.Sample? = null
                for (r in recs) for (s in r.samples) if (best == null || s.time.isAfter(best.time)) best = s
                if (best != null) {
                    out.put("heart_rate", best.beatsPerMinute.toInt())
                    out.put("heart_rate_time", best.time.toEpochMilli())
                }
            }.onFailure { Log.w(TAG, "heart rate read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(RestingHeartRateRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = RestingHeartRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(now.minus(7, ChronoUnit.DAYS), now)
                )).records
                val latest = recs.maxByOrNull { it.time }
                if (latest != null) out.put("resting_hr", latest.beatsPerMinute.toInt())
            }.onFailure { Log.w(TAG, "resting HR read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(SleepSessionRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(now.minus(7, ChronoUnit.DAYS), now)
                )).records
                // Latest session in the last 36h is "last night".
                val latest = recs.filter { it.endTime.isAfter(now.minus(36, ChronoUnit.HOURS)) }
                    .maxByOrNull { it.endTime }
                if (latest != null) {
                    val mins = java.time.Duration.between(latest.startTime, latest.endTime).toMinutes().toInt()
                    out.put("sleep_minutes", mins)
                    out.put("sleep_start_ms", latest.startTime.toEpochMilli())
                    out.put("sleep_end_ms", latest.endTime.toEpochMilli())
                }
                // 7-day nightly totals (group by local calendar date of waking) for trends.
                val byDay = HashMap<LocalDate, Long>()
                for (r in recs) {
                    val mins = java.time.Duration.between(r.startTime, r.endTime).toMinutes()
                    if (mins < 40) continue
                    val day = r.endTime.atZone(zone).toLocalDate()
                    byDay[day] = (byDay[day] ?: 0L) + mins
                }
                val nights = byDay.values.filter { it >= 120 }
                if (nights.isNotEmpty()) {
                    out.put("sleep_7d_nights", nights.size)
                    out.put("sleep_7d_avg_minutes", nights.average())
                }
            }.onFailure { Log.w(TAG, "sleep read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(OxygenSaturationRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = OxygenSaturationRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(y, now)
                )).records
                val latest = recs.maxByOrNull { it.time }
                if (latest != null) out.put("spo2", latest.percentage.value)
            }.onFailure { Log.w(TAG, "spo2 read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = ActiveCaloriesBurnedRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, now)
                )).records
                out.put("calories_kcal", recs.sumOf { it.energy.inKilocalories })
            }.onFailure { Log.w(TAG, "calories read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(DistanceRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = DistanceRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, now)
                )).records
                out.put("distance_m", recs.sumOf { it.distance.inMeters })
            }.onFailure { Log.w(TAG, "distance read: ${it.message}") }
        }
        if (hasPerm(HealthPermission.getReadPermission(RespiratoryRateRecord::class))) {
            runCatching {
                val recs = client.readRecords(ReadRecordsRequest(
                    recordType = RespiratoryRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(y, now)
                )).records
                val latest = recs.maxByOrNull { it.time }
                if (latest != null) out.put("respiratory_rate", latest.rate)
            }.onFailure { Log.w(TAG, "respiratory read: ${it.message}") }
        }
        return out
    }

    /** Direct sensors fallback for heart rate and daily steps. */
    private fun readSensors(ctx: Context): JSONObject {
        val out = JSONObject()
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return out
        val charging = isCharging(ctx)
        if (!charging) {
            runCatching { readHealthServicesHeartRate(ctx) }.getOrNull()?.let { out.put("heart_rate", it) }
            if (!out.has("heart_rate") && ContextCompat.checkSelfPermission(ctx, Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED) {
                val hrSensor = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE)
                if (hrSensor != null) {
                    readSensorOnce(sm, hrSensor, 5000L) { values ->
                        val v = values.firstOrNull() ?: return@readSensorOnce null
                        if (v >= 25f && v <= 240f) v.toInt() else null
                    }?.let { out.put("heart_rate", it) }
                }
            }
        } else {
            Log.i(TAG, "heart rate sensor read skipped while charging")
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            val stepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
            if (stepSensor != null) {
                val total = readSensorOnce(sm, stepSensor, 1800L) { values ->
                    values.firstOrNull()?.toLong()
                }
                if (total != null && total >= 0L) {
                    val p = prefs(ctx)
                    val today = LocalDate.now().toString()
                    val savedDate = p.getString("step_total_date", "")
                    val base = if (savedDate == today) p.getLong("step_total_base", -1L) else -1L
                    if (base < 0L || total < base) {
                        p.edit().putString("step_total_date", today).putLong("step_total_base", total).apply()
                        out.put("steps", 0)
                    } else {
                        out.put("steps", (total - base).coerceAtLeast(0L).toInt())
                    }
                }
            }
        }
        return out
    }

    /** Wear Health Services MeasureClient: asks the system health service for a spot HR reading. */
    private fun readHealthServicesHeartRate(ctx: Context): Int? {
        val client = HealthServices.getClient(ctx)
        val mc = client.measureClient
        val caps: MeasureCapabilities = runCatching { mc.getCapabilitiesAsync().get(3, TimeUnit.SECONDS) }.getOrNull() ?: return null
        if (DataType.HEART_RATE_BPM !in caps.supportedDataTypesMeasure) return null
        val latch = CountDownLatch(1)
        val result = arrayOfNulls<Int>(1)
        val executor = Executors.newSingleThreadExecutor()
        val cb = object : MeasureCallback {
            override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {}
            override fun onDataReceived(data: DataPointContainer) {
                val pts = runCatching { data.getData(DataType.HEART_RATE_BPM) }.getOrNull() ?: return
                val v = pts.lastOrNull()?.value ?: return
                if (v >= 25.0 && v <= 240.0) {
                    result[0] = v.toInt()
                    latch.countDown()
                }
            }
            override fun onRegistrationFailed(t: Throwable) {
                Log.w(TAG, "MeasureClient registration failed: ${t.message}")
                latch.countDown()
            }
        }
        return try {
            mc.registerMeasureCallback(DataType.HEART_RATE_BPM, executor, cb)
            latch.await(9, TimeUnit.SECONDS)
            result[0]
        } catch (e: Exception) {
            Log.w(TAG, "MeasureClient HR failed: ${e.message}")
            null
        } finally {
            runCatching { mc.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, cb).get(1, TimeUnit.SECONDS) }
            executor.shutdownNow()
        }
    }

    private fun <T> readSensorOnce(sm: SensorManager, sensor: Sensor, timeoutMs: Long, map: (FloatArray) -> T?): T? {
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<Any>(1)
        val thread = HandlerThread("health-sensor")
        thread.start()
        val handler = Handler(thread.looper)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val v = event?.values ?: return
                val mapped = runCatching { map(v.copyOf()) }.getOrNull()
                if (mapped != null) {
                    holder[0] = mapped
                    latch.countDown()
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        return try {
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            @Suppress("UNCHECKED_CAST") (holder[0] as? T)
        } catch (e: Exception) {
            Log.w(TAG, "sensor ${sensor.name} read failed: ${e.message}")
            null
        } finally {
            runCatching { sm.unregisterListener(listener) }
            thread.quitSafely()
        }
    }

    // ------------------------------------------------------------ device info
    fun deviceInfo(ctx: Context): JSONObject {
        val out = JSONObject()
        runCatching {
            out.put("model", Build.MODEL)
            out.put("android", Build.VERSION.RELEASE)
            out.put("sdk_int", Build.VERSION.SDK_INT)
        }
        runCatching {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val battery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            out.put("battery", battery)
            out.put("charging", bm?.isCharging == true)
            val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val temp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            if (temp != Int.MIN_VALUE) out.put("battery_temp_c", temp / 10.0)
        }
        runCatching {
            val stat = StatFs(ctx.filesDir.path)
            val gb = 1024.0 * 1024.0 * 1024.0
            out.put("storage_free_gb", Math.round((stat.availableBytes / gb) * 10) / 10.0)
            out.put("storage_total_gb", Math.round((stat.totalBytes / gb) * 10) / 10.0)
        }
        runCatching { out.put("uptime_hours", Math.round((SystemClock.elapsedRealtime() / 3600000.0) * 10) / 10.0) }
        runCatching {
            val pm = ctx.getSystemService(PowerManager::class.java)
            out.put("screen_on", pm?.isInteractive == true)
        }
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val alarm = am?.nextAlarmClock
            if (alarm != null) {
                val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                out.put("next_alarm", fmt.format(Date(alarm.triggerTime)))
            } else out.put("next_alarm", JSONObject.NULL)
        }
        return out
    }
}
