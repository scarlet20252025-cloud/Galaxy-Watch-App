package com.scarlet.watchagent.complications

import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.scarlet.watchagent.MainActivity
import com.scarlet.watchagent.network.AgentRuntime

/**
 * Base short-text complication provider for the Agent Pulse watch face.
 * Two concrete subclasses are exposed so the user can choose "Agent 状态" and "待审批"
 * independently for each ComplicationSlot.
 */
abstract class AgentComplicationService : SuspendingComplicationDataSourceService() {
    protected abstract fun currentText(): String
    protected abstract fun previewText(): String

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType != ComplicationType.SHORT_TEXT) {
            return NoDataComplicationData()
        }
        AgentRuntime.ensureStarted(applicationContext)
        return buildData(currentText())
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData {
        if (type != ComplicationType.SHORT_TEXT) {
            return NoDataComplicationData()
        }
        return buildData(previewText())
    }

    private fun buildData(text: String): ComplicationData {
        val openApp = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val tapAction = PendingIntent.getActivity(
            this,
            hashCode(),
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(text).build(),
            contentDescription = PlainComplicationText.Builder("Agent Watch：$text").build(),
        )
            .setTapAction(tapAction)
            .build()
    }
}

/** Shows idle / working / waiting_approval / error / offline. */
class AgentStatusComplicationService : AgentComplicationService() {
    override fun currentText(): String {
        val store = AgentRuntime.store
        Log.i(TAG, "status request: summary=${store.agentSummary} pending=${store.pendingCount} approvals=${store.approvals.size} online=${store.connection} snapshot=${store.snapshotReceived}")
        return store.agentSummary
    }

    override fun previewText(): String = "空闲"
}

/** Shows the number of pending approvals, or — while offline/syncing. */
class AgentPendingComplicationService : AgentComplicationService() {
    override fun currentText(): String {
        AgentRuntime.ensureStarted(applicationContext)
        val store = AgentRuntime.store
        Log.i(TAG, "pending request: summary=${store.agentSummary} pending=${store.pendingCount} approvals=${store.approvals.size} online=${store.connection} snapshot=${store.snapshotReceived}")
        if (store.agentSummary == "离线" || store.agentSummary == "同步中") return "—"
        return if (store.pendingCount > 0) "${store.pendingCount} 项待批" else "无待批"
    }

    override fun previewText(): String = "3 项待批"
}

private const val TAG = "AgentComp"
