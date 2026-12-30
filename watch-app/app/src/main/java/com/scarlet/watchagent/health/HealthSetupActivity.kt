package com.scarlet.watchagent.health

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController

/**
 * Small permission wizard launched when the user enables health monitoring
 * or asks for health data without permission.  Requests the runtime sensor
 * permissions first, then the Health Connect read permissions, and finally
 * enables monitoring + performs a first refresh.
 */
class HealthSetupActivity : ComponentActivity() {
    private var launched = false
    private var healthLaunched = false

    private val healthLauncher = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        Log.i("HealthSetup", "health connect permissions granted=${granted.size}/${HealthManager.HEALTH_PERMISSIONS.size}")
        finishSetup()
    }

    private val runtimeLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        Log.i("HealthSetup", "runtime permissions=${result}")
        requestHealthConnect()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        requestHealth()
    }

    private fun requestHealth() {
        val missing = HealthManager.RUNTIME_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty() && !launched) {
            launched = true
            runtimeLauncher.launch(missing.toTypedArray())
        } else {
            requestHealthConnect()
        }
    }

    private fun requestHealthConnect() {
        if (!HealthManager.healthConnectAvailable(this)) {
            finishSetup()
            return
        }
        if (!healthLaunched) {
            healthLaunched = true
            try {
                healthLauncher.launch(HealthManager.HEALTH_PERMISSIONS)
            } catch (e: Exception) {
                Log.w("HealthSetup", "health permission request failed: ${e.message}")
                Toast.makeText(this, "无法打开健康权限页，仅使用传感器数据", Toast.LENGTH_SHORT).show()
                finishSetup()
            }
        }
    }

    private fun finishSetup() {
        val grantedCount = HealthManager.permissionStatus(this).let { p ->
            (if (p.optBoolean("body_sensors")) 1 else 0) +
                (if (p.optBoolean("activity_recognition")) 1 else 0) +
                (if (p.optBoolean("health_connect")) 1 else 0)
        }
        if (grantedCount > 0) {
            HealthManager.enableMonitor(applicationContext)
            Toast.makeText(this, "健康监测已开启，我会帮你留意身体状况的", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "还没有拿到健康权限，可以在手表设置中为 WatchAgent 开启", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        private const val REQ_RUNTIME = 7101
    }
}
