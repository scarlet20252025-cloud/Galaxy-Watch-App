package com.scarlet.watchagent.link

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat

/**
 * 小腕中枢: one Android hub app for the watch bridge (location/sleep/health over
 * RFCOMM), Samsung Health reading, and remote DeepSeek Harness management.
 */
class MainActivity : ComponentActivity() {
    var resumeTick by mutableIntStateOf(0)
        private set

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        resumeTick++
        if (hasBtPermission() && result.isNotEmpty()) LinkService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The manifest AppTheme still inherits from the platform Light theme.
        // Switch to the platform dark theme before the window is created so the
        // starting window, default window background and bar icons are dark.
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)
        applyDarkSystemBars()
        DshClient.init(this)
        DshClient.startIfConfigured()
        setContent {
            HubTheme {
                HubApp(activity = this)
            }
        }
    }

    /**
     * Draws the Compose UI behind a transparent status / navigation bar and keeps
     * light icons on the slate background (no more pale system bars). Insets are
     * handled by the root Scaffold in HubApp.
     */
    private fun applyDarkSystemBars() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.setBackgroundDrawable(ColorDrawable(0xFF0B0F17.toInt()))
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
        if (hasBtPermission()) runCatching { LinkService.start(this) }
        DshClient.startIfConfigured()
    }

    fun hasBtPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun hasFineLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun requestBasePermissions() {
        val wanted = ArrayList<String>()
        if (!hasBtPermission()) wanted.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (!hasFineLocation()) {
            wanted.add(Manifest.permission.ACCESS_FINE_LOCATION)
            wanted.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (!hasNotificationPermission()) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        if (wanted.isEmpty()) {
            if (hasBtPermission()) LinkService.start(this)
        } else {
            permissionLauncher.launch(wanted.toTypedArray())
        }
    }

    fun openAppSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    fun openNotificationSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    fun openBatterySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            .onFailure { openAppSettings() }
    }

    fun isBridgeRunning(): Boolean = runCatching {
        val am = getSystemService(ActivityManager::class.java)
        am.getRunningServices(Int.MAX_VALUE).any { it.service.className == LinkService::class.java.name }
    }.getOrDefault(false)

    fun startBridge() {
        if (hasBtPermission()) {
            LinkService.start(this)
        } else requestBasePermissions()
    }

    fun stopBridge() {
        LinkService.stop(this)
    }
}
