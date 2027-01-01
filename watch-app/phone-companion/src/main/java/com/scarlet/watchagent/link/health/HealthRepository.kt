package com.scarlet.watchagent.link.health

import android.app.Activity
import android.content.Context
import android.util.Log
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.HealthDataStore
import com.samsung.android.sdk.health.data.data.AggregateOperation
import com.samsung.android.sdk.health.data.data.HealthDataPoint
import com.samsung.android.sdk.health.data.data.entries.ExerciseSession
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.AggregateRequest
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import com.samsung.android.sdk.health.data.request.LocalTimeFilter
import com.samsung.android.sdk.health.data.request.Ordering
import com.scarlet.watchagent.link.SamsungSleep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Phone-side Samsung Health Data SDK v1.1.0 (libs/samsung-health-data-api.aar) reader for
 * multiple dimensions. Verified against the AAR (classes.jar) with javap; only API that
 * actually exists in the AAR is used.
 *
 * Data types actually used:
 *  - DataTypes.SLEEP            delegated to the existing [SamsungSleep.syncNow] (latest night
 *                               + 7-day stats, unchanged cache in "watch_link_sleep")
 *  - DataTypes.STEPS            aggregated with DataType.StepsType.TOTAL (today / last 24h)
 *  - DataTypes.HEART_RATE       latest HealthDataPoint: HEART_RATE (bpm), optional MIN/MAX_HEART_RATE
 *  - DataTypes.BLOOD_OXYGEN     latest HealthDataPoint: OXYGEN_SATURATION (percent), optional MIN/MAX
 *  - DataTypes.EXERCISE         last 7 days of HealthDataPoint.SESSIONS (duration/calories/distance)
 *  - DataTypes.BODY_COMPOSITION latest record: WEIGHT/HEIGHT/BODY_FAT/BODY_FAT_MASS/MUSCLE_MASS/
 *                               SKELETAL_MUSCLE/SKELETAL_MUSCLE_MASS/FAT_FREE/FAT_FREE_MASS/
 *                               TOTAL_BODY_WATER/BODY_MASS_INDEX/BASAL_METABOLIC_RATE
 *  - DataTypes.ACTIVITY_SUMMARY aggregated with TOTAL_ACTIVE_CALORIES_BURNED, TOTAL_CALORIES_BURNED
 *                               (kcal), TOTAL_DISTANCE (meters), TOTAL_ACTIVE_TIME (Duration)
 *  - DataTypes.SKIN_TEMPERATURE optional extra: latest SKIN_TEMPERATURE (Celsius)
 *
 * Types that do NOT exist in this AAR (reported in "missing", never faked):
 *  - no RESTING_HEART_RATE data type -> "resting_heart_rate" stays null + missing reason
 *  - no standalone DISTANCE / ACTIVE_CALORIES / ACTIVE_TIME data types -> covered by ACTIVITY_SUMMARY
 *  - no "SPO2" type name; blood oxygen is DataTypes.BLOOD_OXYGEN
 *
 * Types present in the AAR but deliberately not read here:
 *  - FLOORS_CLIMBED, BLOOD_PRESSURE, BLOOD_GLUCOSE, BODY_TEMPERATURE, NUTRITION, WATER_INTAKE,
 *    SLEEP_APNEA, IRREGULAR_HEART_RHYTHM_NOTIFICATION, ENERGY_SCORE, USER_PROFILE, EXERCISE_LOCATION
 *    and all *_GOAL types.
 *
 * Manifest: the Samsung Health Data SDK obtains consent through its own permission popup
 * (HealthDataStore.requestPermissions); the official migration guide says the app manifest must
 * NOT list health-data permission entries for this SDK. The legacy READ_SLEEP /
 * READ_HEALTH_DATA_IN_BACKGROUND lines already in the manifest are harmless; no new
 * android.permission.health.READ_* entry is required by this repository.
 *
 * Units in the produced JSON: steps = count, heart rate = bpm, SpO2 = percent (0-100),
 * skin temperature = Celsius, weight/mass = kg, height = cm, body water = liters,
 * calories = kcal, distance = meters, duration = minutes, time stamps = epoch milliseconds.
 * "activity" carries unit-suffixed keys plus short today aliases (active_calories,
 * total_calories, distance, active_minutes) and nested "today"/"last_24h" objects for the
 * phone Hub health screen. "body_composition" keeps unit-suffixed keys and also exposes the
 * Hub aliases "body_fat" (percent) and "skeletal_muscle_mass" (kg).
 *
 * Caching: the last result with at least one successfully read dimension is stored in
 * SharedPreferences "watch_link_health" (keys "payload" / "updated_at"). A failed sync returns
 * {"ok":false,...} but does not overwrite the last good cache. [cached] returns the last good
 * payload or null; [lastUpdated] returns 0 when nothing has been cached yet.
 */
