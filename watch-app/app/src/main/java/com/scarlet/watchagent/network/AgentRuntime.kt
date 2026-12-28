package com.scarlet.watchagent.network

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.scarlet.watchagent.complications.AgentPendingComplicationService
import com.scarlet.watchagent.complications.AgentStatusComplicationService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Process-wide runtime shared by the UI and complication data sources.
 * It keeps the control-plane connection alive while the process lives and asks the
 * system to refresh our complications whenever the Agent summary changes.
 */
object AgentRuntime {
    private const val PREFS_NAME = "agent_runtime"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_AUTH_TOKEN = "auth_token"
    private const val KEY_LOCAL_ECHOES = "local_echoes_v1"

    // Never seed the live store with MockData: when the gateway is temporarily
    // unreachable the watch used to show "4 会话 · 2 待审批" and put a fake
    // "2 项审批待处理" text into the ongoing notification. Start empty.
    val store: AgentStore by lazy { AgentStore(useMockInitially = false) }
    val client: AgentClient by lazy { AgentClient(store) }

    @Volatile
    private var started = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var echoesRestored = false

    private fun saveLocalEchoes() {
        val ctx = appContext ?: return
        val arr = JSONArray()
        for (e in store.exportLocalEchoes()) {
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("session", e.sessionId)
                    .put("text", e.text)
                    .put("time", e.time)
                    .put("at", e.at),
            )
        }
        try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_LOCAL_ECHOES, arr.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun restoreLocalEchoes(ctx: Context) {
        if (echoesRestored) return
        echoesRestored = true
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LOCAL_ECHOES, null) ?: return
        try {
            val arr = JSONArray(raw)
            val items = ArrayList<PendingEcho>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val session = o.optString("session")
                val text = o.optString("text")
                if (id.isBlank() || session.isBlank() || text.isBlank()) continue
                items.add(PendingEcho(id, session, text, o.optString("time"), o.optLong("at", 0L)))
            }
            store.restoreLocalEchoes(items)
        } catch (_: Exception) {
        }
    }

    fun ensureStarted(context: Context? = null) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext
            val prefs = appContext!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_ENDPOINT, null)
            // Migrate old plaintext endpoints to the TLS public/LAN endpoints.
            val migrated = when (saved) {
                "ws://127.0.0.1:8765/ws/agent" -> AgentStore.ADB_ENDPOINT
                "ws://192.168.137.1:8765/ws/agent" -> AgentStore.LAN_ENDPOINT
                else -> saved
            }
            if (!migrated.isNullOrBlank()) {
                store.updateEndpoint(migrated)
                if (migrated != saved) {
                    prefs.edit().putString(KEY_ENDPOINT, migrated).apply()
                }
            }
            store.updateAuthToken(prefs.getString(KEY_AUTH_TOKEN, "") ?: "")
            store.onLocalEchoesChanged = { saveLocalEchoes() }
            restoreLocalEchoes(appContext!!)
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

    fun saveAuthToken(token: String) {
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_AUTH_TOKEN, token.trim())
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
