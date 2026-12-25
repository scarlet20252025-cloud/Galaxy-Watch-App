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
    val store: AgentStore by lazy { AgentStore() }
    val client: AgentClient by lazy { AgentClient(store) }

    @Volatile
    private var started = false

    @Volatile
    private var appContext: Context? = null

    fun ensureStarted(context: Context? = null) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext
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
