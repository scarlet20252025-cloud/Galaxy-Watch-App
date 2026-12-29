package com.scarlet.watchagent.network

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scarlet.watchagent.data.MockData
import com.scarlet.watchagent.model.AgentCapabilities
import com.scarlet.watchagent.model.AgentSession
import com.scarlet.watchagent.model.ApprovalRequest
import com.scarlet.watchagent.model.ChatMessage
import com.scarlet.watchagent.model.ModelGroup
import com.scarlet.watchagent.model.MessageRole
import com.scarlet.watchagent.model.RunState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConnectionState(val label: String) {
    DISCONNECTED("未连接"),
    CONNECTING("连接中"),
    CONNECTED("已连接"),
    RECONNECTING("重连中"),
}

/** A locally sent message that DSH has not yet echoed back. Persisted across app restarts. */
data class PendingEcho(
    val id: String,
    val sessionId: String,
    val text: String,
    val time: String,
    val at: Long,
)

private const val LOCAL_ECHO_TTL_MS = 15 * 60 * 1000L

class AgentStore(useMockInitially: Boolean = true) {
    val sessions = mutableStateListOf<AgentSession>()
    /** All DSH sessions known to the gateway (voice directory; not shown in the list). */
    val sessionIndex = mutableStateListOf<AgentSession>()
    val approvals = mutableStateListOf<ApprovalRequest>()
    val messages = mutableStateListOf<ChatMessage>()

    var connection by mutableStateOf(ConnectionState.DISCONNECTED)
        private set
    var lastSeq by mutableStateOf(0L)
        private set
    var statusLine by mutableStateOf("本地模拟数据")
        private set
    var endpoint by mutableStateOf(DEFAULT_ENDPOINT)
        private set
    var authToken by mutableStateOf("")
        private set

    /** Server capabilities from snapshot (AAP-style capability negotiation). */
    var capabilities by mutableStateOf(AgentCapabilities())
        private set
    var latencyMs by mutableStateOf<Long?>(null)
        private set
    var lastError by mutableStateOf("")
        private set
    var reconnectCount by mutableStateOf(0)
        private set
    var lastConnectedAt by mutableStateOf("")
        private set
    var models by mutableStateOf<List<ModelGroup>>(emptyList())
        private set
    /** Set by command.result for a just-created session; UI navigates once present. */
    var lastCreatedSession by mutableStateOf<String?>(null)
        private set

    /** Bounded diagnostic ring (connection / commands / errors, no chat content). */
    val diagnostics = mutableStateListOf<String>()

    fun logDiagnostic(message: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        diagnostics.add("$t $message")
        while (diagnostics.size > 40) diagnostics.removeAt(0)
    }

    fun updateModels(value: List<ModelGroup>) { models = value }

    fun noteCreatedSession(id: String) { lastCreatedSession = id }
    fun clearCreatedSession() { lastCreatedSession = null }

    fun setLatency(value: Long) {
        latencyMs = value
    }

    fun setError(message: String) {
        lastError = message
        logDiagnostic("error: $message")
    }

    fun clearError() {
        lastError = ""
    }

    fun noteReconnect() {
        reconnectCount += 1
        logDiagnostic("reconnect #$reconnectCount")
    }

    fun noteConnected() {
        clearError()
        lastConnectedAt = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logDiagnostic("connected")
    }

    /** Thread-safe summary for complication data sources (which run off the main thread). */
    @Volatile
    var snapshotReceived: Boolean = false
    @Volatile
    var agentSummary: String = "离线"
    @Volatile
    var pendingCount: Int = 0
    var onSummaryChanged: (() -> Unit)? = null
    /** Called on every summary refresh; the foreground service updates its notification text. */
    var onNotificationSummary: (() -> Unit)? = null

    init {
        if (useMockInitially) {
            sessions.addAll(MockData.sessions)
            approvals.addAll(MockData.approvals)
            MockData.messagesBySession.forEach { (sessionId, list) ->
                list.forEach { messages.add(it.copy(sessionId = sessionId)) }
            }
        }
    }

    fun updateEndpoint(url: String) {
        endpoint = url
    }

    fun updateAuthToken(token: String) {
        authToken = token.trim()
    }

    fun setConnecting() {
        connection = ConnectionState.CONNECTING
        statusLine = "正在连接网关…"
        snapshotReceived = false
        refreshSummary()
    }

