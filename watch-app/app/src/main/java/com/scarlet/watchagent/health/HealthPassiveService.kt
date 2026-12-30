package com.scarlet.watchagent.health

import android.util.Log
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType

/** Receives batched background steps / heart-rate data from Wear Health Services. */
class HealthPassiveService : PassiveListenerService() {
    override fun onNewDataPointsReceived(data: DataPointContainer) {
        val ctx = applicationContext
        try {
            val stepsDaily = runCatching { data.getData(DataType.STEPS_DAILY) }.getOrNull()
            if (!stepsDaily.isNullOrEmpty()) {
                val total = stepsDaily.maxOfOrNull { it.value } ?: 0L
                if (total > 0L) HealthManager.setPassiveDailyValue(ctx, "steps", total.toDouble())
            } else {
                val steps = runCatching { data.getData(DataType.STEPS) }.getOrNull()
                if (!steps.isNullOrEmpty()) {
                    val delta = steps.sumOf { it.value }
                    HealthManager.addPassiveSteps(ctx, delta.toInt())
                }
            }
            val distDaily = runCatching { data.getData(DataType.DISTANCE_DAILY) }.getOrNull()
            if (!distDaily.isNullOrEmpty()) {
                distDaily.maxOfOrNull { it.value }?.let { HealthManager.setPassiveDailyValue(ctx, "distance_m", it) }
            }
            val calDaily = runCatching { data.getData(DataType.CALORIES_DAILY) }.getOrNull()
            if (!calDaily.isNullOrEmpty()) {
                calDaily.maxOfOrNull { it.value }?.let { HealthManager.setPassiveDailyValue(ctx, "calories_kcal", it) }
            }
            val hrs = runCatching { data.getData(DataType.HEART_RATE_BPM) }.getOrNull()
            if (!hrs.isNullOrEmpty()) {
                val latest = hrs.lastOrNull { it.value >= 25.0 && it.value <= 240.0 }
                if (latest != null) HealthManager.updatePassiveHeartRate(ctx, latest.value.toInt())
            }
            if (HealthManager.monitorEnabled(ctx)) HealthAlertNotifier.evaluate(ctx)
        } catch (e: Exception) {
            Log.w("HealthPassive", "onNewDataPointsReceived failed: ${e.message}")
        }
    }

    override fun onPermissionLost() {
        Log.w("HealthPassive", "permission lost")
    }
}
