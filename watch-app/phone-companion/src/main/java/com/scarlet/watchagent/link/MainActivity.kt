package com.scarlet.watchagent.link

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.runBlocking

/**
 * Minimal authorization / start UI for the WatchAgent phone companion.
 * No Compose, no weather UI: it only requests the Bluetooth/location/notification
 * permissions and the Samsung Health sleep-read permission, and starts/stops
 * the foreground RFCOMM service.
 */
class MainActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var sleepStatus: TextView
    private var sleepCheckInFlight = false
    private var sleepRequestInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.intro)
            textSize = 14f
            setPadding(0, pad / 2, 0, pad / 2)
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.status_title)
            textSize = 16f
            setPadding(0, pad / 2, 0, pad / 6)
        })
        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, pad / 2)
        }
        root.addView(statusText)
        sleepStatus = TextView(this).apply {
            text = getString(R.string.sleep_status_unknown)
            textSize = 14f
            setPadding(0, 0, 0, pad / 2)
        }
        root.addView(sleepStatus)

        fun addButton(labelRes: Int, onClick: () -> Unit) {
            root.addView(Button(this).apply {
                text = getString(labelRes)
                setOnClickListener { onClick() }
            })
        }
        addButton(R.string.btn_request_permissions) { requestBasePermissions() }
        addButton(R.string.btn_request_sleep) { requestSleepPermission() }
        addButton(R.string.btn_start_service) {
            if (hasBtPermission()) {
                LinkService.start(this)
                Toast.makeText(this, "连接服务已启动", Toast.LENGTH_SHORT).show()
                updateStatus()
            } else {
                Toast.makeText(this, R.string.toast_bt_needed, Toast.LENGTH_SHORT).show()
                requestBasePermissions()
            }
        }
        addButton(R.string.btn_stop_service) {
            LinkService.stop(this)
            Toast.makeText(this, "连接服务已停止", Toast.LENGTH_SHORT).show()
            updateStatus()
        }
        addButton(R.string.btn_app_settings) { openAppSettings() }

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        // Start the listener when the activity opens and Bluetooth permission exists.
        if (hasBtPermission()) LinkService.start(this)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        refreshSleepPermissionStatus()
    }

    private fun hasBtPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasLocationPermission(): Boolean {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun hasBackgroundLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun requestBasePermissions() {
        val wanted = ArrayList<String>()
        if (!hasBtPermission()) wanted.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (!hasLocationPermission()) {
            wanted.add(Manifest.permission.ACCESS_FINE_LOCATION)
            wanted.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (!hasNotificationPermission()) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        if (wanted.isNotEmpty()) {
            requestPermissions(wanted.toTypedArray(), REQ_BASE)
        } else {
            updateStatus()
            if (hasBtPermission()) LinkService.start(this)
        }
    }

    private fun requestSleepPermission() {
        if (sleepRequestInFlight) return
        sleepRequestInFlight = true
        Thread({
            var grantedCount = 0
            var error: String? = null
            try {
                grantedCount = runBlocking { SamsungSleep.requestPermissions(this@MainActivity) }.size
            } catch (t: Throwable) {
                error = "${t.javaClass.simpleName}: ${t.message}"
                Log.w(TAG, "samsung permission request failed: $error")
            }
            val count = grantedCount
            val err = error
            runOnUiThread {
                sleepRequestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshSleepPermissionStatus()
                Toast.makeText(
                    this,
                    if (count > 0) getString(R.string.toast_sleep_granted)
                    else if (err != null) "三星健康授权失败：$err（请先在三星健康→关于里连点版本号开启「数据读取开发者模式」）"
                    else getString(R.string.toast_sleep_denied),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }, "watch-link-sleep-auth").start()
    }

    private fun refreshSleepPermissionStatus() {
        if (sleepCheckInFlight) return
        sleepCheckInFlight = true
        Thread({
            val granted = runCatching { runBlocking { SamsungSleep.hasPermission(applicationContext) } }
                .onFailure { Log.i(TAG, "sleep permission check failed: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrDefault(false)
            runOnUiThread {
                sleepCheckInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                sleepStatus.text = getString(
                    if (granted) R.string.sleep_status_granted else R.string.sleep_status_denied
                )
            }
        }, "watch-link-sleep-check").start()
    }

    private fun updateStatus() {
        val bt = if (hasBtPermission()) "已授予" else "未授予"
        val loc = when {
            hasBackgroundLocation() && hasLocationPermission() -> "始终允许"
            hasLocationPermission() -> "仅使用期间允许（后台可能收不到定位，建议到应用设置改为「始终允许」）"
            else -> "未授予"
        }
        val notif = if (hasNotificationPermission()) "已授予" else "未授予（Android 13+ 通知可能不显示）"
        statusText.text = "蓝牙：$bt\n定位：$loc\n通知：$notif"
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                )
            )
        }.onFailure { Log.w(TAG, "open app settings failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        updateStatus()
        if (requestCode == REQ_BASE && hasBtPermission()) {
            LinkService.start(this)
        }
    }

    companion object {
        private const val TAG = "WatchLinkUi"
        private const val REQ_BASE = 42
    }
}
