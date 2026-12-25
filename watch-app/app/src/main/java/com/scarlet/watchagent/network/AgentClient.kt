package com.scarlet.watchagent.network

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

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
    private val http = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var socket: WebSocket? = null
    private var manuallyClosed = false
    private var attempt = 0
    private var reconnect: Runnable? = null

    fun connect() {
        manuallyClosed = false
        attempt = 0
        main.post { open() }
    }

    private fun open() {
        if (manuallyClosed) return
        store.setConnecting()
        val request = try {
            Request.Builder().url(store.endpoint).build()
        } catch (e: Exception) {
            store.setDisconnected("地址无效")
            return
        }
        socket = http.newWebSocket(request, listener)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempt = 0
            main.post {
                store.setConnected()
                webSocket.send(AgentProtocol.hello(store.lastSeq))
                onEvent?.invoke("connected")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val envelope = AgentProtocol.parse(text) ?: return
            main.post { handle(envelope) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            socket = null
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            socket = null
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            socket = null
            Log.w(TAG, "WebSocket failure: ${t.message}")
            scheduleReconnect()
        }
    }

    private fun handle(envelope: AgentEnvelope) {
        when (envelope.type) {
            "snapshot" -> {
                store.applySnapshot(
                    envelope.seq,
                    AgentProtocol.parseSessions(envelope.payload),
                    AgentProtocol.parseApprovals(envelope.payload),
                    AgentProtocol.parseMessages(envelope.payload),
                )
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

    fun sendPrompt(sessionId: String, text: String): String {
        val ws = socket ?: return ""
        val clientMsgId = UUID.randomUUID().toString()
        val message = AgentProtocol.sessionPrompt(clientMsgId, sessionId, text)
        main.post {
            ws.send(message)
            onEvent?.invoke("session.prompt sent: $sessionId")
        }
        return clientMsgId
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
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        socket?.close(1000, "user disconnect")
        socket = null
        main.post { store.setDisconnected() }
    }

    fun reconnect() {
        manuallyClosed = true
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
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
        socket?.close(1000, "shutdown")
        socket = null
        http.dispatcher.cancelAll()
    }

    companion object {
        private const val TAG = "AgentClient"
    }
}
