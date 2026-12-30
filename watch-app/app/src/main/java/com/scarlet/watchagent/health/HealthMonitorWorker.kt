package com.scarlet.watchagent.health

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class HealthMonitorWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!HealthManager.monitorEnabled(ctx)) return Result.success()
        try {
            HealthManager.refreshBlocking(ctx)
            HealthAlertNotifier.evaluate(ctx)
        } catch (e: Exception) {
            Log.w("HealthWorker", "monitor check failed: ${e.message}")
        }
        return Result.success()
    }
}
