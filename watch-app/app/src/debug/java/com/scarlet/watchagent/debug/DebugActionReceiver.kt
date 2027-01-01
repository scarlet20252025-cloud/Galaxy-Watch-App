package com.scarlet.watchagent.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.scarlet.watchagent.device.DeviceController
import com.scarlet.watchagent.voice.VoiceRuntime
import com.scarlet.watchagent.voice.PhoneTones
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
        intent.getStringExtra("rule")?.let { payload.put("rule", it) }
        if (intent.hasExtra("value")) payload.put("value", intent.getIntExtra("value", 0))
        if (intent.hasExtra("delay_sec")) payload.put("delay_sec", intent.getLongExtra("delay_sec", 0L))
        if (intent.hasExtra("minutes")) payload.put("minutes", intent.getIntExtra("minutes", 0))
        intent.getStringExtra("repeat")?.let { payload.put("repeat", it) }
        intent.getStringExtra("mode")?.let { payload.put("mode", it) }
        Log.i("DebugAction", "dispatch $payload")
        if (action == "local_voice_parse") {
            val text = intent.getStringExtra("text")?.trim().orEmpty()
            val cmd = com.scarlet.watchagent.device.LocalVoiceCommands.parse(text)
            Log.i("DebugAction", "local_voice_parse text=$text -> ${cmd?.action} | ${cmd?.confirmation}")
            return
        }
        if (action == "nav_candidates_set") {
            val raw = intent.getStringExtra("names")?.trim().orEmpty()
            if (raw.isNotEmpty()) {
                val names = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                com.scarlet.watchagent.device.LocalNavigationCandidates.set(names)
                Log.i("DebugAction", "nav_candidates_set $names")
            }
            return
        }
        if (action == "location_bridge_inject") {
            val lat = intent.getDoubleExtra("lat", Double.NaN)
            val lon = intent.getDoubleExtra("lon", Double.NaN)
            if (!lat.isNaN() && !lon.isNaN()) {
                com.scarlet.watchagent.device.PhoneLocationBridge.debugInject(context, lat, lon)
                Log.i("DebugAction", "location_bridge_inject lat=$lat lon=$lon")
            }
            return
        }
        if (action == "location_bridge_stop") {
            com.scarlet.watchagent.device.PhoneLocationBridge.stopNow(context)
            Log.i("DebugAction", "location_bridge_stop")
            return
        }
        if (action == "phone_tone") {
            if (intent.getStringExtra("target") == "connect") PhoneTones.playConnect()
            else PhoneTones.playHangup()
            return
        }
        if (action == "voice_ui_action") {
            val raw = intent.getStringExtra("json")?.trim().orEmpty()
            if (raw.isNotEmpty()) {
                runCatching {
                    com.scarlet.watchagent.voice.VoiceRuntime.debugEmitUiAction(JSONObject(raw))
                }.onFailure { Log.w("DebugAction", "voice_ui_action failed: ${it.message}") }
            }
            return
        }
        DeviceController.handle(context, payload)
    }
}
