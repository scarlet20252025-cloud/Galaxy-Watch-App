package com.scarlet.watchagent.network

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.scarlet.watchagent.complications.AgentPendingComplicationService
import com.scarlet.watchagent.complications.AgentStatusComplicationService

/**
 * Process-wide runtime shared by the UI and complication data sources.
 * It keeps the control-plane connection alive while the process lives and asks the
 * system to refresh our complications whenever the Agent summary changes.
 */
object AgentRuntime {
    private const val PREFS_NAME = "agent_runtime"
    private const val KEY_ENDPOINT = "endpoint"

    // Never seed the live store with MockData: when the gateway is temporarily
    // unreachable the watch used to show "4 会话 · 2 待审批" and put a fake
    // "2 项审批待处理" text into the ongoing notification. Start empty.
    val store: AgentStore by lazy { AgentStore(useMockInitially = false) }
    val client: AgentClient by lazy { AgentClient(store) }

    @Volatile
    private var started = false

    @Volatile
    private var appContext: Context? = null

    fun ensureStarted(context: Context? = null) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext
            val saved = appContext!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ENDPOINT, null)
            if (!saved.isNullOrBlank()) {
                store.updateEndpoint(saved)
            }
        }
        var shouldConnect = false
        synchronized(this) {
            if (appContext != null && store.onSummaryChanged == null) {
                store.onSummaryChanged = { requestComplicationUpdates() }
            }
            if (!started) {
                started = true
                shouldConnect = true
            }
        }
        if (shouldConnect) client.connect()
    }

    fun saveEndpoint(url: String) {
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_ENDPOINT, url)
            ?.apply()
    }

    private fun requestComplicationUpdates() {
        val ctx = appContext ?: return
        try {
            ComplicationDataSourceUpdateRequester.create(
                ctx,
                ComponentName(ctx, AgentStatusComplicationService::class.java),
            ).requestUpdate()
            ComplicationDataSourceUpdateRequester.create(
                ctx,
                ComponentName(ctx, AgentPendingComplicationService::class.java),
            ).requestUpdate()
        } catch (_: Exception) {
            // Complication host may not be ready yet; next request/update will pick up the data.
        }
    }
}
