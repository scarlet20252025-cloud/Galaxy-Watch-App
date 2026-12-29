package com.scarlet.watchagent.network

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * Control-plane WebSocket client.
 * Protocol (v1): hello -> snapshot; server pushes session.delta / approval.requested / approval.resolved;
 * client sends approval.respond with client_msg_id. Reconnects with backoff and sends last_seq in hello.
 */
class AgentClient(
    private val store: AgentStore,
    private val onEvent: ((String) -> Unit)? = null,
) {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var socket: WebSocket? = null
    @Volatile private var watchedSession: String = ""
    private var manuallyClosed = false
    @Volatile private var userWantsConnection = false
    @Volatile private var lastServerAt: Long = 0L
    private var attempt = 0
    private var reconnect: Runnable? = null
    private var pingRunnable: Runnable? = null

    private fun startPing() {
        stopPing()
        val runnable = object : Runnable {
            override fun run() {
                val ws = socket ?: return
                try {
                    ws.send(AgentProtocol.ping(System.currentTimeMillis()))
                } catch (_: Exception) {
                }
                main.postDelayed(this, 60_000L)
            }
        }
        pingRunnable = runnable
        main.postDelayed(runnable, 10_000L)
    }

    private fun stopPing() {
        pingRunnable?.let { main.removeCallbacks(it) }
        pingRunnable = null
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!manuallyClosed && userWantsConnection) {
                val ws = socket
                if (ws != null) {
                    if (store.connection == ConnectionState.CONNECTED &&
                        lastServerAt > 0L &&
                        System.currentTimeMillis() - lastServerAt > 120_000L
                    ) {
                        Log.i(TAG, "connection stale (>120s), forcing reconnect")
                        reconnect()
                    }
                } else if (reconnect == null) {
                    scheduleReconnect()
                }
            }
            main.postDelayed(this, 15_000L)
        }
    }

    init {
        main.postDelayed(watchdog, 15_000L)
    }

    /** Called when the UI resumes, the service restarts, or the network comes back. */
    fun wakeOrReconnect() {
        if (manuallyClosed || !userWantsConnection) return
        main.post {
            if (manuallyClosed || !userWantsConnection) return@post
            if (socket != null) return@post
            reconnect?.let { main.removeCallbacks(it) }
            reconnect = null
            attempt = 0
            Log.i(TAG, "wakeOrReconnect: immediate reconnect")
            open()
        }
    }

    fun connect() {
        manuallyClosed = false
        userWantsConnection = true
        attempt = 0
        lastServerAt = 0L
        main.post { open() }
    }

    private fun open() {
        if (manuallyClosed) return
        store.setConnecting()
        val request = try {
            val builder = Request.Builder().url(store.endpoint)
            if (store.authToken.isNotBlank()) {
                builder.header("Authorization", "Bearer ${store.authToken}")
            }
            builder.build()
        } catch (e: Exception) {
            store.setDisconnected("地址无效")
            return
        }
        socket = PublicNet.clientFor(store.endpoint).newWebSocket(request, listener)
    }

    /** Exchange a one-time pairing code for a long-lived bearer token, then reconnect. */
    fun pair(code: String, onResult: (Boolean, String) -> Unit) {
        val endpoint = store.endpoint
        val base = when {
            endpoint.startsWith("wss://") -> "https://" + endpoint.removePrefix("wss://")
            endpoint.startsWith("ws://") -> "http://" + endpoint.removePrefix("ws://")
            else -> endpoint
        }
        val cut = base.indexOf("/ws/")
        val origin = (if (cut >= 0) base.substring(0, cut) else base).trimEnd('/')
        val body = JSONObject().put("code", code.trim()).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder().url("$origin/pair").post(body).build()
        val http = PublicNet.clientFor("$origin/").newBuilder()
            .callTimeout(15, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                main.post { onResult(false, e.message ?: "网络错误") }
            }

            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string() ?: ""
                val obj = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
                val token = obj.optString("token", "")
                val ok = response.isSuccessful && token.isNotBlank()
                main.post {
                    if (ok) {
                        store.updateAuthToken(token)
                        AgentRuntime.saveAuthToken(token)
                        reconnect()
                        onResult(true, "配对成功")
                    } else {
                        onResult(false, obj.optString("error", "HTTP ${response.code}"))
                    }
                }
            }
        })
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (socket !== webSocket) {
                // A stale socket callback from before reconnect(); never let it
                // mark the store connected or clear the reconnect counter.
                webSocket.close(1000, "stale")
                return
            }
            attempt = 0
            lastServerAt = System.currentTimeMillis()
            main.post {
                if (socket !== webSocket) return@post
                store.setConnected()
                store.noteConnected()
                webSocket.send(AgentProtocol.hello(store.lastSeq))
                if (watchedSession.isNotBlank()) {
                    webSocket.send(AgentProtocol.watchSession(watchedSession))
                }
                startPing()
                onEvent?.invoke("connected")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (socket !== webSocket) return
            lastServerAt = System.currentTimeMillis()
            val envelope = AgentProtocol.parse(text) ?: return
            main.post {
                if (socket === webSocket) handle(envelope)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (socket !== webSocket) {
                webSocket.close(1000, null)
                return
            }
            // Keep socket until onClosed so onClosed (with the identity guard)
            // can clear it and schedule exactly one reconnect.
            stopPing()
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket !== webSocket) return
            stopPing()
            socket = null
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (socket !== webSocket) return
            stopPing()
            socket = null
            Log.w(TAG, "WebSocket failure: ${t.message}")
            main.post { store.setError(t.message ?: t.javaClass.simpleName) }
            scheduleReconnect()
        }
    }

    private fun handle(envelope: AgentEnvelope) {
        when (envelope.type) {
            "snapshot" -> {
                val capabilities = AgentProtocol.parseCapabilities(envelope.payload)
                store.applySnapshot(
                    envelope.seq,
                    AgentProtocol.parseSessions(envelope.payload),
                    AgentProtocol.parseApprovals(envelope.payload),
                    AgentProtocol.parseMessages(envelope.payload),
                    capabilities,
                    AgentProtocol.parseSessionIndex(envelope.payload),
                )
                store.logDiagnostic(
                    "snapshot seq=${envelope.seq} sessions=${store.sessions.size} " +
                        "backend=${capabilities.backend.ifBlank { "?" }}",
                )
            }

            "pong" -> {
                val ts = envelope.payload.optLong("ts", 0L)
                if (ts > 0L) {
                    val rtt = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
                    store.setLatency(rtt)
                }
            }

            "command.result" -> {
                val action = envelope.payload.optString("action", "?")
                val ok = envelope.payload.optBoolean("ok", false)
                if (ok) {
                    val sid = envelope.payload.optString("session_id", "")
                    store.logDiagnostic("$action ok${if (sid.isNotBlank()) " sid=$sid" else ""}")
                    if (action == "session.create" && sid.isNotBlank()) {
                        store.noteCreatedSession(sid)
                    }
                } else {
                    val err = envelope.payload.optString("error", "unknown")
                    store.setError("$action: $err")
                }
            }

            "models.list" -> {
                val groups = AgentProtocol.parseModels(envelope.payload)
                store.updateModels(groups)
                store.logDiagnostic("models.list: ${groups.size} providers")
            }

            "message.upsert" -> {
                val obj = envelope.payload.optJSONObject("message") ?: envelope.payload
                val message = AgentProtocol.messageFromJson(obj)
                if (message.id.isNotBlank() && message.sessionId.isNotBlank()) {
                    store.upsertMessage(envelope.seq, message)
                }
            }

            "history.page" -> {
                val sid = envelope.payload.optString("session_id", "")
                val older = AgentProtocol.parseMessages(envelope.payload)
                val hasMore = envelope.payload.optBoolean("has_more", false)
                val beforeSeq = envelope.payload.optLong("before_seq", 0L)
                if (sid.isNotBlank()) store.prependHistory(sid, older, hasMore, beforeSeq)
                else store.historyLoading.clear()
            }

            "session.delta" -> {
                val obj = envelope.payload.optJSONObject("session") ?: envelope.payload
                val session = AgentProtocol.sessionFromJson(obj)
                if (session.id.isNotBlank()) store.upsertSession(envelope.seq, session)
            }

            "approval.requested" -> {
                val obj = envelope.payload.optJSONObject("approval") ?: envelope.payload
                val approval = AgentProtocol.approvalFromJson(obj)
                if (approval.id.isNotBlank()) store.addApproval(envelope.seq, approval)
            }

            "approval.resolved" -> {
                val requestId = envelope.payload.optString("request_id", envelope.payload.optString("id"))
                val decision = envelope.payload.optString("decision", "deny")
                if (requestId.isNotBlank()) store.resolveApproval(envelope.seq, requestId, decision)
            }

            else -> Log.d(TAG, "Ignored event type: ${envelope.type}")
        }
    }

    private fun scheduleReconnect() {
        if (manuallyClosed) return
        main.post {
            if (reconnect != null) return@post
            // Robust fallback when the adb reverse tunnel was lost: after two
            // failed attempts on one known endpoint, alternate to the other
            // (USB/ADB loopback <-> PC hotspot LAN) instead of retrying forever.
            if (attempt >= 2) {
                val cycle = listOf(
                    AgentStore.DEFAULT_ENDPOINT,
                    AgentStore.LAN_ENDPOINT,
                    AgentStore.ADB_ENDPOINT,
                )
                val current = store.endpoint
                val idx = cycle.indexOf(current)
                if (idx >= 0) {
                    val next = cycle[(idx + 1) % cycle.size]
                    Log.i(TAG, "endpoint fallback: $current -> $next")
                    store.updateEndpoint(next)
                    attempt = 0
                }
            }
            store.noteReconnect()
            store.setReconnecting()
            val delay = when (attempt) {
                0 -> 1_000L
                1 -> 2_000L
                2 -> 4_000L
                3 -> 8_000L
                else -> 15_000L
            }
            attempt++
            val runnable = Runnable {
                reconnect = null
                if (!manuallyClosed) open()
            }
            reconnect = runnable
            main.postDelayed(runnable, delay)
        }
    }

    /** Returns the generated client_msg_id, or an empty string if the socket is not connected. */
    fun requestHistory(sessionId: String, beforeSeq: Long) {
        val ws = socket ?: return
        if (beforeSeq <= 0L) return
        store.setHistoryLoading(sessionId, true)
        try {
            ws.send(AgentProtocol.historyRequest(sessionId, beforeSeq))
        } catch (_: Exception) {
            store.setHistoryLoading(sessionId, false)
        }
    }

    fun sendPrompt(sessionId: String, text: String, mode: String = "queue"): String {
        val ws = socket ?: return ""
        val clientMsgId = UUID.randomUUID().toString()
        val message = AgentProtocol.sessionPrompt(clientMsgId, sessionId, text, mode)
        main.post {
            ws.send(message)
            onEvent?.invoke("session.prompt sent: $sessionId mode=$mode")
        }
        return clientMsgId
    }

    fun watchSession(sessionId: String) {
        watchedSession = sessionId
        val ws = socket ?: return
        main.post {
            try { ws.send(AgentProtocol.watchSession(sessionId)) } catch (_: Exception) {}
        }
    }

    fun requestModels() {
        val ws = socket ?: return
        main.post {
            try { ws.send(AgentProtocol.modelsRequest()) } catch (_: Exception) {}
        }
    }

    fun renameSession(sessionId: String, title: String) {
        val ws = socket ?: return
        val t = title.trim()
        if (t.isEmpty()) return
        main.post { try { ws.send(AgentProtocol.sessionRename(sessionId, t)); store.logDiagnostic("session.rename sent") } catch (_: Exception) {} }
    }

    fun pinSession(sessionId: String, pinned: Boolean) {
        val ws = socket ?: return
        val action = if (pinned) "session.pin" else "session.unpin"
        main.post { try { ws.send(AgentProtocol.sessionAction(sessionId, action)); store.logDiagnostic("$action sent") } catch (_: Exception) {} }
    }

    fun archiveSession(sessionId: String, archived: Boolean) {
        val ws = socket ?: return
        val action = if (archived) "session.archive" else "session.unarchive"
        main.post { try { ws.send(AgentProtocol.sessionAction(sessionId, action)); store.logDiagnostic("$action sent") } catch (_: Exception) {} }
    }

    fun cancelSession(sessionId: String) {
        val ws = socket ?: return
        main.post {
            try {
                ws.send(AgentProtocol.sessionCancel(sessionId))
                store.logDiagnostic("session.cancel sent")
            } catch (_: Exception) {
            }
        }
    }

    fun createSession(workspace: String = "") {
        val ws = socket ?: return
        main.post {
            try {
                ws.send(AgentProtocol.sessionCreate(workspace))
                store.logDiagnostic("session.create sent workspace=${workspace.ifBlank { "(default)" }}")
            } catch (_: Exception) {
            }
        }
    }

    fun setSessionModel(sessionId: String, provider: String, model: String, effort: String = "") {
        val ws = socket ?: return
        main.post {
            try {
                ws.send(AgentProtocol.sessionModel(sessionId, provider, model, effort))
                store.logDiagnostic("session.model sent: $provider/$model")
            } catch (_: Exception) {
            }
        }
    }

    fun sendApproval(approvalId: String, decision: String) {
        val ws = socket
        if (ws == null) {
            onEvent?.invoke("approval not sent: socket is null")
            return
        }
        val message = AgentProtocol.approvalResponse(UUID.randomUUID().toString(), approvalId, decision)
        main.post {
            ws.send(message)
            onEvent?.invoke("approval.respond sent: $approvalId $decision")
        }
    }

    fun disconnect() {
        manuallyClosed = true
        userWantsConnection = false
        stopPing()
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        socket?.close(1000, "user disconnect")
        socket = null
        main.post { store.setDisconnected() }
    }

    fun reconnect() {
        manuallyClosed = true
        userWantsConnection = true
        lastServerAt = 0L
        stopPing()
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        socket?.close(1000, "reconnect")
        socket = null
        manuallyClosed = false
        attempt = 0
        main.post { open() }
    }

    fun shutdown() {
        manuallyClosed = true
        userWantsConnection = false
        stopPing()
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        socket?.close(1000, "shutdown")
        socket = null
    }

    companion object {
        private const val TAG = "AgentClient"
    }
}