object HealthRepository {
    private const val TAG = "WatchLinkHealth"
    private const val PREFS = "watch_link_health"
    private const val KEY_PAYLOAD = "payload"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val SOURCE = "phone_samsung_health"

    private val PERM_SLEEP: Permission = Permission.of(DataTypes.SLEEP, AccessType.READ)
    private val PERM_STEPS: Permission = Permission.of(DataTypes.STEPS, AccessType.READ)
    private val PERM_HEART_RATE: Permission = Permission.of(DataTypes.HEART_RATE, AccessType.READ)
    private val PERM_BLOOD_OXYGEN: Permission = Permission.of(DataTypes.BLOOD_OXYGEN, AccessType.READ)
    private val PERM_EXERCISE: Permission = Permission.of(DataTypes.EXERCISE, AccessType.READ)
    private val PERM_BODY_COMPOSITION: Permission = Permission.of(DataTypes.BODY_COMPOSITION, AccessType.READ)
    private val PERM_ACTIVITY_SUMMARY: Permission = Permission.of(DataTypes.ACTIVITY_SUMMARY, AccessType.READ)
    private val PERM_SKIN_TEMPERATURE: Permission = Permission.of(DataTypes.SKIN_TEMPERATURE, AccessType.READ)

    /** Permissions required for the dimensions the product explicitly asks for. */
    private val CORE_PERMISSIONS: Set<Permission> = setOf(
        PERM_SLEEP,
        PERM_STEPS,
        PERM_HEART_RATE,
        PERM_BLOOD_OXYGEN,
        PERM_EXERCISE,
        PERM_BODY_COMPOSITION,
        PERM_ACTIVITY_SUMMARY,
    )

    /** Every permission this repository can use (core + optional skin temperature). */
    private val PERMISSIONS: Set<Permission> = CORE_PERMISSIONS + PERM_SKIN_TEMPERATURE

    private val mutex = Mutex()

    private fun store(ctx: Context): HealthDataStore =
        HealthDataService.getStore(ctx.applicationContext)

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------

    /**
     * Returns the subset of this repository's data permissions (core + optional) that the user
     * has already granted. Returns an empty set when Samsung Health / the SDK is unavailable.
     */
    suspend fun grantedPermissions(ctx: Context): Set<Permission> = withContext(Dispatchers.IO) {
        try {
            store(ctx).getGrantedPermissions(PERMISSIONS)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.i(TAG, "granted query failed: ${t.javaClass.simpleName}: ${t.message}")
            emptySet()
        }
    }

    /**
     * True when every core read permission is granted. [PERM_SKIN_TEMPERATURE] is optional and
     * does not affect this result; [syncAll] can still read whichever dimensions are granted
     * even when this returns false.
     */
    suspend fun hasPermission(ctx: Context): Boolean =
        grantedPermissions(ctx).containsAll(CORE_PERMISSIONS)

    /**
     * Shows the Samsung Health data-permission popup for all implemented read types. Never
     * throws: returns whatever the SDK reports as granted, or an empty set on failure. If the
     * full request (including optional skin temperature) is rejected by the platform, retries
     * with the core permissions only.
     */
    suspend fun requestPermissions(activity: Activity): Set<Permission> = withContext(Dispatchers.IO) {
        try {
            store(activity).requestPermissions(PERMISSIONS, activity)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.w(TAG, "requestPermissions(all) failed: ${t.javaClass.simpleName}: ${t.message}")
            try {
                store(activity).requestPermissions(CORE_PERMISSIONS, activity)
            } catch (t2: Throwable) {
                if (t2 is CancellationException) throw t2
                Log.w(TAG, "requestPermissions(core) failed: ${t2.javaClass.simpleName}: ${t2.message}")
                emptySet()
            }
        }
    }

