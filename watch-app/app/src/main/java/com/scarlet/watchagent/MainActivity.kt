package com.scarlet.watchagent

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.scarlet.watchagent.service.AgentConnectionService
import com.scarlet.watchagent.ui.AgentApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7001)
        }
        try {
            AgentConnectionService.start(applicationContext)
        } catch (_: Exception) {
            // If FGS start is temporarily rejected, the in-process runtime still works.
        }
        setContent { AgentApp() }
    }
}
