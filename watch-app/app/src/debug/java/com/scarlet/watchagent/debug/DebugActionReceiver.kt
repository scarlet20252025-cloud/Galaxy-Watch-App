package com.scarlet.watchagent.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.scarlet.watchagent.device.DeviceController
import org.json.JSONObject

/**
 * Debug-only entry point for exercising DeviceController from adb without
 * recording audio, e.g.
 *   adb shell am broadcast -a com.scarlet.watchagent.DEBUG_ACTION \
 *     --es action brightness_set --es target 50
 * Lives in the debug source set only; never part of the release manifest.
 */
class DebugActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("action")?.trim().orEmpty()
        if (action.isEmpty()) return
        val payload = JSONObject().put("action", action)
        intent.getStringExtra("target")?.let { payload.put("target", it) }
        intent.getStringExtra("stream")?.let { payload.put("stream", it) }
        intent.getStringExtra("text")?.let { payload.put("text", it) }
        Log.i("DebugAction", "dispatch $payload")
        DeviceController.handle(context, payload)
    }
}