    fun setConnected() {
        connection = ConnectionState.CONNECTED
        statusLine = "已连接网关"
        refreshSummary()
    }

    fun setDisconnected(reason: String = "") {
        connection = ConnectionState.DISCONNECTED
        statusLine = if (reason.isBlank()) "未连接" else "未连接：$reason"
        snapshotReceived = false
        refreshSummary()
    }

    fun setReconnecting() {
        connection = ConnectionState.RECONNECTING
        statusLine = "连接断开，自动重连中…"
        snapshotReceived = false
        refreshSummary()
    }

    private var lastSummaryKey: String = ""
    private var lastNotifyKey: String = ""

    private fun refreshSummary() {
        val online = connection == ConnectionState.CONNECTED
        pendingCount = if (online && snapshotReceived) approvals.size else 0
        agentSummary = when {
            !online -> "离线"
            !snapshotReceived -> "同步中"
            sessions.any { it.state == RunState.WAITING_APPROVAL } || approvals.isNotEmpty() -> "待审批"
            sessions.any { it.state == RunState.WORKING } -> "工作中"
            sessions.any { it.state == RunState.ERROR } -> "出错"
            else -> "空闲"
        }
        // Only propagate when the displayed summary actually changes; message
        // deltas can arrive many times per turn without affecting the watch face.
        val summaryKey = "$agentSummary|$pendingCount"
        if (summaryKey != lastSummaryKey) {
            lastSummaryKey = summaryKey
            onSummaryChanged?.invoke()
        }
        val runningCount = sessions.count {
            it.state == RunState.WORKING || it.state == RunState.WAITING_APPROVAL
        }
        val notifyKey = "$pendingCount|$runningCount|$connection"
        if (notifyKey != lastNotifyKey) {
            lastNotifyKey = notifyKey
            onNotificationSummary?.invoke()
        }
    }

    fun applySnapshot(
        seq: Long,
        newSessions: List<AgentSession>,
        newApprovals: List<ApprovalRequest>,
        newMessages: List<ChatMessage> = emptyList(),
        newCapabilities: AgentCapabilities = capabilities,
        newSessionIndex: List<AgentSession>? = null,
    ) {
        if (newCapabilities.actions.isNotEmpty() || newCapabilities.backend.isNotBlank()) {
            capabilities = newCapabilities
        }
        // A snapshot is authoritative for the latest window, but older pages loaded
        // via history.request must survive periodic DSH snapshot broadcasts.
        lastSeq = seq
        // Keep optimistic local echoes across authoritative snapshots until
        // either the matching real DSH user message appears or they expire.
        val nowMs = System.currentTimeMillis()
        val echoCountBefore = localEchoIds.size
        localEchoAt.entries.removeAll { nowMs - it.value > LOCAL_ECHO_TTL_MS }
        localEchoIds.keys.removeAll { it !in localEchoAt }
        val snapshotUserTexts = newMessages
            .filter { it.role == MessageRole.USER }
            .mapTo(HashSet()) { it.sessionId to it.text.trim() }
        val settled = localEchoIds.filterValues { (sid, text) -> (sid to text.trim()) in snapshotUserTexts }.keys
        localEchoIds.keys.removeAll(settled)
        localEchoAt.keys.removeAll(settled)
        localEchoTimes.keys.removeAll { it !in localEchoIds }
        if (localEchoIds.size != echoCountBefore) notifyLocalEchoesChanged()
        // History pages and still-unsettled local echoes survive the reset.
        val preserved = messages.filter { it.id in historyIds || it.id in localEchoIds }
        val preservedBySession = preserved.groupBy { it.sessionId }
        sessions.clear()
        sessions.addAll(newSessions.map { s ->
            historyCursor[s.id]?.let { (more, cursor) -> s.copy(hasMore = more, beforeSeq = cursor) } ?: s
        })
        if (newSessionIndex != null) {
            sessionIndex.clear()
            sessionIndex.addAll(newSessionIndex)
        }
        approvals.clear()
        approvals.addAll(newApprovals)
        messages.clear()
        messages.addAll(newMessages)
        val snapshotIds = newMessages.mapTo(HashSet()) { it.id }
        for ((sid, chunk) in preservedBySession) {
            val older = chunk.filter { it.id !in snapshotIds }
            if (older.isEmpty()) continue
            val firstIndex = messages.indexOfFirst { it.sessionId == sid }
            if (firstIndex >= 0) messages.addAll(firstIndex, older) else messages.addAll(older)
        }
        snapshotReceived = true
        refreshSummary()
    }