    /**
     * Reads every granted dimension, caches the result when at least one dimension succeeded
     * and returns it. Never throws for SDK/data/permission failures.
     *
     * Top-level keys: ok, updated_at, source, sleep, steps, heart_rate, resting_heart_rate,
     * spo2, exercise, weight, body_composition, activity, skin_temperature, missing.
     * "missing" is an array of "<field>:<reason>" strings where reason is one of
     * permission_not_granted, no_data, failed:<ExceptionClass>, not_supported_by_sdk or
     * failed_or_no_data (sleep). "ok" is true when at least one dimension was read.
     */
    suspend fun syncAll(ctx: Context): JSONObject = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = ctx.applicationContext
            val now = Instant.now()
            val nowMs = now.toEpochMilli()
            val zone = ZoneId.systemDefault()
            val nowLocal = LocalDateTime.now(zone)
            val missing = JSONArray()
            val result = JSONObject()
                .put("ok", false)
                .put("updated_at", nowMs)
                .put("source", SOURCE)
                .put("sleep", JSONObject.NULL)
                .put("steps", JSONObject.NULL)
                .put("heart_rate", JSONObject.NULL)
                .put("resting_heart_rate", JSONObject.NULL)
                .put("spo2", JSONObject.NULL)
                .put("exercise", JSONObject.NULL)
                .put("weight", JSONObject.NULL)
                .put("body_composition", JSONObject.NULL)
                .put("activity", JSONObject.NULL)
                .put("skin_temperature", JSONObject.NULL)
            missing.put("resting_heart_rate:not_supported_by_sdk")

