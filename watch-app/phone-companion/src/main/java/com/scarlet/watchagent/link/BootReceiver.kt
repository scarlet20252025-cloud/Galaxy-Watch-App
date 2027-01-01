package com.scarlet.watchagent.link

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

/** Starts the RFCOMM listener after reboot when Bluetooth permission is already granted. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (!btGranted) {
            Log.i(TAG, "boot: BLUETOOTH_CONNECT not granted; not starting service")
            return
        }
        Log.i(TAG, "boot: starting link service")
        LinkService.start(context)
    }

    companion object {
        private const val TAG = "WatchLinkBoot"
    }
}