    fun upsertMessage(seq: Long, message: ChatMessage) {
        if (seq > lastSeq) lastSeq = seq
        if (message.id.isBlank()) return
        // When the real DSH user message arrives, drop the matching optimistic
        // local echo (its id is a client UUID, not dsh-<sid>-<seq>) so the
        // conversation doesn't show the same user message twice.
        if (message.id.startsWith("dsh-") && message.role == MessageRole.USER) {
            val dup = messages.firstOrNull {
                it.sessionId == message.sessionId && it.role == MessageRole.USER &&
                    !it.id.startsWith("dsh-") && it.text.trim() == message.text.trim()
            }
            if (dup != null) {
                messages.remove(dup)
                localEchoIds.remove(dup.id)
                localEchoAt.remove(dup.id)
                localEchoTimes.remove(dup.id)
                notifyLocalEchoesChanged()
            }
        }
        val index = messages.indexOfFirst { it.id == message.id }
        if (index >= 0) messages[index] = message else messages.add(message)
        val sessionIndex = sessions.indexOfFirst { it.id == message.sessionId }
        if (sessionIndex >= 0) {
            sessions[sessionIndex] = sessions[sessionIndex].copy(
                preview = message.text.replace('\n', ' ').take(64),
                updatedAt = message.time.ifBlank { sessions[sessionIndex].updatedAt },
            )
        }
    }

    /** Optimistic local echoes: id -> (sessionId, text), and id -> created-at ms. */
    private val localEchoIds = HashMap<String, Pair<String, String>>()
    private val localEchoAt = HashMap<String, Long>()
    private var localEchoTimes = HashMap<String, String>()

    /** Persistence hook for [PendingEcho] entries (set by AgentRuntime). */
    var onLocalEchoesChanged: (() -> Unit)? = null

    private fun notifyLocalEchoesChanged() {
        onLocalEchoesChanged?.invoke()
    }

    fun exportLocalEchoes(): List<PendingEcho> =
        localEchoIds.mapNotNull { (id, pair) ->
            val at = localEchoAt[id] ?: return@mapNotNull null
            PendingEcho(id, pair.first, pair.second, localEchoTimes[id] ?: "", at)
        }

