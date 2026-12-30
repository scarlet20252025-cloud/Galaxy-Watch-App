package com.scarlet.watchagent.health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderManager.ACTION_REMIND) return
        val id = intent.getStringExtra(ReminderManager.EXTRA_ID) ?: return
        val text = intent.getStringExtra(ReminderManager.EXTRA_TEXT) ?: ""
        val repeat = intent.getStringExtra(ReminderManager.EXTRA_REPEAT) ?: "once"
        runCatching { ReminderManager.onAlarm(context.applicationContext, id, text, repeat) }
    }
}