            val store = try {
                HealthDataService.getStore(app)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "health store unavailable: ${t.javaClass.simpleName}: ${t.message}")
                missing.put("sdk:store_unavailable:${t.javaClass.simpleName}")
                result.put("missing", missing)
                return@withLock result
            }
            val granted = try {
                store.getGrantedPermissions(PERMISSIONS)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "granted query failed: ${t.javaClass.simpleName}: ${t.message}")
                missing.put("sdk:permission_query_failed:${t.javaClass.simpleName}")
                result.put("missing", missing)
                return@withLock result
            }

            var anyOk = false

            // SLEEP: reuse the existing reader (and its "watch_link_sleep" cache) as-is.
            if (granted.contains(PERM_SLEEP)) {
                val sleep = SamsungSleep.syncNow(app)
                result.put("sleep", sleep)
                if (sleep.optBoolean("ok", false)) anyOk = true else missing.put("sleep:failed_or_no_data")
            } else {
                missing.put("sleep:permission_not_granted")
            }

            if (loadInto("steps", PERM_STEPS, granted, missing, result) { readSteps(store, zone, nowLocal) }) {
                anyOk = true
            }
            if (loadInto("heart_rate", PERM_HEART_RATE, granted, missing, result) { readHeartRate(store, now) }) {
                anyOk = true
            }
            if (loadInto("spo2", PERM_BLOOD_OXYGEN, granted, missing, result) { readSpo2(store, now) }) {
                anyOk = true
            }
            if (loadInto("exercise", PERM_EXERCISE, granted, missing, result) { readExercise(store, now) }) {
                anyOk = true
            }
            if (loadInto("skin_temperature", PERM_SKIN_TEMPERATURE, granted, missing, result) {
                    readSkinTemperature(store, now)
                }
            ) {
                anyOk = true
            }

            // BODY_COMPOSITION feeds both "weight" and "body_composition".
            if (!granted.contains(PERM_BODY_COMPOSITION)) {
                missing.put("body_composition:permission_not_granted")
                missing.put("weight:permission_not_granted")
            } else {
                try {
                    val body = readBodyComposition(store, now)
                    if (body == null) {
                        missing.put("body_composition:no_data")
                        missing.put("weight:no_data")
                    } else {
                        body.weight?.let { result.put("weight", it); anyOk = true }
                        body.composition?.let { result.put("body_composition", it); anyOk = true }
                        if (body.weight == null) missing.put("weight:no_data")
                        if (body.composition == null) missing.put("body_composition:no_data")
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.w(TAG, "body_composition read failed: ${t.javaClass.simpleName}: ${t.message}")
                    missing.put("body_composition:failed:${t.javaClass.simpleName}")
                    missing.put("weight:failed:${t.javaClass.simpleName}")
                }
            }

            // ACTIVITY_SUMMARY: active calories / distance / active time (today and last 24h).
            if (!granted.contains(PERM_ACTIVITY_SUMMARY)) {
                missing.put("activity:permission_not_granted")
            } else {
                try {
                    val activity = readActivity(store, zone, nowLocal)
                    result.put("activity", activity)
                    if (hasAnyValue(activity)) anyOk = true else missing.put("activity:no_data")
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.w(TAG, "activity read failed: ${t.javaClass.simpleName}: ${t.message}")
                    missing.put("activity:failed:${t.javaClass.simpleName}")
                }
            }

            result.put("missing", missing)
            if (anyOk) {
                result.put("ok", true)
                prefs(app).edit()
                    .putString(KEY_PAYLOAD, result.toString())
                    .putLong(KEY_UPDATED_AT, nowMs)
                    .apply()
            }
            Log.i(TAG, "syncAll ok=$anyOk missing=${missing.length()}")
            result
        }
    }

    /** Last successfully cached payload (or null when nothing has been cached / unreadable). */
    fun cached(ctx: Context): JSONObject? {
        val raw = prefs(ctx).getString(KEY_PAYLOAD, null) ?: return null
        return try {
            JSONObject(raw)
        } catch (t: Throwable) {
            Log.w(TAG, "cached payload unreadable: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** Epoch milliseconds of the last successful cache write; 0 when never cached. */
    fun lastUpdated(ctx: Context): Long = prefs(ctx).getLong(KEY_UPDATED_AT, 0L)

    // ---------------------------------------------------------------------------------------
    // Readers
    // ---------------------------------------------------------------------------------------

    private suspend fun readSteps(
        store: HealthDataStore,
        zone: ZoneId,
        nowLocal: LocalDateTime,
    ): JSONObject {
        val todayStart = LocalDate.now(zone).atStartOfDay()
        val today = aggregateLong(
            store,
            DataType.StepsType.TOTAL,
            LocalTimeFilter.of(todayStart, nowLocal),
        ) ?: 0L
        val last24h = aggregateLong(
            store,
            DataType.StepsType.TOTAL,
            LocalTimeFilter.of(nowLocal.minusHours(24), nowLocal),
        ) ?: 0L
        return JSONObject()
            .put("today", today)
            .put("last_24h", last24h)
    }

    private suspend fun readHeartRate(store: HealthDataStore, now: Instant): JSONObject? {
        val request = DataTypes.HEART_RATE.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(now.minus(24, ChronoUnit.HOURS), now))
            .setOrdering(Ordering.DESC)
            .setPageSize(1)
            .build()
        val point = store.readData(request).dataList.firstOrNull() ?: return null
        val bpm = point.getValue(DataType.HeartRateType.HEART_RATE)?.takeIf { it.isFinite() } ?: return null
        val out = JSONObject()
            .put("bpm", bpm.toDouble())
            .put("timestamp_ms", pointTimeMs(point))
        point.getValue(DataType.HeartRateType.MIN_HEART_RATE)?.takeIf { it.isFinite() }
            ?.let { out.put("min_bpm", it.toDouble()) }
        point.getValue(DataType.HeartRateType.MAX_HEART_RATE)?.takeIf { it.isFinite() }
            ?.let { out.put("max_bpm", it.toDouble()) }
        return out
    }

    private suspend fun readSpo2(store: HealthDataStore, now: Instant): JSONObject? {
        val request = DataTypes.BLOOD_OXYGEN.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(now.minus(7, ChronoUnit.DAYS), now))
            .setOrdering(Ordering.DESC)
            .setPageSize(1)
            .build()
        val point = store.readData(request).dataList.firstOrNull() ?: return null
        val percent = point.getValue(DataType.BloodOxygenType.OXYGEN_SATURATION)
            ?.takeIf { it.isFinite() } ?: return null
        val out = JSONObject()
            .put("percent", percent.toDouble())
            .put("timestamp_ms", pointTimeMs(point))
        point.getValue(DataType.BloodOxygenType.MIN_OXYGEN_SATURATION)?.takeIf { it.isFinite() }
            ?.let { out.put("min_percent", it.toDouble()) }
        point.getValue(DataType.BloodOxygenType.MAX_OXYGEN_SATURATION)?.takeIf { it.isFinite() }
            ?.let { out.put("max_percent", it.toDouble()) }
        return out
    }

    private suspend fun readSkinTemperature(store: HealthDataStore, now: Instant): JSONObject? {
        val request = DataTypes.SKIN_TEMPERATURE.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(now.minus(7, ChronoUnit.DAYS), now))
            .setOrdering(Ordering.DESC)
            .setPageSize(1)
            .build()
        val point = store.readData(request).dataList.firstOrNull() ?: return null
        val celsius = point.getValue(DataType.SkinTemperatureType.SKIN_TEMPERATURE)
            ?.takeIf { it.isFinite() } ?: return null
        val out = JSONObject()
            .put("celsius", celsius.toDouble())
            .put("timestamp_ms", pointTimeMs(point))
        point.getValue(DataType.SkinTemperatureType.MIN_SKIN_TEMPERATURE)?.takeIf { it.isFinite() }
            ?.let { out.put("min_celsius", it.toDouble()) }
        point.getValue(DataType.SkinTemperatureType.MAX_SKIN_TEMPERATURE)?.takeIf { it.isFinite() }
            ?.let { out.put("max_celsius", it.toDouble()) }
        return out
    }

    private suspend fun readExercise(store: HealthDataStore, now: Instant): JSONObject {
        val request = DataTypes.EXERCISE.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(now.minus(7, ChronoUnit.DAYS), now))
            .setOrdering(Ordering.DESC)
            .setPageSize(200)
            .build()
        val points = store.readData(request).dataList
        val sessions = ArrayList<ExerciseSession>()
        for (point in points) {
            point.getValue(DataType.ExerciseType.SESSIONS)?.let { sessions.addAll(it) }
        }
        val sorted = sessions.sortedWith(
            compareByDescending<ExerciseSession> { it.startTime ?: Instant.EPOCH },
        )

        var totalMinutes = 0L
        var totalCalories = 0.0
        var totalDistance = 0.0
        for (session in sorted) {
            totalMinutes += session.duration?.toMinutes() ?: 0L
            totalCalories += session.calories.toDouble()
            session.distance?.takeIf { it.isFinite() }?.let { totalDistance += it.toDouble() }
        }

        val items = JSONArray()
        for (session in sorted.take(10)) {
            items.put(exerciseItem(session))
        }
        val out = JSONObject()
            .put("count", sorted.size)
            .put("total_duration_min", totalMinutes)
            .put("total_calories_kcal", totalCalories)
            .put("total_distance_m", totalDistance)
            .put("items", items)
        if (sorted.isEmpty()) out.put("last", JSONObject.NULL) else out.put("last", items.getJSONObject(0))
        return out
    }

    private fun exerciseItem(session: ExerciseSession): JSONObject {
        val item = JSONObject()
            .put("type", session.exerciseType?.name ?: "UNKNOWN")
            .put("start_ms", session.startTime?.toEpochMilli() ?: JSONObject.NULL)
            .put("end_ms", session.endTime?.toEpochMilli() ?: JSONObject.NULL)
            .put("duration_min", session.duration?.toMinutes() ?: 0L)
            .put("calories_kcal", session.calories.toDouble())
        session.customTitle?.takeIf { it.isNotBlank() }?.let { item.put("title", it) }
        session.distance?.takeIf { it.isFinite() }?.let { item.put("distance_m", it.toDouble()) }
        session.meanHeartRate?.takeIf { it.isFinite() }?.let { item.put("mean_heart_rate_bpm", it.toDouble()) }
        session.maxHeartRate?.takeIf { it.isFinite() }?.let { item.put("max_heart_rate_bpm", it.toDouble()) }
        return item
    }

    private data class BodyCompositionData(
        val weight: JSONObject?,
        val composition: JSONObject?,
    )

    private suspend fun readBodyComposition(
        store: HealthDataStore,
        now: Instant,
    ): BodyCompositionData? {
        val request = DataTypes.BODY_COMPOSITION.readDataRequestBuilder
            .setInstantTimeFilter(InstantTimeFilter.of(now.minus(365, ChronoUnit.DAYS), now))
            .setOrdering(Ordering.DESC)
            .setPageSize(1)
            .build()
        val point = store.readData(request).dataList.firstOrNull() ?: return null
        val timestampMs = pointTimeMs(point)

        val weightKg = point.getValue(DataType.BodyCompositionType.WEIGHT)?.takeIf { it.isFinite() }
        val comp = JSONObject()
        var anyComp = false
        fun putFloat(key: String, value: Float?) {
            val v = value?.takeIf { it.isFinite() } ?: return
            comp.put(key, v.toDouble())
            anyComp = true
        }
        putFloat("height_cm", point.getValue(DataType.BodyCompositionType.HEIGHT))
        val bodyFatPercent = point.getValue(DataType.BodyCompositionType.BODY_FAT)?.takeIf { it.isFinite() }
        putFloat("body_fat_percent", bodyFatPercent)
        bodyFatPercent?.let { comp.put("body_fat", it.toDouble()) }
        putFloat("skeletal_muscle_percent", point.getValue(DataType.BodyCompositionType.SKELETAL_MUSCLE))
        putFloat("muscle_mass_percent", point.getValue(DataType.BodyCompositionType.MUSCLE_MASS))
        val skeletalMuscleMassKg =
            point.getValue(DataType.BodyCompositionType.SKELETAL_MUSCLE_MASS)?.takeIf { it.isFinite() }
        putFloat("skeletal_muscle_mass_kg", skeletalMuscleMassKg)
        skeletalMuscleMassKg?.let { comp.put("skeletal_muscle_mass", it.toDouble()) }
        putFloat("body_fat_mass_kg", point.getValue(DataType.BodyCompositionType.BODY_FAT_MASS))
        putFloat("fat_free_percent", point.getValue(DataType.BodyCompositionType.FAT_FREE))
        putFloat("fat_free_mass_kg", point.getValue(DataType.BodyCompositionType.FAT_FREE_MASS))
        putFloat("total_body_water_l", point.getValue(DataType.BodyCompositionType.TOTAL_BODY_WATER))
        putFloat("bmi", point.getValue(DataType.BodyCompositionType.BODY_MASS_INDEX))
        point.getValue(DataType.BodyCompositionType.BASAL_METABOLIC_RATE)?.let {
            comp.put("bmr_kcal", it)
            anyComp = true
        }
        val composition = if (anyComp) comp.put("timestamp_ms", timestampMs) else null
        val weight = weightKg?.let {
            JSONObject()
                .put("kg", it.toDouble())
                .put("timestamp_ms", timestampMs)
        }
        if (weight == null && composition == null) return null
        return BodyCompositionData(weight, composition)
    }

    private suspend fun readActivity(
        store: HealthDataStore,
        zone: ZoneId,
        nowLocal: LocalDateTime,
    ): JSONObject {
        val todayFilter = LocalTimeFilter.of(LocalDate.now(zone).atStartOfDay(), nowLocal)
        val last24hFilter = LocalTimeFilter.of(nowLocal.minusHours(24), nowLocal)

        val activeCalToday = aggregateFloat(
            store, DataType.ActivitySummaryType.TOTAL_ACTIVE_CALORIES_BURNED, todayFilter,
        )
        val activeCal24h = aggregateFloat(
            store, DataType.ActivitySummaryType.TOTAL_ACTIVE_CALORIES_BURNED, last24hFilter,
        )
        val totalCalToday = aggregateFloat(
            store, DataType.ActivitySummaryType.TOTAL_CALORIES_BURNED, todayFilter,
        )
        val distanceToday = aggregateFloat(
            store, DataType.ActivitySummaryType.TOTAL_DISTANCE, todayFilter,
        )
        val distance24h = aggregateFloat(
            store, DataType.ActivitySummaryType.TOTAL_DISTANCE, last24hFilter,
        )
        val activeMinutesToday = aggregateDurationMinutes(
            store, DataType.ActivitySummaryType.TOTAL_ACTIVE_TIME, todayFilter,
        )

        val today = JSONObject()
        putDoubleOrNull(today, "active_calories", activeCalToday)
        putDoubleOrNull(today, "total_calories", totalCalToday)
        putDoubleOrNull(today, "distance", distanceToday)
        putLongOrNull(today, "active_minutes", activeMinutesToday)
        val last24h = JSONObject()
        putDoubleOrNull(last24h, "active_calories", activeCal24h)
        putDoubleOrNull(last24h, "distance", distance24h)

        val out = JSONObject()
        // Explicit, unit-suffixed values.
        putDoubleOrNull(out, "active_calories_kcal_today", activeCalToday)
        putDoubleOrNull(out, "active_calories_kcal_24h", activeCal24h)
        putDoubleOrNull(out, "calories_kcal_today", totalCalToday)
        putDoubleOrNull(out, "distance_m_today", distanceToday)
        putDoubleOrNull(out, "distance_m_24h", distance24h)
        putLongOrNull(out, "active_time_min_today", activeMinutesToday)
        // Short aliases (today's values) read by the phone Hub health screen.
        putDoubleOrNull(out, "active_calories", activeCalToday)
        putDoubleOrNull(out, "total_calories", totalCalToday)
        putDoubleOrNull(out, "distance", distanceToday)
        putLongOrNull(out, "active_minutes", activeMinutesToday)
        out.put("today", today)
        out.put("last_24h", last24h)
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Aggregation helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun aggregateLong(
        store: HealthDataStore,
        operation: AggregateOperation<Long, AggregateRequest.LocalTimeBuilder<Long>>,
        filter: LocalTimeFilter,
    ): Long? {
        val request = operation.requestBuilder.setLocalTimeFilter(filter).build()
        return store.aggregateData(request).dataList.firstOrNull()?.value
    }

    private suspend fun aggregateFloat(
        store: HealthDataStore,
        operation: AggregateOperation<Float, AggregateRequest.LocalTimeBuilder<Float>>,
        filter: LocalTimeFilter,
    ): Double? {
        val request = operation.requestBuilder.setLocalTimeFilter(filter).build()
        val value = store.aggregateData(request).dataList.firstOrNull()?.value
        return value?.takeIf { it.isFinite() }?.toDouble()
    }

    private suspend fun aggregateDurationMinutes(
        store: HealthDataStore,
        operation: AggregateOperation<Duration, AggregateRequest.LocalTimeBuilder<Duration>>,
        filter: LocalTimeFilter,
    ): Long? {
        val request = operation.requestBuilder.setLocalTimeFilter(filter).build()
        return store.aggregateData(request).dataList.firstOrNull()?.value?.toMinutes()
    }

    // ---------------------------------------------------------------------------------------
    // Small helpers
    // ---------------------------------------------------------------------------------------

    /**
     * Runs one dimension reader when its permission is granted and stores the result under
     * [key]. Handles permission / no-data / exception cases by appending a reason to [missing].
     */
    private suspend fun loadInto(
        key: String,
        permission: Permission,
        granted: Set<Permission>,
        missing: JSONArray,
        out: JSONObject,
        block: suspend () -> JSONObject?,
    ): Boolean {
        if (!granted.contains(permission)) {
            missing.put("$key:permission_not_granted")
            return false
        }
        return try {
            val data = block()
            if (data == null) {
                missing.put("$key:no_data")
                false
            } else {
                out.put(key, data)
                true
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.w(TAG, "$key read failed: ${t.javaClass.simpleName}: ${t.message}")
            missing.put("$key:failed:${t.javaClass.simpleName}")
            false
        }
    }

    private fun pointTimeMs(point: HealthDataPoint): Any =
        (point.endTime ?: point.startTime)?.toEpochMilli() ?: JSONObject.NULL

    private fun putDoubleOrNull(obj: JSONObject, key: String, value: Double?) {
        if (value != null && value.isFinite()) obj.put(key, value) else obj.put(key, JSONObject.NULL)
    }

    private fun putLongOrNull(obj: JSONObject, key: String, value: Long?) {
        if (value != null) obj.put(key, value) else obj.put(key, JSONObject.NULL)
    }

    private fun hasAnyValue(obj: JSONObject): Boolean {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val value = obj.opt(keys.next())
            if (value == null || value == JSONObject.NULL) continue
            if (value is JSONObject) {
                if (hasAnyValue(value)) return true
            } else {
                return true
            }
        }
        return false
    }
}