    /** Restore persisted pending echoes on process start (called once by AgentRuntime). */
    fun restoreLocalEchoes(items: List<PendingEcho>) {
        val now = System.currentTimeMillis()
        var changed = false
        for (item in items) {
            if (item.id.isBlank() || item.sessionId.isBlank() || item.text.isBlank()) continue
            if (now - item.at > LOCAL_ECHO_TTL_MS) continue
            localEchoIds[item.id] = item.sessionId to item.text
            localEchoAt[item.id] = item.at
            localEchoTimes[item.id] = item.time.ifBlank {
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.at))
            }
            if (messages.none { it.id == item.id }) {
                val nextSeq = (messages.filter { it.sessionId == item.sessionId }.maxOfOrNull { it.seq } ?: 0L) + 1
                messages.add(
                    ChatMessage(
                        id = item.id,
                        role = MessageRole.USER,
                        text = item.text,
                        time = localEchoTimes[item.id] ?: "",
                        sessionId = item.sessionId,
                        seq = nextSeq,
                    ),
                )
            }
            changed = true
        }
        if (changed) notifyLocalEchoesChanged()
    }

    /** Optimistic local echo; the server echoes the same message id (client_msg_id). */
    fun addLocalMessage(
        id: String,
        sessionId: String,
        text: String,
        time: String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
        at: Long = System.currentTimeMillis(),
    ) {
        localEchoIds[id] = sessionId to text
        localEchoAt[id] = at
        localEchoTimes[id] = time
        // Keep the optimistic message at the bottom of the timeline. The old
        // seq=0 default sorted before all real DSH messages (seq 3000+), so the
        // just-sent text appeared above the viewport and looked "not refreshed".
        val nextSeq = (messages.filter { it.sessionId == sessionId }.maxOfOrNull { it.seq } ?: 0L) + 1
        upsertMessage(
            0L,
            ChatMessage(
                id = id,
                role = MessageRole.USER,
                text = text,
                time = time,
                sessionId = sessionId,
                seq = nextSeq,
            ),
        )
        notifyLocalEchoesChanged()
    }

    /** Merged full directory: gateway directory first, live list entries override by id. */
    fun directorySessions(): List<AgentSession> {
        val byId = LinkedHashMap<String, AgentSession>()
        for (s in sessionIndex) byId[s.id] = s
        for (s in sessions) byId[s.id] = s
        return byId.values.toList()
    }

    fun messagesFor(sessionId: String): List<ChatMessage> = messages.filter { it.sessionId == sessionId }

    /** Session ids with an in-flight older-history page request. */
    val historyLoading = mutableStateListOf<String>()

    /** Message ids loaded through history.request, preserved across snapshots. */
    private val historyIds = HashSet<String>()
    /** Local optimistic ids are preserved across snapshots too (see applySnapshot). */

    /** Per-session paging cursor after loading older pages. */
    private val historyCursor = HashMap<String, Pair<Boolean, Long>>()

    fun setHistoryLoading(sessionId: String, loading: Boolean) {
        historyLoading.remove(sessionId)
        if (loading) historyLoading.add(sessionId)
    }

    /** Prepend an older page of messages (dedupe by id) and update the paging cursor. */
    fun prependHistory(sessionId: String, older: List<ChatMessage>, hasMore: Boolean, beforeSeq: Long) {
        setHistoryLoading(sessionId, false)
        val known = messages.mapTo(HashSet()) { it.id }
        val fresh = older.filter { it.id.isNotBlank() && it.id !in known }
        if (fresh.isNotEmpty()) {
            historyIds.addAll(fresh.map { it.id })
            val firstIndex = messages.indexOfFirst { it.sessionId == sessionId }
            if (firstIndex >= 0) messages.addAll(firstIndex, fresh) else messages.addAll(fresh)
        }
        historyCursor[sessionId] = hasMore to beforeSeq
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx >= 0) {
            sessions[idx] = sessions[idx].copy(hasMore = hasMore, beforeSeq = beforeSeq)
        }
    }

    fun upsertSession(seq: Long, session: AgentSession) {
        if (seq > lastSeq) lastSeq = seq
        val index = sessions.indexOfFirst { it.id == session.id }
        if (index >= 0) sessions[index] = session else sessions.add(session)
        refreshSummary()
    }

    fun addApproval(seq: Long, approval: ApprovalRequest) {
        if (seq > lastSeq) lastSeq = seq
        val index = approvals.indexOfFirst { it.id == approval.id }
        if (index >= 0) approvals[index] = approval else approvals.add(approval)
        refreshPendingState(approval.sessionId)
        refreshSummary()
    }

    /** Used for both server `approval.resolved` and local optimistic decisions (seq = 0). */
    fun resolveApproval(seq: Long, requestId: String, decision: String) {
        if (seq > lastSeq) lastSeq = seq
        val approval = approvals.firstOrNull { it.id == requestId } ?: return
        approvals.removeAll { it.id == requestId }
        val index = sessions.indexOfFirst { it.id == approval.sessionId }
        if (index < 0) return
        val session = sessions[index]
        val remaining = approvals.count { it.sessionId == approval.sessionId }
        sessions[index] = session.copy(
            pendingApprovals = remaining,
            state = if (remaining > 0) RunState.WAITING_APPROVAL else RunState.WORKING,
            preview = if (decision.startsWith("allow")) {
                "已允许：${approval.summary}"
            } else {
                "已拒绝：${approval.summary}"
            },
        )
        refreshSummary()
    }

    private fun refreshPendingState(sessionId: String) {
        val index = sessions.indexOfFirst { it.id == sessionId }
        if (index < 0) return
        val pending = approvals.count { it.sessionId == sessionId }
        sessions[index] = sessions[index].copy(
            pendingApprovals = pending,
            state = if (pending > 0) RunState.WAITING_APPROVAL else sessions[index].state,
        )
    }

    companion object {
        const val DEFAULT_ENDPOINT = "wss://39.108.93.52:10020/ws/agent"
        const val LAN_ENDPOINT = "wss://192.168.137.1:8765/ws/agent"
        const val ADB_ENDPOINT = "wss://127.0.0.1:8765/ws/agent"
    }
}
